package com.hiweny.tianxiapi.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 把 OpenAI Chat Completions 的 messages/tools 转换成天禧上游可接受的 messages。
 *
 * 上游实测：
 *  - 不支持 role=system（会返回“请稍后重试”），所以把 system 指令前置到首条用户消息；
 *  - user 消息的 content 需要 {"input": "文本"} 结构；
 *  - assistant 历史用普通字符串即可，多轮记忆正常；
 *  - 工具调用通过文本协议注入，模型输出 <tool_calls>[...]</tool_calls>。
 */
public final class PromptAdapter {

    private static final String TOOL_PROTOCOL =
            "当需要调用工具时，只输出以下格式，不要输出解释、Markdown 代码块或其它文字：\n" +
            "<tool_calls>[{\"name\":\"工具名\",\"arguments\":{}}]</tool_calls>\n" +
            "可以在数组中一次列出多个调用。收到工具返回结果后，再基于结果用自然语言回答。\n" +
            "如果不需要调用任何工具，就直接回答，不要输出 <tool_calls> 标记。";

    private PromptAdapter() {
    }

    public static String extractContent(Object content) {
        if (content == null) return "";
        if (content instanceof String) return (String) content;
        if (content instanceof Map) {
            @SuppressWarnings("unchecked") Map<String, Object> m = (Map<String, Object>) content;
            String t = Json.str(m, "text");
            if (t == null) t = Json.str(m, "input");
            return t == null ? "" : t;
        }
        if (content instanceof List) {
            StringBuilder sb = new StringBuilder();
            for (Object part : (List<?>) content) {
                if (part instanceof String) {
                    if (sb.length() > 0) sb.append('\n');
                    sb.append((String) part);
                } else if (part instanceof Map) {
                    @SuppressWarnings("unchecked") Map<String, Object> pm = (Map<String, Object>) part;
                    String type = Json.str(pm, "type");
                    if ("text".equals(type) || "input_text".equals(type) || "output_text".equals(type) || type == null) {
                        String t = Json.str(pm, "text");
                        if (t == null) t = Json.str(pm, "input_text");
                        if (t == null) t = Json.str(pm, "output_text");
                        if (t != null) {
                            if (sb.length() > 0) sb.append('\n');
                            sb.append(t);
                        }
                    } else if ("image_url".equals(type)) {
                        if (sb.length() > 0) sb.append('\n');
                        sb.append("[用户附带了一张图片，但当前纯文本协议无法解析图片]");
                    }
                }
            }
            return sb.toString();
        }
        return String.valueOf(content);
    }

    public static List<Object> buildMessages(List<Object> openAiMessages, List<Object> tools, Object toolChoice) {
        return buildMessages(openAiMessages, tools, toolChoice, null);
    }

