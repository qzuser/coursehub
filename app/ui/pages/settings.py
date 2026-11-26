"""设置页：倍速 / 线程 / 题库 / 两个平台的账号

账号部分两条路：
- 智慧树：扫码（二维码直接画在这一页里，不用另开浏览器）
- 智慧职教：粘贴 token（平台那边只认 localStorage 里的票，没有扫码接口）
"""

from __future__ import annotations

import base64
import queue
import threading
import tkinter as tk
from tkinter import ttk

from .. import theme as T
from ..main_window import Page
from ..widgets import Card, RoundButton, ScrollFrame


class Field:
    """一行「标签 + 输入框 + 说明」"""

    def __init__(self, master: tk.Misc, label: str, hint: str = "",
                 width: int = 22, show: str = "") -> None:
        row = tk.Frame(master, bg=T.c("surface"))
        row.pack(fill="x", pady=4)
        tk.Label(row, text=label, bg=T.c("surface"), fg=T.c("ink_2"), font=T.FONT_SMALL,
                 width=14, anchor="w").pack(side="left")
        self.var = tk.StringVar()
        self.entry = ttk.Entry(row, textvariable=self.var, width=width, show=show)
        self.entry.pack(side="left")
        if hint:
            tk.Label(row, text=hint, bg=T.c("surface"), fg=T.c("ink_2"),
                     font=T.FONT_SMALL, anchor="w").pack(side="left", padx=(10, 0))

    def get(self) -> str:
        return self.var.get().strip()

    def set(self, value: object) -> None:
        self.var.set(str(value))


