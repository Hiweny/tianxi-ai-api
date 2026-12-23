# 天禧 AI（4.6.0.12042）模型广场逆向分析报告

> 分析目标：从 `天禧AI_4.6.0.12042.apk` 中定位“模型广场”的模型列表接口与模型对话接口，并验证在脱离 APK、无需登录的情况下能否直接调用。
>
> 结论：**接口可以直接找到，但部分请求需要按 APK 的规则构造签名与游客 Token。** 签名私钥和 AES 密钥都内置在 APK（`libtianxijnikey.so` 与 `DecryptParamUtil`）中，因此可以完全脱离 APK 复现请求。模型广场当前 6 个分类、11 个去重模型已全部调用成功。

---

## 1. 样本信息与关键位置

| 项目 | 值 |
| --- | --- |
| 文件名 | `天禧AI_4.6.0.12042.apk` |
| 包名 | `com.lenovo.menu_assistant.hd` |
| versionName | `4.6.0.12042` |
| versionCode | `3700` |
| 关键 H5 入口 | `assets/www/assets/ModelMarket-BarDQMRP.js` |
| 关键 H5 逻辑 | `assets/www/assets/index-DCxu8bRA.js`、`index-CqR8apkB.js`、`ModelMarkerChat-DoI5tkon.js` |
| Token 请求类 | `com.lenovo.menu_assistant.request.SecurityTokenRequestV4`（classes3.dex） |
| 游客 Token 逻辑 | `com.lenovo.menu_assistant.biz.asr.AsrTokenBiz`（classes2.dex） |
| 签名工具类 | `defpackage.z39`、`defpackage.qm1`（classes3.dex） |
| 私钥与 JNI | `libtianxijnikey.so` 的 `Java_com_lenovo_keys_util_SafeUtils_c1` |
| AES 工参 | `com.lenovo.oaid.DecryptParamUtil`（classes3.dex） |
| AS WebSocket 实现 | `defpackage.kt`（`AsWsBiz`）、`defpackage.au`（`AsWsManager`）、`com.lenovo.menu_assistant.mcp.bean.AsAuthBean` |

---

## 2. 核心接口总览

| 用途 | 方法与 URL | 鉴权 / 签名 |
| --- | --- | --- |
| 游客 Token | `POST https://laa.lenovomm.com/xiaotian-m/api/m/ai/token/v4` | RSA2 签名（c1 私钥）+ AES 加密 IMEI 作为 `sn` |
| 模型广场列表 | `POST https://laa.lenovomm.com/xiaotian-aisquare/api/v1/pp/modelsquare/list` | 仅需 `Authorization: Bearer <游客Token>`，无需请求体签名 |
| 模型对话（可用） | `POST https://ai.lenovomm.com/cloud-ai-core/commercial/v1/chat/completion` | `Authorization: Bearer <游客Token>` + 请求体 RSA2 签名，SSE 流式返回 |
| 模型广场 AS WebSocket（附带发现） | `wss://as-gateway-pad.lenovomm.com/rest/v1/events?...` | 连接后用 `auth_check` 发送游客 Token；`target=model_square` |

> 模型列表接口的请求体可以精简为 `{"versionCode":"3700","versionName":"4.6.0.12042","nonce":"<uuid>","platform":"pad"}`；APK 原逻辑还会附带 `appId / merchantId / sign_type / timestamp / sign`，但实测服务端不校验。

---

## 3. 游客 Token 的生成方式

### 3.1 H5 到原生的调用链

`ModelMarket` 页面通过 `getModelMarketList()` 获取列表，它内部调用的是 H5 `request` 封装。`request` 的请求拦截器会：

1. 从原生桥 `base.login.getSecurityToken` 取 Token，放入 `Authorization: Bearer <token>`、`user_token`；
2. 对 POST 请求合并公共字段 `appId / merchantId / sign_type / timestamp / nonce`；
3. 调用原生 `agent.utils.getSign` 对合并后的对象签名，结果写入 `sign`。

