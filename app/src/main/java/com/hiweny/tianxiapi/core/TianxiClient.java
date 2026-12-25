package com.hiweny.tianxiapi.core;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * 天禧 AI 模型广场协议客户端（纯 Java，不依赖 Android）。
 */
public final class TianxiClient {

    public static final String APP_ID = "1435471025095296";
    public static final String MERCHANT_ID = "1213110283744128";
    public static final String CLIENT_VERSION = "4.6.0.12042";
    public static final String VERSION_CODE = "3700";
    public static final String DEFAULT_MODEL = "通义千问-3.8-Max";

    private static String conf(String key, String def) {
        String v = System.getProperty("tianxi." + key);
        return (v == null || v.trim().isEmpty()) ? def : v.trim();
    }

    private static final String TOKEN_URL = conf("tokenUrl", "https://laa.lenovomm.com/xiaotian-m/api/m/ai/token/v4");
    private static final String LIST_URL = conf("listUrl", "https://laa.lenovomm.com/xiaotian-aisquare/api/v1/pp/modelsquare/list");
    private static final String CHAT_URL = conf("chatUrl", "https://ai.lenovomm.com/cloud-ai-core/commercial/v1/chat/completion");

    /** 伪装成 H5 WebView 请求，避免个别网关/WAF 对 Dalvik UA 的拦截 */
    private static final String USER_AGENT =
            "Mozilla/5.0 (Linux; Android 15; Lenovo Pad) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/131.0.0.0 Mobile Safari/537.36";

    /** libtianxijnikey.so 中 SafeUtils.c1() 返回的 PKCS#8 RSA 私钥（Base64） */
    private static final String RSA_KEY_B64 =
            "MIICeAIBADANBgkqhkiG9w0BAQEFAASCAmIwggJeAgEAAoGBAM/2WsMhfmG7avxnSGTYCNiQxaQdL/+kAJZiwC4Z0kNLxIseQ+e0tQjSoYM0SuKhvByGMUGHiqzXJc1oG4XauGCAIejJunyS2ZnxHER49sEgJl/gIbaADEbAOe3mjV1PeweXXKUxhqTwayfSc1KBv6GYN9gmkukcHJP45SjN8WDbAgMBAAECgYEAua7pk1kQkwrYl81QYlpSa6u4DLTS6prwu1Yo6gC8MMIyF1VKpFRBYENRWukSBBEM+RsIV85CD9l6M1FFYdrMzCAYt5OilS8AFdkgc5i7/y627xUwyZc/15NUUQJNkpzLg+nto5kPJPWPZEb7D8iBS3ShQWEnCBhOfjZt9FSXHuECQQD3Kyry/OSf7lypuLMr1hAYj3gZz8JN/YHMXhxFnTduFXTAtbO6mZLyb3eWlbhcy2OdLqovtZeUDceQ7ppZGniPAkEA12SR3G+cvKFD7GGsqlByr0KjMZM2/azq17PUv+afznhz0rU7zt3RxBNo4MigKoOiEbrF5t5CDB14Mc0s9KQA9QJBAJ9SEAk4whXlC43LJJLpFM8AC6Z3qQOkmPom34pv4L7wzaU6enOZcoMbHrbOI1yNLdSvs7u1DdO9Xhop8wvkaDkCQQC+bLdXv4U+bwRx81iHql/5+lv09EXlt/5XfTFWBzq5e1xKqNebaBiP1Okf8b9IVt/t9MYJ+e1CcLtWrCJWlrgRAkB3LTceiJ8OWFoMNcxW78C0AFE0k3JLgKul5Lw6tunOz0Fnlm4KflMVf/q2jG9ODoo8mVbRTD7bHDlSHLNzmcvo";

    private static final byte[] AES_KEY = "AD53C31142C04602ACA5EBE643E319B9".getBytes(StandardCharsets.UTF_8);
    private static final byte[] AES_IV = "1C5A15C374624C27".getBytes(StandardCharsets.UTF_8);

