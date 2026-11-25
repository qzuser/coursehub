"""可复用控件

ttk 的原生按钮/进度条在深色主题下很难看（方角 + 系统灰），所以这里用 Canvas
自己画：圆角按钮、圆角进度条。接口尽量跟 ttk 保持兼容（`configure(state=)`、
`cget("state")`、`bar["value"]`），页面代码不用大改。
"""

from __future__ import annotations

import tkinter as tk
import tkinter.font as tkfont
from typing import Callable

from . import theme as T


# ---------------------------------------------------------------- 圆角工具


def round_rect(cv: tk.Canvas, x1: float, y1: float, x2: float, y2: float,
               r: float, **kw) -> int:
    """Canvas 上的圆角矩形（smooth polygon 的经典画法）"""
    r = min(r, abs(x2 - x1) / 2, abs(y2 - y1) / 2)
    pts = [
        x1 + r, y1, x2 - r, y1, x2, y1,
        x2, y1 + r, x2, y2 - r, x2, y2,
        x2 - r, y2, x1 + r, y2, x1, y2,
        x1, y2 - r, x1, y1 + r, x1, y1,
    ]
    return cv.create_polygon(pts, smooth=True, **kw)


# ---------------------------------------------------------------- 按钮


class RoundButton(tk.Canvas):
    """圆角按钮

    kind:
      normal  次要操作（灰底）
      accent  主操作（蓝底）
      ghost   轻量（透明底，hover 才显形）
      danger  危险（红字）
    """

    PALETTE = {
        "normal": (T.CARD_HOVER, T.TEXT, T.LINE),
        "accent": (T.ACCENT, "#ffffff", T.ACCENT),
        "ghost": (T.BG_SOFT, T.TEXT_DIM, T.BG_SOFT),
        "danger": (T.ERR_SOFT, T.ERR, T.ERR_SOFT),
    }

    def __init__(self, master: tk.Misc, text: str = "", command: Callable | None = None,
                 kind: str = "normal", width: int | None = None, height: int = 32,
                 padx: int = 18, radius: int = T.R_SM, state: str = "normal",
                 bg_parent: str = T.BG) -> None:
        self._kind = kind if kind in self.PALETTE else "normal"
        self._fill, self._fg, self._border = self.PALETTE[self._kind]
        self._bg_parent = bg_parent
        self._text = text
        self._command = command
        self._state = state
        self._hover = False
        self._height = height
        self._radius = radius
        self._padx = padx

        # 量文字宽度
        font = T.FONT_UI
        probe = tkfont.Font(family=font[0], size=font[1])
        tw = probe.measure(text) if text else 0

        # width 按 ttk.Button 的语义 =「字符数」，不是像素！
        # 之前当成像素用，工具页传 width=14 就变成 14px 宽，
        # 65px 的文字直接被裁掉——表现就是按钮上的字看不见/重叠。
        if width is not None:
            per_char = probe.measure("0")          # 半角字符宽 ≈ 8px
            w = max(int(width) * per_char + padx * 2, tw + padx * 2)
        else:
            w = tw + padx * 2

        super().__init__(master, width=w, height=height, bg=bg_parent,
                         highlightthickness=0, bd=0, cursor="hand2")
        self._draw()

        self.bind("<Enter>", self._on_enter)
        self.bind("<Leave>", self._on_leave)
        self.bind("<Button-1>", self._on_press)
        self.bind("<ButtonRelease-1>", self._on_release)

    # ---- 绘制 ----

    def _draw(self) -> None:
        self.delete("all")
        w = int(self["width"])
        h = int(self["height"])
        fill, fg = self._fill, self._fg

        if self._state == "disabled":
            fill = T.BG_SOFT
            fg = T.TEXT_FAINT
        elif self._hover and self._state != "disabled":
            fill = self._hover_fill()
            if self._kind == "accent":
                fg = "#ffffff"

        round_rect(self, 1, 1, w - 1, h - 1, self._radius, fill=fill, outline="")
        self.create_text(w / 2, h / 2, text=self._text, fill=fg,
                         font=T.FONT_UI)

    def _hover_fill(self) -> str:
        return {
            "normal": T.CARD_ACTIVE,
            "accent": T.ACCENT_HOVER,
            "ghost": T.CARD,
            "danger": T.ERR,
        }.get(self._kind, T.CARD_HOVER)

    # ---- 事件 ----

    def _on_enter(self, _e) -> None:
        if self._state == "disabled":
            return
        self._hover = True
        self._draw()

    def _on_leave(self, _e) -> None:
        self._hover = False
        self._draw()

    def _on_press(self, _e) -> None:
        if self._state == "disabled":
            return
        self.move("all", 0, 1)

    def _on_release(self, _e) -> None:
        if self._state == "disabled":
            return
        self.move("all", 0, -1)
        if self._command is not None:
            try:
                self._command()
            except Exception as exc:  # noqa: BLE001
                print(f"[RoundButton] {exc}")

    # ---- 兼容 ttk 的接口 ----

    def configure(self, cnf=None, **kw):  # type: ignore[override]
        cnf = dict(cnf or {})
        cnf.update(kw)
        if "text" in cnf:
            self._text = str(cnf.pop("text"))
            font = T.FONT_UI
            probe = tkfont.Font(family=font[0], size=font[1])
            need = probe.measure(self._text) + self._padx * 2
            if need > int(self["width"]):
                self["width"] = need
        if "state" in cnf:
            self._state = str(cnf.pop("state"))
        if "command" in cnf:
            self._command = cnf.pop("command")
        if cnf:
            super().configure(cnf)
        self._draw()
        return self

    config = configure

    def cget(self, key):  # type: ignore[override]
        if key == "text":
            return self._text
        if key == "state":
            return self._state
        if key == "command":
            return self._command
        return super().cget(key)

    def __getitem__(self, key):  # type: ignore[override]
        return self.cget(key)

    def invoke(self) -> None:
        if self._state != "disabled" and self._command is not None:
            self._command()