当用户未登录时，原生 `AsrTokenBiz.getSecurityToken()` 走 `getSecurityTokenWithUnLogin()`，调用：

```
POST https://laa.lenovomm.com/xiaotian-m/api/m/ai/token/v4
```

请求字段（`SecurityTokenRequestV4.build()`）：

| 字段 | 来源 |
| --- | --- |
| `appId` | 固定 `1435471025095296` |
| `clientVersion` | `4.6.0.12042` |
| `hashSn` | 固定 `"-"` |
| `sn` | `DecryptParamUtil.encryption(IMEI)` |
| `nonce` | 当前毫秒时间戳字符串 |
| `sign_type` | `"RSA2"` |
| `timestamp` | 当前毫秒时间戳字符串 |
| `version` | `"1.0"` |
| `sign` | 对以上字段（不含 `sign`）按规则签名 |

### 3.2 `sn` 的 AES 计算

`DecryptParamUtil` 中硬编码了 AES-128-CBC 的密钥与 IV：

- `yek = "AD53C31142C04602ACA5EBE643E319B9"`（UTF-8 字节，32 位十六进制字符）
- `iv = "1C5A15C374624C27"`（16 字节）
- 变换：`AES/CBC/PKCS5Padding`，结果 Base64

```python
# sn = Base64(AES-CBC-PKCS7(imei))
padded = PKCS7(128).padder().update(imei.encode()) + finalize()
sn = base64(AES_CBC(yek, iv, padded))
```

实测任意 15 位数字 IMEI 均可通过校验，服务端不验证其真实性；游客身份会变成 `sn:guest<IMEI>`。

### 3.3 签名算法与私钥位置

`qm1.b(map, key)` → `z39.d(z39.b(map), key)`：

1. `z39.b`：将 Map 的 key 按 ASCII 升序排序，跳过空值，按 `k=v` 用 `&` 连接；
2. `z39.d`：对拼接串做 `SHA256WithRSA`（PKCS#1 v1.5），结果 Base64；
3. `key` 来自 `SafeUtils.c1()`。

`SafeUtils` 静态加载 `libtianxijnikey.so`，`c1()` 的 JNI 实现（arm64-v8a，符号地址 `0x2579c`）会从 `.rodata` 偏移 `0x181a1` 复制 848 字节并返回，内容是一把 1024-bit RSA 私钥的 PKCS#8 Base64（以 `MIICeAIBADANBgkqhkiG9w0BAQEF...` 开头）。

签名拼接串示例（游客 Token，按 key 排序）：

```
appId=1435471025095296&clientVersion=4.6.0.12042&hashSn=-&nonce=...&sign_type=RSA2&sn=...&timestamp=...&version=1.0
```

> 实测缺 `sign` 时返回：`{"code":500,"message":"verify signature failure"}`；签名正确但 `sn` 不是合法 Base64/AES 时，返回 `Input byte[] should at least have 2 bytes for base64 bytes`。这说明 `sign` 与 `sn` 都会被服务端校验。

### 3.4 游客 Token 结构

返回的 `data.accessToken` 是 JWT，解码 payload 示例：

```json
{
  "license": "made by lenovo",
  "aud": ["oauth2-resource", "cloud-ai-core"],
  "user_name": "sn:guest860000000000001",
  "lid": "sn:guest860000000000001",
  "scope": ["all"],
  "exp": 1798204910,
  "authorities": ["ROLE_ADMIN"],
  "jti": "...",
  "client_id": "1435471025095296",
  "username": "sn:guest860000000000001"
}
```

Token 有效期约 48 小时（`exp - 获取时间`）。

---

## 4. 模型广场列表

### 4.1 调用方式

```
POST https://laa.lenovomm.com/xiaotian-aisquare/api/v1/pp/modelsquare/list
Authorization: Bearer <游客Token>
Content-Type: application/json

{"versionCode":"3700","versionName":"4.6.0.12042","nonce":"<uuid>","platform":"pad"}
```

