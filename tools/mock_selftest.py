"""端到端自检：起一个假平台，把登录 → 列课 → 展开课件 → 心跳 → 回读 → 汇总整条链路跑通

    python tools/mock_selftest.py

不碰真平台、不需要账号。假服务按真实字段回包（含 401、allowLogin 拒绝、AES 校验），
所以能验出"心跳体字段写错了/加密没解对/进度没回读"这类只有连真平台才会暴露的问题。

它验的东西：
  1. 裸 token 登录 → getInfo 200
  2. SPOC / MOOC / 资源库 三门课都能列出来
  3. 课件树递归到底、叶子类型判断对
  4. SPOC 的 AES body 服务端能解开（用同一个 token 反解比对字段）
  5. 心跳按 5 秒一跳推进、末跳精确落在总长
  6. 刷完回读 speed=100，判定 ok
  7. 已完成 / 作业类 会被跳过
  8. 报告文件写出来了
"""

from __future__ import annotations

import base64
import json
import sys
import tempfile
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT))

TOKEN = "eyJhbGciOiJIUzI1NiJ9.eyJ1c2VyX2lkIjoiMTIzNDU2In0.sig"
FAILS: list[str] = []
STATE: dict[str, dict] = {}


def check(cond: bool, label: str) -> bool:
    if cond:
        print(f"  [OK] {label}")
        return True
    print(f"  [!!] {label}")
    FAILS.append(label)
    return False


# ---------------------------------------------------------------- 假平台


COURSES = {
    "spoc": {"courseId": "C_SPOC", "courseInfoId": "I_SPOC", "classId": "K_SPOC",
             "courseName": "[SPOC] 假课-职教云"},
    "mooc": {"courseId": "C_MOOC", "courseInfoId": "I_MOOC", "classId": "K_MOOC",
             "courseName": "[MOOC] 假课-学院"},
    "zyk": {"courseId": "C_ZYK", "courseInfoId": "I_ZYK", "classId": "",
            "courseName": "[资源库] 假课"},
}

