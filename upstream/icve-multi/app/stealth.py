"""风控应对：把「像不像人」这件事做成旋钮

智慧职教（ICVE）判脚本，看的也是节奏。它没有知到那种 `-10` 错误码，
拒绝的方式更直白：接口回 `非开课时间`、`操作过于频繁`、HTTP 429/500，
或者干脆让某门课整课"学不进去"。这里把它们当风控信号处理。

| 现象 | 这里怎么对付 |
|---|---|
| 同一课件心跳连发被限流 | `delay` 抖动（0.85~1.30 倍）+ 自适应压并发 |
| 一口气刷几十个课件 | 每 N 个课件长休息 |
| 凌晨三点还在学 | `night_off`：0~6 点不刷 |
| 一天顶满 | `max_per_day` 每日上限 |

撞到一次风控：并发 -1、间隔 ×1.6；连着撞压到 1 路；冷却 3 分钟没再撞才慢慢放回。
"""

from __future__ import annotations

import random
import threading
import time
from contextlib import contextmanager
from typing import Any

# ---------------------------------------------------------------- 全局单例
#
# loguru 的 watcher 是模块级回调，拿不到 run_tasks 里的局部对象，
# 所以当前生效的 Governor 挂在这里。

CURRENT: "Governor | None" = None

# 日志里出现这些就说明平台在拦你（ICVE 的原话）
_MARKERS = {
    "非开课时间": "closed",          # 整课闸门，学不进去
    "操作过于频繁": "rate_limit",     # 限流
    "请求过于频繁": "rate_limit",
    "验证码": "captcha",
    "429": "rate_limit",
    "code=500": "server_500",        # 附件类课件必回 500
}


def set_current(gov: "Governor | None") -> None:
    global CURRENT
    CURRENT = gov


def on_log(text: str) -> None:
    """loguru sink：从日志里认出风控信号，交给当前 Governor"""
    for marker, kind in _MARKERS.items():
        if marker in text:
            gov = CURRENT
            if gov is not None:
                gov.note_risk(kind)
            break


# ---------------------------------------------------------------- Governor


class Governor:
    """控制同时有几路在播，以及两次上报之间歇多久"""

    def __init__(
        self,
        jobs: int,
        adaptive: bool = True,
        base_delay: float = 0.4,
        min_delay: float = 0.3,
        max_delay: float = 8.0,
        cool_down: float = 180.0,
    ) -> None:
        self.base_jobs = max(1, int(jobs))
        self.limit = self.base_jobs
        self.adaptive = adaptive
        self.base_delay = max(0.0, float(base_delay))
        self.min_delay = max(0.0, float(min_delay))
        self.max_delay = max(self.base_delay, float(max_delay))
        self.cool_down = float(cool_down)

        self.delay = self.base_delay
        self.active = 0
        self.risks = 0
        self.oks = 0
        self._last_risk = 0.0
        self._cond = threading.Condition()

    # ------------------------------------------------------------ 并发闸门
    @contextmanager
    def slot(self):
        """占一路并发；撞过限流之后这里会把多余的线程挡在门外"""
        with self._cond:
            while self.active >= self.limit:
                self._cond.wait(timeout=5.0)
            self.active += 1
        try:
            yield
        finally:
            with self._cond:
                self.active -= 1
                self._cond.notify_all()

    # ------------------------------------------------------------ 风控反馈
    def note_risk(self, kind: str = "") -> None:
        """撞一次风控：压并发 + 拉长间隔"""
        with self._cond:
            self.risks += 1
            self._last_risk = time.time()
            if not self.adaptive:
                self._cond.notify_all()
                return
            if kind in ("rate_limit", "captcha", "server_500"):
                if self.limit > 1:
                    self.limit -= 1
                self.delay = min(self.max_delay, max(self.base_delay, self.delay) * 1.6 + 0.5)
            elif kind == "closed":
                # 整课被拒：别再往里砸请求了
                self.delay = min(self.max_delay, self.delay * 1.3 + 0.3)
            self._cond.notify_all()

    def note_ok(self) -> None:
        """刷完一条：冷却期过了、风控没再出现，就一点点把并发放回去"""
        with self._cond:
            self.oks += 1
            if not self.adaptive:
                return
            idle = time.time() - self._last_risk
            if (
                self.limit < self.base_jobs
                and self.oks % 5 == 0
                and (self._last_risk == 0.0 or idle >= self.cool_down)
            ):
                self.limit += 1
                self.delay = max(self.min_delay, self.delay * 0.8)
            self._cond.notify_all()

    # ------------------------------------------------------------ 上报间隔
    def sleep_between(self) -> None:
        """两条任务之间歇一下；间隔带抖动，不是固定值"""
        wait = max(0.0, self.delay) * random.uniform(0.85, 1.30)
        if wait:
            time.sleep(wait)

    def describe(self) -> str:
        parts = [f"并发 {self.limit}/{self.base_jobs}", f"间隔 {self.delay:.1f}s"]
        if self.risks:
            parts.append(f"风控 {self.risks} 次")
        return "、".join(parts)


