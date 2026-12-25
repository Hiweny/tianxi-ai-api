package com.hiweny.tianxiapi.server;

import com.hiweny.tianxiapi.core.Json;
import com.hiweny.tianxiapi.core.PromptAdapter;
import com.hiweny.tianxiapi.core.TianxiClient;
import com.hiweny.tianxiapi.core.ToolBridge;

import java.io.IOException;
import java.net.URLDecoder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * OpenAI 兼容路由：
 *   GET  /v1/models、/v1/models/{id}
 *   POST /v1/chat/completions、/v1/completions、/v1/responses
 *   GET  /v1/usage、/dashboard/billing/usage、/dashboard/billing/subscription
 *   GET  /healthz、/
 * 不支持的接口返回标准 OpenAI 错误的 501。
 */
public class ApiRouter implements HttpServer.Handler {

    public interface Logger {
        void log(String line);
    }

    /** 供前台服务监听调用动态（用于常驻通知展示最近调用情况） */
    public interface ActivityListener {
        void onChat(String model, boolean ok, long elapsedMs, long totalTokens, boolean filtered);
    }

    private static final Set<String> UNSUPPORTED = new HashSet<>(Arrays.asList(
            "/v1/embeddings", "/embeddings",
            "/v1/images/generations", "/v1/images/edits", "/v1/images/variations",
            "/v1/audio/speech", "/v1/audio/transcriptions", "/v1/audio/translations",
            "/v1/moderations", "/v1/files", "/v1/fine_tuning/jobs", "/v1/batches",
            "/v1/vector_stores", "/v1/assistants", "/v1/threads"
    ));

    private final TianxiClient client;
    private final Logger logger;
    private volatile ActivityListener activityListener;
    private volatile String apiKey;
    private volatile String defaultModel;
    private final long startedAt = System.currentTimeMillis();
    private final UsageStore usage = new UsageStore();

    public ApiRouter(TianxiClient client, String apiKey, String defaultModel, Logger logger) {
        this.client = client;
        this.apiKey = apiKey == null ? "" : apiKey.trim();
        this.defaultModel = defaultModel == null ? "" : defaultModel.trim();
        this.logger = logger;
    }

    public void setApiKey(String apiKey) {
        this.apiKey = apiKey == null ? "" : apiKey.trim();
    }

    public void setActivityListener(ActivityListener listener) {
        this.activityListener = listener;
    }

    private void notifyActivity(String model, boolean ok, long elapsedMs, long totalTokens, boolean filtered) {
        ActivityListener l = activityListener;
        if (l != null) {
            try {
                l.onChat(model, ok, elapsedMs, totalTokens, filtered);
            } catch (Exception ignore) {
            }
        }
    }

    public void setDefaultModel(String model) {
        this.defaultModel = model == null ? "" : model.trim();
    }

    public TianxiClient client() {
        return client;
    }

    private void log(String line) {
        if (logger != null) logger.log(line);
    }

    // ------------------------------------------------------------------
    // 路由
    // ------------------------------------------------------------------

    @Override
    public void handle(HttpServer.Request req, HttpServer.Response res) throws Exception {
        String path = req.path == null || req.path.isEmpty() ? "/" : req.path;
        while (path.length() > 1 && path.endsWith("/")) path = path.substring(0, path.length() - 1);
        String method = req.method == null ? "GET" : req.method.toUpperCase(Locale.ROOT);

        try {
            if ("/".equals(path) && "GET".equals(method)) {
                res.text(200, "text/html; charset=utf-8", indexHtml(req));
                return;
            }
            if (("/healthz".equals(path) || "/health".equals(path)) && "GET".equals(method)) {
                health(res);
                return;
            }
            boolean apiPath = path.startsWith("/v1/") || path.startsWith("/api/v1/") || path.startsWith("/dashboard/");
            if (apiPath && !authorized(req)) {
                sendError(res, 401, "无效的 API Key，请在请求头携带 Authorization: Bearer <key>", "invalid_request_error", "invalid_api_key");
                return;
            }

            if (("/v1/models".equals(path) || "/api/v1/models".equals(path) || "/models".equals(path)
                    || "/api/models".equals(path) || "/model/list".equals(path)) && "GET".equals(method)) {
                models(res);
                return;
            }
            if ((path.startsWith("/v1/models/") || path.startsWith("/api/v1/models/")) && "GET".equals(method)) {
                int idx = path.indexOf("/models/");
                String id = URLDecoder.decode(path.substring(idx + "/models/".length()), "UTF-8");
                modelDetail(res, id);
                return;
            }
            if (("/v1/usage".equals(path) || "/usage".equals(path)) && "GET".equals(method)) {
                res.json(200, Json.write(usage.snapshot(startedAt)));
                return;
            }
            if (("/dashboard/billing/usage".equals(path) || "/v1/dashboard/billing/usage".equals(path)) && "GET".equals(method)) {
                billingUsage(res);
                return;
            }
            if (("/dashboard/billing/subscription".equals(path) || "/v1/dashboard/billing/subscription".equals(path)) && "GET".equals(method)) {
                billingSubscription(res);
                return;
            }
            if (("/v1/chat/completions".equals(path) || "/chat/completions".equals(path)
                    || "/api/v1/chat/completions".equals(path)) && "POST".equals(method)) {
                chat(req, res);
                return;
            }
            if (("/v1/completions".equals(path) || "/completions".equals(path)) && "POST".equals(method)) {
                completions(req, res);
                return;
            }
            if (("/v1/responses".equals(path) || "/responses".equals(path)) && "POST".equals(method)) {
                responses(req, res);
                return;
            }
            if (UNSUPPORTED.contains(path) || path.startsWith("/v1/files/") || path.startsWith("/v1/fine_tuning/jobs/")) {
                sendError(res, 501, "天禧模型广场未提供该接口: " + path, "invalid_request_error", "unsupported_endpoint");
                return;
            }
            sendError(res, 404, "未知接口: " + method + " " + path, "invalid_request_error", "not_found");
        } catch (ApiException e) {
            log("[error] " + method + " " + path + " -> " + e.status + " " + e.getMessage());
            if (!res.headersSent()) {
                sendError(res, e.status, e.getMessage(), "api_error", "upstream_error");
            }
        } catch (Exception e) {
            log("[error] " + method + " " + path + " -> " + e);
            if (!res.headersSent()) {
                sendError(res, 500, "服务器内部错误: " + e.getMessage(), "server_error", "internal_error");
            }
        }
    }

    private static class ApiException extends Exception {
        final int status;

        ApiException(int status, String message) {
            super(message);
            this.status = status;
        }
    }

    // ------------------------------------------------------------------
    // 使用统计
    // ------------------------------------------------------------------

    private static class UsageStore {
        private final AtomicLong requests = new AtomicLong();
        private final AtomicLong promptTokens = new AtomicLong();
        private final AtomicLong completionTokens = new AtomicLong();
        private final AtomicLong totalTokens = new AtomicLong();
        private final ConcurrentHashMap<String, long[]> byModel = new ConcurrentHashMap<>();

        void record(String model, TianxiClient.ChatResult r) {
            requests.incrementAndGet();
            long p = r == null ? 0 : r.promptTokens;
            long c = r == null ? 0 : r.completionTokens;
            long t = r == null ? 0 : r.totalTokens;
            promptTokens.addAndGet(p);
            completionTokens.addAndGet(c);
            totalTokens.addAndGet(t);
            long[] row = byModel.get(model);
            if (row == null) {
                row = new long[4];
                long[] prev = byModel.putIfAbsent(model, row);
                if (prev != null) row = prev;
            }
            synchronized (row) {
                row[0]++;
                row[1] += p;
                row[2] += c;
                row[3] += t;
            }
        }

        Map<String, Object> snapshot(long since) {
            Map<String, Object> root = new LinkedHashMap<>();
            root.put("object", "usage");
            root.put("since", since);
            Map<String, Object> total = new LinkedHashMap<>();
            total.put("requests", requests.get());
            total.put("prompt_tokens", promptTokens.get());
            total.put("completion_tokens", completionTokens.get());
            total.put("total_tokens", totalTokens.get());
            root.put("total", total);
            Map<String, Object> models = new LinkedHashMap<>();
            for (Map.Entry<String, long[]> e : byModel.entrySet()) {
                long[] v = e.getValue();
                Map<String, Object> m = new LinkedHashMap<>();
                synchronized (v) {
                    m.put("requests", v[0]);
                    m.put("prompt_tokens", v[1]);
                    m.put("completion_tokens", v[2]);
                    m.put("total_tokens", v[3]);
                }
                models.put(e.getKey(), m);
            }
            root.put("by_model", models);
            return root;
        }
    }

    // ------------------------------------------------------------------
    // 鉴权
    // ------------------------------------------------------------------

    private boolean authorized(HttpServer.Request req) {
        String key = apiKey;
        if (key == null || key.isEmpty()) return true;
        String auth = req.header("Authorization");
        if (auth != null) {
            auth = auth.trim();
            if (auth.length() > 7 && auth.substring(0, 7).equalsIgnoreCase("Bearer ")) {
                if (auth.substring(7).trim().equals(key)) return true;
            } else if (auth.equals(key)) {
                return true;
            }
        }
        String xKey = req.header("x-api-key");
        if (xKey != null && xKey.trim().equals(key)) return true;
        String qKey = req.query.get("api_key");
        return qKey != null && qKey.equals(key);
    }

