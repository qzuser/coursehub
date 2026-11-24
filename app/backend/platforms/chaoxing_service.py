"""学习通（超星）平台适配

底层是 `api/`（来自 https://github.com/Samueli924/chaoxing，GPL-3.0）。
这个文件只做三件事：配置读写、账号登录、把它的调用包成 PlatformService。

账号密码不写进 config.ini（那是仓库文件），走 state/secrets.ini。
"""

from __future__ import annotations

import threading
from typing import Any, Callable

from ..service import CourseRow, NotLoggedIn, PlatformService


class ChaoxingService(PlatformService):
    key = "chaoxing"
    label = "学习通"

    # ---------------------------------------------------------- 配置

    def _settings(self):
        from ..config import load_settings

        return load_settings()

    def _account(self) -> tuple[str, str]:
        """账号密码：优先 state/secrets.ini，其次 config.ini 的 [chaoxing]"""
        # _secret 在 zhs 的 config 里（早期就为题库 token 写的那个）
        from .zhs.config import _secret

        st = self._settings()
        cfg = getattr(st, "config_path", None)
        user = _secret(cfg, "chaoxing", "username", getattr(st, "cx_username", "") or "")
        pwd = _secret(cfg, "chaoxing", "password", getattr(st, "cx_password", "") or "")
        return user.strip(), pwd.strip()

    # ---------------------------------------------------------- cookie

    def _cookie_file(self):
        """学习通的 cookie 文件位置

        api/config.py 里 GlobalConst.COOKIES_PATH 是相对路径 "cookies.txt"，
        相对当前工作目录 —— 打包后 cwd 不可控，所以启动时改指 state/ 下。
        """
        from ..config import state_dir

        return state_dir() / "chaoxing_cookies.txt"

    def _bind_cookie_path(self) -> None:
        from .chaoxing.api.config import GlobalConst

        GlobalConst.COOKIES_PATH = str(self._cookie_file())

    def logged_in(self) -> bool:
        if self._cookie_file().exists():
            return True
        user, pwd = self._account()
        return bool(user and pwd)

    def _client(self, log: bool = True):
        from .chaoxing.api.base import Account, Chaoxing

        self._bind_cookie_path()
        user, pwd = self._account()
        has_cookie = self._cookie_file().exists()

        if not (has_cookie or (user and pwd)):
            raise NotLoggedIn("学习通还没登录（设置页填账号密码，或放 state/chaoxing_cookies.txt）")

        account = Account(user, pwd) if (user and pwd) else None
        cx = Chaoxing(account)
        try:
            # 有 cookie 先试 cookie（不用密码、也不会触发登录风控）
            result = cx.login(login_with_cookies=has_cookie)
        except Exception as exc:  # noqa: BLE001
            raise NotLoggedIn(f"学习通登录出错：{type(exc).__name__}: {exc}") from exc
        if not result or not result.get("status"):
            msg = (result or {}).get("msg", "登录失败")
            raise NotLoggedIn(f"学习通登录失败：{msg}")
        if log:
            self.log("ok", f"学习通登录成功：{result.get('msg', '')}")
        return cx

    # ---------------------------------------------------------- 课程

    def courses(self, deep: bool = False) -> list[CourseRow]:
        cx = self._client()
        items = cx.get_course_list() or []
        self.log("info", f"学习通：读到 {len(items)} 门课")

        rows: list[CourseRow] = []
        for it in items:
            cid = str(it.get("courseId") or it.get("courseid") or it.get("id") or "")
            name = it.get("title") or it.get("name") or "?"
            row = CourseRow(platform="chaoxing", key=cid, name=name, raw=it)
            if deep:
                try:
                    points = cx.get_course_point(
                        it["courseId"], it["clazzId"], it["cpi"]
                    )
                    pts = (points or {}).get("points") or []
                    row.total = len(pts)
                    done = sum(
                        1 for p in pts
                        if str(p.get("jobCount", 0)) == str(p.get("jobFinishCount", -1))
                        and int(p.get("jobCount") or 0) > 0
                    )
                    row.done = done
                    row.status = ("已完成" if row.total and done >= row.total
                                  else (f"待刷 {row.total - done}" if row.total else ""))
                except Exception as exc:  # noqa: BLE001
                    row.status = f"统计失败：{type(exc).__name__}"
                    self.log("warn", f"{name}：{row.status}")
            else:
                row.status = "待统计"
            rows.append(row)
        return rows

    # ---------------------------------------------------------- 开刷

    def brush(self, rows: list[CourseRow],
              on_progress: Callable[[str, float, str], None],
              stop: threading.Event) -> None:
        cx = self._client()
        from .platforms.chaoxing.main import process_course

        cfg = {
            "speed": float(getattr(self._settings(), "speed", 1.0) or 1.0),
            "jobs": int(getattr(self._settings(), "jobs", 1) or 1),
            "notopen_action": "retry",
        }
        total = max(len(rows), 1)
        for idx, row in enumerate(rows, 1):
            if stop.is_set():
                self.log("warn", "已停止")
                return
            name = row.name[:26]
            on_progress(name, (idx - 1) / total * 100.0, f"第 {idx}/{total} 门")
            self.log("info", f"[{idx}/{total}] 开始学习通课程：{row.name}")
            try:
                process_course(cx, row.raw, cfg)
                self.log("ok", f"[{idx}/{total}] {row.name} 处理完")
            except Exception as exc:  # noqa: BLE001
                self.log("err", f"[{idx}/{total}] {row.name} 失败："
                                f"{type(exc).__name__}: {exc}")
            on_progress(name, idx / total * 100.0, f"已处理 {idx}/{total} 门")
        on_progress("完成", 100.0, f"共 {total} 门")
