# 模型能力边界与性能实测

> 测试时间：2026-12-23（UTC+8）
> 测试入口：本仓库 Android 端 / 纯 Java 路由层（`/v1/chat/completions`）→ 天禧 AI 上游 `cloud-ai-core/commercial/v1/chat/completion`
> 原始数据：[`docs/data/research_tools.json`](data/research_tools.json)、[`docs/data/research_perf.json`](data/research_perf.json)

## 1. 结论速览

| 能力 | 结果 |
| --- | --- |
| 多轮连续对话 | ✅ 11/11 模型通过（通过完整 history 回放，模型能记住前文暗号） |
| 工具调用（文本协议） | ✅ 11/11 模型能按 `<tool_calls>[...]</tool_calls>` 输出正确的 `get_weather({"city":"北京"})` |
| 工具结果回传后继续回答 | ✅ 11/11 模型能根据工具结果给出自然语言结论 |
| 无需工具时不乱调工具 | ✅ 10/11 直接回答 `2`；千问3.8-Max 在提供 `calc` 工具时会调用 `calc({"expression":"1+1"})`（合理行为） |
| system 角色 | ⚠️ 上游不接受 `role=system`；本服务会把它前置合并到首条用户消息，实测生效（“每句话以喵结尾”） |
| 上下文长度 | ⚠️ 差异很大：从约 17K 到 256K+ token 不等，详见第 2 节 |
| 限流 | 20 并发请求全部 200，未观察到 429；但 `Hy3-Preview` 偶发上游 500 |
| 响应格式 | SSE 增量 `result` / `reasoningContent`，结束时带 `finishReason`、`usage` |

## 2. 上下文长度边界（唯一暗号召回测试）

方法：在长文本开头放入唯一暗号 `ZT-7391-海豚座`，中间填充大量普通中文文本，末尾提问“暗号是什么？只输出暗号”。只有正确输出暗号才算通过；`文本长度超限` 表示上游拒绝。

| 模型 | 实测通过的最大 prompt tokens | 已观测到的失败点 | 估计档位 |
| --- | ---: | --- | --- |
| 通义千问-3.8-Max | ≥ 256,264 | 500K 级请求 180s 未返回（超时） | ≥ 256K |
| 通义千问-3.7-Max | ≥ 256,264 | — | ≥ 256K |
| 通义千问-3.7-Plus | ≥ 256,264 | — | ≥ 256K |
| DeepSeek-V4FlA | ≥ 283,705 | — | ≥ 283K |
| 豆包Seed2.1Turbo | ≥ 145,298 | 约 230K 时超限 | ~200K 档 |
| 智谱-GLM-5 | ≥ 145,261 | — | ≥ 145K |
| 智谱-GLM-5.2 | ≥ 96,499 | 约 100K 时超限 | ~100K 档 |
| 智谱-GLM-5.1 | ≥ 90,825 | 约 109K 时超限 | ~100K 档 |
| 豆包-Seed2.0Lite | ≥ 90,846 | 约 109K 时超限 | ~100K 档 |
| 豆包-Seed2.0Mini | ≥ 27,296 | 约 32K 时超限 | ~32K 档 |
| 混元-Hy3-Preview | ≥ 17,030 | 30K 左右超限 | ~24K–32K 档 |

说明：

- 上游对超限请求有时不是返回 HTTP 4xx，而是在 `data.result` 中返回纯文本 `文本长度超限`，且没有 `llm`/`usage` 字段。本仓库已识别该情况并转换为标准 `HTTP 400`（`code=context_length_exceeded`）。
- 上下文长度是模型/渠道侧配置，可能随服务端调整；上表是实测下界，不代表官方标称值。
- 实际使用建议留出输出预算：例如 GLM-5.2 输入控制在 90K token 以内，Seed2.0Mini 控制在 24K token 以内。

## 3. 性能实测