class AccountRow(tk.Frame):
    """一个平台的账号行：名字 + 状态 + 操作按钮 + 可展开的登录区"""

    def __init__(self, master: tk.Misc, page: "SettingsPage", platform: str,
                 label: str) -> None:
        super().__init__(master, bg=T.c("surface"))
        self.page = page
        self.platform = platform

        head = tk.Frame(self, bg=T.c("surface"))
        head.pack(fill="x", pady=4)
        tk.Label(head, text=label, bg=T.c("surface"), fg=T.c("ink"), font=T.FONT_UI,
                 width=14, anchor="w").pack(side="left")
        self.state = tk.Label(head, text="未登录", bg=T.c("surface"), fg=T.c("ink_2"),
                              font=T.FONT_SMALL, width=14, anchor="w")
        self.state.pack(side="left")
        self.btn = RoundButton(head, text="刷新状态", kind="ghost",
                              command=self.check)
        self.btn.pack(side="left")

        # 登录区（默认收起）
        self.panel = tk.Frame(self, bg=T.c("surface"))
        self.qr_label = tk.Label(self.panel, bg=T.c("surface"))
        self.hint = tk.Label(self.panel, text="", bg=T.c("surface"), fg=T.c("ink_2"),
                             font=T.FONT_SMALL, anchor="w", justify="left")
        self._photo: tk.PhotoImage | None = None

    # ---- 状态 ----

    def check(self) -> None:
        """后台查登录态"""
        self.state.configure(text="检查中…", fg=T.c("ink_2"))

        def work() -> None:
            try:
                from ...backend import service as SVC

                svc = SVC.make(self.platform)
                logged = svc.logged_in()
                self.page.ui(self._apply, logged, "" if logged else "未登录")
            except Exception as exc:  # noqa: BLE001
                self.page.ui(self._apply, False, f"检查失败：{type(exc).__name__}")

        threading.Thread(target=work, daemon=True).start()

    def _apply(self, logged: bool, text: str) -> None:
        if logged:
            self.state.configure(text="已登录", fg=T.c("ok"))
            self.btn.configure(text="重新登录", command=self.open_login)
        else:
            self.state.configure(text=text or "未登录", fg=T.c("warn"))
            self.btn.configure(text="登录", command=self.open_login)

    # ---- 登录入口 ----

    def open_login(self) -> None:
        self.panel.pack(fill="x", pady=(6, 0))
        if self.platform == "zhs":
            self._login_zhs()
        elif self.platform == "chaoxing":
            self._login_chaoxing()
        else:
            self._login_icve()

    # ---- 智慧树：扫码 ----

    def _login_zhs(self) -> None:
        for w in self.panel.winfo_children():
            w.pack_forget()
        self.qr_label.pack(anchor="w", pady=(4, 6))
        self.hint.configure(text="正在生成二维码…")
        self.hint.pack(anchor="w")
        self.state.configure(text="等待扫码", fg=T.c("accent"))

        def on_qr(img_bytes: bytes) -> None:
            # 这个回调在后台登录线程里被调用，只能往队列丢
            self.page.ui(self._show_qr, img_bytes)

        def on_scanned() -> None:
            self.page.ui(self.hint.configure,
                         text="已扫码，请在手机上点「确认登录」…")

        def work() -> None:
            try:
                from ...backend.config import load_settings
                from ...backend.platforms.zhs.login import login_qr_with_callback

                # 必须用带回调的版本：login_qr() 内部自己定义了 on_qr，
                # 界面拿不到图（之前二维码显示不出来就是这个原因）
                login_qr_with_callback(load_settings(), on_qr=on_qr,
                                       on_scanned=on_scanned, terminal_qr=False)
                self.page.ui(self._login_done, True, "扫码登录成功")
            except Exception as exc:  # noqa: BLE001
                self.page.ui(self._login_done, False,
                             f"{type(exc).__name__}: {str(exc)[:120]}")

        # 真正的登录在后台跑；on_qr / on_scanned 通过队列回到主线程
        threading.Thread(target=work, daemon=True).start()

    def _show_qr(self, img_bytes: bytes) -> None:
        """把 PNG 字节画到 Label 上

        Tk 8.6 原生支持 PNG，但尺寸不能随意缩（subsample 只吃整数倍），
        所以优先走 Pillow 缩放到固定边长；没装 Pillow 再退回 PhotoImage。
        """
        img = None
        try:
            # 动态导入：打包时 PyInstaller 看不到这条，就不会把 12 MB 的
            # Pillow 塞进 exe。没有它就退回下面的 Tk 原生 PNG 分支。
            import importlib

            Image = importlib.import_module("PIL.Image")
            ImageTk = importlib.import_module("PIL.ImageTk")
            import io

            im = Image.open(io.BytesIO(img_bytes)).convert("RGB")
            side = 232
            # 二维码要锐利，用 NEAREST 而不是双三次
            img = ImageTk.PhotoImage(im.resize((side, side), Image.NEAREST))
        except Exception:  # noqa: BLE001
            img = None

        if img is None:
            try:
                img = tk.PhotoImage(data=base64.b64encode(img_bytes).decode())
            except Exception as exc:  # noqa: BLE001
                self.hint.configure(text=f"二维码解码失败：{type(exc).__name__}: {exc}",
                                    fg=T.c("bad"))
                return

        self._photo = img                       # 必须留引用，否则被 GC 掉变空白
        self.qr_label.configure(image=img, width=img.width(), height=img.height())
        self.qr_label.image = img               # 双保险
        self.hint.configure(text="用「智慧树 APP → 扫一扫」扫这个码\n"
                                 "约 3 分钟过期，程序会自动换新码", fg=T.c("ink_2"))

    # ---- 智慧职教：粘贴 token ----

    def _login_icve(self) -> None:
        for w in self.panel.winfo_children():
            w.pack_forget()
        tk.Label(self.panel,
                 text="浏览器登录 icve.com.cn → F12 → Application → Local Storage\n"
                      "复制 token（UUID）或 access_token（JWT），粘到下面",
                 bg=T.c("surface"), fg=T.c("ink_2"), font=T.FONT_SMALL,
                 anchor="w", justify="left").pack(anchor="w", pady=(4, 6))
        self.token_var = tk.StringVar()
        ent = ttk.Entry(self.panel, textvariable=self.token_var, width=64)
        ent.pack(anchor="w", pady=(0, 8))
        ent.focus_set()
        row = tk.Frame(self.panel, bg=T.c("surface"))
        row.pack(anchor="w")
        RoundButton(row, text="验证并保存", kind="accent",
                   command=self._save_icve).pack(side="left")
        self.icve_hint = tk.Label(row, text="", bg=T.c("surface"), fg=T.c("ink_2"),
                                  font=T.FONT_SMALL)
        self.icve_hint.pack(side="left", padx=(10, 0))

    def _save_icve(self) -> None:
        token = self.token_var.get().strip()
        if not token:
            self.icve_hint.configure(text="先粘个 token 进来", fg=T.c("warn"))
            return
        self.icve_hint.configure(text="验证中…", fg=T.c("ink_2"))

        def work() -> None:
            try:
                from ...backend.config import config_path
                from ...backend.platforms.icve import config as icve_config
                from ...backend.platforms.icve.client import Client

                st = icve_config.load(config_path())
                st.token = token
                st.sso_token = token
                cli = Client(st)
                okc = cli.login()
                self.page.ui(self._icve_done, okc, cli)
            except Exception as exc:  # noqa: BLE001
                self.page.ui(self.icve_hint.configure,
                             text=f"失败：{type(exc).__name__}: {str(exc)[:80]}",
                             fg=T.c("bad"))
                self.page.ui(self._apply, False, "未登录")

        threading.Thread(target=work, daemon=True).start()

    def _icve_done(self, okc: bool, cli) -> None:
        if not okc:
            msg = getattr(cli, "last_error", "") or "验证没通过"
            self.icve_hint.configure(text=msg[:100], fg=T.c("bad"))
            self._apply(False, "未登录")
            return
        # 验证通过 → 落盘（icve 的 Settings 没有 save()，走它自带的 save_auth）
        try:
            from ...backend.config import config_path
            from ...backend.platforms.icve.config import save_auth

            save_auth(config_path(), getattr(cli, "token", ""),
                      getattr(cli, "sso_token", ""))
            self.icve_hint.configure(text="已保存", fg=T.c("ok"))
        except Exception as exc:  # noqa: BLE001
            self.icve_hint.configure(text=f"保存失败：{type(exc).__name__}", fg=T.c("warn"))
        self._apply(True, "已登录")
        self.page.app.on_login_changed(self.platform)

    # ---- 学习通：账号密码 ----

    def _login_chaoxing(self) -> None:
        for w in self.panel.winfo_children():
            w.pack_forget()
        tk.Label(self.panel,
                 text="学习通用手机号 / 密码登录（密码存 state/secrets.ini，不进仓库）",
                 bg=T.c("surface"), fg=T.c("ink_2"), font=T.FONT_SMALL,
                 anchor="w", justify="left").pack(anchor="w", pady=(4, 6))

        row1 = tk.Frame(self.panel, bg=T.c("surface"))
        row1.pack(anchor="w", pady=2)
        tk.Label(row1, text="手机号", bg=T.c("surface"), fg=T.c("ink_2"),
                 font=T.FONT_SMALL, width=7, anchor="w").pack(side="left")
        self.cx_user = tk.StringVar()
        ttk.Entry(row1, textvariable=self.cx_user, width=28).pack(side="left")

        row2 = tk.Frame(self.panel, bg=T.c("surface"))
        row2.pack(anchor="w", pady=2)
        tk.Label(row2, text="密码", bg=T.c("surface"), fg=T.c("ink_2"),
                 font=T.FONT_SMALL, width=7, anchor="w").pack(side="left")
        self.cx_pwd = tk.StringVar()
        ttk.Entry(row2, textvariable=self.cx_pwd, width=28, show="•").pack(side="left")

        row3 = tk.Frame(self.panel, bg=T.c("surface"))
        row3.pack(anchor="w", pady=(8, 0))
        RoundButton(row3, text="登录", kind="accent",
                   command=self._save_chaoxing).pack(side="left")
        self.cx_hint = tk.Label(row3, text="", bg=T.c("surface"), fg=T.c("ink_2"),
                                font=T.FONT_SMALL)
        self.cx_hint.pack(side="left", padx=(10, 0))

    def _save_chaoxing(self) -> None:
        user = self.cx_user.get().strip()
        pwd = self.cx_pwd.get().strip()
        if not (user and pwd):
            self.cx_hint.configure(text="手机号和密码都要填", fg=T.c("warn"))
            return
        self.cx_hint.configure(text="登录中…", fg=T.c("ink_2"))

        def work() -> None:
            try:
                from ...backend.config import config_path, save_secret
                from ...backend.platforms.chaoxing.api.base import Account, Chaoxing

                cx = Chaoxing(Account(user, pwd))
                res = cx.login()
                if res and res.get("status"):
                    save_secret(config_path(), "chaoxing", "username", user)
                    save_secret(config_path(), "chaoxing", "password", pwd)
                    self.page.ui(self._cx_done, True, res.get("msg", "登录成功"))
                else:
                    self.page.ui(self._cx_done, False,
                                 (res or {}).get("msg", "登录失败"))
            except Exception as exc:  # noqa: BLE001
                self.page.ui(self._cx_done, False,
                             f"{type(exc).__name__}: {str(exc)[:90]}")

        threading.Thread(target=work, daemon=True).start()

    def _cx_done(self, okc: bool, msg: str) -> None:
        self.cx_hint.configure(text=msg[:80], fg=T.c("ok") if okc else T.c("bad"))
        self._apply(okc, "已登录" if okc else "登录失败")
        if okc:
            self.panel.pack_forget()
            self.page.app.on_login_changed(self.platform)

    # ---- 收尾 ----

    def _login_done(self, okc: bool, msg: str) -> None:
        self.hint.configure(text=msg, fg=T.c("ok") if okc else T.c("bad"))
        self._apply(okc, "已登录" if okc else "登录失败")
        if okc:
            for w in self.panel.winfo_children():
                w.pack_forget()
            self.panel.pack_forget()
            # 登录成功 = 课程列表要重拉，否则切到课程页还是「未登录」那两行
            self.page.app.on_login_changed(self.platform)


