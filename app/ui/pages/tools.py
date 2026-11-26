"""工具页：点验证码 / 体检 / 探测上报 / 做作业

这些原本都是命令行子命令，现在做成按钮。
所有动作都丢后台线程，输出走日志面板。
"""

from __future__ import annotations

import queue
import threading
import tkinter as tk
from tkinter import ttk

from .. import theme as T
from ..main_window import Page
from ..widgets import Card, RoundButton, ScrollFrame

ACTIONS = [
    ("captcha", "点掉验证码", "被 -12 拦住时用。会打开浏览器自动点选，不选课程就对所有知到课挨个点。"),
    ("probe", "探测上报", "试播 45 秒，判断现在还会不会被验证码挡住。返回「能正常上报」才算干净。"),
    ("doctor", "环境体检", "依赖版本、配置文件位置、两个平台登录态、题库有没有配。"),
    ("homework", "做章节作业", "题库优先；[homework] require_all=true 时，有题没答案就整份不提交。"),
    ("hw_status", "看作业进度", "只读：扫一遍作业，列出每份的状态（未提交/已提交/已重置）和得分。"),
]


class ToolsPage(Page):
    title = "工具"

    def __init__(self, master: tk.Misc, app) -> None:
        super().__init__(master, app)
        self._q: queue.Queue = queue.Queue()
        self._running = False
        self._drain()

        scroller = ScrollFrame(self, bg=T.c("bg"), pad=0)
        scroller.pack(fill="both", expand=True)
        wrap = tk.Frame(scroller.inner, bg=T.c("bg"))
        wrap.pack(fill="both", expand=True, padx=22, pady=18)

        card = Card(wrap)
        card.pack(fill="x")
        tk.Label(card.body, text="常用操作", bg=T.c("surface"), fg=T.c("ink"),
                 font=T.FONT_H2, anchor="w").pack(fill="x")
        tk.Label(card.body, text="结果都打到「日志」页", bg=T.c("surface"), fg=T.c("ink_2"),
                 font=T.FONT_SMALL, anchor="w").pack(fill="x", pady=(2, 12))

        self.buttons: dict[str, RoundButton] = {}
        self._hints: list[tk.Label] = []
        for key, label, hint in ACTIONS:
            row = tk.Frame(card.body, bg=T.c("surface"))
            row.pack(fill="x", pady=6)
            btn = RoundButton(row, text=label, width=14,
                             command=lambda k=key: self.run_action(k))
            btn.pack(side="left")
            self.buttons[key] = btn
            lb = tk.Label(row, text=hint, bg=T.c("surface"), fg=T.c("ink_2"),
                          font=T.FONT_SMALL, anchor="w", justify="left",
                          wraplength=560)
            lb.pack(side="left", padx=(12, 0), fill="x", expand=True)
            self._hints.append(lb)

        # 课程序号（probe / homework 用）
        opt = tk.Frame(card.body, bg=T.c("surface"))
        opt.pack(fill="x", pady=(12, 0))
        tk.Label(opt, text="课程序号", bg=T.c("surface"), fg=T.c("ink_2"),
                 font=T.FONT_SMALL, width=10, anchor="w").pack(side="left")
        self.course_idx = tk.StringVar(value="1")
        ttk.Entry(opt, textvariable=self.course_idx, width=6).pack(side="left")
        tk.Label(opt, text="探测上报用第几门课；做作业填 0 = 全部", bg=T.c("surface"),
                 fg=T.c("ink_2"), font=T.FONT_SMALL).pack(side="left", padx=(10, 0))

        # 最近一次动作的结果
        res = Card(wrap)
        res.pack(fill="both", expand=True, pady=(14, 0))
        tk.Label(res.body, text="最近一次结果", bg=T.c("surface"), fg=T.c("ink"),
                 font=T.FONT_H2, anchor="w").pack(fill="x", pady=(0, 8))
        self.out = tk.Text(res.body, bg=T.c("surface"), fg=T.c("ink"), font=T.FONT_MONO,
                           borderwidth=0, height=8, wrap="word", state="disabled")
        self.out.pack(fill="both", expand=True)
        self.out.tag_configure("ok", foreground=T.c("ok"))
        self.out.tag_configure("warn", foreground=T.c("warn"))
        self.out.tag_configure("err", foreground=T.c("bad"))
        self.out.tag_configure("dim", foreground=T.c("ink_2"))
        self._say("还没跑过工具动作。", "dim")
        self.bind("<Configure>", self._fit_hints)

    def _fit_hints(self, _e: tk.Event | None = None) -> None:
        """说明文字的换行宽度跟着窗口走，小屏不至于把按钮挤没"""
        try:
            w = self.winfo_width()
        except Exception:  # noqa: BLE001
            return
        wrap = max(220, min(760, w - 340))
        for lb in self._hints:
            lb.configure(wraplength=wrap)

    # ------------------------------------------------------------ 线程

    def _drain(self) -> None:
        """主线程定时把后台线程排进来的活儿做掉

        注意：单次更新失败绝不能把整个循环带停 —— 以前这里在 except 里
        又调 self.app.log，万一日志控件本身出事就会二次抛异常，
        越过外层 except queue.Empty 直接炸掉 drain，之后界面再也不更新。
        """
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
            pass            # 窗口已销毁

    def _ui(self, fn, *args) -> None:
        self._q.put((fn, args))

    def _log(self, level: str, msg: str) -> None:
        """后台线程 → 日志面板 + 本页结果区"""
        self._ui(self.app.log, level, msg)
        self._ui(self._say, msg, level)

    def _say(self, text: str, tag: str = "") -> None:
        self.out.configure(state="normal")
        self.out.insert("end", text.rstrip() + "\n", tag if tag else "")
        self.out.see("end")
        self.out.configure(state="disabled")

    # ------------------------------------------------------------ 动作

    def run_action(self, key: str) -> None:
        if self._running:
            self.app.set_status("上一个动作还在跑，等它结束")
            return
        self._running = True
        for b in self.buttons.values():
            b.configure(state="disabled")
        self.out.configure(state="normal")
        self.out.delete("1.0", "end")
        self.out.configure(state="disabled")
        self._say(f"=== {dict((k, l) for k, l, _ in ACTIONS)[key]} ===", "dim")
        # 课程序号必须在主线程读出来再传进去 —— tkinter 的 StringVar.get()
        # 底层是 globalgetvar，在子线程调会抛
        # `RuntimeError: main thread is not in main loop`，而且是在 try 外面炸的，
        # 连 finally 都跑不到，_running 就永久卡 True。
        try:
            idx = int(self.course_idx.get() or 1)
        except (ValueError, tk.TclError):
            idx = 1

        self.app.set_status("正在执行…")
        threading.Thread(target=self._worker, args=(key, idx), daemon=True).start()

    def _worker(self, key: str, idx: int) -> None:
        from ...backend import tools as TL

        try:
            if key == "captcha":
                okc = TL.solve_captcha(self._log, course_index=0)
                self._ui(self.app.set_status, "验证码已通过" if okc else "验证码没通过")
            elif key == "probe":
                TL.probe(self._log, course_index=idx)
            elif key == "doctor":
                TL.doctor(self._log)
            elif key == "homework":
                TL.homework(self._log, course_index=idx)
            elif key == "hw_status":
                rows = TL.homework_status(self._log, course_index=idx)
                if rows:
                    done = sum(1 for r in rows if r["state"] in (4, 5))
                    self._log("ok", f"合计 {len(rows)} 份作业，已做过 {done} 份")
        except Exception as exc:  # noqa: BLE001
            self._log("err", f"执行失败：{type(exc).__name__}: {exc}")
        finally:
            self._ui(self._done)

    def _done(self) -> None:
        self._running = False
        for b in self.buttons.values():
            b.configure(state="normal")
        self.app.set_status("工具动作结束，看「日志」页")

    def on_show(self) -> None:
        self.app.set_hint("命令行那些子命令都在这里了")
