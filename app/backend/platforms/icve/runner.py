"""并发刷课件

一颗任务 = 一个课件（leaf cell）。每个 worker 独占一个 `Client`（各自一份 token 头和
httpx 连接池），共享的是只读的课件模型 + 统计 + 输出锁。

为什么要独立 client：三个域的 token 头是挂在 client 上的，多线程共用一个对象会互相改写
`Authorization`（资源库域会覆盖主域），换着换着 401。
"""

from __future__ import annotations

import math
import queue
import random
import threading
import time
from dataclasses import dataclass, field
from datetime import datetime
from typing import Any, Callable

from . import stealth
from .client import Cell, Client, Course
from .config import Settings
from .console import (
    clear_status,
    info,
    ok,
    progress_count,
    progress_reset,
    progress_risk,
    rule,
    say,
    set_status,
    warn,
)


@dataclass
class Outcome:
    cell: Cell
    status: str          # ok / skip / fail / stopped
    detail: str = ""
    seconds: float = 0.0
    beats: int = 0


@dataclass
class Summary:
    total: int = 0
    done: int = 0
    skipped: int = 0
    failed: int = 0
    stopped: int = 0
    seconds: float = 0.0
    outcomes: list[Outcome] = field(default_factory=list)
    stop_reason: str = ""


class Worker:
    """一个 worker 一个 client，负责把单个课件的心跳流打完"""

    def __init__(self, settings: Settings, token: str, sso: str,
                 on_beat: Callable[[float, float], None] | None = None) -> None:
        self.s = settings
        self.client = Client(settings)
        self.client.token = token
        self.client.sso_token = sso
        if token:
            self.client.http.headers["Authorization"] = f"Bearer {token}"
        self.on_beat = on_beat
        self._mooc_api: tuple[str, str, str] | None = None

    def login(self) -> bool:
        return self.client.login()

    # ------------------------------------------------------------ 单课件
    def brush(self, cell: Cell) -> Outcome:
        started = time.time()
        if cell.skippable:
            return Outcome(cell, "skip", cell.skippable, 0.0, 0)
        if cell.done and not self.s.force:
            return Outcome(cell, "skip", "已完成", 0.0, 0)

        total = float(cell.total_sec or 1.0)
        if cell.is_image:
            plan = [1.0]
        else:
            step = max(1.0, float(self.s.step))
            n = max(1, int(math.ceil(total / step)))
            plan = []
            pos = 0.0
            for i in range(n):
                pos = total if i == n - 1 else min(total, pos + step)
                plan.append(pos)

        beats = 0
        for pos in plan:
            if self._beat(cell, pos, total):
                beats += 1
                if self.on_beat is not None:
                    try:
                        self.on_beat(pos, total)
                    except Exception:  # noqa: BLE001,S110
                        pass
            else:
                # 失败先别急着判死：限流是瞬时的，退一步重试一次
                time.sleep(1.5)
                if self._beat(cell, pos, total):
                    beats += 1
                else:
                    msg = self.client.last_error or "心跳被拒"
                    if "非开课时间" in msg:
                        return Outcome(cell, "stopped", msg, time.time() - started, beats)
                    return Outcome(cell, "fail", msg, time.time() - started, beats)
            if self.s.delay:
                time.sleep(self.s.delay * random.uniform(0.85, 1.30))

        # 回读确认
        speed = 100.0
        if self.s.verify and cell.course.kind == "spoc":
            try:
                _used, speed = self.client.spoc_progress(cell)
            except Exception:  # noqa: BLE001
                speed = 100.0
        cell.speed = max(cell.speed, speed)
        status = "ok" if cell.speed >= self.s.threshold else "fail"
        detail = "" if status == "ok" else f"回读进度只有 {cell.speed:.0f}%"
        return Outcome(cell, status, detail, time.time() - started, beats)

    def _beat(self, cell: Cell, pos: float, total: float) -> bool:
        kind = cell.course.kind
        if kind == "spoc":
            return self.client.spoc_beat(cell, pos, total)
        if kind == "mooc":
            return self.client.mooc_beat(cell, pos, total)
        return self.client.zyk_beat(cell, pos, total)

    def close(self) -> None:
        self.client.close()


# ---------------------------------------------------------------- 编排