    public static List<Object> buildMessages(List<Object> openAiMessages, List<Object> tools, Object toolChoice, String extraSystem) {
        StringBuilder system = new StringBuilder();
        if (extraSystem != null && !extraSystem.trim().isEmpty()) {
            system.append(extraSystem.trim()).append("\n");
        }
        List<Object> out = new ArrayList<>();
        Map<String, String> toolIdToName = new LinkedHashMap<>();

        for (Object o : openAiMessages) {
            if (!(o instanceof Map)) continue;
            @SuppressWarnings("unchecked") Map<String, Object> msg = (Map<String, Object>) o;
            String role = Json.str(msg, "role");
            if (role == null) role = "user";
            if ("system".equals(role) || "developer".equals(role)) {
                String text = extractContent(msg.get("content"));
                if (!text.trim().isEmpty()) system.append(text).append("\n");
            }
        }
        String toolPrompt = buildToolPrompt(tools, toolChoice);
        if (!toolPrompt.isEmpty()) {
            if (system.length() > 0) system.append('\n');
            system.append(toolPrompt).append('\n');
        }

        boolean systemInjected = false;
        List<String> pendingToolResults = new ArrayList<>();
        for (Object o : openAiMessages) {
            if (!(o instanceof Map)) continue;
            @SuppressWarnings("unchecked") Map<String, Object> msg = (Map<String, Object>) o;
            String role = Json.str(msg, "role");
            if (role == null) role = "user";
            role = role.toLowerCase(java.util.Locale.ROOT);

            if ("system".equals(role) || "developer".equals(role)) continue;

            if ("tool".equals(role) || "function".equals(role)) {
                String id = Json.str(msg, "tool_call_id");
                if (id == null) id = Json.str(msg, "name");
                String name = Json.str(msg, "name");
                if (name == null && id != null) name = toolIdToName.get(id);
                String text = extractContent(msg.get("content"));
                pendingToolResults.add("[工具结果" + (name != null ? " " + name : "") +
                        (id != null ? " id=" + id : "") + "]\n" + text);
                continue;
            }

            flushToolResults(out, pendingToolResults);

            if ("user".equals(role)) {
                String text = extractContent(msg.get("content"));
                if (!systemInjected && system.length() > 0) {
                    text = "[系统指令]\n" + system + "[系统指令结束]\n\n" + text;
                    systemInjected = true;
                }
                out.add(userMessage(text));
            } else if ("assistant".equals(role)) {
                String text = extractContent(msg.get("content"));
                Object tcs = msg.get("tool_calls");
                if (tcs instanceof List && !((List<?>) tcs).isEmpty()) {
                    List<Object> calls = new ArrayList<>();
                    for (Object tco : (List<?>) tcs) {
                        if (!(tco instanceof Map)) continue;
                        @SuppressWarnings("unchecked") Map<String, Object> tc = (Map<String, Object>) tco;
                        Map<String, Object> fn = Json.obj(tc, "function");
                        String name = Json.str(fn, "name");
                        Object rawArgs = fn.get("arguments");
                        Object parsedArgs = (rawArgs instanceof String)
                                ? parseArgs((String) rawArgs)
                                : (rawArgs != null ? rawArgs : new LinkedHashMap<String, Object>());
                        if (name == null || name.isEmpty()) continue;
                        Map<String, Object> call = new LinkedHashMap<>();
                        String callId = Json.str(tc, "id");
                        if (callId != null && !callId.isEmpty()) {
                            call.put("id", callId);
                            toolIdToName.put(callId, name);
                        }
                        call.put("name", name);
                        call.put("arguments", parsedArgs);
                        calls.add(call);
                    }
                    if (!calls.isEmpty()) {
                        if (!text.isEmpty()) text += "\n";
                        text += "<tool_calls>" + Json.write(calls) + "</tool_calls>";
                    }
                }
                if (!text.isEmpty()) out.add(assistantMessage(text));
            }
        }
        flushToolResults(out, pendingToolResults);

        // 上游要求严格的 user/assistant 交替且必须以 user 开头和结尾：
        // 连续同角色会返回“请稍后重试”，以 assistant 结尾会被拒绝。
        normalize(out);

        if (out.isEmpty()) {
            String text = system.length() > 0 ? "[系统指令]\n" + system + "[系统指令结束]\n\n请开始回答。" : "请开始回答。";
            out.add(userMessage(text));
        } else if (system.length() > 0 && !systemInjected) {
            // 没有用户消息时（例如只有 system + assistant 历史），把系统指令挂到最后
            int last = out.size() - 1;
            Object lastObj = out.get(last);
            if (lastObj instanceof Map) {
                @SuppressWarnings("unchecked") Map<String, Object> lm = (Map<String, Object>) lastObj;
                if ("user".equals(lm.get("role"))) {
                    Map<String, Object> content = Json.obj(lm, "content");
                    String input = Json.str(content, "input");
                    content.put("input", "[系统指令]\n" + system + "[系统指令结束]\n\n" + s(input));
                }
            }
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private static void normalize(List<Object> out) {
        List<Map<String, Object>> norm = new ArrayList<>();
        for (Object o : out) {
            if (!(o instanceof Map)) continue;
            Map<String, Object> m = (Map<String, Object>) o;
            String role = String.valueOf(m.get("role"));
            if (norm.isEmpty()) {
                if ("assistant".equals(role)) continue; // 丢弃开头的 assistant
                norm.add(m);
                continue;
            }
            Map<String, Object> last = norm.get(norm.size() - 1);
            String lastRole = String.valueOf(last.get("role"));
            if (role.equals(lastRole)) {
                if ("user".equals(role)) {
                    String a = userInput(last);
                    String b = userInput(m);
                    if (a.isEmpty()) setUserInput(last, b);
                    else if (!b.isEmpty()) setUserInput(last, a + "\n\n" + b);
                } else {
                    String a = s(Json.str(last, "content"));
                    String b = s(Json.str(m, "content"));
                    last.put("content", a.isEmpty() ? b : (b.isEmpty() ? a : a + "\n\n" + b));
                }
            } else {
                norm.add(m);
            }
        }
        if (norm.isEmpty()) {
            out.clear();
            return;
        }
        if ("assistant".equals(String.valueOf(norm.get(norm.size() - 1).get("role")))) {
            // 客户端传了 assistant 预填/结尾，补一条 user 让上游接受
            norm.add((Map<String, Object>) userMessage("请继续。"));
        }
        out.clear();
        out.addAll(norm);
    }

    @SuppressWarnings("unchecked")
    private static String userInput(Map<String, Object> m) {
        Object c = m.get("content");
        if (c instanceof Map) {
            Object v = ((Map<String, Object>) c).get("input");
            return v == null ? "" : String.valueOf(v);
        }
        return s(Json.str(m, "content"));
    }

    @SuppressWarnings("unchecked")
    private static void setUserInput(Map<String, Object> m, String text) {
        Object c = m.get("content");
        if (c instanceof Map) {
            ((Map<String, Object>) c).put("input", text == null ? "" : text);
        } else {
            m.put("content", text == null ? "" : text);
        }
    }

    private static String s(String v) {
        return v == null ? "" : v;
    }

    private static void flushToolResults(List<Object> out, List<String> pending) {
        if (pending.isEmpty()) return;
        StringBuilder sb = new StringBuilder();
        for (String p : pending) {
            if (sb.length() > 0) sb.append("\n\n");
            sb.append(p);
        }
        pending.clear();
        out.add(userMessage("以下是工具返回结果，请据此继续回答用户：\n" + sb));
    }

    private static Object parseArgs(String args) {
        if (args == null || args.trim().isEmpty()) return new LinkedHashMap<String, Object>();
        try {
            Object v = Json.parse(args.trim());
            if (v != null) return v;
        } catch (Exception ignore) {
        }
        return args;
    }

    private static Map<String, Object> userMessage(String text) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("role", "user");
        Map<String, Object> content = new LinkedHashMap<>();
        content.put("input", text == null ? "" : text);
        m.put("content", content);
        return m;
    }

    private static Map<String, Object> assistantMessage(String text) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("role", "assistant");
        m.put("content", text == null ? "" : text);
        return m;
    }