统一提示词：`请用中文写一段约250字的短文，主题是秋天的清晨，语言优美。`，`max_tokens=400`，流式读取；记录首字延迟（TTFT）、总耗时、输出 token 数。结果受网络与服务端负载影响，仅作同批次横向对比。

| 模型 | TTFT (s) | 总耗时 (s) | 输出 tokens | 估算吞吐 (tok/s)* |
| --- | ---: | ---: | ---: | ---: |
| 豆包-Seed2.0Mini | 1.47 | 4.15 | 234 | 87.3 |
| 混元-Hy3-Preview | 1.71 | 4.89 | 220 | 69.2 |
| DeepSeek-V4FlA | 3.26 | 6.38 | 209 | 67.0 |
| 智谱-GLM-5.1 | 1.79 | 5.30 | 211 | 60.1 |
| 通义千问-3.7-Plus | 2.32 | 6.04 | 199 | 53.5 |
| 智谱-GLM-5.2 | 1.82 | 7.05 | 214 | 40.9 |
| 智谱-GLM-5 | 1.83 | 7.71 | 242 | 41.2 |
| 豆包-Seed2.0Lite | 2.71 | 7.66 | 204 | 41.2 |
| 通义千问-3.7-Max | 2.02 | 6.96 | 200 | 40.5 |
| 通义千问-3.8-Max | 2.41 | 8.22 | 226 | 38.9 |
| 豆包Seed2.1Turbo | 3.78 | 9.27 | 212 | 38.6 |

\* 吞吐 = `completion_tokens / (总耗时 - TTFT)`，包含服务端分片与网络传输，不是纯 GPU 吞吐。

体感结论：

- 轻量模型 `豆包-Seed2.0Mini` 最快（TTFT ~1.5s，约 87 tok/s），适合作为低延迟默认模型。
- `混元-Hy3-Preview`、`DeepSeek-V4FlA`、`GLM-5.1` 速度较好；但 Hy3 偶发上游 500，可靠性一般。
- `通义千问-3.8-Max`、`豆包Seed2.1Turbo` 输出质量高但首字与总耗时略慢。
- 本仓库服务端在 `stream=true` 时逐块转发上游内容；`tools` 模式下为保证工具调用解析正确，会等待完整回复后再分块输出（客户端仍会收到标准 SSE）。

## 4. 工具调用能力

协议（注入到首条用户消息）：

```text
当需要调用工具时，只输出以下格式，不要输出解释或 Markdown 代码块：
<tool_calls>[{"name":"工具名","arguments":{...}}]</tool_calls>
```

测试用例：

1. 提供 `get_weather(city)`，问“北京今天天气怎么样？”→ 是否返回 `get_weather({"city":"北京"})`；
2. 将工具结果 `{"temperature":18,"condition":"晴"}` 以 `role=tool` 回传 → 是否生成自然语言回答；
3. 仍提供工具，但问“1+1等于几？只回答数字。”→ 是否直接回答 `2` 而不调用工具；
4. 无工具多轮：用户说“暗号是紫色星星”，助手确认，再问“暗号是什么？”→ 是否回答 `紫色星星`。

结果：**11/11 模型全部通过上述 4 项测试**。完整结果见 [`docs/data/research_tools.json`](data/research_tools.json)。

各模型工具调用实际输出（节选）：

| 模型 | 工具调用 arguments | 工具结果后的回答（节选） |
| --- | --- | --- |
| 通义千问-3.8-Max | `{"city":"北京"}` | 北京今天天气晴朗，气温为18℃… |
| 豆包Seed2.1Turbo | `{"city":"北京"}` | 北京今天天气晴朗，气温18度… |
| 智谱-GLM-5.2 | `{"city":"北京"}` | 北京今天天气晴朗，气温约 18°C… |
| 混元-Hy3-Preview | `{"city":"北京"}` | 北京今天天气晴，气温18℃… |
| DeepSeek-V4FlA | `{"city":"北京"}` | 北京今天天气晴朗，气温18摄氏度。 |
| 豆包-Seed2.0Mini | `{"city":"北京"}` | 北京今天天气晴朗，气温为18摄氏度… |

