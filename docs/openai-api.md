# OpenAI 兼容接口说明（v1.1.0）

APK 启动后会在手机本地启动 HTTP 服务，默认监听 `0.0.0.0:8787`。

- 本机 Base URL：`http://127.0.0.1:8787/v1`
- 局域网 Base URL：`http://<手机局域网IP>:8787/v1`（APK 首页显示）
- 默认 API Key：`sk-tianxi`（可在 APK 内修改；留空表示不鉴权）

## 1. 接口总览

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/v1/models` | 模型列表（含上下文、能力、参数、性能实测） |
| GET | `/v1/models/{id}` | 单个模型 |
| POST | `/v1/chat/completions` | Chat Completions，支持流式、多轮、tools、`response_format` |
| POST | `/v1/completions` | 旧版文本补全（映射到模型对话） |
| POST | `/v1/responses` | 新版 Responses API，支持非流式 / 流式 / function tools |
| GET | `/v1/usage` | 服务运行以来的 Token 使用统计（本服务扩展） |
| GET | `/dashboard/billing/usage` | OpenAI 旧版用量接口兼容 |
| GET | `/dashboard/billing/subscription` | OpenAI 旧版订阅信息兼容 |
| GET | `/healthz` | 健康检查 |
| GET | `/` | 简易状态页 |

未实现的接口（`/v1/embeddings`、`/v1/images/*`、`/v1/audio/*`、`/v1/files`、`/v1/moderations`、`/v1/batches`、`/v1/fine_tuning/*` 等）不会返回 404，而是返回标准 OpenAI 错误格式的 `HTTP 501`：

```json
{"error":{"message":"天禧模型广场未提供该接口: /v1/embeddings","type":"invalid_request_error","param":null,"code":"unsupported_endpoint"}}
```

## 2. 鉴权

`/v1/*` 与 `/dashboard/*` 需要以下任意一种方式（API Key 留空则全部放行）：

```http
Authorization: Bearer sk-tianxi
```

或 `x-api-key: sk-tianxi`。错误时返回 `401 invalid_api_key`。

## 3. 模型列表：中文名称 + 完整元数据

**对外模型 id 直接使用模型广场的中文名称**（如 `通义千问-3.8-Max`），不再使用 `aly-2026...` 这种内部 ID。内部 ID 仍作为别名兼容（旧配置不需要改）。

```bash
curl http://127.0.0.1:8787/v1/models \
  -H "Authorization: Bearer sk-tianxi"
```

单个模型对象示例：

```json
{
  "id": "通义千问-3.8-Max",
  "object": "model",
  "created": 1798036036,
  "owned_by": "lenovo",

  "name": "通义千问-3.8-Max",
  "display_name": "通义千问-3.8-Max",
  "short_name": "通义千问-3.8-Max",
  "model_name": "千问3.8-max",
  "upstream_model_id": "aly-20260806105240-nmzkl",
  "model_code": "aly-20260806105240-nmzkl",
  "description": "旗舰级大模型，胜任编程办公与复杂推理任务",
  "vendor": "阿里云",
  "family": "通义千问",

  "context_length": 256000,
  "context_window": 256000,
  "max_context_tokens": 256000,
  "max_input_tokens": 256000,
  "max_output_tokens": 16384,
  "max_tokens": 16384,

  "supports_tools": true,
  "supports_function_calling": true,
  "supports_vision": false,
  "supports_streaming": true,
  "supports_reasoning": false,
  "supports_parallel_tool_calls": true,
  "supports_system_prompt": true,
  "supports_json_mode": true,
  "supports_response_format": true,

  "capabilities": {
    "vision": false,
    "attachment": false,
    "tools": true,
    "tool_call": true,
    "function_calling": true,
    "streaming": true,
    "reasoning": false,
    "parallel_tool_calls": true,
    "system_prompt": true,
    "json_mode": true,
    "json_mode_type": "prompted",
    "input_modalities": ["text"],
    "output_modalities": ["text"]
  },
  "modalities": {"input": ["text"], "output": ["text"]},
  "input_modalities": ["text"],
  "output_modalities": ["text"],

  "parameters": {
    "max_tokens": true,
    "max_output_tokens": true,
    "stream": true,
    "tools": true,
    "parallel_tool_calls": true,
    "system_prompt": true,
    "response_format": true,
    "temperature": false,
    "top_p": false,
    "presence_penalty": false,
    "frequency_penalty": false,
    "stop": false,
    "logprobs": false,
    "seed": false,
    "vision": false
  },

  "performance": {"ttft_ms": 2410, "throughput_tps": 38.9, "measured_at": "2026-12-23"},
  "usage": {
    "free": true,
    "guest": true,
    "requires_login": false,
    "rate_limit_concurrency_tested": 20,
    "rate_limit_observed": false
  },
  "tags": ["text", "tools", "streaming"]
}
```

字段说明：

| 字段 | 说明 |
| --- | --- |
| `id` | 对外模型名（中文），调用时可直接填入 `model` |
| `upstream_model_id` | 天禧模型广场内部 ID（`aly-...` 等），仅作兼容别名 |
| `context_length` / `context_window` / `max_context_tokens` | 实测可用的安全上下文 token 数 |
| `max_output_tokens` | 本服务允许的最大输出 token（16384） |
| `supports_vision` | 均为 `false`：当前模型广场 11 个模型均不支持图片输入 |
| `supports_tools` / `supports_function_calling` | 均为 `true`：通过文本协议模拟工具调用，11 个模型实测可用 |
| `supports_reasoning` | 按模型标注（DeepSeek-V4FlA、混元-Hy3 为 `true`） |
| `parameters` | 采样参数是否生效；`false` 表示接收但被忽略 |
| `performance` | 2026-12-23 同一提示词实测的首字延迟与吞吐 |
| `usage` | 免费/游客可用、并发实测情况（不是 token 用量） |

**模型名别名**：`model` 字段支持以下任意写法并统一解析为同一个模型：

- 中文名：`通义千问-3.8-Max`（推荐，也是 `/v1/models` 返回的 `id`）
- 原始 `modelId`：`aly-20260806105240-nmzkl`
- 原始 `modelName`：`千问3.8-max`
- 中文名大小写不敏感

当前 11 个模型：

| 调用名（id） | 上游 modelId | 上下文 | 工具调用 | 识图 |
| --- | --- | ---: | :---: | :---: |
| 通义千问-3.8-Max | aly-20260806105240-nmzkl | 256K | ✅ | ❌ |
| 豆包Seed2.1Turbo | hsyq-20260803105938-dqnbb | 145K | ✅ | ❌ |
| 智谱-GLM-5.2 | aly-20260827113442-bpccz | 96K | ✅ | ❌ |
| 智谱-GLM-5.1 | aly-20260522161801-rrfpk | 90K | ✅ | ❌ |
| 混元-Hy3-Preview | tx-20260522161615-bjfqj | 17K | ✅ | ❌ |
| 通义千问-3.7-Max | aly-20260803135229-jgizy | 256K | ✅ | ❌ |
| DeepSeek-V4FlA | hsyq-20260522142305-mgzmh | 280K | ✅ | ❌ |
| 通义千问-3.7-Plus | aly-20260611104321-cxtjy | 256K | ✅ | ❌ |
| 豆包-Seed2.0Lite | hsyq-20260318143756-drvhm | 90K | ✅ | ❌ |
| 豆包-Seed2.0Mini | hsyq-20260408171910-zwugp | 27K | ✅ | ❌ |
| 智谱-GLM-5 | aly-20260312135112-ztgqw | 145K | ✅ | ❌ |

## 4. Chat Completions

### 4.1 非流式

```bash
curl http://127.0.0.1:8787/v1/chat/completions \
  -H "Content-Type: application/json" \
  -H "Authorization: Bearer sk-tianxi" \
  -d '{
    "model": "通义千问-3.8-Max",
    "messages": [
      {"role": "system", "content": "你是一个简洁的助手。"},
      {"role": "user", "content": "用一句话介绍你自己"}
    ]
  }'
```

响应为标准 `chat.completion`，其中 `model` 为中文模型名，`usage` 包含 `prompt_tokens / completion_tokens / total_tokens`。

- 支持 `max_tokens` / `max_completion_tokens`（1–16384，默认 2048）
- 支持 `stream`、`stream_options.include_usage`
- 支持 `tools`、`tool_choice`（`auto` / `none` / `required` / 指定函数）
- 兼容旧版 `functions` / `function_call`
- 支持 `response_format` 的 `json_object` / `json_schema`（以提示词约束实现）
- 不支持 `n>1`、`logprobs`、`seed`、`temperature` 等（接收但忽略）

### 4.2 流式

```bash
curl -N http://127.0.0.1:8787/v1/chat/completions \
  -H "Content-Type: application/json" \
  -H "Authorization: Bearer sk-tianxi" \
  -d '{
    "model": "豆包-Seed2.0Mini",
    "stream": true,
    "messages": [{"role": "user", "content": "数到三"}]
  }'
```

返回标准 OpenAI SSE 分片，末尾 `data: [DONE]`。带 `"stream_options":{"include_usage":true}` 时会额外发送带 `usage` 的结束 chunk。若上游返回思考内容，会出现 `delta.reasoning_content`。

### 4.3 多轮对话

```json
{
  "model": "通义千问-3.8-Max",
  "messages": [
    {"role": "user", "content": "我叫小明，请记住我的名字。"},
    {"role": "assistant", "content": "好的，小明。"},
    {"role": "user", "content": "我叫什么名字？"}
  ]
}
```

`system` / `developer` 消息会合并到首条 `user` 消息之前（上游不支持 `system` 角色，11 个模型实测等效生效）。

### 4.4 工具调用

```bash
curl http://127.0.0.1:8787/v1/chat/completions \
  -H "Content-Type: application/json" \
  -H "Authorization: Bearer sk-tianxi" \
  -d '{
    "model": "通义千问-3.8-Max",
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

返回：

```json
{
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

将工具结果按 OpenAI 规范以 `role: "tool"`、`tool_call_id` 回传即可继续对话。工具协议为提示词注入 + 宽容解析，11 个模型实测：调用工具、回传结果、无需工具时不误调用均通过。

## 5. Legacy Completions

```bash
curl http://127.0.0.1:8787/v1/completions \
  -H "Content-Type: application/json" \
  -H "Authorization: Bearer sk-tianxi" \
  -d '{"model":"豆包-Seed2.0Mini","prompt":"用一句话介绍自己","max_tokens":128}'
```

返回 `object: "text_completion"`；支持 `stream` 与 `stream_options.include_usage`。

## 6. Responses API

```python
from openai import OpenAI

client = OpenAI(base_url="http://127.0.0.1:8787/v1", api_key="sk-tianxi")

# 非流式
r = client.responses.create(model="通义千问-3.8-Max", input="用一句话介绍你自己")
print(r.output_text)

# 流式
stream = client.responses.create(model="豆包-Seed2.0Mini", input="数到三", stream=True)
for ev in stream:
    if ev.type == "response.output_text.delta":
        print(ev.delta, end="", flush=True)
```

- 支持 `input` 为字符串或消息数组；支持 `instructions`、`max_output_tokens`、`stream`；
- 支持 function tools（`{"type":"function","name":"...","description":"...","parameters":{...}}`）、`function_call_output` 回传；
- 输出 `output` 中包含 `message` / `function_call` 项，`usage` 使用 `input_tokens / output_tokens / total_tokens`；
- 流式事件按官方序列：`response.created` → `response.output_item.added` → `response.output_text.delta` → `response.output_text.done` → `response.output_item.done` → `response.completed`；
- 不支持服务端状态（`previous_response_id` 会被忽略，完全无状态）。

## 7. 使用统计

`GET /v1/usage` 返回服务启动以来的请求次数与 token 统计（按模型分组）：

```json
{
  "object": "usage",
  "since": 1798038972691,
  "total": {"requests": 5, "prompt_tokens": 160, "completion_tokens": 120, "total_tokens": 280},
  "by_model": {
    "豆包-Seed2.0Mini": {"requests": 3, "prompt_tokens": 100, "completion_tokens": 80, "total_tokens": 180}
  }
}
```

同时提供旧版兼容入口：
- `GET /dashboard/billing/usage` → `{object:"list", daily_costs:[], total_usage:<tokens>, unit:"tokens"}`
- `GET /dashboard/billing/subscription` → 虚拟的无限额度订阅信息

## 8. 错误格式

```json
{"error":{"message":"...","type":"...","param":null,"code":"..."}}
```

| HTTP | 场景 | code |
| --- | --- | --- |
| 400 | JSON 非法、缺少 messages/input/prompt | `invalid_json` / `missing_messages` |
| 400 | 上下文长度超限 | `context_length_exceeded` |
| 401 | API Key 错误或上游 Token 失效 | `invalid_api_key` |
| 404 | 模型不存在 / 路径不存在 | `model_not_found` / `not_found` |
| 429 | 上游限流 | `rate_limit_exceeded` |
| 501 | 该能力上游不支持 | `unsupported_endpoint` |
| 502 | 上游异常 / 超时 | `upstream_error` |

## 9. 行为与限制

- 模型 `id` 为中文名称，响应中的 `model` 也是中文名称；旧内部 ID 仍可传入；
- 所有模型 `supports_vision=false`：多模态输入不会被发送，图片会被替换为文本说明；
- 采样参数（temperature 等）上游未暴露，接收但不生效；
- `tools` 为**文本协议模拟**，流式模式下会等待完整结果后一次性输出 `tool_calls`，仍为标准 SSE；
- 上游 `system` 不支持，由服务端合并到首条用户消息；
- 图像/语音/向量/文件/微调接口未实现，统一返回 501；
- 上游返回 `文本长度超限` 时转换为 `400 context_length_exceeded`。

## 10. 客户端示例

### OpenAI 官方 Python SDK

```python
from openai import OpenAI
client = OpenAI(base_url="http://<手机IP>:8787/v1", api_key="sk-tianxi")
resp = client.chat.completions.create(
    model="通义千问-3.8-Max",
    messages=[{"role": "user", "content": "你好"}],
)
print(resp.choices[0].message.content)
```

### 脱离 APK 的 Python 客户端

```bash
pip install requests cryptography
python3 clients/python/tianxi_ai_client.py list
python3 clients/python/tianxi_ai_client.py chat 通义千问-3.8-Max "你好"
```

客户端已同步支持中文模型名，旧 `modelId` 仍兼容。

## 消息结构规范化（v1.2.0）

天禧上游对 `messages` 有隐含约束：必须是 `user` → `assistant` → `user` … 严格交替，且以 `user` 结尾。违反时上游会返回 HTTP 200 但正文只有一条 `请稍后重试`（`llm=null`、`sentenceId=0`）。

现在网关会自动处理：

| 客户端消息 | 发往上游 |
| --- | --- |
| 连续两条 `user` | 合并为一条（`\n\n` 连接） |
| 连续两条 `assistant` | 合并为一条 |
| 以 `assistant` 开头 | 丢弃该条 |
| 以 `assistant` 结尾（预填） | 追加一条 `user: 请继续。` |
| 仅有 `system` | 生成 `user: [系统指令]…请开始回答。` |

另外，如果上游仍返回 `请稍后重试` 占位事件（例如上游临时故障），网关会把它识别为 `502` 错误并在日志记录 `[chat] 上游拒绝请求 ...`，不再把占位文案当正常回复返回。

## v1.3 更新

### 模型元数据（前端识别）

`GET /v1/models`、`GET /v1/models/{id}` 在原有字段（`context_length`、`supports_tools`、`supports_vision`、`capabilities`、`parameters`、`performance`…）基础上新增常见网关/前端读取的字段：

- OpenRouter 风格：`architecture`（`modality: "text->text"`、`input_modalities`、`output_modalities`）、`top_provider`（`context_length`、`max_completion_tokens`、`is_moderated`）、`supported_parameters`、`pricing`
- OneAPI/OpenAI 风格：`permission`、`supported_endpoints`、`max_completion_tokens`
- 顶层能力布尔：`vision`、`tools`、`function_calling`、`reasoning`、`streaming`、`supports_attachments`

同时新增别名 `GET /api/models`、`GET /model/list`；App 首页也会直接显示当前模型的「上下文 / 输出 / 工具 / 识图 / 推理 / 流式」能力摘要。

> 说明：标准 OpenAI 规范并未定义模型能力字段，多数前端（如 Cherry Studio）只读取 `id` 或本地模型库；本服务已尽量兼容主流网关字段，并在 App 内直接展示。

### 流式（含工具调用）

- 流式请求在上游返回 200 后立即下发 SSE 响应头与 `role` 分片，正文逐字下发；
- `stream=true` + `tools` 不再缓冲整段：正文实时流式，结束时下发 `tool_calls` 增量并以 `finish_reason=tool_calls` 结束；
- 兼容 OpenAI SDK 的流式工具累积写法（见 `tools/sdk_emulator_test.py`）。

### 内容审核与防撤回

- 输入命中审核（上游 `inputSensitive=true`）：返回 `HTTP 400`，`code=content_filter`，不重试；
- 输出命中审核（上游先流式输出了正文，再下发“请换个话题试试吧”撤回事件）：**保留已生成内容**并正常结束（防撤回），不会重复输出两段回答；
- 若在流式已开始后才发生错误，网关会发送一条标准 SSE `{"error": ...}` 事件后以 `[DONE]` 收尾，便于前端提示。

### 速度优化

- 重试时仅在 401/403 的情况下刷新游客 Token，不再每次重试都重新取 Token；
- 流式首包无需等待首个正文分片（收到上游 200 即下发响应头）；
- 混元 Hy3-Preview 在 `max_tokens` 过小时上游会返回 500，网关自动提升到 1024 重试一次。

## v1.4 更新

- **模型详情弹窗重排**：点“查看全部”改为卡片式列表，每个模型一张卡片，依次为「调用名（加粗）→ 上游模型 ID + 复制提示 → 能力条（上下文/输出/工具/识图/推理/流式）→ 简介」，点卡片复制调用名；不再是大段混排文本。
- **运行日志一键复制**：日志卡新增「复制全部」按钮，复制全部日志到剪贴板并提示行数，便于反馈问题。
- **防撤回更稳**：收到输出审核撤回事件后不再立即中断读流，继续读完，避免漏掉撤回事件之后仍到达的正文分片。仍只能保留“上游已生成的部分”，命中点之后的内容上游未生成、无法找回。
- 内容审核机制与边界说明见 `docs/api-research.md` 第 9 节；本网关不提供绕过输入审核的功能。

## v1.4.1 更新（静默防撤回 / 避免前端重试循环）

- **识别输出撤回的第三种形态**：上游撤回事件有时 `inputSensitive` 与 `outputSensitive` 都为 `false`，只有 `needClearHistory=true` + `result="换个话题试试吧"`。现在只要 `llm=null、id=null` 且满足 `outputSensitive` / `needClearHistory` / 文案含“换个话题”之一，就按输出撤回处理，不再误报 `502`。
- **已输出部分内容后静默结束**：输出撤回或中途上游错误时，不向前端发 SSE `error`，而是保留已下发内容并直接正常 `stop` + `[DONE]`，避免前端丢弃半截回答、自动重试、再次命中审核的循环。
- **响应头延后到首个正文/思考分片**：输入审核/生成前拒绝会返回标准 `HTTP 400 content_filter` JSON，而不是 200 + error 事件；正常生成仍逐片实时输出。
- 日志新增 `[chat] 已输出部分内容，静默结束（保留已生成内容）`、`已保留已生成内容（静默防撤回）`，并记录撤回类型 `type=outputSensitive/needClearHistory/refusal`。

## v1.4.2 更新（Agent 工具调用循环修复）

背景：Agent 前端在工具调用循环中偶尔“卡住后直接收尾”。排查确认不是输出审核/撤回，而是上游断流与工具参数截断被当成正常结束。Android 与 Python 通用版已同步修复：

1. **识别流中断，不再把半截输出当正常完成**
   - `TianxiClient` 现在必须收到上游 `isEnd` / `finishReason` / `[DONE]` 才算完成；连接被中断（`SocketException`、`Premature EOF`、`ChunkedEncodingError`）或 EOF 未收到结束标记都会判为失败并进入重试，而不是返回一个 `finish_reason=stop` 的半截结果。
   - 已输出部分正文/已收到部分工具标记后断流：保留已输出内容并重试上游，重试时用前缀去重跳过已下发内容，避免重复文本；工具调用候选出现但参数不完整时直接重试并自动提升 `max_tokens`。
2. **工具调用截断自动恢复**
   - 模型生成超长工具参数（如 `write_file` 写入整篇文档）触发 `finishReason=length` 时，`<tool_calls>` 未闭合会被整段丢弃，前端只看到空内容/`length` 而结束循环。现在检测到“工具标记出现但参数无法解析”会自动把 `maxOutputTokens` 逐级提升（2048 → 4096 → 8192 → 16384）重试，直到拿到完整可解析的 `tool_calls`；确实无法补全时返回明确错误（而不是静默 `stop`）。
   - 非流式与 `/v1/responses` 同样支持该恢复逻辑；默认 `max_tokens` 由 2048 提升到 8192（客户端显式指定较小时，若工具调用被截断仍会按需提升以补全）。
3. **长工具调用期间 SSE 保活**
   - 检测到工具调用候选后立即发送响应头，并每 4 秒发送一条标准 SSE 注释行 `: keep-alive`。Agent 前端不会因几十秒没有数据而超时或看起来“卡住”；标准 SSE 客户端会忽略注释行。
4. **工具解析增强**
   - 支持没有 `<tool_calls>` 标记的裸 JSON 工具调用（仅当工具名与本次请求声明的 `tools` 匹配时识别；普通 JSON 回答仍按正文返回，不会泄漏工具标记）；流式时先扣住再判断，避免把裸 JSON 片段当正文吐出。
   - 回填给模型的工具历史带 `id`，便于对应并行工具结果；每次返回给前端的工具调用 `id` 重新生成，避免跨轮串用。
   - 日志新增 `[chat] 上游输出不完整（工具调用被截断）`、`[chat] 上游流中断，保留已输出内容并重试`、`[chat] 工具调用在完成前被截断` 等提示。

## Python 通用版（与 Android 接口对齐）

`clients/python/tianxi_ai_client.py` 的 `serve` 子命令在 PC / 服务器上提供同款 OpenAI 兼容服务，不需要 APK 或 Android：

```bash
pip install requests cryptography
python3 clients/python/tianxi_ai_client.py serve --host 0.0.0.0 --port 8787 --api-key sk-tianxi --model 通义千问-3.8-Max
```

- Base URL：`http://<本机IP>:8787/v1`，API Key 默认 `sk-tianxi`（`--api-key ""` 可关闭鉴权）；
- 路由：`GET /healthz`、`GET /v1/models`、`GET /v1/models/{id}`（+ `/api/models`、`/model/list` 别名）、`POST /v1/chat/completions`、`POST /v1/completions`、`POST /v1/responses`、`GET /v1/usage`、`GET /dashboard/billing/usage`、`GET /dashboard/billing/subscription`；未实现接口返回 `501 unsupported_endpoint`；
- 能力：流式 SSE（含流式 `tools`/`tool_calls`）、`stream_options.include_usage`、多轮与消息结构规范化（system 合并、同角色合并、尾部 assistant 补齐）、完整模型元数据；
- 防撤回：与 Android 版同一套规则（识别 `outputSensitive` / `needClearHistory` / “换个话题”三种撤回形态；已输出部分内容后撤回或上游出错均保留内容并静默 `stop` 收尾，不发 error 事件；输入审核返回 `400 content_filter`）；
- 验证：对 Python 版运行 `tools/emulator_test.py` 与 `tools/sdk_emulator_test.py` 全部通过（含流式工具调用、Responses、元数据与多轮结构回归）。