# ---------------------------------------------------------------- 卡片


class Card(tk.Frame):
    """带 1px 边框的卡片

    tkinter 没有阴影，用「更亮的边框 + 比背景亮一档的底色」做出浮起来的感觉。
    """

    def __init__(self, master: tk.Misc, pad: int = 16, title: str = "",
                 subtitle: str = "", **kw) -> None:
        super().__init__(master, bg=T.CARD, highlightbackground=T.LINE,
                         highlightcolor=T.LINE, highlightthickness=1, **kw)
        self.body = tk.Frame(self, bg=T.CARD)
        self.body.pack(fill="both", expand=True, padx=pad, pady=pad)

        if title:
            tk.Label(self.body, text=title, bg=T.CARD, fg=T.TEXT,
                     font=T.FONT_H2, anchor="w").pack(fill="x")
        if subtitle:
            tk.Label(self.body, text=subtitle, bg=T.CARD, fg=T.TEXT_DIM,
                     font=T.FONT_SMALL, anchor="w", justify="left").pack(
                fill="x", pady=(3, 0))
        if title or subtitle:
            tk.Frame(self.body, bg=T.CARD, height=12).pack(fill="x")


class StatCard(Card):
    """数字 + 说明的小卡片"""

    def __init__(self, master: tk.Misc, title: str, value: str = "—",
                 color: str = T.TEXT) -> None:
        super().__init__(master, pad=16)
        tk.Label(self.body, text=title, bg=T.CARD, fg=T.TEXT_DIM,
                 font=T.FONT_SMALL, anchor="w").pack(fill="x")
        self.value = tk.Label(self.body, text=value, bg=T.CARD, fg=color,
                              font=T.FONT_NUM, anchor="w")
        self.value.pack(fill="x", pady=(8, 0))
        self.sub = tk.Label(self.body, text="", bg=T.CARD, fg=T.TEXT_FAINT,
                            font=T.FONT_SMALL, anchor="w")
        self.sub.pack(fill="x")

    def set(self, value: str, sub: str = "", color: str | None = None) -> None:
        self.value.configure(text=value)
        self.sub.configure(text=sub)
        if color:
            self.value.configure(fg=color)


# ---------------------------------------------------------------- 日志


