"""终端输出：一块**固定大小**的屏幕，原地重画，绝不刷屏

## 为什么重写

旧版把「刷完一个课件」当事件行逐条打出来，88 个课件就是 88 行，再加状态行不停重画，
屏幕上滚成一片。这里改成：**屏幕上永远只有固定几行**，每次更新先擦掉旧的那块再画新的。

```
┌─ 固定区域（原地刷新，行数不变）──────────────
│ 总进度 [########....] 42/88  47.7%  已用 03:12  剩 ~03:40
│ W1 run  [#####...] 62.0% 2.3解锁专业能力…
│ W2 run  [##......] 21.4% 3.1认识职业世界…
│ W3 idle
│ W4 run  [#######.] 88.0% 4.1如何找到兴趣…
│ · 最近：4.2如何兑现兴趣.pptx 已完成
└──────────────────────────────────────────
```

技术上是 ANSI：`ESC[{n}A` 把光标移回上次画的第一行，`ESC[J` 清掉下面所有，
再写新内容。Windows 10+ 的 conhost 支持；万一不支持就退化成「每隔几秒打一行」
（有节流，不会刷屏）。

## 约定

- `dashboard()` 期间，`info/ok/warn/err` **不落到滚动历史**，只进「最近」槽位，
  屏幕高度不变；
- 重要的东西（报错、最终汇总）在 `dashboard()` 退出后一次性打印；
- 非 tty（重定向到文件）时完全不画框，改为每 `ICVE_PROGRESS_EVERY` 秒打一行摘要。
"""

from __future__ import annotations

import collections
import os
import shutil
import sys
import threading
import time
from contextlib import contextmanager
from typing import Any

_LOCK = threading.Lock()
_RECENT: "collections.deque[str]" = collections.deque(maxlen=3)
_STATUS: dict[str, dict[str, Any]] = {}
_ACTIVE = False
_SCREEN: "_Screen | None" = None

_C = {
    "reset": "\033[0m",
    "dim": "\033[2m",
    "red": "\033[31m",
    "green": "\033[32m",
    "yellow": "\033[33m",
    "blue": "\033[36m",
    "bold": "\033[1m",
}


def _want_color() -> bool:
    if os.environ.get("NO_COLOR") is not None:
        return False
    try:
        return bool(sys.stdout.isatty())
    except Exception:  # noqa: BLE001
        return False


_COLOR = _want_color()


def _c(text: str, color: str) -> str:
    if not _COLOR:
        return text
    return f"{_C.get(color, '')}{text}{_C['reset']}"


# ---------------------------------------------------------------- ANSI 支持


def _enable_vt() -> bool:
    """Windows 上显式打开 VT 处理；已经是 tty 且能写 ANSI 才算成功"""
    if os.name != "nt":
        try:
            return bool(sys.stdout.isatty())
        except Exception:  # noqa: BLE001
            return False
    try:
        import ctypes
        from ctypes import wintypes

        kernel32 = ctypes.windll.kernel32
        # 64 位必须声明 restype，否则 handle 被截成 int32，GetConsoleMode 直接失败
        kernel32.GetStdHandle.argtypes = [wintypes.DWORD]
        kernel32.GetStdHandle.restype = wintypes.HANDLE
        kernel32.GetConsoleMode.argtypes = [wintypes.HANDLE, ctypes.POINTER(wintypes.DWORD)]
        kernel32.GetConsoleMode.restype = wintypes.BOOL
        kernel32.SetConsoleMode.argtypes = [wintypes.HANDLE, wintypes.DWORD]
        kernel32.SetConsoleMode.restype = wintypes.BOOL

        handle = kernel32.GetStdHandle(-11)          # STD_OUTPUT_HANDLE
        mode = wintypes.DWORD()
        if not kernel32.GetConsoleMode(handle, ctypes.byref(mode)):
            return False
        ENABLE_VIRTUAL_TERMINAL_PROCESSING = 0x0004
        if not (mode.value & ENABLE_VIRTUAL_TERMINAL_PROCESSING):
            kernel32.SetConsoleMode(handle, mode.value | ENABLE_VIRTUAL_TERMINAL_PROCESSING)
        return True
    except Exception:  # noqa: BLE001
        return False


class _Screen:
    """固定区域的原地重画

    `lines` 记着上一次画了几行，下次先把光标移回那块的第一行再整块清掉。
    行数变了也不会留残影（`ESC[J` 清到屏幕末尾）。
    """

    def __init__(self, vt: bool) -> None:
        self.vt = vt
        self.drawn = 0

    def redraw(self, lines: list[str]) -> None:
        if not self.vt:
            return
        buf: list[str] = []
        if self.drawn:
            buf.append(f"\x1b[{self.drawn}A")     # 回到上次那块的第一行
        buf.append("\r\x1b[J")                    # 清到屏幕末尾
        for ln in lines:
            buf.append(ln + "\x1b[K\n")           # 每行自己清一次行尾
        if not lines:
            buf.append("")
        try:
            sys.stdout.write("".join(buf))
            sys.stdout.flush()
        except Exception:  # noqa: BLE001,S110
            pass
        self.drawn = len(lines)

    def finish(self) -> None:
        """收尾：块留在屏幕上，光标落到它下面一行"""
        if self.vt:
            try:
                sys.stdout.write("\n")
                sys.stdout.flush()
            except Exception:  # noqa: BLE001,S110
                pass
        self.drawn = 0

    def clear(self) -> None:
        if self.vt and self.drawn:
            try:
                sys.stdout.write(f"\x1b[{self.drawn}A\r\x1b[J")
                sys.stdout.flush()
            except Exception:  # noqa: BLE001,S110
                pass
        self.drawn = 0


