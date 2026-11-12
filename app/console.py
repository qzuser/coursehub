"""终端输出：颜色、事件行、一行总进度

设计取舍：
- 事件行（刷完一个课件、报错）逐条打印，带层级缩进；
- **总进度**合成一行原地刷新（tty），不是 tty 就每 30 秒打一行；
- 所有输出走同一把锁，多线程不会互相撕行。
"""

from __future__ import annotations

import os
import sys
import threading
import time
from contextlib import contextmanager
from typing import Any

_LOCK = threading.Lock()
_EVENTS: list[str] = []
_STATUS: dict[str, dict[str, Any]] = {}
_ACTIVE = False

_C = {
    "reset": "\033[0m",
    "dim": "\033[2m",
    "red": "\033[31m",
    "green": "\033[32m",
    "yellow": "\033[33m",
    "blue": "\033[36m",
    "bold": "\033[1m",
}
_COLOR = sys.stdout.isatty() and os.environ.get("NO_COLOR") is None


def _c(text: str, color: str) -> str:
    if not _COLOR:
        return text
    return f"{_C.get(color, '')}{text}{_C['reset']}"


def _emit(text: str) -> None:
    with _LOCK:
        if _ACTIVE:
            _EVENTS.append(text)
            return
    sys.stdout.write(text + "\n")
    sys.stdout.flush()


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
    bar_len = 12
    filled = max(0, min(bar_len, int(bar_len * done / total + 0.0001)))
    bar = "#" * filled + "." * (bar_len - filled)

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

    bits = [f"总进度 [{bar}] {done}/{total} {pct:5.1f}%", f"已用 {_hms(elapsed)}"]
    bits.append(f"剩 ~{_hms(eta)}" if left else "全部完成")
    if p["fail"]:
        bits.append(f"失败 {p['fail']}")
    if p["stopped"]:
        bits.append(f"中止 {p['stopped']}")
    if p["risks"]:
        bits.append(f"风控 {p['risks']} 次")
    return "  ".join(bits)


def _term_width() -> int:
    import shutil

    return shutil.get_terminal_size((120, 24)).columns


def _render_status() -> str:
    parts: list[str] = []
    for worker in sorted(_STATUS):
        slot = _STATUS[worker]
        pct = slot.get("pct")
        label = slot.get("label", "")
        state = slot.get("state", "")
        if pct is None:
            parts.append(f"{worker}:{state or 'idle'}")
        else:
            value = float(pct)
            bar_len = 8
            filled = max(0, min(bar_len, int(bar_len * value / 100)))
            bar = "#" * filled + "." * (bar_len - filled)
            parts.append(f"{worker}:{state}[{bar}]{value:>5.1f}% {label}")
    head = progress_line()
    body = " | ".join(parts)
    if not head:
        return body
    if not body:
        return head
    try:
        width = _term_width()
    except Exception:  # noqa: BLE001
        width = 0
    line = head + " | " + body
    if width and len(line) > width - 1:
        room = width - 1 - len(head) - 3
        line = head + " | " + body[:room] if room > 12 else head
    return line


def _render_loop(stop: threading.Event) -> None:
    last_len = 0
    while not stop.is_set():
        with _LOCK:
            lines = list(_EVENTS)
            _EVENTS.clear()
            status = _render_status()
        out: list[str] = []
        for line in lines:
            out.append("\r" + " " * last_len + "\r" + line)
        if status:
            out.append("\r" + " " * last_len + "\r" + status[: last_len + 200])
            last_len = len(status)
        if out:
            sys.stdout.write("\n".join(out))
            sys.stdout.flush()
        time.sleep(0.35)
    with _LOCK:
        lines = list(_EVENTS)
        _EVENTS.clear()
    for line in lines:
        sys.stdout.write("\r" + " " * (last_len + 1) + "\r" + line + "\n")
    if last_len:
        sys.stdout.write("\r" + " " * (last_len + 1) + "\r")
    sys.stdout.flush()


def _ticker_loop(stop: threading.Event, interval: float) -> None:
    while not stop.wait(interval):
        line = progress_line()
        if line:
            _emit(line)


@contextmanager
def dashboard(enabled: bool = True):
    """开总览：tty 原地刷新，非 tty 定时打一行"""
    global _ACTIVE
    use_dash = enabled and (sys.stdout.isatty() or os.environ.get("ICVE_DASH") == "1")
    stop = threading.Event()
    renderer: threading.Thread | None = None
    ticker: threading.Thread | None = None

    if use_dash:
        _ACTIVE = True
        renderer = threading.Thread(target=_render_loop, args=(stop,), name="dash", daemon=True)
        renderer.start()
    elif enabled:
        try:
            every = float(os.environ.get("ICVE_PROGRESS_EVERY", "30") or 30)
        except ValueError:
            every = 30.0
        ticker = threading.Thread(
            target=_ticker_loop, args=(stop, max(5.0, every)), name="progress", daemon=True
        )
        ticker.start()
    try:
        yield
    finally:
        stop.set()
        if renderer is not None:
            renderer.join(timeout=2)
        if ticker is not None:
            ticker.join(timeout=2)
            line = progress_line()
            if line:
                say(line)
        _ACTIVE = False
        with _LOCK:
            _STATUS.clear()
            _EVENTS.clear()