- 只带 `Authorization` 即可成功，不需要 `user_token`、`device_id`，也不需要请求体签名。
- 不带 Token 返回 `401 {"code":401,"message":"Full authentication is required to access this resource"}`。
- 响应 `code=10000`，`data.categoryList` 为分类及模型数组。

### 4.2 模型清单（6 个分类，11 个去重模型）

| 分类 | 模型 | modelId |
| --- | --- | --- |
| 推荐 / 通义千问 | 通义千问-3.8-Max | `aly-20260806105240-nmzkl` |
| 推荐 / 豆包 | 豆包Seed2.1Turbo | `hsyq-20260803105938-dqnbb` |
| 推荐 / 智谱 | 智谱-GLM-5.2 | `aly-20260827113442-bpccz` |
| 推荐 / 智谱 | 智谱-GLM-5.1 | `aly-20260522161801-rrfpk` |
| 推荐 / 腾讯混元 | 混元-Hy3-Preview | `tx-20260522161615-bjfqj` |
| 推荐 / 通义千问 | 通义千问-3.7-Max | `aly-20260803135229-jgizy` |
| 推荐 / Deepseek | DeepSeek-V4FlA | `hsyq-20260522142305-mgzmh` |
| 通义千问 | 通义千问-3.7-Plus | `aly-20260611104321-cxtjy` |
| 豆包 | 豆包-Seed2.0Lite | `hsyq-20260318143756-drvhm` |
| 豆包 | 豆包-Seed2.0Mini | `hsyq-20260408171910-zwugp` |
| 智谱 | 智谱-GLM-5 | `aly-20260312135112-ztgqw` |

分类为：`1 推荐`、`2 通义千问`、`3 Deepseek`、`5 豆包`、`11 腾讯混元`、`12 智谱`。同一模型可出现在多个分类中。

完整响应保存在 [`docs/data/models.json`](data/models.json)。

---

## 5. 模型对话接口

### 5.1 接口位置

`ModelMarkerChat-DoI5tkon.js` 里模型广场聊天请求的目标 URL 为：

```
https://ai.lenovomm.com/cloud-ai-core/commercial/v1/chat/completion
```

H5 的 `buildMMAuthorReqSSEData()` 会构造如下请求体（再由 `agent.utils.getSign` 签名）：

| 字段 | 说明 |
| --- | --- |
| `appId` | `1435471025095296` |
| `merchantId` | `1213110283744128` |
| `enableTrace` | `true` |
| `hasSystem` | `false` |
| `llm` | 模型广场返回的 `modelId` |
| `maxOutputTokens` | 默认 `2048` |
| `nonce` | UUID |
| `pluginIds` | `"[]"` |
| `promptCode` | `""` |
| `requestId` / `sessionId` | UUID |
| `sign_type` | `"RSA2"` |
| `stream` | `true` |
| `timestamp` | 毫秒时间戳字符串 |
| `nickname` | `"小天"` |
| `user` | 用户 ID；游客即 IMEI（实测可为任意值，甚至空串） |
| `version` | `"1.0"` |
| `messages` | JSON 字符串，如 `[{"role":"user","content":{"input":"问题"}}]` |
| `sign` | 对以上字段签名（同第 3.3 节规则，使用同一把 c1 私钥） |

请求头（实测只需第一个）：

```
Authorization: Bearer <游客Token>
Content-Type: application/json
Accept: text/event-stream
```

### 5.2 实测结果

- 不带 `sign`：`HTTP 500`（截断的服务端异常，说明签名校验前置）。
- 不带 Token：`HTTP 401`。
- 带游客 Token + 正确签名：`HTTP 200`，`text/event-stream`，返回 `data:{...}` 行。
- 响应为逐字 SSE，`data.result` 为增量文本，末尾有 `isEnd=true`、`finishReason`、`usage`。
- 使用 `modelId` 作为 `llm`，服务端会路由到实际模型，并在响应 `data.llm` / `data.llmName` 中返回上游模型名。

### 5.3 全部模型调用验证

对 11 个去重模型逐一发送“用一句话介绍你自己。”，结果如下（`call_ok` 均为 `true`）：

