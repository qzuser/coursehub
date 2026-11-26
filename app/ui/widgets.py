"""控件：复刻 SpiritScout koliten（Salt UI）的组件语言

关键组件：
- PageHeader    大标题 + 副标题 + 状态药丸 + 圆形图标按钮（参考 SpiritUi.PageHeader）
- IconButton    圆形图标按钮（参考 SpiritIconButton，CircleShape 36dp）
- StatusPill    状态药丸（圆角 50，成功绿/失败红）
- Card          细边框表面（1dp stroke + surface）
- RoundButton   圆角按钮（primary 用 accent，其余用表面色）
- RoundProgress 细进度条
- Sidebar       左侧导航 + 选中态
- LogView / ScrollFrame
"""

from __future__ import annotations

import tkinter as tk
import tkinter.font as tkfont
from tkinter import ttk
from typing import Callable

from . import theme as T


# ---------------------------------------------------------------- 圆角


def round_rect(cv: tk.Canvas, x1: float, y1: float, x2: float, y2: float,
               r: float, **kw) -> int:
    r = min(r, abs(x2 - x1) / 2, abs(y2 - y1) / 2)
    pts = [
        x1 + r, y1, x2 - r, y1, x2, y1,
        x2, y1 + r, x2, y2 - r, x2, y2,
        x2 - r, y2, x1 + r, y2, x1, y2,
        x1, y2 - r, x1, y1 + r, x1, y1,
    ]
    return cv.create_polygon(pts, smooth=True, **kw)


# ---------------------------------------------------------------- PageHeader


class PageHeader(tk.Frame):
    """SpiritUi.PageHeader：标题 + 副标题 + 状态药丸 + 右侧动作

    字重分层：标题 16 bold / 副标题 9 灰度。状态只用颜色表达。
    """

    def __init__(self, master: tk.Misc, title: str, subtitle: str = "",
                 actions: list[tuple[str, Callable]] | None = None) -> None:
        super().__init__(master, bg=T.c("bg"))
        T.mark(self, "bg", None)

        left = tk.Frame(self, bg=T.c("bg"))
        T.mark(left, "bg", None)
        left.pack(side="left", fill="y")
        tk.Label(left, text=title, bg=T.c("bg"), fg=T.c("ink"),
                 font=T.FONT_TITLE, anchor="w").pack(anchor="w")
        T.mark(left.winfo_children()[-1], "bg", "ink")
        if subtitle:
            tk.Label(left, text=subtitle, bg=T.c("bg"), fg=T.c("ink_2"),
                     font=T.FONT_SMALL, anchor="w").pack(anchor="w", pady=(3, 0))
            T.mark(left.winfo_children()[-1], "bg", "ink_2")

        right = tk.Frame(self, bg=T.c("bg"))
        T.mark(right, "bg", None)
        right.pack(side="right", fill="y")
        self.status = self.pill(right, "就绪", "ok")
        self.status.pack(side="left", padx=(0, 10))
        for label, cmd in (actions or []):
            IconButton(right, label[:1], cmd, tip=label).pack(side="left", padx=(0, 8))

    @staticmethod
    def pill(master: tk.Misc, text: str, tone: str = "ok") -> tk.Label:
        """StatusPill：圆角药丸，颜色只表达状态"""
        fg = T.c(tone if tone in ("ok", "warn", "bad", "accent") else "ok")
        bg = T.c(tone + "_soft" if tone + "_soft" in T.P else "ok_soft")
        lab = tk.Label(master, text=f"  {text}  ", bg=bg, fg=fg,
                       font=T.FONT_TINY)
        T.mark(lab, tone + "_soft", tone)
        return lab

    def set_status(self, text: str, tone: str = "ok") -> None:
        self.status.configure(text=f"  {text}  ")
        try:
            self.status._theme_role = (tone + "_soft", tone)  # type: ignore[attr-defined]
            self.status.configure(bg=T.c(tone + "_soft"), fg=T.c(tone))
        except Exception:  # noqa: BLE001
            pass


# ---------------------------------------------------------------- IconButton


