"""配色与 ttk 主题

深色为主，参照 VS Code / 微信深色那种低饱和的灰底 + 一个蓝色强调色。
所有颜色集中在这里，改主题只动这一个文件。
"""

from __future__ import annotations

import tkinter as tk
from tkinter import ttk

# ---- 颜色（偏冷灰阶，层次分明）----
BG = "#0f1115"          # 窗口底色（更深，让卡片浮起来）
BG_SOFT = "#161920"     # 侧边栏
CARD = "#1c2027"        # 卡片
CARD_HOVER = "#242932"
CARD_ACTIVE = "#2b3140"
LINE = "#272c36"        # 分割线
LINE_SOFT = "#1f242c"
TEXT = "#eceef2"
TEXT_MID = "#b9c0cc"
TEXT_DIM = "#7b8391"
TEXT_FAINT = "#525a68"

ACCENT = "#5b8dff"      # 主色（比原来柔和一点）
ACCENT_HOVER = "#74a1ff"
ACCENT_DARK = "#3f6fd4"
ACCENT_SOFT = "#22304d"  # 主色的极淡版，做选中底

OK = "#42d392"
OK_SOFT = "#17342a"
WARN = "#e8a33d"
WARN_SOFT = "#33270f"
ERR = "#ef5f75"
ERR_SOFT = "#361a20"

# ---- 字体 ----
FAMILY = "Microsoft YaHei UI"
FONT_UI = (FAMILY, 10)
FONT_SMALL = (FAMILY, 9)
FONT_TINY = (FAMILY, 8)
FONT_TITLE = (FAMILY, 15, "bold")
FONT_H2 = (FAMILY, 11, "bold")
FONT_NUM = ("Segoe UI", 21, "bold")
FONT_MONO = ("Consolas", 9)

# ---- 圆角 ----
R_SM = 6
R_MD = 9
R_LG = 12


def apply(root: tk.Misc) -> ttk.Style:
    """把样式装到 ttk 上（只剩下还留着的原生控件需要）"""
    style = ttk.Style(root)
    try:
        style.theme_use("clam")
    except tk.TclError:
        pass

    root.configure(bg=BG)

    style.configure("TFrame", background=BG)
    style.configure("Card.TFrame", background=CARD)

    style.configure("TLabel", background=BG, foreground=TEXT, font=FONT_UI)
    style.configure("Dim.TLabel", background=BG, foreground=TEXT_DIM, font=FONT_SMALL)
    style.configure("Title.TLabel", background=BG, foreground=TEXT, font=FONT_TITLE)
    style.configure("H2.TLabel", background=BG, foreground=TEXT, font=FONT_H2)
    style.configure("Card.TLabel", background=CARD, foreground=TEXT, font=FONT_UI)
    style.configure("CardDim.TLabel", background=CARD, foreground=TEXT_DIM, font=FONT_SMALL)

    # 输入框：内嵌感（深色底 + 细边）
    style.configure("TEntry", fieldbackground=BG_SOFT, background=BG_SOFT,
                    foreground=TEXT, borderwidth=0, insertcolor=ACCENT,
                    padding=(10, 7), relief="flat")
    style.map("TEntry", fieldbackground=[("focus", CARD_HOVER)],
              bordercolor=[("focus", ACCENT)])
    style.configure("TCombobox", fieldbackground=BG_SOFT, background=BG_SOFT,
                    foreground=TEXT, borderwidth=0, padding=6, arrowcolor=TEXT_DIM)

    style.configure("TCheckbutton", background=CARD, foreground=TEXT, font=FONT_UI,
                    focusthickness=0)
    style.map("TCheckbutton", background=[("active", CARD)])

    # Treeview：斑马纹 + 更高行 + 更淡的表头
    style.configure("Treeview",
                    background=CARD, fieldbackground=CARD, foreground=TEXT,
                    borderwidth=0, rowheight=34, font=FONT_UI)
    style.configure("Treeview.Heading",
                    background=BG_SOFT, foreground=TEXT_DIM,
                    borderwidth=0, font=FONT_SMALL, padding=(10, 10), relief="flat")
    style.map("Treeview",
              background=[("selected", ACCENT_SOFT)],
              foreground=[("selected", TEXT)])
    style.map("Treeview.Heading",
              background=[("active", CARD_HOVER)],
              foreground=[("active", TEXT)])

    # 滚动条：细、无箭头、悬停才亮
    style.configure("Vertical.TScrollbar",
                    background=LINE, troughcolor=CARD, borderwidth=0,
                    arrowcolor=BG, width=8, relief="flat")
    style.map("Vertical.TScrollbar",
              background=[("active", TEXT_FAINT), ("!active", LINE)])

    style.configure("TNotebook", background=BG, borderwidth=0)
    style.configure("TNotebook.Tab", background=BG_SOFT, foreground=TEXT_DIM,
                    padding=(16, 8), font=FONT_UI)

    return style
