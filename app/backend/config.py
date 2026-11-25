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

import sys
from pathlib import Path
from typing import Any


def _root() -> Path:
    """配置 / state / logs 的落点

    源码运行：app/backend/config.py → 往上三层就是项目根
    打包成 exe：`__file__` 在 PyInstaller 的临时解包目录里，那个目录每次启动都变、
                     退出就删，绝不能往里写东西 —— 改用 exe 所在目录。
    """
    if getattr(sys, "frozen", False):
        return Path(sys.executable).resolve().parent
    return Path(__file__).resolve().parents[2]


ROOT = _root()
# 这些不再是常量：多账号之后，配置 / 登录态 / 日志都跟着「当前档案」走。
# 用函数而不是常量，是因为 `from .config import CONFIG_PATH` 在导入时就绑死了，
# 切档案之后它不会变——这是最容易埋的坑。
def config_path() -> Path:
    from .profiles import current

    return current().config_path


def state_dir() -> Path:
    from .profiles import current

    d = current().state_dir
    d.mkdir(parents=True, exist_ok=True)
    return d


def log_dir() -> Path:
    from .profiles import current

    d = current().dir / "logs"
    d.mkdir(parents=True, exist_ok=True)
    return d


def global_log_dir() -> Path:
    """崩溃日志落这里（不分档案，切档案崩了也能看到）"""
    d = ROOT / "logs"
    d.mkdir(parents=True, exist_ok=True)
    return d


def _fix_platform_paths() -> None:
    """两个平台原来的 paths.py 用 `parents[1]` 当项目根

    在各自项目里 parents[1] 正好是项目根；搬到 app/backend/platforms/ 之后
    会算成 app/backend/platforms，config/state/logs 就落错地方了。
    这里统一改成指向 CourseHub 根目录。
    """
    def _pd() -> Path:
        return config_path().parent       # 当前档案目录

    try:
        from .platforms.zhs import paths as zp

        zp.project_dir = _pd                # type: ignore[assignment]
        zp.bundle_dir = lambda: ROOT        # type: ignore[assignment]
    except Exception:  # noqa: BLE001,S110
        pass
    try:
        from .platforms.icve import paths as ip

        ip.project_dir = _pd                # type: ignore[assignment]
        ip.bundle_dir = lambda: ROOT        # type: ignore[assignment]
    except Exception:  # noqa: BLE001,S110
        pass


_fix_platform_paths()


DEFAULT_INI = """[common]
jobs = 1
speed = 2.0
threshold = 0.91
delay = 0.4
stagger = 2.0
unblock_wait = 900

[stealth]
adaptive = true
rest_every = 6
rest_seconds = 15-30
night_off = false
night_from = 0
night_to = 6
max_per_day = 0
device_tag = zhs

[ai]
learn_optional = true
video_threshold = 90

[homework]
enable = false
threshold = 100
max_submit = 2
require_all = true

[plats]
; 分平台参数（留空 = 跟随 [common]）
; 智慧树怕并发不怕倍速，学习通反过来，所以这里分开配
zhs_speed = 2.0
zhs_jobs = 1
icve_speed = 1.0
icve_jobs = 3
chaoxing_speed = 1.0
chaoxing_jobs = 4

[chaoxing]
; 学习通账号（密码请放 state/secrets.ini，不要写在这里）
username =
password =

[question_bank]
enabled = true
token =
url = https://tk.enncy.cn/query

[output]
verbose = false
color = true
"""


def ensure_config() -> Path:
    """当前档案还没有 config.ini 就落一份（用户能直接改）"""
    cfg = config_path()
    if not cfg.exists():
        cfg.parent.mkdir(parents=True, exist_ok=True)
        cfg.write_text(DEFAULT_INI, encoding="utf-8")
    state_dir()          # 顺手把 state/ 建出来
    log_dir()
    return cfg


def load_settings(path: str | Path | None = None) -> Any:
    """读配置；缺失的段和键会用默认值补齐"""
    from .platforms.zhs.config import load

    cfg = Path(path) if path else config_path()
    # project_dir 指向档案目录 —— zhs 的 state_dir 就是 project_dir/"state"，
    # 这样换档案等于换登录态，下游代码不用改
    settings = load(cfg, project_dir=cfg.parent)
    settings.config_path = cfg
    return settings


def save_settings(settings: Any) -> Path:
    """把设置写回 config.ini

    逐行替换而不是用 configparser 整体重写——后者会把注释和分组顺序全弄丢。
    """
    cfg = Path(getattr(settings, "config_path", None) or config_path())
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
    # 分平台参数：每项都写，空字符串表示「跟随 [common]」
    for plat in ("zhs", "icve", "chaoxing"):
        sp = settings.plat_speed.get(plat)
        jb = settings.plat_jobs.get(plat)
        values[("plats", f"{plat}_speed")] = f"{sp:g}" if sp else ""
        values[("plats", f"{plat}_jobs")] = str(jb) if jb else ""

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
