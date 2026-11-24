"""课程页：合并两个平台的课程列表，勾选后开刷"""

from __future__ import annotations

import tkinter as tk
from tkinter import ttk

from .. import theme as T
from ..main_window import Page
from ..widgets import Card, ProgressRow

COLUMNS = ("pick", "platform", "name", "progress", "status")
HEADINGS = {
    "pick": "选",
    "platform": "平台",
    "name": "课程",
    "progress": "进度",
    "status": "状态",
}
WIDTHS = {"pick": 44, "platform": 96, "name": 400, "progress": 120, "status": 160}


class CoursesPage(Page):
    title = "课程"

    def __init__(self, master: tk.Misc, app) -> None:
        super().__init__(master, app)

        wrap = tk.Frame(self, bg=T.BG)
        wrap.pack(fill="both", expand=True, padx=22, pady=18)

        # ---- 工具条 ----
        bar = tk.Frame(wrap, bg=T.BG)
        bar.pack(fill="x", pady=(0, 12))

        self.btn_refresh = ttk.Button(bar, text="刷新列表", command=self.refresh)
        self.btn_refresh.pack(side="left")
        self.btn_all = ttk.Button(bar, text="全选", style="Ghost.TButton",
                                  command=lambda: self._check_all(True))
        self.btn_all.pack(side="left", padx=(8, 0))
        self.btn_none = ttk.Button(bar, text="全不选", style="Ghost.TButton",
                                   command=lambda: self._check_all(False))
        self.btn_none.pack(side="left", padx=(8, 0))

        self.btn_run = ttk.Button(bar, text="开始刷课", style="Accent.TButton",
                                  command=self.start)
        self.btn_run.pack(side="right")
        self.btn_stop = ttk.Button(bar, text="停止", style="Ghost.TButton",
                                   command=self.stop, state="disabled")
        self.btn_stop.pack(side="right", padx=(0, 8))

        # ---- 课程表 ----
        table_card = Card(wrap, pad=T.LINE_SOFT_PAD if hasattr(T, "LINE_SOFT_PAD") else 8)
        table_card.pack(fill="both", expand=True)

        self.tree = ttk.Treeview(table_card.body, columns=COLUMNS, show="headings",
                                 selectmode="none")
        for col in COLUMNS:
            self.tree.heading(col, text=HEADINGS[col])
            self.tree.column(col, width=WIDTHS[col],
                             anchor="center" if col in ("pick", "platform", "progress") else "w")
        self.tree.pack(side="left", fill="both", expand=True)
        sb = ttk.Scrollbar(table_card.body, orient="vertical", command=self.tree.yview)
        self.tree.configure(yscrollcommand=sb.set)
        sb.pack(side="right", fill="y")

        self.tree.tag_configure("zhs", foreground=T.TEXT)
        self.tree.tag_configure("icve", foreground=T.TEXT)
        self.tree.tag_configure("done", foreground=T.OK)
        self.tree.tag_configure("busy", foreground=T.ACCENT)
        self.tree.bind("<Button-1>", self._on_click)

        self._checked: set[str] = set()
        self._rows: dict[str, dict] = {}

        # ---- 当前进度 ----
        prog = Card(wrap)
        prog.pack(fill="x", pady=(12, 0))
        self.row_task = ProgressRow(prog.body, "当前任务")
        self.row_task.pack(fill="x")
        self.row_overall = ProgressRow(prog.body, "整体")
        self.row_overall.pack(fill="x", pady=(12, 0))

    # ------------------------------------------------------------ 数据

    def refresh(self) -> None:
        """拉两个平台的课程（现在是占位数据，下一步接真实后端）"""
        self.tree.delete(*self.tree.get_children())
        self._rows.clear()
        self._checked.clear()

        demo = [
            ("zhs", "[知到] 文学修养与大学生活", "32 / 32", "已完成"),
            ("zhs", "[知到] 形势与政策", "19 / 19", "已完成"),
            ("zhs", "[知到] 东北抗联精神", "61 / 61", "已完成"),
            ("zhs", "[Hike] 纲要课19电商34班", "12 / 12", "已完成"),
            ("icve", "[智慧职教] 示例课程", "— / —", "未登录"),
        ]
        for idx, (plat, name, prog, status) in enumerate(demo):
            iid = f"r{idx}"
            tag = plat
            if status == "已完成":
                tag = "done"
            self.tree.insert("", "end", iid=iid,
                             values=("☐", "智慧树" if plat == "zhs" else "智慧职教",
                                     name, prog, status),
                             tags=(tag,))
            self._rows[iid] = {"platform": plat, "name": name, "status": status}

        self.app.set_hint(f"共 {len(demo)} 门课程")
        self.app.set_status("课程列表已刷新（当前为占位数据，下一步接真实后端）")

    def _on_click(self, event: tk.Event) -> None:
        row = self.tree.identify_row(event.y)
        col = self.tree.identify_column(event.x)
        if not row or col != "#1":
            return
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
            self.tree.set(iid, "pick", "☑" if on else "☐")
        if on:
            self._checked = set(self.tree.get_children())
        else:
            self._checked.clear()

    # ------------------------------------------------------------ 动作

    def start(self) -> None:
        if not self._checked:
            self.app.set_status("先勾选要刷的课程")
            return
        names = [self._rows[i]["name"] for i in self._checked if i in self._rows]
        self.app.log("info", f"准备刷 {len(names)} 门课：" + "、".join(names))
        self.app.set_status("后端还没接上，下一轮就能真跑")
        self.row_task.update(0, "等待后端接入")
        self.btn_stop.configure(state="normal")

    def stop(self) -> None:
        self.app.log("warn", "已请求停止")
        self.btn_stop.configure(state="disabled")

    def on_show(self) -> None:
        self.refresh()
