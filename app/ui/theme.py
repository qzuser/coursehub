"""主题：复刻 SpiritScout koliten（Salt UI / Compose Desktop）的设计语言

设计原则（取自参考项目 workspace.css 第一行）：
    "表面划分区域，字重表达层级，颜色只表达状态或交互。"

因此：
- 大量中性灰阶表面，边框极细，圆角克制（6~12px）
- 标题/正文/次要文字靠字重和灰度分层，不靠颜色
- 颜色只留给：主交互（accent）、成功（ok）、警告（warn）、失败（bad）
- 默认浅色工作台，可切深色（参考项目 SaltConfigs.default(isDarkTheme=...)）

动态切换：控件创建时按当前调色板取色，并打上 role 标记；
apply_tree(widget) 递归按 role 重设颜色，实现不重启换肤。
"""

from __future__ import annotations

import tkinter as tk
from tkinter import ttk

# ---------------------------------------------------------------- 调色板

LIGHT = {
    "bg": "#f4f5f7",            # 窗口底
    "surface": "#ffffff",       # 卡片/主表面
    "surface_2": "#eceef1",     # 次级表面（hover / 输入框底）
    "sidebar": "#fafbfc",       # 侧边栏
    "line": "#e3e6ea",          # 细边框
    "line_strong": "#d2d7de",
    "ink": "#1c2026",           # 主文字
    "ink_2": "#5c6570",         # 次要文字
    "ink_3": "#8b949f",         # 更次
    "accent": "#3b6fd4",        # 主交互（Salt highlight 蓝）
    "accent_strong": "#2f5cba",
    "accent_soft": "#e8effc",   # 选中底
    "on_accent": "#ffffff",
    "ok": "#1f9d63", "ok_soft": "#e3f6ec",
    "warn": "#c47f16", "warn_soft": "#fdf1dc",
    "bad": "#d13b4c", "bad_soft": "#fdeaec",
    "shadow": "#000000",
}

DARK = {
    "bg": "#14161a",
    "surface": "#1c1f25",
    "surface_2": "#252932",
    "sidebar": "#181b21",
    "line": "#2b3038",
    "line_strong": "#3a414c",
    "ink": "#eceef2",
    "ink_2": "#aab2bf",
    "ink_3": "#7b8391",
    "accent": "#5b8dff",
    "accent_strong": "#74a1ff",
    "accent_soft": "#22304d",
    "on_accent": "#ffffff",
    "ok": "#42d392", "ok_soft": "#17342a",
    "warn": "#e8a33d", "warn_soft": "#33270f",
    "bad": "#ef5f75", "bad_soft": "#361a20",
    "shadow": "#000000",
}

# 当前调色板（模块级引用，配套 with 语句切换）
P = dict(LIGHT)
DARK_MODE = False

# ---- 兼容旧常量名（各页面 import 的是这些）----
# 用函数动态取，避免切换主题后常量还是旧值
def c(name: str) -> str:
    return P.get(name, LIGHT.get(name, "#888888"))


class _Proxy:
    """让 `T.BG` 始终读到当前调色板"""
    def __getattr__(self, key):
        mapping = {
            "BG": "bg", "BG_SOFT": "surface_2", "SIDEBAR": "sidebar",
            "CARD": "surface", "CARD_HOVER": "surface_2", "CARD_ACTIVE": "accent_soft",
            "LINE": "line", "LINE_SOFT": "line", "LINE_STRONG": "line_strong",
            "TEXT": "ink", "TEXT_MID": "ink_2", "TEXT_DIM": "ink_2",
            "TEXT_FAINT": "ink_3",
            "ACCENT": "accent", "ACCENT_HOVER": "accent_strong",
            "ACCENT_DARK": "accent_strong", "ACCENT_SOFT": "accent_soft",
            "ON_ACCENT": "on_accent",
            "OK": "ok", "OK_SOFT": "ok_soft",
            "WARN": "warn", "WARN_SOFT": "warn_soft",
            "ERR": "bad", "ERR_SOFT": "bad_soft",
        }
        return c(mapping.get(key, key.lower()))


T = _Proxy()

