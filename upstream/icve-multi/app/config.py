"""配置：config.ini ⇄ AppSettings

一份 config.ini 管全部行为，代码里不出现魔法数字。
"""

from __future__ import annotations

import configparser
import os
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any

DEFAULTS: dict[str, dict[str, str]] = {
    "common": {
        "course_list": "",
        "course_type": "all",       # all / spoc / mooc / resource
        "jobs": "4",                # 同时刷几个课件
        "step": "5",                # 每次心跳申报几秒（平台口径 5）
        "time_factor": "1.0",       # 目标时长 = 课件真实时长 × 这个系数
        "doc_seconds": "600",       # 文档/PPT 类课件没有时长，按这个申报
        "video_seconds": "600",     # 视频类但树里没给时长时的兜底
        "threshold": "100",         # 进度到多少算完成
        "limit": "0",               # 本轮时间上限（分钟，0=不限）
        "delay": "0.12",            # 两次心跳之间的间隔（秒）
        "force": "false",           # 已满的课件也重刷
        "dashboard": "true",
        "verify": "true",           # 刷完回读一次进度确认
        "probe_duration": "true",   # 视频时长从 mp4 头里量（量不到用 video_seconds）
    },
    "auth": {
        "token": "",                # bearer token（localStorage 里那个 JWT）
        "sso_token": "",            # sso.icve.com.cn 的票，token 过期时用来换新的
        "cookie": "",               # 备用：整条 Cookie 头
        "user_agent": (
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
            "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        ),
    },
    "stealth": {
        "adaptive": "true",
        "rest_every": "10",
        "rest_seconds": "10-25",
        "night_off": "false",
        "night_from": "0",
        "night_to": "6",
        "max_per_day": "0",
    },
    "output": {
        "verbose": "false",
        "color": "true",
    },
}

ENDPOINTS = {
    "zjy2": "https://zjy2.icve.com.cn/prod-api",
    "ai": "https://ai.icve.com.cn/prod-api",
    "zyk": "https://zyk.icve.com.cn/prod-api",
    "sso": "https://sso.icve.com.cn",
}


def _b(v: str) -> bool:
    return str(v).strip().lower() in ("1", "true", "yes", "y", "on")


@dataclass
class Settings:
    # [common]
    course_list: str = ""
    course_type: str = "all"
    jobs: int = 4
    step: float = 5.0
    time_factor: float = 1.0
    doc_seconds: float = 600.0
    video_seconds: float = 600.0
    threshold: float = 100.0
    limit: int = 0
    delay: float = 0.3
    force: bool = False
    dashboard: bool = True
    verify: bool = True
    probe_duration: bool = True

    # [auth]
    token: str = ""
    sso_token: str = ""
    cookie: str = ""
    user_agent: str = ""

    # [stealth]
    adaptive: bool = True
    rest_every: int = 0
    rest_seconds: str = "10-25"
    night_off: bool = False
    night_from: int = 0
    night_to: int = 6
    max_per_day: int = 0

    # [output]
    verbose: bool = False

    # 运行时
    project_dir: Path = field(default_factory=lambda: Path("."))

    @property
    def state_dir(self) -> Path:
        return self.project_dir / "state"

    @property
    def logs_dir(self) -> Path:
        return self.project_dir / "logs"

    @property
    def config_path(self) -> Path:
        return self.project_dir / "config.ini"

    def normalized(self) -> "Settings":
        self.jobs = max(1, min(16, int(self.jobs)))
        self.step = max(1.0, min(60.0, float(self.step)))
        self.time_factor = max(0.1, min(4.0, float(self.time_factor)))
        self.doc_seconds = max(5.0, float(self.doc_seconds))
        self.video_seconds = max(5.0, float(self.video_seconds))
        self.threshold = max(1.0, min(100.0, float(self.threshold)))
        self.limit = max(0, int(self.limit))
        self.delay = max(0.0, float(self.delay))
        self.rest_every = max(0, min(200, int(self.rest_every)))
        self.night_from = max(0, min(23, int(self.night_from)))
        self.night_to = max(0, min(24, int(self.night_to)))
        self.max_per_day = max(0, int(self.max_per_day))
        self.course_type = (self.course_type or "all").strip().lower()
        if self.course_type not in ("all", "spoc", "mooc", "resource"):
            self.course_type = "all"
        return self


def load(path: str | Path) -> Settings:
    """读 config.ini；缺段缺项一律回落到 DEFAULTS"""
    p = Path(path)
    parser = configparser.ConfigParser(inline_comment_prefixes=(";", "#"))
    parser.read_string(
        "\n".join(
            f"[{sec}]\n" + "\n".join(f"{k} = {v}" for k, v in kv.items())
            for sec, kv in DEFAULTS.items()
        ),
        source="<defaults>",
    )
    if p.exists():
        parser.read(p, encoding="utf-8")

    st = Settings(
        course_list=parser["common"].get("course_list", "").strip(),
        course_type=parser["common"].get("course_type", "all"),
        jobs=int(parser["common"].get("jobs", "4") or 4),
        step=float(parser["common"].get("step", "5") or 5),
        time_factor=float(parser["common"].get("time_factor", "1.0") or 1.0),
        doc_seconds=float(parser["common"].get("doc_seconds", "600") or 600),
        video_seconds=float(parser["common"].get("video_seconds", "600") or 600),
        threshold=float(parser["common"].get("threshold", "100") or 100),
        limit=int(parser["common"].get("limit", "0") or 0),
        delay=float(parser["common"].get("delay", "0.12") or 0.12),
        force=_b(parser["common"].get("force", "false")),
        dashboard=_b(parser["common"].get("dashboard", "true")),
        verify=_b(parser["common"].get("verify", "true")),
        probe_duration=_b(parser["common"].get("probe_duration", "true")),
        token=parser["auth"].get("token", "").strip(),
        sso_token=parser["auth"].get("sso_token", "").strip(),
        cookie=parser["auth"].get("cookie", "").strip(),
        user_agent=parser["auth"].get("user_agent", "").strip() or DEFAULTS["auth"]["user_agent"],
        adaptive=_b(parser["stealth"].get("adaptive", "true")),
        rest_every=int(parser["stealth"].get("rest_every", "10") or 0),
        rest_seconds=parser["stealth"].get("rest_seconds", "10-25").strip(),
        night_off=_b(parser["stealth"].get("night_off", "false")),
        night_from=int(parser["stealth"].get("night_from", "0") or 0),
        night_to=int(parser["stealth"].get("night_to", "6") or 0),
        max_per_day=int(parser["stealth"].get("max_per_day", "0") or 0),
        verbose=_b(parser["output"].get("verbose", "false")),
        project_dir=p.resolve().parent if p.exists() else Path.cwd(),
    )
    if not st.token or not st.sso_token:
        sess = load_session(p)
        if not st.token:
            st.token = str(sess.get("token") or "")
        if not st.sso_token:
            st.sso_token = str(sess.get("sso_token") or "")
    return st.normalized()


def session_path(config_path: Path) -> Path:
    return Path(config_path).resolve().parent / "state" / "session.json"


def load_session(config_path: Path) -> dict:
    """登录态单独存 state/session.json —— 不去改 config.ini，注释一条都不会丢"""
    import json

    p = session_path(config_path)
    try:
        return json.loads(p.read_text(encoding="utf-8"))
    except Exception:  # noqa: BLE001
        return {}


def save_auth(config_path: str | Path, token: str, sso_token: str = "") -> Path:
    """把凭据写进 state/session.json（不进 config.ini，不动用户的注释）"""
    import json
    import time as _t

    p = session_path(Path(config_path))
    p.parent.mkdir(parents=True, exist_ok=True)
    data = load_session(Path(config_path))
    data["token"] = token or ""
    if sso_token:
        data["sso_token"] = sso_token
    data["saved_at"] = _t.strftime("%Y-%m-%d %H:%M:%S")
    p.write_text(json.dumps(data, ensure_ascii=False, indent=2), encoding="utf-8")
    return p


def parse_spec(spec: str, total: int) -> list[int]:
    """`1,3` / `2-4` / `all` / 空 → 0 基序号列表"""
    raw = (spec or "").strip().lower()
    if not raw or raw == "all":
        return list(range(total))
    picked: list[int] = []
    for chunk in raw.replace(" ", "").split(","):
        if not chunk:
            continue
        if "-" in chunk:
            try:
                lo, hi = chunk.split("-", 1)
                picked.extend(range(int(lo), int(hi) + 1))
            except ValueError:
                continue
        else:
            try:
                picked.append(int(chunk))
            except ValueError:
                continue
    out: list[int] = []
    for n in picked:
        idx = n - 1
        if 0 <= idx < total and idx not in out:
            out.append(idx)
    return out
