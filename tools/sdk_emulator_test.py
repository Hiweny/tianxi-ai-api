#!/usr/bin/env python3
"""用 OpenAI 官方 Python SDK 对模拟器上的服务做兼容性测试。"""
from openai import OpenAI

c = OpenAI(base_url="http://127.0.0.1:18787/v1", api_key="sk-tianxi", timeout=120)

models = c.models.list()
ids = [m.id for m in models.data]
assert "通义千问-3.8-Max" in ids and "豆包-Seed2.0Mini" in ids, ids
print("PASS SDK models.list:", ids[:3])

r = c.chat.completions.create(
    model="豆包-Seed2.0Mini",
    messages=[{"role": "user", "content": "只回复：SDK OK"}],
    max_tokens=32,
)
assert "SDK OK" in (r.choices[0].message.content or ""), r
print("PASS SDK chat non-stream:", r.choices[0].message.content)

stream = c.chat.completions.create(
    model="豆包-Seed2.0Mini",
    messages=[{"role": "user", "content": "数到三"}],
    stream=True,
    stream_options={"include_usage": True},
    max_tokens=64,
)
text = ""
usage = None
for ch in stream:
    if ch.choices and ch.choices[0].delta.content:
        text += ch.choices[0].delta.content
    if ch.usage:
        usage = ch.usage.total_tokens
assert text, "empty stream"
assert usage, "missing stream usage"
print("PASS SDK chat stream:", text, "usage", usage)

tools = [{
    "type": "function",
    "function": {
        "name": "get_weather",
        "description": "查询天气",
        "parameters": {"type": "object", "properties": {"city": {"type": "string"}}, "required": ["city"]},
    },
}]
r = c.chat.completions.create(
    model="通义千问-3.8-Max",
    messages=[{"role": "user", "content": "北京天气怎么样？"}],
    tools=tools,
    max_tokens=256,
)
tc = r.choices[0].message.tool_calls
assert tc and tc[0].function.name == "get_weather" and "北京" in tc[0].function.arguments, r
print("PASS SDK tools:", tc[0].function.name, tc[0].function.arguments)

# 流式 tools（OpenAI SDK 累积 tool_calls）
stream2 = c.chat.completions.create(
    model="通义千问-3.8-Max",
    messages=[{"role": "user", "content": "上海天气怎么样？"}],
    tools=tools,
    stream=True,
    max_tokens=256,
)
acc_name = ""
acc_args = ""
acc_id = ""
acc_done = None
for ch in stream2:
    if not ch.choices:
        continue
    d = ch.choices[0].delta
    if d.tool_calls:
        for t in d.tool_calls:
            if t.id:
                acc_id = t.id
            if t.function:
                acc_name += t.function.name or ""
                acc_args += t.function.arguments or ""
    if ch.choices[0].finish_reason:
        acc_done = ch.choices[0].finish_reason
assert acc_done == "tool_calls" and acc_name == "get_weather" and "上海" in acc_args, (acc_done, acc_name, acc_args)
print("PASS SDK stream tools:", acc_id, acc_name, acc_args)

resp = c.responses.create(model="豆包-Seed2.0Mini", input="用一句话介绍你自己")
assert resp.output_text and resp.status == "completed", resp
print("PASS SDK responses:", resp.output_text[:40])

s = c.responses.create(model="豆包-Seed2.0Mini", input="数到三", stream=True)
streamed = ""
for ev in s:
    if getattr(ev, "type", None) == "response.output_text.delta":
        streamed += ev.delta
assert streamed, "empty responses stream"
print("PASS SDK responses stream:", streamed[:40])
print("ALL SDK TESTS PASSED")