# ---- 字体（精密工作台：字重分层）----
FAMILY = "Microsoft YaHei UI"
FONT_UI = (FAMILY, 10)
FONT_SMALL = (FAMILY, 9)
FONT_TINY = (FAMILY, 8)
FONT_TITLE = (FAMILY, 16, "bold")     # PageHeader 大标题
FONT_H2 = (FAMILY, 11, "bold")        # 区块标题
FONT_BODY = (FAMILY, 10)              # 正文
FONT_NUM = ("Segoe UI", 20, "bold")   # 指标数字
FONT_MONO = ("Consolas", 9)

# ---- 圆角 ----
R_SM, R_MD, R_LG = 6, 9, 12


def set_theme(dark: bool) -> None:
    """切换调色板（控件颜色需再调用 apply_tree）"""
    global P, DARK_MODE
    DARK_MODE = bool(dark)
    P = dict(DARK if dark else LIGHT)


def is_dark() -> bool:
    return DARK_MODE


# ---------------------------------------------------------------- ttk 样式

def apply(root: tk.Misc, style: ttk.Style | None = None) -> ttk.Style:
    """把当前调色板装进 ttk"""
    st = style or ttk.Style(root)
    try:
        st.theme_use("clam")
    except tk.TclError:
        pass
    root.configure(bg=c("bg"))

    st.configure("TFrame", background=c("bg"))
    st.configure("TLabel", background=c("bg"), foreground=c("ink"), font=FONT_UI)
    st.configure("Dim.TLabel", background=c("bg"), foreground=c("ink_2"), font=FONT_SMALL)

    # 输入框：细边框（Salt SpiritTextField 是 1dp stroke + subBackground）
    st.configure("TEntry", fieldbackground=c("surface"), background=c("surface"),
                 foreground=c("ink"), insertcolor=c("accent"), borderwidth=1,
                 relief="flat", padding=(12, 8))
    st.map("TEntry", bordercolor=[("focus", c("accent"))])
    st.configure("TCombobox", fieldbackground=c("surface"), background=c("surface"),
                 foreground=c("ink"), borderwidth=1, padding=6)
    st.map("TCombobox", fieldbackground=[("readonly", c("surface"))])

    st.configure("TCheckbutton", background=c("surface"), foreground=c("ink"),
                 font=FONT_UI, focusthickness=0)
    st.map("TCheckbutton", background=[("active", c("surface"))])

    # Treeview：交替底色靠 tag；表头淡、选中用 accent_soft
    st.configure("Treeview", background=c("surface"), fieldbackground=c("surface"),
                 foreground=c("ink"), borderwidth=0, rowheight=32, font=FONT_UI)
    st.configure("Treeview.Heading", background=c("surface_2"), foreground=c("ink_2"),
                 borderwidth=0, font=FONT_SMALL, padding=(10, 9), relief="flat")
    st.map("Treeview", background=[("selected", c("accent_soft"))],
           foreground=[("selected", c("accent"))])
    st.map("Treeview.Heading", background=[("active", c("surface"))],
           foreground=[("active", c("ink"))])

    st.configure("Vertical.TScrollbar", background=c("line_strong"),
                 troughcolor=c("surface"), borderwidth=0, width=8, relief="flat")

    st.configure("TNotebook", background=c("bg"), borderwidth=0)
    st.configure("TNotebook.Tab", background=c("surface_2"), foreground=c("ink_2"),
                 padding=(16, 8), font=FONT_UI)
    st.map("TNotebook.Tab", background=[("selected", c("surface"))],
           foreground=[("selected", c("ink"))])
    return st


def apply_tree(widget: tk.Misc) -> None:
    """按 role 标记递归重设颜色（换肤用）"""
    try:
        role = widget._theme_role  # type: ignore[attr-defined]
    except Exception:  # noqa: BLE001
        role = None
    if role:
        bg_key, fg_key = role
        try:
            kw = {}
            if bg_key:
                kw["bg"] = c(bg_key)
            if fg_key:
                kw["fg"] = c(fg_key)
            if kw:
                widget.configure(kw)
        except Exception:  # noqa: BLE001,S110
            pass
    try:
        for child in widget.winfo_children():
            apply_tree(child)
    except Exception:  # noqa: BLE001
        pass


def mark(widget: tk.Misc, bg: str | None, fg: str | None) -> tk.Misc:
    """给控件打 role 标记，供换肤遍历"""
    try:
        widget._theme_role = (bg, fg)  # type: ignore[attr-defined]
    except Exception:  # noqa: BLE001
        pass
    return widget