    // ------------------------------------------------------------------
    // 模型
    // ------------------------------------------------------------------

    private List<TianxiClient.ModelInfo> loadModels() {
        try {
            return client.listModels(false);
        } catch (Exception e) {
            log("[models] 获取模型列表失败，使用内置列表: " + e.getMessage());
            return TianxiClient.builtinModels();
        }
    }

    private static String lower(String s) {
        return s == null ? "" : s.trim().toLowerCase(Locale.ROOT);
    }

    private TianxiClient.ModelInfo findModel(List<TianxiClient.ModelInfo> models, String q) {
        if (q == null) return null;
        String t = q.trim();
        if (t.isEmpty()) return null;
        for (TianxiClient.ModelInfo m : models) {
            if (t.equals(m.id) || t.equals(m.upstreamId) || t.equals(m.name) || t.equals(m.code) || t.equals(m.shortName)) {
                return m;
            }
        }
        String lq = lower(t);
        for (TianxiClient.ModelInfo m : models) {
            if (lq.equals(lower(m.id)) || lq.equals(lower(m.upstreamId)) || lq.equals(lower(m.name))
                    || lq.equals(lower(m.code)) || lq.equals(lower(m.shortName))) {
                return m;
            }
        }
        return null;
    }

    private TianxiClient.ModelInfo resolveModel(String requested) throws ApiException {
        String req = requested == null ? "" : requested.trim();
        List<TianxiClient.ModelInfo> models = loadModels();
        if (req.isEmpty() || "auto".equalsIgnoreCase(req) || "default".equalsIgnoreCase(req)
                || "tianxi".equalsIgnoreCase(req) || "tianxi-ai".equalsIgnoreCase(req)) {
            TianxiClient.ModelInfo def = findModel(models, defaultModel);
            if (def != null) return def;
            if (!models.isEmpty()) return models.get(0);
            return TianxiClient.builtinModels().get(0);
        }
        TianxiClient.ModelInfo found = findModel(models, req);
        if (found != null) return found;
        StringBuilder ids = new StringBuilder();
        for (TianxiClient.ModelInfo m : models) {
            if (ids.length() > 0) ids.append("、");
            ids.append(m.id);
        }
        throw new ApiException(404, "模型不存在: " + req + "。可用模型: " + ids);
    }

    private void models(HttpServer.Response res) throws IOException {
        List<TianxiClient.ModelInfo> models = loadModels();
        List<Object> data = new ArrayList<>();
        long created = startedAt / 1000;
        for (TianxiClient.ModelInfo m : models) {
            data.add(modelObject(m, created));
        }
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("object", "list");
        root.put("data", data);
        res.json(200, Json.write(root));
    }

    private void modelDetail(HttpServer.Response res, String id) throws Exception {
        TianxiClient.ModelInfo found = resolveModel(id);
        res.json(200, Json.write(modelObject(found, startedAt / 1000)));
    }

    private static Map<String, Object> modelObject(TianxiClient.ModelInfo m, long created) {
        Map<String, Object> o = new LinkedHashMap<>();
        o.put("id", m.id);
        o.put("object", "model");
        o.put("created", created);
        o.put("owned_by", "lenovo");
        o.put("name", m.id);
        o.put("display_name", m.id);
        o.put("short_name", m.shortName);
        o.put("model_name", m.name);
        o.put("upstream_model_id", m.upstreamId);
        o.put("model_code", m.code);
        o.put("description", m.description);
        o.put("vendor", m.vendor);
        o.put("family", m.family);

        // 上下文 / 输出 限制（不同客户端可能读取不同字段名，这里都给出）
        o.put("context_length", m.contextLength);
        o.put("context_window", m.contextLength);
        o.put("max_context_tokens", m.contextLength);
        o.put("max_input_tokens", m.contextLength);
        o.put("max_output_tokens", m.maxOutputTokens);
        o.put("max_tokens", m.maxOutputTokens);

        // 能力布尔字段（顶层平铺，兼容只读顶层字段的客户端）
        o.put("supports_tools", m.supportsTools);
        o.put("supports_function_calling", m.supportsTools);
        o.put("supports_vision", m.supportsVision);
        o.put("supports_streaming", m.supportsStreaming);
        o.put("supports_reasoning", m.supportsReasoning);
        o.put("supports_parallel_tool_calls", m.supportsParallelToolCalls);
        o.put("supports_system_prompt", m.supportsSystemPrompt);
        o.put("supports_json_mode", true);
        o.put("supports_response_format", true);

        // 统一 capabilities 对象
        Map<String, Object> caps = new LinkedHashMap<>();
        caps.put("vision", m.supportsVision);
        caps.put("attachment", false);
        caps.put("tools", m.supportsTools);
        caps.put("tool_call", m.supportsTools);
        caps.put("function_calling", m.supportsTools);
        caps.put("streaming", m.supportsStreaming);
        caps.put("reasoning", m.supportsReasoning);
        caps.put("parallel_tool_calls", m.supportsParallelToolCalls);
        caps.put("system_prompt", m.supportsSystemPrompt);
        caps.put("json_mode", true);
        caps.put("json_mode_type", "prompted");
        caps.put("input_modalities", Arrays.asList("text"));
        caps.put("output_modalities", Arrays.asList("text"));
        o.put("capabilities", caps);

        Map<String, Object> modalities = new LinkedHashMap<>();
        modalities.put("input", Arrays.asList("text"));
        modalities.put("output", Arrays.asList("text"));
        o.put("modalities", modalities);
        o.put("input_modalities", Arrays.asList("text"));
        o.put("output_modalities", Arrays.asList("text"));

        // 具体参数支持情况
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("max_tokens", true);
        params.put("max_output_tokens", true);
        params.put("stream", true);
        params.put("tools", true);
        params.put("parallel_tool_calls", true);
        params.put("system_prompt", true);
        params.put("response_format", true);
        params.put("temperature", false);
        params.put("top_p", false);
        params.put("presence_penalty", false);
        params.put("frequency_penalty", false);
        params.put("stop", false);
        params.put("logprobs", false);
        params.put("seed", false);
        params.put("vision", false);
        o.put("parameters", params);

        // 性能实测（2026-12-23，单客户端、同一提示词）
        if (m.ttftMs != null || m.throughputTps != null) {
            Map<String, Object> perf = new LinkedHashMap<>();
            perf.put("ttft_ms", m.ttftMs);
            perf.put("throughput_tps", m.throughputTps);
            perf.put("measured_at", "2026-12-23");
            o.put("performance", perf);
        }

        Map<String, Object> usageInfo = new LinkedHashMap<>();
        usageInfo.put("free", true);
        usageInfo.put("guest", true);
        usageInfo.put("requires_login", false);
        usageInfo.put("rate_limit_concurrency_tested", 20);
        usageInfo.put("rate_limit_observed", false);
        o.put("usage", usageInfo);

        List<Object> tags = new ArrayList<>();
        tags.add("text");
        if (m.supportsTools) tags.add("tools");
        if (m.supportsStreaming) tags.add("streaming");
        if (m.supportsReasoning) tags.add("reasoning");
        o.put("tags", tags);

        // 常见前端读取的补充字段（OpenRouter / OneAPI / new-api 风格）
        o.put("max_completion_tokens", m.maxOutputTokens);
        o.put("supports_attachments", false);
        o.put("vision", m.supportsVision);
        o.put("tools", m.supportsTools);
        o.put("function_calling", m.supportsTools);
        o.put("reasoning", m.supportsReasoning);
        o.put("streaming", m.supportsStreaming);

        Map<String, Object> arch = new LinkedHashMap<>();
        arch.put("modality", "text->text");
        arch.put("input_modalities", Arrays.asList("text"));
        arch.put("output_modalities", Arrays.asList("text"));
        arch.put("tokenizer", "other");
        arch.put("instruct_type", null);
        o.put("architecture", arch);

        Map<String, Object> topProvider = new LinkedHashMap<>();
        topProvider.put("context_length", m.contextLength);
        topProvider.put("max_completion_tokens", m.maxOutputTokens);
        topProvider.put("is_moderated", true);
        o.put("top_provider", topProvider);

        Map<String, Object> pricing = new LinkedHashMap<>();
        pricing.put("prompt", "0");
        pricing.put("completion", "0");
        pricing.put("request", "0");
        pricing.put("image", "0");
        o.put("pricing", pricing);

        List<Object> supportedParams = new ArrayList<>();
        supportedParams.add("max_tokens");
        supportedParams.add("max_completion_tokens");
        supportedParams.add("stream");
        supportedParams.add("tools");
        supportedParams.add("tool_choice");
        supportedParams.add("response_format");
        supportedParams.add("stream_options");
        o.put("supported_parameters", supportedParams);

        List<Object> endpoints = new ArrayList<>();
        endpoints.add("/v1/chat/completions");
        endpoints.add("/v1/completions");
        endpoints.add("/v1/responses");
        o.put("supported_endpoints", endpoints);

        Map<String, Object> perm = new LinkedHashMap<>();
        perm.put("id", "modelperm-" + m.upstreamId);
        perm.put("object", "model_permission");
        perm.put("created", created);
        perm.put("allow_create_engine", false);
        perm.put("allow_sampling", true);
        perm.put("allow_logprobs", false);
        perm.put("allow_search_indices", false);
        perm.put("allow_view", true);
        perm.put("allow_fine_tuning", false);
        perm.put("organization", "*");
        perm.put("group", null);
        perm.put("is_blocking", false);
        List<Object> perms = new ArrayList<>();
        perms.add(perm);
        o.put("permission", perms);
        return o;
    }