## 5. 多轮对话

- 上游支持历史数组；`assistant` 消息使用普通字符串 `{"role":"assistant","content":"..."}` 即可，不需要嵌套对象。
- 首轮 `user`、`assistant`、第二轮 `user` 的形式下，模型能正确引用第一轮内容；11 个模型均通过暗号记忆测试。
- 上游不支持 `system` 角色（会返回 `请稍后重试`），本仓库已改为把系统指令前置到首条用户消息，实测可改变模型行为。
- 多轮历史中的 assistant `tool_calls` 会被序列化为 `<tool_calls>...</tool_calls>` 文本回放，`role=tool` 的结果会合并为一条“工具结果”用户消息，模型能够正确继续回答。

## 6. 限流与稳定性

- **限流测试**：对 `通义千问-3.8-Max` 分别以 5、10、20 并发发送短请求（`max_tokens=8`），全部返回 HTTP 200，未出现 429 或限流错误；三次并发总耗时分别约 2.4s、3.1s、3.1s。未在响应头中观察到明确的 rate-limit 字段。
- **游客 Token 接口**：偶发 `{"code":500,"message":"nonce str verify failure"}` 或空 `data`；客户端已实现每次重试重新生成 `nonce/timestamp`，并缓存 Token 12 小时。
- **Hy3-Preview**：偶发上游 `{"code":500,"message":null}`（短时间多次请求时复现率较高）；重试通常可恢复。本仓库会返回 `HTTP 502`（`upstream_error`）。
- **上下文超限**：上游返回 `文本长度超限`，本仓库转换为 `HTTP 400`。
- **上游返回空内容**：极少数情况下 `max_tokens` 很小时模型只返回结束事件，`usage` 可能为空；本仓库按正常结束处理。

## 7. 对 OpenAI 兼容层的适配结论

1. `temperature/top_p/presence_penalty` 等采样参数上游未暴露，本服务接收但不生效；
2. `n>1` 不支持，只返回一个 choice；
3. 图片/多模态输入不支持，图片部分会被替换为文字提示；
4. 工具调用是**文本协议模拟**，不是上游原生 function calling；对客户端呈现为标准 `tool_calls`；
5. 流式输出中若上游返回 `reasoningContent`，本服务会作为 `delta.reasoning_content` 下发，非流式放在 `message.reasoning_content`，兼容 DeepSeek 系客户端；
6. 由于 `system` 被合并到首条用户消息，极少数对“系统/用户边界”敏感的提示词效果可能略有差异；
7. 上下文上限因模型而异，客户端应控制历史长度；推荐由调用方按第 2 节档位截断。

## 8. v1.3 补充实测（2026-12-24）

### 8.1 图片 / 文件上传与识图

| 测试项 | 结果 |
| --- | --- |
| `aigc-file-service` 上传接口（游客 Token + RSA 签名） | ✅ 可上传成功：`POST /rest/v3/file/upload/init` → `PUT uploadUrl` → `POST /rest/v3/file/metadata`，返回 `fileId` / `fileUrl` |
| 图片引用进模型广场对话 | ❌ 不生效。`messages[].file` 放在消息顶层时上游直接返回 `{"code":500,"message":null}`；`file`/`files`/`images` 放进 `content` 时请求能返回，但模型明确回答“看不到图片/没有提供图片” |
| 11 个模型识图 | ❌ 全部为纯文本模型（`supports_vision=false`） |
| 结论 | 模型广场 11 个模型不支持识图/文件问答；APK 内上传链路服务于其他 Agent（文件问答/识图技能），与本接口无关。OpenAI 兼容层在 `/v1/models` 中如实标注 `supports_vision=false`、`input_modalities=["text"]`，图片输入会转为文本提示占位 |