def run_cells(settings: Settings, token: str, sso: str, cells: list[Cell],
              jobs: int | None = None, stop_event: threading.Event | None = None) -> Summary:
    summary = Summary(total=len(cells), stop_reason="")
    if not cells:
        return summary

    jobs = max(1, min(int(jobs or settings.jobs), len(cells)))
    gov = stealth.Governor(
        jobs,
        adaptive=settings.adaptive,
        base_delay=settings.delay,
        min_delay=min(0.05, settings.delay) if settings.delay else 0.0,
    )
    stealth.set_current(gov)
    quota = stealth.DailyQuota(settings.state_dir / "daily.json", settings.max_per_day)

    pending = [c for c in cells if (not c.done and not c.skippable) or settings.force]
    progress_reset(len(cells), jobs=jobs)
    # 先给"不用刷的"记账：已完成的 + 作业/测验/讨论这类没有心跳口径的
    for c in cells:
        if settings.force:
            continue
        if c.done or c.skippable:
            progress_count("skip", 0.0)
            summary.skipped += 1
            summary.outcomes.append(
                Outcome(c, "skip", "已完成" if c.done else c.skippable, 0.0, 0)
            )

    if not pending:
        ok(f"全部完成：{len(cells)} 个课件都已达标")
        return summary

    q: queue.Queue[Cell | None] = queue.Queue()
    for c in pending:
        q.put(c)
    deadline = (time.time() + settings.limit * 60) if settings.limit else 0.0
    stop = stop_event if stop_event is not None else threading.Event()
    internal_stop = threading.Event()

    def should_stop() -> bool:
        return stop.is_set() or internal_stop.is_set()

    lock = threading.Lock()
    rest_lock = threading.Lock()
    state = {"rest_done": 0, "stop_reason": ""}

    def record(o: Outcome) -> None:
        with lock:
            summary.outcomes.append(o)
            if o.status == "ok":
                summary.done += 1
            elif o.status == "skip":
                summary.skipped += 1
            elif o.status == "stopped":
                summary.stopped += 1
            else:
                summary.failed += 1
        progress_count(o.status, o.seconds)

    def worker_loop(no: int) -> None:
        name = f"W{no}"
        w = Worker(settings, token, sso)
        if not w.login():
            with lock:
                state["stop_reason"] = w.client.last_error or "登录态失效"
            internal_stop.set()
            return
        while not should_stop():
            if deadline and time.time() > deadline:
                with lock:
                    state["stop_reason"] = f"到了时间上限（{settings.limit} 分钟）"
                internal_stop.set()
                break
            if quota.exhausted():
                with lock:
                    state["stop_reason"] = f"到了每日上限（{settings.max_per_day} 个课件）"
                internal_stop.set()
                break
            try:
                cell = q.get_nowait()
            except queue.Empty:
                break
            if cell is None:
                break

            set_status(name, label=cell.label[:20], state="run  ", pct=0)
            def on_beat(pos: float, total: float, _n=name) -> None:
                pct = 0.0 if total <= 0 else min(100.0, pos * 100.0 / total)
                set_status(_n, pct=pct)

            w.on_beat = on_beat
            try:
                with gov.slot():
                    outcome = w.brush(cell)
            except Exception as exc:  # noqa: BLE001
                outcome = Outcome(cell, "fail", f"{type(exc).__name__}: {exc}", 0.0, 0)
            clear_status(name)
            record(outcome)

            if outcome.status == "stopped":
                with lock:
                    state["stop_reason"] = outcome.detail or "平台拒绝"
                internal_stop.set()
                break
            if outcome.status == "ok":
                gov.note_ok()
                quota.add()
            elif outcome.status == "fail":
                if "频繁" in outcome.detail or "429" in outcome.detail:
                    progress_risk()
                    gov.note_risk("rate_limit")
                    warn(f"{name} 被限流 → 已降到 {gov.describe()}")
                warn(f"{name} 失败：{cell.label} — {outcome.detail}")

            gov.sleep_between()
            with rest_lock:
                state["rest_done"] += 1
                do_rest = bool(
                    settings.rest_every
                    and state["rest_done"] >= settings.rest_every
                    and not should_stop()
                    and not q.empty()
                )
                if do_rest:
                    state["rest_done"] = 0
            if do_rest:
                secs = stealth.rest_seconds(settings.rest_seconds)
                info(f"休息 {secs:.0f} 秒再继续（每 {settings.rest_every} 个课件一次）")
                stop.wait(secs)
        w.close()

    started = time.time()
    say()
    info(f"并发 {jobs}｜待刷 {len(pending)}／共 {len(cells)} 个课件"
         f"｜单跳 {settings.step:g}s｜间隔 {settings.delay:g}s")
    info(f"风控：{gov.describe()}"
         + (f"｜每 {settings.rest_every} 个休息 {settings.rest_seconds}s" if settings.rest_every else ""))
    rule()

    threads = [threading.Thread(target=worker_loop, args=(i + 1,), name=f"pool{i}")
               for i in range(jobs)]
    for t in threads:
        t.start()
    try:
        while any(t.is_alive() for t in threads):
            time.sleep(0.2)
    except KeyboardInterrupt:
        state["stop_reason"] = "用户中断（Ctrl+C）"
        stop.set()
    for t in threads:
        t.join(timeout=5)

    summary.seconds = time.time() - started
    summary.stop_reason = state["stop_reason"]
    stealth.set_current(None)
    return summary


