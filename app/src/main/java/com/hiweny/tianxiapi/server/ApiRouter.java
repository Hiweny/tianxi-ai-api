package com.hiweny.tianxiapi.server;

import com.hiweny.tianxiapi.core.Json;
import com.hiweny.tianxiapi.core.PromptAdapter;
import com.hiweny.tianxiapi.core.TianxiClient;
import com.hiweny.tianxiapi.core.ToolBridge;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * OpenAI 兼容路由：
 *   GET  /v1/models
 *   GET  /v1/models/{id}
 *   POST /v1/chat/completions （stream / non-stream，支持 tools / tool_calls）
 *   GET  /healthz
 *   GET  /
 */
public class ApiRouter implements HttpServer.Handler {

    public interface Logger {
        void log(String line);
    }

    private final TianxiClient client;
    private final Logger logger;
    private volatile String apiKey;
    private volatile String defaultModel;
    private final long startedAt = System.currentTimeMillis();

    public ApiRouter(TianxiClient client, String apiKey, String defaultModel, Logger logger) {
        this.client = client;
        this.apiKey = apiKey == null ? "" : apiKey.trim();
        this.defaultModel = defaultModel == null ? "" : defaultModel.trim();
        this.logger = logger;
    }

    public void setApiKey(String apiKey) {
        this.apiKey = apiKey == null ? "" : apiKey.trim();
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
            if ("/healthz".equals(path) && "GET".equals(method)) {
                health(res);
                return;
            }
            if (path.startsWith("/v1/") || path.startsWith("/api/v1/")) {
                if (!authorized(req)) {
                    sendError(res, 401, "无效的 API Key，请在请求头携带 Authorization: Bearer <key>", "invalid_request_error", "invalid_api_key");
                    return;
                }
            }

            if (("/v1/models".equals(path) || "/api/v1/models".equals(path)) && "GET".equals(method)) {
                models(res);
                return;
            }
            if (path.startsWith("/v1/models/")) {
                String id = path.substring("/v1/models/".length());
                id = java.net.URLDecoder.decode(id, "UTF-8");
                if ("GET".equals(method)) {
                    modelDetail(res, id);
                    return;
                }
            }
            if (("/v1/chat/completions".equals(path) || "/chat/completions".equals(path)
                    || "/api/v1/chat/completions".equals(path)) && "POST".equals(method)) {
                chat(req, res);
                return;
            }
            sendError(res, 404, "未知接口: " + method + " " + path, "invalid_request_error", "not_found");
        } catch (ApiException e) {
            if (!res.headersSent()) {
                sendError(res, e.status, e.getMessage(), "api_error", "upstream_error");
            } else {
                log("[error] 响应已开始后发生错误: " + e.getMessage());
            }
        } catch (Exception e) {
            log("[error] " + req.method + " " + path + " -> " + e);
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

    private String resolveModel(String requested) throws ApiException {
        String req = requested == null ? "" : requested.trim();
        List<TianxiClient.ModelInfo> models = loadModels();
        if (req.isEmpty() || "auto".equalsIgnoreCase(req) || "default".equalsIgnoreCase(req)
                || "tianxi".equalsIgnoreCase(req) || "tianxi-ai".equalsIgnoreCase(req)) {
            if (!defaultModel.isEmpty()) return defaultModel;
            if (!models.isEmpty()) return models.get(0).id;
            return TianxiClient.DEFAULT_MODEL;
        }
        for (TianxiClient.ModelInfo m : models) {
            if (req.equals(m.id) || req.equals(m.name) || req.equals(m.shortName) || req.equals(m.code)) {
                return m.id;
            }
        }
        // 兜底：允许直接传上游 modelId（模型列表接口偶发失败时）
        if (req.startsWith("aly-") || req.startsWith("hsyq-") || req.startsWith("tx-")) {
            return req;
        }
        StringBuilder ids = new StringBuilder();
        for (TianxiClient.ModelInfo m : models) {
            if (ids.length() > 0) ids.append(", ");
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
        String resolved = resolveModel(id);
        List<TianxiClient.ModelInfo> models = loadModels();
        TianxiClient.ModelInfo found = null;
        for (TianxiClient.ModelInfo m : models) {
            if (m.id.equals(resolved)) {
                found = m;
                break;
            }
        }
        if (found == null) {
            found = new TianxiClient.ModelInfo();
            found.id = resolved;
            found.name = resolved;
            found.shortName = resolved;
        }
        res.json(200, Json.write(modelObject(found, startedAt / 1000)));
    }

    private static Map<String, Object> modelObject(TianxiClient.ModelInfo m, long created) {
        Map<String, Object> o = new LinkedHashMap<>();
        o.put("id", m.id);
        o.put("object", "model");
        o.put("created", created);
        o.put("owned_by", "lenovo");
        o.put("name", m.name);
        o.put("short_name", m.shortName);
        o.put("description", m.description);
        return o;
    }

    // ------------------------------------------------------------------
    // Chat Completions
    // ------------------------------------------------------------------

    @SuppressWarnings("unchecked")
    private void chat(HttpServer.Request req, HttpServer.Response res) throws Exception {
        Map<String, Object> body;
        try {
            Object parsed = Json.parse(req.bodyText());
            if (!(parsed instanceof Map)) {
                sendError(res, 400, "请求体必须是 JSON 对象", "invalid_request_error", "invalid_body");
                return;
            }
            body = (Map<String, Object>) parsed;
        } catch (Exception e) {
            sendError(res, 400, "请求体不是合法 JSON: " + e.getMessage(), "invalid_request_error", "invalid_json");
            return;
        }

        List<Object> messages = body.get("messages") instanceof List ? (List<Object>) body.get("messages") : null;
        if (messages == null || messages.isEmpty()) {
            sendError(res, 400, "messages 不能为空", "invalid_request_error", "missing_messages");
            return;
        }
        List<Object> tools = body.get("tools") instanceof List ? (List<Object>) body.get("tools") : new ArrayList<>();
        Object toolChoice = body.get("tool_choice");
        boolean toolsOn = PromptAdapter.toolsEnabled(tools, toolChoice);
        boolean stream = truthy(body.get("stream"));
        boolean includeUsage = false;
        Object so = body.get("stream_options");
        if (so instanceof Map) includeUsage = truthy(((Map<String, Object>) so).get("include_usage"));

        int maxTokens = 2048;
        Object mt = body.get("max_completion_tokens");
        if (!(mt instanceof Number)) mt = body.get("max_tokens");
        if (mt instanceof Number) maxTokens = ((Number) mt).intValue();
        if (maxTokens <= 0) maxTokens = 2048;
        if (maxTokens > 16384) maxTokens = 16384;

        String requestedModel = Json.str(body, "model");
        String modelId;
        try {
            modelId = resolveModel(requestedModel);
        } catch (ApiException e) {
            sendError(res, e.status, e.getMessage(), "invalid_request_error", "model_not_found");
            return;
        }
        List<Object> upstreamMessages = PromptAdapter.buildMessages(messages, tools, toolChoice);
        String completionId = "chatcmpl-" + UUID.randomUUID().toString().replace("-", "");
        long created = System.currentTimeMillis() / 1000;

        log("[chat] model=" + modelId + " stream=" + stream + " tools=" + toolsOn
                + " msgs=" + messages.size() + " max=" + maxTokens);

        if (stream) {
            streamChat(res, modelId, upstreamMessages, maxTokens, toolsOn, completionId, created, includeUsage, tools, toolChoice);
        } else {
            nonStreamChat(res, modelId, upstreamMessages, maxTokens, toolsOn, completionId, created);
        }
    }

    private void nonStreamChat(HttpServer.Response res, String modelId, List<Object> upstream,
                               int maxTokens, boolean toolsOn, String completionId, long created) throws Exception {
        TianxiClient.ChatResult r;
        try {
            r = client.chat(modelId, upstream, maxTokens, null);
        } catch (TianxiClient.ApiException e) {
            sendUpstreamError(res, e);
            return;
        }
        List<ToolBridge.Call> calls = toolsOn ? ToolBridge.parse(r.text) : new ArrayList<>();
        String text = toolsOn ? ToolBridge.stripMarkup(r.text) : r.text;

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
        root.put("model", modelId);
        root.put("choices", choices);
        root.put("usage", usageObject(r));

        res.json(200, Json.write(root));
    }

    @SuppressWarnings("unchecked")
    private void streamChat(HttpServer.Response res, String modelId, List<Object> upstream,
                            int maxTokens, boolean toolsOn, final String completionId, final long created,
                            boolean includeUsage, List<Object> tools, Object toolChoice) throws Exception {
        res.headers.put("Content-Type", "text/event-stream; charset=utf-8");
        res.headers.put("Cache-Control", "no-cache");
        res.headers.put("X-Accel-Buffering", "no");
        res.chunked = true;

        if (!toolsOn) {
            final boolean[] started = {false};
            final boolean[] gone = {false};
            TianxiClient.ChatResult r;
            try {
                r = client.chat(modelId, upstream, maxTokens, new TianxiClient.StreamListener() {
                    @Override
                    public void onStart() {
                    }

                    @Override
                    public void onDelta(String text, String reasoning) {
                        if (gone[0]) return;
                        try {
                            if (!started[0]) {
                                started[0] = true;
                                res.sendHeaders();
                                sendRoleChunk(res, completionId, created, modelId);
                            }
                            Map<String, Object> delta = new LinkedHashMap<>();
                            if (reasoning != null && !reasoning.isEmpty()) delta.put("reasoning_content", reasoning);
                            if (text != null && !text.isEmpty()) delta.put("content", text);
                            if (!delta.isEmpty()) {
                                sendChunk(res, completionId, created, modelId, delta, null);
                            }
                        } catch (IOException e) {
                            gone[0] = true;
                        }
                    }
                });
            } catch (TianxiClient.ApiException e) {
                if (!res.headersSent()) {
                    sendUpstreamError(res, e);
                } else if (!gone[0]) {
                    try {
                        res.write("data: [DONE]\n\n");
                        res.end();
                    } catch (IOException ignore) {
                    }
                }
                return;
            }

            if (gone[0]) return;
            if (!started[0]) {
                started[0] = true;
                res.sendHeaders();
                sendRoleChunk(res, completionId, created, modelId);
            }
            // 如果上游只返回了内容但我们的 onDelta 已经处理；这里只发结束块
            sendFinish(res, completionId, created, modelId, mapFinish(r.finishReason), includeUsage, r);
            res.write("data: [DONE]\n\n");
            res.end();
            return;
        }

        // 启用工具：缓冲完整回复后解析工具调用
        TianxiClient.ChatResult r;
        try {
            r = client.chat(modelId, upstream, maxTokens, null);
        } catch (TianxiClient.ApiException e) {
            sendUpstreamError(res, e);
            return;
        }
        List<ToolBridge.Call> calls = ToolBridge.parse(r.text);
        String text = ToolBridge.stripMarkup(r.text);

        res.sendHeaders();
        sendRoleChunk(res, completionId, created, modelId);
        if (!calls.isEmpty()) {
            for (int i = 0; i < calls.size(); i++) {
                ToolBridge.Call c = calls.get(i);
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
                sendChunk(res, completionId, created, modelId, delta, null);
            }
            sendFinish(res, completionId, created, modelId, "tool_calls", includeUsage, r);
        } else {
            if (!text.isEmpty()) {
                // 按块输出，尽量模拟流式体验
                int step = 24;
                for (int i = 0; i < text.length(); i += step) {
                    String part = text.substring(i, Math.min(text.length(), i + step));
                    Map<String, Object> delta = new LinkedHashMap<>();
                    delta.put("content", part);
                    sendChunk(res, completionId, created, modelId, delta, null);
                }
            }
            sendFinish(res, completionId, created, modelId, mapFinish(r.finishReason), includeUsage, r);
        }
        res.write("data: [DONE]\n\n");
        res.end();
    }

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

    // ------------------------------------------------------------------
    // 响应工具
    // ------------------------------------------------------------------

    private static void sendUpstreamError(HttpServer.Response res, TianxiClient.ApiException e) throws IOException {
        int status = e.status;
        if (status == 400) {
            sendError(res, 400, e.getMessage(), "invalid_request_error", "context_length_exceeded");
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
        o.put("version", "1.0.0");
        o.put("uptime_seconds", (System.currentTimeMillis() - startedAt) / 1000);
        o.put("default_model", defaultModel);
        o.put("imei", client.getImei());
        o.put("auth_required", !apiKey.isEmpty());
        res.json(200, Json.write(o));
    }

    private String indexHtml(HttpServer.Request req) {
        String host = req.header("Host");
        if (host == null || host.isEmpty()) host = "127.0.0.1";
        String base = "http://" + host + "/v1";
        return "<!doctype html><html lang='zh-CN'><head><meta charset='utf-8'>"
                + "<meta name='viewport' content='width=device-width,initial-scale=1'>"
                + "<title>天禧 API</title><style>"
                + ":root{color-scheme:light dark}body{margin:0;font:15px/1.7 -apple-system,BlinkMacSystemFont,'Segoe UI',sans-serif;"
                + "background:#0b0f17;color:#e8edf6;padding:32px 20px}"
                + ".wrap{max-width:760px;margin:0 auto}.badge{display:inline-block;padding:4px 10px;border-radius:999px;"
                + "background:#12233f;color:#8fb7ff;font-size:12px;letter-spacing:.08em}h1{font-size:26px;margin:14px 0 6px}"
                + "p{color:#8893a8}.card{background:#111827;border:1px solid #1f2b3f;border-radius:16px;padding:18px;margin-top:16px}"
                + "code{background:#0b1220;border:1px solid #1f2b3f;border-radius:8px;padding:2px 7px;font-family:ui-monospace,Menlo,monospace;color:#a9c4ff}"
                + "pre{background:#0b1220;border:1px solid #1f2b3f;border-radius:10px;padding:14px;overflow:auto;font-size:12.5px;color:#c9d6ef}"
                + "b{color:#e8edf6}@media (prefers-color-scheme:light){body{background:#f6f8fc;color:#121826}"
                + "p{color:#647087}.card{background:#fff;border-color:#e3e8f2}code,pre{background:#f1f4fa;border-color:#e3e8f2;color:#274a9c}}"
                + "</style></head><body><div class='wrap'><span class='badge'>OPENAI COMPATIBLE</span>"
                + "<h1>天禧 API</h1><p>手机上的天禧模型广场桥接服务，局域网内可直接调用。</p>"
                + "<div class='card'><b>Base URL</b><br><code>" + base + "</code>"
                + "<p>Endpoints</p><p><code>GET /v1/models</code><br><code>POST /v1/chat/completions</code><br>"
                + "<code>GET /healthz</code></p></div>"
                + "<div class='card'><b>示例</b><pre>curl " + base + "/chat/completions \\\n"
                + "  -H 'Content-Type: application/json' \\\n  -H 'Authorization: Bearer &lt;API Key&gt;' \\\n"
                + "  -d '{\"model\":\"aly-20260806105240-nmzkl\",\"stream\":true,\"messages\":[{\"role\":\"user\",\"content\":\"你好\"}]}'</pre></div>"
                + "</div></body></html>";
    }
}
