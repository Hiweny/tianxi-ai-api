# OpenAI 兼容接口说明

APK 启动后会在手机本地启动一个 HTTP 服务，默认监听 `0.0.0.0:8787`，同一局域网内的设备均可访问。

- 本机 Base URL：`http://127.0.0.1:8787/v1`
- 局域网 Base URL：`http://<手机局域网IP>:8787/v1`（APK 首页直接显示）
- 默认 API Key：`sk-tianxi`（可在 APK 内修改；留空表示不鉴权）

## 1. 支持的接口

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/v1/models` | 模型列表（OpenAI `list` 格式） |
| GET | `/v1/models/{id}` | 单个模型 |
| POST | `/v1/chat/completions` | 对话补全，支持 `stream`、`tools`、多轮 messages |
| GET | `/healthz` | 健康检查 |
| GET | `/` | 简易状态页（浏览器打开） |

所有接口均返回 CORS 头，支持 `OPTIONS` 预检。

## 2. 鉴权

如果 APK 中设置了 API Key（默认 `sk-tianxi`），`/v1/*` 需要以下任意一种方式：

```http
Authorization: Bearer sk-tianxi
```

或：

```http
x-api-key: sk-tianxi
```

未通过鉴权返回：

```json
{"error":{"message":"无效的 API Key，请在请求头携带 Authorization: Bearer <key>","type":"invalid_request_error","code":"invalid_api_key"}}
```

## 3. 模型列表

```bash
curl http://127.0.0.1:8787/v1/models \
  -H "Authorization: Bearer sk-tianxi"
```

返回示例：

```json
{
  "object": "list",
  "data": [
    {
      "id": "aly-20260806105240-nmzkl",
      "object": "model",
      "created": 1798036036,
      "owned_by": "lenovo",
      "name": "千问3.8-max",
      "short_name": "通义千问-3.8-Max",
      "description": "旗舰级大模型，胜任编程办公与复杂推理任务"
    }
  ]
}
```

`model` 参数可以使用 `id`，也可以使用 `name`、`short_name`（本服务会解析成对应 `id`）；留空或使用 `auto/default/tianxi` 时使用 APK 中配置的默认模型。

## 4. 对话补全

### 4.1 非流式

```bash
curl http://127.0.0.1:8787/v1/chat/completions \
  -H "Content-Type: application/json" \
  -H "Authorization: Bearer sk-tianxi" \
  -d '{
    "model": "aly-20260806105240-nmzkl",
    "messages": [
      {"role": "system", "content": "你是一个简洁的助手。"},
      {"role": "user", "content": "用一句话介绍你自己"}
    ]
  }'
```

响应：

```json
{
  "id": "chatcmpl-...",
  "object": "chat.completion",
  "created": 1798036043,
  "model": "aly-20260806105240-nmzkl",
  "choices": [
    {
      "index": 0,
      "message": {"role": "assistant", "content": "我是通义千问……"},
      "finish_reason": "stop"
    }
  ],
  "usage": {"prompt_tokens": 20, "completion_tokens": 28, "total_tokens": 48}
}
```

### 4.2 流式

```bash
curl -N http://127.0.0.1:8787/v1/chat/completions \
  -H "Content-Type: application/json" \
  -H "Authorization: Bearer sk-tianxi" \
  -d '{
    "model": "hsyq-20260408171910-zwugp",
    "stream": true,
    "messages": [{"role": "user", "content": "数到三"}]
  }'
```

返回标准 OpenAI SSE：

```text
data: {"id":"chatcmpl-...","object":"chat.completion.chunk","created":...,"model":"...","choices":[{"index":0,"delta":{"role":"assistant","content":""},"finish_reason":null}]}

data: {"id":"chatcmpl-...","object":"chat.completion.chunk","created":...,"model":"...","choices":[{"index":0,"delta":{"content":"一"},"finish_reason":null}]}

data: {"id":"chatcmpl-...","object":"chat.completion.chunk","created":...,"model":"...","choices":[{"index":0,"delta":{},"finish_reason":"stop"}]}

data: [DONE]
```

若请求带 `"stream_options":{"include_usage":true}`，会在结束块后额外发送一个 `choices: []` 且带 `usage` 的 chunk（与 OpenAI 行为一致）。

如果上游返回了思考内容，流式 delta 中会出现 `reasoning_content`，非流式 `message.reasoning_content` 中也会包含；不使用该字段的客户端会自动忽略。

### 4.3 多轮对话

直接按 OpenAI 规范回传完整 `messages`：

```json
{
  "model": "aly-20260806105240-nmzkl",
  "messages": [
    {"role": "user", "content": "我叫小明，请记住我的名字。"},
    {"role": "assistant", "content": "好的，小明。"},
    {"role": "user", "content": "我叫什么名字？"}
  ]
}
```

`system` / `developer` 消息会被合并到首条用户消息前面；`assistant` 历史会按上游要求的字符串格式转换。

### 4.4 工具调用（tools / tool_calls）

请求：

```bash
curl http://127.0.0.1:8787/v1/chat/completions \
  -H "Content-Type: application/json" \
  -H "Authorization: Bearer sk-tianxi" \
  -d '{
    "model": "aly-20260806105240-nmzkl",
    "messages": [{"role": "user", "content": "北京今天天气怎么样？"}],
    "tools": [{
      "type": "function",
      "function": {
        "name": "get_weather",
        "description": "查询指定城市的天气",
        "parameters": {
          "type": "object",
          "properties": {"city": {"type": "string", "description": "城市名"}},
          "required": ["city"]
        }
      }
    }]
  }'
```

响应：

```json
{
  "id": "chatcmpl-...",
  "object": "chat.completion",
  "choices": [{
    "index": 0,
    "message": {
      "role": "assistant",
      "content": null,
      "tool_calls": [{
        "id": "call_..._0",
        "type": "function",
        "function": {"name": "get_weather", "arguments": "{\"city\":\"北京\"}"}
      }]
    },
    "finish_reason": "tool_calls"
  }]
}
```

拿到工具结果后按 OpenAI 规范回传：

```json
{
  "model": "aly-20260806105240-nmzkl",
  "messages": [
    {"role": "user", "content": "北京今天天气怎么样？"},
    {"role": "assistant", "content": null, "tool_calls": [{"id": "call_1", "type": "function", "function": {"name": "get_weather", "arguments": "{\"city\":\"北京\"}"}}]},
    {"role": "tool", "tool_call_id": "call_1", "name": "get_weather", "content": "{\"temperature\":18,\"condition\":\"晴\"}"}
  ],
  "tools": [ /* 同上 */ ]
}
```

服务会返回基于工具结果的最终自然语言回答。

说明：

- `tool_choice` 支持 `"auto"`（默认）、`"none"`、`"required"`、以及指定函数 `{"type":"function","function":{"name":"get_weather"}}`；
- 工具调用是通过文本协议注入实现的，不是上游原生 function calling；对 11 个模型的实测全部通过（见 `docs/api-research.md`）；
- 流式 `tools` 请求会等完整回复解析后，再以标准 `delta.tool_calls` 形式输出；
- 当 `tools` 为空或 `tool_choice="none"` 时，按普通文本对话处理。

## 5. 使用 OpenAI 官方 SDK

```python
from openai import OpenAI

