"""主窗口：左侧导航 + 右侧页面容器"""

from __future__ import annotations

import tkinter as tk
from tkinter import ttk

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
        self.title("MOOC 中枢 · 智慧树 + 智慧职教 + 学习通")
        self.geometry("1160x740")
        self.minsize(920, 620)
        T.apply(self)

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
        self.switcher.pack(side="right", padx=(0, 22), pady=10)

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
