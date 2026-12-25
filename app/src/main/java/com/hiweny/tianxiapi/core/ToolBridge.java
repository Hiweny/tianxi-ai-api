package com.hiweny.tianxiapi.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 工具调用解析 / 流式防泄漏。
 *
 * 模型被要求在需要时输出：<tool_calls>[{"name":"x","arguments":{...}}]</tool_calls>
 * 但实际输出经常"写残"（缺闭合、加代码块、裸 JSON、偶发全角括号），所以这里做宽容识别。
 */
public final class ToolBridge {

    public static class Call {
        public String name;
        public String id;
        public String arguments; // JSON object text
    }

    private static final Pattern OPEN = Pattern.compile(
            "@@\\s*tool[_-]?calls?\\s*@@|<\\s*tool[_-]?calls?\\s*>|\\[\\[\\s*tool[_-]?calls?\\s*\\]\\]",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern FENCED = Pattern.compile("```(?:json|tool_call[s]?)\\s*([\\s\\S]*?)```", Pattern.CASE_INSENSITIVE);
    private static final Pattern FENCED_OPEN = Pattern.compile("^\\s*```\\s*(?:json|tool_call[s]?)?\\s*[\\[{]", Pattern.CASE_INSENSITIVE);

    /** 从完整回答里提取工具调用；不修改原文。 */
    public static List<Call> parse(String text) {
        return parse(text, null);
    }

    /**
     * 从完整回答里提取工具调用。
     *
     * @param allowedNames 本次请求声明的工具名；仅在"没有任何标记、纯裸 JSON"时用于避免把普通 JSON 回答误判成工具调用
     */
    public static List<Call> parse(String text, Set<String> allowedNames) {
        List<Call> out = new ArrayList<>();
        if (text == null || text.isEmpty()) return out;

        int idx = indexOfOpen(text);
        String candidate = null;
        boolean bare = false;
        if (idx >= 0) {
            candidate = text.substring(idx);
        } else {
            Matcher f = FENCED.matcher(text);
            while (f.find()) {
                String body = f.group(1).trim();
                if (body.startsWith("[") || body.startsWith("{") || body.contains("\"name\"")) {
                    candidate = body;
                    break;
                }
            }
            if (candidate == null) {
                String trim = text.trim();
                if (trim.startsWith("[") || trim.startsWith("{")) {
                    candidate = trim;
                    bare = true;
                }
            }
        }
        if (candidate == null) return out;

        String json = extractJsonArray(candidate);
        if (json == null) return out;
        Object parsed = null;
        try { parsed = Json.parse(json); } catch (Exception ignore) { }
        if (parsed == null) return out;

        List<Object> arr;
        if (parsed instanceof List) {
            arr = Json.parseArr(json);
        } else if (parsed instanceof Map) {
            Map<String, Object> m = Json.parseObj(json);
            Object tcs = m.get("tool_calls");
            if (tcs == null) tcs = m.get("calls");
            if (tcs instanceof List) arr = Json.parseArr(Json.write(tcs));
            else arr = new ArrayList<>();
            if (arr.isEmpty() && (m.containsKey("name") || m.containsKey("tool"))) arr.add(m);
        } else {
            arr = new ArrayList<>();
        }

        for (Object o : arr) {
            if (!(o instanceof Map)) continue;
            @SuppressWarnings("unchecked")
            Map<String, Object> m = (Map<String, Object>) o;
            Call c = new Call();
            c.name = Json.str(m, "name");
            if (c.name == null) c.name = Json.str(m, "tool");
            if (c.name == null) c.name = Json.str(m, "tool_name");
            if (c.name == null || c.name.isEmpty()) continue;
            // 裸 JSON 只在工具名确实是本次声明的工具时才视为调用，避免把普通 JSON 回答当工具
            if (bare && allowedNames != null && !allowedNames.isEmpty() && !allowedNames.contains(c.name)) {
                continue;
            }
            Object args = m.containsKey("arguments") ? m.get("arguments")
                    : (m.containsKey("args") ? m.get("args") : m.get("parameters"));
            if (args instanceof String) {
                String s = ((String) args).trim();
                c.arguments = s.isEmpty() ? "{}" : (s.startsWith("{") || s.startsWith("[") ? s : "{\"value\":" + Json.write(s) + "}");
            } else if (args != null) {
                c.arguments = Json.write(args);
            } else {
                c.arguments = "{}";
            }
            c.id = "call_" + Long.toHexString(System.nanoTime()) + "_" + out.size();
            out.add(c);
        }
        return out;
    }

    /**
     * 判断模型输出是否"看起来想调用工具"（含未闭合标记/残缺 JSON），用于判断流式是否中途被打断。
     */
    public static boolean looksLikeToolOutput(String text, Set<String> allowedNames) {
        if (text == null || text.isEmpty()) return false;
        if (indexOfOpen(text) >= 0) return true;
        Matcher f = FENCED.matcher(text);
        while (f.find()) {
            String b = f.group(1).trim();
            if (b.startsWith("[") || b.startsWith("{")) return true;
        }
        if (FENCED_OPEN.matcher(text).find()) return true;
        String trim = text.trim();
        if (trim.startsWith("[") || trim.startsWith("{")) {
            if (allowedNames != null && !allowedNames.isEmpty()) {
                for (String n : allowedNames) {
                    if (trim.contains("\"" + n + "\"")) return true;
                }
            } else if (trim.contains("\"name\"")) {
                return true;
            }
        }
        return false;
    }

    /** 去掉正文里的工具标记（避免泄漏给终端用户）。 */
    public static String stripMarkup(String text) {
        if (text == null) return "";
        int i = indexOfOpen(text);
        if (i >= 0) text = text.substring(0, i);
        text = text.replaceAll("(?i)@@\\s*end\\s*@@|@@\\s*tool[_-]?calls?\\s*@@", "");
        text = text.replaceAll("(?i)<\\s*/?\\s*tool[_-]?calls?\\s*>", "");
        text = text.replaceAll("(?i)tool[_-]?calls?>", "");
        return text.trim();
    }

    private static int indexOfOpen(String s) {
        Matcher m = OPEN.matcher(s);
        return m.find() ? m.start() : -1;
    }

    /** 从含 <tool_calls> 的片段中截出 JSON 数组（括号配平，容忍多余文字）。 */
    public static String extractJsonArray(String s) {
        if (s == null) return null;
        int start = -1;
        char open = 0, close = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '[') { start = i; open = '['; close = ']'; break; }
            if (c == '{') { start = i; open = '{'; close = '}'; break; }
        }
        if (start < 0) return null;
        int depth = 0;
        boolean inStr = false, esc = false;
        for (int i = start; i < s.length(); i++) {
            char c = s.charAt(i);
            if (inStr) {
                if (esc) esc = false;
                else if (c == '\\') esc = true;
                else if (c == '"') inStr = false;
                continue;
            }
            if (c == '"') { inStr = true; continue; }
            if (c == open) depth++;
            else if (c == close) {
                depth--;
                if (depth == 0) return s.substring(start, i + 1);
            }
        }
        return null;
    }

    /**
     * 流式闸门：把"可能要变成工具调用"的尾部先扣住，确认不是标记后再放行，
     * 保证不会把 <tool_calls> 片段先吐给客户端。
     * 纯裸 JSON（整个回答以 { 或 [ 开头）也会先扣住，结束时再判断是否工具调用。
     */
    public static class StreamGate {
        private final Set<String> toolNames;
        private final StringBuilder hold = new StringBuilder();
        private boolean blocked = false;
        private boolean anyTool = false;
        private boolean jsonHold = false;
        private boolean released = false;

        public StreamGate() {
            this(null);
        }

        public StreamGate(Set<String> toolNames) {
            this.toolNames = toolNames;
        }

        public String feed(String delta) {
            if (delta == null || delta.isEmpty()) return "";
            hold.append(delta);
            if (blocked) return "";
            if (jsonHold) {
                if (!canReleaseJsonHold()) return "";
                jsonHold = false;
            }
            if (!released) {
                String probe = hold.toString().trim();
                if (!probe.isEmpty() && (probe.charAt(0) == '{' || probe.charAt(0) == '[')) {
                    // 先扣住，确认不是裸 JSON 工具调用后再放行（正常 JSON 回答会有短暂延迟）
                    jsonHold = true;
                    return "";
                }
            }
            String low = hold.toString().toLowerCase(Locale.ROOT);
            int idx = indexOfOpen(low);
            if (idx < 0) idx = low.indexOf("[[tool");
            if (idx >= 0) {
                anyTool = true;
                blocked = true;
                String out = hold.substring(0, idx);
                hold.delete(0, idx);
                if (!out.isEmpty()) released = true;
                return out;
            }
            // 扣住可能是标记前缀的尾部
            int keep = prefixSuffixLen(hold);
            int emitLen = hold.length() - keep;
            if (emitLen > 0) {
                String out = hold.substring(0, emitLen);
                hold.delete(0, emitLen);
                released = true;
                return out;
            }
            return "";
        }

        public boolean sawTool() { return anyTool || blocked; }

        /** 是否正在扣住内容（含潜在的裸 JSON 工具调用）——可用于提前发响应头/心跳 */
        public boolean isCandidate() { return anyTool || blocked || jsonHold; }

        /** 缓冲足够长且完全不像工具调用时尽早放行，避免普通 JSON 回答被整段延迟 */
        private boolean canReleaseJsonHold() {
            String trim = hold.toString().trim();
            if (trim.length() < 32) return false;
            if (trim.contains("\"name\"") || trim.contains("\"tool")) return false;
            if (toolNames != null && !toolNames.isEmpty()) {
                for (String n : toolNames) {
                    if (n != null && trim.contains(n)) return false;
                }
            }
            return true;
        }

        public String finish() {
            if (jsonHold) {
                String all = hold.toString();
                hold.setLength(0);
                jsonHold = false;
                List<Call> calls = ToolBridge.parse(all, toolNames);
                if (!calls.isEmpty()) {
                    anyTool = true;
                    blocked = true;
                    return "";
                }
                released = true;
                return all;
            }
            if (blocked) return "";
            String out = hold.toString();
            hold.setLength(0);
            if (!out.isEmpty()) released = true;
            return out;
        }

        public String heldText() { return hold.toString(); }

        private static final String[] MARKS = {"@@tool_calls@@", "@@end@@", "<tool_calls>", "<tool-calls>", "<toolcall", "<tool_call>", "[[tool_calls]]"};

        private static int prefixSuffixLen(StringBuilder sb) {
            int best = 0;
            int max = Math.min(16, sb.length());
            String s = sb.toString();
            for (String m : MARKS) {
                for (int len = 1; len <= Math.min(max, m.length()); len++) {
                    if (m.regionMatches(true, 0, s, s.length() - len, len)) {
                        if (len > best) best = len;
                    }
                }
            }
            return best;
        }
    }

    /** 构造 OpenAI 格式的 tool_calls 数组 */
    public static List<Object> toOpenAi(List<Call> calls) {
        List<Object> out = new ArrayList<>();
        for (Call c : calls) {
            Map<String, Object> fn = new LinkedHashMap<>();
            fn.put("name", c.name);
            fn.put("arguments", c.arguments);
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", c.id);
            item.put("type", "function");
            item.put("function", fn);
            out.add(item);
        }
        return out;
    }
}