class LogView(tk.Frame):
    """日志面板：按级别着色，自动滚动，最多保留 N 行"""

    COLORS = {
        "info": T.TEXT_MID,
        "ok": T.OK,
        "warn": T.WARN,
        "err": T.ERR,
        "dim": T.TEXT_FAINT,
    }

    def __init__(self, master: tk.Misc, max_lines: int = 3000) -> None:
        super().__init__(master, bg=T.CARD, highlightbackground=T.LINE,
                         highlightthickness=1)
        self._max = max_lines
        self.text = tk.Text(self, bg=T.CARD, fg=T.TEXT_MID, font=T.FONT_MONO,
                            borderwidth=0, wrap="word", padx=16, pady=14,
                            insertbackground=T.TEXT, state="disabled",
                            selectbackground=T.ACCENT_SOFT,
                            spacing1=1, spacing3=2)
        bar = tk.Scrollbar(self, orient="vertical", command=self.text.yview,
                           width=8, bg=T.LINE, troughcolor=T.CARD,
                           activebackground=T.TEXT_FAINT, borderwidth=0,
                           highlightthickness=0, relief="flat")
        self.text.configure(yscrollcommand=bar.set)
        bar.pack(side="right", fill="y")
        self.text.pack(side="left", fill="both", expand=True)
        for level, color in self.COLORS.items():
            self.text.tag_configure(level, foreground=color)

    def write(self, level: str, message: str) -> None:
        self.text.configure(state="normal")
        self.text.insert("end", message.rstrip() + "\n",
                         level if level in self.COLORS else "info")
        lines = int(self.text.index("end-1c").split(".")[0])
        if lines > self._max:
            self.text.delete("1.0", f"{lines - self._max}.0")
        self.text.see("end")
        self.text.configure(state="disabled")

    def clear(self) -> None:
        self.text.configure(state="normal")
        self.text.delete("1.0", "end")
        self.text.configure(state="disabled")


# ---------------------------------------------------------------- 进度条


class RoundProgress(tk.Canvas):
    """圆角进度条

    兼容 ttk.Progressbar 的两个常用写法：
        bar["value"] = 42.0
        bar.configure(maximum=100.0)
    """

    def __init__(self, master: tk.Misc, maximum: float = 100.0,
                 height: int = 8, radius: int = 4,
                 bg_parent: str = T.CARD, show_text: bool = False) -> None:
        super().__init__(master, height=height, bg=bg_parent,
                         highlightthickness=0, bd=0)
        self._max = maximum
        self._value = 0.0
        self._h = height
        self._r = radius
        self._show_text = show_text
        self.bind("<Configure>", lambda _e: self._draw())
        self._draw()

    def _draw(self) -> None:
        self.delete("all")
        w = self.winfo_width() or int(self["width"])
        h = self._h
        if w <= 2:
            return
        # 轨道
        round_rect(self, 0, 0, w, h, self._r, fill=T.BG_SOFT, outline="")
        # 进度
        ratio = max(0.0, min(1.0, self._value / self._max if self._max else 0.0))
        if ratio > 0:
            filled = max(self._r * 2, w * ratio)
            round_rect(self, 0, 0, filled, h, self._r, fill=T.ACCENT, outline="")
        if self._show_text:
            self.create_text(w / 2, h / 2, text=f"{ratio * 100:.0f}%",
                             fill=T.TEXT, font=T.FONT_TINY)

    def set(self, value: float) -> None:
        self._value = float(value)
        self._draw()

    def configure(self, cnf=None, **kw):  # type: ignore[override]
        cnf = dict(cnf or {})
        cnf.update(kw)
        if "value" in cnf:
            self._value = float(cnf.pop("value"))
        if "maximum" in cnf:
            self._max = float(cnf.pop("maximum"))
        if cnf:
            super().configure(cnf)
        self._draw()
        return self

    config = configure

    def cget(self, key):  # type: ignore[override]
        if key == "value":
            return self._value
        if key == "maximum":
            return self._max
        return super().cget(key)

    def __getitem__(self, key):  # type: ignore[override]
        # tkinter 的 Misc.__getitem__ 直接 tk.call('cget', ...)，绕过我们的 cget，
        # 读 bar["value"] 会报 unknown option "-value"。这里接管。
        return self.cget(key)

    def __setitem__(self, key, value) -> None:  # type: ignore[override]
        if key == "value":
            self.set(value)
        elif key in ("maximum", "max"):
            self._max = float(value)
            self._draw()
        else:
            super().__setitem__(key, value)