class SettingsPage(Page):
    title = "设置"

    def __init__(self, master: tk.Misc, app) -> None:
        super().__init__(master, app)
        self._q: queue.Queue = queue.Queue()
        self._drain()

        scroller = ScrollFrame(self, bg=T.c("bg"), pad=0)
        scroller.pack(fill="both", expand=True)
        wrap = tk.Frame(scroller.inner, bg=T.c("bg"))
        wrap.pack(fill="both", expand=True, padx=22, pady=18)

        # ---- 平台边界（先看这个再调参数）----
        c0 = Card(wrap)
        c0.pack(fill="x", pady=(0, 14))
        tk.Label(c0.body, text="平台边界：哪个能开多线程、哪个能提倍速", bg=T.c("surface"),
                 fg=T.c("ink"), font=T.FONT_H2, anchor="w").pack(fill="x")
        tk.Label(c0.body, text="倍速/线程是全局的，三个平台耐受度相反——换平台刷记得改回来",
                 bg=T.c("surface"), fg=T.c("ink_2"), font=T.FONT_SMALL,
                 anchor="w", justify="left").pack(fill="x", pady=(2, 8))

        from ...backend.limits import LIMITS

        grid = tk.Frame(c0.body, bg=T.c("surface"))
        grid.pack(fill="x")
        heads = ("平台", "线程", "倍速", "说明")
        for col, h in enumerate(heads):
            tk.Label(grid, text=h, bg=T.c("surface"), fg=T.c("ink_2"), font=T.FONT_SMALL,
                     anchor="w").grid(row=0, column=col, sticky="w",
                                      padx=(0, 14), pady=(0, 6))

        for row, key in enumerate(("zhs", "icve", "chaoxing"), start=1):
            lim = LIMITS[key]
            tk.Label(grid, text=lim.label, bg=T.c("surface"), fg=T.c("ink"), font=T.FONT_UI,
                     anchor="w").grid(row=row, column=0, sticky="w", padx=(0, 14), pady=3)
            tk.Label(grid, text=lim.jobs, bg=T.c("surface"),
                     fg=T.c("ok") if lim.jobs_good else T.c("warn"),
                     font=T.FONT_UI, anchor="w").grid(row=row, column=1, sticky="w",
                                                      padx=(0, 14), pady=3)
            tk.Label(grid, text=lim.speed, bg=T.c("surface"),
                     fg=T.c("ok") if lim.speed_good else T.c("warn"),
                     font=T.FONT_UI, anchor="w").grid(row=row, column=2, sticky="w",
                                                      padx=(0, 14), pady=3)
            note = (("多线程 OK　" if lim.jobs_good else "单线程　")
                    + ("能提倍速" if lim.speed_good else "别提倍速"))
            tk.Label(grid, text=note, bg=T.c("surface"), fg=T.c("ink_2"), font=T.FONT_SMALL,
                     anchor="w").grid(row=row, column=3, sticky="w", pady=3)

        tk.Label(c0.body, text="绿 = 吃得住，橙 = 别碰",
                 bg=T.c("surface"), fg=T.c("ink_3"), font=T.FONT_TINY,
                 anchor="w").pack(fill="x", pady=(8, 0))

        # ---- 刷课参数 ----
        c1 = Card(wrap)
        c1.pack(fill="x")
        tk.Label(c1.body, text="刷课参数", bg=T.c("surface"), fg=T.c("ink"),
                 font=T.FONT_H2, anchor="w").pack(fill="x", pady=(0, 8))

        # 默认值（[common]）：平台没单独配就用这两个
        self.f_speed = Field(c1.body, "默认倍速", "0.1 ~ 100（1 秒真实时间推进几秒视频）")
        self.f_jobs = Field(c1.body, "默认线程", "平台没单独配时用这个")

        tk.Frame(c1.body, bg=T.c("line"), height=1).pack(fill="x", pady=(12, 10))
        tk.Label(c1.body, text="分平台（留空 = 用上面的默认值）", bg=T.c("surface"),
                 fg=T.c("ink_2"), font=T.FONT_SMALL, anchor="w").pack(fill="x", pady=(0, 6))

        grid = tk.Frame(c1.body, bg=T.c("surface"))
        grid.pack(fill="x")
        for col, head in enumerate(("平台", "倍速", "线程")):
            tk.Label(grid, text=head, bg=T.c("surface"), fg=T.c("ink_3"),
                     font=T.FONT_TINY, anchor="w").grid(
                row=0, column=col, sticky="w", padx=(0, 16), pady=(0, 4))

        self.plat_vars: dict[str, dict[str, tk.StringVar]] = {}
        for row, (key, label) in enumerate(
                (("zhs", "智慧树"), ("icve", "智慧职教"), ("chaoxing", "学习通")), start=1):
            tk.Label(grid, text=label, bg=T.c("surface"), fg=T.c("ink"), font=T.FONT_UI,
                     anchor="w", width=10).grid(row=row, column=0, sticky="w", pady=2)
            sp_var, jb_var = tk.StringVar(), tk.StringVar()
            ttk.Entry(grid, textvariable=sp_var, width=10).grid(
                row=row, column=1, sticky="w", padx=(0, 16), pady=2)
            ttk.Entry(grid, textvariable=jb_var, width=10).grid(
                row=row, column=2, sticky="w", pady=2)
            self.plat_vars[key] = {"speed": sp_var, "jobs": jb_var}

        tk.Frame(c1.body, bg=T.c("line"), height=1).pack(fill="x", pady=(12, 10))
        self.f_threshold = Field(c1.body, "完成阈值", "0.91 = 播到 91% 就算完成")
        self.f_rest = Field(c1.body, "每几条休息", "0 = 不休息")

        # ---- 题库 ----
        c2 = Card(wrap)
        c2.pack(fill="x", pady=(12, 0))
        tk.Label(c2.body, text="题库（刷题用）", bg=T.c("surface"), fg=T.c("ink"),
                 font=T.FONT_H2, anchor="w").pack(fill="x", pady=(0, 8))

        self.f_qb_token = Field(c2.body, "题库 token", "enncy.cn 个人中心 → 更多配置",
                                42, show="•")
        self.f_qb_url = Field(c2.body, "题库地址", "", 42)
        self.f_require_all = Field(c2.body, "全覆盖才交",
                                   "true = 有任何一题没答案就整份不提交")

        qb_bar = tk.Frame(c2.body, bg=T.c("surface"))
        qb_bar.pack(fill="x", pady=(10, 0))
        RoundButton(qb_bar, text="只保存 token", kind="ghost", height=28,
                    command=self.save_qb_token).pack(side="left")
        self.qb_hint = tk.Label(qb_bar, text="存到 state/secrets.ini，不进 git",
                                bg=T.c("surface"), fg=T.c("ink_3"), font=T.FONT_TINY)
        self.qb_hint.pack(side="left", padx=(10, 0))

        # ---- 账号 ----
        c3 = Card(wrap)
        c3.pack(fill="x", pady=(12, 0))
        tk.Label(c3.body, text="账号", bg=T.c("surface"), fg=T.c("ink"),
                 font=T.FONT_H2, anchor="w").pack(fill="x", pady=(0, 8))

        self.acc_zhs = AccountRow(c3.body, self, "zhs", "智慧树")
        self.acc_zhs.pack(fill="x")
        self.acc_icve = AccountRow(c3.body, self, "icve", "智慧职教")
        self.acc_icve.pack(fill="x", pady=(10, 0))
        self.acc_chaoxing = AccountRow(c3.body, self, "chaoxing", "学习通")
        self.acc_chaoxing.pack(fill="x", pady=(10, 0))

        # ---- 保存 ----
        bar = tk.Frame(wrap, bg=T.c("bg"))
        bar.pack(fill="x", pady=(12, 0))
        RoundButton(bar, text="保存设置", kind="accent",
                   command=self.save).pack(side="left")
        RoundButton(bar, text="重新读取", kind="ghost",
                   command=self.reload).pack(side="left", padx=(10, 0))

        self.reload()

    # ------------------------------------------------------------ 线程桥

    def ui(self, fn, *args) -> None:
        """后台线程 → 主线程"""
        self._q.put((fn, args))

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

    # ------------------------------------------------------------ 读写

    def reload(self) -> None:
        try:
            from ...backend.config import load_settings

            st = load_settings()
            self.f_speed.set(st.speed)
            self.f_jobs.set(st.jobs)
            self.f_threshold.set(st.threshold)
            self.f_rest.set(st.rest_every)
            for key, vs in self.plat_vars.items():
                sp = st.plat_speed.get(key)
                jb = st.plat_jobs.get(key)
                vs["speed"].set(f"{sp:g}" if sp else "")
                vs["jobs"].set(str(jb) if jb else "")
            self.f_qb_token.set(st.qb_token or "")
            self.f_qb_url.set(st.qb_url)
            self.f_require_all.set("true" if st.homework_require_all else "false")
            self.acc_zhs.check()
            self.acc_icve.check()
            self.acc_chaoxing.check()
            self.app.set_status("设置已读取")
        except Exception as exc:  # noqa: BLE001
            self.app.log("err", f"读设置失败：{type(exc).__name__}: {exc}")

    def save_qb_token(self) -> None:
        """只保存题库 token（不动别的设置）"""
        token = self.f_qb_token.get().strip()
        if not token:
            self.qb_hint.configure(text="token 是空的", fg=T.c("warn"))
            return
        try:
            from ...backend.config import (config_path, load_settings, save_secret,
                                           save_settings)

            st = load_settings()
            path = save_secret(config_path(), "question_bank", "token", token)
            # 顺手把 enabled 打开，不然光有 token 也不查
            if not st.qb_enabled:
                st.qb_enabled = True
                save_settings(st)
            self.qb_hint.configure(text=f"已保存到 {path.name}", fg=T.c("ok"))
            self.app.log("ok", f"题库 token 已保存（{len(token)} 字符）")
        except Exception as exc:  # noqa: BLE001
            self.qb_hint.configure(text=f"保存失败：{type(exc).__name__}", fg=T.c("bad"))

    def save(self) -> None:
        try:
            from ...backend.config import load_settings, save_secret, save_settings

            st = load_settings()
            st.speed = float(self.f_speed.get() or 1.5)
            st.jobs = int(self.f_jobs.get() or 1)
            st.threshold = float(self.f_threshold.get() or 0.91)
            st.rest_every = int(self.f_rest.get() or 0)
            st.qb_url = self.f_qb_url.get() or "https://tk.enncy.cn/query"
            st.homework_require_all = self.f_require_all.get().lower() in (
                "1", "true", "yes", "on")
            # 分平台：留空就清掉，表示跟默认值走
            st.plat_speed.clear()
            st.plat_jobs.clear()
            for key, vs in self.plat_vars.items():
                sp = vs["speed"].get().strip()
                jb = vs["jobs"].get().strip()
                try:
                    st.set_platform(key,
                                    speed=float(sp) if sp else None,
                                    jobs=int(jb) if jb else None)
                except ValueError:
                    self.app.log("warn", f"{key} 的倍速/线程填的不是数字，已跳过")
            st.normalize()
            save_settings(st)
            token = self.f_qb_token.get()
            if token:
                save_secret(st.config_path, "question_bank", "token", token)
            self.app.log("ok", f"设置已保存（倍速 {st.speed}，线程 {st.jobs}）")
            self.app.set_status("设置已保存")
        except Exception as exc:  # noqa: BLE001
            self.app.log("err", f"保存失败：{type(exc).__name__}: {exc}")

    def on_show(self) -> None:
        self.app.set_hint("改完记得点保存")