| 模型广场名称 | modelId | 上游实际模型（响应 llm） | 上游模型名 | 说明 |
| --- | --- | --- | --- | --- |
| 通义千问-3.8-Max | `aly-20260806105240-nmzkl` | `qianwen/qwen3.8-max` | `qwen3.8-max` | 正常 |
| 豆包Seed2.1Turbo | `hsyq-20260803105938-dqnbb` | `doubao/ep-20260803105610-7zkls` | `Doubao-Seed-2.1-turbo` | 正常 |
| 智谱-GLM-5.2 | `aly-20260827113442-bpccz` | `qianwen/glm-5.2` | `glm-5.2` | 正常（走通义渠道） |
| 智谱-GLM-5.1 | `aly-20260522161801-rrfpk` | `qianwen/glm-5.1` | `glm-5.1` | 正常（走通义渠道） |
| 混元-Hy3-Preview | `tx-20260522161615-bjfqj` | `tengxunhy/hy3-preview` | `Hy3 preview` | 正常 |
| 通义千问-3.7-Max | `aly-20260803135229-jgizy` | `qianwen/qwen3.7-max` | `qwen3.7-max` | 正常 |
| DeepSeek-V4FlA | `hsyq-20260522142305-mgzmh` | `doubao/ep-20260520141952-qscqg` | `DeepSeek-V4-flash-0731` | 正常（走火山/豆包渠道） |
| 通义千问-3.7-Plus | `aly-20260611104321-cxtjy` | `qianwen/qwen3.7-plus` | `qwen3.7-plus` | 正常 |
| 豆包-Seed2.0Lite | `hsyq-20260318143756-drvhm` | `doubao/ep-20260228114442-sj6hx` | `Doubao-Seed-2.0-lite` | 正常 |
| 豆包-Seed2.0Mini | `hsyq-20260408171910-zwugp` | `doubao/ep-20260310103806-59bjq` | `Doubao-Seed-2.0-mini` | 正常 |
| 智谱-GLM-5 | `aly-20260312135112-ztgqw` | `qianwen/glm-5` | `glm-5` | 正常 |

每个模型的完整回复、token 用量、工具协议与上下文实测见 [`docs/api-research.md`](api-research.md) 与 `docs/data/`。

### 5.4 响应解析示例

```json
{
  "code": 10000,
  "message": "Success",
  "data": {
    "id": "chatcmpl-...",
    "object": "chat.completion.chunk",
    "created": 1798031845,
    "sentenceId": 3,
    "isEnd": "false",
    "result": "，我是通义",
    "reasoningContent": "",
    "llm": "qianwen/qwen3.8-max",
    "llmName": "qwen3.8-max",
    "usage": null,
    "finishReason": ""
  }
}
```

---

## 6. 附带发现：模型广场的 AS WebSocket 通道

除了 HTTP 对话接口，H5 模型广场页面在 `ModelMarkerChat` 中实际走的是 `startChatStreamCtn` → `CHANNEL_TYPE.AS`，即 AS 网关 WebSocket：

```
wss://as-gateway-pad.lenovomm.com/rest/v1/events
    ?appId=1435471025095296
    &deviceId=<IMEI>
    &deviceType=Pad
    &resourceId=main
```

连接建立后 native 会发送：

```json
{"type":"auth_check","timestamp":"<ms>","data":{"clientId":"1435471025095296","token":"<游客Token>"}}
```

收到 `{"type":"websocket_open",...}` 表示鉴权成功。随后发送的 `query` 消息（`buildChatReqSSEData` 构造并经 `mergeDataWithDefault` 合并默认字段）关键字段：

```json
{
  "type": "query",
  "header": {"tab_id":"model_square","session_id":"...","request_id":"...","user_id":"<IMEI>","device_id":"<IMEI>"},
  "data": {"text":"<问题>","enableTrace":true},
  "target": {"type":"agent","id":"model_square"},
  "extend": {
    "llm":"<modelId>",
    "conversation_type":"MODEL_SQUARE",
    "history_message":[],
    "device_info": {...},
    "thcp_switch":1,
    "entry_point":"main_pad"
  }
}
```

