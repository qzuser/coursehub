"""总览页：两个平台的账号状态、课程进度、当前任务"""

from __future__ import annotations

import tkinter as tk

from .. import theme as T
from ..main_window import Page
from ..widgets import Card, ProgressRow, StatCard


class OverviewPage(Page):
    title = "总览"

    def __init__(self, master: tk.Misc, app) -> None:
        super().__init__(master, app)

        wrap = tk.Frame(self, bg=T.c("bg"))
        wrap.pack(fill="both", expand=True, padx=22, pady=18)

        # ---- 四个统计卡 ----
        stats = tk.Frame(wrap, bg=T.c("bg"))
        stats.pack(fill="x")
        self.card_accounts = StatCard(stats, "已登录账号", "0 / 3")
        self.card_pending = StatCard(stats, "待刷内容", "—", T.c("warn"))
        self.card_done = StatCard(stats, "今日完成", "0", T.c("ok"))
        self.card_risk = StatCard(stats, "风控状态", "正常", T.c("ok"))
        for i, c in enumerate((self.card_accounts, self.card_pending,
                               self.card_done, self.card_risk)):
            c.grid(row=0, column=i, sticky="nsew", padx=(0 if i == 0 else 10, 0))
            stats.columnconfigure(i, weight=1)

        # ---- 平台进度 ----
        body = tk.Frame(wrap, bg=T.c("bg"))
        body.pack(fill="both", expand=True, pady=(16, 0))

        left = Card(body)
        left.pack(side="left", fill="both", expand=True)
        tk.Label(left.body, text="平台进度", bg=T.c("surface"), fg=T.c("ink"),
                 font=T.FONT_H2, anchor="w").pack(fill="x")
        tk.Label(left.body, text="每个平台各自的完成情况", bg=T.c("surface"), fg=T.c("ink_2"),
                 font=T.FONT_SMALL, anchor="w").pack(fill="x", pady=(2, 14))

        self.row_zhs = ProgressRow(left.body, "智慧树")
        self.row_zhs.pack(fill="x", pady=(0, 14))
        self.row_icve = ProgressRow(left.body, "智慧职教")
        self.row_icve.pack(fill="x", pady=(0, 14))
        self.row_cx = ProgressRow(left.body, "学习通")
        self.row_cx.pack(fill="x", pady=(0, 14))
        self.row_total = ProgressRow(left.body, "合计")
        self.row_total.pack(fill="x")

        rightc = Card(body)
        rightc.pack(side="left", fill="both", expand=True, padx=(14, 0))
        tk.Label(rightc.body, text="当前任务", bg=T.c("surface"), fg=T.c("ink"),
                 font=T.FONT_H2, anchor="w").pack(fill="x")
        self.task_list = tk.Text(rightc.body, bg=T.c("surface"), fg=T.c("ink"), font=T.FONT_SMALL,
                                 borderwidth=0, height=10, wrap="word",
                                 state="disabled", padx=0, pady=8)
        self.task_list.pack(fill="both", expand=True)
        self.task_list.tag_configure("dim", foreground=T.c("ink_2"))
        self.task_list.tag_configure("ok", foreground=T.c("ok"))
        self.task_list.tag_configure("warn", foreground=T.c("warn"))
        self._say("还没有开始任务。", "dim")
        self._say("到「课程」页勾选要刷的课，点「开始刷课」。", "dim")

    def _say(self, text: str, tag: str = "") -> None:
        self.task_list.configure(state="normal")
        self.task_list.insert("end", text + "\n", tag)
        self.task_list.configure(state="disabled")

    def on_show(self) -> None:
        self.app.set_hint("智慧树 + 智慧职教 + 学习通")