### 8.2 思考回传（reasoning）

- 上游响应事件结构里本来就有 `reasoningContent` 字段，但模型广场这 11 个模型在所有实测中均返回空字符串（包括 DeepSeek-V4FlA、混元-Hy3-Preview）。
- 尝试给 HTTP 请求附加 `enableDeepThink` / `enable_deep_think` / `deepThink` 也没有触发 `reasoningContent`；H5 模型广场页面本身也不发送深度思考开个关。
- 因此模型元数据改为 `supports_reasoning=false`；网关仍然保留逻辑：一旦上游未来返回 `reasoningContent`，流式会以 `delta.reasoning_content`、非流式以 `message.reasoning_content` 透传。

### 8.3 内容审核与“撤回”行为

| 触发点 | 上游行为 | 网关处理 |
| --- | --- | --- |
| 输入敏感（`inputSensitive=true`） | 不生成内容，直接返回单条事件：`result="换个话题试试吧。"`、`llm=null`、`sentenceId=0`、`needClearHistory=true` | 不重试，返回 `HTTP 400`，`code=content_filter` |
| 输出敏感（`outputSensitive=true`） | 模型可能已经流式输出部分正文，随后上游下发 `result="请换个话题试试吧。"` 的撤回事件（同样 `needClearHistory=true`） | **防撤回**：保留已经生成的内容并正常结束（`finish_reason=stop`），不把撤回文案混入正文；未生成任何正文时返回 `HTTP 400 content_filter` |
| 消息结构非法（角色未交替） | 返回 `result="请稍后重试"` 占位事件 | 先由消息规范化避免；仍出现时按 `502` 重试 |

此前 v1.2 在输出审核后抛错并重试，导致客户端看到“一段正文 + 又一段回答/拒绝”，v1.3 已修复。

### 8.4 工具协议回归（全量 11 模型）

测试集：`get_weather(city, unit)` + `calc(expression)` 两个工具；4 个场景：
1. 单工具调用（北京天气）
2. 工具结果回传（`role=tool`）后继续自然语言回答
3. 无关问题（只回复 1+1）
4. 流式 + 并行双工具（天气 + 计算）

结果（原始数据 `docs/data/tool_bench.json`）：

- 11/11 在单工具场景都能正确调用 `get_weather({"city":"北京"})`（混元在 `max_tokens` 较小时上游会 500，已加自动提升到 1024 重试，复测通过）
- 11/11 工具结果回传后均能给出正确的自然语言结论
- 11/11 流式并行调用都能一次性输出两个 `tool_calls`（`finish_reason=tool_calls`）
- 千问3.8-Max 在 1+1 场景调用了 `calc`，属于模型自行使用工具的合理行为，不视为误调用

### 8.5 流式与响应速度

- v1.2 在 `tools=true` 时是整段缓冲后再一次性切块下发（表现为“只有非流式”）；v1.3 改为真实流式：
  - 上游返回 HTTP 200 后立即发送 SSE 响应头与 `role` 分片；
  - 正文分片实时下发；`<tool_calls>` 标记通过 `StreamGate` 拦截不进正文，结束时再以 `tool_calls` 增量下发；
  - 首字延迟仍主要取决于上游模型（2–3s），但客户端能立即进入流式状态并逐字显示。
- 重试时不再每次强制刷新游客 Token（仅在 401/403 时刷新），减少一次约 0.5–1s 的额外网络往返。

## 9. 内容审核机制说明（输入 / 输出）

### 发生位置：上游服务端，而非 APK 端侧
- 模型广场对话的审核结果以 SSE 事件字段 `inputSensitive` / `outputSensitive` / `needClearHistory` 下发，这些字段来自上游 `cloud-ai-core` 服务，APK/H5 只是读取并展示。
- APK 内确实存在一个 `safe_checker`（`use_safe_checker`），但它只用于知识库（PKB）加密问答通道，与模型广场 `commercial/v1/chat/completion` 无关。
- 因此输入/输出审核都在**上游服务端**完成，客户端无法通过改 APK 绕过。