class IconButton(tk.Canvas):
    """SpiritIconButton：36px 圆形按钮，hover 变色"""

    def __init__(self, master: tk.Misc, glyph: str, command: Callable | None,
                 tip: str = "", size: int = 30) -> None:
        super().__init__(master, width=size, height=size,
                         bg=T.c("bg"), highlightthickness=0, bd=0, cursor="hand2")
        T.mark(self, "bg", None)
        self._glyph = glyph
        self._cmd = command
        self._size = size
        self._tip = tip
        self._hover = False
        self._draw()
        self.bind("<Enter>", self._enter)
        self.bind("<Leave>", self._leave)
        self.bind("<Button-1>", self._press)

    def _draw(self) -> None:
        self.delete("all")
        s = self._size
        bg = T.c("accent_soft") if self._hover else T.c("surface_2")
        self.create_oval(1, 1, s - 1, s - 1, fill=bg, outline="")
        fg = T.c("accent") if self._hover else T.c("ink_2")
        self.create_text(s / 2, s / 2, text=self._glyph, fill=fg, font=T.FONT_UI)

    def _enter(self, _e) -> None:
        self._hover = True
        self._draw()

    def _leave(self, _e) -> None:
        self._hover = False
        self._draw()

    def _press(self, _e) -> None:
        if self._cmd is not None:
            try:
                self._cmd()
            except Exception as exc:  # noqa: BLE001
                print(f"[IconButton] {exc}")


# ---------------------------------------------------------------- 按钮


class RoundButton(tk.Canvas):
    """圆角按钮：primary 实色、normal/ghost 表面色、danger 红字

    width 语义同 ttk.Button = 字符数（不是像素！之前踩过这个坑）。
    """

    PALETTE = {
        "accent": ("accent", "on_accent", "accent"),
        "normal": ("surface_2", "ink", "line_strong"),
        "ghost": ("surface", "ink_2", "line"),
        "danger": ("bad_soft", "bad", "bad_soft"),
    }

    def __init__(self, master: tk.Misc, text: str = "", command: Callable | None = None,
                 kind: str = "normal", width: int | None = None, height: int = 32,
                 padx: int = 16, radius: int = T.R_SM, state: str = "normal",
                 bg_parent: str | None = None) -> None:
        self._kind = kind if kind in self.PALETTE else "normal"
        self._text = text
        self._command = command
        self._state = state
        self._hover = False
        self._height = height
        self._radius = radius
        self._padx = padx
        self._bg_parent = bg_parent or T.c("bg")

        font = T.FONT_UI
        probe = tkfont.Font(family=font[0], size=font[1])
        tw = probe.measure(text) if text else 0
        if width is not None:
            w = max(int(width) * probe.measure("0") + padx * 2, tw + padx * 2)
        else:
            w = tw + padx * 2

        super().__init__(master, width=w, height=height, bg=self._bg_parent,
                         highlightthickness=0, bd=0,
                         cursor="hand2" if state != "disabled" else "arrow")
        self._draw()
        self.bind("<Enter>", self._enter)
        self.bind("<Leave>", self._leave)
        self.bind("<Button-1>", self._press)

    def _fill_fg(self) -> tuple[str, str]:
        fill_key, fg_key, _ = self.PALETTE[self._kind]
        if self._state == "disabled":
            return T.c("surface_2"), T.c("ink_3")
        if self._hover:
            if self._kind == "accent":
                return T.c("accent_strong"), T.c("on_accent")
            return T.c("line"), T.c("ink")
        return T.c(fill_key), T.c(fg_key)

    def _draw(self) -> None:
        self.delete("all")
        w = int(self["width"])
        h = int(self["height"])
        fill, fg = self._fill_fg()
        round_rect(self, 1, 1, w - 1, h - 1, self._radius, fill=fill, outline="")
        self.create_text(w / 2, h / 2, text=self._text, fill=fg, font=T.FONT_UI)

    def refresh(self) -> None:
        """换肤后重画"""
        self.configure(bg=self._bg_parent)
        self._draw()

    def _enter(self, _e) -> None:
        if self._state != "disabled":
            self._hover = True
            self._draw()

    def _leave(self, _e) -> None:
        self._hover = False
        self._draw()

    def _press(self, _e) -> None:
        if self._state != "disabled" and self._command is not None:
            try:
                self._command()
            except Exception as exc:  # noqa: BLE001
                print(f"[RoundButton] {exc}")

    # ttk 兼容接口
    def configure(self, cnf=None, **kw):  # type: ignore[override]
        cnf = dict(cnf or {})
        cnf.update(kw)
        if "text" in cnf:
            self._text = str(cnf.pop("text"))
        if "state" in cnf:
            self._state = str(cnf.pop("state"))
            self.configure(cursor="hand2" if self._state != "disabled" else "arrow")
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
        return super().cget(key)

    def __getitem__(self, key):  # type: ignore[override]
        return self.cget(key)

    def invoke(self) -> None:
        if self._state != "disabled" and self._command is not None:
            self._command()


