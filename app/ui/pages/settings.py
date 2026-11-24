"""设置页：倍速 / 线程 / 题库 / 两个平台的账号"""

from __future__ import annotations

import tkinter as tk
from tkinter import ttk

from .. import theme as T
from ..main_window import Page
from ..widgets import Card


class Field:
    """一行「标签 + 输入框 + 说明」"""

    def __init__(self, master: tk.Misc, label: str, hint: str = "",
                 width: int = 22, show: str = "") -> None:
        row = tk.Frame(master, bg=T.CARD)
        row.pack(fill="x", pady=6)
        tk.Label(row, text=label, bg=T.CARD, fg=T.TEXT_DIM, font=T.FONT_SMALL,
                 width=14, anchor="w").pack(side="left")
        self.var = tk.StringVar()
        self.entry = ttk.Entry(row, textvariable=self.var, width=width,
                               show=show)
        self.entry.pack(side="left")
        if hint:
            tk.Label(row, text=hint, bg=T.CARD, fg=T.TEXT_DIM,
                     font=T.FONT_SMALL, anchor="w").pack(side="left", padx=(10, 0))

    def get(self) -> str:
        return self.var.get().strip()

    def set(self, value: str) -> None:
        self.var.set(str(value))


class SettingsPage(Page):
    title = "设置"

    def __init__(self, master: tk.Misc, app) -> None:
        super().__init__(master, app)

        wrap = tk.Frame(self, bg=T.BG)
        wrap.pack(fill="both", expand=True, padx=22, pady=18)

        # ---- 刷课参数 ----
        c1 = Card(wrap)
        c1.pack(fill="x")
        tk.Label(c1.body, text="刷课参数", bg=T.CARD, fg=T.TEXT,
                 font=T.FONT_H2, anchor="w").pack(fill="x", pady=(0, 8))

        self.f_speed = Field(c1.body, "倍速", "0.1 ~ 100（1 秒真实时间推进几秒视频）")
        self.f_jobs = Field(c1.body, "线程数", "智慧树建议 1，多了会撞验证码")
        self.f_threshold = Field(c1.body, "完成阈值", "0.91 = 播到 91% 就算完成")
        self.f_rest = Field(c1.body, "每几条休息", "0 = 不休息")

        # ---- 题库 ----
        c2 = Card(wrap)
        c2.pack(fill="x", pady=(14, 0))
        tk.Label(c2.body, text="题库（刷题用）", bg=T.CARD, fg=T.TEXT,
                 font=T.FONT_H2, anchor="w").pack(fill="x", pady=(0, 8))

        self.f_qb_token = Field(c2.body, "题库 token", "enncy.cn 个人中心 → 更多配置", 42, show="•")
        self.f_qb_url = Field(c2.body, "题库地址", "", 42)
        self.f_require_all = Field(c2.body, "全覆盖才交", "true = 有任何一题没答案就整份不提交")

        # ---- 账号 ----
        c3 = Card(wrap)
        c3.pack(fill="x", pady=(14, 0))
        tk.Label(c3.body, text="账号", bg=T.CARD, fg=T.TEXT,
                 font=T.FONT_H2, anchor="w").pack(fill="x", pady=(0, 8))

        for plat, name in (("zhs", "智慧树"), ("icve", "智慧职教")):
            row = tk.Frame(c3.body, bg=T.CARD)
            row.pack(fill="x", pady=5)
            tk.Label(row, text=name, bg=T.CARD, fg=T.TEXT, font=T.FONT_UI,
                     width=14, anchor="w").pack(side="left")
            state = tk.Label(row, text="未登录", bg=T.CARD, fg=T.TEXT_DIM,
                             font=T.FONT_SMALL, width=12, anchor="w")
            state.pack(side="left")
            ttk.Button(row, text="扫码登录", style="Ghost.TButton",
                       command=lambda p=plat: self.login(p)).pack(side="left", padx=(6, 0))

        # ---- 保存 ----
        bar = tk.Frame(wrap, bg=T.BG)
        bar.pack(fill="x", pady=(16, 0))
        ttk.Button(bar, text="保存设置", style="Accent.TButton",
                   command=self.save).pack(side="left")
        ttk.Button(bar, text="重新读取", style="Ghost.TButton",
                   command=self.reload).pack(side="left", padx=(10, 0))

        self.reload()

    # ------------------------------------------------------------ 读写

    def reload(self) -> None:
        try:
            from ...backend.config import load_settings

            st = load_settings()
            self.f_speed.set(st.speed)
            self.f_jobs.set(st.jobs)
            self.f_threshold.set(st.threshold)
            self.f_rest.set(st.rest_every)
            self.f_qb_token.set(st.qb_token or "")
            self.f_qb_url.set(st.qb_url)
            self.f_require_all.set("true" if st.homework_require_all else "false")
            self.app.set_status("设置已读取")
        except Exception as exc:  # noqa: BLE001
            self.app.log("err", f"读设置失败：{type(exc).__name__}: {exc}")

    def save(self) -> None:
        try:
            from ...backend.config import load_settings

            st = load_settings()
            st.speed = float(self.f_speed.get() or 1.5)
            st.jobs = int(self.f_jobs.get() or 1)
            st.threshold = float(self.f_threshold.get() or 0.91)
            st.rest_every = int(self.f_rest.get() or 0)
            st.qb_url = self.f_qb_url.get() or "https://tk.enncy.cn/query"
            st.homework_require_all = self.f_require_all.get().lower() in ("1", "true", "yes", "on")
            st.normalize()
            st.save()
            token = self.f_qb_token.get()
            if token:
                from ...backend.config import save_secret

                save_secret(st.config_path, "question_bank", "token", token)
            self.app.log("ok", f"设置已保存（倍速 {st.speed}，线程 {st.jobs}）")
            self.app.set_status("设置已保存")
        except Exception as exc:  # noqa: BLE001
            self.app.log("err", f"保存失败：{type(exc).__name__}: {exc}")

    def login(self, platform: str) -> None:
        self.app.log("info", f"{platform} 扫码登录：下一轮接入")
        self.app.set_status(f"{platform} 登录流程待接入")

    def on_show(self) -> None:
        self.app.set_hint("改完记得点保存")