# 课件：id -> (名字, 类型, 真实时长秒)
CELLS = {
    "spoc": {
        "S1": ("视频一", "视频", 60),
        "S2": ("视频二（已看完）", "视频", 30),
        "S3": ("章节作业", "作业", 0),
    },
    "mooc": {
        "M1": ("MOOC 视频", "视频", 40),
    },
    "zyk": {
        "Z1": ("资源库文档", "文档", 50),
        "Z2": ("资源库图片", "图片", 0),
    },
}


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, *_a):  # 静音
        return

    # ---------------------------------------------------------- 工具
    def _json(self, obj, code: int = 200) -> None:
        raw = json.dumps(obj, ensure_ascii=False).encode()
        self.send_response(code)
        self.send_header("Content-Type", "application/json;charset=UTF-8")
        self.send_header("Content-Length", str(len(raw)))
        self.end_headers()
        self.wfile.write(raw)

    def _need_token(self) -> bool:
        auth = self.headers.get("Authorization") or ""
        if auth.startswith("Bearer ") and auth[7:].strip():
            return True
        self._json({"code": 401, "msg": "令牌不能为空"})
        return False

    def _body(self) -> dict:
        n = int(self.headers.get("Content-Length") or 0)
        if not n:
            return {}
        try:
            return json.loads(self.rfile.read(n).decode("utf-8"))
        except Exception:  # noqa: BLE001
            return {}

    # ---------------------------------------------------------- 路由
    def do_GET(self) -> None:  # noqa: N802
        path = self.path.split("?")[0]
        query = self.path.split("?", 1)[1] if "?" in self.path else ""

        if path.endswith("/auth/passLogin"):
            if "token=" not in query:
                self._json({"code": 200, "data": {"allowLogin": False,
                                                  "notAllowLoginMsg": "参数异常！"}})
                return
            self._json({"code": 200, "data": {"access_token": "DOMAIN-" + TOKEN,
                                              "expires_in": 1440}})
            return

        if path.endswith("/system/user/getInfo"):
            if not self._need_token():
                return
            self._json({"code": 200, "user": {"userId": "123456", "realName": "测试同学"}})
            return

        if path.endswith("/spoc/courseInfoStudent/myCourseList"):
            if not self._need_token():
                return
            self._json({"code": 200, "rows": [COURSES["spoc"]]})
            return

        if path.endswith("/spoc/course/mooc/getMyCourseList"):
            if not self._need_token():
                return
            self._json({"code": 200, "rows": [COURSES["mooc"]]})
            return

        if path.endswith("/teacher/courseInfoStudent/myCourseList"):
            if not self._need_token():
                return
            self._json({"code": 200, "rows": [COURSES["zyk"]]})
            return

        # SPOC 课件树
        if path.endswith("/spoc/courseDesign/study/record"):
            if not self._need_token():
                return
            rows = []
            for n, v in CELLS["spoc"].items():
                row = {"id": n, "name": v[0], "fileType": v[1],
                       "speed": STATE.get(n, {}).get("speed", 100.0 if n == "S2" else 0.0)}
                if v[2]:
                    row["videoTime"] = v[2]
                rows.append(row)
            self._json({"code": 200, "rows": rows})
            return

        if path.endswith("/spoc/courseDesign/getStudyCellInfo"):
            if not self._need_token():
                return
            cid = query.split("id=")[1].split("&")[0]
            st = STATE.get(cid, {})
            self._json({"code": 200, "data": {"studentStudyRecord": {
                "studyTime": st.get("pos", 0), "speed": st.get("speed", 0)}}})
            return

        # MOOC 课件树
        if path.endswith("/course/courseDesign/getStudentDesignList"):
            if not self._need_token():
                return
            self._json({"code": 200, "data": [
                {"id": "M1", "name": "MOOC 视频", "fileType": "视频", "videoTime": 40,
                 "speed": STATE.get("M1", {}).get("speed", 0.0)}]})
            return

        if path.endswith("/course/courseDesign/getCellList"):
            if not self._need_token():
                return
            self._json({"code": 200, "data": []})
            return

        # 资源库课件树
        if path.endswith("/teacher/courseContent/studyMoudleList"):
            if not self._need_token():
                return
            self._json([{"id": "MOD1", "name": "模块一"}])
            return

        if path.endswith("/teacher/courseContent/studyList"):
            if not self._need_token():
                return
            self._json([
                {"id": "Z1", "name": "资源库文档", "fileType": "文档", "parentId": "MOD1",
                 "time": 50, "speed": STATE.get("Z1", {}).get("speed", 0.0)},
                {"id": "Z2", "name": "资源库图片", "fileType": "图片", "parentId": "MOD1",
                 "speed": STATE.get("Z2", {}).get("speed", 0.0)},
            ])
            return

        if path.endswith("/teacher/studyRecord/flushSpeed"):
            if not self._need_token():
                return
            self._json({"code": 200})
            return

        self._json({"code": 404, "msg": "no route " + path}, 404)

    def do_POST(self) -> None:  # noqa: N802
        self._write()

    def do_PUT(self) -> None:  # noqa: N802
        self._write()

    def _write(self) -> None:
        path = self.path.split("?")[0]
        body = self._body()
        if not self._need_token():
            return

        # SPOC：AES 解回来校验
        if path.endswith("/spoc/studyRecord"):
            from app import crypto

            param = body.get("param", "")
            if not param:
                self._json({"code": 500, "msg": "缺 param"})
                return
            try:
                from Crypto.Cipher import AES
                from Crypto.Util.Padding import unpad

                raw = base64.b64decode(param.replace("%25", "%").replace("%2B", "+"))
                plain = unpad(AES.new(crypto.aes_key(TOKEN).encode(), AES.MODE_ECB)
                              .decrypt(raw), AES.block_size)
                rec = json.loads(plain.decode())
            except Exception as exc:  # noqa: BLE001
                self._json({"code": 500, "msg": f"解密失败 {exc}"})
                return
            cid = rec.get("sourceId", "")
            STATE.setdefault(cid, {})
            STATE[cid]["pos"] = float(rec.get("actualNum") or 0)
            total = float(rec.get("totalNum") or 1)
            STATE[cid]["speed"] = min(100.0, STATE[cid]["pos"] * 100.0 / max(total, 1))
            STATE[cid]["beats"] = STATE[cid].get("beats", 0) + 1
            self._json({"code": 200, "msg": "ok"})
            return

        if path.endswith("/course/studyRecord") or path.endswith("/course/mooc/studyRecord"):
            cid = body.get("sourceId", "")
            STATE.setdefault(cid, {})
            STATE[cid]["pos"] = float(body.get("actualNum") or 0)
            total = float(body.get("totalNum") or 1)
            STATE[cid]["speed"] = min(100.0, STATE[cid]["pos"] * 100.0 / max(total, 1))
            STATE[cid]["beats"] = STATE[cid].get("beats", 0) + 1
            self._json({"code": 200})
            return

        if path.endswith("/teacher/studyRecord/"):
            cid = body.get("sourceId", "")
            STATE.setdefault(cid, {})
            STATE[cid]["pos"] = float(body.get("actualNum") or 0)
            total = float(body.get("totalNum") or 1)
            STATE[cid]["speed"] = min(100.0, STATE[cid]["pos"] * 100.0 / max(total, 1))
            STATE[cid]["beats"] = STATE[cid].get("beats", 0) + 1
            self._json({"code": 200})
            return

        self._json({"code": 404, "msg": "no route " + path}, 404)