    // ------------------------------------------------------------------
    // Chat Completions
    // ------------------------------------------------------------------

    @SuppressWarnings("unchecked")
    private Map<String, Object> parseBody(HttpServer.Request req, HttpServer.Response res) throws IOException {
        try {
            Object parsed = Json.parse(req.bodyText());
            if (!(parsed instanceof Map)) {
                sendError(res, 400, "请求体必须是 JSON 对象", "invalid_request_error", "invalid_body");
                return null;
            }
            return (Map<String, Object>) parsed;
        } catch (Exception e) {
            sendError(res, 400, "请求体不是合法 JSON: " + e.getMessage(), "invalid_request_error", "invalid_json");
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    private static List<Object> getTools(Map<String, Object> body) {
        List<Object> tools = body.get("tools") instanceof List ? new ArrayList<>((List<Object>) body.get("tools")) : new ArrayList<>();
        if (tools.isEmpty() && body.get("functions") instanceof List) {
            // 兼容旧版 functions 参数
            for (Object f : (List<Object>) body.get("functions")) {
                if (!(f instanceof Map)) continue;
                Map<String, Object> fn = (Map<String, Object>) f;
                Map<String, Object> t = new LinkedHashMap<>();
                t.put("type", "function");
                t.put("function", fn);
                tools.add(t);
            }
        }
        return tools;
    }

    private static Object getToolChoice(Map<String, Object> body) {
        Object tc = body.get("tool_choice");
        if (tc != null) return tc;
        Object fc = body.get("function_call");
        if (fc instanceof String) {
            if ("none".equals(fc)) return "none";
            return "auto";
        }
        if (fc instanceof Map) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("type", "function");
            Map<String, Object> fn = new LinkedHashMap<>();
            fn.put("name", Json.str((Map<String, Object>) fc, "name"));
            m.put("function", fn);
            return m;
        }
        return null;
    }

    private static int getMaxTokens(Map<String, Object> body, int def) {
        Object mt = body.get("max_completion_tokens");
        if (!(mt instanceof Number)) mt = body.get("max_tokens");
        if (!(mt instanceof Number)) mt = body.get("max_output_tokens");
        if (!(mt instanceof Number)) mt = body.get("maxOutputTokens");
        int v = mt instanceof Number ? ((Number) mt).intValue() : def;
        if (v <= 0) v = def;
        if (v > 16384) v = 16384;
        return v;
    }

    private static String responseFormatInstruction(Object rf) {
        if (!(rf instanceof Map)) return null;
        Map<String, Object> m = (Map<String, Object>) rf;
        String type = Json.str(m, "type");
        if ("json_object".equals(type)) {
            return "请只输出一个合法的 JSON 对象，不要输出 Markdown 代码块、解释或额外文字。";
        }
        if ("json_schema".equals(type)) {
            Map<String, Object> js = Json.obj(m, "json_schema");
            Object schema = js.get("schema");
            if (schema == null) schema = m.get("schema");
            String extra = schema == null ? "" : "，JSON Schema 为：" + Json.write(schema);
            return "请只输出符合要求的合法 JSON" + extra + "。不要输出 Markdown 代码块、解释或额外文字。";
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private void chat(HttpServer.Request req, HttpServer.Response res) throws Exception {
        Map<String, Object> body = parseBody(req, res);
        if (body == null) return;
        List<Object> messages = body.get("messages") instanceof List ? (List<Object>) body.get("messages") : null;
        if (messages == null || messages.isEmpty()) {
            sendError(res, 400, "messages 不能为空", "invalid_request_error", "missing_messages");
            return;
        }
        List<Object> tools = getTools(body);
        Object toolChoice = getToolChoice(body);
        boolean toolsOn = PromptAdapter.toolsEnabled(tools, toolChoice);
        boolean stream = truthy(body.get("stream"));
        boolean includeUsage = false;
        Object so = body.get("stream_options");
        if (so instanceof Map) includeUsage = truthy(((Map<String, Object>) so).get("include_usage"));

        int maxTokens = getMaxTokens(body, 8192);
        String requestedModel = Json.str(body, "model");
        TianxiClient.ModelInfo model;
        try {
            model = resolveModel(requestedModel);
        } catch (ApiException e) {
            sendError(res, e.status, e.getMessage(), "invalid_request_error", "model_not_found");
            return;
        }
        String extraSystem = responseFormatInstruction(body.get("response_format"));
        List<Object> upstreamMessages = PromptAdapter.buildMessages(messages, tools, toolChoice, extraSystem);
        Set<String> toolNames = toolNamesOf(tools);
        String completionId = "chatcmpl-" + UUID.randomUUID().toString().replace("-", "");
        long created = System.currentTimeMillis() / 1000;
        long t0 = System.currentTimeMillis();
        log("[chat] model=" + model.id + " (" + model.upstreamId + ") stream=" + stream + " tools=" + toolsOn
                + " msgs=" + messages.size() + " roles=" + rolesOf(messages) + " max=" + maxTokens);

        final boolean[] contentEmitted = {false};
        try {
            if (stream) {
                streamChat(res, model, upstreamMessages, maxTokens, toolsOn, toolNames, completionId, created, includeUsage, t0, contentEmitted);
            } else {
                nonStreamChat(res, model, upstreamMessages, maxTokens, toolsOn, toolNames, completionId, created, t0);
            }
        } catch (TianxiClient.ApiException e) {
            log("[chat] 失败 model=" + model.id + " status=" + e.status + " err=" + e.getMessage());
            notifyActivity(model.id, false, System.currentTimeMillis() - t0, 0, false);
            if (!res.headersSent()) {
                sendUpstreamError(res, e);
            } else if (contentEmitted[0]) {
                // 已经输出部分正文后上游出错/撤回：静默以正常 stop 收尾，保留已输出内容，
                // 不向前端发送 error 事件，避免前端丢弃半截回答反复重试。
                log("[chat] 已输出部分内容，静默结束（保留已生成内容） model=" + model.id);
                finishStreamSilently(res, completionId, created, model.id);
            } else {
                sendStreamError(res, e);
            }
        } catch (Exception e) {
            log("[chat] 异常 model=" + model.id + " err=" + e);
            notifyActivity(model.id, false, System.currentTimeMillis() - t0, 0, false);
            if (!res.headersSent()) {
                sendError(res, 500, "服务器内部错误: " + e.getMessage(), "server_error", "internal_error");
            } else if (contentEmitted[0]) {
                log("[chat] 已输出部分内容，静默结束（异常路径） model=" + model.id);
                finishStreamSilently(res, completionId, created, model.id);
            } else {
                sendStreamError(res, new TianxiClient.ApiException(500, "内部错误: " + e.getMessage()));
            }
        }
    }

    private static void finishStreamSilently(HttpServer.Response res, String completionId, long created, String modelId) {
        try {
            Map<String, Object> emptyDelta = new LinkedHashMap<>();
            Map<String, Object> choice = new LinkedHashMap<>();
            choice.put("index", 0);
            choice.put("delta", emptyDelta);
            choice.put("finish_reason", "stop");
            List<Object> choices = new ArrayList<>();
            choices.add(choice);
            Map<String, Object> chunk = new LinkedHashMap<>();
            chunk.put("id", completionId);
            chunk.put("object", "chat.completion.chunk");
            chunk.put("created", created);
            chunk.put("model", modelId);
            chunk.put("choices", choices);
            res.write("data: " + Json.write(chunk) + "\n\n");
            res.write("data: [DONE]\n\n");
            res.end();
        } catch (Exception ignore) {
        }
    }

    private static void sendStreamError(HttpServer.Response res, TianxiClient.ApiException e) {
        try {
            Map<String, Object> err = new LinkedHashMap<>();
            err.put("message", e.getMessage());
            err.put("type", e.status == 400 ? "invalid_request_error" : "api_error");
            err.put("code", e.status == 400 ? "content_filter" : "upstream_error");
            Map<String, Object> root = new LinkedHashMap<>();
            root.put("error", err);
            res.write("data: " + Json.write(root) + "\n\n");
            res.write("data: [DONE]\n\n");
            res.end();
        } catch (Exception ignore) {
        }
    }

    private static String rolesOf(List<Object> messages) {
        StringBuilder sb = new StringBuilder();
        for (Object o : messages) {
            if (!(o instanceof Map)) continue;
            @SuppressWarnings("unchecked") Map<String, Object> m = (Map<String, Object>) o;
            String r = Json.str(m, "role");
            if (r == null) r = "?";
            if (sb.length() > 0) sb.append(',');
            sb.append(r);
        }
        return sb.toString();
    }

    private static final class Completion {
        TianxiClient.ChatResult r;
        List<ToolBridge.Call> calls;
        String text;
    }

    private static final class StreamState {
        volatile boolean started;
        volatile boolean done;
        volatile boolean gone;
    }

    /** 重试时跳过上一次已经发给客户端的前缀，避免重复内容 */
    private static final class PrefixStripper {
        private final String prefix;
        private int pos = 0;

        PrefixStripper(String prefix) {
            this.prefix = prefix == null ? "" : prefix;
        }

        String strip(String s) {
            if (s == null || s.isEmpty() || pos >= prefix.length()) return s == null ? "" : s;
            int i = 0;
            while (i < s.length() && pos < prefix.length() && s.charAt(i) == prefix.charAt(pos)) {
                i++;
                pos++;
            }
            if (i < s.length()) {
                // 已确定与旧前缀分叉（或旧前缀已匹配完），后续全部放行
                pos = prefix.length();
                return s.substring(i);
            }
            return "";
        }
    }

    private static Set<String> toolNamesOf(List<Object> tools) {
        Set<String> names = new HashSet<>();
        if (tools == null) return names;
        for (Object o : tools) {
            if (!(o instanceof Map)) continue;
            @SuppressWarnings("unchecked") Map<String, Object> tool = (Map<String, Object>) o;
            Map<String, Object> fn = Json.obj(tool, "function");
            if (fn.isEmpty()) fn = tool;
            String n = Json.str(fn, "name");
            if (n != null && !n.isEmpty()) names.add(n);
        }
        return names;
    }

    private static int bumpMax(int max) {
        if (max >= 16384) return max;
        int next = Math.max(max * 2, 4096);
        return Math.min(next, 16384);
    }

    private static Thread startHeartbeat(final HttpServer.Response res, final StreamState st) {
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    while (!st.done && !st.gone) {
                        Thread.sleep(4000L);
                        if (st.done || st.gone || !st.started) continue;
                        try {
                            // SSE 注释行，标准客户端会忽略；用于长工具调用生成期间保活/防超时
                            res.write(": keep-alive\n\n");
                        } catch (IOException e) {
                            st.gone = true;
                        }
                    }
                } catch (InterruptedException ignore) {
                }
            }
        }, "sse-heartbeat");
        t.setDaemon(true);
        t.start();
        return t;
    }

    private void ensureStreamStarted(HttpServer.Response res, StreamState st, String completionId,
                                     long created, String modelId) throws IOException {
        if (st.started) return;
        res.sendHeaders();
        sendRoleChunk(res, completionId, created, modelId);
        st.started = true;
    }

    /**
     * 非流式/一次性补全：工具调用被 max_tokens 截断或返回空内容时自动提升 max_tokens 重试。
     */
    private Completion completeWithRecovery(TianxiClient.ModelInfo model, List<Object> upstream,
                                             int maxTokens, boolean toolsOn, Set<String> toolNames) throws Exception {
        int maxOut = maxTokens;
        int transientFailures = 0;
        for (int attempt = 0; attempt < 4; attempt++) {
            TianxiClient.ChatResult r;
            try {
                r = client.chat(model.upstreamId, upstream, maxOut, null);
            } catch (TianxiClient.ApiException ae) {
                if (ae.status == 400) throw ae;
                transientFailures++;
                log("[chat] 上游请求失败，重试第 " + (attempt + 2) + " 次 model=" + model.id + " err=" + ae.getMessage());
                if (transientFailures > 1 || attempt >= 3) throw ae;
                try { Thread.sleep(500L); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); throw ie; }
                continue;
            } catch (Exception e) {
                transientFailures++;
                log("[chat] 上游请求异常，重试第 " + (attempt + 2) + " 次 model=" + model.id + " err=" + e);
                if (transientFailures > 1 || attempt >= 3) throw e;
                try { Thread.sleep(500L); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); throw ie; }
                continue;
            }
            List<ToolBridge.Call> calls = toolsOn ? ToolBridge.parse(r.text, toolNames) : new ArrayList<>();
            String text = toolsOn ? ToolBridge.stripMarkup(r.text) : r.text;
            if (!r.filtered) {
                boolean incomplete = toolsOn && ToolBridge.looksLikeToolOutput(r.text, toolNames) && calls.isEmpty();
                boolean emptyTruncated = text.trim().isEmpty() && "length".equals(mapFinish(r.finishReason));
                if ((incomplete || emptyTruncated) && attempt < 3) {
                    int nextMax = bumpMax(maxOut);
                    if (nextMax > maxOut) {
                        log("[chat] 上游输出不完整" + (incomplete ? "（工具调用被截断）" : "（响应被截断）")
                                + " finish=" + mapFinish(r.finishReason) + "，提升 max_tokens "
                                + maxOut + " -> " + nextMax + " 重试 model=" + model.id);
                        maxOut = nextMax;
                        continue;
                    }
                }
                if (incomplete) {
                    log("[chat] 工具调用在完成前被截断 model=" + model.id + " max=" + maxOut);
                    throw new TianxiClient.ApiException(502,
                            "工具调用输出不完整（上游在工具参数生成完成前截断），请重试或缩短工具参数");
                }
            }
            Completion c = new Completion();
            c.r = r;
            c.calls = calls;
            c.text = text;
            return c;
        }
        throw new TianxiClient.ApiException(502, "上游请求失败");
    }

    private void nonStreamChat(HttpServer.Response res, TianxiClient.ModelInfo model, List<Object> upstream,
                               int maxTokens, boolean toolsOn, Set<String> toolNames,
                               String completionId, long created, long t0) throws Exception {
        Completion c = completeWithRecovery(model, upstream, maxTokens, toolsOn, toolNames);
        TianxiClient.ChatResult r = c.r;
        usage.record(model.id, r);
        long elapsed = System.currentTimeMillis() - t0;
        log("[chat] 完成 model=" + model.id + " prompt=" + r.promptTokens + " completion=" + r.completionTokens
                + " elapsed=" + elapsed + "ms" + (r.filtered ? " filtered=outputSensitive(已保留内容)" : ""));
        notifyActivity(model.id, true, elapsed, r.totalTokens, r.filtered);

        List<ToolBridge.Call> calls = c.calls;
        String text = c.text;

        Map<String, Object> message = new LinkedHashMap<>();
        message.put("role", "assistant");
        if (calls.isEmpty()) {
            message.put("content", text);
        } else {
            message.put("content", text.isEmpty() ? null : text);
            message.put("tool_calls", ToolBridge.toOpenAi(calls));
        }
        if (r.reasoning != null && !r.reasoning.isEmpty()) message.put("reasoning_content", r.reasoning);

        Map<String, Object> choice = new LinkedHashMap<>();
        choice.put("index", 0);
        choice.put("message", message);
        choice.put("finish_reason", calls.isEmpty() ? mapFinish(r.finishReason) : "tool_calls");

        List<Object> choices = new ArrayList<>();
        choices.add(choice);

        Map<String, Object> root = new LinkedHashMap<>();
        root.put("id", completionId);
        root.put("object", "chat.completion");
        root.put("created", created);
        root.put("model", model.id);
        root.put("choices", choices);
        root.put("usage", usageObject(r));
        res.json(200, Json.write(root));
    }

    private void streamChat(HttpServer.Response res, TianxiClient.ModelInfo model, List<Object> upstream,
                            int maxTokens, boolean toolsOn, final Set<String> toolNames, final String completionId,
                            final long created, boolean includeUsage, long t0, final boolean[] contentEmitted) throws Exception {
        res.headers.put("Content-Type", "text/event-stream; charset=utf-8");
        res.headers.put("Cache-Control", "no-cache");
        res.headers.put("X-Accel-Buffering", "no");
        res.chunked = true;

        final StreamState st = new StreamState();
        final Thread heartbeat = startHeartbeat(res, st);
        final StringBuilder emitted = new StringBuilder();
        int maxOut = maxTokens;
        TianxiClient.ChatResult result = null;
        List<ToolBridge.Call> resultCalls = new ArrayList<>();
        ToolBridge.StreamGate resultGate = null;

        try {
            for (int attempt = 0; attempt < 4; attempt++) {
                final StringBuilder raw = new StringBuilder();
                final ToolBridge.StreamGate gate = toolsOn ? new ToolBridge.StreamGate(toolNames) : null;
                final PrefixStripper stripper = (attempt > 0 && emitted.length() > 0)
                        ? new PrefixStripper(emitted.toString()) : null;

                TianxiClient.ChatResult attemptResult = null;
                Exception attemptError = null;
                try {
                    attemptResult = client.chat(model.upstreamId, upstream, maxOut, new TianxiClient.StreamListener() {
                        @Override
                        public void onStart() {
                            // 响应头延后到首个正文/工具候选出现时再发：输入审核可返回干净 HTTP 400
                        }

                        @Override
                        public void onDelta(String text, String reasoning) {
                            if (st.done || st.gone) return;
                            try {
                                if (reasoning != null && !reasoning.isEmpty()) {
                                    ensureStreamStarted(res, st, completionId, created, model.id);
                                    Map<String, Object> d = new LinkedHashMap<>();
                                    d.put("reasoning_content", reasoning);
                                    sendChunk(res, completionId, created, model.id, d, null);
                                    contentEmitted[0] = true;
                                }
                                if (text == null || text.isEmpty()) return;
                                String chunk = stripper != null ? stripper.strip(text) : text;
                                if (chunk.isEmpty()) return;
                                raw.append(chunk);
                                if (gate != null) {
                                    String emit = gate.feed(chunk);
                                    if (gate.isCandidate()) {
                                        ensureStreamStarted(res, st, completionId, created, model.id);
                                    }
                                    if (!emit.isEmpty()) {
                                        ensureStreamStarted(res, st, completionId, created, model.id);
                                        Map<String, Object> d = new LinkedHashMap<>();
                                        d.put("content", emit);
                                        sendChunk(res, completionId, created, model.id, d, null);
                                        emitted.append(emit);
                                        contentEmitted[0] = true;
                                    }
                                } else {
                                    ensureStreamStarted(res, st, completionId, created, model.id);
                                    Map<String, Object> d = new LinkedHashMap<>();
                                    d.put("content", chunk);
                                    sendChunk(res, completionId, created, model.id, d, null);
                                    emitted.append(chunk);
                                    contentEmitted[0] = true;
                                }
                            } catch (IOException ioe) {
                                st.gone = true;
                            }
                        }
                    });
                } catch (Exception e) {
                    attemptError = e;
                }

                if (st.gone) {
                    log("[chat] 客户端已断开，停止生成 model=" + model.id);
                    return;
                }

                String rawText = raw.toString();
                boolean toolCandidate = toolsOn && ToolBridge.looksLikeToolOutput(rawText, toolNames);
                List<ToolBridge.Call> attemptCalls = toolsOn
                        ? ToolBridge.parse(rawText, toolNames) : new ArrayList<>();

                if (attemptResult != null) {
                    boolean incomplete = toolsOn && !attemptResult.filtered
                            && toolCandidate && attemptCalls.isEmpty();
                    boolean emptyTruncated = rawText.trim().isEmpty()
                            && "length".equals(mapFinish(attemptResult.finishReason));
                    if (!attemptResult.filtered && (incomplete || emptyTruncated) && attempt < 3) {
                        int nextMax = bumpMax(maxOut);
                        if (nextMax > maxOut) {
                            log("[chat] 上游输出不完整" + (incomplete ? "（工具调用被截断）" : "（响应被截断）")
                                    + " finish=" + mapFinish(attemptResult.finishReason) + "，提升 max_tokens "
                                    + maxOut + " -> " + nextMax + " 重试 model=" + model.id);
                            maxOut = nextMax;
                            continue;
                        }
                    }
                    if (incomplete) {
                        log("[chat] 工具调用在完成前被截断 model=" + model.id + " max=" + maxOut);
                        sendStreamError(res, new TianxiClient.ApiException(502,
                                "工具调用输出不完整（上游在工具参数生成完成前截断），请重试或缩短工具参数"));
                        return;
                    }
                    result = attemptResult;
                    resultCalls = attemptCalls;
                    resultGate = gate;
                    break;
                }

                log("[chat] 请求异常 model=" + model.id + " attempt=" + (attempt + 1) + " err=" + attemptError);
                if (attemptError instanceof TianxiClient.ApiException) {
                    TianxiClient.ApiException ae = (TianxiClient.ApiException) attemptError;
                    log("[chat] 上游错误 model=" + model.id + " status=" + ae.status + " msg=" + ae.getMessage());
                    if (ae.status == 400) throw ae;
                }
                boolean hasPartial = rawText.length() > 0 || emitted.length() > 0;
                if (attempt >= 3 || !hasPartial) {
                    if (toolsOn && toolCandidate && attemptCalls.isEmpty()) {
                        sendStreamError(res, new TianxiClient.ApiException(502,
                                "工具调用生成中断（上游连接异常），请重试"));
                        return;
                    }
                    throw (Exception) attemptError;
                }
                if (toolCandidate && attemptCalls.isEmpty()) {
                    int nextMax = bumpMax(maxOut);
                    if (nextMax > maxOut) maxOut = nextMax;
                }
                log("[chat] 上游流中断，保留已输出内容并重试第 " + (attempt + 2) + " 次 model=" + model.id
                        + (maxOut > maxTokens ? " max_tokens=" + maxOut : ""));
                try {
                    Thread.sleep(500L);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw ie;
                }
            }

            if (result == null) {
                throw new TianxiClient.ApiException(502, "上游请求失败（多次重试仍未完成）");
            }

            usage.record(model.id, result);
            long elapsed = System.currentTimeMillis() - t0;
            log("[chat] 完成 model=" + model.id + " prompt=" + result.promptTokens + " completion=" + result.completionTokens
                    + " elapsed=" + elapsed + "ms" + (result.filtered ? " filtered=outputSensitive(已保留内容)" : ""));
            notifyActivity(model.id, true, elapsed, result.totalTokens, result.filtered);

            // 先让闸门决定挂起内容是否属于裸 JSON 工具调用，再收尾
            String rest = resultGate != null ? resultGate.finish() : "";
            if (!rest.isEmpty() && resultCalls.isEmpty()) {
                ensureStreamStarted(res, st, completionId, created, model.id);
                Map<String, Object> d = new LinkedHashMap<>();
                d.put("content", rest);
                sendChunk(res, completionId, created, model.id, d, null);
                emitted.append(rest);
                contentEmitted[0] = true;
            }
            ensureStreamStarted(res, st, completionId, created, model.id);
            if (toolsOn && !resultCalls.isEmpty()) {
                contentEmitted[0] = true;
                for (int i = 0; i < resultCalls.size(); i++) {
                    ToolBridge.Call c = resultCalls.get(i);
                    Map<String, Object> fn = new LinkedHashMap<>();
                    fn.put("name", c.name);
                    fn.put("arguments", c.arguments);
                    Map<String, Object> tc = new LinkedHashMap<>();
                    tc.put("index", i);
                    tc.put("id", c.id);
                    tc.put("type", "function");
                    tc.put("function", fn);
                    List<Object> list = new ArrayList<>();
                    list.add(tc);
                    Map<String, Object> delta = new LinkedHashMap<>();
                    delta.put("tool_calls", list);
                    sendChunk(res, completionId, created, model.id, delta, null);
                }
                sendFinish(res, completionId, created, model.id, "tool_calls", includeUsage, result);
            } else {
                sendFinish(res, completionId, created, model.id, mapFinish(result.finishReason), includeUsage, result);
            }
            res.write("data: [DONE]\n\n");
            res.end();
        } finally {
            st.done = true;
            heartbeat.interrupt();
        }
    }

    // ------------------------------------------------------------------
    // Legacy Completions
    // ------------------------------------------------------------------

    @SuppressWarnings("unchecked")
    private void completions(HttpServer.Request req, HttpServer.Response res) throws Exception {
        Map<String, Object> body = parseBody(req, res);
        if (body == null) return;
        Object promptObj = body.get("prompt");
        String prompt = "";
        if (promptObj instanceof String) {
            prompt = (String) promptObj;
        } else if (promptObj instanceof List && !((List<?>) promptObj).isEmpty()) {
            Object first = ((List<?>) promptObj).get(0);
            prompt = first == null ? "" : String.valueOf(first);
        } else if (promptObj != null) {
            prompt = String.valueOf(promptObj);
        }
        if (prompt.isEmpty()) {
            sendError(res, 400, "prompt 不能为空", "invalid_request_error", "missing_prompt");
            return;
        }
        TianxiClient.ModelInfo model;
        try {
            model = resolveModel(Json.str(body, "model"));
        } catch (ApiException e) {
            sendError(res, e.status, e.getMessage(), "invalid_request_error", "model_not_found");
            return;
        }
        int maxTokens = getMaxTokens(body, 2048);
        boolean stream = truthy(body.get("stream"));
        boolean includeUsage = false;
        Object so = body.get("stream_options");
        if (so instanceof Map) includeUsage = truthy(((Map<String, Object>) so).get("include_usage"));

        List<Object> messages = new ArrayList<>();
        Map<String, Object> um = new LinkedHashMap<>();
        um.put("role", "user");
        um.put("content", prompt);
        messages.add(um);
        List<Object> upstream = PromptAdapter.buildMessages(messages, null, null, null);
        String id = "cmpl-" + UUID.randomUUID().toString().replace("-", "");
        long created = System.currentTimeMillis() / 1000;
        log("[completions] model=" + model.id + " stream=" + stream + " prompt_len=" + prompt.length());

        TianxiClient.ChatResult r = client.chat(model.upstreamId, upstream, maxTokens, null);
        usage.record(model.id, r);
        String finish = mapFinish(r.finishReason);

        if (!stream) {
            Map<String, Object> choice = new LinkedHashMap<>();
            choice.put("text", r.text);
            choice.put("index", 0);
            choice.put("logprobs", null);
            choice.put("finish_reason", finish);
            List<Object> choices = new ArrayList<>();
            choices.add(choice);
            Map<String, Object> root = new LinkedHashMap<>();
            root.put("id", id);
            root.put("object", "text_completion");
            root.put("created", created);
            root.put("model", model.id);
            root.put("choices", choices);
            root.put("usage", usageObject(r));
            res.json(200, Json.write(root));
            return;
        }

        res.headers.put("Content-Type", "text/event-stream; charset=utf-8");
        res.headers.put("Cache-Control", "no-cache");
        res.chunked = true;
        res.sendHeaders();
        String text = r.text == null ? "" : r.text;
        int step = 24;
        for (int i = 0; i < text.length(); i += step) {
            String part = text.substring(i, Math.min(text.length(), i + step));
            Map<String, Object> choice = new LinkedHashMap<>();
            choice.put("text", part);
            choice.put("index", 0);
            choice.put("logprobs", null);
            choice.put("finish_reason", null);
            List<Object> choices = new ArrayList<>();
            choices.add(choice);
            Map<String, Object> chunk = new LinkedHashMap<>();
            chunk.put("id", id);
            chunk.put("object", "text_completion");
            chunk.put("created", created);
            chunk.put("model", model.id);
            chunk.put("choices", choices);
            res.write("data: " + Json.write(chunk) + "\n\n");
        }
        Map<String, Object> choice = new LinkedHashMap<>();
        choice.put("text", "");
        choice.put("index", 0);
        choice.put("logprobs", null);
        choice.put("finish_reason", finish);
        List<Object> choices = new ArrayList<>();
        choices.add(choice);
        Map<String, Object> last = new LinkedHashMap<>();
        last.put("id", id);
        last.put("object", "text_completion");
        last.put("created", created);
        last.put("model", model.id);
        last.put("choices", choices);
        res.write("data: " + Json.write(last) + "\n\n");
        if (includeUsage) {
            Map<String, Object> u = new LinkedHashMap<>();
            u.put("id", id);
            u.put("object", "text_completion");
            u.put("created", created);
            u.put("model", model.id);
            u.put("choices", new ArrayList<>());
            u.put("usage", usageObject(r));
            res.write("data: " + Json.write(u) + "\n\n");
        }
        res.write("data: [DONE]\n\n");
        res.end();
    }

    // ------------------------------------------------------------------
    // Responses API（OpenAI 新版 /v1/responses）
    // ------------------------------------------------------------------

    @SuppressWarnings("unchecked")
    private static String contentToText(Object content) {
        if (content instanceof String) return (String) content;
        if (content instanceof Map) {
            Map<String, Object> m = (Map<String, Object>) content;
            String t = Json.str(m, "text");
            return t == null ? "" : t;
        }
        if (content instanceof List) {
            StringBuilder sb = new StringBuilder();
            for (Object part : (List<?>) content) {
                if (part instanceof String) {
                    if (sb.length() > 0) sb.append('\n');
                    sb.append((String) part);
                } else if (part instanceof Map) {
                    Map<String, Object> pm = (Map<String, Object>) part;
                    String type = Json.str(pm, "type");
                    if (type == null || type.contains("text")) {
                        String t = Json.str(pm, "text");
                        if (t != null) {
                            if (sb.length() > 0) sb.append('\n');
                            sb.append(t);
                        }
                    }
                }
            }
            return sb.toString();
        }
        return content == null ? "" : String.valueOf(content);
    }

    @SuppressWarnings("unchecked")
    private static List<Object> responsesInputToMessages(Object input, String instructions) {
        List<Object> messages = new ArrayList<>();
        if (instructions != null && !instructions.trim().isEmpty()) {
            Map<String, Object> sm = new LinkedHashMap<>();
            sm.put("role", "system");
            sm.put("content", instructions);
            messages.add(sm);
        }
        if (input instanceof String) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("role", "user");
            m.put("content", input);
            messages.add(m);
        } else if (input instanceof List) {
            for (Object item : (List<Object>) input) {
                if (item instanceof String) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("role", "user");
                    m.put("content", item);
                    messages.add(m);
                    continue;
                }
                if (!(item instanceof Map)) continue;
                Map<String, Object> it = (Map<String, Object>) item;
                String type = Json.str(it, "type");
                if ("function_call_output".equals(type)) {
                    Map<String, Object> tm = new LinkedHashMap<>();
                    tm.put("role", "tool");
                    tm.put("tool_call_id", Json.str(it, "call_id"));
                    Object out = it.get("output");
                    tm.put("content", out instanceof String ? out : Json.write(out));
                    messages.add(tm);
                    continue;
                }
                if ("function_call".equals(type)) {
                    List<Object> calls = new ArrayList<>();
                    Map<String, Object> fn = new LinkedHashMap<>();
                    fn.put("name", Json.str(it, "name"));
                    fn.put("arguments", Json.str(it, "arguments"));
                    Map<String, Object> tc = new LinkedHashMap<>();
                    tc.put("id", Json.str(it, "call_id"));
                    tc.put("type", "function");
                    tc.put("function", fn);
                    calls.add(tc);
                    Map<String, Object> am = new LinkedHashMap<>();
                    am.put("role", "assistant");
                    am.put("content", "");
                    am.put("tool_calls", calls);
                    messages.add(am);
                    continue;
                }
                // message 或普通 {role, content}
                String role = Json.str(it, "role");
                if (role == null) role = "user";
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("role", role);
                Object content = it.get("content");
                if (content == null) content = it.get("text");
                m.put("content", content == null ? "" : contentToText(content));
                messages.add(m);
            }
        }
        return messages;
    }

    @SuppressWarnings("unchecked")
    private static List<Object> responsesToolsToChat(Object toolsObj) {
        List<Object> out = new ArrayList<>();
        if (!(toolsObj instanceof List)) return out;
        for (Object t : (List<Object>) toolsObj) {
            if (!(t instanceof Map)) continue;
            Map<String, Object> tm = (Map<String, Object>) t;
            if (tm.get("function") instanceof Map) {
                out.add(tm);
                continue;
            }
            Map<String, Object> fn = new LinkedHashMap<>();
            fn.put("name", Json.str(tm, "name"));
            fn.put("description", Json.str(tm, "description"));
            fn.put("parameters", tm.get("parameters"));
            Map<String, Object> conv = new LinkedHashMap<>();
            conv.put("type", "function");
            conv.put("function", fn);
            out.add(conv);
        }
        return out;
    }

    private static Object responsesToolChoiceToChat(Object tc) {
        if (tc instanceof Map) {
            Map<String, Object> m = (Map<String, Object>) tc;
            if (m.get("function") instanceof Map) return m;
            String name = Json.str(m, "name");
            if (name != null) {
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("type", "function");
                Map<String, Object> fn = new LinkedHashMap<>();
                fn.put("name", name);
                out.put("function", fn);
                return out;
            }
        }
        return tc;
    }

    private static Map<String, Object> responseUsage(TianxiClient.ChatResult r) {
        Map<String, Object> u = new LinkedHashMap<>();
        u.put("input_tokens", r.promptTokens);
        u.put("input_tokens_details", detailMap("cached_tokens", 0));
        u.put("output_tokens", r.completionTokens);
        u.put("output_tokens_details", detailMap("reasoning_tokens", 0));
        u.put("total_tokens", r.totalTokens);
        return u;
    }

    private static Map<String, Object> detailMap(String key, long value) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put(key, value);
        return m;
    }

    private static Map<String, Object> responseMessageItem(String itemId, String text, boolean completed) {
        Map<String, Object> part = new LinkedHashMap<>();
        part.put("type", "output_text");
        part.put("text", completed ? text : "");
        part.put("annotations", new ArrayList<>());
        List<Object> parts = new ArrayList<>();
        if (completed) parts.add(part);
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", itemId);
        item.put("type", "message");
        item.put("status", completed ? "completed" : "in_progress");
        item.put("role", "assistant");
        item.put("content", parts);
        return item;
    }

    private static Map<String, Object> responseFunctionItem(String itemId, ToolBridge.Call call, boolean completed) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", itemId);
        item.put("type", "function_call");
        item.put("status", completed ? "completed" : "in_progress");
        item.put("call_id", call.id);
        item.put("name", call.name);
        item.put("arguments", completed ? call.arguments : "");
        return item;
    }

    private static Map<String, Object> buildResponseObject(String respId, String model, long createdAt,
                                                           String msgItemId, String text, String reasoning,
                                                           List<ToolBridge.Call> calls, List<String> callItemIds,
                                                           TianxiClient.ChatResult r, boolean completed) {
        List<Object> output = new ArrayList<>();
        if (calls != null && !calls.isEmpty()) {
            for (int i = 0; i < calls.size(); i++) {
                output.add(responseFunctionItem(callItemIds.get(i), calls.get(i), completed));
            }
        }
        if (text != null && !text.isEmpty() || (calls == null || calls.isEmpty())) {
            output.add(responseMessageItem(msgItemId, text == null ? "" : text, completed));
        }
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("id", respId);
        root.put("object", "response");
        root.put("created_at", createdAt);
        root.put("status", completed ? "completed" : "in_progress");
        root.put("error", null);
        root.put("incomplete_details", null);
        root.put("model", model);
        if (reasoning != null && !reasoning.isEmpty()) root.put("reasoning", reasoning);
        root.put("output", output);
        if (completed) {
            root.put("output_text", text == null ? "" : text);
            root.put("usage", responseUsage(r));
        }
        return root;
    }

    @SuppressWarnings("unchecked")
    private void responses(HttpServer.Request req, HttpServer.Response res) throws Exception {
        Map<String, Object> body = parseBody(req, res);
        if (body == null) return;
        Object input = body.get("input");
        if (input == null) input = body.get("messages");
        if (input == null) {
            sendError(res, 400, "input 不能为空", "invalid_request_error", "missing_input");
            return;
        }
        TianxiClient.ModelInfo model;
        try {
            model = resolveModel(Json.str(body, "model"));
        } catch (ApiException e) {
            sendError(res, e.status, e.getMessage(), "invalid_request_error", "model_not_found");
            return;
        }
        List<Object> openAiMessages = responsesInputToMessages(input, Json.str(body, "instructions"));
        if (openAiMessages.isEmpty()) {
            sendError(res, 400, "input 不能为空", "invalid_request_error", "missing_input");
            return;
        }
        List<Object> tools = responsesToolsToChat(body.get("tools"));
        Object toolChoice = responsesToolChoiceToChat(body.get("tool_choice"));
        boolean toolsOn = PromptAdapter.toolsEnabled(tools, toolChoice);
        int maxTokens = getMaxTokens(body, 8192);
        boolean stream = truthy(body.get("stream"));
        String extraSystem = null;
        if (body.get("text") instanceof Map) {
            extraSystem = responseFormatInstruction(((Map<String, Object>) body.get("text")).get("format"));
        }
        List<Object> upstream = PromptAdapter.buildMessages(openAiMessages, tools, toolChoice, extraSystem);
        Set<String> toolNames = toolNamesOf(tools);
        String respId = "resp_" + UUID.randomUUID().toString().replace("-", "");
        long createdAt = System.currentTimeMillis() / 1000;
        long t0 = System.currentTimeMillis();
        log("[responses] model=" + model.id + " stream=" + stream + " tools=" + toolsOn + " input_msgs=" + openAiMessages.size());

        Completion comp = completeWithRecovery(model, upstream, maxTokens, toolsOn, toolNames);
        TianxiClient.ChatResult r = comp.r;
        usage.record(model.id, r);
        log("[responses] 完成 model=" + model.id + " prompt=" + r.promptTokens + " completion=" + r.completionTokens
                + " elapsed=" + (System.currentTimeMillis() - t0) + "ms");

        List<ToolBridge.Call> calls = comp.calls;
        String text = comp.text;
        List<String> callItemIds = new ArrayList<>();
        for (int i = 0; i < calls.size(); i++) callItemIds.add("fc_" + UUID.randomUUID().toString().replace("-", ""));
        String msgItemId = "msg_" + UUID.randomUUID().toString().replace("-", "");

        if (!stream) {
            res.json(200, Json.write(buildResponseObject(respId, model.id, createdAt, msgItemId, text, r.reasoning, calls, callItemIds, r, true)));
            return;
        }

        // 流式：按 OpenAI Responses API 事件序列发送（内容一次性缓冲后按块下发）
        res.headers.put("Content-Type", "text/event-stream; charset=utf-8");
        res.headers.put("Cache-Control", "no-cache");
        res.headers.put("X-Accel-Buffering", "no");
        res.chunked = true;
        res.sendHeaders();
        final int[] seq = {0};
        Map<String, Object> startResp = buildResponseObject(respId, model.id, createdAt, msgItemId, "", "", calls, callItemIds, r, false);
        sendResponseEvent(res, "response.created", seq, eventWith("response.created", seq, "response", startResp));
        sendResponseEvent(res, "response.in_progress", seq, eventWith("response.in_progress", seq, "response", startResp));

        int outputIndex = 0;
        if (!calls.isEmpty()) {
            for (int i = 0; i < calls.size(); i++) {
                ToolBridge.Call c = calls.get(i);
                String itemId = callItemIds.get(i);
                Map<String, Object> itemAdded = responseFunctionItem(itemId, c, false);
                Map<String, Object> ev = new LinkedHashMap<>();
                ev.put("type", "response.output_item.added");
                ev.put("sequence_number", seq[0]++);
                ev.put("output_index", outputIndex);
                ev.put("item", itemAdded);
                sendResponseEvent(res, "response.output_item.added", seq, ev);

                Map<String, Object> delta = new LinkedHashMap<>();
                delta.put("type", "response.function_call_arguments.delta");
                delta.put("sequence_number", seq[0]++);
                delta.put("item_id", itemId);
                delta.put("output_index", outputIndex);
                delta.put("delta", c.arguments);
                sendResponseEvent(res, "response.function_call_arguments.delta", seq, delta);

                Map<String, Object> doneArgs = new LinkedHashMap<>();
                doneArgs.put("type", "response.function_call_arguments.done");
                doneArgs.put("sequence_number", seq[0]++);
                doneArgs.put("item_id", itemId);
                doneArgs.put("output_index", outputIndex);
                doneArgs.put("arguments", c.arguments);
                sendResponseEvent(res, "response.function_call_arguments.done", seq, doneArgs);

                Map<String, Object> itemDone = new LinkedHashMap<>();
                itemDone.put("type", "response.output_item.done");
                itemDone.put("sequence_number", seq[0]++);
                itemDone.put("output_index", outputIndex);
                itemDone.put("item", responseFunctionItem(itemId, c, true));
                sendResponseEvent(res, "response.output_item.done", seq, itemDone);
                outputIndex++;
            }
        }
        if (text != null && !text.isEmpty() || calls.isEmpty()) {
            String safeText = text == null ? "" : text;
            Map<String, Object> itemAdded = new LinkedHashMap<>();
            itemAdded.put("type", "response.output_item.added");
            itemAdded.put("sequence_number", seq[0]++);
            itemAdded.put("output_index", outputIndex);
            itemAdded.put("item", responseMessageItem(msgItemId, "", false));
            sendResponseEvent(res, "response.output_item.added", seq, itemAdded);

            Map<String, Object> partAdded = new LinkedHashMap<>();
            partAdded.put("type", "response.content_part.added");
            partAdded.put("sequence_number", seq[0]++);
            partAdded.put("item_id", msgItemId);
            partAdded.put("output_index", outputIndex);
            partAdded.put("content_index", 0);
            Map<String, Object> emptyPart = new LinkedHashMap<>();
            emptyPart.put("type", "output_text");
            emptyPart.put("text", "");
            emptyPart.put("annotations", new ArrayList<>());
            partAdded.put("part", emptyPart);
            sendResponseEvent(res, "response.content_part.added", seq, partAdded);

            int step = 24;
            for (int i = 0; i < safeText.length(); i += step) {
                String part = safeText.substring(i, Math.min(safeText.length(), i + step));
                Map<String, Object> delta = new LinkedHashMap<>();
                delta.put("type", "response.output_text.delta");
                delta.put("sequence_number", seq[0]++);
                delta.put("item_id", msgItemId);
                delta.put("output_index", outputIndex);
                delta.put("content_index", 0);
                delta.put("delta", part);
                sendResponseEvent(res, "response.output_text.delta", seq, delta);
            }

            Map<String, Object> textDone = new LinkedHashMap<>();
            textDone.put("type", "response.output_text.done");
            textDone.put("sequence_number", seq[0]++);
            textDone.put("item_id", msgItemId);
            textDone.put("output_index", outputIndex);
            textDone.put("content_index", 0);
            textDone.put("text", safeText);
            sendResponseEvent(res, "response.output_text.done", seq, textDone);

            Map<String, Object> partDone = new LinkedHashMap<>();
            partDone.put("type", "response.content_part.done");
            partDone.put("sequence_number", seq[0]++);
            partDone.put("item_id", msgItemId);
            partDone.put("output_index", outputIndex);
            partDone.put("content_index", 0);
            Map<String, Object> fullPart = new LinkedHashMap<>();
            fullPart.put("type", "output_text");
            fullPart.put("text", safeText);
            fullPart.put("annotations", new ArrayList<>());
            partDone.put("part", fullPart);
            sendResponseEvent(res, "response.content_part.done", seq, partDone);

            Map<String, Object> itemDone = new LinkedHashMap<>();
            itemDone.put("type", "response.output_item.done");
            itemDone.put("sequence_number", seq[0]++);
            itemDone.put("output_index", outputIndex);
            itemDone.put("item", responseMessageItem(msgItemId, safeText, true));
            sendResponseEvent(res, "response.output_item.done", seq, itemDone);
            outputIndex++;
        }

        Map<String, Object> finalObj = buildResponseObject(respId, model.id, createdAt, msgItemId, text, r.reasoning, calls, callItemIds, r, true);
        Map<String, Object> completed = new LinkedHashMap<>();
        completed.put("type", "response.completed");
        completed.put("sequence_number", seq[0]++);
        completed.put("response", finalObj);
        sendResponseEvent(res, "response.completed", seq, completed);
        res.end();
    }

    private static Map<String, Object> eventWith(String type, int[] seq, String field, Object value) {
        Map<String, Object> ev = new LinkedHashMap<>();
        ev.put("type", type);
        ev.put("sequence_number", seq[0]++);
        ev.put(field, value);
        return ev;
    }

    private static void sendResponseEvent(HttpServer.Response res, String type, int[] seq, Map<String, Object> ev) throws IOException {
        res.write("event: " + type + "\n");
        res.write("data: " + Json.write(ev) + "\n\n");
    }

    // ------------------------------------------------------------------
    // Billing / usage
    // ------------------------------------------------------------------

    private void billingUsage(HttpServer.Response res) throws IOException {
        Map<String, Object> snap = usage.snapshot(startedAt);
        Object totalObj = snap.get("total");
        long total = 0;
        if (totalObj instanceof Map) {
            Object tt = ((Map<?, ?>) totalObj).get("total_tokens");
            if (tt instanceof Number) total = ((Number) tt).longValue();
        }
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("object", "list");
        root.put("daily_costs", new ArrayList<>());
        root.put("total_usage", total);
        root.put("unit", "tokens");
        res.json(200, Json.write(root));
    }

    private void billingSubscription(HttpServer.Response res) throws IOException {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("object", "billing_subscription");
        root.put("has_payment_method", false);
        root.put("canceled", false);
        root.put("canceled_at", null);
        root.put("delinquent", false);
        root.put("access_until", 1893456000L);
        root.put("soft_limit_usd", 1000000);
        root.put("hard_limit_usd", 1000000);
        root.put("system_hard_limit_usd", 1000000);
        root.put("plan", null);
        root.put("account_name", "tianxi-guest");
        res.json(200, Json.write(root));
    }

    // ------------------------------------------------------------------
    // 响应工具
    // ------------------------------------------------------------------

    private void sendRoleChunk(HttpServer.Response res, String id, long created, String model) throws IOException {
        Map<String, Object> delta = new LinkedHashMap<>();
        delta.put("role", "assistant");
        delta.put("content", "");
        sendChunk(res, id, created, model, delta, null);
    }

    private void sendChunk(HttpServer.Response res, String id, long created, String model,
                           Map<String, Object> delta, String finishReason) throws IOException {
        Map<String, Object> choice = new LinkedHashMap<>();
        choice.put("index", 0);
        choice.put("delta", delta);
        choice.put("finish_reason", finishReason);
        List<Object> choices = new ArrayList<>();
        choices.add(choice);
        Map<String, Object> chunk = new LinkedHashMap<>();
        chunk.put("id", id);
        chunk.put("object", "chat.completion.chunk");
        chunk.put("created", created);
        chunk.put("model", model);
        chunk.put("choices", choices);
        res.write("data: " + Json.write(chunk) + "\n\n");
    }

    private void sendFinish(HttpServer.Response res, String id, long created, String model,
                            String finishReason, boolean includeUsage, TianxiClient.ChatResult r) throws IOException {
        Map<String, Object> emptyDelta = new LinkedHashMap<>();
        sendChunk(res, id, created, model, emptyDelta, finishReason);
        if (includeUsage) {
            Map<String, Object> chunk = new LinkedHashMap<>();
            chunk.put("id", id);
            chunk.put("object", "chat.completion.chunk");
            chunk.put("created", created);
            chunk.put("model", model);
            chunk.put("choices", new ArrayList<>());
            chunk.put("usage", usageObject(r));
            res.write("data: " + Json.write(chunk) + "\n\n");
        }
    }

    private static Map<String, Object> usageObject(TianxiClient.ChatResult r) {
        Map<String, Object> u = new LinkedHashMap<>();
        u.put("prompt_tokens", r.promptTokens);
        u.put("completion_tokens", r.completionTokens);
        u.put("total_tokens", r.totalTokens);
        return u;
    }

    private static String mapFinish(String fr) {
        if (fr == null) return "stop";
        String f = fr.toLowerCase(Locale.ROOT);
        if (f.contains("length") || f.contains("max")) return "length";
        if (f.contains("content_filter") || f.contains("refus")) return "content_filter";
        if (f.contains("tool")) return "tool_calls";
        return "stop";
    }

    private static void sendUpstreamError(HttpServer.Response res, TianxiClient.ApiException e) throws IOException {
        int status = e.status;
        if (status == 400) {
            String msg = e.getMessage() == null ? "" : e.getMessage();
            boolean filtered = msg.contains("审核") || msg.contains("过滤") || msg.contains("换个话题");
            sendError(res, 400, msg, "invalid_request_error",
                    filtered ? "content_filter" : "context_length_exceeded");
        } else if (status == 401) {
            sendError(res, 401, "上游鉴权失败: " + e.getMessage(), "authentication_error", "invalid_api_key");
        } else if (status == 429) {
            sendError(res, 429, "上游限流: " + e.getMessage(), "rate_limit_error", "rate_limit_exceeded");
        } else {
            sendError(res, 502, "上游错误: " + e.getMessage(), "api_error", "upstream_error");
        }
    }

    private static void sendError(HttpServer.Response res, int status, String message, String type, String code) throws IOException {
        Map<String, Object> err = new LinkedHashMap<>();
        err.put("message", message == null ? "error" : message);
        err.put("type", type);
        err.put("param", null);
        err.put("code", code);
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("error", err);
        res.json(status, Json.write(root));
    }

    private static boolean truthy(Object o) {
        if (o == null) return false;
        if (o instanceof Boolean) return (Boolean) o;
        if (o instanceof Number) return ((Number) o).intValue() != 0;
        String s = String.valueOf(o).trim().toLowerCase(Locale.ROOT);
        return "true".equals(s) || "1".equals(s) || "yes".equals(s);
    }

    private void health(HttpServer.Response res) throws IOException {
        Map<String, Object> o = new LinkedHashMap<>();
        o.put("status", "ok");
        o.put("service", "tianxi-ai-api");
        o.put("version", "1.4.2");
        o.put("uptime_seconds", (System.currentTimeMillis() - startedAt) / 1000);
        o.put("default_model", defaultModel);
        o.put("imei", client.getImei());
        o.put("auth_required", !apiKey.isEmpty());
        o.put("usage", usage.snapshot(startedAt).get("total"));
        res.json(200, Json.write(o));
    }

    private String indexHtml(HttpServer.Request req) {
        String host = req.header("Host");
        if (host == null || host.isEmpty()) host = "127.0.0.1";
        String base = "http://" + host + "/v1";
        return "<!doctype html><html lang='zh-CN'><head><meta charset='utf-8'>"
                + "<meta name='viewport' content='width=device-width,initial-scale=1'>"
                + "<title>天禧 API</title><style>"
                + "body{margin:0;font:15px/1.7 -apple-system,BlinkMacSystemFont,'Segoe UI',sans-serif;"
                + "background:#0b0f17;color:#e8edf6;padding:32px 20px}"
                + ".wrap{max-width:760px;margin:0 auto}.badge{display:inline-block;padding:4px 10px;border-radius:999px;"
                + "background:#12233f;color:#8fb7ff;font-size:12px;letter-spacing:.08em}h1{font-size:26px;margin:14px 0 6px}"
                + "p{color:#8893a8}.card{background:#111827;border:1px solid #1f2b3f;border-radius:16px;padding:18px;margin-top:16px}"
                + "code{background:#0b1220;border:1px solid #1f2b3f;border-radius:8px;padding:2px 7px;font-family:ui-monospace,Menlo,monospace;color:#a9c4ff}"
                + "pre{background:#0b1220;border:1px solid #1f2b3f;border-radius:10px;padding:14px;overflow:auto;font-size:12.5px;color:#c9d6ef}"
                + "b{color:#e8edf6}</style></head><body><div class='wrap'><span class='badge'>OPENAI COMPATIBLE</span>"
                + "<h1>天禧 API</h1><p>手机上的天禧模型广场桥接服务，局域网内可直接调用。</p>"
                + "<div class='card'><b>Base URL</b><br><code>" + base + "</code>"
                + "<p>Endpoints</p><p><code>GET /v1/models</code><br><code>POST /v1/chat/completions</code><br>"
                + "<code>POST /v1/completions</code><br><code>POST /v1/responses</code><br>"
                + "<code>GET /v1/usage</code><br><code>GET /healthz</code></p></div>"
                + "<div class='card'><b>示例</b><pre>curl " + base + "/chat/completions \\\n"
                + "  -H 'Content-Type: application/json' \\\n  -H 'Authorization: Bearer &lt;API Key&gt;' \\\n"
                + "  -d '{\"model\":\"通义千问-3.8-Max\",\"stream\":true,\"messages\":[{\"role\":\"user\",\"content\":\"你好\"}]}'</pre></div>"
                + "</div></body></html>";
    }
}