    @SuppressWarnings("unchecked")
    public static boolean toolsEnabled(List<Object> tools, Object toolChoice) {
        if (tools == null || tools.isEmpty()) return false;
        if ("none".equals(toolChoice)) return false;
        if (toolChoice instanceof Map) {
            // OpenAI 也有 {"type":"none"} 这种写法
            String type = Json.str((Map<String, Object>) toolChoice, "type");
            if ("none".equals(type)) return false;
        }
        return true;
    }

    public static String buildToolPrompt(List<Object> tools, Object toolChoice) {
        if (!toolsEnabled(tools, toolChoice)) return "";
        StringBuilder sb = new StringBuilder();
        sb.append("## 可用工具\n你可以调用下列外部工具来完成任务：\n");
        List<String> names = new ArrayList<>();
        for (Object o : tools) {
            if (!(o instanceof Map)) continue;
            @SuppressWarnings("unchecked") Map<String, Object> tool = (Map<String, Object>) o;
            Map<String, Object> fn = Json.obj(tool, "function");
            if (fn.isEmpty()) {
                // 也兼容直接 {name, description, parameters} 的写法
                fn = tool;
            }
            String name = Json.str(fn, "name");
            if (name == null || name.isEmpty()) continue;
            names.add(name);
            String desc = Json.str(fn, "description");
            Object params = fn.get("parameters");
            sb.append("- ").append(name);
            if (desc != null && !desc.trim().isEmpty()) sb.append("：").append(desc.trim());
            sb.append("\n  参数 JSON Schema：").append(params == null ? "{}" : Json.write(params)).append('\n');
        }
        if (names.isEmpty()) return "";
        if ("required".equals(toolChoice)) {
            sb.append("本轮你必须调用至少一个工具。\n");
        } else if (toolChoice instanceof Map) {
            @SuppressWarnings("unchecked") Map<String, Object> tc = (Map<String, Object>) toolChoice;
            String fnName = Json.str(Json.obj(tc, "function"), "name");
            if (fnName != null && !fnName.isEmpty()) {
                sb.append("本轮你必须调用工具 ").append(fnName).append("。\n");
            }
        }
        sb.append(TOOL_PROTOCOL);
        return sb.toString();
    }
}
