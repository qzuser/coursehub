"""可复用控件：侧边导航、卡片、日志面板、进度行、平台徽标"""

from __future__ import annotations

import tkinter as tk
from tkinter import ttk
from typing import Callable

from . import theme as T


class Sidebar(tk.Frame):
    """左侧导航：一列按钮，选中项高亮"""

    def __init__(self, master: tk.Misc, items: list[tuple[str, str, str]],
                 on_select: Callable[[str], None]) -> None:
        super().__init__(master, bg=T.BG_SOFT, width=190)
        self.pack_propagate(False)
        self._on_select = on_select
        self._buttons: dict[str, tk.Frame] = {}
        self._labels: dict[str, tk.Label] = {}
        self._current = ""

        # logo 区
        head = tk.Frame(self, bg=T.BG_SOFT, height=76)
        head.pack(fill="x")
        head.pack_propagate(False)
        tk.Label(head, text="MOOC 中枢", bg=T.BG_SOFT, fg=T.TEXT,
                 font=("Microsoft YaHei UI", 13, "bold")).pack(side="left", padx=18, pady=24)

        tk.Frame(self, bg=T.LINE, height=1).pack(fill="x", padx=14)

        body = tk.Frame(self, bg=T.BG_SOFT)
        body.pack(fill="both", expand=True, pady=(10, 0))

        for key, icon, text in items:
            row = tk.Frame(body, bg=T.BG_SOFT, cursor="hand2")
            row.pack(fill="x", padx=10, pady=2)
            mark = tk.Frame(row, bg=T.BG_SOFT, width=3)
            mark.pack(side="left", fill="y")
            lab = tk.Label(row, text=f"{icon}  {text}", bg=T.BG_SOFT, fg=T.TEXT_DIM,
                           font=T.FONT_UI, anchor="w", padx=14, pady=9)
            lab.pack(side="left", fill="x", expand=True)
            for w in (row, lab):
                w.bind("<Button-1>", lambda _e, k=key: self.select(k))
                w.bind("<Enter>", lambda _e, r=row, k=key: self._hover(r, k, True))
                w.bind("<Leave>", lambda _e, r=row, k=key: self._hover(r, k, False))
            self._buttons[key] = row
            self._labels[key] = lab

        # 底部版本
        self.footer = tk.Label(self, text="", bg=T.BG_SOFT, fg=T.TEXT_DIM,
                               font=T.FONT_SMALL, anchor="w", padx=18, pady=12)
        self.footer.pack(side="bottom", fill="x")

    def _hover(self, row: tk.Frame, key: str, inside: bool) -> None:
        if key == self._current:
            return
        color = T.CARD if inside else T.BG_SOFT
        row.configure(bg=color)
        self._labels[key].configure(bg=color)

    def select(self, key: str) -> None:
        self._current = key
        for k, row in self._buttons.items():
            active = k == key
            bg = T.CARD if active else T.BG_SOFT
            row.configure(bg=bg)
            self._labels[k].configure(bg=bg, fg=T.TEXT if active else T.TEXT_DIM)
            # 左侧竖条
            mark = row.winfo_children()[0]
            mark.configure(bg=T.ACCENT if active else T.BG_SOFT)
        self._on_select(key)


class Card(tk.Frame):
    """带 1px 边框的卡片"""

    def __init__(self, master: tk.Misc, pad: int = 16, **kw) -> None:
        super().__init__(master, bg=T.CARD, highlightbackground=T.LINE,
                         highlightthickness=1, **kw)
        self.body = tk.Frame(self, bg=T.CARD)
        self.body.pack(fill="both", expand=True, padx=pad, pady=pad)


