"""智慧职教（ICVE）客户端：三个域 + 登录态 + 进度上报

平台分三套后台，同一个账号、三个 token：

| 域 | base | 装什么课 |
|---|---|---|
| zjy2 | `https://zjy2.icve.com.cn/prod-api` | SPOC / 职教云（有班级、要 AES 心跳） |
| ai | `https://ai.icve.com.cn/prod-api` | MOOC 学院（课程树、明文心跳） |
| zyk | `https://zyk.icve.com.cn/prod-api` | 资源库（明文心跳，URL 末尾斜杠必需） |

登录只要一个 `sso` 票或 bearer token，三个域各自 `auth/passLogin` 换票。
"""

from __future__ import annotations

import base64
import json
import time
import uuid
from dataclasses import dataclass, field
from typing import Any

import httpx

from . import crypto
from .config import ENDPOINTS, Settings


@dataclass
class Course:
    index: int
    kind: str                 # spoc / mooc / resource
    name: str = ""
    course_id: str = ""
    course_info_id: str = ""
    class_id: str = ""
    raw: dict[str, Any] = field(default_factory=dict)

    @property
    def tag(self) -> str:
        return {"spoc": "SPOC", "mooc": "MOOC", "resource": "资源库"}.get(self.kind, self.kind)

    @property
    def token(self) -> str:
        """去重用的稳定键"""
        return f"{self.kind}:{self.course_info_id or self.course_id}:{self.class_id}"


@dataclass
class Cell:
    course: Course
    cell_id: str
    name: str = ""
    file_type: str = ""
    parent_id: str = ""
    total_sec: float = 0.0        # 该课件要申报的总秒数
    speed: float = 0.0            # 平台已记录完成度 0-100
    is_image: bool = False
    skippable: str = ""           # 非课件类（作业/测验/考试/讨论）：有心跳也没意义
    dur_known: bool = False       # total_sec 是从视频头里量出来的，还是兜底值
    raw: dict[str, Any] = field(default_factory=dict)

    @property
    def done(self) -> bool:
        return self.speed >= 100.0

    @property
    def label(self) -> str:
        return (self.name or self.cell_id)[:40]


class ApiError(RuntimeError):
    pass


