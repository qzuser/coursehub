"""课程页：合并两个平台的课程列表，勾选后开刷

后端调用一律丢到后台线程，结果用 `after(0, ...)` 回主线程更新界面
（tkinter 不是线程安全的，跨线程碰控件会随机崩）。
"""

from __future__ import annotations

import queue
import threading
import tkinter as tk
from tkinter import ttk

from ...backend import service as SVC
from .. import theme as T
from ..main_window import Page
from ..widgets import Card, ProgressRow, RoundButton

COLUMNS = ("pick", "platform", "name", "progress", "status")
HEADINGS = {"pick": "选", "platform": "平台", "name": "课程",
            "progress": "进度", "status": "状态"}
WIDTHS = {"pick": 44, "platform": 96, "name": 400, "progress": 120, "status": 180}
PLAT_LABEL = {"zhs": "智慧树", "icve": "智慧职教", "chaoxing": "学习通"}


class CoursesPage(Page):
    title = "课程"

    def __init__(self, master: tk.Misc, app) -> None:
        super().__init__(master, app)

        wrap = tk.Frame(self, bg=T.c("bg"))
        wrap.pack(fill="both", expand=True, padx=22, pady=18)

        # ---- 工具条 ----
        bar = tk.Frame(wrap, bg=T.c("bg"))
        bar.pack(fill="x", pady=(0, 12))

        self.btn_refresh = RoundButton(bar, text="刷新列表", command=self.refresh)
        self.btn_refresh.pack(side="left")
        self.btn_deep = RoundButton(bar, text="带进度统计", kind="ghost",
                                   command=lambda: self.refresh(deep=True))
        self.btn_deep.pack(side="left", padx=(8, 0))
        self.btn_all = RoundButton(bar, text="全选", kind="ghost",
                                  command=lambda: self._check_all(True))
        self.btn_all.pack(side="left", padx=(16, 0))
        self.btn_none = RoundButton(bar, text="全不选", kind="ghost",
                                   command=lambda: self._check_all(False))
        self.btn_none.pack(side="left", padx=(8, 0))

        self.btn_run = RoundButton(bar, text="开始刷课", kind="accent",
                                  command=self.start)
        self.btn_run.pack(side="right")
        self.btn_stop = RoundButton(bar, text="停止", kind="ghost",
                                   command=self.stop, state="disabled")
        self.btn_stop.pack(side="right", padx=(0, 8))

        # ---- 课程表 ----
        table_card = Card(wrap)
        table_card.pack(fill="both", expand=True)

        self.tree = ttk.Treeview(table_card.body, columns=COLUMNS, show="headings",
                                 selectmode="none")
        for col in COLUMNS:
            self.tree.heading(col, text=HEADINGS[col])
            self.tree.column(col, width=WIDTHS[col],
                             anchor="center" if col in ("pick", "platform", "progress") else "w")
        self.tree.pack(side="left", fill="both", expand=True)
        self.tree.bind("<Configure>", self._fit_columns)
        sb = ttk.Scrollbar(table_card.body, orient="vertical", command=self.tree.yview)
        self.tree.configure(yscrollcommand=sb.set)
        sb.pack(side="right", fill="y")

        # 斑马纹：交替底色，长列表更好扫
        self.tree.tag_configure("odd", background=T.c("surface"), foreground=T.c("ink"))
        self.tree.tag_configure("even", background=T.c("line"), foreground=T.c("ink"))
        self.tree.tag_configure("done", background=T.c("surface"), foreground=T.c("ok"))
        self.tree.tag_configure("warn", background=T.c("surface"), foreground=T.c("warn"))
        self.tree.bind("<Button-1>", self._on_click)

        self._checked: set[str] = set()
        self._rows: dict[str, SVC.CourseRow] = {}
        self._stop = threading.Event()
        self._busy = False
        # 后台线程 → 主线程的唯一通道。
        # 子线程里连 tkinter 的 after() 都不该调（它本质是 tk.call），
        # 所以用队列，主线程自己定时来取。
        self._q: queue.Queue = queue.Queue()
        self._drain()

        # ---- 进度 ----
        prog = Card(wrap)
        prog.pack(fill="x", pady=(12, 0))
        self.row_task = ProgressRow(prog.body, "当前任务")
        self.row_task.pack(fill="x")
        self.row_overall = ProgressRow(prog.body, "整体")
        self.row_overall.pack(fill="x", pady=(12, 0))

    def _fit_columns(self, event: tk.Event | None = None) -> None:
        """列宽按实际宽度分：课程名那列吃掉剩下的空间

        小屏（比如 1366 宽）时固定列不变、名字列自动收窄，不会出现横向滚动条。
        """
        try:
            total = self.tree.winfo_width()
        except Exception:  # noqa: BLE001
            return
        if total < 160:
            return
        fixed = WIDTHS["pick"] + WIDTHS["platform"] + WIDTHS["progress"] + WIDTHS["status"]
        name_w = max(160, total - fixed - 22)
        self.tree.column("name", width=name_w, stretch=True)

    # ------------------------------------------------------------ 拉数据

    def refresh(self, deep: bool = False) -> None:
        if self._busy:
            self.app.set_status("正在读取，稍等…")
            return
        self._busy = True
        self.btn_refresh.configure(state="disabled")
        self.btn_deep.configure(state="disabled")
        self.tree.delete(*self.tree.get_children())
        self._rows.clear()
        self._checked.clear()
        self.app.set_status("正在读取课程列表…" + ("（要展开每门课，会慢一些）" if deep else ""))
        self._log_async("info", "开始读取课程列表" + ("（深统计）" if deep else ""))
        threading.Thread(target=self._load_worker, args=(deep,), daemon=True).start()

    def _load_worker(self, deep: bool) -> None:
        for plat in ("zhs", "icve", "chaoxing"):
            try:
                svc = SVC.make(plat, self._log_async)
                if not svc.logged_in():
                    self._ui(self._add_notice, plat, "未登录 —— 到「设置」页扫码")
                    continue
                rows = svc.courses(deep=deep)
                self._ui(self._add_rows, rows)
            except SVC.NotLoggedIn as exc:
                self._ui(self._add_notice, plat, str(exc))
            except Exception as exc:  # noqa: BLE001
                self._log_async("err", f"{PLAT_LABEL.get(plat, plat)} 读取失败："
                                     f"{type(exc).__name__}: {exc}")
                self._ui(self._add_notice, plat, f"读取失败：{type(exc).__name__}")
        self._ui(self._done_loading)

    def _drain(self) -> None:
        """主线程定时把后台线程排进来的活儿做掉

        注意：单次更新失败绝不能把整个循环带停 —— 以前这里在 except 里
        又调 self.app.log，万一日志控件本身出事就会二次抛异常，
        越过外层 except queue.Empty 直接炸掉 drain，之后界面再也不更新。
        """
        while True:
            try:
                fn, args = self._q.get_nowait()
            except queue.Empty:
                break
            except Exception:  # noqa: BLE001
                break
            try:
                fn(*args)
            except Exception:  # noqa: BLE001,S110
                pass
        try:
            self.after(80, self._drain)
        except tk.TclError:
            pass            # 窗口已销毁

    def _ui(self, fn, *args) -> None:
        """后台线程只能往队列里丢，绝不能直接碰控件"""
        self._q.put((fn, args))

    def _log_async(self, level: str, message: str) -> None:
        self._ui(self.app.log, level, message)

    def _add_notice(self, plat: str, text: str) -> None:
        iid = self.tree.insert("", "end",
                               values=("", PLAT_LABEL.get(plat, plat), "—", "", text),
                               tags=("warn",))
        self.tree.tag_configure("warn", background=T.c("surface"))
        self._rows.pop(iid, None)

    def _add_rows(self, rows: list) -> None:
        for idx, r in enumerate(rows):
            mark = "☑" if False else "☐"
            prog = f"{r.done} / {r.total}" if r.total else "—"
            if r.total and r.done >= r.total:
                tag = "done"
            else:
                tag = "even" if idx % 2 else "odd"
            iid = self.tree.insert("", "end",
                                   values=(mark, PLAT_LABEL.get(r.platform, r.platform),
                                           r.name, prog, r.status),
                                   tags=(tag,))
            self._rows[iid] = r

    def _done_loading(self) -> None:
        self._busy = False
        self.btn_refresh.configure(state="normal")
        self.btn_deep.configure(state="normal")
        n = len(self._rows)
        self.app.set_hint(f"{n} 门可刷课程")
        self.app.set_status(f"课程列表已更新（{n} 门）")
        self.app.log("ok", f"课程列表读取完成，共 {n} 门")

    # ------------------------------------------------------------ 勾选

    def _on_click(self, event: tk.Event) -> None:
        row = self.tree.identify_row(event.y)
        col = self.tree.identify_column(event.x)
        if row and col == "#1" and row in self._rows:
            self._toggle(row)

    def _toggle(self, iid: str) -> None:
        cur = self.tree.set(iid, "pick")
        new = "☑" if cur == "☐" else "☐"
        self.tree.set(iid, "pick", new)
        if new == "☑":
            self._checked.add(iid)
        else:
            self._checked.discard(iid)

    def _check_all(self, on: bool) -> None:
        for iid in self.tree.get_children():
            if iid not in self._rows:      # 提示行不可勾
                continue
            self.tree.set(iid, "pick", "☑" if on else "☐")
        self._checked = set(self._rows) if on else set()

    # ------------------------------------------------------------ 开刷

    def start(self) -> None:
        if self._busy:
            self.app.set_status("还在读取，稍等")
            return
        picks = [self._rows[i] for i in self._checked if i in self._rows]
        if not picks:
            self.app.set_status("先勾选要刷的课程")
            return
        self._stop.clear()
        self._busy = True                 # 有活干，_pump / 自检据此等待
        self.btn_stop.configure(state="normal")
        self.btn_run.configure(state="disabled")
        names = "、".join(r.name[:16] for r in picks[:5])
        self._log_async("info", f"开始刷 {len(picks)} 门：{names}")
        self.app.set_status("正在刷课…")
        threading.Thread(target=self._run_worker, args=(picks,), daemon=True).start()

    def _run_worker(self, picks: list) -> None:
        by_plat: dict[str, list] = {}
        for r in picks:
            by_plat.setdefault(r.platform, []).append(r)

        total = len(picks)
        for idx, (plat, rows) in enumerate(by_plat.items(), 1):
            if self._stop.is_set():
                break
            svc = SVC.make(plat, self._log_async)
            self._log_async("info", f"[{idx}/{len(by_plat)}] "
                                f"{PLAT_LABEL.get(plat, plat)}：{len(rows)} 门")

            def on_progress(name: str, pct: float, note: str = "") -> None:
                self._ui(self.row_task.update, pct, name, note)

            try:
                svc.brush(rows, on_progress, self._stop)
            except Exception as exc:  # noqa: BLE001
                self._log_async("err", f"{PLAT_LABEL.get(plat, plat)} 刷课失败："
                                     f"{type(exc).__name__}: {exc}")
        self._ui(self._done_brush, total)

    def _done_brush(self, total: int) -> None:
        self._busy = False
        self.btn_run.configure(state="normal")
        self.btn_stop.configure(state="disabled")
        if self._stop.is_set():
            self.app.set_status("已停止")
            self.app.log("warn", "用户停止")
        else:
            self.app.set_status(f"处理完 {total} 门，看「日志」页的逐条结果")

    def stop(self) -> None:
        self._stop.set()
        self._log_async("warn", "已请求停止，等当前任务收尾")
        self.btn_stop.configure(state="disabled")

    def on_show(self) -> None:
        if not self._rows and not self._busy:
            self.refresh()
