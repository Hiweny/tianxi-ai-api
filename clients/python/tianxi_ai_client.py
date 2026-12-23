#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
天禧AI（天禧 AI 4.6.0.12042）模型广场独立调用客户端

不依赖 APK / 不依赖登录：使用 APK 内置的客户端签名证书 + 游客 Token 接口，
直接调用模型广场列表接口和模型对话接口。

用法：
  python3 tianxi_ai_client.py list
  python3 tianxi_ai_client.py chat "通义千问-3.8-Max" "你好，介绍一下你自己"
  python3 tianxi_ai_client.py chat "豆包-Seed2.0Mini" "1+1=?"
  python3 tianxi_ai_client.py --imei 860000000000001 list

依赖：pip install requests cryptography
"""
import argparse
import base64
import json
import sys
import time
import uuid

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

TOKEN_URL = "https://laa.lenovomm.com/xiaotian-m/api/m/ai/token/v4"
MODEL_LIST_URL = "https://laa.lenovomm.com/xiaotian-aisquare/api/v1/pp/modelsquare/list"
CHAT_URL = "https://ai.lenovomm.com/cloud-ai-core/commercial/v1/chat/completion"

# 来自 libtianxijnikey.so 中 SafeUtils.c1() 返回的 PKCS#8 RSA 私钥（Base64）
RSA_KEY_B64 = (
    "MIICeAIBADANBgkqhkiG9w0BAQEFAASCAmIwggJeAgEAAoGBAM/2WsMhfmG7avxnSGTYCNiQxaQdL/+kAJZiwC4Z0kNLxIseQ+e0tQjSoYM0SuKhvByGMUGHiqzXJc1oG4XauGCAIejJunyS2ZnxHER49sEgJl/gIbaADEbAOe3mjV1PeweXXKUxhqTwayfSc1KBv6GYN9gmkukcHJP45SjN8WDbAgMBAAECgYEAua7pk1kQkwrYl81QYlpSa6u4DLTS6prwu1Yo6gC8MMIyF1VKpFRBYENRWukSBBEM+RsIV85CD9l6M1FFYdrMzCAYt5OilS8AFdkgc5i7/y627xUwyZc/15NUUQJNkpzLg+nto5kPJPWPZEb7D8iBS3ShQWEnCBhOfjZt9FSXHuECQQD3Kyry/OSf7lypuLMr1hAYj3gZz8JN/YHMXhxFnTduFXTAtbO6mZLyb3eWlbhcy2OdLqovtZeUDceQ7ppZGniPAkEA12SR3G+cvKFD7GGsqlByr0KjMZM2/azq17PUv+afznhz0rU7zt3RxBNo4MigKoOiEbrF5t5CDB14Mc0s9KQA9QJBAJ9SEAk4whXlC43LJJLpFM8AC6Z3qQOkmPom34pv4L7wzaU6enOZcoMbHrbOI1yNLdSvs7u1DdO9Xhop8wvkaDkCQQC+bLdXv4U+bwRx81iHql/5+lv09EXlt/5XfTFWBzq5e1xKqNebaBiP1Okf8b9IVt/t9MYJ+e1CcLtWrCJWlrgRAkB3LTceiJ8OWFoMNcxW78C0AFE0k3JLgKul5Lw6tunOz0Fnlm4KflMVf/q2jG9ODoo8mVbRTD7bHDlSHLNzmcvo"
)

# DecryptParamUtil 中硬编码的 AES-128-CBC 密钥与 IV（用于加密 IMEI 得到 sn 字段）
AES_KEY = b"AD53C31142C04602ACA5EBE643E319B9"
AES_IV = b"1C5A15C374624C27"

_RSA_KEY = serialization.load_der_private_key(base64.b64decode(RSA_KEY_B64), password=None)


def _value_to_str(value):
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

    last_error = None
    for attempt in range(retries):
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


def unique_models(category_list):
    """按 modelId 去重，保留首次出现的模型信息。"""
    models = {}
    for category in category_list:
        for model in category.get("modelList") or []:
            models.setdefault(model["modelId"], model)
    return list(models.values())


def chat(model_id, prompt, token, imei=DEFAULT_IMEI, history=None, timeout=120):
    """
    调用模型对话接口，返回 (文本, 推理内容, 元信息)。

    请求体字段与 H5 中 buildMMAuthorReqSSEData() 一致，并用 APK 内置 RSA 私钥对请求体签名。
    """
    messages = history or [{"role": "user", "content": {"input": prompt}}]
    body = {
        "appId": APP_ID,
        "enableTrace": True,
        "hasSystem": False,
        "llm": model_id,
        "maxOutputTokens": 2048,
        "merchantId": MERCHANT_ID,
        "nonce": str(uuid.uuid4()),
        "pluginIds": "[]",
        "promptCode": "",
        "requestId": str(uuid.uuid4()),
        "sessionId": str(uuid.uuid4()),
        "sign_type": "RSA2",
        "stream": True,
        "timestamp": str(int(time.time() * 1000)),
        "nickname": "小天",
        "user": imei,
        "version": "1.0",
        "messages": json.dumps(messages, ensure_ascii=False, separators=(",", ":")),
    }
    body["sign"] = rsa_sign(body)

    headers = {
        "Authorization": "Bearer " + token,
        "user_token": token,
        "device_id": imei,
        "Content-Type": "application/json",
        "Accept": "text/event-stream",
    }
    response = requests.post(
        CHAT_URL, json=body, headers=headers, stream=True, timeout=timeout
    )
    if response.status_code != 200:
        raise RuntimeError(
            f"对话接口返回 HTTP {response.status_code}: {response.text[:300]}"
        )

    text_parts = []
    reasoning_parts = []
    meta = {}
    for raw_line in response.iter_lines(decode_unicode=False):
        if not raw_line:
            continue
        line = raw_line.decode("utf-8", errors="replace").strip()
        if not line.startswith("data:"):
            continue
        payload = line[5:].strip()
        if payload == "[DONE]":
            break
        try:
            event = json.loads(payload)
        except json.JSONDecodeError:
            continue
        if event.get("code") != 10000:
            raise RuntimeError(f"对话接口返回错误: {event}")
        data = event.get("data") or {}
        if data.get("result"):
            text_parts.append(data["result"])
            if sys.stdout.isatty():
                sys.stdout.write(data["result"])
                sys.stdout.flush()
        if data.get("reasoningContent"):
            reasoning_parts.append(data["reasoningContent"])
        for key in ("llm", "llmName", "finishReason"):
            if data.get(key):
                meta[key] = data[key]
        if data.get("usage"):
            meta["usage"] = data["usage"]
        if data.get("isEnd") == "true" and data.get("usage"):
            break

    if sys.stdout.isatty():
        sys.stdout.write("\n")
    return "".join(text_parts), "".join(reasoning_parts), meta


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
    except Exception:
        model_id = args.model_id
    text, reasoning, meta = chat(model_id, prompt, token, imei=args.imei)
    if not sys.stdout.isatty():
        print(text)
    print("\n---")
    print(f"请求模型: {args.model_id} -> {model_id}")
    print(f"实际模型: {meta.get('llm')} ({meta.get('llmName')})")
    print(f"结束原因: {meta.get('finishReason')}, 用量: {meta.get('usage')}")
    if reasoning:
        print(f"推理内容: {reasoning[:300]}")


def build_parser():
    parser = argparse.ArgumentParser(
        description="天禧AI 模型广场独立调用客户端（无需 APK、无需登录）"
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