# ---------------------------------------------------------------- 卡片 / 指标


class Card(tk.Frame):
    """细边框表面（Salt Card：surface + 1dp stroke）"""

    def __init__(self, master: tk.Misc, pad: int = 16, title: str = "",
                 subtitle: str = "", **kw) -> None:
        super().__init__(master, bg=T.c("surface"),
                         highlightbackground=T.c("line"),
                         highlightcolor=T.c("line"),
                         highlightthickness=1, **kw)
        T.mark(self, "surface", None)
        self.body = tk.Frame(self, bg=T.c("surface"))
        T.mark(self.body, "surface", None)
        self.body.pack(fill="both", expand=True, padx=pad, pady=pad)
        if title:
            tk.Label(self.body, text=title, bg=T.c("surface"), fg=T.c("ink"),
                     font=T.FONT_H2, anchor="w").pack(fill="x")
            T.mark(self.body.winfo_children()[-1], "surface", "ink")
        if subtitle:
            tk.Label(self.body, text=subtitle, bg=T.c("surface"), fg=T.c("ink_2"),
                     font=T.FONT_SMALL, anchor="w", justify="left").pack(
                fill="x", pady=(3, 0))
            T.mark(self.body.winfo_children()[-1], "surface", "ink_2")
        if title or subtitle:
            tk.Frame(self.body, bg=T.c("surface"), height=10).pack(fill="x")


class StatCard(Card):
    """指标卡：数字大字重 + 说明文字（字重分层，不用颜色堆）"""

    def __init__(self, master: tk.Misc, title: str, value: str = "—",
                 tone: str = "ink") -> None:
        super().__init__(master, pad=14)
        tk.Label(self.body, text=title, bg=T.c("surface"), fg=T.c("ink_3"),
                 font=T.FONT_SMALL, anchor="w").pack(fill="x")
        T.mark(self.body.winfo_children()[-1], "surface", "ink_3")
        self.value = tk.Label(self.body, text=value, bg=T.c("surface"),
                              fg=T.c(tone), font=T.FONT_NUM, anchor="w")
        T.mark(self.value, "surface", tone)
        self.value.pack(fill="x", pady=(7, 0))
        self.sub = tk.Label(self.body, text="", bg=T.c("surface"), fg=T.c("ink_3"),
                            font=T.FONT_SMALL, anchor="w")
        T.mark(self.sub, "surface", "ink_3")
        self.sub.pack(fill="x")

    def set(self, value: str, sub: str = "", tone: str | None = None) -> None:
        self.value.configure(text=value)
        self.sub.configure(text=sub)
        if tone:
            self.value.configure(fg=T.c(tone))
            try:
                self.value._theme_role = ("surface", tone)  # type: ignore[attr-defined]
            except Exception:  # noqa: BLE001
                pass


# ---------------------------------------------------------------- 日志 / 进度


