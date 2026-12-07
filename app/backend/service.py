"""平台服务层：把两个平台的「列课程 / 开刷」包成统一接口

UI 只认这里的 `CourseRow` 和 `PlatformService`，不关心底下是 zhs 还是 icve。

线程模型：所有方法都是阻塞的，调用方（UI）自己丢到后台线程里跑，
并通过 `log` 回调把输出导到日志面板。
"""

from __future__ import annotations

import threading
from dataclasses import dataclass, field
from typing import Any, Callable

LogFn = Callable[[str, str], None]          # (level, message)

# console hook 只安装一次，但日志回调必须始终指向当前 service 实例，
# 不能永久捕获第一次 hook 时的 self（否则旧实例销毁后日志丢失）。
_console_logs: dict[str, LogFn] = {}


def _set_console_log(platform: str, log: LogFn) -> None:
    _console_logs[platform] = log


def _emit_console_log(platform: str, level: str, msg: str) -> None:
    fn = _console_logs.get(platform)
    if fn is not None:
        fn(level, msg)


class NotLoggedIn(RuntimeError):
    """没登录 / 登录态过期"""


@dataclass
class CourseRow:
    platform: str                 # zhs / icve
    key: str                      # 平台内唯一标识
    name: str
    total: int = 0
    done: int = 0
    status: str = ""
    raw: Any = field(default=None, repr=False)

    @property
    def pct(self) -> float:
        return (self.done / self.total * 100.0) if self.total else 0.0

    @property
    def brushable(self) -> bool:
        return self.total > 0 and self.done < self.total


# ---------------------------------------------------------------- 基类


class PlatformService:
    key = ""
    label = ""

    def __init__(self, log: LogFn | None = None) -> None:
        self._log = log or (lambda level, msg: None)

    def log(self, level: str, msg: str) -> None:
        self._log(level, msg)

    # ---- 子类实现 ----

    def logged_in(self) -> bool:
        raise NotImplementedError

    def courses(self, deep: bool = False) -> list[CourseRow]:
        raise NotImplementedError

    def brush(self, rows: list[CourseRow], on_progress: Callable[[str, float, str], None],
              stop: threading.Event) -> None:
        raise NotImplementedError


# ---------------------------------------------------------------- 智慧树


