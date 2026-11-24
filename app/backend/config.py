"""统一配置

两个平台原本各有一套 config.ini。这里合并成一份：

    [common]        两个平台共用（速度、线程、休息）
    [question_bank] 题库
    [homework]      作业
    [zhs]           智慧树特有
    [icve]          智慧职教特有

设置页读写都走这里；实际值仍然复用 zhs 的 AppSettings（字段更全，且已经过验证），
本模块只负责「找文件 + 存回去」。
"""

from __future__ import annotations

import configparser
from pathlib import Path
from typing import Any

# mooc-hub/app/backend/config.py → 项目根
ROOT = Path(__file__).resolve().parents[2]
CONFIG_PATH = ROOT / "config.ini"
STATE_DIR = ROOT / "state"
LOG_DIR = ROOT / "logs"

for _d in (STATE_DIR, LOG_DIR):
    _d.mkdir(parents=True, exist_ok=True)


def _fix_platform_paths() -> None:
    """两个平台原来的 paths.py 用 `parents[1]` 当项目根

    在各自项目里 parents[1] 正好是项目根；搬到 app/backend/platforms/ 之后
    会算成 app/backend/platforms，config/state/logs 就落错地方了。
    这里统一改成指向 mooc-hub 根目录。
    """
    try:
        from .platforms.zhs import paths as zp

        zp.project_dir = lambda: ROOT      # type: ignore[assignment]
        zp.bundle_dir = lambda: ROOT       # type: ignore[assignment]
    except Exception:  # noqa: BLE001,S110
        pass
    try:
        from .platforms.icve import paths as ip

        ip.project_dir = lambda: ROOT      # type: ignore[assignment]
        ip.bundle_dir = lambda: ROOT       # type: ignore[assignment]
    except Exception:  # noqa: BLE001,S110
        pass


_fix_platform_paths()


def load_settings(path: str | Path | None = None) -> Any:
    """读配置；缺失的段和键会用默认值补齐"""
    from .platforms.zhs.config import load

    cfg = Path(path) if path else CONFIG_PATH
    settings = load(cfg, project_dir=ROOT)
    settings.config_path = cfg
    return settings


def save_settings(settings: Any) -> Path:
    """把设置写回 config.ini

    逐行替换而不是用 configparser 整体重写——后者会把注释和分组顺序全弄丢。
    """
    cfg = Path(getattr(settings, "config_path", CONFIG_PATH))
    values: dict[tuple[str, str], str] = {
        ("common", "jobs"): str(settings.jobs),
        ("common", "speed"): f"{settings.speed:g}",
        ("common", "threshold"): f"{settings.threshold:g}",
        ("stealth", "rest_every"): str(settings.rest_every),
        ("homework", "require_all"): "true" if settings.homework_require_all else "false",
        ("homework", "threshold"): str(settings.homework_threshold),
        ("homework", "max_submit"): str(settings.homework_max_submit),
        ("question_bank", "enabled"): "true" if settings.qb_enabled else "false",
        ("question_bank", "url"): settings.qb_url,
    }

    if not cfg.exists():
        cfg.write_text("[common]\n\n[question_bank]\n\n[homework]\n", encoding="utf-8")
        return cfg

    lines = cfg.read_text(encoding="utf-8").splitlines()
    section = ""
    pending = dict(values)
    for i, line in enumerate(lines):
        s = line.strip()
        if s.startswith("[") and s.endswith("]"):
            section = s[1:-1].strip().lower()
            continue
        if s.startswith(";") or s.startswith("#") or "=" not in s:
            continue
        key = s.split("=", 1)[0].strip().lower()
        if (section, key) in pending:
            lines[i] = f"{key} = {pending.pop((section, key))}"

    # 没找到的键追加到对应段末尾
    for (sec, key), val in pending.items():
        if sec not in [x.strip()[1:-1].lower() for x in lines
                       if x.strip().startswith("[") and x.strip().endswith("]")]:
            lines.extend(["", f"[{sec}]"])
        lines.append(f"{key} = {val}")

    cfg.write_text("\n".join(lines) + "\n", encoding="utf-8")
    return cfg


def save_secret(cfg_path: str | Path, section: str, key: str, value: str) -> Path:
    """凭据写 state/secrets.ini（不进仓库）"""
    from .platforms.zhs.config import save_secret as _ss

    return _ss(cfg_path, section, key, value)


def read_ini(path: str | Path | None = None) -> configparser.ConfigParser:
    cp = configparser.ConfigParser(interpolation=None,
                                   inline_comment_prefixes=(";", "#"))
    cp.optionxform = str.lower  # type: ignore[assignment]
    p = Path(path) if path else CONFIG_PATH
    if p.exists():
        cp.read(p, encoding="utf-8")
    return cp