class LogView(tk.Frame):
    COLORS = {"info": "ink_2", "ok": "ok", "warn": "warn",
              "err": "bad", "dim": "ink_3"}

    def __init__(self, master: tk.Misc, max_lines: int = 3000) -> None:
        super().__init__(master, bg=T.c("surface"),
                         highlightbackground=T.c("line"), highlightthickness=1)
        self._max = max_lines
        self.text = tk.Text(self, bg=T.c("surface"), fg=T.c("ink_2"),
                            font=T.FONT_MONO, borderwidth=0, wrap="word",
                            padx=14, pady=12, insertbackground=T.c("accent"),
                            state="disabled", selectbackground=T.c("accent_soft"))
        bar = ttk.Scrollbar(self, orient="vertical", command=self.text.yview)
        self.text.configure(yscrollcommand=bar.set)
        bar.pack(side="right", fill="y")
        self.text.pack(side="left", fill="both", expand=True)
        for level, key in self.COLORS.items():
            self.text.tag_configure(level, foreground=T.c(key))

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


class RoundProgress(tk.Canvas):
    """细进度条（克制，不抢视觉）"""

    def __init__(self, master: tk.Misc, maximum: float = 100.0, height: int = 8,
                 radius: int = 4, bg_parent: str | None = None,
                 show_text: bool = False) -> None:
        super().__init__(master, height=height, bg=bg_parent or T.c("surface"),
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
        if w <= 2:
            return
        round_rect(self, 0, 0, w, self._h, self._r, fill=T.c("surface_2"), outline="")
        ratio = max(0.0, min(1.0, self._value / self._max if self._max else 0.0))
        if ratio > 0:
            filled = max(self._r * 2, w * ratio)
            round_rect(self, 0, 0, filled, self._h, self._r,
                       fill=T.c("accent"), outline="")
        if self._show_text:
            self.create_text(w / 2, self._h / 2, text=f"{ratio * 100:.0f}%",
                             fill=T.c("ink"), font=T.FONT_TINY)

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
        return self.cget(key)

    def __setitem__(self, key, value) -> None:  # type: ignore[override]
        if key == "value":
            self.set(value)
        elif key in ("maximum", "max"):
            self._max = float(value)
            self._draw()
        else:
            super().__setitem__(key, value)


class ProgressRow(tk.Frame):
    def __init__(self, master: tk.Misc, label: str = "", bg: str | None = None) -> None:
        bg = bg or T.c("surface")
        super().__init__(master, bg=bg)
        top = tk.Frame(self, bg=bg)
        top.pack(fill="x")
        self.name = tk.Label(top, text=label, bg=bg, fg=T.c("ink"), font=T.FONT_UI)
        self.name.pack(side="left")
        self.pct = tk.Label(top, text="", bg=bg, fg=T.c("ink_2"), font=T.FONT_SMALL)
        self.pct.pack(side="right")
        self.bar = RoundProgress(self, height=7, bg_parent=bg)
        self.bar.pack(fill="x", pady=(7, 0))
        self.note = tk.Label(self, text="", bg=bg, fg=T.c("ink_3"), font=T.FONT_SMALL)
        self.note.pack(fill="x", pady=(4, 0))

    def update(self, pct: float, name: str | None = None, note: str | None = None) -> None:
        self.bar.set(max(0.0, min(100.0, pct)))
        self.pct.configure(text=f"{pct:.1f}%")
        if name is not None:
            self.name.configure(text=name)
        if note is not None:
            self.note.configure(text=note)


# ---------------------------------------------------------------- 侧边栏 / 滚动


class Sidebar(tk.Frame):
    """左侧导航：选中项 accent 淡底 + 左侧竖条（参考 Shell.Sidebar）"""

    def __init__(self, master: tk.Misc, items: list[tuple[str, str, str]],
                 on_select: Callable[[str], None]) -> None:
        super().__init__(master, bg=T.c("sidebar"), width=196)
        self.pack_propagate(False)
        self._on_select = on_select
        self._buttons: dict[str, tk.Frame] = {}
        self._labels: dict[str, tk.Label] = {}
        self._marks: dict[str, tk.Frame] = {}
        self._current = ""

        head = tk.Frame(self, bg=T.c("sidebar"), height=80)
        head.pack(fill="x")
        head.pack_propagate(False)
        tk.Label(head, text="CourseHub", bg=T.c("sidebar"), fg=T.c("ink"),
                 font=(T.FAMILY, 14, "bold")).pack(side="left", padx=18, pady=26)
        tk.Frame(self, bg=T.c("line"), height=1).pack(fill="x", padx=14)

        body = tk.Frame(self, bg=T.c("sidebar"))
        body.pack(fill="both", expand=True, pady=(12, 0))
        for key, icon, text in items:
            row = tk.Frame(body, bg=T.c("sidebar"))
            row.pack(fill="x", padx=9, pady=2)
            mark = tk.Frame(row, bg=T.c("sidebar"), width=3)
            mark.pack(side="left", fill="y")
            lab = tk.Label(row, text=f" {icon}   {text}", bg=T.c("sidebar"),
                           fg=T.c("ink_2"), font=T.FONT_UI, anchor="w",
                           padx=12, pady=9)
            lab.pack(side="left", fill="x", expand=True)
            for w in (row, lab):
                w.bind("<Button-1>", lambda _e, k=key: self.select(k))
                w.bind("<Enter>", lambda _e, k=key: self._hover(k, True))
                w.bind("<Leave>", lambda _e, k=key: self._hover(k, False))
            self._buttons[key] = row
            self._labels[key] = lab
            self._marks[key] = mark

        self.footer = tk.Label(self, text="", bg=T.c("sidebar"), fg=T.c("ink_3"),
                               font=T.FONT_TINY, anchor="w", padx=18, pady=12)
        self.footer.pack(side="bottom", fill="x")

    def _hover(self, key: str, inside: bool) -> None:
        if key == self._current:
            return
        bg = T.c("surface") if inside else T.c("sidebar")
        self._buttons[key].configure(bg=bg)
        self._labels[key].configure(bg=bg, fg=T.c("ink") if inside else T.c("ink_2"))

    def select(self, key: str) -> None:
        self._current = key
        for k, row in self._buttons.items():
            active = k == key
            bg = T.c("accent_soft") if active else T.c("sidebar")
            row.configure(bg=bg)
            self._labels[k].configure(bg=bg, fg=T.c("accent") if active else T.c("ink_2"))
            self._marks[k].configure(bg=T.c("accent") if active else T.c("sidebar"))
        self._on_select(key)


class ScrollFrame(tk.Frame):
    def __init__(self, master: tk.Misc, bg: str | None = None, pad: int = 0) -> None:
        bg = bg or T.c("bg")
        super().__init__(master, bg=bg)
        self.canvas = tk.Canvas(self, bg=bg, highlightthickness=0, bd=0)
        # ttk.Scrollbar 没有 width 选项（tk.Scrollbar 才有），宽度在 theme 里配
        self.vsb = ttk.Scrollbar(self, orient="vertical", command=self.canvas.yview)
        self.canvas.configure(yscrollcommand=self._on_scroll_set)
        self.canvas.pack(side="left", fill="both", expand=True)
        self.inner = tk.Frame(self.canvas, bg=bg)
        self._win = self.canvas.create_window((pad, pad), window=self.inner, anchor="nw")
        self.inner.bind("<Configure>", self._on_inner)
        self.canvas.bind("<Configure>", self._on_canvas)
        self.canvas.bind("<Enter>", self._bind_wheel)
        self.canvas.bind("<Leave>", self._unbind_wheel)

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

    def _bind_wheel(self, _e=None) -> None:
        self.canvas.bind_all("<MouseWheel>", self._on_wheel)

    def _unbind_wheel(self, _e=None) -> None:
        self.canvas.unbind_all("<MouseWheel>")

    def _on_wheel(self, e) -> None:
        if self.vsb.winfo_ismapped():
            self.canvas.yview_scroll(int(-e.delta / 120), "units")


class Badge(tk.Label):
    def __init__(self, master: tk.Misc, text: str, tone: str = "accent") -> None:
        super().__init__(master, text=f" {text} ", bg=T.c(tone + "_soft"),
                         fg=T.c(tone), font=T.FONT_TINY, padx=3, pady=1)
