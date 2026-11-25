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

import time
import uuid
from dataclasses import dataclass, field
from pathlib import Path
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
            timeout=httpx.Timeout(30.0, connect=10.0),
            limits=httpx.Limits(max_connections=16, max_keepalive_connections=16),
            follow_redirects=True,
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

    def _cache_file(self) -> "Path | None":
        base = getattr(self, "state_dir", None)
        if base is None:
            return None
        p = Path(base) / "mooc_token.json"
        return p

    def save_cache(self) -> None:
        p = self._cache_file()
        if p is None:
            return
        import json as _json

        try:
            p.parent.mkdir(parents=True, exist_ok=True)
            p.write_text(_json.dumps(
                {"sso": self.sso, "portal_token": self.portal_token,
                 "ai_token": self.ai_token, "user_name": self.user_name,
                 "saved_at": time.strftime("%Y-%m-%d %H:%M:%S")},
                ensure_ascii=False, indent=2), encoding="utf-8")
        except Exception:  # noqa: BLE001,S110
            pass

    def try_cache(self) -> bool:
        """先用上次换好的票试一下，能通就不再打换票接口（那接口会限流）"""
        p = self._cache_file()
        if p is None or not p.exists():
            return False
        import json as _json

        try:
            data = _json.loads(p.read_text(encoding="utf-8"))
        except Exception:  # noqa: BLE001
            return False
        if str(data.get("sso") or "") != self.sso:
            return False
        ai = str(data.get("ai_token") or "")
        portal = str(data.get("portal_token") or "")
        if not ai or not portal:
            return False
        self.ai_token = ai
        self.portal_token = portal
        self.user_name = str(data.get("user_name") or "")
        self.http.cookies.set("token", self.sso, domain="www.icve.com.cn")
        self.http.cookies.set("zhzj-Token", portal, domain="www.icve.com.cn")
        self.http.headers["Authorization"] = f"Bearer {portal}"
        # 用最轻的只读接口验证
        try:
            r = self.http.get(f"{AI}/course/studyRecord/completed/courseware",
                              params={"courseInfoId": "-", "courseId": "-"},
                              headers=self._ai_headers(), timeout=12.0)
            body = r.json()
            if isinstance(body, dict) and body.get("code") in (200, 500):
                return True
        except Exception:  # noqa: BLE001
            pass
        self.ai_token = ""
        self.portal_token = ""
        return False

    def login(self) -> bool:
        if not self.sso:
            self.last_error = "没有 sso 票（就是浏览器 localStorage 里的那个 token）"
            return False
        if self.try_cache():
            return True        # 上次换好的票还能用，不打换票接口
        # 1) 门户票（实测会限流：ReadTimeout / 502，退避重试 3 次）
        d: dict = {}
        last_exc: Exception | None = None
        for _attempt, wait in enumerate((0, 5, 12)):
            if wait:
                time.sleep(wait)
            try:
                r = self.http.post(
                    f"{PORTAL}/uc/passLogin", params={"token": self.sso},
                    headers={"isToken": "false",
                             "Referer": "https://www.icve.com.cn/userCenter"})
                d = r.json()
                last_exc = None
                break
            except Exception as exc:  # noqa: BLE001
                last_exc = exc
                d = {}
        if last_exc is not None:
            self.last_error = (
                f"连不上门户（{type(last_exc).__name__}）：重试 3 次仍失败，"
                "多半是被限流了，等 1~2 分钟再跑"
            )
            return False
        if d.get("code") != 200 or not d.get("data"):
            self.last_error = f"门户换票失败：{d.get('msg') or r.status_code}"
            return False
        self.portal_token = str(d["data"])
        self.http.cookies.set("token", self.sso, domain="www.icve.com.cn")
        self.http.cookies.set("zhzj-Token", self.portal_token, domain="www.icve.com.cn")
        self.http.headers["Authorization"] = f"Bearer {self.portal_token}"

        # 2) AI 域票
        try:
            r2 = self.http.get(f"{AI}/auth/passLogin", params={"token": self.sso},
                               headers={"Referer": "https://ai.icve.com.cn/"})
            d2 = r2.json()
        except Exception as exc:  # noqa: BLE001
            self.last_error = f"连不上 AI 域（{type(exc).__name__}）：网络慢或被限流，稍等再试"
            return False
        self.ai_token = str((d2.get("data") or {}).get("access_token") or "")
        if not self.ai_token:
            self.last_error = f"AI 域换票失败：{d2.get('msg') or r2.status_code}"
            return False

        try:
            info = self.http.get(f"{PORTAL}/getInfo").json()
            u = (info.get("user") or {}) if isinstance(info, dict) else {}
            self.user_name = str(u.get("realName") or u.get("nickName") or u.get("userName") or "")
        except Exception:  # noqa: BLE001,S110
            self.user_name = ""      # 拿不到姓名不影响刷课
        self.save_cache()
        return True

    def fork(self) -> "MoocClient":
        """复制一份**独立连接池**的客户端，给并发线程用

        httpx.Client 虽然号称线程安全，但多线程同时复用同一批 keep-alive 连接
        实测会冒出 ReadTimeout / ConnectionState 之类的错。每线程一份最省心。
        """
        c = MoocClient.__new__(MoocClient)
        c.sso = self.sso
        c.portal_token = self.portal_token
        c.ai_token = self.ai_token
        c.user_name = self.user_name
        c.last_error = ""
        c.http = httpx.Client(
            headers={"User-Agent": UA, "Accept": "application/json, text/plain, */*"},
            timeout=httpx.Timeout(30.0, connect=10.0),
            limits=httpx.Limits(max_connections=8, max_keepalive_connections=8),
            follow_redirects=True,
        )
        try:
            for ck in self.http.cookies.jar:
                c.http.cookies.set(ck.name, ck.value, domain=ck.domain)
        except Exception:  # noqa: BLE001,S110
            pass
        return c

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
        try:
            r = self.http.post(f"{AI}/course/studyRecord", json=record,
                               headers=self._ai_headers())
        except Exception as exc:  # noqa: BLE001
            # 并发下超时/连接被重置都很常见，必须在这里吃掉：
            # 抛出去会直接终结 worker 线程，剩下的课件就没人刷了
            self.last_error = f"{type(exc).__name__}: {str(exc)[:80]}"
            return False
        try:
            return r.json().get("code") == 200
        except Exception:  # noqa: BLE001
            self.last_error = f"HTTP {r.status_code} {(r.text or '')[:80]}"
            return False

    def close(self) -> None:
        try:
            self.http.close()
        except Exception:  # noqa: BLE001,S110
            pass