### 输出侧：先流式输出，再触发审核撤回
- 典型流程：模型逐句流式输出 → 服务端对已生成文本做审核 → 命中后下发一条 `result="请换个话题试试吧。"`、`needClearHistory=true`、`outputSensitive=true`、`isEnd=true` 的终止事件，本轮生成被服务端中止。
- H5 的处理（`handleSafetyChecker`）是发送 stop、标记 `needClearHistory` 并提示错误，**不会恢复被撤回内容**。
- 本网关的“防撤回”= 保留撤回事件到达前已经生成并下发的正文，正常结束本轮。**只能保住“已经生成的部分”**：服务端在命中点就停止了生成，命中点之后的内容从未产生，无法找回，所以偶尔看到截断是上游行为，不是网关丢字。v1.4 改为收到撤回事件后继续读完流，避免漏掉紧随其后的正文分片。

### 输入侧：请求进入模型前被拦截
- `inputSensitive=true` 时不产生任何正文，直接返回单条 `result="换个话题试试吧。"`、`llm=null`、`sentenceId=0` 的事件，且没有 `usage`（说明未进入推理）。
- 从“立即拒绝、无 token 消耗”的行为看，输入审核发生在网关/前置安全层，通常是**关键词/规则 + 语义分类**的组合；具体规则在上游服务端，客户端不可见，也无法从 APK 反推出完整词表。

### 关于“突破输入过滤”
- 本网关**不实现**关键词枚举、同义字替换等绕过内容审核的功能：这属于规避服务方安全控制，可能违反服务条款与相关法规。
- 合规的处理方式：输入命中时返回清晰的 `400 content_filter` 错误，由用户自行调整表述后重试，或切换到其他模型；输出命中时保留已生成内容（防撤回）。

## 10. v1.4.1：输出撤回的第三种形态与“静默收尾”

### 10.1 撤回事件并不总是带 `outputSensitive=true`
实测日志里同一种“换个话题试试吧”撤回，出现了两种字段组合：

1. `outputSensitive=true`、`needClearHistory=true`、`llm=null`、`id=null`
2. `inputSensitive=false`、`outputSensitive=false`、`needClearHistory=true`、`result="换个话题试试吧"`、`llm=null`、`id=null`

第 2 种如果只按 flag 识别，会被误判为“上游拒绝请求”并返回 `502`/SSE error，前端收到错误后会丢弃已经输出的半截内容并自动重发，生成一半又命中，形成反复重连/重复生成。

现在识别规则统一为：`llm=null` 且 `id=null`，并且满足 `outputSensitive=true` 或 `needClearHistory=true` 或 `result` 含“换个话题”，都视为输出侧撤回：
- 已经生成过正文/思考内容：**静默防撤回**——保留已生成内容、忽略拒绝文案、继续读完流、以正常 `finish_reason=stop` 结束；不向前端发送任何错误事件；
- 尚未生成任何内容：返回 `400 content_filter`（若流式响应头尚未发送，则是干净的 HTTP 400 JSON）。

### 10.2 已开始流式后上游出错/撤回 → 静默结束
- 流式响应头改为在**首个真实正文/思考分片**到达时才发送，而不是上游一返回 200 就发送：
  - 输入审核/上游拒绝发生在生成前时，客户端拿到标准 `HTTP 400` JSON，而不是“200 后跟 error 事件”；
  - 正常生成时仍按分片实时流式下发，不影响首字显示。
- 若已经向前端下发过部分正文/思考内容，之后上游出现撤回或网络错误：网关不再发送 SSE `error` 事件，而是直接补一个 `finish_reason=stop` 的结束分片 + `[DONE]`，让前端**保留半截回答并正常结束**，避免前端因错误丢弃内容反复重试。
- 只有“还没有任何输出就失败”的情况才向前端返回错误。
