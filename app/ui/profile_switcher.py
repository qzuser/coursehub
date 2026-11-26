"""档案切换器：顶栏那个「当前是谁」的下拉框

换档案 = 换一整套 config.ini + state/，所以切完必须让各页面重新读配置。
"""

from __future__ import annotations

import tkinter as tk

from . import theme as T


class ProfileSwitcher(tk.Frame):
    """头像圆点 + 名字 + 下拉

    点一下弹出菜单：切档案 / 新建 / 重命名 / 删除。
    """

    def __init__(self, master: tk.Misc, app) -> None:
        super().__init__(master, bg=T.c("bg"))
        self.app = app
        self._menu: tk.Menu | None = None

        box = tk.Frame(self, bg=T.c("surface"), highlightbackground=T.c("line"),
                       highlightthickness=1, cursor="hand2")
        box.pack()

        # 头像（用 Canvas 画个圆，里面放名字首字）
        self.avatar = tk.Canvas(box, width=26, height=26, bg=T.c("surface"),
                                highlightthickness=0, bd=0)
        self.avatar.pack(side="left", padx=(8, 0), pady=5)
        self._avatar_text = self.avatar.create_text(13, 13, text="?", fill="#fff",
                                                    font=(T.FAMILY, 10, "bold"))

        info = tk.Frame(box, bg=T.c("surface"))
        info.pack(side="left", padx=(8, 6), pady=4)
        self.name = tk.Label(info, text="—", bg=T.c("surface"), fg=T.c("ink"),
                             font=T.FONT_SMALL, anchor="w")
        self.name.pack(anchor="w")
        self.dots = tk.Label(info, text="", bg=T.c("surface"), fg=T.c("ink_3"),
                             font=T.FONT_TINY, anchor="w")
        self.dots.pack(anchor="w")

        self.caret = tk.Label(box, text="▾", bg=T.c("surface"), fg=T.c("ink_2"),
                              font=T.FONT_TINY)
        self.caret.pack(side="left", padx=(0, 8))

        for w in (box, info, self.name, self.dots, self.avatar, self.caret):
            w.bind("<Button-1>", self._open_menu)
            w.bind("<Enter>", lambda _e: self._paint(T.c("surface_2")))
            w.bind("<Leave>", lambda _e: self._paint(T.c("surface")))

        self._box = box
        self.refresh()

    # ---- 外观 ----

    def _paint(self, color: str) -> None:
        self._box.configure(bg=color)
        for w in (self.name, self.dots, self.caret):
            w.configure(bg=color)
        self.avatar.configure(bg=color)

    def refresh(self) -> None:
        from ..backend.profiles import current, has_login

        prof = current()
        name = prof.label
        self.name.configure(text=name if len(name) <= 12 else name[:11] + "…")
        self.avatar.delete("all")
        self.avatar.create_oval(1, 1, 25, 25, fill=T.c("accent"), outline="")
        self.avatar.create_text(13, 13, text=(name[:1] or "?"), fill="#fff",
                                font=(T.FAMILY, 10, "bold"))
        lg = has_login(prof.slug)
        marks = "".join("●" if lg[k] else "○" for k in ("zhs", "icve", "chaoxing"))
        self.dots.configure(text=f"{marks}  智慧树 · 职教 · 学习通")

    # ---- 菜单 ----

    def _open_menu(self, event: tk.Event) -> None:
        from ..backend.profiles import current, list_profiles

        if self._menu is not None:
            try:
                self._menu.unpost()
            except Exception:  # noqa: BLE001,S110
                pass

        m = tk.Menu(self, tearoff=0, bg=T.c("surface"), fg=T.c("ink"),
                    activebackground=T.c("accent_soft"), activeforeground=T.c("accent"),
                    borderwidth=0, font=T.FONT_SMALL,
                    activeborderwidth=0)
        cur = current().slug
        for p in list_profiles():
            label = ("✓ " if p.slug == cur else "   ") + p.label
            m.add_command(label=label,
                          command=lambda s=p.slug: self._switch(s))
        m.add_separator()
        m.add_command(label="＋ 新建账号…", command=self._new)
        m.add_command(label="✎ 重命名当前…", command=self._rename)
        m.add_command(label="🗑 删除当前…", command=self._delete)

        self._menu = m
        try:
            m.tk_popup(event.x_root, event.y_root)
        finally:
            m.grab_release()

    def _switch(self, slug: str) -> None:
        from ..backend.profiles import activate_profile, current

        if slug == current().slug:
            return
        activate_profile(slug)
        self.app.on_profile_changed()

    # ---- 增删改 ----

    def _ask(self, title: str, initial: str = "") -> str | None:
        from tkinter import simpledialog

        return simpledialog.askstring("CourseHub", title, initialvalue=initial,
                                      parent=self.app)

    def _new(self) -> None:
        from ..backend.profiles import create

        name = self._ask("新账号叫什么？（会各自存一套配置和登录态）")
        if not name or not name.strip():
            return
        prof = create(name.strip(), activate=True)
        self.app.log("ok", f"已新建账号「{prof.label}」，目录 {prof.dir}")
        self.app.on_profile_changed()

    def _rename(self) -> None:
        from ..backend.profiles import current, rename

        prof = current()
        name = self._ask("改个名字", prof.label)
        if not name or not name.strip():
            return
        rename(prof.slug, name.strip())
        self.app.log("ok", f"已重命名为「{name.strip()}」")
        self.app.on_profile_changed()

    def _delete(self) -> None:
        from tkinter import messagebox

        from ..backend.profiles import current, delete, list_profiles

        prof = current()
        if len(list_profiles()) <= 1:
            messagebox.showinfo("CourseHub", "只剩这一个账号了，删不了", parent=self.app)
            return
        if not messagebox.askyesno(
            "CourseHub",
            f"删掉「{prof.label}」？\n\n它的配置、登录态、缓存都会一起没了，不可恢复。",
            parent=self.app,
        ):
            return
        # 先切到别人再删，不然删的是当前正在用的
        others = [p for p in list_profiles() if p.slug != prof.slug]
        from ..backend.profiles import activate_profile

        activate_profile(others[0].slug)
        okc = delete(prof.slug)
        self.app.log("warn" if okc else "err",
                     f"已删除「{prof.label}」" if okc else "删除失败")
        self.app.on_profile_changed()
