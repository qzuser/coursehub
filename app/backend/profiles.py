"""多账号档案

## 为什么需要

原来一套 `config.ini` + 一个 `state/` 就是"一个人"。要多账号管理就得让
**配置 / 登录态 / 缓存** 全部跟着"当前档案"走。

## 目录长什么样

```
profiles/
  current.txt                 ← 只有一行：当前是哪个档案（目录名）
  叶嘉哲/
    profile.json              ← 显示名、创建时间、备注
    config.ini                ← 这个人的倍速/线程/题库
    state/
      cookies.json            ← 智慧树
      session.json            ← 智慧职教
      chaoxing_cookies.txt    ← 学习通
      daily.json / device.json / ...
  bob/
    ...
```

整个 `profiles/` 都在 .gitignore 里——里面是真实凭据。

## 对上层怎么透明

`backend/config.py` 的 `load_settings()` 把 `project_dir` 指向当前档案目录，
而 zhs 的 `AppSettings.state_dir` 就是 `project_dir / "state"`，
所以换档案 = 换登录态，其余代码一行不用改。

icve 和 chaoxing 同理：前者读自己的 `paths.project_dir()`（被
`_fix_platform_paths()` 改成档案目录），后者在 `_bind_cookie_path()` 里显式取。
"""

from __future__ import annotations

import json
import re
import shutil
import sys
import time
from dataclasses import dataclass
from pathlib import Path


def _root() -> Path:
    """档案放哪

    打包成 exe 后 `__file__` 在 PyInstaller 的临时解包目录里（每次启动都变、
    退出就删），绝不能往那儿写账号数据 —— 用 exe 所在目录。
    这里不能从 config.py 借 ROOT：config 反过来要 import profiles，会循环。
    """
    if getattr(sys, "frozen", False):
        return Path(sys.executable).resolve().parent
    return Path(__file__).resolve().parents[2]


ROOT = _root()
PROFILES_DIR = ROOT / "profiles"
CURRENT_FILE = PROFILES_DIR / "current.txt"
DEFAULT_SLUG = "default"

_BAD_CHARS = re.compile(r'[<>:"/\\|?*\x00-\x1f]')


@dataclass(frozen=True)
class Profile:
    slug: str            # 目录名（安全字符）
    name: str            # 显示名
    dir: Path
    created: float

    @property
    def config_path(self) -> Path:
        return self.dir / "config.ini"

    @property
    def state_dir(self) -> Path:
        return self.dir / "state"

    @property
    def label(self) -> str:
        return self.name or self.slug


def _safe_slug(name: str) -> str:
    """把用户输入变成安全的目录名

    中文可以直接当目录名（Windows 支持），只挡掉路径分隔符和控制字符。
    """
    s = _BAD_CHARS.sub("", (name or "").strip()).strip(". ")
    s = re.sub(r"\s+", "_", s)
    return s[:40] or "profile"


def _unique_slug(base: str) -> str:
    slug = base
    i = 2
    while (PROFILES_DIR / slug).exists():
        slug = f"{base}_{i}"
        i += 1
    return slug


# ---------------------------------------------------------------- 读


def list_profiles() -> list[Profile]:
    """所有档案，按创建时间排"""
    if not PROFILES_DIR.exists():
        return []
    out: list[Profile] = []
    for d in PROFILES_DIR.iterdir():
        if not d.is_dir():
            continue
        meta = d / "profile.json"
        name, created = d.name, d.stat().st_mtime
        if meta.exists():
            try:
                data = json.loads(meta.read_text(encoding="utf-8"))
                name = str(data.get("name") or d.name)
                created = float(data.get("created") or created)
            except Exception:  # noqa: BLE001,S110
                pass
        out.append(Profile(slug=d.name, name=name, dir=d, created=created))
    return sorted(out, key=lambda p: p.created)


def current_slug() -> str:
    """当前档案名；没有就建一个 default"""
    if CURRENT_FILE.exists():
        slug = CURRENT_FILE.read_text(encoding="utf-8").strip()
        if slug and (PROFILES_DIR / slug).is_dir():
            return slug
    # 还没有任何档案 → 自动建 default
    prof = create("默认账号", slug=DEFAULT_SLUG, activate=True)
    return prof.slug


def current() -> Profile:
    slug = current_slug()
    for p in list_profiles():
        if p.slug == slug:
            return p
    prof = create("默认账号", slug=slug, activate=True)
    return prof


