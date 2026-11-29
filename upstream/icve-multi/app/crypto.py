"""智慧职教（ICVE）的加密约定

SPOC（职教云）的进度上报是**唯一**加密的一环，抓包确认的算法：

    key   = md5(token).hexdigest()[:16]        # 128 位，直接当 ASCII 字节用
    iv    = 无（ECB）
    pad   = PKCS7
    body  = {"param": base64(cipher).replace("%", "%25").replace("+", "%2B")}

也就是说服务端的密钥就是**你自己的 bearer token 的前 16 位 md5**——token 换了密钥就换，
没有硬编码常量，这也是为什么这套东西必须带登录态才能跑。

MOOC（ai 域）和资源库（zyk 域）的上报是**明文 JSON**，不用加密。
"""

from __future__ import annotations

import base64
import hashlib
import json

try:
    from Crypto.Cipher import AES
    from Crypto.Util.Padding import pad

    _HAVE_AES = True
except Exception:  # noqa: BLE001 — 没装 pycryptodome 时给个明确的错
    AES = None  # type: ignore[assignment]
    pad = None  # type: ignore[assignment]
    _HAVE_AES = False


def available() -> bool:
    return _HAVE_AES


def aes_key(token: str) -> str:
    """md5(token)[:16] —— 16 个 ASCII 字符，不是 16 字节二进制"""
    return hashlib.md5(str(token).encode("utf-8")).hexdigest()[:16]


def encrypt(plaintext: str, token: str) -> str:
    """AES-128-ECB + PKCS7 → base64"""
    if not _HAVE_AES:
        raise RuntimeError("缺少 pycryptodome，先 pip install pycryptodome")
    key = aes_key(token).encode("utf-8")
    cipher = AES.new(key, AES.MODE_ECB)
    data = pad(str(plaintext).encode("utf-8"), AES.block_size)
    return base64.b64encode(cipher.encrypt(data)).decode("ascii")


def eval_param(record: dict, token: str) -> dict:
    """把一条心跳记录打成平台要的 {"param": ...}

    注意两处转义：base64 里的 `%` `+` 在 form/JSON 传输时会被当转义符，
    平台按 `%25`/`%2B` 存，所以先换掉——少了这步服务端解不出来，回 500。
    """
    js = json.dumps(record, separators=(",", ":"), sort_keys=True)
    enc = encrypt(js, token)
    return {"param": enc.replace("%", "%25").replace("+", "%2B")}
