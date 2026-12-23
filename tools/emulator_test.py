#!/usr/bin/env python3
"""对模拟器中通过 adb forward 暴露的本地 API 进行端到端测试。"""
import json
import sys
import time

import requests

BASE = "http://127.0.0.1:18787"
KEY = "sk-tianxi"
H = {"Authorization": "Bearer " + KEY, "Content-Type": "application/json"}
failures = []


def check(name, cond, detail=""):
    print(("PASS " if cond else "FAIL ") + name + (" | " + str(detail)[:300] if detail else ""), flush=True)
    if not cond:
        failures.append(name)


def wait_health():
    for i in range(40):
        try:
            r = requests.get(BASE + "/healthz", timeout=3)
            if r.status_code == 200:
                print("health:", r.text[:300])
                return True
        except Exception as e:
            pass
        time.sleep(1.5)
    return False


def main():
    if not wait_health():
        print("FAIL health check timeout")
        sys.exit(1)

    # 1. models metadata
    r = requests.get(BASE + "/v1/models", headers=H, timeout=30)
    check("GET /v1/models 200", r.status_code == 200, r.status_code)
    models = r.json().get("data", [])
    ids = [m.get("id") for m in models]
    check("models count >= 11", len(models) >= 11, len(models))
    check("models use Chinese names", "通义千问-3.8-Max" in ids and "豆包-Seed2.0Mini" in ids, ids[:4])
    first = models[0] if models else {}
    check("model metadata context_length", isinstance(first.get("context_length"), int) and first.get("context_length") > 0, first.get("context_length"))
    check("model metadata supports_tools", first.get("supports_tools") is True)
    check("model metadata supports_vision", first.get("supports_vision") is False)
    check("model metadata capabilities", isinstance(first.get("capabilities"), dict) and first["capabilities"].get("tool_call") is True)
    check("model metadata performance", isinstance(first.get("performance"), dict), first.get("performance"))
    check("model metadata architecture", isinstance(first.get("architecture"), dict) and first["architecture"].get("modality") == "text->text", first.get("architecture"))
    check("model metadata top_provider", isinstance(first.get("top_provider"), dict) and first["top_provider"].get("context_length", 0) > 0, first.get("top_provider"))
    check("model metadata supported_parameters", "tools" in (first.get("supported_parameters") or []), first.get("supported_parameters"))
    check("model metadata permission", isinstance(first.get("permission"), list) and len(first["permission"]) > 0, first.get("permission"))
    check("model metadata max_completion_tokens", first.get("max_completion_tokens", 0) > 0, first.get("max_completion_tokens"))

    # 1b. model detail + alias
    r = requests.get(BASE + "/v1/models/" + requests.utils.quote("通义千问-3.8-Max"), headers=H, timeout=20)
    check("GET /v1/models/{id}", r.status_code == 200 and r.json().get("id") == "通义千问-3.8-Max", r.text[:160])
    r = requests.get(BASE + "/api/models", headers=H, timeout=20)
    check("GET /api/models alias", r.status_code == 200 and len(r.json().get("data", [])) >= 11, r.status_code)

    # 2. non-stream chat with Chinese model name
    r = requests.post(BASE + "/v1/chat/completions", headers=H, json={
        "model": "豆包-Seed2.0Mini",
        "messages": [{"role": "user", "content": "只回复：OK"}],
        "max_tokens": 32,
    }, timeout=120)
    ok_json = {}
    try:
        ok_json = r.json()
    except Exception:
        pass
    check("chat non-stream 200", r.status_code == 200, r.text[:200])
    content = ""
    if ok_json.get("choices"):
        content = ok_json["choices"][0].get("message", {}).get("content") or ""
    check("chat non-stream content", "OK" in content, content)
    check("chat non-stream usage", (ok_json.get("usage") or {}).get("total_tokens", 0) > 0, ok_json.get("usage"))
    check("chat response model uses name", ok_json.get("model") == "豆包-Seed2.0Mini", ok_json.get("model"))

    # 3. streaming chat + usage chunk
    r = requests.post(BASE + "/v1/chat/completions", headers=H, json={
        "model": "豆包-Seed2.0Mini",
        "stream": True,
        "stream_options": {"include_usage": True},
        "messages": [{"role": "user", "content": "数到三"}],
        "max_tokens": 64,
    }, stream=True, timeout=120)
    streamed = ""
    saw_done = False
    saw_usage = False
    for raw in r.iter_lines(decode_unicode=False):
        if not raw:
            continue
        line = raw.decode("utf-8", "replace")
        if not line.startswith("data:"):
            continue
        payload = line[5:].strip()
        if payload == "[DONE]":
            saw_done = True
            break
        try:
            o = json.loads(payload)
        except Exception:
            continue
        ch = o.get("choices") or []
        if ch:
            streamed += (ch[0].get("delta") or {}).get("content") or ""
        if o.get("usage"):
            saw_usage = True
    check("chat stream content", len(streamed) > 0, streamed)
    check("chat stream [DONE]", saw_done)
    check("chat stream usage chunk", saw_usage)

    # 4. tools
    tools = [{"type": "function", "function": {"name": "get_weather", "description": "查询天气", "parameters": {
        "type": "object", "properties": {"city": {"type": "string"}}, "required": ["city"]}}}]
    r = requests.post(BASE + "/v1/chat/completions", headers=H, json={
        "model": "通义千问-3.8-Max",
        "messages": [{"role": "user", "content": "北京今天天气怎么样？"}],
        "tools": tools,
        "max_tokens": 256,
    }, timeout=120)
    tcs = []
    try:
        tcs = r.json()["choices"][0]["message"].get("tool_calls") or []
    except Exception:
        pass
    check("tools tool_calls", r.status_code == 200 and bool(tcs), r.text[:200])
    if tcs:
        check("tools function name", tcs[0]["function"]["name"] == "get_weather", tcs[0])
        check("tools arguments city", "北京" in tcs[0]["function"]["arguments"], tcs[0]["function"]["arguments"])

    # 4b. streaming tools: content 实时流式 + tool_calls 增量 + finish_reason=tool_calls
    r = requests.post(BASE + "/v1/chat/completions", headers=H, json={
        "model": "通义千问-3.8-Max", "stream": True, "tools": tools,
        "messages": [{"role": "user", "content": "上海今天天气怎么样？"}], "max_tokens": 256,
    }, stream=True, timeout=120)
    stream_tc = {}
    stream_finish = None
    for raw in r.iter_lines(decode_unicode=False):
        if not raw:
            continue
        line = raw.decode("utf-8", "replace")
        if not line.startswith("data:"):
            continue
        payload = line[5:].strip()
        if payload == "[DONE]":
            break
        try:
            o = json.loads(payload)
        except Exception:
            continue
        ch = o.get("choices") or []
        if not ch:
            continue
        d = ch[0].get("delta") or {}
        for tc in d.get("tool_calls") or []:
            e = stream_tc.setdefault(tc.get("index", 0), {"id": "", "name": "", "arguments": ""})
            e["id"] = tc.get("id") or e["id"]
            fn = tc.get("function") or {}
            e["name"] += fn.get("name") or ""
            e["arguments"] += fn.get("arguments") or ""
        if ch[0].get("finish_reason"):
            stream_finish = ch[0]["finish_reason"]
    check("stream tools finish_reason", stream_finish == "tool_calls", stream_finish)
    check("stream tools tool_calls", bool(stream_tc) and list(stream_tc.values())[0]["name"] == "get_weather",
          stream_tc)
    if stream_tc:
        first_tc = list(stream_tc.values())[0]
        check("stream tools args city", "上海" in first_tc["arguments"], first_tc["arguments"])
        # 工具结果回传（非流式）
        msgs = [
            {"role": "user", "content": "上海今天天气怎么样？"},
            {"role": "assistant", "content": None, "tool_calls": [{
                "id": first_tc["id"], "type": "function",
                "function": {"name": first_tc["name"], "arguments": first_tc["arguments"]}}]},
            {"role": "tool", "tool_call_id": first_tc["id"], "name": first_tc["name"],
             "content": "{\"temperature\":22,\"condition\":\"多云\"}"},
        ]
        r = requests.post(BASE + "/v1/chat/completions", headers=H, json={
            "model": "通义千问-3.8-Max", "messages": msgs, "tools": tools, "max_tokens": 256,
        }, timeout=120)
        c2 = ""
        try:
            c2 = r.json()["choices"][0]["message"].get("content") or ""
        except Exception:
            pass
        check("stream tools followup", r.status_code == 200 and len(c2.strip()) > 0, (r.status_code, c2[:80]))

    # 5. legacy completions
    r = requests.post(BASE + "/v1/completions", headers=H, json={
        "model": "豆包-Seed2.0Mini", "prompt": "用一句话介绍自己", "max_tokens": 80,
    }, timeout=120)
    ok_completion = r.status_code == 200 and r.json().get("choices")
    check("legacy /v1/completions", bool(ok_completion), r.text[:200])

    # 6. Responses API non-stream
    r = requests.post(BASE + "/v1/responses", headers=H, json={
        "model": "豆包-Seed2.0Mini", "input": "用一句话介绍你自己",
    }, timeout=120)
    resp_obj = {}
    try:
        resp_obj = r.json()
    except Exception:
        pass
    check("responses non-stream", r.status_code == 200 and resp_obj.get("status") == "completed", r.text[:200])
    check("responses usage", (resp_obj.get("usage") or {}).get("total_tokens", 0) > 0, resp_obj.get("usage"))

    # 7. Responses API stream
    r = requests.post(BASE + "/v1/responses", headers=H, json={
        "model": "豆包-Seed2.0Mini", "input": "数到三", "stream": True,
    }, stream=True, timeout=120)
    events = []
    text = ""
    for raw in r.iter_lines(decode_unicode=False):
        if not raw:
            continue
        line = raw.decode("utf-8", "replace")
        if line.startswith("data:"):
            try:
                o = json.loads(line[5:].strip())
                events.append(o.get("type"))
                if o.get("type") == "response.output_text.delta":
                    text += o.get("delta", "")
            except Exception:
                pass
    check("responses stream text", len(text) > 0, text)
    check("responses stream completed", "response.completed" in events, events[-3:])

    # 8. usage endpoint
    r = requests.get(BASE + "/v1/usage", headers=H, timeout=30)
    check("GET /v1/usage", r.status_code == 200 and (r.json().get("total") or {}).get("requests", 0) > 0, r.text[:200])

    # 9. unsupported endpoint -> 501 JSON
    r = requests.post(BASE + "/v1/embeddings", headers=H, json={}, timeout=30)
    check("unsupported embeddings 501", r.status_code == 501 and (r.json().get("error") or {}).get("code") == "unsupported_endpoint", r.text[:200])

    # 10. 多轮消息结构兼容（尾部 assistant / 连续 user / 无 system 交替）
    cases = [
        ("trailing assistant", [
            {"role": "system", "content": "你是AI助手"},
            {"role": "user", "content": "你好"},
            {"role": "assistant", "content": "你好！"},
        ]),
        ("consecutive user", [
            {"role": "user", "content": "你好"},
            {"role": "user", "content": "在吗"},
            {"role": "assistant", "content": "在的"},
            {"role": "user", "content": "只回复：OK"},
        ]),
    ]
    for name, msgs in cases:
        r = requests.post(BASE + "/v1/chat/completions", headers=H, json={
            "model": "DeepSeek-V4FlA", "messages": msgs, "max_tokens": 64,
        }, timeout=120)
        c = ""
        try:
            c = r.json()["choices"][0]["message"].get("content") or ""
        except Exception:
            pass
        check("history " + name, r.status_code == 200 and len(c.strip()) > 0 and "请稍后重试" not in c,
              (r.status_code, c[:80], r.text[:120] if r.status_code != 200 else ""))

    if failures:
        print("FAILED:", failures)
        sys.exit(1)
    print("ALL TESTS PASSED")


if __name__ == "__main__":
    main()