def print_summary(summary: Summary) -> None:
    say()
    rule("=")
    say(
        f"  [OK] 完成 {summary.done}｜跳过 {summary.skipped}｜"
        f"失败 {summary.failed}｜中止 {summary.stopped}"
    )
    say(f"  耗时 {summary.seconds:.1f}s")
    if summary.stop_reason:
        say(f"  停因 {summary.stop_reason}")
    rule("=")
    for o in summary.outcomes:
        if o.status in ("fail", "stopped"):
            say(f"    · [{o.status}] {o.cell.course.name} / {o.cell.label} — {o.detail}")


def save_report(settings: Settings, summary: Summary) -> Any:
    import json

    path = settings.state_dir / "last-run.json"
    path.parent.mkdir(parents=True, exist_ok=True)
    data = {
        "time": datetime.now().isoformat(timespec="seconds"),
        "seconds": round(summary.seconds, 1),
        "stop_reason": summary.stop_reason,
        "counts": {
            "total": summary.total, "ok": summary.done, "skip": summary.skipped,
            "fail": summary.failed, "stopped": summary.stopped,
        },
        "tasks": [
            {
                "course": o.cell.course.name,
                "kind": o.cell.course.kind,
                "cell_id": o.cell.cell_id,
                "name": o.cell.name,
                "status": o.status,
                "beats": o.beats,
                "seconds": round(o.seconds, 1),
                "detail": o.detail,
            }
            for o in summary.outcomes
        ],
    }
    path.write_text(json.dumps(data, ensure_ascii=False, indent=2), encoding="utf-8")
    return path


def resolve_durations(client: Client, cells: list[Cell], workers: int = 8) -> int:
    """视频时长：平台的树里不给长度，只有 fileUrl。读 mp4 头里的 mvhd 量出来。

    量到了就用真实值（申报才像人看过的），量不到保留 video_seconds 兜底。
    """
    todo = [c for c in cells
            if not c.is_image and not c.skippable and not c.dur_known
            and c.raw.get("_file_url")]
    if not todo:
        return 0
    from concurrent.futures import ThreadPoolExecutor

    info(f"量视频时长：{len(todo)} 个 …")
    done = [0]
    lock = threading.Lock()

    def one(cell: Cell) -> None:
        secs = client.video_duration(cell.raw.get("_file_url", ""))
        if secs > 1:
            cell.total_sec = round(secs * client.s.time_factor, 2)
            cell.dur_known = True
        with lock:
            done[0] += 1
            if done[0] % 20 == 0 or done[0] == len(todo):
                info(f"  已量 {done[0]}/{len(todo)}")

    with ThreadPoolExecutor(max_workers=max(1, min(workers, len(todo)))) as pool:
        list(pool.map(one, todo))
    got = sum(1 for c in todo if c.dur_known)
    info(f"  量到 {got}/{len(todo)} 个真实时长" + ("，其余用兜底值" if got < len(todo) else ""))
    return got


def collect(settings: Settings, client: Client, courses: list[Course]) -> list[Cell]:
    """把选中课程的课件全部展开"""
    cells: list[Cell] = []
    for course in courses:
        info(f"展开 {course.tag}：{course.name} …")
        got = client.cells(course)
        if not got:
            warn(f"  {course.name}：没读到课件"
                 + (f"（{client.last_error}）" if client.last_error else ""))
            continue
        done = sum(1 for c in got if c.done)
        info(f"  {course.name}：{len(got)} 个课件，已完成 {done} 个")
        cells.extend(got)
    return cells