# ---------------------------------------------------------------- 基础输出


def _emit(text: str) -> None:
    """普通输出。dashboard 期间只进「最近」槽，不滚屏。"""
    with _LOCK:
        active = _ACTIVE
        if active:
            _RECENT.append(text)
            return
    try:
        sys.stdout.write(text + "\n")
        sys.stdout.flush()
    except Exception:  # noqa: BLE001,S110
        pass


def say(text: str = "") -> None:
    _emit(text)


def rule(char: str = "-", width: int = 66) -> None:
    _emit(_c(char * width, "dim"))


def info(text: str) -> None:
    _emit(f"  {_c('·', 'blue')} {text}")


def ok(text: str) -> None:
    _emit(f"  {_c('[OK]', 'green')} {text}")


def warn(text: str) -> None:
    _emit(f"  {_c('[!!]', 'yellow')} {text}")


def err(text: str) -> None:
    _emit(f"  {_c('[ERR]', 'red')} {text}")


# ---------------------------------------------------------------- 每线程状态


def set_status(worker: str, **fields: Any) -> None:
    with _LOCK:
        _STATUS.setdefault(worker, {}).update(fields)


def clear_status(worker: str) -> None:
    with _LOCK:
        _STATUS.pop(worker, None)


# ---------------------------------------------------------------- 总进度

_PROGRESS: dict[str, Any] = {
    "total": 0,
    "ok": 0,
    "skip": 0,
    "fail": 0,
    "stopped": 0,
    "started": 0.0,
    "label": "",
    "durations": [],
    "risks": 0,
    "jobs": 1,
}


def progress_reset(total: int, label: str = "", jobs: int = 1) -> None:
    with _LOCK:
        _PROGRESS.update(
            total=int(total), ok=0, skip=0, fail=0, stopped=0,
            started=time.time(), label=label, durations=[], risks=0,
            jobs=max(1, int(jobs)),
        )


def progress_count(status: str, seconds: float = 0.0) -> None:
    with _LOCK:
        if status in _PROGRESS:
            _PROGRESS[status] += 1
        if status == "ok" and seconds > 0:
            _PROGRESS["durations"].append(float(seconds))
            del _PROGRESS["durations"][:-20]


def progress_risk(kind: str = "") -> int:
    with _LOCK:
        _PROGRESS["risks"] += 1
        return int(_PROGRESS["risks"])


def progress_done() -> int:
    with _LOCK:
        return int(_PROGRESS["ok"]) + int(_PROGRESS["skip"])


def _hms(seconds: float) -> str:
    seconds = max(0, int(seconds))
    h, rem = divmod(seconds, 3600)
    m, s = divmod(rem, 60)
    return f"{h}:{m:02d}:{s:02d}" if h else f"{m:02d}:{s:02d}"


def progress_line() -> str:
    with _LOCK:
        p = dict(_PROGRESS)
        p["durations"] = list(_PROGRESS["durations"])

    total = int(p["total"])
    if total <= 0:
        return ""
    done = int(p["ok"]) + int(p["skip"])
    pct = done * 100.0 / total
    # 学习通刷课脚本那种形状：一条粗条 + 百分比 + 计数 + 剩余
    width = _term_width()
    bar_len = max(12, min(28, width - 46))
    filled = max(0, min(bar_len, int(bar_len * done / total + 0.0001)))
    bar = "█" * filled + "░" * (bar_len - filled)

    elapsed = time.time() - (p["started"] or time.time())
    left = max(0, total - done)
    if left <= 0:
        eta = 0.0
    elif done:
        eta = elapsed / done * left
    elif p["durations"]:
        eta = sum(p["durations"]) / len(p["durations"]) * left / int(p["jobs"] or 1)
    else:
        eta = 0.0

    bits = [f"[{bar}] {pct:5.1f}%", f"{done}/{total}", f"已用 {_hms(elapsed)}"]
    bits.append(f"剩 ~{_hms(eta)}" if left else "全部完成")
    if p["fail"]:
        bits.append(f"失败 {p['fail']}")
    if p["risks"]:
        bits.append(f"风控 {p['risks']}")
    return "  ".join(bits)


def _term_width() -> int:
    try:
        return shutil.get_terminal_size((110, 24)).columns
    except Exception:  # noqa: BLE001
        return 110