# ---------------------------------------------------------------- 进度行


class ProgressRow(tk.Frame):
    """一行进度：左侧名字、右侧百分比、下方圆角进度条"""

    def __init__(self, master: tk.Misc, label: str = "",
                 bg: str = T.CARD) -> None:
        super().__init__(master, bg=bg)
        self._bg = bg
        top = tk.Frame(self, bg=bg)
        top.pack(fill="x")
        self.name = tk.Label(top, text=label, bg=bg, fg=T.TEXT,
                             font=T.FONT_UI, anchor="w")
        self.name.pack(side="left")
        self.pct = tk.Label(top, text="", bg=bg, fg=T.TEXT_DIM,
                            font=T.FONT_SMALL, anchor="e")
        self.pct.pack(side="right")

        self.bar = RoundProgress(self, height=8, bg_parent=bg)
        self.bar.pack(fill="x", pady=(8, 0))

        self.note = tk.Label(self, text="", bg=bg, fg=T.TEXT_FAINT,
                             font=T.FONT_SMALL, anchor="w")
        self.note.pack(fill="x", pady=(5, 0))

    def update(self, pct: float, name: str | None = None,
               note: str | None = None) -> None:
        self.bar.set(max(0.0, min(100.0, pct)))
        self.pct.configure(text=f"{pct:.1f}%")
        if name is not None:
            self.name.configure(text=name)
        if note is not None:
            self.note.configure(text=note)


# ---------------------------------------------------------------- 可滚动容器


class ScrollFrame(tk.Frame):
    """内容比窗口高时自动出竖向滚动条

    小屏（1366x768 / 1280x720）上设置页一屏放不下，没有这个底部的
    「保存设置」按钮就被裁到屏幕外了。

    要点：
    - inner 的宽度始终等于 canvas 宽度（横向不滚）
    - 内容比可视区矮时把滚动条收起来，免得白占 8px
    - 滚轮只在指针进入这个区域时接管（用 <Enter>/<Leave> 而不是 bind_all，
      否则会抢掉别处的滚轮）
    """

    def __init__(self, master: tk.Misc, bg: str = T.BG, pad: int = 0) -> None:
        super().__init__(master, bg=bg)
        self._bg = bg

        self.canvas = tk.Canvas(self, bg=bg, highlightthickness=0, bd=0)
        self.vsb = tk.Scrollbar(self, orient="vertical", command=self.canvas.yview,
                                width=8, bg=T.LINE, troughcolor=bg,
                                activebackground=T.TEXT_FAINT, borderwidth=0,
                                highlightthickness=0, relief="flat")
        self.canvas.configure(yscrollcommand=self._on_scroll_set)
        self.canvas.pack(side="left", fill="both", expand=True)

        self.inner = tk.Frame(self.canvas, bg=bg)
        self._win = self.canvas.create_window((pad, pad), window=self.inner, anchor="nw")

        self.inner.bind("<Configure>", self._on_inner)
        self.canvas.bind("<Configure>", self._on_canvas)
        self.canvas.bind("<Enter>", self._bind_wheel)
        self.canvas.bind("<Leave>", self._unbind_wheel)

    # ---- 尺寸 ----

    def _on_inner(self, _e=None) -> None:
        self.canvas.configure(scrollregion=self.canvas.bbox("all"))

    def _on_canvas(self, e) -> None:
        self.canvas.itemconfigure(self._win, width=max(1, e.width - 2))
        self._on_inner()

    def _on_scroll_set(self, low: str, high: str) -> None:
        need = not (float(low) <= 0.0 and float(high) >= 1.0)
        if need and not self.vsb.winfo_ismapped():
            self.vsb.pack(side="right", fill="y")
        elif not need and self.vsb.winfo_ismapped():
            self.vsb.pack_forget()
        self.vsb.set(low, high)

    # ---- 滚轮 ----

    def _bind_wheel(self, _e=None) -> None:
        self.canvas.bind_all("<MouseWheel>", self._on_wheel)

    def _unbind_wheel(self, _e=None) -> None:
        self.canvas.unbind_all("<MouseWheel>")

    def _on_wheel(self, e) -> None:
        if self.vsb.winfo_ismapped():
            self.canvas.yview_scroll(int(-e.delta / 120), "units")