client = OpenAI(
    base_url="http://127.0.0.1:8787/v1",
    api_key="sk-tianxi",
)

resp = client.chat.completions.create(
    model="aly-20260806105240-nmzkl",
    messages=[{"role": "user", "content": "你好，介绍一下你自己"}],
)
print(resp.choices[0].message.content)

# 流式
stream = client.chat.completions.create(
    model="hsyq-20260408171910-zwugp",
    messages=[{"role": "user", "content": "数到三"}],
    stream=True,
)
for chunk in stream:
    if chunk.choices and chunk.choices[0].delta.content:
        print(chunk.choices[0].delta.content, end="", flush=True)
```

Node.js 等其他 OpenAI SDK、Cherry Studio、ChatBox、NextChat、LobeChat 等支持自定义 OpenAI Base URL 的客户端均可直接使用。

## 6. 错误格式

错误统一为：

```json
{"error":{"message":"...","type":"...","param":null,"code":"..."}}
```

| HTTP | 场景 | code |
| --- | --- | --- |
| 400 | JSON 非法、缺少 messages | `invalid_json` / `missing_messages` |
| 400 | 上下文长度超限 | `context_length_exceeded` |
| 401 | API Key 错误或上游 Token 失效 | `invalid_api_key` |
| 404 | 模型不存在 / 路径不存在 | `model_not_found` / `not_found` |
| 429 | 上游限流 | `rate_limit_exceeded` |
| 502 | 上游异常 | `upstream_error` |

## 7. 行为与限制

- `stream`：支持；上游始终使用 SSE，本服务按需转为 OpenAI SSE 或聚合 JSON；
- `max_tokens` / `max_completion_tokens`：映射到上游 `maxOutputTokens`，限制 1–16384；默认 2048；
- `temperature`、`top_p`、`stop`、`presence_penalty`、`frequency_penalty`：接收但不会传给上游（上游接口未暴露）；
- `n`：只支持 1；其他值不会报错但只返回 1 个 choice；
- 图片/多模态：纯文本模型，内容数组中的 `text` 会被保留，`image_url` 会被替换为说明文字；
- 系统指令：`system/developer` 会前置合并到首条 `user` 消息（上游不支持 `system` 角色）；
- 上下文长度：由具体模型决定，超出会返回 400；客户端应自行控制历史长度；
- 每个请求都会生成新的上游 `sessionId`，服务端不保存对话状态（无状态，完全依赖客户端回传 history）。

## 8. Python 通用客户端

仓库提供 [`clients/python/tianxi_ai_client.py`](../clients/python/tianxi_ai_client.py)，内嵌协议所需的 RSA 私钥与 AES 参数，可直接不经过 APK 调用模型广场：

```bash
pip install requests cryptography
python3 clients/python/tianxi_ai_client.py list
python3 clients/python/tianxi_ai_client.py chat aly-20260806105240-nmzkl "你好"
```

也可以把它作为模块导入（`guest_token`、`get_models`、`chat`），供其他语言/客户端参考协议实现。