实测 WebSocket 可连接并完成 `websocket_open` 鉴权，但以游客 Token 发送 `query` 时，服务端在约 1 秒内返回：

```json
{"data":{"isEnd":true,"content_type":"text","error":{"code":"request_failed","message":"user is required","type":"request_failed"}}}
```

我曾尝试把 `user_id`/`source.id` 设为 IMEI、`sn:guest<IMEI>`，并在顶层/`extend`/`data` 增加 `user` 字段，仍返回相同错误。该通道可能要求登录用户上下文或额外的路由参数；由于 HTTP 对话接口已可稳定调用全部模型，未继续深挖。

---

## 7. 结论：是“直接找到接口”还是“构造 APK 请求”？

- **模型列表**：属于“直接找到接口”——只要拿到游客 Token，用最简请求体直接 `POST` 即可，无需签名。
- **模型对话**：属于“构造 APK 请求”——接口地址和字段可直接从 H5 得到，但服务端强制校验收求和 Token：
  - 游客 Token 接口需要 RSA2 签名与 AES 加密的 `sn`；
  - 对话接口需要 RSA2 签名；
  - 私钥、AES 密钥、签名拼接规则都在 APK 内，提取后即可离线复现。
- **是否依赖 APK 运行**：不依赖。`clients/python/tianxi_ai_client.py` 已内嵌 key 与算法，任意机器仅需 Python + `requests` + `cryptography` 即可调用。
- **是否需要登录**：不需要。使用游客 Token（`sn:guest<IMEI>`）即可列出并调用全部 11 个模型。

---

## 8. 复现与验证

```bash
pip install requests cryptography

# 查看模型广场
python3 clients/python/tianxi_ai_client.py list

# 调用指定模型
python3 clients/python/tianxi_ai_client.py chat aly-20260806105240-nmzkl "用一句话介绍你自己"

# 指定任意 15 位 IMEI 作为游客身份
python3 clients/python/tianxi_ai_client.py --imei 868888888888888 chat hsyq-20260522142305-mgzmh "你好"
```

Android 端的完整实现（游客 Token 缓存、请求签名、OpenAI 兼容层、工具协议适配、前台保活）见仓库根目录与 `docs/openai-api.md`。

已验证：

- `python3 clients/python/tianxi_ai_client.py list` 返回 6 个分类、11 个去重模型；
- `python3 clients/python/tianxi_ai_client.py chat ...` 返回 HTTP 200 SSE 并流式输出；
- 11 个模型全部调用成功（详见 `docs/data/research_perf.json` 与 `docs/api-research.md`）。

---

## 9. 说明与风险

1. 游客 Token 接口偶发返回 `nonce str verify failure` 或空 `data`，属于服务端风控/瞬时异常，重试即可；客户端已内置重试。
2. 对话接口在快速连续请求时偶发 HTTP 400/500，建议控制调用频率并做退避重试。
3. 游客模式可能存在查询次数或额度限制（H5 中存在 `getGuestQueryCount` / `getGuestQueryMaxLimit` 逻辑），请勿高频或批量滥用。
4. 私钥内置在 APK 中，意味着“RSA2 签名”只能作为客户端完整性校验，不能作为服务端可信身份边界；本报告仅用于安全研究与接口互操作验证，请遵守相关服务条款与法律法规。
5. 接口、字段、模型清单可能随服务端版本更新变化；如失效，可按本报告第 3、5 节的定位方法在更新后的 APK 中重新提取。

---

## 10. 交付文件

| 文件 | 说明 |
| --- | --- |
| `clients/python/tianxi_ai_client.py` | 独立 Python 客户端，支持 `list` 与 `chat` 两个子命令 |
| `docs/data/models.json` | 模型广场列表接口的原始响应 |
| `docs/api-research.md` | 11 个模型的上下文、性能、工具协议与多轮能力实测 |
| `docs/openai-api.md` | 本仓库 Android 端 OpenAI 兼容接口使用说明 |