# ---------------------------------------------------------------- 侧边栏


class Sidebar(tk.Frame):
    """左侧导航：一列按钮，选中项高亮 + 左侧竖条"""

    def __init__(self, master: tk.Misc, items: list[tuple[str, str, str]],
                 on_select: Callable[[str], None]) -> None:
        super().__init__(master, bg=T.BG_SOFT, width=196)
        self.pack_propagate(False)
        self._on_select = on_select
        self._buttons: dict[str, tk.Frame] = {}
        self._labels: dict[str, tk.Label] = {}
        self._marks: dict[str, tk.Frame] = {}
        self._current = ""

        head = tk.Frame(self, bg=T.BG_SOFT, height=84)
        head.pack(fill="x")
        head.pack_propagate(False)
        tk.Label(head, text="CourseHub", bg=T.BG_SOFT, fg=T.TEXT,
                 font=(T.FAMILY, 14, "bold")).pack(side="left", padx=20, pady=27)
        tk.Label(head, text="三平台", bg=T.ACCENT_SOFT, fg=T.ACCENT,
                 font=T.FONT_TINY, padx=6, pady=2).pack(side="left")

        tk.Frame(self, bg=T.LINE, height=1).pack(fill="x", padx=16)

        body = tk.Frame(self, bg=T.BG_SOFT)
        body.pack(fill="both", expand=True, pady=(14, 0))

        for key, icon, text in items:
            row = tk.Frame(body, bg=T.BG_SOFT)
            row.pack(fill="x", padx=10, pady=3)
            mark = tk.Frame(row, bg=T.BG_SOFT, width=3)
            mark.pack(side="left", fill="y")
            lab = tk.Label(row, text=f" {icon}   {text}", bg=T.BG_SOFT, fg=T.TEXT_DIM,
                           font=T.FONT_UI, anchor="w", padx=12, pady=10)
            lab.pack(side="left", fill="x", expand=True)
            for w in (row, lab):
                w.bind("<Button-1>", lambda _e, k=key: self.select(k))
                w.bind("<Enter>", lambda _e, k=key: self._hover(k, True))
                w.bind("<Leave>", lambda _e, k=key: self._hover(k, False))
            self._buttons[key] = row
            self._labels[key] = lab
            self._marks[key] = mark

        self.footer = tk.Label(self, text="", bg=T.BG_SOFT, fg=T.TEXT_FAINT,
                               font=T.FONT_TINY, anchor="w", padx=20, pady=14)
        self.footer.pack(side="bottom", fill="x")

    def _hover(self, key: str, inside: bool) -> None:
        if key == self._current:
            return
        color = T.CARD if inside else T.BG_SOFT
        self._buttons[key].configure(bg=color)
        self._labels[key].configure(bg=color,
                                    fg=T.TEXT_MID if inside else T.TEXT_DIM)

    def select(self, key: str) -> None:
        self._current = key
        for k, row in self._buttons.items():
            active = k == key
            bg = T.ACCENT_SOFT if active else T.BG_SOFT
            row.configure(bg=bg)
            self._labels[k].configure(bg=bg, fg=T.ACCENT if active else T.TEXT_DIM)
            self._marks[k].configure(bg=T.ACCENT if active else T.BG_SOFT)
        self._on_select(key)


class Badge(tk.Label):
    """小标签，例如「智慧树」「学习通」"""

    def __init__(self, master: tk.Misc, text: str, fg: str = T.ACCENT,
                 bg: str = T.ACCENT_SOFT) -> None:
        super().__init__(master, text=f" {text} ", bg=bg, fg=fg,
                         font=T.FONT_TINY, padx=3, pady=1)