class StatCard(Card):
    """数字 + 说明的小卡片"""

    def __init__(self, master: tk.Misc, title: str, value: str = "—",
                 color: str = T.TEXT) -> None:
        super().__init__(master, pad=T.STAT_PAD if hasattr(T, "STAT_PAD") else 14)
        tk.Label(self.body, text=title, bg=T.CARD, fg=T.TEXT_DIM,
                 font=T.FONT_SMALL, anchor="w").pack(fill="x")
        self.value = tk.Label(self.body, text=value, bg=T.CARD, fg=color,
                              font=("Microsoft YaHei UI", 20, "bold"), anchor="w")
        self.value.pack(fill="x", pady=(6, 0))
        self.sub = tk.Label(self.body, text="", bg=T.CARD, fg=T.TEXT_DIM,
                            font=T.FONT_SMALL, anchor="w")
        self.sub.pack(fill="x")

    def set(self, value: str, sub: str = "", color: str | None = None) -> None:
        self.value.configure(text=value)
        self.sub.configure(text=sub)
        if color:
            self.value.configure(fg=color)


class LogView(tk.Frame):
    """日志面板：按级别着色，自动滚动，最多保留 N 行"""

    COLORS = {"info": T.TEXT, "ok": T.OK, "warn": T.WARN, "err": T.ERR, "dim": T.TEXT_DIM}

    def __init__(self, master: tk.Misc, max_lines: int = 3000) -> None:
        super().__init__(master, bg=T.CARD, highlightbackground=T.LINE,
                         highlightthickness=1)
        self._max = max_lines
        self.text = tk.Text(self, bg=T.CARD, fg=T.TEXT, font=T.FONT_MONO,
                            borderwidth=0, wrap="word", padx=12, pady=10,
                            insertbackground=T.TEXT, state="disabled",
                            selectbackground=T.ACCENT_DARK)
        bar = ttk.Scrollbar(self, orient="vertical", command=self.text.yview)
        self.text.configure(yscrollcommand=bar.set)
        bar.pack(side="right", fill="y")
        self.text.pack(side="left", fill="both", expand=True)
        for level, color in self.COLORS.items():
            self.text.tag_configure(level, foreground=color)

    def write(self, level: str, message: str) -> None:
        self.text.configure(state="normal")
        self.text.insert("end", message.rstrip() + "\n", level if level in self.COLORS else "info")
        # 裁掉过老的行
        lines = int(self.text.index("end-1c").split(".")[0])
        if lines > self._max:
            self.text.delete("1.0", f"{lines - self._max}.0")
        self.text.see("end")
        self.text.configure(state="disabled")

    def clear(self) -> None:
        self.text.configure(state="normal")
        self.text.delete("1.0", "end")
        self.text.configure(state="disabled")


class ProgressRow(tk.Frame):
    """一行进度：左侧名字、右侧百分比、下方细进度条"""

    def __init__(self, master: tk.Misc, label: str = "", bg: str = T.CARD) -> None:
        super().__init__(master, bg=bg)
        self._bg = bg
        top = tk.Frame(self, bg=bg)
        top.pack(fill="x")
        self.name = tk.Label(top, text=label, bg=bg, fg=T.TEXT, font=T.FONT_UI, anchor="w")
        self.name.pack(side="left")
        self.pct = tk.Label(top, text="", bg=bg, fg=T.TEXT_DIM,
                            font=T.FONT_SMALL, anchor="e")
        self.pct.pack(side="right")

        self.bar = ttk.Progressbar(self, maximum=100.0, style="TProgressbar")
        self.bar.pack(fill="x", pady=(6, 0))

        self.note = tk.Label(self, text="", bg=bg, fg=T.TEXT_DIM,
                             font=T.FONT_SMALL, anchor="w")
        self.note.pack(fill="x", pady=(4, 0))

    def update(self, pct: float, name: str | None = None, note: str | None = None) -> None:
        self.bar["value"] = max(0.0, min(100.0, pct))
        self.pct.configure(text=f"{pct:.1f}%")
        if name is not None:
            self.name.configure(text=name)
        if note is not None:
            self.note.configure(text=note)


class Badge(tk.Label):
    """小圆角标签，例如「智慧树」「智慧职教」"""

    def __init__(self, master: tk.Misc, text: str, color: str = T.ACCENT,
                 bg_parent: str = T.CARD) -> None:
        super().__init__(master, text=f" {text} ", bg=color, fg="#ffffff",
                         font=("Microsoft YaHei UI", 8), padx=2, pady=1)
