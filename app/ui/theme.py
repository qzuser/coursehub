"""配色与 ttk 主题

深色为主，参照 VS Code / 微信深色那种低饱和的灰底 + 一个蓝色强调色。
所有颜色集中在这里，改主题只动这一个文件。
"""

from __future__ import annotations

import tkinter as tk
from tkinter import ttk

# ---- 颜色 ----
BG = "#14161a"          # 窗口底色
BG_SOFT = "#1b1e24"     # 侧边栏
CARD = "#22262e"        # 卡片
CARD_HOVER = "#282d37"
LINE = "#2e333d"        # 分割线
TEXT = "#e6e8ec"
TEXT_DIM = "#8b929e"
ACCENT = "#4f8cff"
ACCENT_DARK = "#3d70d0"
OK = "#3ecf8e"
WARN = "#f5a524"
ERR = "#f0546a"

# ---- 字体 ----
FONT_UI = ("Microsoft YaHei UI", 10)
FONT_SMALL = ("Microsoft YaHei UI", 9)
FONT_TITLE = ("Microsoft YaHei UI", 16, "bold")
FONT_H2 = ("Microsoft YaHei UI", 12, "bold")
FONT_MONO = ("Consolas", 9)


def apply(root: tk.Misc) -> ttk.Style:
    """把样式装到 ttk 上"""
    style = ttk.Style(root)
    try:
        style.theme_use("clam")     # clam 才好改颜色
    except tk.TclError:
        pass

    root.configure(bg=BG)

    # 普通框架
    style.configure("TFrame", background=BG)
    style.configure("Card.TFrame", background=CARD)

    # 文字
    style.configure("TLabel", background=BG, foreground=TEXT, font=FONT_UI)
    style.configure("Dim.TLabel", background=BG, foreground=TEXT_DIM, font=FONT_SMALL)
    style.configure("Title.TLabel", background=BG, foreground=TEXT, font=FONT_TITLE)
    style.configure("H2.TLabel", background=BG, foreground=TEXT, font=FONT_H2)
    style.configure("Card.TLabel", background=CARD, foreground=TEXT, font=FONT_UI)
    style.configure("CardDim.TLabel", background=CARD, foreground=TEXT_DIM, font=FONT_SMALL)

    # 按钮
    style.configure(
        "TButton",
        background=CARD,
        foreground=TEXT,
        borderwidth=0,
        focusthickness=0,
        padding=(14, 8),
        font=FONT_UI,
    )
    style.map("TButton", background=[("active", CARD_HOVER), ("disabled", BG_SOFT)])

    style.configure(
        "Accent.TButton",
        background=ACCENT,
        foreground="#ffffff",
        borderwidth=0,
        padding=(16, 9),
        font=FONT_UI,
    )
    style.map("Accent.TButton",
              background=[("active", ACCENT_DARK), ("disabled", "#39404d")])

    style.configure("Ghost.TButton", background=BG_SOFT, foreground=TEXT_DIM,
                    padding=(12, 7), font=FONT_SMALL)
    style.map("Ghost.TButton", background=[("active", CARD)])

    # 输入框
    style.configure("TEntry", fieldbackground=BG_SOFT, background=BG_SOFT,
                    foreground=TEXT, borderwidth=0, insertcolor=TEXT, padding=8)
    style.configure("TCombobox", fieldbackground=BG_SOFT, background=BG_SOFT,
                    foreground=TEXT, borderwidth=0, padding=6)
    style.map("TCombobox", fieldbackground=[("readonly", BG_SOFT)])

    # 勾选框
    style.configure("TCheckbutton", background=BG, foreground=TEXT, font=FONT_UI,
                    focusthickness=0)
    style.map("TCheckbutton", background=[("active", BG)],
              foreground=[("disabled", TEXT_DIM)])

    # 进度条
    style.configure("TProgressbar", background=ACCENT, troughcolor=BG_SOFT,
                    borderwidth=0, thickness=6)

    # Treeview（课程表）
    style.configure("Treeview",
                    background=CARD, fieldbackground=CARD, foreground=TEXT,
                    borderwidth=0, rowheight=30, font=FONT_UI)
    style.configure("Treeview.Heading",
                    background=BG_SOFT, foreground=TEXT_DIM,
                    borderwidth=0, font=FONT_SMALL, padding=(8, 8))
    style.map("Treeview",
              background=[("selected", ACCENT_DARK)],
              foreground=[("selected", "#ffffff")])
    style.map("Treeview.Heading", background=[("active", BG_SOFT)])

    # Notebook（以后可能用）
    style.configure("TNotebook", background=BG, borderwidth=0)
    style.configure("TNotebook.Tab", background=BG_SOFT, foreground=TEXT_DIM,
                    padding=(16, 8), font=FONT_UI)
    style.map("TNotebook.Tab",
              background=[("selected", CARD)],
              foreground=[("selected", TEXT)])

    return style
