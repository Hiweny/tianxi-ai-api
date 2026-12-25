# 天禧 AI API

把「天禧 AI 4.6.0.12042」模型广场的 11 个模型封装成 **OpenAI 兼容的本地/局域网 API**：提供 Android 应用（APK）和 **Python 通用版本**（单文件，同样可启动本机/局域网 OpenAI 兼容服务，含防撤回/工具调用/流式输出），并附带协议逆向文档。

> 不需要登录天禧账号，不需要在手机上安装原版 APK；使用 APK 内置的客户端签名能力获取游客 Token，即可直连模型广场。

## 特性

- **OpenAI 兼容**：`/v1/models`（含 `/api/models` 别名）、`/v1/chat/completions`、`/v1/completions`、`/v1/responses`、`/v1/usage`、`/dashboard/billing/*`；支持真实流式 SSE（含 tools 流式）、多轮 messages、`stream_options.include_usage`（已用官方 `openai` Python SDK 验证 Chat 与 Responses 的非流式/流式/tools 调用）；
- **中文模型名称**：`/v1/models` 的 `id` 直接使用模型广场的中文名称（如 `通义千问-3.8-Max`），同时兼容旧的 `aly-...` 内部 ID 作为别名；
- **丰富模型元数据**：`/v1/models` 返回上下文长度、最大输出、`supports_vision` / `supports_tools` / `supports_reasoning`（实测均为 false）、`capabilities`、`parameters`、`architecture`、`top_provider`、`supported_parameters`、`permission`、实测 `performance` 等；App 首页同步展示当前模型能力；
- **工具调用**：支持 OpenAI `tools` / `tool_calls` / `tool_choice`（文本协议注入 + 宽容解析，11 个模型实测全部可用）；工具调用循环已针对 Agent 场景加固：上游断流/未收到结束标记会自动重试并保留已输出内容（前缀去重不重复），工具参数被 `max_tokens` 截断时自动提升上限重试，长工具调用期间发送 SSE `: keep-alive` 注释保活，避免 Agent 前端“卡住后直接收尾”；
- **消息结构规范化**：上游要求 `user`/`assistant` 严格交替；连续的 `user` 会合并、开头的 `assistant` 会丢弃、以 `assistant` 结尾会自动补一条 `user`，避免上游返回“请稍后重试”被当成正文；
- **模型广场**：自动拉取模型列表，共 6 个分类、11 个去重模型，也可在 App 内切换默认模型；
- **局域网共享**：监听 `0.0.0.0`，同一 Wi-Fi 下的电脑/其他手机可直接调用；可设置 API Key；
- **后台保活**：前台服务 + 常驻通知（实时显示调用次数与最近模型/耗时，`FOREGROUND_SERVICE_IMMEDIATE`）+ WakeLock/WiFiLock + AlarmManager（Doze 兼容）+ JobScheduler 兜底 + 开机自启 + 电池优化白名单；
- **内容审核与防撤回**：输入审核返回 400 `content_filter`；输出审核触发“撤回”时保留已生成内容并正常结束，不再出现一段回答 + 一段拒绝；
- **模型实测边界**：11 个模型均支持工具调用与多轮；均不支持识图（图片/文件上传接口存在但模型广场不消费）；上游无思考回传（已保留透传逻辑）；详见 `docs/api-research.md`；
- **界面**：单页卡片式 UI，自动适配浅色/深色模式，深色线性启动图标；
- **零第三方依赖**：Android 端纯 Java + 系统 API，APK 体积小；GitHub Actions 自动构建并发布 Release；
- **Python 通用版本**：`clients/python/tianxi_ai_client.py` 单文件，内嵌签名私钥与 AES 参数，可独立调用模型广场；`serve` 子命令提供与 APK 对齐的 OpenAI 兼容本机/局域网 API（流式、流式工具调用、防撤回/静默收尾、审核错误、元数据、`/v1/responses`、`/v1/usage` 等），不依赖 Android；
- **可脱离 APK**：除 Python 版外，也可直接复用本仓库的纯 Java 协议层（`com.hiweny.tianxiapi.core`）。

## 下载