def get(slug: str) -> Profile | None:
    for p in list_profiles():
        if p.slug == slug:
            return p
    return None


# ---------------------------------------------------------------- 写


def create(name: str, slug: str = "", activate: bool = False) -> Profile:
    """新建档案（目录 + 空 config + state/）"""
    PROFILES_DIR.mkdir(parents=True, exist_ok=True)
    base = slug or _safe_slug(name)
    if (PROFILES_DIR / base).exists():
        base = _unique_slug(base)
    d = PROFILES_DIR / base
    (d / "state").mkdir(parents=True, exist_ok=True)

    created = time.time()
    (d / "profile.json").write_text(
        json.dumps({"name": name or base, "created": created},
                   ensure_ascii=False, indent=2),
        encoding="utf-8",
    )

    # 从上一份配置抄个底（倍速/线程这些不必每次重填）
    cfg = d / "config.ini"
    if not cfg.exists():
        try:
            from .config import DEFAULT_INI

            cfg.write_text(DEFAULT_INI, encoding="utf-8")
        except Exception:  # noqa: BLE001,S110
            cfg.write_text("[common]\n", encoding="utf-8")

    if activate:
        activate_profile(base)
    return Profile(slug=base, name=name or base, dir=d, created=created)


def activate_profile(slug: str) -> None:
    """切到某个档案（只改 current.txt，会话要自己重建）"""
    PROFILES_DIR.mkdir(parents=True, exist_ok=True)
    CURRENT_FILE.write_text(slug, encoding="utf-8")


def rename(slug: str, new_name: str) -> bool:
    prof = get(slug)
    if prof is None or not new_name.strip():
        return False
    meta = prof.dir / "profile.json"
    created = prof.created
    meta.write_text(json.dumps({"name": new_name.strip(), "created": created},
                               ensure_ascii=False, indent=2), encoding="utf-8")
    return True


def delete(slug: str) -> bool:
    """删档案（连带登录态和配置）

    不允许删最后一个，也不允许删当前正在用的——先切走再删。
    """
    prof = get(slug)
    if prof is None:
        return False
    if len(list_profiles()) <= 1:
        return False
    if slug == current_slug():
        return False
    shutil.rmtree(prof.dir, ignore_errors=True)
    return True


# ---------------------------------------------------------------- 迁移


def migrate_legacy() -> str | None:
    """把老的「一套 config.ini + 一个 state/」搬进 profiles/

    返回迁移到的档案名；没搬返回 None。
    只在 profiles/ 里还没有任何档案时动手（避免重复搬）。
    """
    if PROFILES_DIR.exists():
        existing = [d for d in PROFILES_DIR.iterdir() if d.is_dir()]
        if existing:
            return None

    old_cfg = ROOT / "config.ini"
    old_state = ROOT / "state"
    if not old_cfg.exists() and not (old_state.exists() and any(old_state.iterdir())):
        return None

    prof = create("默认账号", slug=DEFAULT_SLUG, activate=True)
    try:
        if old_cfg.exists():
            shutil.copy2(old_cfg, prof.config_path)
        if old_state.exists():
            prof.state_dir.mkdir(parents=True, exist_ok=True)
            for f in old_state.iterdir():
                if f.is_file():
                    shutil.copy2(f, prof.state_dir / f.name)
    except Exception:  # noqa: BLE001,S110
        pass
    activate_profile(prof.slug)
    return prof.label


def has_login(slug: str) -> dict[str, bool]:
    """这个档案里哪些平台有登录态（给界面显示小圆点用）"""
    prof = get(slug)
    if prof is None:
        return {"zhs": False, "icve": False, "chaoxing": False}
    st = prof.state_dir
    zhs = (st / "cookies.json").exists()
    icve = (st / "session.json").exists() or (st / "mooc_token.json").exists()
    cx = (st / "chaoxing_cookies.txt").exists()
    # icve 的 token 也可能落在 config.ini 的 [auth] 段
    if not icve and prof.config_path.exists():
        try:
            txt = prof.config_path.read_text(encoding="utf-8")
            icve = bool(re.search(r"(?m)^\s*(token|sso_token)\s*=\s*\S+", txt))
        except Exception:  # noqa: BLE001,S110
            pass
    return {"zhs": zhs, "icve": icve, "chaoxing": cx}