class ZhsService(PlatformService):
    key = "zhs"
    label = "智慧树"

    def _settings(self):
        from .config import load_settings

        return load_settings()

    def logged_in(self) -> bool:
        from .platforms.zhs.session_factory import load_cookies

        st = self._settings()
        return bool(load_cookies(st.cookies_path))

    def _session(self):
        from .platforms.zhs.session_factory import load_cookies, new_session

        st = self._settings()
        cookies = load_cookies(st.cookies_path)
        if not cookies:
            raise NotLoggedIn("智慧树还没登录（设置页扫码，或命令行 login）")
        return st, new_session(st, cookies)

    # ---------------------------------------------------------- 输出导流

    def hook_console(self) -> None:
        """把后端的终端输出接到 self.log 上

        注意：runner.py 里是 `from .console import info, ok, ...` —— 函数对象已经
        绑进 runner 的命名空间了，只改 console 模块的属性对 runner 无效，
        所以两个模块都得改。
        """
        from .platforms.zhs import console as zc
        from .platforms.zhs import runner as zr

        _set_console_log(self.key, self.log)
        if getattr(zc, "_mooc_ui_hooked", False):
            return

        def make(level: str, original):
            def f(text: str = "", *a, **k):   # noqa: ANN001
                msg = str(text)
                if msg.strip():
                    _emit_console_log("zhs", level, msg)
                try:
                    return original(text, *a, **k)
                except Exception:  # noqa: BLE001
                    return None

            return f

        for mod in (zc, zr):
            for name, level in (("info", "info"), ("ok", "ok"),
                                ("warn", "warn"), ("err", "err"), ("say", "dim")):
                if hasattr(mod, name):
                    setattr(mod, name, make(level, getattr(mod, name)))
        setattr(zc, "_mooc_ui_hooked", True)

    def brush(self, rows: list[CourseRow],
              on_progress: Callable[[str, float, str], None],
              stop: threading.Event) -> None:
        from .platforms.zhs.runner import run_courses
        from .platforms.zhs.session_factory import load_cookies

        st = self._settings()
        st.dashboard = False        # UI 版不要终端那块 ANSI 进度屏
        cookies = load_cookies(st.cookies_path)
        if not cookies:
            raise NotLoggedIn("智慧树还没登录")

        self.hook_console()

        selected = [r.raw for r in rows if r.raw is not None]
        total_hint = sum(max(r.total, 1) for r in rows) or 1
        seen = {"n": 0}

        def on_task(outcome: Any) -> None:
            seen["n"] += 1
            task = getattr(outcome, "task", None)
            name = getattr(task, "name", "") or "?"
            detail = f"{getattr(outcome, 'status', '')} {getattr(outcome, 'detail', '')}".strip()
            pct = min(100.0, seen["n"] / total_hint * 100.0)
            on_progress(name[:28], pct, detail[:60])

        run_courses(st, cookies, selected, jobs=st.jobs_for(self.key),
                    on_task=on_task, stop_event=stop)
        on_progress("完成", 100.0, f"共处理 {seen['n']} 个任务")

    def courses(self, deep: bool = False) -> list[CourseRow]:
        from .platforms.zhs.courses import collect_video_tasks, list_courses

        st, sess = self._session()
        entries = list_courses(sess)
        self.log("info", f"智慧树：读到 {len(entries)} 门课")

        rows: list[CourseRow] = []
        for e in entries:
            row = CourseRow(platform="zhs", key=str(getattr(e, "index", "")),
                            name=e.label, raw=e)
            if not getattr(e, "brushable", True):
                row.status = getattr(e, "unsupported", "") or "暂不支持"
                rows.append(row)
                continue
            if not deep:
                row.status = "待统计"
                rows.append(row)
                continue
            try:
                if e.kind == "zhidao":
                    from .platforms.zhs.hike_patch import install

                    install()
                    from zhs.zhidao.course import ZhidaoCourseManager

                    ctx = ZhidaoCourseManager(sess).get_context(e.rac_id)
                    tasks = collect_video_tasks(e, sess, ctx)
                    row.total = len(tasks)
                    row.done = sum(1 for t in tasks if t.done)
                elif e.kind == "hike":
                    from .platforms.zhs import hike_patch
                    from .platforms.zhs.runner import _hike_leaves

                    hike_patch.install()
                    root = hike_patch.tree(sess, e.course_id)
                    leaves = _hike_leaves(root)
                    row.total = len(leaves)
                    row.done = sum(
                        1 for n in leaves
                        if (n.total_time or 0) > 0
                        and (n.study_time or 0) >= (n.total_time or 0) * st.threshold
                    )
                else:
                    row.status = "AI 智课，暂不统计"
                row.status = ("已完成" if row.total and row.done >= row.total
                              else (f"待刷 {row.total - row.done}" if row.total else ""))
            except Exception as exc:  # noqa: BLE001
                row.status = f"统计失败：{type(exc).__name__}"
                self.log("warn", f"{e.label}：{row.status}")
            rows.append(row)
        return rows


# ---------------------------------------------------------------- 智慧职教