# ---------------------------------------------------------------- 主流程


def main() -> int:
    print("=" * 66)
    print("  icve-multi 端到端自检（假平台，不联网、不用账号）")
    print("=" * 66)

    srv = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
    port = srv.server_address[1]
    threading.Thread(target=srv.serve_forever, daemon=True).start()
    base = f"http://127.0.0.1:{port}/prod-api"
    print(f"  假平台起在 {base}")

    from app import config as cfg
    from app import runner
    from app.client import Client
    from app.config import load

    for k in ("zjy2", "ai", "zyk", "sso"):
        cfg.ENDPOINTS[k] = base

    tmp = Path(tempfile.mkdtemp())
    (tmp / "config.ini").write_text(
        "[common]\njobs = 2\ndelay = 0\ndashboard = false\n"
        "[auth]\ntoken = " + TOKEN + "\n"
        "[stealth]\nrest_every = 0\n",
        encoding="utf-8",
    )
    st = load(tmp / "config.ini")
    st.project_dir = tmp

    print("\n1) 登录")
    c = Client(st)
    check(c.login(), "裸 token 登录成功")
    check(c.user_name == "测试同学", f"取到用户信息（{c.user_name}）")
    check(c.stu_id == "123456", f"从 JWT 取到 stu_id（{c.stu_id}）")

    print("\n2) 列课程")
    courses = c.list_courses()
    kinds = {x.kind for x in courses}
    check(len(courses) == 3, f"三门课都列出来了（{len(courses)}）")
    check(kinds == {"spoc", "mooc", "resource"}, f"三种类型齐全（{kinds}）")
    check(c.ensure_ai() and c.ensure_zyk(), "AI 域 / 资源库域换票成功")

    print("\n3) 展开课件")
    cells = runner.collect(st, c, courses)
    check(len(cells) == 6, f"解析出 6 个课件（{len(cells)}）")
    by_id = {x.cell_id: x for x in cells}
    check(by_id["S1"].total_sec == 60, "SPOC 视频总长 = videoTime")
    check(by_id["M1"].total_sec == 40, "MOOC 视频总长 = videoTime")
    check(by_id["Z1"].total_sec == 50, "资源库课件总长 = time")
    check(by_id["Z2"].is_image and by_id["Z2"].total_sec == 1.0, "图片类是计数形")
    check("作业" in by_id["S3"].skippable, "作业类被标记为跳过")
    check(by_id["S2"].done, "已完成的课件识别为 done")

    print("\n4) 开刷")
    summary = runner.run_cells(st, c.token, c.sso_token, cells)
    check(summary.done == 4, f"刷完 4 个（{summary.done}）")
    check(summary.skipped == 2, f"跳过 2 个：已完成 + 作业（{summary.skipped}）")
    check(summary.failed == 0, f"没有失败（{summary.failed}）")
    check(STATE.get("S1", {}).get("speed") == 100.0, "S1 服务端记账到 100%")
    check(STATE.get("S1", {}).get("beats") == 12, f"S1 打了 12 跳（60/5）")
    check(STATE.get("Z2", {}).get("beats") == 1, "图片类只打 1 跳")

    print("\n5) 报告")
    p = runner.save_report(st, summary)
    check(p.exists(), "last-run.json 写出来了")
    data = json.loads(p.read_text(encoding="utf-8"))
    check(data["counts"]["ok"] == 4, "报告里的计数对得上")

    print("\n6) 重复跑的幂等性")
    cells2 = runner.collect(st, c, courses)
    summary2 = runner.run_cells(st, c.token, c.sso_token, cells2)
    check(summary2.done == 0, "第二次跑不再重复刷")
    check(summary2.skipped >= 5, f"全部按已完成/跳过处理（{summary2.skipped}）")

    srv.shutdown()
    print()
    if FAILS:
        print(f"[!!] {len(FAILS)} 项未通过：" + "；".join(FAILS))
        return 1
    print("[OK] 端到端全部通过")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
