"""日志页：所有后端的输出都汇到这里"""

from __future__ import annotations

import tkinter as tk
from tkinter import ttk

from .. import theme as T
from ..main_window import Page
from ..widgets import LogView, RoundButton


class LogsPage(Page):
    title = "日志"

    def __init__(self, master: tk.Misc, app) -> None:
        super().__init__(master, app)

        wrap = tk.Frame(self, bg=T.BG)
        wrap.pack(fill="both", expand=True, padx=22, pady=18)

        bar = tk.Frame(wrap, bg=T.BG)
        bar.pack(fill="x", pady=(0, 10))
        tk.Label(bar, text="实时输出", bg=T.BG, fg=T.TEXT, font=T.FONT_H2,
                 anchor="w").pack(side="left")
        RoundButton(bar, text="清空", kind="ghost",
                   command=self.clear).pack(side="right")

        self.view = LogView(wrap)
        self.view.pack(fill="both", expand=True)

        self.write("dim", "这里是实时输出。终端版的滚屏日志会显示在这个面板里。")

    def write(self, level: str, message: str) -> None:
        self.view.write(level, message)

    def clear(self) -> None:
        self.view.clear()
        self.write("dim", "已清空")

    def on_show(self) -> None:
        self.app.set_hint("日志会一直累积，最多保留 3000 行")
