"""MOOC 学院适配（`mooc.icve.com.cn` 的课 = 门户「我的课程」里的 MOOC）

## 摸清的两套东西

MOOC 跟职教云不是一个后台，**一次登录要换两张票**：

1. **门户票**（`www.icve.com.cn`）
   ```
   POST /prod-api/uc/passLogin?token=<sso票>     header: isToken: false
   → {"code":200,"msg":"登录成功","data":"<门户 token>"}
   ```
   拿到后必须**写回 Cookie**（`token` + `zhzj-Token`），只带 header 会 401。
   门户接口：`/mooc/myCourse`、`/mooc/myLearn`、`/zjy/myLearn`、`/zyk/myCourse`。

2. **AI 域票**（`ai.icve.com.cn`，MOOC 课件都在这里）
   ```
   GET /prod-api/auth/passLogin?token=<sso票>  → data.access_token
   ```
   之后 `Authorization: Bearer` + `X-AI-Token: Bearer` 都能用：

   | 用途 | 接口 |
   |---|---|
   | 章 | `GET course/courseDesign/getStudentDesignList?courseInfoId&courseId` |
   | 节 / 课件 | `GET course/courseDesign/getCellList?courseInfoId&courseId&parentId` |
   | 已完成课件 | `GET course/studyRecord/completed/courseware?...` → id 列表 |
   | 学习明细 | `GET course/studyRecord/getCellStudyList?...` |
   | **上报**（刷课，默认不调用） | `POST course/studyRecord` |

用户要求：**先把程序写完，别真刷**。所以本模块把上报也实现了，但只有显式
`--brush` 才会走到，默认全程只读。
"""

from __future__ import annotations

import uuid
from dataclasses import dataclass, field
from typing import Any

import httpx

PORTAL = "https://www.icve.com.cn/prod-api"
AI = "https://ai.icve.com.cn/prod-api"
UA = ("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
      "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36")

CONTAINER = {"父节点", "子节点", "文件夹", "目录", "folder"}


def _rows(data: Any) -> list:
    if isinstance(data, list):
        return data
    if not isinstance(data, dict):
        return []
    for key in ("rows", "data", "list", "records"):
        v = data.get(key)
        if isinstance(v, list):
            return v
        if isinstance(v, dict):
            for k2 in ("rows", "list", "records"):
                if isinstance(v.get(k2), list):
                    return v[k2]
    return []


@dataclass
class Course:
    course_id: str
    course_info_id: str
    name: str = ""
    info_name: str = ""
    teacher: str = ""
    done: int = 0
    total: int = 0
    raw: dict[str, Any] = field(default_factory=dict)

    @property
    def label(self) -> str:
        extra = f"（{self.info_name}）" if self.info_name else ""
        return f"{self.name}{extra}"


@dataclass
class Cell:
    node_id: str
    name: str = ""
    file_type: str = ""
    parent_id: str = ""
    video_time: float = 0.0
    speed: float = 0.0
    done: bool = False
    raw: dict[str, Any] = field(default_factory=dict)

    @property
    def is_image(self) -> bool:
        return self.file_type.lower() in ("image", "img", "图片", "jpg", "png")

    @property
    def is_video(self) -> bool:
        return self.file_type.lower() in ("video", "mp4", "音频", "audio") or self.video_time > 0

    @property
    def label(self) -> str:
        return (self.name or self.node_id)[:46]