class IcveService(PlatformService):
    key = "icve"
    label = "智慧职教"

    def _settings(self):
        from .platforms.icve import config as icve_config

        from .config import config_path

        return icve_config.load(config_path())

    def logged_in(self) -> bool:
        st = self._settings()
        return bool(getattr(st, "token", "") or getattr(st, "sso_token", ""))

    def _client(self):
        from .platforms.icve.mooc import MoocClient

        st = self._settings()
        if not (st.token or st.sso_token):
            raise NotLoggedIn("智慧职教还没登录（设置页扫码，或命令行 login）")
        c = MoocClient(st.sso_token, getattr(st, "cookie", ""))
        if not c.login():
            raise NotLoggedIn("智慧职教的 token 已失效，需要重新登录")
        return st, c

    def hook_console(self) -> None:
        """icve 的 runner 也是 from .console import ...，两个模块都要改"""
        from .platforms.icve import console as ic
        from .platforms.icve import runner as ir

        _set_console_log(self.key, self.log)
        if getattr(ic, "_mooc_ui_hooked", False):
            return

        def make(level: str, original):
            def f(text: str = "", *a, **k):   # noqa: ANN001
                msg = str(text)
                if msg.strip():
                    _emit_console_log("icve", level, msg)
                try:
                    return original(text, *a, **k)
                except Exception:  # noqa: BLE001
                    return None

            return f

        for mod in (ic, ir):
            for name, level in (("info", "info"), ("ok", "ok"),
                                ("warn", "warn"), ("err", "err"), ("say", "dim")):
                if hasattr(mod, name):
                    setattr(mod, name, make(level, getattr(mod, name)))
        setattr(ic, "_mooc_ui_hooked", True)

    def brush(self, rows: list[CourseRow],
              on_progress: Callable[[str, float, str], None],
              stop: threading.Event) -> None:
        from .platforms.icve.runner import collect, print_summary, run_cells

        st, c = self._client()
        self.hook_console()
        try:
            courses = [r.raw for r in rows if r.raw is not None]
            on_progress("展开课件", 0.0, f"{len(courses)} 门课")
            cells = collect(st, c, courses)
            if not cells:
                on_progress("没有可刷课件", 0.0, "")
                return
            on_progress("开始刷", 0.0, f"{len(cells)} 个课件")
            summary = run_cells(st, c.token, c.sso_token, cells,
                                jobs=st.jobs_for(self.key), stop_event=stop)
            try:
                print_summary(summary)
            except Exception:  # noqa: BLE001,S110
                pass
            done = getattr(summary, "done", 0)
            total = getattr(summary, "total", len(cells))
            on_progress("完成", 100.0, f"{done}/{total}")
        finally:
            try:
                c.close()
            except Exception:  # noqa: BLE001,S110
                pass

    def courses(self, deep: bool = False) -> list[CourseRow]:
        st, c = self._client()
        try:
            items = c.my_courses()
            self.log("info", f"智慧职教：读到 {len(items)} 门课")
            rows: list[CourseRow] = []
            for course in items:
                row = CourseRow(platform="icve",
                                key=str(getattr(course, "course_id", "")
                                        or getattr(course, "id", "")),
                                name=(getattr(course, "label", "")
                                      or getattr(course, "name", "")
                                      or "?"),
                                raw=course)
                if deep:
                    try:
                        cells = c.cells_from_study_list(course)
                        done = c.done_ids(course)
                        row.total = len(cells)
                        row.done = sum(1 for cell in cells if str(getattr(cell, "id", "")) in done)
                        row.status = ("已完成" if row.total and row.done >= row.total
                                      else f"待刷 {row.total - row.done}")
                    except Exception as exc:  # noqa: BLE001
                        row.status = f"统计失败：{type(exc).__name__}"
                else:
                    row.status = "待统计"
                rows.append(row)
            return rows
        finally:
            try:
                c.close()
            except Exception:  # noqa: BLE001,S110
                pass


# ---------------------------------------------------------------- 注册表

SERVICES: dict[str, type[PlatformService]] = {
    "zhs": ZhsService,
    "icve": IcveService,
}


def _register_chaoxing() -> None:
    """学习通单独放一个文件（底下的 api/ 是外部源码，别混在一起）"""
    try:
        from .platforms.chaoxing_service import ChaoxingService

        SERVICES["chaoxing"] = ChaoxingService
    except Exception:  # noqa: BLE001,S110
        pass


_register_chaoxing()


def make(platform: str, log: LogFn | None = None) -> PlatformService:
    cls = SERVICES.get(platform)
    if cls is None:
        raise KeyError(f"未知平台：{platform}")
    return cls(log)