class Client:
    def __init__(self, settings: Settings) -> None:
        self.s = settings
        # 先在构造函数里洗一遍：脏 token 会带着引号进 Authorization 头，
        # 平台看到 `Bearer 'xxx'` 只会回一句含糊的「参数异常！」
        self.token = self.clean_token(settings.token)
        self.sso_token = self.clean_token(settings.sso_token)
        self.ai_token = ""
        self.zyk_token = ""
        self.user: dict[str, Any] = {}
        self.stu_id = ""
        self.user_name = ""
        self.last_error = ""
        self.net_errors = 0
        self._ai_tried = False
        self._zyk_tried = False

        # 注意：这里**不能**带 Origin/Referer 指向门户。
        # 拿门户的 Referer 去请求 zjy2 的 auth/passLogin，平台会回
        # 「您的页面长时间未刷新，请重新登录！」——看着像票过期，其实是跨站被拒。
        # Referer 按域在 request() 里补。
        headers = {
            "User-Agent": settings.user_agent,
            "Accept": "application/json, text/plain, */*",
        }
        if settings.cookie:
            headers["Cookie"] = settings.cookie
        self.http = httpx.Client(headers=headers, timeout=20.0, follow_redirects=True)
        if self.token:
            self.http.headers["Authorization"] = f"Bearer {self.token}"
        else:
            self.http.headers.pop("Authorization", None)

    # ---------------------------------------------------------------- 基础请求

    def _url(self, domain: str, path: str) -> str:
        base = ENDPOINTS[domain if domain in ENDPOINTS else "zjy2"]
        return f"{base}/{path.lstrip('/')}"

    def request(self, domain: str, method: str, path: str,
                params: dict | None = None, body: Any = None,
                timeout: float = 20.0) -> dict | None:
        url = self._url(domain, path)
        headers: dict[str, str] = {
            "Referer": {
                "zjy2": "https://zjy2.icve.com.cn/",
                "ai": "https://ai.icve.com.cn/",
                "zyk": "https://zyk.icve.com.cn/",
            }.get(domain, "https://www.icve.com.cn/")
        }
        if domain == "zyk" and self.zyk_token:
            headers["Authorization"] = f"Bearer {self.zyk_token}"
            headers["Referer"] = "https://zyk.icve.com.cn/icve-study/courseDetailed"
        elif domain == "ai" and self.ai_token:
            headers["X-AI-Token"] = f"Bearer {self.ai_token}"
        try:
            r = self.http.request(method, url, params=params, json=body,
                                  headers=headers or None, timeout=timeout)
        except Exception as exc:  # noqa: BLE001
            self.net_errors += 1
            self.last_error = f"{type(exc).__name__}: {exc}"
            return None
        if r.status_code >= 400:
            self.last_error = f"HTTP {r.status_code} {url}"
            return None
        try:
            return r.json() if r.content else {}
        except Exception:  # noqa: BLE001
            self.last_error = f"非 JSON 响应 {url}: {r.text[:120]}"
            return None

    def get(self, path: str, params: dict | None = None, domain: str = "zjy2", **kw) -> dict | None:
        return self.request(domain, "GET", path, params=params, **kw)

    def post(self, path: str, body: Any = None, domain: str = "zjy2", **kw) -> dict | None:
        return self.request(domain, "POST", path, body=body, **kw)

    def put(self, path: str, body: Any = None, domain: str = "zjy2", **kw) -> dict | None:
        return self.request(domain, "PUT", path, body=body, **kw)

    # ---------------------------------------------------------------- 登录

    @staticmethod
    def _extract_token(data: Any) -> str:
        if not isinstance(data, dict):
            return ""
        for key in ("access_token", "accessToken", "token"):
            v = data.get(key)
            if isinstance(v, str) and v:
                return v
        inner = data.get("data")
        if isinstance(inner, dict):
            for key in ("access_token", "accessToken", "token"):
                v = inner.get(key)
                if isinstance(v, str) and v:
                    return v
            if str(inner.get("allowLogin")).lower() == "false":
                return ""
        return ""

    # 平台拒绝换票时的原话 → 人话（实测 2026-11-16）
    LOGIN_HINTS = {
        "参数异常": "这个值不是有效的 sso 票。常见原因：复制时带了引号/换行，"
                   "或者复制成了别的 key（要的是 localStorage 里 token 那一项）",
        "长时间未刷新": "sso 票过期了，平台要求重新登录：浏览器刷新一下页面再取一次",
        "Token无效": "票无效（可能已过期或被顶掉），重新登录后再取",
        "用户信息为空": "票换到了，但对面说用户信息为空——通常还是票过期，重登一次",
        "统一用户请求失败": "资源库域换票失败，通常是票过期，重登一次",
    }

    @classmethod
    def explain(cls, msg: str) -> str:
        for key, hint in cls.LOGIN_HINTS.items():
            if key in (msg or ""):
                return hint
        return ""

    @staticmethod
    def clean_token(value: str) -> str:
        """把用户粘进来的东西洗干净

        从浏览器复制常带的脏东西：外层引号（`'eyJ...'`）、首尾空白、换行、
        零宽字符、`Bearer ` 前缀、结尾的逗号或分号。带着它们发给平台，
        平台只会回一句「参数异常！」——用户根本看不出是自己多复制了一个引号。
        """
        s = str(value or "")
        for ch in ("\u200b", "\ufeff", "\u00a0", "\n", "\r", "\t"):
            s = s.replace(ch, "")
        s = s.strip()
        while len(s) >= 2 and s[0] in "'\"`\u201c\u201d\u2018\u2019" and s[-1] in "'\"`\u201c\u201d\u2018\u2019":
            s = s[1:-1].strip()
        s = s.strip("'\"`")
        if s.lower().startswith("bearer "):
            s = s[7:].strip()
        return s.strip().rstrip(",;").strip()

    @staticmethod
    def looks_like_jwt(value: str) -> bool:
        """JWT 是 a.b.c 三段；UUID/短串是 sso 票，必须先换票"""
        v = (value or "").strip()
        return v.count(".") == 2 and len(v) > 40

    def login(self) -> bool:
        """应用登录态 → 拉用户信息 → 从 JWT 取 stu_id

        平台这边有两种东西，长得完全不一样：

        | 你手上是什么 | 长相 | 怎么用 |
        |---|---|---|
        | localStorage 里的 `token` | `c5db5613-d5f1-4e8a-...`（UUID） | **它是 sso 票**，得先 `auth/passLogin?token=<它>` 换成 JWT |
        | passLogin 换回来的 `access_token` | `eyJhbGciOiJIUzUxMiJ9.xxx.yyy`（JWT） | 直接 `Authorization: Bearer <它>` |

        拿 UUID 硬当 Bearer 用，服务端会回 `{"code":500,"msg":"内部服务器错误"}`——
        所以这里自动判断，别让人猜。
        """
        self.token = self.clean_token(self.token)
        self.sso_token = self.clean_token(self.sso_token)
        # 洗完之后头里那个旧值也得跟着变，否则发出去的是 `Bearer 'xxx'`
        if self.token:
            self.http.headers["Authorization"] = f"Bearer {self.token}"
        else:
            self.http.headers.pop("Authorization", None)
        if self.token and not self.looks_like_jwt(self.token):
            # 手上是 sso 票：先换票
            # 注意：**这次给的值优先**。session.json 里可能还躺着上次的旧票，
            # `or` 会让旧票顶掉新票，于是永远报"长时间未刷新"——这个坑踩过。
            self.sso_token = self.token
            data = self.get("auth/passLogin", {"token": self.sso_token}, timeout=15)
            tok = self._extract_token(data)
            if tok:
                self.token = tok
            else:
                raw = ""
                if isinstance(data, dict):
                    inner = data.get("data")
                    raw = str(data.get("msg") or "")
                    if isinstance(inner, dict):
                        raw = str(inner.get("notAllowLoginMsg") or raw)
                hint = self.explain(raw)
                self.last_error = f"sso 票换 token 失败：{raw or '无响应'}" + (
                    f"\n      原因：{hint}" if hint else ""
                )
                self.login_raw = raw
                return False

        if not self.token and self.sso_token:
            data = self.get("auth/passLogin", {"token": self.sso_token}, timeout=15)
            self.token = self._extract_token(data)
            if not self.token:
                self.last_error = "sso 票换 token 失败" + (
                    f"：{(data or {}).get('msg', '')}" if data else ""
                )
                return False
        if not self.token:
            self.last_error = "没有 token，先 login"
            return False

        self.http.headers["Authorization"] = f"Bearer {self.token}"
        info = self.get("system/user/getInfo", timeout=15)
        if not info or info.get("code") != 200:
            self.last_error = "token 无效或已过期" + (
                f"：{info.get('msg')}" if isinstance(info, dict) and info.get("msg") else ""
            )
            return False

        self.user = info.get("user") or {}
        self.user_name = str(
            self.user.get("realName") or self.user.get("nickName")
            or self.user.get("userName") or ""
        )
        self.stu_id = self._jwt_user_id(self.token) or str(self.user.get("userId") or "")
        return True

    @staticmethod
    def _jwt_user_id(token: str) -> str:
        try:
            payload = token.split(".")[1]
            payload += "=" * (-len(payload) % 4)
            data = json.loads(base64.urlsafe_b64decode(payload))
            return str(data.get("user_id") or data.get("userId") or "")
        except Exception:  # noqa: BLE001
            return ""

    def _pass_login(self, domain: str) -> tuple[bool, str]:
        """用一个已有的 sso 票换指定域的票

        坑：`auth/passLogin` 必须用 **sso 票**，而且不能带主域的 `Authorization`
        （带着它去换 AI 域，平台回 `用户信息为空！`；资源库回 `统一用户请求失败！`）。
        所以这里显式去掉 Authorization 再发。
        """
        auth = self.sso_token or self.token
        if not auth:
            return False, "本地没有 token"
        self.http.headers.pop("Authorization", None)
        try:
            data = self.request(domain, "GET", "auth/passLogin", params={"token": auth},
                                timeout=15)
        finally:
            if self.token:
                self.http.headers["Authorization"] = f"Bearer {self.token}"
        tok = self._extract_token(data)
        if not tok:
            msg = ""
            if isinstance(data, dict):
                msg = str(data.get("msg") or "")
                inner = data.get("data")
                if isinstance(inner, dict):
                    msg = str(inner.get("notAllowLoginMsg") or msg)
            return False, msg or "换票被拒"
        if domain == "ai":
            self.ai_token = tok
        else:
            self.zyk_token = tok
        return True, ""

    def ensure_ai(self) -> bool:
        if self.ai_token:
            return True
        if self._ai_tried:
            return False
        self._ai_tried = True
        ok, msg = self._pass_login("ai")
        if not ok:
            self.last_error = f"AI 域换票失败：{msg}"
        return ok

    def ensure_zyk(self) -> bool:
        if self.zyk_token:
            return True
        if self._zyk_tried:
            return False
        self._zyk_tried = True
        ok, msg = self._pass_login("zyk")
        if not ok:
            self.last_error = f"资源库域换票失败：{msg}"
        return ok

    # ---------------------------------------------------------------- 课程列表

    def list_courses(self) -> list[Course]:
        """三门后台都问一遍，并把每门后台各自回了多少记在 self.list_stats 里

        为什么要记：用户看到"只有 2 门"时，得能一眼分清是
        「平台就给了 2 门」还是「某一门后台没读到」——后者要给原始原因。
        """
        out: list[Course] = []
        seen: set[str] = set()
        stats: dict[str, Any] = {"spoc": 0, "mooc": 0, "resource": 0, "notes": []}
        self.list_stats = stats

        def add(c: Course) -> None:
            if c.token in seen:
                return
            seen.add(c.token)
            out.append(c)

        # SPOC / 职教云
        data = self.get("spoc/courseInfoStudent/myCourseList",
                        {"pageNum": 1, "pageSize": 100, "flag": "3"})
        rows = self._rows(data)
        if not isinstance(rows, list):
            rows = []
        if not rows:
            rows = self._rows(self.get("spoc/courseInfoStudent/app/myCourseList",
                                       {"pageNum": 1, "pageSize": 100})) or []
        stats["spoc"] = len([r for r in rows if isinstance(r, dict)])
        for r in rows:
            if not isinstance(r, dict):
                continue
            add(Course(
                index=0, kind="spoc",
                name=str(r.get("courseName") or r.get("name") or ""),
                course_id=str(r.get("courseId") or ""),
                course_info_id=str(r.get("courseInfoId") or ""),
                class_id=str(r.get("classId") or ""),
                raw=r,
            ))

        # MOOC 学院
        mooc = self.get("spoc/course/mooc/getMyCourseList",
                        {"pageNum": 1, "pageSize": 100, "type": "1"})
        mrows = self._rows(mooc)
        stats["mooc"] = len(mrows) if isinstance(mrows, list) else 0
        if isinstance(mooc, dict) and mooc.get("code") not in (200, None):
            stats["notes"].append(f"MOOC 学院返回 {mooc.get('code')}：{mooc.get('msg', '')}")
        if isinstance(mrows, list):
            for r in mrows:
                if not isinstance(r, dict):
                    continue
                add(Course(
                    index=0, kind="mooc",
                    name=str(r.get("courseName") or r.get("name") or ""),
                    course_id=str(r.get("courseId") or ""),
                    course_info_id=str(r.get("courseInfoId") or ""),
                    class_id=str(r.get("classId") or ""),
                    raw=r,
                ))

        # 资源库
        if not self.ensure_zyk():
            stats["notes"].append(f"资源库换票失败：{self.last_error}")
        if self.ensure_zyk():
            zyk = self.get("teacher/courseInfoStudent/myCourseList",
                           {"pageNum": 1, "pageSize": 100}, domain="zyk")
            zrows = self._rows(zyk)
            stats["resource"] = len(zrows) if isinstance(zrows, list) else 0
            if isinstance(zyk, dict) and zyk.get("code") not in (200, None):
                stats["notes"].append(f"资源库返回 {zyk.get('code')}：{zyk.get('msg', '')}")
            if isinstance(zrows, list):
                for r in zrows:
                    if not isinstance(r, dict):
                        continue
                    add(Course(
                        index=0, kind="resource",
                        name=str(r.get("courseName") or r.get("name") or ""),
                        course_id=str(r.get("courseId") or ""),
                        course_info_id=str(r.get("courseInfoId")
                                           or r.get("resourceCourseInfoId") or ""),
                        class_id=str(r.get("classId") or ""),
                        raw=r,
                    ))

        for i, c in enumerate(out, 1):
            c.index = i
        return out

    @staticmethod
    def _rows(data: Any) -> Any:
        if isinstance(data, list):
            return data
        if not isinstance(data, dict):
            return []
        for key in ("rows", "data"):
            v = data.get(key)
            if isinstance(v, list):
                return v
            if isinstance(v, dict):
                for k2 in ("rows", "list", "records"):
                    if isinstance(v.get(k2), list):
                        return v[k2]
        return []

    # ---------------------------------------------------------------- 课程树

    def cells(self, course: Course) -> list[Cell]:
        if course.kind == "mooc":
            if not self.ensure_ai():
                return []
            return self._cells_mooc(course)
        if course.kind == "resource":
            if not self.ensure_zyk():
                return []
            return self._cells_zyk(course)
        return self._cells_spoc(course)

    # -- SPOC
    def _spoc_level(self, course: Course, level: int, parent: str = "0") -> list[dict]:
        paths = [
            ("spoc/courseDesign/study/record",
             {"courseId": course.course_id, "courseInfoId": course.course_info_id,
              "classId": course.class_id, "level": str(level), "parentId": parent}),
            ("spoc/courseDesign/studyList",
             {"courseId": course.course_id, "courseInfoId": course.course_info_id,
              "parentId": parent}),
            ("spoc/nzyk/courseDesign/studyList",
             {"courseId": course.course_id, "courseInfoId": course.course_info_id,
              "parentId": parent}),
        ]
        for path, params in paths:
            rows = self._rows(self.get(path, params))
            if isinstance(rows, list) and rows:
                return [r for r in rows if isinstance(r, dict)]
        return []

    def _cells_spoc(self, course: Course) -> list[Cell]:
        leaves: list[Cell] = []

        def walk(level: int, parent: str, depth: int = 0) -> None:
            if depth > 8:
                return
            for node in self._spoc_level(course, level, parent):
                nid = str(node.get("id") or "")
                ftype = str(node.get("fileType") or "")
                if not self._is_container(ftype):
                    leaves.append(self._make_cell(course, node))
                else:
                    walk(level + 1, nid, depth + 1)

        walk(1, "0")
        return leaves

    # -- MOOC
    def _cells_mooc(self, course: Course) -> list[Cell]:
        leaves: list[Cell] = []
        roots = self._rows(self.get("course/courseDesign/getStudentDesignList",
                                    {"courseInfoId": course.course_info_id,
                                     "courseId": course.course_id}, domain="ai"))
        nodes: list[dict] = [r for r in (roots or []) if isinstance(r, dict)]

        def walk(parent: str, depth: int = 0) -> None:
            if depth > 8:
                return
            rows = self._rows(self.get("course/courseDesign/getCellList",
                                       {"courseInfoId": course.course_info_id,
                                        "courseId": course.course_id,
                                        "parentId": parent}, domain="ai"))
            for node in (rows or []):
                if not isinstance(node, dict):
                    continue
                ftype = str(node.get("fileType") or "")
                if not self._is_container(ftype):
                    leaves.append(self._make_cell(course, node))
                else:
                    walk(str(node.get("id") or ""), depth + 1)

        if nodes:
            for n in nodes:
                ftype = str(n.get("fileType") or "")
                if not self._is_container(ftype):
                    leaves.append(self._make_cell(course, n))
                else:
                    walk(str(n.get("id") or "0"))
        else:
            walk("0")
        return leaves

    # -- 资源库
    def _cells_zyk(self, course: Course) -> list[Cell]:
        leaves: list[Cell] = []
        modules = self.get("teacher/courseContent/studyMoudleList",
                           {"courseInfoId": course.course_info_id}, domain="zyk")
        nodes = modules if isinstance(modules, list) else self._rows(modules)
        if not isinstance(nodes, list):
            nodes = []

        def walk(parent: str, level: int, depth: int = 0) -> None:
            if depth > 8:
                return
            rows = self.get("teacher/courseContent/studyList",
                            {"level": level, "parentId": parent,
                             "courseInfoId": course.course_info_id}, domain="zyk")
            if not isinstance(rows, list):
                return
            for node in rows:
                if not isinstance(node, dict):
                    continue
                ftype = str(node.get("fileType") or "")
                if self._is_container(ftype):
                    walk(str(node.get("id") or ""), level + 1, depth + 1)
                else:
                    leaves.append(self._make_cell(course, node))

        for m in nodes:
            if not isinstance(m, dict):
                continue
            mid = str(m.get("id") or "")
            walk(mid, 2)
        if not leaves:
            walk("0", 1)
        return leaves

    # ---------------------------------------------------------------- 课件模型

    # 平台的 fileType 实测取值为小写英文：video / ppt / pdf / doc / image …
    IMAGE_TYPES = {
        "图片", "img", "image", "jpg", "jpeg", "png", "gif", "bmp", "webp",
    }
    VIDEO_TYPES = {"video", "mp4", "音频", "audio", "mp3"}
    DOC_TYPES = {"ppt", "pptx", "pdf", "doc", "docx", "txt", "xls", "xlsx", "文档"}
    SKIP_TYPES = {
        "作业", "测验", "考试", "讨论", "课堂活动", "签到",
        "homework", "exam", "quiz", "topic", "discussion",
    }
    # 目录层：父节点 / 子节点 都是"还要往里走"的
    CONTAINER_TYPES = {"父节点", "子节点", "文件夹", "目录", "folder", "catalog"}

    def _is_container(self, ftype: str) -> bool:
        """这一层节点是不是"还得往下翻"的目录"""
        f = (ftype or "").strip()
        if not f:
            return True
        return f in self.CONTAINER_TYPES

    def _make_cell(self, course: Course, node: dict) -> Cell:
        ftype = str(node.get("fileType") or "")
        name = str(node.get("name") or node.get("fileName") or node.get("cellName") or "")
        raw_sec = 0.0
        for key in ("videoTime", "duration", "totalTime", "time", "studyTime"):
            try:
                v = float(node.get(key) or 0)
            except (TypeError, ValueError):
                v = 0.0
            if v > 0:
                raw_sec = v
                break
        speed = 0.0
        for key in ("speed", "studySpeed", "completeRate", "progress"):
            try:
                v = float(node.get(key) or 0)
            except (TypeError, ValueError):
                v = 0.0
            if v > 0:
                speed = v
                break
        low = ftype.lower()
        is_video = low in self.VIDEO_TYPES or any(k in ftype for k in ("视频", "音频"))
        is_image = low in {t.lower() for t in self.IMAGE_TYPES}
        skippable = ""
        for key in self.SKIP_TYPES:
            if key and (key in ftype or key.lower() in low):
                skippable = f"{key}类没有心跳口径，跳过"
                break
        if is_image:
            total = 1.0
        elif raw_sec > 0:
            total = raw_sec * self.s.time_factor
        elif is_video:
            # 平台的 SPOC 树里压根不带时长，视频只能用兜底值；想准就自己填
            total = self.s.video_seconds
        else:
            total = self.s.doc_seconds
        return Cell(
            course=course,
            dur_known=raw_sec > 0,
            cell_id=str(node.get("id") or ""),
            name=name,
            file_type=ftype,
            parent_id=str(node.get("parentId") or ""),
            total_sec=round(max(1.0, total), 2),
            speed=speed,
            is_image=is_image,
            skippable=skippable,
            raw={**node, "_file_url": self.file_url(node)},
        )

    # ---------------------------------------------------------------- 媒体时长

    @staticmethod
    def file_url(node: dict) -> str:
        """从节点的 fileUrl 里取出**能直接下**的地址

        实测：`fileUrl` 是一段 JSON 字符串，里面有三个地址——
        - `ossGenUrl` …/gen_zyk/…  这个 **404**（要签名）
        - `ossOriUrl` …/zyk/…      这个 **206 正常**，Range 请求也能用
        所以优先 ossOriUrl。
        """
        raw = node.get("fileUrl")
        if isinstance(raw, dict):
            return str(raw.get("ossOriUrl") or raw.get("ossGenUrl") or "")
        s = str(raw or "").strip()
        if not s:
            return ""
        if s.startswith("{"):
            try:
                data = json.loads(s)
                return str(data.get("ossOriUrl") or data.get("ossGenUrl") or "")
            except Exception:  # noqa: BLE001
                return ""
        return s if s.startswith("http") else ""

    def video_duration(self, url: str) -> float:
        """读 mp4 头里的 mvhd 拿真实时长（秒）；拿不到返回 0

        moov 可能在文件头也可能在尾部，两头各取 256 KB 找 `mvhd`。
        mvhd 布局：'mvhd' 之后 → version(1) flags(3)；v0: timescale@+16, duration@+20；
        v1: timescale@+20, duration@+24。
        """
        import struct

        cache = getattr(self, "_dur_cache", None)
        if cache is None:
            cache = self._dur_cache = {}
        if url in cache:
            return cache[url]
        if not url:
            return 0.0

        def parse(buf: bytes) -> float:
            i = buf.find(b"mvhd")
            while i >= 0:
                try:
                    ver = buf[i + 4]
                    if ver == 1:
                        ts, dur = struct.unpack(">IQ", buf[i + 20:i + 32])
                    else:
                        ts, dur = struct.unpack(">II", buf[i + 16:i + 24])
                    if ts and dur:
                        return float(dur) / float(ts)
                except Exception:  # noqa: BLE001
                    pass
                i = buf.find(b"mvhd", i + 4)
            return 0.0

        secs = 0.0
        try:
            head = self.http.get(url, headers={"Range": "bytes=0-262143"}, timeout=20.0)
            if head.status_code in (200, 206):
                secs = parse(head.content)
            if not secs:
                size = int(head.headers.get("content-length") or 0)
                if size > 262144:
                    tail = self.http.get(
                        url, headers={"Range": f"bytes={size-262144}-"}, timeout=20.0
                    )
                    if tail.status_code in (200, 206):
                        secs = parse(tail.content)
        except Exception:  # noqa: BLE001
            secs = 0.0
        cache[url] = secs
        return secs

    # ---------------------------------------------------------------- 进度上报

    def spoc_beat(self, cell: Cell, pos: float, total: float) -> bool:
        """SPOC 心跳：AES-128-ECB(md5(token)[:16]) → {"param": ...}"""
        if not self.token:
            self.last_error = "没有 token，无法加密心跳"
            return False
        record = {
            "actualNum": round(pos, 2),
            "classId": cell.course.class_id,
            "courseInfoId": cell.course.course_info_id,
            "id": str(uuid.uuid4()).upper(),
            "lastNum": round(pos, 2),
            "params": {},
            "resourceTotalNum": round(total, 2),
            "sourceId": cell.cell_id,
            "speed": 100.0,
            "studentId": self.stu_id,
            "studyTime": round(total, 2),
            "totalNum": round(total, 2),
        }
        body = crypto.eval_param(record, self.token)
        data = self.post("spoc/studyRecord", body)
        return bool(data and data.get("code") == 200)

    def mooc_beat(self, cell: Cell, pos: float, total: float) -> bool:
        """MOOC 心跳：明文 JSON，逐端点探测（AI 域两个 / 主域一个）"""
        record = {
            "actualNum": round(pos, 2),
            "courseId": cell.course.course_id,
            "courseInfoId": cell.course.course_info_id,
            "id": str(uuid.uuid4()).upper(),
            "lastNum": round(pos, 2),
            "params": {},
            "resourceTotalNum": round(total, 2),
            "sourceId": cell.cell_id,
            "speed": 100.0,
            "studentId": self.stu_id,
            "studyDuration": round(total, 2),
            "totalNum": round(total, 2),
        }
        if cell.course.class_id:
            record["classId"] = cell.course.class_id

        for method, path, domain in self._mooc_apis():
            data = self.request(domain, method, path, body=record)
            if data and data.get("code") == 200:
                return True
            msg = str((data or {}).get("msg") or "")
            if msg:
                self.last_error = msg
        return False

    def _mooc_apis(self) -> list[tuple[str, str, str]]:
        cached = getattr(self, "_mooc_api_cache", None)
        if cached:
            return [cached]
        return [
            ("POST", "course/studyRecord", "ai"),
            ("PUT", "course/studyRecord", "ai"),
            ("POST", "course/createCourse/studyRecord", "ai"),
            ("POST", "spoc/course/mooc/studyRecord", "zjy2"),
            ("PUT", "spoc/course/mooc/studyRecord", "zjy2"),
        ]

    def zyk_beat(self, cell: Cell, pos: float, total: float) -> bool:
        """资源库心跳：明文 JSON，PUT，URL 末尾斜杠必需"""
        if not self.ensure_zyk():
            return False
        actual = 1 if cell.is_image else round(pos, 2)
        total_num = 1 if cell.is_image else round(total, 2)
        payload = {
            "courseInfoId": cell.course.course_info_id,
            "id": None,
            "parentId": cell.parent_id or "",
            "sourceId": cell.cell_id,
            "studentId": self.stu_id,
            "studyTime": round(pos, 2),
            "actualNum": actual,
            "lastNum": actual,
            "totalNum": total_num,
            "params": {},
        }
        data = self.put("teacher/studyRecord/", payload, domain="zyk")
        return bool(data and data.get("code") in (0, 200))

    # ---------------------------------------------------------------- 进度回读

    def spoc_progress(self, cell: Cell) -> tuple[float, float]:
        data = self.get("spoc/courseDesign/getStudyCellInfo",
                        {"id": cell.cell_id, "classId": cell.course.class_id})
        rec = ((data or {}).get("data") or {}).get("studentStudyRecord") or {}
        try:
            return float(rec.get("studyTime") or 0), float(rec.get("speed") or 0)
        except (TypeError, ValueError):
            return 0.0, 0.0

    def zyk_flush(self, course_info_id: str) -> None:
        """资源库进度结算：不调这个，speed 可能还是旧值"""
        self.get("teacher/studyRecord/flushSpeed", {"courseInfoId": course_info_id},
                 domain="zyk")

    def close(self) -> None:
        try:
            self.http.close()
        except Exception:  # noqa: BLE001,S110
            pass
