"""作业页：三平台作业列表 + 勾选开刷 + 实时进度

布局跟「课程」页一致，区别是：
- 数据是作业（不是视频），带状态/得分
- 点「开始做作业」会真的提交答案（谨慎操作）
- 进度来自后端 on_progress 回调（每份作业推进一次）
"""

from __future__ import annotations

import queue
import threading
import tkinter as tk
from tkinter import ttk

from .. import theme as T
from ..main_window import Page
from ..widgets import Card, RoundButton, RoundProgress, ScrollFrame

COLUMNS = ("pick", "platform", "name", "status", "score")
HEADINGS = {"pick": "选", "platform": "平台", "name": "作业",
            "status": "状态", "score": "得分"}
WIDTHS = {"pick": 44, "platform": 96, "name": 420, "status": 120, "score": 100}
PLAT_LABEL = {"zhs": "智慧树", "icve": "智慧职教", "chaoxing": "学习通"}


class HomeworkPage(Page):
    title = "作业"

    def __init__(self, master: tk.Misc, app) -> None:
        super().__init__(master, app)
        self._q: queue.Queue = queue.Queue()
        self._busy = False
        self._stop = threading.Event()
        self._rows: dict[str, dict] = {}
        self._checked: set[str] = set()
        self._drain()

        scroller = ScrollFrame(self, bg=T.c("bg"))
        scroller.pack(fill="both", expand=True)
        wrap = tk.Frame(scroller.inner, bg=T.c("bg"))
        wrap.pack(fill="both", expand=True, padx=22, pady=18)

        # ---- 提示条 ----
        warn = Card(wrap, pad=12)
        warn.pack(fill="x", pady=(0, 12))
        tk.Label(warn.body,
                 text="⚠ 做作业会真的提交答案到平台。题库没覆盖全部题目时会按设置跳过（不蒙题）。",
                 bg=T.c("surface"), fg=T.c("warn"), font=T.FONT_SMALL,
                 anchor="w", justify="left").pack(fill="x")

        # ---- 工具条 ----
        bar = tk.Frame(wrap, bg=T.c("bg"))
        bar.pack(fill="x", pady=(0, 12))
        RoundButton(bar, text="刷新作业", kind="normal", height=30,
                    command=self.refresh).pack(side="left")
        RoundButton(bar, text="全选", kind="ghost", height=30,
                    command=lambda: self._check_all(True)).pack(side="left", padx=(8, 0))
        RoundButton(bar, text="全不选", kind="ghost", height=30,
                    command=lambda: self._check_all(False)).pack(side="left", padx=(8, 0))

        self.btn_run = RoundButton(bar, text="开始做作业", kind="accent", height=32,
                                   command=self.start)
        self.btn_run.pack(side="right")
        self.btn_stop = RoundButton(bar, text="停止", kind="ghost", height=32,
                                    state="disabled", command=self.stop)
        self.btn_stop.pack(side="right", padx=(0, 8))

        # ---- 表格 ----
        card = Card(wrap, pad=8)
        card.pack(fill="both", expand=True)
        self.tree = ttk.Treeview(card.body, columns=COLUMNS, show="headings",
                                 selectmode="none")
        for col in COLUMNS:
            self.tree.heading(col, text=HEADINGS[col])
            self.tree.column(col, width=WIDTHS[col],
                             anchor="center" if col in ("pick", "platform", "status", "score") else "w")
        self.tree.pack(side="left", fill="both", expand=True)
        self.tree.bind("<Configure>", self._fit_columns)
        self.tree.bind("<Button-1>", self._on_click)
        sb = ttk.Scrollbar(card.body, orient="vertical", command=self.tree.yview)
        self.tree.configure(yscrollcommand=sb.set)
        sb.pack(side="right", fill="y")
        for tag, color in (("done", T.c("ok")), ("todo", T.c("ink_2")), ("warn", T.c("warn"))):
            self.tree.tag_configure(tag, foreground=color)

        # ---- 进度 ----
        prog = Card(wrap)
        prog.pack(fill="x", pady=(12, 0))
        tk.Label(prog.body, text="实时进度", bg=T.c("surface"), fg=T.c("ink"),
                 font=T.FONT_H2, anchor="w").pack(fill="x")
        self.row = RoundProgress(prog.body, height=10, show_text=False)
        self.row.pack(fill="x", pady=(10, 0))
        self.cur = tk.Label(prog.body, text="还没开始", bg=T.c("surface"), fg=T.c("ink_2"),
                            font=T.FONT_SMALL, anchor="w")
        self.cur.pack(fill="x", pady=(8, 0))
        self.note = tk.Label(prog.body, text="", bg=T.c("surface"), fg=T.c("ink_3"),
                             font=T.FONT_TINY, anchor="w")
        self.note.pack(fill="x")

    # ------------------------------------------------------------ 线程桥

    def _drain(self) -> None:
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
            pass

    def _ui(self, fn, *args) -> None:
        self._q.put((fn, args))

    def _log(self, level: str, msg: str) -> None:
        self._ui(self.app.log, level, msg)

    def _fit_columns(self, _e=None) -> None:
        try:
            total = self.tree.winfo_width()
        except Exception:  # noqa: BLE001
            return
        if total < 160:
            return
        fixed = WIDTHS["pick"] + WIDTHS["platform"] + WIDTHS["status"] + WIDTHS["score"]
        self.tree.column("name", width=max(160, total - fixed - 22), stretch=True)

    # ------------------------------------------------------------ 数据

    def refresh(self) -> None:
        if self._busy:
            self.app.set_status("正在读取，稍等…")
            return
        self._busy = True
        self._rows.clear()
        self._checked.clear()
        self.tree.delete(*self.tree.get_children())
        self.app.set_status("正在扫描三平台的作业…")
        self._log("info", "扫描作业列表…")
        threading.Thread(target=self._load_worker, daemon=True).start()

    def _load_worker(self) -> None:
        from ...backend import tools as TL

        try:
            rows = TL.homework_status(self._log)
            self._ui(self._show_rows, rows)
        except Exception as exc:  # noqa: BLE001
            self._log("err", f"扫描失败：{type(exc).__name__}: {exc}")
        self._ui(self._done_loading)

    def _show_rows(self, rows: list) -> None:
        for idx, r in enumerate(rows):
            iid = f"h{idx}"
            state = r.get("state", 1)
            label = {1: "未提交", 4: "已提交", 5: "已重置"}.get(state, f"state={state}")
            score = r.get("score") or "—"
            total = r.get("total") or "?"
            tag = "done" if state in (4, 5) else "todo"
            self.tree.insert("", "end", iid=iid,
                             values=("☐", PLAT_LABEL.get(r.get("platform", "zhs"), "?"),
                                     f"{r.get('course','')} · {r.get('name','')}",
                                     label, f"{score}/{total}"),
                             tags=(tag,))
            self._rows[iid] = r
        # 记住平台（homework_status 返回的 dict 里不一定有，补一下）
        for r in rows:
            if "platform" not in r:
                r["platform"] = "zhs"

    def _done_loading(self) -> None:
        self._busy = False
        self.app.set_status(f"扫描完成，{len(self._rows)} 份作业")
        self.app.set_hint(f"{len(self._rows)} 份作业")

    # ------------------------------------------------------------ 勾选

    def _on_click(self, event: tk.Event) -> None:
        row = self.tree.identify_row(event.y)
        col = self.tree.identify_column(event.x)
        if row and col == "#1" and row in self._rows:
            self._toggle(row)

    def _toggle(self, iid: str) -> None:
        new = "☑" if self.tree.set(iid, "pick") == "☐" else "☐"
        self.tree.set(iid, "pick", new)
        if new == "☑":
            self._checked.add(iid)
        else:
            self._checked.discard(iid)

    def _check_all(self, on: bool) -> None:
        for iid in self.tree.get_children():
            if iid in self._rows:
                self.tree.set(iid, "pick", "☑" if on else "☐")
        self._checked = set(self._rows) if on else set()

    # ------------------------------------------------------------ 做作业

    def start(self) -> None:
        if self._busy:
            self.app.set_status("还在扫描，稍等")
            return
        if not self._checked:
            self.app.set_status("先勾选要做的作业")
            return
        rows = [self._rows[i] for i in self._checked if i in self._rows]
        if not rows:
            return
        self._stop.clear()
        self._busy = True
        self.btn_run.configure(state="disabled")
        self.btn_stop.configure(state="normal")
        self._log("warn", f"开始做 {len(rows)} 份作业（会真提交）")
        self.app.set_status("正在做作业…")
        threading.Thread(target=self._run_worker, args=(rows,), daemon=True).start()

    def _run_worker(self, rows: list) -> None:
        from ...backend import tools as TL

        def on_progress(name: str, cur: int, tot: int, note: str = "") -> None:
            # 进度条用最大的那个 total（后端分课程报），保证单调
            pct = min(100.0, cur / max(tot, 1) * 100.0)
            self._ui(self.row.set, pct)
            self._ui(self.cur.configure,
                     text=f"{cur}/{tot}　{name[:30]}")
            self._ui(self.note.configure, text=note)

        try:
            TL.homework(self._log, course_index=0, on_progress=on_progress)
        except Exception as exc:  # noqa: BLE001
            self._log("err", f"做作业失败：{type(exc).__name__}: {exc}")
        self._ui(self._done_run)

    def _done_run(self) -> None:
        self._busy = False
        self.btn_run.configure(state="normal")
        self.btn_stop.configure(state="disabled")
        if self._stop.is_set():
            self.app.set_status("已停止")
        else:
            self.row.set(100.0)
            self.cur.configure(text="完成（看日志页逐条结果）")
            self.app.set_status("作业处理完毕")

    def stop(self) -> None:
        self._stop.set()
        self._log("warn", "已请求停止（等当前这份收尾）")
        self.btn_stop.configure(state="disabled")

    def on_show(self) -> None:
        self.app.set_hint("作业会真提交，谨慎操作")
        if not self._rows and not self._busy:
            self.refresh()
