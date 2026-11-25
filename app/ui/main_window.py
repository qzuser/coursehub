"""主窗口：左侧导航 + 右侧页面容器"""

from __future__ import annotations

import tkinter as tk

from . import theme as T
from .widgets import Sidebar

PAGES: list[tuple[str, str, str]] = [
    ("overview", "◈", "总览"),
    ("courses", "▤", "课程"),
    ("tools", "✦", "工具"),
    ("settings", "⚙", "设置"),
    ("logs", "▦", "日志"),
]


class Page(tk.Frame):
    """所有页面的基类"""

    title = ""

    def __init__(self, master: tk.Misc, app: "MainWindow") -> None:
        super().__init__(master, bg=T.BG)
        self.app = app

    def on_show(self) -> None:
        """切到本页时调用（子类覆盖）"""


class MainWindow(tk.Tk):
    def __init__(self) -> None:
        super().__init__()
        self.title("CourseHub · 刷课中枢")
        T.apply(self)
        self._fit_to_screen()

        # ---- 布局 ----
        root = tk.Frame(self, bg=T.BG)
        root.pack(fill="both", expand=True)

        self.sidebar = Sidebar(root, PAGES, self.show)
        self.sidebar.pack(side="left", fill="y")

        right = tk.Frame(root, bg=T.BG)
        right.pack(side="left", fill="both", expand=True)

        # 顶部条
        self.topbar = tk.Frame(right, bg=T.BG, height=66)
        self.topbar.pack(fill="x")
        self.topbar.pack_propagate(False)
        self.page_title = tk.Label(self.topbar, text="", bg=T.BG, fg=T.TEXT,
                                   font=T.FONT_H2, anchor="w")
        self.page_title.pack(side="left", padx=26, pady=20)
        from .profile_switcher import ProfileSwitcher

        self.switcher = ProfileSwitcher(self.topbar, self)
        self.switcher.pack(side="right", padx=(0, 16), pady=8)

        self.top_hint = tk.Label(self.topbar, text="", bg=T.BG, fg=T.TEXT_DIM,
                                 font=T.FONT_SMALL, anchor="e")
        self.top_hint.pack(side="right", padx=(0, 14))

        tk.Frame(right, bg=T.LINE, height=1).pack(fill="x")

        # 页面容器
        self.container = tk.Frame(right, bg=T.BG)
        self.container.pack(fill="both", expand=True)

        # 底部状态栏
        tk.Frame(right, bg=T.LINE, height=1).pack(fill="x")
        self.status = tk.Label(right, text="就绪", bg=T.BG_SOFT, fg=T.TEXT_DIM,
                               font=T.FONT_TINY, anchor="w", padx=26, pady=7)
        self.status.pack(fill="x")

        self._pages: dict[str, Page] = {}
        self._current = ""
        self._build_pages()
        self.show("overview")

    def _fit_to_screen(self) -> None:
        """按屏幕可用空间定初始尺寸并居中

        写死 1160x740 在 1366x768 的老笔记本上会被裁掉底边
        （可用高度只有 ~672）。这里按「屏幕宽高各留一点余量」算，
        同时把 minsize 也压到能塞进最窄的常见分辨率。
        """
        sw = self.winfo_screenwidth()
        sh = self.winfo_screenheight()

        usable_w = max(760, sw - 24)      # 左右边框
        usable_h = max(520, sh - 96)      # 标题栏 + 任务栏

        want_w, want_h = 1280, 840
        w = min(want_w, usable_w)
        h = min(want_h, usable_h)

        x = max(0, (sw - w) // 2)
        y = max(0, (sh - h) // 2 - 24)
        self.geometry(f"{w}x{h}+{x}+{y}")
        self.minsize(min(860, usable_w), min(560, usable_h))
        self._screen = (sw, sh, usable_w, usable_h)

    # ------------------------------------------------------------ 页面

    def _build_pages(self) -> None:
        from .pages.courses import CoursesPage
        from .pages.logs import LogsPage
        from .pages.overview import OverviewPage
        from .pages.settings import SettingsPage
        from .pages.tools import ToolsPage

        for key, cls in (
            ("overview", OverviewPage),
            ("courses", CoursesPage),
            ("tools", ToolsPage),
            ("settings", SettingsPage),
            ("logs", LogsPage),
        ):
            page = cls(self.container, self)
            self._pages[key] = page

    def show(self, key: str) -> None:
        if key == self._current:
            return
        for k, page in self._pages.items():
            if k == key:
                page.pack(fill="both", expand=True)
                page.on_show()
            else:
                page.pack_forget()
        self._current = key
        self.page_title.configure(text=self._pages[key].title)
        self.sidebar.select(key)

    def on_login_changed(self, platform: str = "") -> None:
        """某个平台刚登录成功 / 登录态变了

        课程页那边 on_show() 只在「还没有数据」时才 refresh，
        所以登录完必须主动踢一脚，否则切过去还是空表。
        """
        name = {"zhs": "智慧树", "icve": "智慧职教", "chaoxing": "学习通"}.get(
            platform, platform or "账号")
        self.log("ok", f"{name} 登录态变了，重新拉课程列表")
        cp = self._pages.get("courses")
        if cp is not None:
            cp._rows.clear()
            cp._checked.clear()
            try:
                cp.tree.delete(*cp.tree.get_children())
            except Exception:  # noqa: BLE001,S110
                pass
            cp.refresh()

    def on_profile_changed(self) -> None:
        """换了账号：所有页面的数据都失效了，重新读一遍"""
        from ..backend.profiles import current

        prof = current()
        self.switcher.refresh()
        self.log("ok", f"已切到账号「{prof.label}」（{prof.dir}）")
        self.set_status(f"当前账号：{prof.label}")

        # 设置页重新读配置
        sp = self._pages.get("settings")
        if sp is not None and hasattr(sp, "reload"):
            sp.reload()
        # 课程页清空重拉
        cp = self._pages.get("courses")
        if cp is not None and hasattr(cp, "refresh"):
            cp._rows.clear()
            cp._checked.clear()
            cp.tree.delete(*cp.tree.get_children()) if hasattr(cp, "tree") else None
            cp.refresh()
        self.show("overview")

    def set_status(self, text: str) -> None:
        self.status.configure(text=text)

    def set_hint(self, text: str) -> None:
        self.top_hint.configure(text=text)

    def log(self, level: str, message: str) -> None:
        """所有后端输出都走这里"""
        page = self._pages.get("logs")
        if page is not None and hasattr(page, "write"):
            page.write(level, message)