    private static final PrivateKey RSA_KEY;

    static {
        try {
            byte[] der = Base64.getDecoder().decode(RSA_KEY_B64);
            RSA_KEY = KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(der));
        } catch (Exception e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    public interface Logger {
        void log(String line);
    }

    public interface StreamListener {
        void onStart();

        void onDelta(String text, String reasoning);
    }

    public static class ApiException extends Exception {
        public final int status;

        public ApiException(int status, String message) {
            super(message);
            this.status = status;
        }
    }

    /** 模型元数据（来自实测，供 OpenAI /v1/models 暴露） */
    public static class ModelInfo {
        /** 对外展示、同时也是 OpenAI 请求中的 model 主 id：中文模型名称 */
        public String id = "";
        /** 上游真实 modelId（aly-/hsyq-/tx- 开头的内部标识） */
        public String upstreamId = "";
        /** 模型广场 modelName（如 千问3.8-max） */
        public String name = "";
        /** 模型广场 modelShortName（如 通义千问-3.8-Max） */
        public String shortName = "";
        /** 模型广场 modelCode */
        public String code = "";
        public String description = "";
        public final List<Integer> categoryIds = new ArrayList<>();

        public String vendor = "";
        public String family = "";
        public int contextLength = 0;
        public int maxOutputTokens = 16384;
        public boolean supportsVision = false;
        public boolean supportsTools = true;
        public boolean supportsStreaming = true;
        public boolean supportsReasoning = false;
        public boolean supportsParallelToolCalls = true;
        public boolean supportsSystemPrompt = true;
        public Integer ttftMs = null;
        public Double throughputTps = null;
    }

    public static class ChatResult {
        public String text = "";
        public String reasoning = "";
        public String llm = "";
        public String llmName = "";
        public String finishReason = "";
        public long promptTokens = 0;
        public long completionTokens = 0;
        public long totalTokens = 0;
        public boolean hasUsage = false;
        public boolean refused = false;
        /** 上游内容审核触发：true 表示已保留撤回前的内容（防撤回） */
        public boolean filtered = false;
        public String filterType = "";
    }

    private static class Meta {
        String vendor;
        String family;
        int contextLength;
        boolean reasoning;
        Integer ttftMs;
        Double tps;

        Meta(String vendor, String family, int contextLength, boolean reasoning, Integer ttftMs, Double tps) {
            this.vendor = vendor;
            this.family = family;
            this.contextLength = contextLength;
            this.reasoning = reasoning;
            this.ttftMs = ttftMs;
            this.tps = tps;
        }
    }

    private static final Map<String, Meta> META = new LinkedHashMap<>();

    static {
        // vendor, family, verified safe context tokens, supports reasoning, TTFT(ms), tok/s
        META.put("aly-20260806105240-nmzkl", new Meta("阿里云", "通义千问", 256000, false, 2410, 38.9));
        META.put("hsyq-20260803105938-dqnbb", new Meta("字节跳动", "豆包", 145000, false, 3780, 38.6));
        META.put("aly-20260827113442-bpccz", new Meta("智谱AI", "GLM", 96000, false, 1820, 40.9));
        META.put("aly-20260522161801-rrfpk", new Meta("智谱AI", "GLM", 90000, false, 1790, 60.1));
        META.put("tx-20260522161615-bjfqj", new Meta("腾讯混元", "Hunyuan", 17000, false, 1710, 69.2));
        META.put("aly-20260803135229-jgizy", new Meta("阿里云", "通义千问", 256000, false, 2020, 40.5));
        META.put("hsyq-20260522142305-mgzmh", new Meta("DeepSeek / 火山", "DeepSeek", 280000, false, 3260, 67.0));
        META.put("aly-20260611104321-cxtjy", new Meta("阿里云", "通义千问", 256000, false, 2320, 53.5));
        META.put("hsyq-20260318143756-drvhm", new Meta("字节跳动", "豆包", 90000, false, 2710, 41.2));
        META.put("hsyq-20260408171910-zwugp", new Meta("字节跳动", "豆包", 27000, false, 1470, 87.3));
        META.put("aly-20260312135112-ztgqw", new Meta("智谱AI", "GLM", 145000, false, 1830, 41.2));
    }

    private final String imei;
    private final Logger logger;
    private String token;
    private long tokenAt = 0;
    private List<ModelInfo> cachedModels;
    private long modelsAt = 0;

    public TianxiClient(String imei, Logger logger) {
        this.imei = (imei == null || imei.trim().isEmpty()) ? "860000000000001" : imei.trim();
        this.logger = logger;
    }

    public String getImei() {
        return imei;
    }

    private void log(String line) {
        if (logger != null) logger.log(line);
    }

    // ------------------------------------------------------------------
    // 签名 / 加密
    // ------------------------------------------------------------------

    private static String valueToString(Object value) {
        if (value == null) return "";
        if (value instanceof Boolean) return ((Boolean) value) ? "true" : "false";
        if (value instanceof Number) {
            Number n = (Number) value;
            double d = n.doubleValue();
            if (d == Math.rint(d) && Math.abs(d) < 1e15) return String.valueOf(n.longValue());
            return n.toString();
        }
        if (value instanceof String) return (String) value;
        return Json.write(value);
    }

    public static String sign(Map<String, Object> params) {
        TreeMap<String, String> sorted = new TreeMap<>();
        for (Map.Entry<String, Object> e : params.entrySet()) {
            if ("sign".equals(e.getKey())) continue;
            String v = valueToString(e.getValue());
            if (!v.isEmpty()) sorted.put(e.getKey(), v);
        }
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : sorted.entrySet()) {
            if (sb.length() > 0) sb.append('&');
            sb.append(e.getKey()).append('=').append(e.getValue());
        }
        try {
            Signature signature = Signature.getInstance("SHA256withRSA");
            signature.initSign(RSA_KEY);
            signature.update(sb.toString().getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(signature.sign());
        } catch (Exception e) {
            throw new RuntimeException("sign failed", e);
        }
    }

    public static String aesEncryptImei(String imei) {
        try {
            Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
            cipher.init(Cipher.ENCRYPT_MODE,
                    new SecretKeySpec(AES_KEY, "AES"),
                    new IvParameterSpec(AES_IV));
            return Base64.getEncoder().encodeToString(cipher.doFinal(imei.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new RuntimeException("aes failed", e);
        }
    }

    // ------------------------------------------------------------------
    // 游客 Token
    // ------------------------------------------------------------------

    public synchronized String getToken(boolean force) throws Exception {
        if (!force && token != null && !token.isEmpty() && System.currentTimeMillis() - tokenAt < 12L * 3600 * 1000) {
            return token;
        }
        String lastError = "unknown";
        for (int attempt = 0; attempt < 5; attempt++) {
            String ts = String.valueOf(System.currentTimeMillis());
            Map<String, Object> params = new LinkedHashMap<>();
            params.put("appId", APP_ID);
            params.put("clientVersion", CLIENT_VERSION);
            params.put("hashSn", "-");
            params.put("sn", aesEncryptImei(imei));
            params.put("nonce", ts);
            params.put("sign_type", "RSA2");
            params.put("timestamp", ts);
            params.put("version", "1.0");
            params.put("sign", sign(params));

            try {
                HttpResult r = postJson(TOKEN_URL, Json.write(params), null, 20000, 30000);
                Map<String, Object> root = Json.parseObj(r.body);
                Object code = root.get("code");
                Map<String, Object> data = Json.obj(root, "data");
                String t = Json.str(data, "accessToken");
                if (code instanceof Number && ((Number) code).intValue() == 10000 && t != null && !t.isEmpty()) {
                    token = t;
                    tokenAt = System.currentTimeMillis();
                    log("[auth] 游客 Token 获取成功");
                    return token;
                }
                lastError = "code=" + code + " message=" + Json.str(root, "message");
            } catch (Exception e) {
                lastError = e.getMessage();
            }
            log("[auth] Token 获取失败，重试 " + (attempt + 1) + "/5: " + lastError);
            try {
                Thread.sleep(1200L + attempt * 900L);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        throw new ApiException(502, "获取游客 Token 失败: " + lastError);
    }

    // ------------------------------------------------------------------
    // 模型列表
    // ------------------------------------------------------------------

    public List<ModelInfo> listModels(boolean force) throws Exception {
        if (!force && cachedModels != null && System.currentTimeMillis() - modelsAt < 10L * 60 * 1000) {
            return cachedModels;
        }
        Exception last = null;
        int lastStatus = 0;
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                String tok = getToken(attempt > 0 && lastStatus == 401);
                Map<String, Object> body = new LinkedHashMap<>();
                body.put("versionCode", VERSION_CODE);
                body.put("versionName", CLIENT_VERSION);
                body.put("nonce", java.util.UUID.randomUUID().toString());
                body.put("platform", "pad");
                HttpResult r = postJson(LIST_URL, Json.write(body), tok, 15000, 30000);
                lastStatus = r.status;
                if (r.status == 401 && attempt == 0) continue;
                Map<String, Object> root = Json.parseObj(r.body);
                Object code = root.get("code");
                if (!(code instanceof Number) || ((Number) code).intValue() != 10000) {
                    throw new ApiException(r.status == 200 ? 502 : r.status,
                            "模型列表返回异常: " + Json.str(root, "message"));
                }
                cachedModels = parseModels(root);
                modelsAt = System.currentTimeMillis();
                log("[models] 已刷新，共 " + cachedModels.size() + " 个模型");
                return cachedModels;
            } catch (Exception e) {
                last = e;
            }
        }
        if (cachedModels != null) return cachedModels;
        throw (last instanceof Exception) ? (Exception) last : new Exception("列出模型失败");
    }

    private static String s(String v) {
        return v == null ? "" : v;
    }

    private static long number(Object o, long def) {
        if (o instanceof Number) return ((Number) o).longValue();
        try {
            return Long.parseLong(String.valueOf(o));
        } catch (Exception e) {
            return def;
        }
    }

    private static ModelInfo buildModel(String upstreamId, String name, String shortName, String code, String desc) {
        ModelInfo m = new ModelInfo();
        m.upstreamId = upstreamId;
        m.name = s(name);
        m.shortName = s(shortName);
        m.code = s(code);
        m.description = s(desc);
        // 对外 id 使用模型中文名称（短名），而不是 aly-... 这种内部 ID
        m.id = !m.shortName.isEmpty() ? m.shortName : (!m.name.isEmpty() ? m.name : upstreamId);
        Meta meta = META.get(upstreamId);
        if (meta != null) {
            m.vendor = meta.vendor;
            m.family = meta.family;
            m.contextLength = meta.contextLength;
            m.supportsReasoning = meta.reasoning;
            m.ttftMs = meta.ttftMs;
            m.throughputTps = meta.tps;
        } else {
            m.vendor = "联想天禧";
            m.family = "Tianxi";
            m.contextLength = 32000;
        }
        m.maxOutputTokens = 16384;
        m.supportsVision = false;
        m.supportsTools = true;
        m.supportsStreaming = true;
        m.supportsParallelToolCalls = true;
        m.supportsSystemPrompt = true;
        return m;
    }

    private static List<ModelInfo> parseModels(Map<String, Object> root) {
        Map<String, ModelInfo> byUpstream = new LinkedHashMap<>();
        Object dataObj = root.get("data");
        List<Object> cats = (dataObj instanceof Map) ? Json.arr(Json.obj(root, "data"), "categoryList") : new ArrayList<>();
        for (Object c : cats) {
            if (!(c instanceof Map)) continue;
            @SuppressWarnings("unchecked") Map<String, Object> cat = (Map<String, Object>) c;
            int catId = (int) number(cat.get("categoryId"), 0);
            List<Object> list = (cat.get("modelList") instanceof List) ? Json.arr(cat, "modelList") : new ArrayList<>();
            for (Object mo : list) {
                if (!(mo instanceof Map)) continue;
                @SuppressWarnings("unchecked") Map<String, Object> m = (Map<String, Object>) mo;
                String upstreamId = Json.str(m, "modelId");
                if (upstreamId == null || upstreamId.isEmpty()) continue;
                ModelInfo info = byUpstream.get(upstreamId);
                if (info == null) {
                    info = buildModel(upstreamId,
                            Json.str(m, "modelName"),
                            Json.str(m, "modelShortName"),
                            Json.str(m, "modelCode"),
                            Json.str(m, "modelDesc"));
                    byUpstream.put(upstreamId, info);
                }
                if (!info.categoryIds.contains(catId)) info.categoryIds.add(catId);
            }
        }
        return new ArrayList<>(byUpstream.values());
    }

    /** 上游接口不可用时的内置兜底模型列表（来自 2026-12-23 实测）。 */
    public static List<ModelInfo> builtinModels() {
        String[][] rows = {
                {"aly-20260806105240-nmzkl", "千问3.8-max", "通义千问-3.8-Max", "旗舰级大模型，胜任编程办公与复杂推理任务"},
                {"hsyq-20260803105938-dqnbb", "豆包-seed-2.1-turbo", "豆包Seed2.1Turbo", "均衡型旗舰，强编程推理适配规模化生产"},
                {"aly-20260827113442-bpccz", "阿里-glm5.2", "智谱-GLM-5.2", "阿里提供，长文创作与多轮对话稳定连贯"},
                {"aly-20260522161801-rrfpk", "阿里-glm5.1", "智谱-GLM-5.1", "阿里提供，编码能力进阶，适配复杂工程与长程文本任务"},
                {"tx-20260522161615-bjfqj", "腾讯混元-hy3-preview", "混元-Hy3-Preview", "融合快慢思考，推理与编码处理能力优异"},
                {"aly-20260803135229-jgizy", "千问3.7-max", "通义千问-3.7-Max", "高性能旗舰模型，适配编程办公长文本任务"},
                {"hsyq-20260522142305-mgzmh", "DeepSeek-v4-flash", "DeepSeek-V4FlA", "火山提供，具备深度思考能力，速度更快"},
                {"aly-20260611104321-cxtjy", "千问3.7-plus", "通义千问-3.7-Plus", "通用高效模型，适配日常对话与内容生成场景"},
                {"hsyq-20260318143756-drvhm", "豆包-seed-2.0-lite", "豆包-Seed2.0Lite", "通用均衡主力，适配长文档处理与内容创作"},
                {"hsyq-20260408171910-zwugp", "豆包-seed-2.0-mini", "豆包-Seed2.0Mini", "轻量极速响应，适配高并发轻量问答场景"},
                {"aly-20260312135112-ztgqw", "阿里-glm5", "智谱-GLM-5", "阿里提供，200K长上下文基座，适配编程开发与复杂推理"}
        };
        List<ModelInfo> list = new ArrayList<>();
        for (String[] r : rows) {
            list.add(buildModel(r[0], r[1], r[2], r[0], r[3]));
        }
        return list;
    }

    // ------------------------------------------------------------------
    // 对话
    // ------------------------------------------------------------------

    public ChatResult chat(String upstreamModelId, List<Object> upstreamMsgs, int maxTokens,
                           StreamListener listener) throws Exception {
        int maxOut = Math.max(1, Math.min(maxTokens, 16384));
        ChatResult result = null;
        ApiException lastError = null;
        boolean emitted = false;
        boolean forceToken = false;
        for (int attempt = 0; attempt < 3; attempt++) {
            if (attempt > 0) {
                log("[chat] 第 " + (attempt + 1) + " 次尝试 model=" + upstreamModelId);
                try {
                    Thread.sleep(600L * attempt);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            String tok = getToken(forceToken);
            forceToken = false;
            String ts = String.valueOf(System.currentTimeMillis());
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("appId", APP_ID);
            body.put("enableTrace", Boolean.TRUE);
            body.put("hasSystem", Boolean.FALSE);
            body.put("llm", upstreamModelId);
            body.put("maxOutputTokens", maxOut);
            body.put("merchantId", MERCHANT_ID);
            body.put("nonce", java.util.UUID.randomUUID().toString());
            body.put("pluginIds", "[]");
            body.put("promptCode", "");
            body.put("requestId", java.util.UUID.randomUUID().toString());
            body.put("sessionId", java.util.UUID.randomUUID().toString());
            body.put("sign_type", "RSA2");
            body.put("stream", Boolean.TRUE);
            body.put("timestamp", ts);
            body.put("nickname", "小天");
            body.put("user", imei);
            body.put("version", "1.0");
            body.put("messages", Json.write(upstreamMsgs));
            body.put("sign", sign(body));

            HttpURLConnection conn = null;
            boolean[] localEmitted = {emitted};
            try {
                conn = (HttpURLConnection) new URL(CHAT_URL).openConnection();
                conn.setRequestMethod("POST");
                conn.setDoOutput(true);
                conn.setConnectTimeout(20000);
                conn.setReadTimeout(180000);
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                conn.setRequestProperty("Accept", "text/event-stream");
                conn.setRequestProperty("User-Agent", USER_AGENT);
                conn.setRequestProperty("Accept-Encoding", "identity");
                conn.setRequestProperty("Authorization", "Bearer " + tok);
                conn.setRequestProperty("user_token", tok);
                conn.setRequestProperty("device_id", imei);
                byte[] reqBytes = Json.write(body).getBytes(StandardCharsets.UTF_8);
                conn.setFixedLengthStreamingMode(reqBytes.length);
                OutputStream os = conn.getOutputStream();
                os.write(reqBytes);
                os.flush();
                os.close();

                int status = conn.getResponseCode();
                if ((status == 401 || status == 403) && attempt == 0) {
                    drainQuietly(conn.getErrorStream());
                    getToken(true);
                    forceToken = true;
                    continue;
                }
                if (status != 200) {
                    String err = readAll(conn.getErrorStream());
                    throw new ApiException(status, extractError(err, status));
                }

                if (listener != null) listener.onStart();
                ChatResult r = new ChatResult();
                boolean sawEnd = false;
                BufferedReader reader = new BufferedReader(
                        new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8));
                String line;
                while ((line = reader.readLine()) != null) {
                    if (!line.startsWith("data:")) continue;
                    String payload = line.substring(5).trim();
                    if (payload.isEmpty()) continue;
                    if ("[DONE]".equals(payload)) {
                        sawEnd = true;
                        break;
                    }
                    Map<String, Object> ev;
                    try {
                        ev = Json.parseObj(payload);
                    } catch (Exception parseErr) {
                        continue;
                    }
                    Object code = ev.get("code");
                    if (code instanceof Number && ((Number) code).intValue() != 10000) {
                        throw new ApiException(502, extractError(payload, 502));
                    }
                    Map<String, Object> data = Json.obj(ev, "data");
                    if (data.isEmpty()) continue;
                    String text = Json.str(data, "result");
                    String reasoning = Json.str(data, "reasoningContent");
                    String eventLlm = Json.str(data, "llm");
                    if (text == null) text = "";
                    if (reasoning == null) reasoning = "";
                    if ((eventLlm == null || eventLlm.isEmpty()) && text.contains("文本长度超限")) {
                        throw new ApiException(400, "上下文长度超限（上游提示：文本长度超限）");
                    }
                    // 上游拒绝/审核事件：id=null、sentenceId=0、llm=null
                    String eventId = Json.str(data, "id");
                    boolean llmMissing = eventLlm == null || eventLlm.isEmpty();
                    if (llmMissing && (eventId == null || eventId.isEmpty())) {
                        boolean inputSens = Boolean.TRUE.equals(data.get("inputSensitive"));
                        boolean outputSens = Boolean.TRUE.equals(data.get("outputSensitive"));
                        boolean needClear = Boolean.TRUE.equals(data.get("needClearHistory"));
                        boolean refusalText = text.contains("换个话题");
                        if (inputSens) {
                            log("[chat] 输入命中审核 model=" + upstreamModelId + " result=" + text);
                            throw new ApiException(400, "内容被上游安全审核拦截（inputSensitive）：" + text);
                        }
                        // 输出审核/撤回：outputSensitive=true，或 needClearHistory=true，或明确返回“换个话题”提示
                        // （实测同一种输出撤回有时两个 flag 都是 false，仅 needClearHistory=true）
                        if (outputSens || needClear || refusalText) {
                            if (!r.text.isEmpty() || !r.reasoning.isEmpty()) {
                                // 防撤回：保留已生成内容，不把撤回/拒绝文案交给前端；
                                // 继续读完流，随后由网关静默正常结束，前端不会丢弃半截内容去重试。
                                r.filtered = true;
                                r.filterType = outputSens ? "outputSensitive" : (needClear ? "needClearHistory" : "refusal");
                                if (r.finishReason.isEmpty()) r.finishReason = "stop";
                                sawEnd = true;
                                log("[chat] 输出命中审核/撤回，已保留已生成内容（静默防撤回） model=" + upstreamModelId
                                        + " kept_chars=" + r.text.length() + " type=" + r.filterType + " msg=" + text);
                                break;
                            }
                            log("[chat] 输出命中审核/撤回（无正文） model=" + upstreamModelId + " result=" + text);
                            throw new ApiException(400, "上游内容安全过滤：" + (text.isEmpty() ? "请换个话题" : text));
                        }
                        log("[chat] 上游拒绝请求 model=" + upstreamModelId + " event=" + payload);
                        throw new ApiException(502, "上游拒绝请求：" + (text.isEmpty() ? "请稍后重试" : text));
                    }
                    if (!text.isEmpty()) r.text += text;
                    if (!reasoning.isEmpty()) r.reasoning += reasoning;
                    if (!text.isEmpty() || !reasoning.isEmpty()) {
                        localEmitted[0] = true;
                        if (listener != null) listener.onDelta(text, reasoning);
                    }
                    if (eventLlm != null && !eventLlm.isEmpty()) r.llm = eventLlm;
                    String llmName = Json.str(data, "llmName");
                    if (llmName != null && !llmName.isEmpty()) r.llmName = llmName;
                    String fr = Json.str(data, "finishReason");
                    if (fr != null && !fr.isEmpty()) {
                        r.finishReason = fr;
                        sawEnd = true;
                    }
                    Object refused = data.get("refused");
                    if (Boolean.TRUE.equals(refused)) r.refused = true;
                    Map<String, Object> usage = Json.obj(data, "usage");
                    if (!usage.isEmpty()) {
                        r.promptTokens = number(usage.get("promptTokens"), 0);
                        r.completionTokens = number(usage.get("completionTokens"), 0);
                        r.totalTokens = number(usage.get("totalTokens"), 0);
                        r.hasUsage = true;
                    }
                    Object isEnd = data.get("isEnd");
                    if (Boolean.TRUE.equals(isEnd) || "true".equals(String.valueOf(isEnd))) {
                        sawEnd = true;
                    }
                    if (sawEnd && r.hasUsage) break;
                }
                if (!sawEnd) {
                    throw new ApiException(502, "上游流式响应中断（未收到结束标记）");
                }
                if (r.llm.isEmpty() && r.text.contains("文本长度超限")) {
                    throw new ApiException(400, "上下文长度超限（上游提示：文本长度超限）");
                }
                if (r.llm.isEmpty() && r.text.isEmpty()) {
                    throw new ApiException(502, "上游未返回有效内容");
                }
                result = r;
                break;
            } catch (ApiException ae) {
                lastError = ae;
                log("[chat] 上游错误 model=" + upstreamModelId + " status=" + ae.status + " msg=" + ae.getMessage());
                // 部分模型（如混元）在 maxOutputTokens 过小时会直接返回 500：提升到 1024 再试一次
                String em = String.valueOf(ae.getMessage());
                if (ae.status == 502 && maxOut < 1024 && em.contains("\"code\":500") && !localEmitted[0]) {
                    log("[chat] 输出上限 " + maxOut + " 过小疑似触发上游 500，提升至 1024 重试");
                    maxOut = 1024;
                    attempt--;
                    continue;
                }
                if ((ae.status >= 400 && ae.status < 500 && ae.status != 401 && ae.status != 403)
                        || localEmitted[0]) {
                    throw ae;
                }
            } catch (Exception e) {
                lastError = new ApiException(502, "上游请求失败: " + e);
                log("[chat] 请求异常 model=" + upstreamModelId + " attempt=" + (attempt + 1) + " err=" + e);
                if (localEmitted[0]) throw lastError;
            } finally {
                if (conn != null) conn.disconnect();
            }
        }
        if (result == null) {
            throw lastError != null ? lastError : new ApiException(502, "上游请求失败");
        }
        return result;
    }

    private static void drainQuietly(InputStream in) {
        try {
            if (in != null) readAll(in);
        } catch (Exception ignore) {
        }
    }

    private static String extractError(String body, int status) {
        if (body != null && !body.isEmpty()) {
            try {
                Map<String, Object> m = Json.parseObj(body);
                String msg = Json.str(m, "message");
                if (msg != null && !msg.isEmpty()) return msg;
                Map<String, Object> err = Json.obj(m, "error");
                msg = Json.str(err, "message");
                if (msg != null && !msg.isEmpty()) return msg;
            } catch (Exception ignore) {
            }
            return body.length() > 300 ? body.substring(0, 300) : body;
        }
        if (status == 429) return "请求过于频繁（HTTP 429）";
        if (status == 401) return "游客 Token 已失效（HTTP 401）";
        if (status == 403) return "上游拒绝访问（HTTP 403）";
        if (status == 400) return "上游请求参数错误（HTTP 400）";
        return "上游返回 HTTP " + status;
    }

    // ------------------------------------------------------------------
    // HTTP 基础
    // ------------------------------------------------------------------

    private static class HttpResult {
        int status;
        String body;
    }

    private HttpResult postJson(String url, String json, String token, int connectTimeout, int readTimeout) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        try {
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setConnectTimeout(connectTimeout);
            conn.setReadTimeout(readTimeout);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            conn.setRequestProperty("Accept", "application/json");
            conn.setRequestProperty("User-Agent", USER_AGENT);
            conn.setRequestProperty("Accept-Encoding", "identity");
            if (token != null && !token.isEmpty()) {
                conn.setRequestProperty("Authorization", "Bearer " + token);
            }
            byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
            conn.setFixedLengthStreamingMode(bytes.length);
            OutputStream os = conn.getOutputStream();
            os.write(bytes);
            os.flush();
            os.close();
            HttpResult r = new HttpResult();
            r.status = conn.getResponseCode();
            InputStream in = r.status >= 400 ? conn.getErrorStream() : conn.getInputStream();
            r.body = readAll(in);
            return r;
        } finally {
            conn.disconnect();
        }
    }

    private static String readAll(InputStream in) throws Exception {
        if (in == null) return "";
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        in.close();
        return new String(bos.toByteArray(), StandardCharsets.UTF_8);
    }
}