# ---------------------------------------------------------------- 休息 / 作息


def parse_range(text: str, default: tuple[float, float] = (15.0, 30.0)) -> tuple[float, float]:
    """"15-30" / "90" -> (lo, hi)"""
    raw = str(text or "").strip()
    if not raw:
        return default
    try:
        if "-" in raw:
            lo, hi = raw.split("-", 1)
            return (max(0.0, float(lo)), max(0.0, float(hi)))
        one = float(raw)
        return (max(0.0, one), max(0.0, one))
    except ValueError:
        return default


def rest_seconds(text: str) -> float:
    lo, hi = parse_range(text)
    return random.uniform(min(lo, hi), max(lo, hi))


def night_blocked(hour: int, start: int = 0, end: int = 6) -> bool:
    """现在是"人应该睡觉"的时段吗（跨零点也支持）"""
    if start == end:
        return False
    if start < end:
        return start <= hour < end
    return hour >= start or hour < end


# ---------------------------------------------------------------- 每日上限


class DailyQuota:
    """state/daily.json 记今天刷了几条，防止一天顶到 -9"""

    def __init__(self, path: Any, limit: int = 0) -> None:
        self.path = path
        self.limit = max(0, int(limit))
        self.count = 0
        self.load()

    def _today(self) -> str:
        return time.strftime("%Y-%m-%d")

    def load(self) -> None:
        import json

        try:
            data = json.loads(self.path.read_text(encoding="utf-8"))
        except Exception:  # noqa: BLE001
            data = {}
        if data.get("date") == self._today():
            self.count = int(data.get("count") or 0)

    def save(self) -> None:
        import json

        try:
            self.path.write_text(
                json.dumps({"date": self._today(), "count": self.count}, ensure_ascii=False),
                encoding="utf-8",
            )
        except Exception:  # noqa: BLE001,S110
            pass

    def add(self, n: int = 1) -> None:
        self.count += n
        self.save()

    def exhausted(self) -> bool:
        return bool(self.limit) and self.count >= self.limit

    def describe(self) -> str:
        if not self.limit:
            return "不限"
        return f"今天 {self.count}/{self.limit}"


# ---------------------------------------------------------------- 上报载荷里的设备标识
#
# zhs 给的 sdsew（XOR 编码的事件串）最后一个字段是 `<账号uuid>zhs`：
#     raw_ev[9] = self._session.uuid + "zhs"
# 服务器解码后一眼就能按 "zhs" 后缀把这批账号归成一堆。这里把它换成每账号一份的随机标识，
# 存在 state\device.json 里，跨次运行保持不变（中途变才会显得可疑）。

DEVICE_FILE = "device.json"


def device_tag(account: str, mode: str = "auto", state_dir: Any = None) -> str:
    """返回要拼在 uuid 后面的标识

    mode = "zhs"   保持上游原状（"zhs"）
    mode = "auto"  每账号一份、持久化在 state/device.json 的随机 9 位
    其它           原样当成自定义字符串
    """
    mode = (mode or "auto").strip()
    if mode == "zhs":
        return "zhs"
    if mode and mode not in ("auto",):
        return mode

    import json
    from pathlib import Path

    try:
        path = Path(state_dir or ".") / DEVICE_FILE
        data = json.loads(path.read_text(encoding="utf-8")) if path.exists() else {}
    except Exception:  # noqa: BLE001
        return "zhs"
    if not isinstance(data, dict):
        data = {}
    tag = str(data.get(account) or "")
    if not tag:
        tag = "".join(random.choice("0123456789abcdef") for _ in range(9))
        data[account] = tag
        try:
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(json.dumps(data, ensure_ascii=False, indent=2), encoding="utf-8")
        except Exception:  # noqa: BLE001,S110
            pass
    return tag


def install_device_tag(mode: str = "auto", state_dir: Any = None) -> bool:
    """把 zhs 上报事件串里的 `zhs` 后缀换掉；只打一次补丁"""
    try:
        import zhs.zhidao.video as _video
    except Exception:  # noqa: BLE001
        return False
    # 始终包住"真正的原版"，重复安装 / 换模式都不会叠罗汉
    original = getattr(_video, "_zhs_multi_tag_original", None) or _video.encode_ev
    _video._zhs_multi_tag_original = original  # type: ignore[attr-defined]

    def patched(data, key="zzpttjd"):  # noqa: ANN001, ANN202
        try:
            if isinstance(data, (list, tuple)) and data and isinstance(data[-1], str):
                last = data[-1]
                if last.endswith("zhs"):
                    base = last[:-3]
                    data = list(data[:-1]) + [base + device_tag(base, mode, state_dir)]
        except Exception:  # noqa: BLE001
            pass
        return original(data, key)

    _video.encode_ev = patched  # type: ignore[assignment]
    return True