def _worker_lines(width: int) -> list[str]:
    with _LOCK:
        items = [(k, dict(v)) for k, v in sorted(_STATUS.items())]
    lines: list[str] = []
    for worker, slot in items:
        pct = slot.get("pct")
        label = str(slot.get("label", ""))[: max(8, width - 34)]
        state = str(slot.get("state", ""))
        if pct is None:
            lines.append(f"  {_c(worker, 'dim')} {_c(state or 'idle', 'dim')} {label}")
            continue
        value = float(pct)
        bar_len = 10
        filled = max(0, min(bar_len, int(bar_len * value / 100)))
        bar = "█" * filled + "·" * (bar_len - filled)
        lines.append(
            f"  {_c(worker, 'blue')} {state}[{bar}]{value:>5.1f}% {label}"
        )
    return lines


def _screen_lines() -> list[str]:
    width = _term_width()
    lines: list[str] = []
    head = progress_line()
    if head:
        lines.append(_c(head, "bold"))
    lines.extend(_worker_lines(width))
    with _LOCK:
        recent = list(_RECENT)
    if recent:
        lines.append(_c("  " + recent[-1].strip()[: width - 4], "dim"))
    return lines


def _render_loop(stop: threading.Event, screen: _Screen, interval: float) -> None:
    while not stop.is_set():
        screen.redraw(_screen_lines())
        stop.wait(interval)
    # 留最后一块（用户要看到 100%），光标落到块下方，后面的汇总接着打
    screen.redraw(_screen_lines())
    screen.finish()


def _progress_key() -> tuple:
    """去重键：只看「实质性进展」，不看计时

    进度行里的「已用 00:03」每秒都在变，如果拿它当去重键，等于每 3 秒必打一行——
    跑两小时就是两千多行，还是刷屏。所以只认 完成数/总数/失败/风控。
    """
    with _LOCK:
        return (
            int(_PROGRESS["ok"]),
            int(_PROGRESS["skip"]),
            int(_PROGRESS["fail"]),
            int(_PROGRESS["stopped"]),
            int(_PROGRESS["risks"]),
            int(_PROGRESS["total"]),
        )


def _ticker_loop(stop: threading.Event, interval: float) -> None:
    """非 tty：只在**有实质进展**时打一行

    重定向到文件 / 被别的程序调用时用。8 个课件就打 8 行左右，不会堆成山。
    """
    last = None
    while not stop.wait(interval):
        key = _progress_key()
        if key == last:
            continue
        last = key
        line = progress_line()
        if not line:
            continue
        try:
            sys.stdout.write(line + "\n")
            sys.stdout.flush()
        except Exception:  # noqa: BLE001,S110
            pass


@contextmanager
def dashboard(enabled: bool = True, refresh: float = 0.25):
    """进入「固定区域」模式：屏幕上只有一块，原地更新

    - tty + 支持 ANSI → 每 `refresh` 秒擦掉重画一块，高度固定
    - 非 tty（重定向）→ 每 ICVE_PROGRESS_EVERY 秒打一行摘要
    - 都不做 → 什么都不画，只保留最终汇总
    """
    global _ACTIVE, _SCREEN
    stop = threading.Event()
    renderer: threading.Thread | None = None
    ticker: threading.Thread | None = None
    screen: _Screen | None = None

    try:
        is_tty = bool(sys.stdout.isatty())
    except Exception:  # noqa: BLE001
        is_tty = False
    vt = is_tty and _enable_vt() and enabled

    if vt:
        _ACTIVE = True
        screen = _Screen(True)
        _SCREEN = screen
        renderer = threading.Thread(
            target=_render_loop, args=(stop, screen, max(0.1, float(refresh))),
            name="screen", daemon=True,
        )
        renderer.start()
    elif enabled:
        # 非 tty，或 tty 但开不了 ANSI：低频打一行摘要（节流，不会刷屏）
        _ACTIVE = True
        try:
            every = float(os.environ.get("ICVE_PROGRESS_EVERY", "3") or 3)
        except ValueError:
            every = 3.0
        ticker = threading.Thread(
            target=_ticker_loop, args=(stop, max(5.0, every)), name="ticker", daemon=True,
        )
        ticker.start()

    try:
        yield
    finally:
        stop.set()
        if renderer is not None:
            renderer.join(timeout=3)
        if ticker is not None:
            ticker.join(timeout=3)
        _ACTIVE = False
        _SCREEN = None
        with _LOCK:
            pending = list(_RECENT)
            _RECENT.clear()
            _STATUS.clear()
        # 被压住的「最近事件」在这里一次性补出来，避免丢信息
        if pending and renderer is None:
            for text in pending[-6:]:
                _emit(text)


# ---------------------------------------------------------------- 一次性摘要


def flash(text: str) -> None:
    """在固定区域里临时显示一行（不占历史），用于"刚完成一个"这种即时反馈"""
    with _LOCK:
        _RECENT.append(text)