class MoocClient:
    def __init__(self, sso_token: str, cookie: str = "") -> None:
        self.sso = (sso_token or "").strip()
        self.portal_token = ""
        self.ai_token = ""
        self.user_name = ""
        self.last_error = ""
        self.http = httpx.Client(
            headers={"User-Agent": UA, "Accept": "application/json, text/plain, */*"},
            timeout=25.0, follow_redirects=True,
        )
        if cookie:
            for part in cookie.split(";"):
                if "=" in part:
                    k, v = part.split("=", 1)
                    try:
                        self.http.cookies.set(k.strip(), v.strip(), domain="www.icve.com.cn")
                    except Exception:  # noqa: BLE001,S110
                        pass

    # ------------------------------------------------------------ 登录

    def login(self) -> bool:
        if not self.sso:
            self.last_error = "没有 sso 票（就是浏览器 localStorage 里的那个 token）"
            return False
        # 1) 门户票
        r = self.http.post(f"{PORTAL}/uc/passLogin", params={"token": self.sso},
                           headers={"isToken": "false",
                                    "Referer": "https://www.icve.com.cn/userCenter"})
        try:
            d = r.json()
        except Exception:  # noqa: BLE001
            d = {}
        if d.get("code") != 200 or not d.get("data"):
            self.last_error = f"门户换票失败：{d.get('msg') or r.status_code}"
            return False
        self.portal_token = str(d["data"])
        self.http.cookies.set("token", self.sso, domain="www.icve.com.cn")
        self.http.cookies.set("zhzj-Token", self.portal_token, domain="www.icve.com.cn")
        self.http.headers["Authorization"] = f"Bearer {self.portal_token}"

        # 2) AI 域票
        r2 = self.http.get(f"{AI}/auth/passLogin", params={"token": self.sso},
                           headers={"Referer": "https://ai.icve.com.cn/"})
        try:
            d2 = r2.json()
        except Exception:  # noqa: BLE001
            d2 = {}
        self.ai_token = str((d2.get("data") or {}).get("access_token") or "")
        if not self.ai_token:
            self.last_error = f"AI 域换票失败：{d2.get('msg') or r2.status_code}"
            return False

        info = self.http.get(f"{PORTAL}/getInfo").json()
        u = (info.get("user") or {}) if isinstance(info, dict) else {}
        self.user_name = str(u.get("realName") or u.get("nickName") or u.get("userName") or "")
        return True

    def _ai_headers(self) -> dict[str, str]:
        return {"Authorization": f"Bearer {self.ai_token}",
                "X-AI-Token": f"Bearer {self.ai_token}",
                "Referer": "https://ai.icve.com.cn/app/"}

    # ------------------------------------------------------------ 我的课程

    def my_courses(self) -> list[Course]:
        out: list[Course] = []
        seen: set[str] = set()
        for path in ("mooc/myCourse", "mooc/myLearn"):
            r = self.http.get(f"{PORTAL}/{path}", params={"pageNum": 1, "pageSize": 100})
            try:
                data = r.json()
            except Exception:  # noqa: BLE001
                continue
            if (data or {}).get("code") != 200:
                continue
            for row in _rows(data):
                if not isinstance(row, dict):
                    continue
                cid = str(row.get("courseId") or row.get("id") or "")
                cif = str(row.get("courseInfoId") or "")
                if not cid or cid in seen:
                    continue
                seen.add(cid)
                out.append(Course(
                    course_id=cid, course_info_id=cif,
                    name=str(row.get("courseName") or ""),
                    info_name=str(row.get("openCourseName") or row.get("courseInfoName") or ""),
                    teacher=str(row.get("teacherName") or ""),
                    raw=row,
                ))
        return out

    # ------------------------------------------------------------ 课程树

    def _chapters(self, course: Course) -> list[dict]:
        r = self.http.get(f"{AI}/course/courseDesign/getStudentDesignList",
                          params={"courseInfoId": course.course_info_id,
                                  "courseId": course.course_id},
                          headers=self._ai_headers())
        try:
            return [x for x in _rows(r.json()) if isinstance(x, dict)]
        except Exception:  # noqa: BLE001
            return []

    def _children(self, course: Course, parent: str) -> list[dict]:
        r = self.http.get(f"{AI}/course/courseDesign/getCellList",
                          params={"courseInfoId": course.course_info_id,
                                  "courseId": course.course_id, "parentId": parent},
                          headers=self._ai_headers())
        try:
            return [x for x in _rows(r.json()) if isinstance(x, dict)]
        except Exception:  # noqa: BLE001
            return []

    def cells_from_study_list(self, course: Course) -> list[Cell]:
        """退路：直接用 `getCellStudyList` 的行当课件清单

        实测：树接口只给到"节"（子节点），再往下 `getCellList` 返回空；
        但学习明细接口一次给全——`cellName` = 文件名、`sourceId` = 课件 id、
        `videoTime` = 视频秒数。刷课需要的三样全在，所以拿它当清单。
        """
        done = {str(x) for x in self.done_ids(course)}
        out: list[Cell] = []
        seen: set[str] = set()
        for row in self.study_rows(course):
            sid = str(row.get("sourceId") or "")
            if not sid or sid in seen:
                continue
            seen.add(sid)
            name = str(row.get("cellName") or row.get("name") or "")
            lower = name.lower()
            ftype = "video" if lower.endswith((".mp4", ".m3u8", ".flv", ".mov")) else (
                "ppt" if lower.endswith((".ppt", ".pptx")) else (
                    "pdf" if lower.endswith(".pdf") else (
                        "image" if lower.endswith((".jpg", ".png", ".jpeg", ".gif")) else "doc")))
            try:
                vtime = float(row.get("videoTime") or 0)
            except (TypeError, ValueError):
                vtime = 0.0
            out.append(Cell(
                node_id=sid, name=name, file_type=ftype,
                video_time=vtime, done=sid in done, raw=row,
            ))
        return out

    def cells(self, course: Course) -> list[Cell]:
        """递归到底：章 → 节 → 课件；树走不到叶子就退回学习明细"""
        leaves: list[Cell] = []

        def walk(node: dict, depth: int = 0) -> None:
            if depth > 6:
                return
            ftype = str(node.get("fileType") or "")
            if ftype in CONTAINER or not ftype:
                for child in self._children(course, str(node.get("id") or "0")):
                    walk(child, depth + 1)
                return
            rec = node.get("studentStudyRecord") or {}
            try:
                speed = float(rec.get("speed") or node.get("speed") or 0)
            except (TypeError, ValueError):
                speed = 0.0
            try:
                vtime = float(node.get("videoTime") or 0)
            except (TypeError, ValueError):
                vtime = 0.0
            leaves.append(Cell(
                node_id=str(node.get("id") or ""),
                name=str(node.get("name") or ""),
                file_type=ftype,
                parent_id=str(node.get("parentId") or ""),
                video_time=vtime,
                speed=speed,
                raw=node,
            ))

        top = self._chapters(course)
        if not top:
            for node in self._children(course, "0"):
                walk(node)
        else:
            for node in top:
                walk(node)
        if not leaves:
            # 树的叶子层取不到 → 用学习明细当清单
            leaves = self.cells_from_study_list(course)
        return leaves

    # ------------------------------------------------------------ 进度（只读）

    def done_ids(self, course: Course) -> set[str]:
        r = self.http.get(f"{AI}/course/studyRecord/completed/courseware",
                          params={"courseInfoId": course.course_info_id,
                                  "courseId": course.course_id},
                          headers=self._ai_headers())
        try:
            data = r.json().get("data") or []
            return {str(x) for x in data}
        except Exception:  # noqa: BLE001
            return set()

    def study_rows(self, course: Course) -> list[dict]:
        r = self.http.get(f"{AI}/course/studyRecord/getCellStudyList",
                          params={"courseInfoId": course.course_info_id,
                                  "courseId": course.course_id,
                                  "pageNum": 1, "pageSize": 500},
                          headers=self._ai_headers())
        try:
            return [x for x in _rows(r.json()) if isinstance(x, dict)]
        except Exception:  # noqa: BLE001
            return []

    # ------------------------------------------------------------ 上报（默认不调用）

    def submit(self, course: Course, cell: Cell, actual: float, total: float,
               duration: float | None = None) -> bool:
        """MOOC 心跳：`POST course/studyRecord`

        **用户明确要求先别刷**，所以这里只实现不调用；CLI 要 `--brush` 才进来。
        """
        record = {
            "actualNum": round(actual, 2),
            "courseId": course.course_id,
            "courseInfoId": course.course_info_id,
            "id": str(uuid.uuid4()).upper(),
            "lastNum": round(actual, 2),
            "resourceTotalNum": round(total, 2),
            "sourceId": cell.node_id,
            "speed": 100.0,
            "studyDuration": round(duration if duration is not None else total, 2),
            "totalNum": round(total, 2),
        }
        r = self.http.post(f"{AI}/course/studyRecord", json=record,
                           headers=self._ai_headers())
        try:
            return r.json().get("code") == 200
        except Exception:  # noqa: BLE001
            self.last_error = (r.text or "")[:120]
            return False

    def close(self) -> None:
        try:
            self.http.close()
        except Exception:  # noqa: BLE001,S110
            pass