- 最新 Release APK：[`TianxiAiApi.apk`](https://github.com/Hiweny/tianxi-ai-api/releases/latest)
- 源码：[https://github.com/Hiweny/tianxi-ai-api](https://github.com/Hiweny/tianxi-ai-api)

### 命令行一键下载

直连 GitHub：

```bash
curl -L -o TianxiAiApi.apk "https://github.com/Hiweny/tianxi-ai-api/releases/latest/download/TianxiAiApi.apk"
```

GitHub 加速代理（`gh.geekertao.top`，国内网络推荐）：

```bash
curl -L -o TianxiAiApi.apk "https://gh.geekertao.top/https://github.com/Hiweny/tianxi-ai-api/releases/latest/download/TianxiAiApi.apk"
```

当前固定版本 v1.4.2（代理直链）：

```bash
curl -L -o TianxiAiApi.apk "https://gh.geekertao.top/https://github.com/Hiweny/tianxi-ai-api/releases/download/v1.4.2/TianxiAiApi.apk"
```

下载 Python 通用版单文件（代理）：

```bash
curl -L -o tianxi_ai_client.py "https://gh.geekertao.top/https://raw.githubusercontent.com/Hiweny/tianxi-ai-api/main/clients/python/tianxi_ai_client.py"
```

校验：`sha256sum TianxiAiApi.apk`（v1.4.2 为 `3829dc9e5ee2fdf7b4bc04778125373f72abf749b9db19420e93f047ef6f2a09`）。

> APK 使用仓库内置的 `keystore/tianxiapi.jks` 做发布签名，便于后续覆盖安装升级；该密钥仅用于本地侧载分发，不是服务端机密。

## 快速开始

1. 安装 APK，打开 App；
2. 按需修改端口（默认 `8787`）、API Key（默认 `sk-tianxi`）、默认模型；
3. 点击 **启动服务**，允许通知权限；建议再点“电池优化白名单”；
4. App 首页会显示：
   - 局域网 Base URL：`http://<手机IP>:8787/v1`
   - 本机 Base URL：`http://127.0.0.1:8787/v1`
5. 在电脑/其他设备上配置 OpenAI 客户端：

```python
from openai import OpenAI

client = OpenAI(base_url="http://192.168.1.100:8787/v1", api_key="sk-tianxi")
resp = client.chat.completions.create(
    model="通义千问-3.8-Max",
    messages=[{"role": "user", "content": "你好，介绍一下你自己"}],
)
print(resp.choices[0].message.content)
```

或直接 curl：

```bash
curl http://127.0.0.1:8787/v1/chat/completions \
  -H "Content-Type: application/json" \
  -H "Authorization: Bearer sk-tianxi" \
  -d '{"model":"通义千问-3.8-Max","messages":[{"role":"user","content":"你好"}]}'
```

也可直接使用 `/v1/responses`、`/v1/completions`、`/v1/usage`，详见 [`docs/openai-api.md`](docs/openai-api.md)。

接口详情、工具调用示例、错误码见 [`docs/openai-api.md`](docs/openai-api.md)。

## 模型清单与能力边界

当前模型广场（2026-12-23 实测）：6 个分类、11 个去重模型。

| 调用名（`/v1/models` 的 id） | 上游 modelId | 实测上下文 | TTFT / 吞吐 | 工具调用 | 识图 | 多轮 |
| --- | --- | ---: | ---: | :---: | :---: | :---: |
| 通义千问-3.8-Max | `aly-20260806105240-nmzkl` | ≥ 256K | 2.41s / 38.9 tok/s | ✅ | ❌ | ✅ |
| 豆包Seed2.1Turbo | `hsyq-20260803105938-dqnbb` | ≥ 145K | 3.78s / 38.6 tok/s | ✅ | ❌ | ✅ |
| 智谱-GLM-5.2 | `aly-20260827113442-bpccz` | ≥ 96K | 1.82s / 40.9 tok/s | ✅ | ❌ | ✅ |
| 智谱-GLM-5.1 | `aly-20260522161801-rrfpk` | ≥ 90K | 1.79s / 60.1 tok/s | ✅ | ❌ | ✅ |
| 混元-Hy3-Preview | `tx-20260522161615-bjfqj` | ≥ 17K | 1.71s / 69.2 tok/s | ✅ | ❌ | ✅ |
| 通义千问-3.7-Max | `aly-20260803135229-jgizy` | ≥ 256K | 2.02s / 40.5 tok/s | ✅ | ❌ | ✅ |
| DeepSeek-V4FlA | `hsyq-20260522142305-mgzmh` | ≥ 280K | 3.26s / 67.0 tok/s | ✅ | ❌ | ✅ |
| 通义千问-3.7-Plus | `aly-20260611104321-cxtjy` | ≥ 256K | 2.32s / 53.5 tok/s | ✅ | ❌ | ✅ |
| 豆包-Seed2.0Lite | `hsyq-20260318143756-drvhm` | ≥ 90K | 2.71s / 41.2 tok/s | ✅ | ❌ | ✅ |
| 豆包-Seed2.0Mini | `hsyq-20260408171910-zwugp` | ≥ 27K | 1.47s / 87.3 tok/s | ✅ | ❌ | ✅ |
| 智谱-GLM-5 | `aly-20260312135112-ztgqw` | ≥ 145K | 1.83s / 41.2 tok/s | ✅ | ❌ | ✅ |

- “实测上下文”为唯一暗号长文测试通过的最大 prompt tokens；`≥` 表示只测到该值，并非标称上限。
- 工具调用 11/11 通过（工具调用 → 工具结果回传 → 最终回答），无需工具的问题不会误调用。
- 完整测试方法、阈值与原始数据见 [`docs/api-research.md`](docs/api-research.md) 和 `docs/data/`。

## 逆向与协议

- 模型列表：`POST https://laa.lenovomm.com/xiaotian-aisquare/api/v1/pp/modelsquare/list`（仅需 `Authorization: Bearer <游客Token>`）
- 游客 Token：`POST https://laa.lenovomm.com/xiaotian-m/api/m/ai/token/v4`（RSA2 签名 + AES 加密 IMEI 作为 `sn`）
- 模型对话：`POST https://ai.lenovomm.com/cloud-ai-core/commercial/v1/chat/completion`（SSE，请求体 RSA2 签名）
- RSA 私钥来自 `libtianxijnikey.so` 的 `SafeUtils.c1()`，AES 参数来自 `DecryptParamUtil`

完整推导、签名规则、私钥位置、字段说明见 [`docs/reverse-engineering.md`](docs/reverse-engineering.md)。

## 项目结构

```text
.
├── app/                         Android 应用（纯 Java，无第三方依赖）
│   └── src/main/java/com/hiweny/tianxiapi/
│       ├── MainActivity.java    单页控制台 UI
│       ├── ApiService.java      前台服务：HTTP 服务 + 保活
│       ├── BootReceiver.java    开机自启 + 15 分钟看门狗
│       ├── Prefs.java / Log.java
│       ├── core/
│       │   ├── TianxiClient.java  签名、游客 Token、模型列表、SSE 对话
│       │   ├── PromptAdapter.java OpenAI messages/tools → 上游协议
│       │   ├── ToolBridge.java    工具调用解析 / 流式标记处理
│       │   ├── Json.java / Tools.java
│       └── server/
│           ├── HttpServer.java    极简 HTTP/1.1 服务器（chunked SSE）
│           └── ApiRouter.java     OpenAI 兼容路由
├── clients/python/             独立 Python 客户端 + OpenAI 兼容本机服务（serve 子命令）
├── docs/                       逆向、API、模型研究、保活文档与原始数据
├── tools/JvmServerMain.java    纯 JVM 启动入口（调试路由层用）
├── keystore/tianxiapi.jks      发布签名（仅用于侧载分发）
└── .github/workflows/android.yml  GitHub Actions 构建 + Release
```

## 本地调试

不安装 Android 也能调试协议层和 OpenAI 路由：

```bash
mkdir -p /tmp/txout
javac -encoding UTF-8 -d /tmp/txout \
  $(find app/src/main/java/com/hiweny/tianxiapi/core app/src/main/java/com/hiweny/tianxiapi/server -name '*.java') \
  tools/JvmServerMain.java
java -cp /tmp/txout JvmServerMain 18787 "通义千问-3.8-Max" sk-tianxi
```

然后访问 `http://127.0.0.1:18787/v1`。

## Python 通用版（CLI + OpenAI 兼容本机服务）

```bash
pip install requests cryptography

# 1) 查看模型广场 / 单次对话（脱离 APK）
python3 clients/python/tianxi_ai_client.py list
python3 clients/python/tianxi_ai_client.py chat 通义千问-3.8-Max "你好"

# 2) 启动 OpenAI 兼容 API（本机或局域网，与 Android 版接口对齐）
python3 clients/python/tianxi_ai_client.py serve --host 0.0.0.0 --port 8787 --api-key sk-tianxi
```

启动后可把任意 OpenAI 客户端指向 `http://127.0.0.1:8787/v1`（API Key `sk-tianxi`）：

```python
from openai import OpenAI

client = OpenAI(base_url="http://127.0.0.1:8787/v1", api_key="sk-tianxi")
resp = client.chat.completions.create(
    model="通义千问-3.8-Max",
    messages=[{"role": "user", "content": "你好"}],
)
print(resp.choices[0].message.content)
```

Python 版 `serve` 与 Android 端能力对齐，不依赖 APK 或本机 Android 服务：

- 接口：`GET /v1/models`（含 `/api/models` 别名、`/v1/models/{id}`）、`POST /v1/chat/completions`、`POST /v1/completions`、`POST /v1/responses`、`GET /v1/usage`、`/dashboard/billing/*`、`GET /healthz`；未实现能力返回 `501 unsupported_endpoint`；
- 真流式 SSE：正文逐片输出；`stream=true` + `tools` 也流式，结束时下发 `tool_calls` 增量与 `finish_reason=tool_calls`；支持 `stream_options.include_usage`；长工具调用期间每 4 秒发 SSE `: keep-alive` 注释保活；
- 工具调用循环：上游断流/未收到结束标记自动重试并前缀去重；工具参数被 `max_tokens` 截断时自动提升 `max_tokens`（2048 → 4096 → 8192 → 16384）重试补全；支持裸 JSON 工具调用且不泄漏正文；
- 工具调用：`tools` / `tool_calls` / `tool_choice` 文本协议注入与宽容解析，多轮工具结果回传；
- **防撤回 / 内容审核**：输入审核返回 `400 content_filter`；输出审核撤回（`outputSensitive` / `needClearHistory` / “换个话题”三种形态）保留已生成内容并**静默正常结束**，不发 error 事件，已输出部分内容后上游出错同样静默 `stop`，避免前端丢弃半截回答反复重试；
- 消息规范化：`system` 合并到首条 user、连续同角色合并、首条 assistant 丢弃、尾部 assistant 补 `continue`，修复上游“请稍后重试”；
- 模型元数据：上下文/输出/工具/识图/推理/流式能力，`architecture`、`top_provider`、`supported_parameters`、`permission` 等字段与 Android 版一致。

> Python 版已用仓库同一套 `tools/emulator_test.py`（接口 E2E）与 `tools/sdk_emulator_test.py`（OpenAI 官方 Python SDK）验证，全部 PASS。

## 构建与发布

- 推送 `main` 或手动触发 `Android Build & Release` 工作流会构建 APK 并上传 artifact；
- 推送 `v*` 标签（如 `v1.0.0`）会创建 GitHub Release 并附上 APK；
- 发布密钥：`keystore/tianxiapi.jks`（storePassword / keyPassword：`tianxiapi123`，alias：`tianxiapi`）。

## 参考与设计依据

接口与元数据设计参考了通用 OpenAI 网关项目与官方规范：

- OpenAI API 规范（Chat Completions / Completions / Responses / Models / Usage）
- [New API](https://github.com/QuantumNous/new-api)：模型广场元数据（上下文、能力、端点、定价）与 `/v1/responses` 等兼容接口
- [LiteLLM](https://github.com/BerriAI/litellm)：统一 `/chat/completions`、`/responses`、`/embeddings`、`/images`、`/audio` 等路由与响应格式
- 主流反代封装项目的通用做法：模型别名解析、流式 SSE 透传、工具调用协议适配、用量统计与错误码映射

## 免责声明

本项目仅用于学习研究与个人互操作测试，接口与模型均来自天禧 AI 模型广场公开客户端。请遵守相关服务条款与法律法规，不要高频、批量或商业滥用。因使用本项目产生的任何后果由使用者自行承担。
