#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
天禧AI（天禧 AI 4.6.0.12042）模型广场独立客户端 + OpenAI 兼容本机服务（Python 通用版）

不依赖 APK / 不依赖登录：使用 APK 内置的客户端签名证书 + 游客 Token 接口，
直接调用模型广场列表接口和模型对话接口。

用法：
  python3 tianxi_ai_client.py list
  python3 tianxi_ai_client.py chat "通义千问-3.8-Max" "你好，介绍一下你自己"
  python3 tianxi_ai_client.py chat "豆包-Seed2.0Mini" "1+1=?"
  python3 tianxi_ai_client.py --imei 860000000000001 list

  # 启动 OpenAI 兼容的本机/局域网 API（与 Android 版接口对齐）
  python3 tianxi_ai_client.py serve --host 0.0.0.0 --port 8787 --api-key sk-tianxi
  # 之后可把任意 OpenAI 客户端指向 http://127.0.0.1:8787/v1

依赖：pip install requests cryptography
"""
import argparse
import base64
import json
import re
import sys
import threading
import time
import uuid
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, unquote, urlsplit

import requests
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import padding
from cryptography.hazmat.primitives.ciphers import Cipher, algorithms, modes
from cryptography.hazmat.primitives.padding import PKCS7

APP_ID = "1435471025095296"
MERCHANT_ID = "1213110283744128"
CLIENT_VERSION = "4.6.0.12042"
VERSION_CODE = "3700"
DEFAULT_IMEI = "860000000000001"
DEFAULT_MODEL = "通义千问-3.8-Max"
DEFAULT_API_KEY = "sk-tianxi"
SERVER_VERSION = "1.4.2"

TOKEN_URL = "https://laa.lenovomm.com/xiaotian-m/api/m/ai/token/v4"
MODEL_LIST_URL = "https://laa.lenovomm.com/xiaotian-aisquare/api/v1/pp/modelsquare/list"
CHAT_URL = "https://ai.lenovomm.com/cloud-ai-core/commercial/v1/chat/completion"

USER_AGENT = (
    "Mozilla/5.0 (Linux; Android 15; Lenovo Pad) AppleWebKit/537.36 "
    "(KHTML, like Gecko) Version/4.0 Chrome/131.0.0.0 Mobile Safari/537.36"
)

# 来自 libtianxijnikey.so 中 SafeUtils.c1() 返回的 PKCS#8 RSA 私钥（Base64）
RSA_KEY_B64 = (
    "MIICeAIBADANBgkqhkiG9w0BAQEFAASCAmIwggJeAgEAAoGBAM/2WsMhfmG7avxnSGTYCNiQxaQdL/+kAJZiwC4Z0kNLxIseQ+e0tQjSoYM0SuKhvByGMUGHiqzXJc1oG4XauGCAIejJunyS2ZnxHER49sEgJl/gIbaADEbAOe3mjV1PeweXXKUxhqTwayfSc1KBv6GYN9gmkukcHJP45SjN8WDbAgMBAAECgYEAua7pk1kQkwrYl81QYlpSa6u4DLTS6prwu1Yo6gC8MMIyF1VKpFRBYENRWukSBBEM+RsIV85CD9l6M1FFYdrMzCAYt5OilS8AFdkgc5i7/y627xUwyZc/15NUUQJNkpzLg+nto5kPJPWPZEb7D8iBS3ShQWEnCBhOfjZt9FSXHuECQQD3Kyry/OSf7lypuLMr1hAYj3gZz8JN/YHMXhxFnTduFXTAtbO6mZLyb3eWlbhcy2OdLqovtZeUDceQ7ppZGniPAkEA12SR3G+cvKFD7GGsqlByr0KjMZM2/azq17PUv+afznhz0rU7zt3RxBNo4MigKoOiEbrF5t5CDB14Mc0s9KQA9QJBAJ9SEAk4whXlC43LJJLpFM8AC6Z3qQOkmPom34pv4L7wzaU6enOZcoMbHrbOI1yNLdSvs7u1DdO9Xhop8wvkaDkCQQC+bLdXv4U+bwRx81iHql/5+lv09EXlt/5XfTFWBzq5e1xKqNebaBiP1Okf8b9IVt/t9MYJ+e1CcLtWrCJWlrgRAkB3LTceiJ8OWFoMNcxW78C0AFE0k3JLgKul5Lw6tunOz0Fnlm4KflMVf/q2jG9ODoo8mVbRTD7bHDlSHLNzmcvo"
)

# DecryptParamUtil 中硬编码的 AES-128-CBC 密钥与 IV（用于加密 IMEI 得到 sn 字段）
AES_KEY = b"AD53C31142C04602ACA5EBE643E319B9"
AES_IV = b"1C5A15C374624C27"

_RSA_KEY = serialization.load_der_private_key(base64.b64decode(RSA_KEY_B64), password=None)

# 模型实测元数据（与 Android 端内置表一致）
META = {
    "aly-20260806105240-nmzkl": ("阿里云", "通义千问", 256000, 2410, 38.9),
    "hsyq-20260803105938-dqnbb": ("字节跳动", "豆包", 145000, 3780, 38.6),
    "aly-20260827113442-bpccz": ("智谱AI", "GLM", 96000, 1820, 40.9),
    "aly-20260522161801-rrfpk": ("智谱AI", "GLM", 90000, 1790, 60.1),
    "tx-20260522161615-bjfqj": ("腾讯混元", "Hunyuan", 17000, 1710, 69.2),
    "aly-20260803135229-jgizy": ("阿里云", "通义千问", 256000, 2020, 40.5),
    "hsyq-20260522142305-mgzmh": ("DeepSeek / 火山", "DeepSeek", 280000, 3260, 67.0),
    "aly-20260611104321-cxtjy": ("阿里云", "通义千问", 256000, 2320, 53.5),
    "hsyq-20260318143756-drvhm": ("字节跳动", "豆包", 90000, 2710, 41.2),
    "hsyq-20260408171910-zwugp": ("字节跳动", "豆包", 27000, 1470, 87.3),
    "aly-20260312135112-ztgqw": ("智谱AI", "GLM", 145000, 1830, 41.2),
}

BUILTIN_MODELS = [
    ("aly-20260806105240-nmzkl", "千问3.8-max", "通义千问-3.8-Max", "旗舰级大模型，胜任编程办公与复杂推理任务"),
    ("hsyq-20260803105938-dqnbb", "豆包-seed-2.1-turbo", "豆包Seed2.1Turbo", "均衡型旗舰，强编程推理适配规模化生产"),
    ("aly-20260827113442-bpccz", "阿里-glm5.2", "智谱-GLM-5.2", "阿里提供，长文创作与多轮对话稳定连贯"),
    ("aly-20260522161801-rrfpk", "阿里-glm5.1", "智谱-GLM-5.1", "阿里提供，编码能力进阶，适配复杂工程与长程文本任务"),
    ("tx-20260522161615-bjfqj", "腾讯混元-hy3-preview", "混元-Hy3-Preview", "融合快慢思考，推理与编码处理能力优异"),
    ("aly-20260803135229-jgizy", "千问3.7-max", "通义千问-3.7-Max", "高性能旗舰模型，适配编程办公长文本任务"),
    ("hsyq-20260522142305-mgzmh", "DeepSeek-v4-flash", "DeepSeek-V4FlA", "火山提供，具备深度思考能力，速度更快"),
    ("aly-20260611104321-cxtjy", "千问3.7-plus", "通义千问-3.7-Plus", "通用高效模型，适配日常对话与内容生成场景"),
    ("hsyq-20260318143756-drvhm", "豆包-seed-2.0-lite", "豆包-Seed2.0Lite", "通用均衡主力，适配长文档处理与内容创作"),
    ("hsyq-20260408171910-zwugp", "豆包-seed-2.0-mini", "豆包-Seed2.0Mini", "轻量极速响应，适配高并发轻量问答场景"),
    ("aly-20260312135112-ztgqw", "阿里-glm5", "智谱-GLM-5", "阿里提供，200K长上下文基座，适配编程开发与复杂推理"),
]

UNSUPPORTED = {
    "/v1/embeddings", "/embeddings",
    "/v1/images/generations", "/v1/images/edits", "/v1/images/variations",
    "/v1/audio/speech", "/v1/audio/transcriptions", "/v1/audio/translations",
    "/v1/moderations", "/v1/files", "/v1/fine_tuning/jobs", "/v1/batches",
    "/v1/vector_stores", "/v1/assistants", "/v1/threads",
}


class ApiError(Exception):
    def __init__(self, status, message, code=None, error_type="api_error"):
        super().__init__(message)
        self.status = int(status)
        self.message = message
        self.code = code
        self.error_type = error_type


class ChatResult(object):
    def __init__(self):
        self.text = ""
        self.reasoning = ""
        self.llm = ""
        self.llm_name = ""
        self.finish_reason = ""
        self.prompt_tokens = 0
        self.completion_tokens = 0
        self.total_tokens = 0
        self.has_usage = False
        self.refused = False
        self.filtered = False
        self.filter_type = ""

    def meta(self):
        out = {}
        if self.llm:
            out["llm"] = self.llm
        if self.llm_name:
            out["llmName"] = self.llm_name
        if self.finish_reason:
            out["finishReason"] = self.finish_reason
        if self.has_usage:
            out["usage"] = {
                "promptTokens": self.prompt_tokens,
                "completionTokens": self.completion_tokens,
                "totalTokens": self.total_tokens,
            }
        if self.filtered:
            out["filtered"] = True
            out["filterType"] = self.filter_type
        return out


# ----------------------------------------------------------------------
# 签名 / 加密 / 游客 Token / 模型列表
# ----------------------------------------------------------------------

def _value_to_str(value):
    if value is None:
        return ""
    if isinstance(value, bool):
        return "true" if value else "false"
    if isinstance(value, (int, float)):
        return str(value)
    if isinstance(value, str):
        return value
    return json.dumps(value, ensure_ascii=False, separators=(",", ":"))


def rsa_sign(payload):
    """按 APK 中 z39.b / qm1.b 的规则签名：key 升序、k=v 用 & 连接、SHA256WithRSA、Base64。"""
    parts = [
        f"{key}={_value_to_str(payload[key])}"
        for key in sorted(payload)
        if _value_to_str(payload[key]) != ""
    ]
    message = "&".join(parts)
    signature = _RSA_KEY.sign(
        message.encode("utf-8"), padding.PKCS1v15(), hashes.SHA256()
    )
    return base64.b64encode(signature).decode("ascii")


def aes_encrypt_imei(imei):
    """DecryptParamUtil.encryption(IMEI)：AES/CBC/PKCS5Padding 后 Base64。"""
    padder = PKCS7(128).padder()
    padded = padder.update(imei.encode("utf-8")) + padder.finalize()
    cipher = Cipher(algorithms.AES(AES_KEY), modes.CBC(AES_IV)).encryptor()
    encrypted = cipher.update(padded) + cipher.finalize()
    return base64.b64encode(encrypted).decode("ascii")


def get_guest_token(imei=DEFAULT_IMEI, retries=5):
    """调用游客 Token 接口，返回 JWT accessToken。"""
    last_error = None
    for attempt in range(retries):
        ts = str(int(time.time() * 1000))
        params = {
            "appId": APP_ID,
            "clientVersion": CLIENT_VERSION,
            "hashSn": "-",
            "sn": aes_encrypt_imei(imei),
            "nonce": ts,
            "sign_type": "RSA2",
            "timestamp": ts,
            "version": "1.0",
        }
        params["sign"] = rsa_sign(params)
        try:
            response = requests.post(TOKEN_URL, json=params, timeout=30)
            data = response.json()
            if data.get("code") == 10000 and (data.get("data") or {}).get("accessToken"):
                return data["data"]["accessToken"]
            last_error = data
        except Exception as exc:  # noqa: BLE001
            last_error = repr(exc)
        time.sleep(1 + attempt)
    raise RuntimeError(f"获取游客 Token 失败: {last_error}")


def get_models(token, retries=3):
    """调用模型广场列表接口，返回 categoryList 结构。"""
    body = {
        "versionCode": VERSION_CODE,
        "versionName": CLIENT_VERSION,
        "nonce": str(uuid.uuid4()),
        "platform": "pad",
    }
    headers = {"Authorization": "Bearer " + token, "Content-Type": "application/json"}
    last_error = None
    for attempt in range(retries):
        try:
            response = requests.post(MODEL_LIST_URL, json=body, headers=headers, timeout=30)
            data = response.json()
            if data.get("code") == 10000:
                return data["data"]
            last_error = data
        except Exception as exc:  # noqa: BLE001
            last_error = repr(exc)
        time.sleep(1 + attempt)
    raise RuntimeError(f"获取模型广场列表失败: {last_error}")


def unique_models(category_list):
    """按 modelId 去重，保留首次出现的模型信息。"""
    models = {}
    for category in category_list or []:
        for model in category.get("modelList") or []:
            models.setdefault(model["modelId"], model)
    return list(models.values())


def resolve_model_id(name_or_id, category_list):
    """支持中文模型名、modelName、modelShortName、原始 modelId。"""
    q = (name_or_id or "").strip()
    for model in unique_models(category_list):
        if q == model.get("modelId") or q == model.get("modelName") or q == model.get("modelShortName"):
            return model["modelId"]
    ql = q.lower()
    for model in unique_models(category_list):
        for key in ("modelId", "modelName", "modelShortName"):
            if ql == str(model.get(key, "")).lower():
                return model["modelId"]
    return q


def build_model(upstream_id, model_name="", short_name="", code="", description="", extra=None):
    extra = extra or {}
    vendor, family, ctx, ttft, tps = META.get(upstream_id, ("Lenovo", "Tianxi", 32000, None, None))
    if extra.get("vendor"):
        vendor = extra["vendor"]
    if extra.get("family"):
        family = extra["family"]
    if extra.get("context_length"):
        ctx = extra["context_length"]
    return {
        "id": short_name or model_name or upstream_id,
        "upstream_id": upstream_id,
        "model_name": model_name,
        "short_name": short_name,
        "code": code or upstream_id,
        "description": description or extra.get("description", ""),
        "vendor": vendor,
        "family": family,
        "context_length": ctx,
        "max_output_tokens": 16384,
        "supports_vision": False,
        "supports_tools": True,
        "supports_streaming": True,
        "supports_reasoning": False,
        "supports_parallel_tool_calls": True,
        "supports_system_prompt": True,
        "ttft_ms": ttft,
        "throughput_tps": tps,
    }


def builtin_models():
    return [build_model(up_id, name, short, up_id, desc) for up_id, name, short, desc in BUILTIN_MODELS]


# ----------------------------------------------------------------------
# 消息规范化 / 工具协议（与 Android 端 PromptAdapter / ToolBridge 对齐）
# ----------------------------------------------------------------------

TOOL_PROTOCOL = (
    "当需要调用工具时，只输出以下格式，不要输出解释、Markdown 代码块或其它文字：\n"
    '<tool_calls>[{"name":"工具名","arguments":{}}]</tool_calls>\n'
    "可以在数组中一次列出多个调用。收到工具返回结果后，再基于结果用自然语言回答。\n"
    "如果不需要调用任何工具，就直接回答，不要输出 <tool_calls> 标记。"
)


def extract_content(content):
    if content is None:
        return ""
    if isinstance(content, str):
        return content
    if isinstance(content, dict):
        t = content.get("text")
        if t is None:
            t = content.get("input")
        return "" if t is None else str(t)
    if isinstance(content, list):
        pieces = []
        for part in content:
            if isinstance(part, str):
                pieces.append(part)
            elif isinstance(part, dict):
                ptype = part.get("type")
                if ptype in ("text", "input_text", "output_text", None):
                    t = part.get("text")
                    if t is None:
                        t = part.get("input_text")
                    if t is None:
                        t = part.get("output_text")
                    if t is not None:
                        pieces.append(str(t))
                elif ptype == "image_url":
                    pieces.append("[用户附带了一张图片，但当前纯文本协议无法解析图片]")
        return "\n".join(pieces)
    return str(content)


def user_message(text):
    return {"role": "user", "content": {"input": "" if text is None else text}}


def assistant_message(text):
    return {"role": "assistant", "content": "" if text is None else text}


def parse_args(args):
    if args is None:
        return {}
    if not isinstance(args, str):
        return args
    s = args.strip()
    if not s:
        return {}
    try:
        return json.loads(s)
    except Exception:  # noqa: BLE001
        return args


def tools_enabled(tools, tool_choice):
    if not tools:
        return False
    if tool_choice == "none":
        return False
    if isinstance(tool_choice, dict) and tool_choice.get("type") == "none":
        return False
    return True


def build_tool_prompt(tools, tool_choice):
    if not tools_enabled(tools, tool_choice):
        return ""
    sb = ["## 可用工具\n你可以调用下列外部工具来完成任务：\n"]
    names = []
    for tool in tools or []:
        if not isinstance(tool, dict):
            continue
        fn = tool.get("function") if isinstance(tool.get("function"), dict) else tool
        name = fn.get("name")
        if not name:
            continue
        names.append(name)
        desc = (fn.get("description") or "").strip()
        params = fn.get("parameters")
        sb.append("- " + name)
        if desc:
            sb.append("：" + desc)
        sb.append("\n  参数 JSON Schema：")
        sb.append(json.dumps(params, ensure_ascii=False, separators=(",", ":")) if params is not None else "{}")
        sb.append("\n")
    if not names:
        return ""
    if tool_choice == "required":
        sb.append("本轮你必须调用至少一个工具。\n")
    elif isinstance(tool_choice, dict):
        fnobj = tool_choice.get("function") if isinstance(tool_choice.get("function"), dict) else {}
        fn_name = fnobj.get("name")
        if fn_name:
            sb.append("本轮你必须调用工具 " + fn_name + "。\n")
    sb.append(TOOL_PROTOCOL)
    return "".join(sb)


def _normalize_messages(out):
    norm = []
    for m in out:
        if not isinstance(m, dict):
            continue
        role = str(m.get("role"))
        if not norm:
            if role == "assistant":
                continue
            norm.append(m)
            continue
        last = norm[-1]
        last_role = str(last.get("role"))
        if role == last_role:
            if role == "user":
                a = last.get("content", {}).get("input", "") if isinstance(last.get("content"), dict) else ""
                b = m.get("content", {}).get("input", "") if isinstance(m.get("content"), dict) else ""
                a = "" if a is None else str(a)
                b = "" if b is None else str(b)
                if isinstance(last.get("content"), dict):
                    last["content"]["input"] = b if not a else (a if not b else a + "\n\n" + b)
            else:
                a = "" if last.get("content") is None else str(last.get("content"))
                b = "" if m.get("content") is None else str(m.get("content"))
                last["content"] = b if not a else (a if not b else a + "\n\n" + b)
        else:
            norm.append(m)
    if not norm:
        out[:] = []
        return
    if str(norm[-1].get("role")) == "assistant":
        norm.append(user_message("请继续。"))
    out[:] = norm


def build_messages(openai_messages, tools=None, tool_choice=None, extra_system=None):
    system_parts = []
    if extra_system and extra_system.strip():
        system_parts.append(extra_system.strip())
    for m in openai_messages or []:
        if not isinstance(m, dict):
            continue
        role = str(m.get("role") or "user")
        if role in ("system", "developer"):
            text = extract_content(m.get("content")).strip()
            if text:
                system_parts.append(text)
    tool_prompt = build_tool_prompt(tools, tool_choice)
    if tool_prompt:
        system_parts.append(tool_prompt)
    system_text = "\n".join(system_parts)

    out = []
    tool_id_to_name = {}
    pending_tool_results = []
    system_injected = False

    def flush_tool_results():
        if not pending_tool_results:
            return
        joined = "\n\n".join(pending_tool_results)
        del pending_tool_results[:]
        out.append(user_message("以下是工具返回结果，请据此继续回答用户：\n" + joined))

    for m in openai_messages or []:
        if not isinstance(m, dict):
            continue
        role = str(m.get("role") or "user").lower()
        if role in ("system", "developer"):
            continue
        if role in ("tool", "function"):
            tid = m.get("tool_call_id") or m.get("name")
            name = m.get("name") or (tool_id_to_name.get(tid) if tid else None)
            text = extract_content(m.get("content"))
            pending_tool_results.append(
                "[工具结果"
                + ((" " + str(name)) if name else "")
                + ((" id=" + str(tid)) if tid else "")
                + "]\n"
                + text
            )
            continue
        flush_tool_results()
        if role == "user":
            text = extract_content(m.get("content"))
            if not system_injected and system_text:
                text = "[系统指令]\n" + system_text + "\n[系统指令结束]\n\n" + text
                system_injected = True
            out.append(user_message(text))
        elif role == "assistant":
            text = extract_content(m.get("content"))
            tcs = m.get("tool_calls")
            if isinstance(tcs, list) and tcs:
                calls = []
                for tc in tcs:
                    if not isinstance(tc, dict):
                        continue
                    fn = tc.get("function") if isinstance(tc.get("function"), dict) else {}
                    name = fn.get("name")
                    if not name:
                        continue
                    raw_args = fn.get("arguments")
                    if isinstance(raw_args, str):
                        parsed_args = parse_args(raw_args)
                    elif raw_args is not None:
                        parsed_args = raw_args
                    else:
                        parsed_args = {}
                    call_obj = {}
                    tid = tc.get("id")
                    if tid:
                        call_obj["id"] = tid
                        tool_id_to_name[tid] = name
                    call_obj["name"] = name
                    call_obj["arguments"] = parsed_args
                    calls.append(call_obj)
                if calls:
                    if text:
                        text += "\n"
                    text += "<tool_calls>" + json.dumps(calls, ensure_ascii=False, separators=(",", ":")) + "</tool_calls>"
            if text:
                out.append(assistant_message(text))
    flush_tool_results()
    _normalize_messages(out)
    if not out:
        text = ("[系统指令]\n" + system_text + "\n[系统指令结束]\n\n请开始回答。") if system_text else "请开始回答。"
        out.append(user_message(text))
    elif system_text and not system_injected:
        last = out[-1]
        if isinstance(last, dict) and last.get("role") == "user" and isinstance(last.get("content"), dict):
            old = last["content"].get("input") or ""
            last["content"]["input"] = "[系统指令]\n" + system_text + "\n[系统指令结束]\n\n" + str(old)
    return out


OPEN_RE = re.compile(r"@@\s*tool[_-]?calls?\s*@@|<\s*tool[_-]?calls?\s*>|\[\[\s*tool[_-]?calls?\s*\]\]", re.I)
FENCED_RE = re.compile(r"```(?:json|tool_call[s]?)\s*([\s\S]*?)```", re.I)
FENCED_OPEN_RE = re.compile(r"^\s*```\s*(?:json|tool_call[s]?)?\s*[\[{]", re.I)

STRIP_PATTERNS = [
    re.compile(r"(?i)@@\s*end\s*@@|@@\s*tool[_-]?calls?\s*@@"),
    re.compile(r"(?i)<\s*/?\s*tool[_-]?calls?\s*>"),
    re.compile(r"(?i)tool[_-]?calls?>"),
]


def _index_open(text):
    m = OPEN_RE.search(text or "")
    return m.start() if m else -1


def extract_json_array(text):
    if not text:
        return None
    start = -1
    open_ch = close_ch = ""
    for i, ch in enumerate(text):
        if ch == "[":
            start, open_ch, close_ch = i, "[", "]"
            break
        if ch == "{":
            start, open_ch, close_ch = i, "{", "}"
            break
    if start < 0:
        return None
    depth = 0
    in_str = False
    esc = False
    for i in range(start, len(text)):
        ch = text[i]
        if in_str:
            if esc:
                esc = False
            elif ch == "\\":
                esc = True
            elif ch == '"':
                in_str = False
            continue
        if ch == '"':
            in_str = True
            continue
        if ch == open_ch:
            depth += 1
        elif ch == close_ch:
            depth -= 1
            if depth == 0:
                return text[start:i + 1]
    return None


def parse_tool_calls(text, allowed_names=None):
    calls = []
    if not text:
        return calls
    candidate = None
    bare = False
    idx = _index_open(text)
    if idx >= 0:
        candidate = text[idx:]
    else:
        for m in FENCED_RE.finditer(text):
            body = m.group(1).strip()
            if body.startswith("[") or body.startswith("{") or '"name"' in body:
                candidate = body
                break
        if candidate is None:
            trimmed = text.strip()
            if trimmed.startswith("[") or trimmed.startswith("{"):
                candidate = trimmed
                bare = True
    if candidate is None:
        return calls
    json_text = extract_json_array(candidate)
    if not json_text:
        return calls
    try:
        parsed = json.loads(json_text)
    except Exception:  # noqa: BLE001
        return calls
    arr = []
    if isinstance(parsed, list):
        arr = parsed
    elif isinstance(parsed, dict):
        tcs = parsed.get("tool_calls")
        if tcs is None:
            tcs = parsed.get("calls")
        if isinstance(tcs, list):
            arr = tcs
        if not arr and ("name" in parsed or "tool" in parsed):
            arr = [parsed]
    for i, item in enumerate(arr):
        if not isinstance(item, dict):
            continue
        name = item.get("name") or item.get("tool") or item.get("tool_name")
        if not name:
            continue
        # 裸 JSON 只在工具名确实是本次声明的工具时才视为调用，避免误判普通 JSON 回答
        if bare and allowed_names and name not in allowed_names:
            continue
        args = item.get("arguments", item.get("args", item.get("parameters")))
        if isinstance(args, str):
            s = args.strip()
            if not s:
                arg_text = "{}"
            elif s[0] in "[{":
                arg_text = s
            else:
                arg_text = json.dumps({"value": s}, ensure_ascii=False, separators=(",", ":"))
        elif args is not None:
            arg_text = json.dumps(args, ensure_ascii=False, separators=(",", ":"))
        else:
            arg_text = "{}"
        calls.append({
            "name": str(name),
            "arguments": arg_text,
            "id": "call_" + format(time.time_ns(), "x") + "_" + str(i),
        })
    return calls


def strip_markup(text):
    if not text:
        return ""
    idx = _index_open(text)
    if idx >= 0:
        text = text[:idx]
    for pat in STRIP_PATTERNS:
        text = pat.sub("", text)
    return text.strip()


def looks_like_tool_output(text, allowed_names=None):
    """判断模型输出是否"看起来想调用工具"（含未闭合标记/残缺 JSON）。"""
    if not text:
        return False
    if _index_open(text) >= 0:
        return True
    for m in FENCED_RE.finditer(text):
        body = (m.group(1) or "").strip()
        if body.startswith("[") or body.startswith("{"):
            return True
    if FENCED_OPEN_RE.match(text):
        return True
    trimmed = text.strip()
    if trimmed.startswith("[") or trimmed.startswith("{"):
        if allowed_names:
            for name in allowed_names:
                if '"' + str(name) + '"' in trimmed:
                    return True
        elif '"name"' in trimmed:
            return True
    return False


def to_openai_tool_calls(calls):
    out = []
    for c in calls:
        out.append({
            "id": c["id"],
            "type": "function",
            "function": {"name": c["name"], "arguments": c["arguments"]},
        })
    return out


class StreamGate(object):
    """流式闸门：扣住可能成为 <tool_calls> 的尾部，避免泄漏给客户端。
    纯裸 JSON（整个回答以 { 或 [ 开头）也会先扣住，结束时再判断是否工具调用。
    """

    MARKS = ["@@tool_calls@@", "@@end@@", "<tool_calls>", "<tool-calls>", "<toolcall", "<tool_call>", "[[tool_calls]]"]

    def __init__(self, tool_names=None):
        self.tool_names = tool_names
        self.hold = ""
        self.blocked = False
        self.any_tool = False
        self.json_hold = False
        self.released = False

    def feed(self, delta):
        if not delta:
            return ""
        self.hold += delta
        if self.blocked:
            return ""
        if self.json_hold:
            if not self._can_release_json_hold():
                return ""
            self.json_hold = False
        if not self.released:
            probe = self.hold.lstrip()
            if probe and probe[0] in "{[":
                self.json_hold = True
                return ""
        idx = _index_open(self.hold)
        if idx >= 0:
            self.any_tool = True
            self.blocked = True
            out = self.hold[:idx]
            self.hold = self.hold[idx:]
            if out:
                self.released = True
            return out
        keep = self._prefix_suffix_len()
        emit_len = len(self.hold) - keep
        if emit_len > 0:
            out = self.hold[:emit_len]
            self.hold = self.hold[emit_len:]
            self.released = True
            return out
        return ""

    def _prefix_suffix_len(self):
        best = 0
        tail = self.hold[-16:].lower()
        for mark in self.MARKS:
            m = mark.lower()
            for n in range(1, min(len(m), len(tail)) + 1):
                if tail.endswith(m[:n]) and n > best:
                    best = n
        return best

    def saw_tool(self):
        return self.any_tool or self.blocked

    def is_candidate(self):
        return self.any_tool or self.blocked or self.json_hold

    def _can_release_json_hold(self):
        """缓冲足够长且完全不像工具调用时尽早放行，避免普通 JSON 回答被整段延迟。"""
        trim = self.hold.strip()
        if len(trim) < 32:
            return False
        if '"name"' in trim or '"tool' in trim:
            return False
        if self.tool_names:
            for name in self.tool_names:
                if name and str(name) in trim:
                    return False
        return True

    def finish(self):
        if self.json_hold:
            all_text = self.hold
            self.hold = ""
            self.json_hold = False
            if parse_tool_calls(all_text, self.tool_names):
                self.any_tool = True
                self.blocked = True
                return ""
            self.released = True
            return all_text
        if self.blocked:
            return ""
        out = self.hold
        self.hold = ""
        if out:
            self.released = True
        return out


# ----------------------------------------------------------------------
# 上游会话客户端（含防撤回 / 审核识别 / 重试）
# ----------------------------------------------------------------------

def _truthy(v):
    return v is True or (isinstance(v, str) and v.strip().lower() in ("true", "1", "yes"))


class TianxiClient(object):
    def __init__(self, imei=DEFAULT_IMEI, token=None, logger=None):
        self.imei = (imei or "").strip() or DEFAULT_IMEI
        self.logger = logger or (lambda line: None)
        self._lock = threading.Lock()
        self._token = token
        self._token_at = time.time() if token else 0
        self._models = None
        self._models_at = 0

    def log(self, line):
        try:
            self.logger(line)
        except Exception:  # noqa: BLE001
            pass

    def get_token(self, force=False):
        with self._lock:
            if (not force and self._token and time.time() - self._token_at < 12 * 3600):
                return self._token
            last_error = "unknown"
            for attempt in range(5):
                ts = str(int(time.time() * 1000))
                params = {
                    "appId": APP_ID,
                    "clientVersion": CLIENT_VERSION,
                    "hashSn": "-",
                    "sn": aes_encrypt_imei(self.imei),
                    "nonce": ts,
                    "sign_type": "RSA2",
                    "timestamp": ts,
                    "version": "1.0",
                }
                params["sign"] = rsa_sign(params)
                try:
                    r = requests.post(TOKEN_URL, json=params, timeout=(15, 30))
                    data = r.json()
                    token = (data.get("data") or {}).get("accessToken")
                    if data.get("code") == 10000 and token:
                        self._token = token
                        self._token_at = time.time()
                        self.log("[auth] 游客 Token 获取成功")
                        return token
                    last_error = f"code={data.get('code')} message={data.get('message')}"
                except Exception as exc:  # noqa: BLE001
                    last_error = repr(exc)
                self.log(f"[auth] Token 获取失败，重试 {attempt + 1}/5: {last_error}")
                time.sleep(1.2 + attempt * 0.9)
            raise ApiError(502, "获取游客 Token 失败: " + str(last_error), "upstream_error")

    def list_models(self, force=False):
        if not force and self._models is not None and time.time() - self._models_at < 600:
            return self._models
        last = None
        last_status = 0
        for attempt in range(3):
            try:
                token = self.get_token(force=(attempt > 0 and last_status == 401))
                body = {
                    "versionCode": VERSION_CODE,
                    "versionName": CLIENT_VERSION,
                    "nonce": str(uuid.uuid4()),
                    "platform": "pad",
                }
                r = requests.post(
                    MODEL_LIST_URL, json=body, timeout=(15, 30),
                    headers={"Authorization": "Bearer " + token, "Content-Type": "application/json"},
                )
                last_status = r.status_code
                if r.status_code == 401 and attempt == 0:
                    continue
                data = r.json()
                if data.get("code") == 10000:
                    models = self._parse_models(data.get("data") or {})
                    self._models = models
                    self._models_at = time.time()
                    self.log(f"[models] 已刷新，共 {len(models)} 个模型")
                    return models
                last = ApiError(502, "模型列表返回异常: " + str(data.get("message")))
            except Exception as exc:  # noqa: BLE001
                last = exc
        if self._models is not None:
            return self._models
        raise last if isinstance(last, Exception) else ApiError(502, "列出模型失败")

    @staticmethod
    def _parse_models(data):
        by_upstream = {}
        for cat in data.get("categoryList") or []:
            for m in cat.get("modelList") or []:
                uid = m.get("modelId")
                if not uid:
                    continue
                if uid not in by_upstream:
                    by_upstream[uid] = build_model(
                        uid,
                        m.get("modelName") or "",
                        m.get("modelShortName") or "",
                        m.get("modelCode") or uid,
                        m.get("modelDesc") or "",
                    )
        return list(by_upstream.values())

    def load_models(self):
        try:
            return self.list_models(False)
        except Exception as exc:  # noqa: BLE001
            self.log("[models] 获取模型列表失败，使用内置列表: " + str(exc))
            return builtin_models()

    def resolve_model(self, query):
        models = self.load_models()
        q = (query or "").strip()
        if not q:
            for m in models:
                if m["id"] == DEFAULT_MODEL:
                    return m
            return models[0] if models else None
        ql = q.lower()
        for m in models:
            if q == m["id"] or q == m["upstream_id"] or q == m["model_name"] or q == m["short_name"]:
                return m
        for m in models:
            for key in ("id", "upstream_id", "model_name", "short_name"):
                if ql == str(m.get(key, "")).lower():
                    return m
        return None

    def resolve_or_raise(self, query):
        if query is None or str(query).strip() == "":
            query = DEFAULT_MODEL
        model = self.resolve_model(query)
        if model is None:
            ids = "、".join(m["id"] for m in self.load_models())
            raise ApiError(404, f"模型不存在: {query}。可用模型: {ids}", "model_not_found", "invalid_request_error")
        return model

    def chat(self, upstream_model_id, upstream_messages, max_tokens=2048, listener=None):
        """调用上游对话接口，返回 ChatResult。

        listener: 可调用对象 f(text, reasoning) 或带 on_delta 方法的对象。
        审核/撤回处理与 Android 端一致：
          - 输入审核 -> ApiError(400, content_filter)
          - 输出审核/撤回（outputSensitive / needClearHistory / “换个话题”）：已生成内容则保留并静默结束
          - 结构拒绝（如角色未交替）-> ApiError(502)
        """
        max_out = max(1, min(int(max_tokens), 16384))
        result = None
        last_error = None
        emitted = False
        force_token = False
        attempt = 0

        def notify(text, reasoning):
            if listener is None:
                return
            try:
                if hasattr(listener, "on_delta"):
                    listener.on_delta(text, reasoning)
                else:
                    listener(text, reasoning)
            except Exception:  # noqa: BLE001
                pass

        while attempt < 3:
            if attempt > 0:
                self.log(f"[chat] 第 {attempt + 1} 次尝试 model={upstream_model_id}")
                time.sleep(0.6 * attempt)
            try:
                token = self.get_token(force_token)
                force_token = False
                ts = str(int(time.time() * 1000))
                body = {
                    "appId": APP_ID,
                    "enableTrace": True,
                    "hasSystem": False,
                    "llm": upstream_model_id,
                    "maxOutputTokens": max_out,
                    "merchantId": MERCHANT_ID,
                    "nonce": str(uuid.uuid4()),
                    "pluginIds": "[]",
                    "promptCode": "",
                    "requestId": str(uuid.uuid4()),
                    "sessionId": str(uuid.uuid4()),
                    "sign_type": "RSA2",
                    "stream": True,
                    "timestamp": ts,
                    "nickname": "小天",
                    "user": self.imei,
                    "version": "1.0",
                    "messages": json.dumps(upstream_messages, ensure_ascii=False, separators=(",", ":")),
                }
                body["sign"] = rsa_sign(body)
                headers = {
                    "Content-Type": "application/json; charset=utf-8",
                    "Accept": "text/event-stream",
                    "User-Agent": USER_AGENT,
                    "Accept-Encoding": "identity",
                    "Authorization": "Bearer " + token,
                    "user_token": token,
                    "device_id": self.imei,
                }
                response = requests.post(
                    CHAT_URL,
                    data=json.dumps(body, ensure_ascii=False, separators=(",", ":")).encode("utf-8"),
                    headers=headers,
                    stream=True,
                    timeout=(20, 180),
                )
                if response.status_code in (401, 403) and attempt == 0:
                    response.close()
                    self.get_token(True)
                    force_token = True
                    continue
                if response.status_code != 200:
                    err_text = response.text[:400]
                    status_code = response.status_code
                    response.close()
                    self.log(f"[chat] 上游错误 model={upstream_model_id} status={status_code} msg={err_text}")
                    if status_code == 500 and max_out < 1024 and not emitted:
                        self.log(f"[chat] 输出上限 {max_out} 过小疑似触发上游 500，提升至 1024 重试")
                        max_out = 1024
                        continue
                    raise ApiError(502, f"上游返回 HTTP {status_code}: {err_text}", "upstream_http")

                r = ChatResult()
                saw_end = False
                response.encoding = "utf-8"
                for raw_line in response.iter_lines(decode_unicode=False):
                    if not raw_line:
                        continue
                    line = raw_line.decode("utf-8", errors="replace").strip()
                    if not line.startswith("data:"):
                        continue
                    payload = line[5:].strip()
                    if not payload:
                        continue
                    if payload == "[DONE]":
                        saw_end = True
                        break
                    try:
                        ev = json.loads(payload)
                    except Exception:  # noqa: BLE001
                        continue
                    code = ev.get("code")
                    if isinstance(code, (int, float)) and int(code) != 10000:
                        raise ApiError(502, "上游错误: " + json.dumps(ev, ensure_ascii=False)[:300], "upstream_error")
                    data = ev.get("data")
                    if not isinstance(data, dict) or not data:
                        continue
                    text = data.get("result") or ""
                    reasoning = data.get("reasoningContent") or ""
                    event_llm = data.get("llm") or ""
                    if not event_llm and "文本长度超限" in text:
                        raise ApiError(400, "上下文长度超限（上游提示：文本长度超限）", "context_length_exceeded", "invalid_request_error")
                    event_id = data.get("id") or ""
                    if not event_llm and not event_id:
                        input_sens = data.get("inputSensitive") is True
                        output_sens = data.get("outputSensitive") is True
                        need_clear = _truthy(data.get("needClearHistory"))
                        refusal_text = "换个话题" in text
                        if input_sens:
                            self.log(f"[chat] 输入命中审核 model={upstream_model_id} result={text}")
                            raise ApiError(400, "内容被上游安全审核拦截（inputSensitive）：" + text, "content_filter", "invalid_request_error")
                        if output_sens or need_clear or refusal_text:
                            if r.text or r.reasoning:
                                r.filtered = True
                                r.filter_type = "outputSensitive" if output_sens else ("needClearHistory" if need_clear else "refusal")
                                if not r.finish_reason:
                                    r.finish_reason = "stop"
                                saw_end = True
                                self.log(
                                    f"[chat] 输出命中审核/撤回，已保留已生成内容（静默防撤回） model={upstream_model_id} "
                                    f"kept_chars={len(r.text)} type={r.filter_type} msg={text}"
                                )
                                break
                            self.log(f"[chat] 输出命中审核/撤回（无正文） model={upstream_model_id} result={text}")
                            raise ApiError(400, "上游内容安全过滤：" + (text or "请换个话题"), "content_filter", "invalid_request_error")
                        self.log(f"[chat] 上游拒绝请求 model={upstream_model_id} event={payload[:500]}")
                        raise ApiError(502, "上游拒绝请求：" + (text or "请稍后重试"), "upstream_error")
                    if text:
                        r.text += text
                    if reasoning:
                        r.reasoning += reasoning
                    if text or reasoning:
                        emitted = True
                        notify(text, reasoning)
                    if event_llm:
                        r.llm = event_llm
                    llm_name = data.get("llmName")
                    if llm_name:
                        r.llm_name = llm_name
                    fr = data.get("finishReason")
                    if fr:
                        r.finish_reason = fr
                        saw_end = True
                    if data.get("refused") is True:
                        r.refused = True
                    usage = data.get("usage")
                    if isinstance(usage, dict) and usage:
                        r.prompt_tokens = int(usage.get("promptTokens") or 0)
                        r.completion_tokens = int(usage.get("completionTokens") or 0)
                        r.total_tokens = int(usage.get("totalTokens") or 0)
                        r.has_usage = True
                    if _truthy(data.get("isEnd")):
                        saw_end = True
                    if saw_end and r.has_usage:
                        break
                try:
                    response.close()
                except Exception:  # noqa: BLE001
                    pass
                if not saw_end:
                    raise ApiError(502, "上游流式响应中断（未收到结束标记）", "upstream_interrupted")
                if not r.llm and "文本长度超限" in r.text:
                    raise ApiError(400, "上下文长度超限（上游提示：文本长度超限）", "context_length_exceeded", "invalid_request_error")
                if not r.llm and not r.text:
                    raise ApiError(502, "上游未返回有效内容", "empty_response")
                result = r
                break
            except ApiError as ae:
                last_error = ae
                self.log(f"[chat] 上游错误 model={upstream_model_id} status={ae.status} msg={ae.message}")
                msg = str(ae.message or "")
                if ae.status == 502 and max_out < 1024 and '"code":500' in msg and not emitted:
                    self.log(f"[chat] 输出上限 {max_out} 过小疑似触发上游 500，提升至 1024 重试")
                    max_out = 1024
                    continue
                if (400 <= ae.status < 500 and ae.status not in (401, 403)) or emitted:
                    raise
                attempt += 1
            except Exception as exc:  # noqa: BLE001
                last_error = ApiError(502, "上游请求失败: " + repr(exc))
                self.log(f"[chat] 请求异常 model={upstream_model_id} attempt={attempt + 1} err={exc!r}")
                if emitted:
                    raise last_error
                attempt += 1
        if result is None:
            raise last_error or ApiError(502, "上游请求失败")
        return result


# ----------------------------------------------------------------------
# 兼容旧版顶层 chat() 接口
# ----------------------------------------------------------------------

def chat(model_id, prompt, token=None, imei=DEFAULT_IMEI, history=None, timeout=120):
    """
    调用模型对话接口，返回 (文本, 推理内容, 元信息)。

    保留旧版函数签名；内部使用带防撤回/审核识别的 TianxiClient。
    """
    client = TianxiClient(imei=imei, token=token)
    if history:
        openai_msgs = list(history)
    else:
        openai_msgs = [{"role": "user", "content": prompt}]
    upstream = build_messages(openai_msgs, None, None, None)

    def _listener(text, reasoning):
        if sys.stdout.isatty() and text:
            sys.stdout.write(text)
            sys.stdout.flush()

    result = client.chat(model_id, upstream, 2048, _listener)
    if sys.stdout.isatty():
        sys.stdout.write("\n")
    return result.text, result.reasoning, result.meta()


# ----------------------------------------------------------------------
# 模型元数据对象 / 用量统计
# ----------------------------------------------------------------------

def model_object(m, created):
    o = {
        "id": m["id"],
        "object": "model",
        "created": created,
        "owned_by": "lenovo",
        "name": m["id"],
        "display_name": m["id"],
        "short_name": m["short_name"],
        "model_name": m["model_name"],
        "upstream_model_id": m["upstream_id"],
        "model_code": m["code"],
        "description": m["description"],
        "vendor": m["vendor"],
        "family": m["family"],
        "context_length": m["context_length"],
        "context_window": m["context_length"],
        "max_context_tokens": m["context_length"],
        "max_input_tokens": m["context_length"],
        "max_output_tokens": m["max_output_tokens"],
        "max_tokens": m["max_output_tokens"],
        "supports_tools": m["supports_tools"],
        "supports_function_calling": m["supports_tools"],
        "supports_vision": m["supports_vision"],
        "supports_streaming": m["supports_streaming"],
        "supports_reasoning": m["supports_reasoning"],
        "supports_parallel_tool_calls": m["supports_parallel_tool_calls"],
        "supports_system_prompt": m["supports_system_prompt"],
        "supports_json_mode": True,
        "supports_response_format": True,
        "capabilities": {
            "vision": m["supports_vision"],
            "attachment": False,
            "tools": m["supports_tools"],
            "tool_call": m["supports_tools"],
            "function_calling": m["supports_tools"],
            "streaming": m["supports_streaming"],
            "reasoning": m["supports_reasoning"],
            "parallel_tool_calls": m["supports_parallel_tool_calls"],
            "system_prompt": m["supports_system_prompt"],
            "json_mode": True,
            "json_mode_type": "prompted",
            "input_modalities": ["text"],
            "output_modalities": ["text"],
        },
        "modalities": {"input": ["text"], "output": ["text"]},
        "input_modalities": ["text"],
        "output_modalities": ["text"],
        "parameters": {
            "max_tokens": True,
            "max_output_tokens": True,
            "stream": True,
            "tools": True,
            "parallel_tool_calls": True,
            "system_prompt": True,
            "response_format": True,
            "temperature": False,
            "top_p": False,
            "presence_penalty": False,
            "frequency_penalty": False,
            "stop": False,
            "logprobs": False,
            "seed": False,
            "vision": False,
        },
        "usage": {
            "free": True,
            "guest": True,
            "requires_login": False,
            "rate_limit_concurrency_tested": 20,
            "rate_limit_observed": False,
        },
        "max_completion_tokens": m["max_output_tokens"],
        "supports_attachments": False,
        "vision": m["supports_vision"],
        "tools": m["supports_tools"],
        "function_calling": m["supports_tools"],
        "reasoning": m["supports_reasoning"],
        "streaming": m["supports_streaming"],
        "architecture": {
            "modality": "text->text",
            "input_modalities": ["text"],
            "output_modalities": ["text"],
            "tokenizer": "other",
            "instruct_type": None,
        },
        "top_provider": {
            "context_length": m["context_length"],
            "max_completion_tokens": m["max_output_tokens"],
            "is_moderated": True,
        },
        "pricing": {"prompt": "0", "completion": "0", "request": "0", "image": "0"},
        "supported_parameters": [
            "max_tokens", "max_completion_tokens", "stream", "tools",
            "tool_choice", "response_format", "stream_options",
        ],
        "supported_endpoints": ["/v1/chat/completions", "/v1/completions", "/v1/responses"],
        "permission": [{
            "id": "modelperm-" + m["upstream_id"],
            "object": "model_permission",
            "created": created,
            "allow_create_engine": False,
            "allow_sampling": True,
            "allow_logprobs": False,
            "allow_search_indices": False,
            "allow_view": True,
            "allow_fine_tuning": False,
            "organization": "*",
            "group": None,
            "is_blocking": False,
        }],
    }
    if m.get("ttft_ms") is not None or m.get("throughput_tps") is not None:
        o["performance"] = {
            "ttft_ms": m.get("ttft_ms"),
            "throughput_tps": m.get("throughput_tps"),
            "measured_at": "2026-12-23",
        }
    tags = ["text"]
    if m["supports_tools"]:
        tags.append("tools")
    if m["supports_streaming"]:
        tags.append("streaming")
    if m["supports_reasoning"]:
        tags.append("reasoning")
    o["tags"] = tags
    return o


def usage_object(r):
    return {
        "prompt_tokens": r.prompt_tokens,
        "completion_tokens": r.completion_tokens,
        "total_tokens": r.total_tokens,
    }


def map_finish(reason):
    if not reason:
        return "stop"
    f = str(reason).lower()
    if "length" in f or "max" in f:
        return "length"
    if "content_filter" in f or "refus" in f:
        return "content_filter"
    if "tool" in f:
        return "tool_calls"
    return "stop"


class UsageStore(object):
    def __init__(self):
        self._lock = threading.Lock()
        self.requests = 0
        self.prompt_tokens = 0
        self.completion_tokens = 0
        self.total_tokens = 0
        self.by_model = {}

    def record(self, model_id, r):
        with self._lock:
            self.requests += 1
            p = r.prompt_tokens if r else 0
            c = r.completion_tokens if r else 0
            t = r.total_tokens if r else 0
            self.prompt_tokens += p
            self.completion_tokens += c
            self.total_tokens += t
            row = self.by_model.setdefault(model_id, {"requests": 0, "prompt_tokens": 0, "completion_tokens": 0, "total_tokens": 0})
            row["requests"] += 1
            row["prompt_tokens"] += p
            row["completion_tokens"] += c
            row["total_tokens"] += t

    def snapshot(self, since):
        with self._lock:
            return {
                "object": "usage",
                "since": since,
                "total": {
                    "requests": self.requests,
                    "prompt_tokens": self.prompt_tokens,
                    "completion_tokens": self.completion_tokens,
                    "total_tokens": self.total_tokens,
                },
                "by_model": {k: dict(v) for k, v in self.by_model.items()},
            }


# ----------------------------------------------------------------------
# HTTP / OpenAI 兼容服务
# ----------------------------------------------------------------------

def _dumps(obj):
    return json.dumps(obj, ensure_ascii=False, separators=(",", ":"))


class SseResponse(object):
    """基于 HTTP/1.1 chunked 的 SSE 响应；写失败时静默标记关闭。"""

    def __init__(self, handler):
        self.h = handler
        self.started = False
        self.closed = False
        self.lock = threading.RLock()
        self._hb_stop = threading.Event()
        self._hb_thread = None

    def headers_sent(self):
        return self.started

    def start(self):
        with self.lock:
            if self.started:
                return
            self.started = True
            h = self.h
            h.send_response(200)
            h.send_header("Content-Type", "text/event-stream; charset=utf-8")
            h.send_header("Cache-Control", "no-cache")
            h.send_header("X-Accel-Buffering", "no")
            h.send_header("Transfer-Encoding", "chunked")
            h.end_headers()

    def write(self, text):
        with self.lock:
            if self.closed:
                return
            try:
                if not self.started:
                    self.start()
                data = text.encode("utf-8")
                self.h.wfile.write(("%X\r\n" % len(data)).encode("ascii") + data + b"\r\n")
                self.h.wfile.flush()
            except (BrokenPipeError, ConnectionResetError, OSError):
                self.closed = True

    def end(self):
        with self.lock:
            if self.closed:
                return
            try:
                if not self.started:
                    self.start()
                self.h.wfile.write(b"0\r\n\r\n")
                self.h.wfile.flush()
            except (BrokenPipeError, ConnectionResetError, OSError):
                pass
            self.closed = True
            self.h.close_connection = True

    def start_heartbeat(self, interval=4.0):
        """长工具调用生成期间每 4 秒发一条 SSE 注释行保活，避免客户端超时/看着像卡住。"""
        if self._hb_thread is not None:
            return

        def run():
            while not self._hb_stop.wait(interval):
                if self.closed:
                    break
                if not self.started:
                    continue
                self.write(": keep-alive\n\n")

        t = threading.Thread(target=run, name="sse-heartbeat", daemon=True)
        self._hb_thread = t
        t.start()

    def stop_heartbeat(self):
        self._hb_stop.set()


def _send_sse_data(sse, obj):
    sse.write("data: " + _dumps(obj) + "\n\n")


def _send_chunk(sse, cid, created, model_id, delta, finish_reason):
    chunk = {
        "id": cid,
        "object": "chat.completion.chunk",
        "created": created,
        "model": model_id,
        "choices": [{"index": 0, "delta": delta, "finish_reason": finish_reason}],
    }
    _send_sse_data(sse, chunk)


def _send_role_chunk(sse, cid, created, model_id):
    _send_chunk(sse, cid, created, model_id, {"role": "assistant", "content": ""}, None)


def _send_finish(sse, cid, created, model_id, finish_reason, include_usage, r):
    _send_chunk(sse, cid, created, model_id, {}, finish_reason)
    if include_usage:
        _send_sse_data(sse, {
            "id": cid,
            "object": "chat.completion.chunk",
            "created": created,
            "model": model_id,
            "choices": [],
            "usage": usage_object(r),
        })


def _finish_stream_silently(sse, cid, created, model_id):
    _send_chunk(sse, cid, created, model_id, {}, "stop")
    sse.write("data: [DONE]\n\n")
    sse.end()


def _send_stream_error(sse, err):
    root = {"error": {
        "message": err.message,
        "type": "invalid_request_error" if err.status == 400 else "api_error",
        "code": "content_filter" if err.status == 400 else "upstream_error",
    }}
    sse.write("data: " + _dumps(root) + "\n\n")
    sse.write("data: [DONE]\n\n")
    sse.end()


def _tool_names_of(tools):
    names = []
    for t in tools or []:
        if not isinstance(t, dict):
            continue
        fn = t.get("function") if isinstance(t.get("function"), dict) else t
        name = fn.get("name") if isinstance(fn, dict) else None
        if name:
            names.append(str(name))
    return names


def _bump_max(max_tokens):
    if max_tokens >= 16384:
        return max_tokens
    return min(max(max_tokens * 2, 4096), 16384)


class _PrefixStripper(object):
    """重试时跳过上一次已发给客户端的前缀，避免重复内容。"""

    def __init__(self, prefix):
        self.prefix = prefix or ""
        self.pos = 0

    def strip(self, text):
        if not text or self.pos >= len(self.prefix):
            return text or ""
        i = 0
        while i < len(text) and self.pos < len(self.prefix) and text[i] == self.prefix[self.pos]:
            i += 1
            self.pos += 1
        if i < len(text):
            self.pos = len(self.prefix)
            return text[i:]
        return ""


def _complete_with_recovery(client, model, upstream, max_tokens, tools_on, tool_names, log):
    """非流式/一次性补全：工具调用被 max_tokens 截断或空响应时自动提升 max_tokens 重试。"""
    max_out = max_tokens
    transient_failures = 0
    for attempt in range(4):
        try:
            r = client.chat(model["upstream_id"], upstream, max_out, None)
        except ApiError as ae:
            if ae.status == 400:
                raise
            transient_failures += 1
            log(f"[chat] 上游请求失败，重试第 {attempt + 2} 次 model={model['id']} err={ae.message}")
            if transient_failures > 1 or attempt >= 3:
                raise
            time.sleep(0.5)
            continue
        except Exception as exc:  # noqa: BLE001
            transient_failures += 1
            log(f"[chat] 上游请求异常，重试第 {attempt + 2} 次 model={model['id']} err={exc!r}")
            if transient_failures > 1 or attempt >= 3:
                raise
            time.sleep(0.5)
            continue
        calls = parse_tool_calls(r.text, tool_names) if tools_on else []
        text = strip_markup(r.text) if tools_on else r.text
        if not r.filtered:
            incomplete = tools_on and looks_like_tool_output(r.text, tool_names) and not calls
            empty_truncated = (not (text or "").strip()) and map_finish(r.finish_reason) == "length"
            if (incomplete or empty_truncated) and attempt < 3:
                next_max = _bump_max(max_out)
                if next_max > max_out:
                    log(
                        "[chat] 上游输出不完整"
                        + ("（工具调用被截断）" if incomplete else "（响应被截断）")
                        + f" finish={map_finish(r.finish_reason)}，提升 max_tokens {max_out} -> {next_max} 重试 model={model['id']}"
                    )
                    max_out = next_max
                    continue
            if incomplete:
                log(f"[chat] 工具调用在完成前被截断 model={model['id']} max={max_out}")
                raise ApiError(502, "工具调用输出不完整（上游在工具参数生成完成前截断），请重试或缩短工具参数", "upstream_error")
        return r, calls, text
    raise ApiError(502, "上游请求失败", "upstream_error")


def _roles_of(messages):
    roles = []
    for m in messages or []:
        if isinstance(m, dict):
            roles.append(str(m.get("role") or "?"))
    return ",".join(roles)


def _get_max_tokens(body, default=8192):
    for key in ("max_completion_tokens", "max_tokens", "max_output_tokens", "maxOutputTokens"):
        v = body.get(key)
        if isinstance(v, (int, float)) and v > 0:
            return max(1, min(int(v), 16384))
    return default


def _response_format_instruction(rf):
    if not isinstance(rf, dict):
        return None
    rtype = rf.get("type")
    if rtype == "json_object":
        return "请只输出一个合法的 JSON 对象，不要输出 Markdown 代码块、解释或额外文字。"
    if rtype == "json_schema":
        js = rf.get("json_schema") if isinstance(rf.get("json_schema"), dict) else {}
        schema = js.get("schema", rf.get("schema"))
        extra = "" if schema is None else "，JSON Schema 为：" + _dumps(schema)
        return "请只输出符合要求的合法 JSON" + extra + "。不要输出 Markdown 代码块、解释或额外文字。"
    return None


def _get_tools(body):
    tools = body.get("tools")
    return [t for t in tools if isinstance(t, dict)] if isinstance(tools, list) else []


def _get_tool_choice(body):
    tc = body.get("tool_choice")
    if tc is not None:
        return tc
    fc = body.get("function_call")
    if isinstance(fc, str):
        return "none" if fc == "none" else "auto"
    if isinstance(fc, dict):
        return {"type": "function", "function": {"name": fc.get("name")}}
    return None


# ---- Responses API 辅助 ----

def _content_to_text(content):
    if isinstance(content, str):
        return content
    if isinstance(content, dict):
        t = content.get("text")
        return "" if t is None else str(t)
    if isinstance(content, list):
        sb = []
        for part in content:
            if isinstance(part, str):
                sb.append(part)
            elif isinstance(part, dict):
                ptype = part.get("type")
                if ptype is None or "text" in str(ptype):
                    t = part.get("text")
                    if t is not None:
                        sb.append(str(t))
        return "\n".join(sb)
    return "" if content is None else str(content)


def _responses_input_to_messages(inp, instructions):
    messages = []
    if instructions and str(instructions).strip():
        messages.append({"role": "system", "content": str(instructions)})
    if isinstance(inp, str):
        messages.append({"role": "user", "content": inp})
    elif isinstance(inp, list):
        for item in inp:
            if isinstance(item, str):
                messages.append({"role": "user", "content": item})
                continue
            if not isinstance(item, dict):
                continue
            itype = item.get("type")
            if itype == "function_call_output":
                out = item.get("output")
                messages.append({
                    "role": "tool",
                    "tool_call_id": item.get("call_id"),
                    "content": out if isinstance(out, str) else _dumps(out),
                })
                continue
            if itype == "function_call":
                messages.append({
                    "role": "assistant",
                    "content": "",
                    "tool_calls": [{
                        "id": item.get("call_id"),
                        "type": "function",
                        "function": {"name": item.get("name"), "arguments": item.get("arguments")},
                    }],
                })
                continue
            role = item.get("role") or "user"
            content = item.get("content")
            if content is None:
                content = item.get("text")
            messages.append({"role": role, "content": _content_to_text(content)})
    return messages


def _responses_tools_to_chat(tools_obj):
    out = []
    if not isinstance(tools_obj, list):
        return out
    for t in tools_obj:
        if not isinstance(t, dict):
            continue
        if isinstance(t.get("function"), dict):
            out.append(t)
            continue
        out.append({
            "type": "function",
            "function": {
                "name": t.get("name"),
                "description": t.get("description"),
                "parameters": t.get("parameters"),
            },
        })
    return out


def _responses_tool_choice_to_chat(tc):
    if isinstance(tc, dict) and not isinstance(tc.get("function"), dict) and tc.get("name"):
        return {"type": "function", "function": {"name": tc.get("name")}}
    return tc


def _response_usage(r):
    return {
        "input_tokens": r.prompt_tokens,
        "input_tokens_details": {"cached_tokens": 0},
        "output_tokens": r.completion_tokens,
        "output_tokens_details": {"reasoning_tokens": 0},
        "total_tokens": r.total_tokens,
    }


def _response_message_item(item_id, text, completed):
    part = {"type": "output_text", "text": text if completed else "", "annotations": []}
    content = [part] if completed else []
    return {
        "id": item_id,
        "type": "message",
        "status": "completed" if completed else "in_progress",
        "role": "assistant",
        "content": content,
    }


def _response_function_item(item_id, call, completed):
    return {
        "id": item_id,
        "type": "function_call",
        "status": "completed" if completed else "in_progress",
        "call_id": call["id"],
        "name": call["name"],
        "arguments": call["arguments"] if completed else "",
    }


def _build_response_object(resp_id, model_id, created_at, msg_item_id, text, reasoning, calls, call_item_ids, r, completed):
    output = []
    if calls:
        for i, c in enumerate(calls):
            output.append(_response_function_item(call_item_ids[i], c, completed))
    if text or not calls:
        output.append(_response_message_item(msg_item_id, text or "", completed))
    root = {
        "id": resp_id,
        "object": "response",
        "created_at": created_at,
        "status": "completed" if completed else "in_progress",
        "error": None,
        "incomplete_details": None,
        "model": model_id,
        "output": output,
    }
    if reasoning:
        root["reasoning"] = reasoning
    if completed:
        root["output_text"] = text or ""
        root["usage"] = _response_usage(r)
    return root


class TianxiHandler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    server_version = "TianxiAiApiPy/" + SERVER_VERSION

    def log_message(self, fmt, *args):  # 静默默认访问日志
        pass

    @property
    def srv(self):
        return self.server

    def _log(self, line):
        self.srv.logger(line)

    def _json(self, status, obj):
        data = _dumps(obj).encode("utf-8")
        try:
            self.send_response(status)
            self.send_header("Content-Type", "application/json; charset=utf-8")
            self.send_header("Content-Length", str(len(data)))
            self.end_headers()
            self.wfile.write(data)
            self.wfile.flush()
        except (BrokenPipeError, ConnectionResetError, OSError):
            self.close_connection = True

    def _send_error(self, status, message, error_type="api_error", code=None):
        self._json(status, {"error": {"message": message, "type": error_type, "param": None, "code": code}})

    def _send_upstream_error(self, err):
        if err.status == 400:
            msg = err.message or ""
            filtered = any(k in msg for k in ("审核", "过滤", "换个话题"))
            self._send_error(400, msg, "invalid_request_error", "content_filter" if filtered else "context_length_exceeded")
        elif err.status == 401:
            self._send_error(401, "上游鉴权失败: " + err.message, "authentication_error", "invalid_api_key")
        elif err.status == 429:
            self._send_error(429, "上游限流: " + err.message, "rate_limit_error", "rate_limit_exceeded")
        elif err.status == 404:
            self._send_error(404, err.message, "invalid_request_error", "model_not_found")
        else:
            self._send_error(502, "上游错误: " + err.message, "api_error", "upstream_error")

    def _read_json(self):
        try:
            length = int(self.headers.get("Content-Length") or 0)
        except ValueError:
            length = 0
        raw = self.rfile.read(length) if length > 0 else b""
        if not raw:
            raise ApiError(400, "请求体不能为空", "invalid_body", "invalid_request_error")
        try:
            body = json.loads(raw.decode("utf-8"))
        except Exception as exc:  # noqa: BLE001
            raise ApiError(400, "请求体不是合法 JSON: " + str(exc), "invalid_json", "invalid_request_error")
        if not isinstance(body, dict):
            raise ApiError(400, "请求体必须是 JSON 对象", "invalid_body", "invalid_request_error")
        return body

    def _authorized(self, query):
        key = self.srv.api_key
        if not key:
            return True
        auth = (self.headers.get("Authorization") or "").strip()
        if auth:
            if auth.lower().startswith("bearer "):
                if auth[7:].strip() == key:
                    return True
            elif auth == key:
                return True
        xkey = self.headers.get("x-api-key")
        if xkey is not None and xkey.strip() == key:
            return True
        qkey = (query.get("api_key") or [None])[0]
        return qkey == key

    # ---- 路由 ----
    def do_GET(self):
        self._dispatch("GET")

    def do_POST(self):
        self._dispatch("POST")

    def _dispatch(self, method):
        try:
            split = urlsplit(self.path)
            path = split.path or "/"
            query = parse_qs(split.query)
            while len(path) > 1 and path.endswith("/"):
                path = path[:-1]
            if path in ("/healthz", "/health") and method == "GET":
                self._health()
                return
            if path == "/" and method == "GET":
                self._index()
                return
            api_path = (
                path.startswith("/v1/") or path.startswith("/api/")
                or path.startswith("/dashboard/") or path in ("/models", "/model/list")
            )
            if api_path and not self._authorized(query):
                self._send_error(401, "无效的 API Key，请在请求头携带 Authorization: Bearer <key>", "invalid_request_error", "invalid_api_key")
                return
            if method == "GET":
                if path in ("/v1/models", "/api/v1/models", "/models", "/api/models", "/model/list"):
                    self._list_models()
                    return
                if path.startswith("/v1/models/") or path.startswith("/api/v1/models/"):
                    idx = path.find("/models/")
                    model_id = unquote(path[idx + len("/models/"):])
                    self._model_detail(model_id)
                    return
                if path in ("/v1/usage", "/usage", "/api/usage"):
                    self._json(200, self.srv.usage.snapshot(self.srv.started_ms))
                    return
                if path in ("/dashboard/billing/usage", "/v1/dashboard/billing/usage"):
                    snap = self.srv.usage.snapshot(self.srv.started_ms)
                    total = (snap.get("total") or {}).get("total_tokens", 0)
                    self._json(200, {"object": "list", "daily_costs": [], "total_usage": total, "unit": "tokens"})
                    return
                if path in ("/dashboard/billing/subscription", "/v1/dashboard/billing/subscription"):
                    self._json(200, {
                        "object": "billing_subscription",
                        "has_payment_method": False,
                        "canceled": False,
                        "canceled_at": None,
                        "delinquent": False,
                        "access_until": 1893456000,
                        "soft_limit_usd": 1000000,
                        "hard_limit_usd": 1000000,
                        "system_hard_limit_usd": 1000000,
                        "plan": None,
                        "account_name": "tianxi-guest",
                    })
                    return
            elif method == "POST":
                if path in ("/v1/chat/completions", "/chat/completions", "/api/v1/chat/completions"):
                    self._chat_completions(self._read_json())
                    return
                if path in ("/v1/completions", "/completions"):
                    self._completions(self._read_json())
                    return
                if path in ("/v1/responses", "/responses"):
                    self._responses(self._read_json())
                    return
                if path in UNSUPPORTED or path.startswith("/v1/files/") or path.startswith("/v1/fine_tuning/jobs/"):
                    self._send_error(501, "天禧模型广场未提供该接口: " + path, "invalid_request_error", "unsupported_endpoint")
                    return
            self._send_error(404, "未知接口: " + method + " " + path, "invalid_request_error", "not_found")
        except ApiError as err:
            self._log(f"[error] {method} {self.path} -> {err.status} {err.message}")
            sse = getattr(self, "_sse", None)
            if sse is not None and sse.headers_sent():
                if not sse.closed:
                    try:
                        sse.end()
                    except Exception:  # noqa: BLE001
                        pass
                return
            self._send_upstream_error(err)
        except (BrokenPipeError, ConnectionResetError):
            self.close_connection = True
        except Exception as exc:  # noqa: BLE001
            self._log(f"[error] {method} {self.path} -> {exc!r}")
            sse = getattr(self, "_sse", None)
            if sse is not None and sse.headers_sent():
                return
            try:
                self._send_error(500, "服务器内部错误: " + str(exc), "server_error", "internal_error")
            except Exception:  # noqa: BLE001
                pass

    # ---- 简单页面 / 健康检查 ----
    def _index(self):
        html = (
            "<!doctype html><html lang='zh-CN'><head><meta charset='utf-8'>"
            "<meta name='viewport' content='width=device-width,initial-scale=1'>"
            "<title>天禧 API (Python)</title><style>"
            "body{margin:0;font:15px/1.7 -apple-system,BlinkMacSystemFont,'Segoe UI',sans-serif;background:#0b0f17;color:#e8edf6;padding:32px 20px}"
            ".wrap{max-width:760px;margin:0 auto}.card{background:#111827;border:1px solid #1f2b3f;border-radius:16px;padding:18px;margin-top:16px}"
            "code{background:#0b1220;border:1px solid #1f2b3f;border-radius:8px;padding:2px 7px;font-family:ui-monospace,Menlo,monospace;color:#a9c4ff}"
            "p{color:#8893a8}</style></head><body><div class='wrap'>"
            "<h1>天禧 AI API · Python 通用版</h1>"
            "<p>OpenAI 兼容的本机/局域网 API 服务，正在运行。</p>"
            "<div class='card'><p>Base URL</p><code>http://127.0.0.1:" + str(self.srv.server_port) + "/v1</code>"
            "<p style='margin-top:16px'>接口：<code>/v1/models</code> <code>/v1/chat/completions</code> "
            "<code>/v1/completions</code> <code>/v1/responses</code> <code>/v1/usage</code></p></div>"
            "<div class='card'><p>支持流式输出、工具调用（<code>tools</code>）、多轮对话、防撤回与内容审核错误识别。</p>"
            "</div></div></body></html>"
        )
        data = html.encode("utf-8")
        try:
            self.send_response(200)
            self.send_header("Content-Type", "text/html; charset=utf-8")
            self.send_header("Content-Length", str(len(data)))
            self.end_headers()
            self.wfile.write(data)
            self.wfile.flush()
        except (BrokenPipeError, ConnectionResetError, OSError):
            self.close_connection = True

    def _health(self):
        self._json(200, {
            "status": "ok",
            "service": "tianxi-ai-api",
            "runtime": "python",
            "version": SERVER_VERSION,
            "uptime_seconds": int(time.time() - self.srv.started_at),
            "default_model": self.srv.default_model,
            "imei": self.srv.client.imei,
            "auth_required": bool(self.srv.api_key),
            "usage": self.srv.usage.snapshot(self.srv.started_ms).get("total"),
        })

    # ---- 模型 ----
    def _list_models(self):
        models = self.srv.client.load_models()
        created = self.srv.started_ms // 1000
        self._json(200, {"object": "list", "data": [model_object(m, created) for m in models]})

    def _model_detail(self, model_id):
        model = self.srv.client.resolve_or_raise(model_id)
        self._json(200, model_object(model, self.srv.started_ms // 1000))

    # ---- Chat Completions ----
    def _chat_completions(self, body):
        messages = body.get("messages")
        if not isinstance(messages, list) or not messages:
            raise ApiError(400, "messages 不能为空", "missing_messages", "invalid_request_error")
        tools = _get_tools(body)
        tool_choice = _get_tool_choice(body)
        tools_on = tools_enabled(tools, tool_choice)
        stream = _truthy(body.get("stream"))
        include_usage = False
        so = body.get("stream_options")
        if isinstance(so, dict):
            include_usage = _truthy(so.get("include_usage"))
        max_tokens = _get_max_tokens(body, 8192)
        model = self.srv.client.resolve_or_raise(body.get("model") or self.srv.default_model)
        extra_system = _response_format_instruction(body.get("response_format"))
        upstream = build_messages(messages, tools, tool_choice, extra_system)
        tool_names = _tool_names_of(tools)
        cid = "chatcmpl-" + uuid.uuid4().hex
        created = int(time.time())
        t0 = time.time()
        self._log(
            f"[chat] model={model['id']} ({model['upstream_id']}) stream={'true' if stream else 'false'} "
            f"tools={'true' if tools_on else 'false'} msgs={len(messages)} roles={_roles_of(messages)} max={max_tokens}"
        )
        if stream:
            self._stream_chat(model, upstream, max_tokens, tools_on, tool_names, cid, created, include_usage, t0)
        else:
            self._non_stream_chat(model, upstream, max_tokens, tools_on, tool_names, cid, created, t0)

    def _non_stream_chat(self, model, upstream, max_tokens, tools_on, tool_names, cid, created, t0):
        r, calls, text = _complete_with_recovery(
            self.srv.client, model, upstream, max_tokens, tools_on, tool_names, self._log
        )
        self.srv.usage.record(model["id"], r)
        elapsed = int((time.time() - t0) * 1000)
        self._log(
            f"[chat] 完成 model={model['id']} prompt={r.prompt_tokens} completion={r.completion_tokens} "
            f"elapsed={elapsed}ms" + (" filtered=outputSensitive(已保留内容)" if r.filtered else "")
        )
        message = {"role": "assistant"}
        if not calls:
            message["content"] = text
        else:
            message["content"] = text if text else None
            message["tool_calls"] = to_openai_tool_calls(calls)
        if r.reasoning:
            message["reasoning_content"] = r.reasoning
        self._json(200, {
            "id": cid,
            "object": "chat.completion",
            "created": created,
            "model": model["id"],
            "choices": [{
                "index": 0,
                "message": message,
                "finish_reason": "tool_calls" if calls else map_finish(r.finish_reason),
            }],
            "usage": usage_object(r),
        })

    def _stream_chat(self, model, upstream, max_tokens, tools_on, tool_names, cid, created, include_usage, t0):
        model_id = model["id"]
        sse = SseResponse(self)
        self._sse = sse
        sse.start_heartbeat()
        started = [False]
        emitted_parts = []

        def ensure_started():
            if not started[0]:
                sse.start()
                _send_role_chunk(sse, cid, created, model_id)
                started[0] = True

        max_out = max_tokens
        result = None
        result_calls = []
        result_gate = None
        try:
            for attempt in range(4):
                raw_parts = []
                gate = StreamGate(tool_names) if tools_on else None
                prefix = "".join(emitted_parts)
                stripper = _PrefixStripper(prefix) if (attempt > 0 and prefix) else None
                gone = [False]

                def on_delta(text, reasoning, _gate=gate, _stripper=stripper, _raw=raw_parts, _gone=gone):
                    if _gone[0] or sse.closed:
                        _gone[0] = True
                        return
                    try:
                        if reasoning:
                            ensure_started()
                            _send_chunk(sse, cid, created, model_id, {"reasoning_content": reasoning}, None)
                        if not text:
                            return
                        chunk = _stripper.strip(text) if _stripper is not None else text
                        if not chunk:
                            return
                        _raw.append(chunk)
                        if _gate is not None:
                            emit = _gate.feed(chunk)
                            if _gate.is_candidate():
                                ensure_started()
                            if emit:
                                _send_chunk(sse, cid, created, model_id, {"content": emit}, None)
                                emitted_parts.append(emit)
                        else:
                            ensure_started()
                            _send_chunk(sse, cid, created, model_id, {"content": chunk}, None)
                            emitted_parts.append(chunk)
                    except Exception:  # noqa: BLE001
                        _gone[0] = True
                    if sse.closed:
                        _gone[0] = True

                attempt_result = None
                attempt_error = None
                try:
                    attempt_result = self.srv.client.chat(model["upstream_id"], upstream, max_out, on_delta)
                except ApiError as err:
                    attempt_error = err
                except Exception as exc:  # noqa: BLE001
                    attempt_error = exc

                if gone[0] or sse.closed:
                    self._log(f"[chat] 客户端已断开，停止生成 model={model_id}")
                    return

                raw_text = "".join(raw_parts)
                tool_candidate = bool(tools_on and looks_like_tool_output(raw_text, tool_names))
                attempt_calls = parse_tool_calls(raw_text, tool_names) if tools_on else []

                if attempt_result is not None:
                    incomplete = bool(
                        tools_on and not attempt_result.filtered and tool_candidate and not attempt_calls
                    )
                    empty_truncated = (not raw_text.strip()) and map_finish(attempt_result.finish_reason) == "length"
                    if (not attempt_result.filtered) and (incomplete or empty_truncated) and attempt < 3:
                        next_max = _bump_max(max_out)
                        if next_max > max_out:
                            self._log(
                                "[chat] 上游输出不完整"
                                + ("（工具调用被截断）" if incomplete else "（响应被截断）")
                                + f" finish={map_finish(attempt_result.finish_reason)}，提升 max_tokens "
                                + f"{max_out} -> {next_max} 重试 model={model_id}"
                            )
                            max_out = next_max
                            continue
                    if incomplete:
                        self._log(f"[chat] 工具调用在完成前被截断 model={model_id} max={max_out}")
                        _send_stream_error(sse, ApiError(
                            502, "工具调用输出不完整（上游在工具参数生成完成前截断），请重试或缩短工具参数",
                            "upstream_error",
                        ))
                        return
                    result = attempt_result
                    result_calls = attempt_calls
                    result_gate = gate
                    break

                self._log(f"[chat] 请求异常 model={model_id} attempt={attempt + 1} err={attempt_error!r}")
                if isinstance(attempt_error, ApiError):
                    self._log(
                        f"[chat] 上游错误 model={model_id} status={attempt_error.status} msg={attempt_error.message}"
                    )
                    if attempt_error.status == 400:
                        raise attempt_error
                has_partial = bool(raw_text) or bool(emitted_parts)
                if attempt >= 3 or not has_partial:
                    if tools_on and tool_candidate and not attempt_calls:
                        _send_stream_error(sse, ApiError(502, "工具调用生成中断（上游连接异常），请重试", "upstream_error"))
                        return
                    raise attempt_error
                if tool_candidate and not attempt_calls:
                    max_out = _bump_max(max_out)
                self._log(
                    f"[chat] 上游流中断，保留已输出内容并重试第 {attempt + 2} 次 model={model_id}"
                    + (f" max_tokens={max_out}" if max_out > max_tokens else "")
                )
                time.sleep(0.5)

            if result is None:
                raise ApiError(502, "上游请求失败（多次重试仍未完成）", "upstream_error")

            self.srv.usage.record(model_id, result)
            elapsed = int((time.time() - t0) * 1000)
            self._log(
                f"[chat] 完成 model={model_id} prompt={result.prompt_tokens} completion={result.completion_tokens} "
                f"elapsed={elapsed}ms" + (" filtered=outputSensitive(已保留内容)" if result.filtered else "")
            )

            # 先让闸门决定挂起内容是否属于裸 JSON 工具调用，再收尾
            rest = result_gate.finish() if result_gate is not None else ""
            if rest and not result_calls:
                ensure_started()
                _send_chunk(sse, cid, created, model_id, {"content": rest}, None)
                emitted_parts.append(rest)
            ensure_started()
            if tools_on and result_calls:
                for i, call in enumerate(result_calls):
                    tc = {
                        "index": i,
                        "id": call["id"],
                        "type": "function",
                        "function": {"name": call["name"], "arguments": call["arguments"]},
                    }
                    _send_chunk(sse, cid, created, model_id, {"tool_calls": [tc]}, None)
                _send_finish(sse, cid, created, model_id, "tool_calls", include_usage, result)
            else:
                _send_finish(sse, cid, created, model_id, map_finish(result.finish_reason), include_usage, result)
            sse.write("data: [DONE]\n\n")
            sse.end()
        finally:
            sse.stop_heartbeat()

    # ---- Legacy Completions ----
    def _completions(self, body):
        prompt = body.get("prompt")
        if isinstance(prompt, list) and prompt:
            prompt = prompt[0]
        prompt = "" if prompt is None else str(prompt)
        if not prompt:
            raise ApiError(400, "prompt 不能为空", "missing_prompt", "invalid_request_error")
        model = self.srv.client.resolve_or_raise(body.get("model") or self.srv.default_model)
        stream = _truthy(body.get("stream"))
        include_usage = False
        so = body.get("stream_options")
        if isinstance(so, dict):
            include_usage = _truthy(so.get("include_usage"))
        max_tokens = _get_max_tokens(body, 2048)
        upstream = build_messages([{"role": "user", "content": prompt}], None, None, None)
        model_id = model["id"]
        cmpl_id = "cmpl-" + uuid.uuid4().hex
        created = int(time.time())
        t0 = time.time()
        self._log(f"[completions] model={model_id} stream={'true' if stream else 'false'} max={max_tokens}")

        if not stream:
            r = self.srv.client.chat(model["upstream_id"], upstream, max_tokens, None)
            self.srv.usage.record(model_id, r)
            self._log(f"[completions] 完成 model={model_id} prompt={r.prompt_tokens} completion={r.completion_tokens} elapsed={int((time.time() - t0) * 1000)}ms")
            self._json(200, {
                "id": cmpl_id,
                "object": "text_completion",
                "created": created,
                "model": model_id,
                "choices": [{
                    "text": r.text,
                    "index": 0,
                    "logprobs": None,
                    "finish_reason": map_finish(r.finish_reason),
                }],
                "usage": usage_object(r),
            })
            return

        sse = SseResponse(self)
        self._sse = sse
        started = [False]
        emitted = [False]

        def emit_text(text):
            if not started[0]:
                started[0] = True
                sse.start()
            _send_sse_data(sse, {
                "id": cmpl_id,
                "object": "text_completion",
                "created": created,
                "model": model_id,
                "choices": [{"text": text, "index": 0, "logprobs": None, "finish_reason": None}],
            })

        def on_delta(text, reasoning):
            if text and not sse.closed:
                emit_text(text)
                emitted[0] = True

        try:
            r = self.srv.client.chat(model["upstream_id"], upstream, max_tokens, on_delta)
        except ApiError as err:
            if sse.headers_sent():
                if emitted[0]:
                    _finish_stream_silently(sse, cmpl_id, created, model_id)
                else:
                    _send_stream_error(sse, err)
                return
            raise
        self.srv.usage.record(model_id, r)
        self._log(f"[completions] 完成 model={model_id} prompt={r.prompt_tokens} completion={r.completion_tokens} elapsed={int((time.time() - t0) * 1000)}ms")
        if sse.closed:
            return
        if not started[0]:
            started[0] = True
            sse.start()
        _send_sse_data(sse, {
            "id": cmpl_id,
            "object": "text_completion",
            "created": created,
            "model": model_id,
            "choices": [{"text": "", "index": 0, "logprobs": None, "finish_reason": map_finish(r.finish_reason)}],
        })
        if include_usage:
            _send_sse_data(sse, {
                "id": cmpl_id,
                "object": "text_completion",
                "created": created,
                "model": model_id,
                "choices": [],
                "usage": usage_object(r),
            })
        sse.write("data: [DONE]\n\n")
        sse.end()

    # ---- Responses API ----
    def _responses(self, body):
        inp = body.get("input")
        if inp is None:
            inp = body.get("messages")
        if inp is None:
            raise ApiError(400, "input 不能为空", "missing_input", "invalid_request_error")
        model = self.srv.client.resolve_or_raise(body.get("model") or self.srv.default_model)
        openai_msgs = _responses_input_to_messages(inp, body.get("instructions"))
        if not openai_msgs:
            raise ApiError(400, "input 不能为空", "missing_input", "invalid_request_error")
        tools = _responses_tools_to_chat(body.get("tools"))
        tool_choice = _responses_tool_choice_to_chat(body.get("tool_choice"))
        tools_on = tools_enabled(tools, tool_choice)
        max_tokens = _get_max_tokens(body, 8192)
        stream = _truthy(body.get("stream"))
        extra_system = None
        if isinstance(body.get("text"), dict):
            extra_system = _response_format_instruction(body["text"].get("format"))
        upstream = build_messages(openai_msgs, tools, tool_choice, extra_system)
        tool_names = _tool_names_of(tools)
        resp_id = "resp_" + uuid.uuid4().hex
        created_at = int(time.time())
        t0 = time.time()
        self._log(
            f"[responses] model={model['id']} stream={'true' if stream else 'false'} "
            f"tools={'true' if tools_on else 'false'} input_msgs={len(openai_msgs)}"
        )
        r, calls, text = _complete_with_recovery(
            self.srv.client, model, upstream, max_tokens, tools_on, tool_names, self._log
        )
        self.srv.usage.record(model["id"], r)
        self._log(f"[responses] 完成 model={model['id']} prompt={r.prompt_tokens} completion={r.completion_tokens} elapsed={int((time.time() - t0) * 1000)}ms")
        call_item_ids = ["fc_" + uuid.uuid4().hex for _ in calls]
        msg_item_id = "msg_" + uuid.uuid4().hex

        if not stream:
            self._json(200, _build_response_object(
                resp_id, model["id"], created_at, msg_item_id, text, r.reasoning, calls, call_item_ids, r, True
            ))
            return

        sse = SseResponse(self)
        self._sse = sse
        sse.start()
        seq = [0]

        def emit(event_type, payload):
            payload["type"] = event_type
            payload["sequence_number"] = seq[0]
            seq[0] += 1
            sse.write("event: " + event_type + "\n" + "data: " + _dumps(payload) + "\n\n")

        start_obj = _build_response_object(
            resp_id, model["id"], created_at, msg_item_id, "", "", calls, call_item_ids, r, False
        )
        emit("response.created", {"response": start_obj})
        emit("response.in_progress", {"response": start_obj})

        output_index = 0
        for i, call in enumerate(calls):
            item_id = call_item_ids[i]
            emit("response.output_item.added", {"output_index": output_index, "item": _response_function_item(item_id, call, False)})
            emit("response.function_call_arguments.delta", {"item_id": item_id, "output_index": output_index, "delta": call["arguments"]})
            emit("response.function_call_arguments.done", {"item_id": item_id, "output_index": output_index, "arguments": call["arguments"]})
            emit("response.output_item.done", {"output_index": output_index, "item": _response_function_item(item_id, call, True)})
            output_index += 1

        if text or not calls:
            safe_text = text or ""
            emit("response.output_item.added", {"output_index": output_index, "item": _response_message_item(msg_item_id, "", False)})
            emit("response.content_part.added", {
                "item_id": msg_item_id, "output_index": output_index, "content_index": 0,
                "part": {"type": "output_text", "text": "", "annotations": []},
            })
            step = 24
            for i in range(0, len(safe_text), step):
                emit("response.output_text.delta", {
                    "item_id": msg_item_id, "output_index": output_index, "content_index": 0,
                    "delta": safe_text[i:i + step],
                })
            emit("response.output_text.done", {
                "item_id": msg_item_id, "output_index": output_index, "content_index": 0, "text": safe_text,
            })
            emit("response.content_part.done", {
                "item_id": msg_item_id, "output_index": output_index, "content_index": 0,
                "part": {"type": "output_text", "text": safe_text, "annotations": []},
            })
            emit("response.output_item.done", {"output_index": output_index, "item": _response_message_item(msg_item_id, safe_text, True)})
            output_index += 1

        final_obj = _build_response_object(
            resp_id, model["id"], created_at, msg_item_id, text, r.reasoning, calls, call_item_ids, r, True
        )
        emit("response.completed", {"response": final_obj})
        sse.end()


class TianxiHTTPServer(ThreadingHTTPServer):
    daemon_threads = True
    allow_reuse_address = True

    def __init__(self, addr, handler, client, api_key, default_model):
        super().__init__(addr, handler)
        self.client = client
        self.api_key = api_key or ""
        self.default_model = default_model or DEFAULT_MODEL
        self.usage = UsageStore()
        self.started_at = time.time()
        self.started_ms = int(self.started_at * 1000)
        self.logger = lambda line: print(time.strftime("%H:%M:%S") + "  " + str(line), flush=True)


# ----------------------------------------------------------------------
# CLI
# ----------------------------------------------------------------------

def _log_line(line):
    print(time.strftime("%H:%M:%S") + "  " + str(line), flush=True)


def cmd_list(args):
    token = args.token or get_guest_token(args.imei)
    data = get_models(token)
    print("分类：")
    for category in data.get("categoryList") or []:
        names = [m.get("modelShortName") or m.get("modelName") for m in category.get("modelList") or []]
        print(f"  [{category['categoryId']}] {category['categoryName']}: {'、'.join(names)}")
    print("\n全部模型（按 modelId 去重）：")
    print(f"{'名称':<22}{'modelId':<32}{'说明'}")
    for model in unique_models(data.get("categoryList") or []):
        print(
            f"{(model.get('modelShortName') or model.get('modelName') or ''):<22}"
            f"{model.get('modelId', ''):<32}{model.get('modelDesc', '')}"
        )


def cmd_chat(args):
    token = args.token or get_guest_token(args.imei)
    prompt = " ".join(args.prompt)
    try:
        category_list = get_models(token).get("categoryList") or []
        model_id = resolve_model_id(args.model_id, category_list)
    except Exception:  # noqa: BLE001
        model_id = args.model_id
    text, reasoning, meta = chat(model_id, prompt, token=token, imei=args.imei)
    if not sys.stdout.isatty():
        print(text)
    print("\n---")
    print(f"请求模型: {args.model_id} -> {model_id}")
    print(f"实际模型: {meta.get('llm')} ({meta.get('llmName')})")
    print(f"结束原因: {meta.get('finishReason')}, 用量: {meta.get('usage')}")
    if meta.get("filtered"):
        print("注意：输出触发上游审核撤回，已保留撤回前已生成内容")
    if reasoning:
        print(f"推理内容: {reasoning[:300]}")


def cmd_serve(args):
    client = TianxiClient(imei=args.imei, token=args.token, logger=_log_line)
    _log_line("[svc] 正在预热游客 Token 与模型列表…")
    try:
        client.get_token(False)
        models = client.list_models(False)
        _log_line(f"[svc] 模型广场预热完成，共 {len(models)} 个模型")
    except Exception as exc:  # noqa: BLE001
        _log_line(f"[svc] 预热失败（不影响服务，将使用内置模型列表）: {exc}")
    try:
        server = TianxiHTTPServer((args.host, args.port), TianxiHandler, client, args.api_key, args.model)
    except OSError as exc:
        print(f"启动失败: {exc}", file=sys.stderr)
        sys.exit(1)
    host = args.host
    shown = "127.0.0.1" if host in ("0.0.0.0", "") else host
    print("=" * 60, flush=True)
    print("天禧 AI API（Python 通用版）已启动", flush=True)
    print(f"  Base URL : http://{shown}:{args.port}/v1", flush=True)
    print(f"  API Key  : {args.api_key or '(未启用)'}", flush=True)
    print(f"  默认模型 : {args.model}", flush=True)
    print(f"  IMEI     : {args.imei}", flush=True)
    print("  接口     : /v1/models  /v1/chat/completions  /v1/completions  /v1/responses  /v1/usage", flush=True)
    print("  按 Ctrl+C 停止", flush=True)
    print("=" * 60, flush=True)
    _log_line(f"[http] listening on {host}:{args.port}")
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        print("\n[svc] 正在停止…", flush=True)
    finally:
        server.server_close()


def build_parser():
    parser = argparse.ArgumentParser(
        description="天禧AI 模型广场独立客户端 + OpenAI 兼容本机服务（无需 APK、无需登录）"
    )
    parser.add_argument("--imei", default=DEFAULT_IMEI, help="用于游客身份的 IMEI（任意 15 位数字）")
    parser.add_argument("--token", help="复用已有游客 Token（可选）")
    subparsers = parser.add_subparsers(dest="command", required=True)

    p_list = subparsers.add_parser("list", help="获取模型广场分类与模型列表")
    p_list.set_defaults(func=cmd_list)

    p_chat = subparsers.add_parser("chat", help="调用指定模型对话")
    p_chat.add_argument("model_id", help="模型名称或 modelId，例如 通义千问-3.8-Max")
    p_chat.add_argument("prompt", nargs="+", help="提问内容")
    p_chat.set_defaults(func=cmd_chat)

    p_serve = subparsers.add_parser("serve", help="启动 OpenAI 兼容的本机/局域网 API 服务")
    p_serve.add_argument("--host", default="0.0.0.0", help="监听地址（默认 0.0.0.0）")
    p_serve.add_argument("--port", type=int, default=8787, help="监听端口（默认 8787）")
    p_serve.add_argument("--api-key", default=DEFAULT_API_KEY, help="API Key（默认 sk-tianxi，传空字符串关闭鉴权）")
    p_serve.add_argument("--model", default=DEFAULT_MODEL, help="默认模型（默认 通义千问-3.8-Max）")
    p_serve.set_defaults(func=cmd_serve)
    return parser


def main():
    parser = build_parser()
    args = parser.parse_args()
    try:
        args.func(args)
    except Exception as exc:  # noqa: BLE001
        print(f"错误: {exc}", file=sys.stderr)
        sys.exit(1)


if __name__ == "__main__":
    main()
