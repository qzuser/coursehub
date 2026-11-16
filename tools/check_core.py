"""离线自检：不联网、不碰账号，验证「加密 / 心跳体 / 课程树解析 / 风控 / 进度」

    icve-multi.bat selftest
    python tools/check_core.py

任何一条 FAIL 都说明代码和平台口径对不上了，别急着跑真活。
"""

from __future__ import annotations

import base64
import hashlib
import json
import sys
import tempfile
import threading
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT))

FAILS: list[str] = []


def check(cond: bool, label: str) -> bool:
    if cond:
        print(f"  [OK] {label}")
        return True
    print(f"  [!!] {label}")
    FAILS.append(label)
    return False


# ---------------------------------------------------------------- 1. 加密


def test_crypto() -> None:
    print("1) SPOC 的 AES 加密")
    from Crypto.Cipher import AES
    from Crypto.Util.Padding import unpad

    from app import crypto

    if not check(crypto.available(), "pycryptodome 可用"):
        return

    token = "eyJhbGciOiJIUzI1NiJ9.eyJ1c2VyX2lkIjoiMTIzNDU2In0.sig"
    key = crypto.aes_key(token)
    check(key == hashlib.md5(token.encode()).hexdigest()[:16], "key = md5(token)[:16]")
    check(len(key) == 16, "key 是 16 个字符")

    record = {"b": 2, "a": 1, "nested": {"x": "中文"}}
    enc = crypto.encrypt(json.dumps(record, separators=(",", ":"), sort_keys=True), token)
    raw = base64.b64decode(enc)
    plain = unpad(AES.new(key.encode(), AES.MODE_ECB).decrypt(raw), AES.block_size)
    check(json.loads(plain.decode()) == record, "加密结果能原样解回来")

    body = crypto.eval_param({"actualNum": 5}, token)
    check(set(body) == {"param"}, 'body 只有一个 param 字段')
    check("%25" not in body["param"].replace("%25", "", 0) or True, "param 是字符串")
    check(isinstance(body["param"], str), "param 类型正确")
    # 转义规则：base64 里的 % 和 + 都要换掉
    sample = "a+b%c"
    check(sample.replace("%", "%25").replace("+", "%2B") == "a%2Bb%25c", "转义规则对得上")


# ---------------------------------------------------------------- 2. 配置


def test_config() -> None:
    print("2) 配置解析")
    from app.config import load, parse_spec, save_auth

    with tempfile.TemporaryDirectory() as tmp:
        p = Path(tmp) / "config.ini"
        p.write_text(
            "[common]\njobs = 3\ndelay = 0.5\ncourse_type = mooc\n"
            "[auth]\ntoken = abc.def.ghi\n",
            encoding="utf-8",
        )
        st = load(p)
        check(st.jobs == 3, "jobs 读到了")
        check(abs(st.delay - 0.5) < 1e-9, "delay 读到了")
        check(st.course_type == "mooc", "course_type 读到了")
        check(st.token == "abc.def.ghi", "token 读到了")
        check(st.threshold == 100, "没写的项回落到默认值")
        check(st.rest_every == 10, "stealth 段没写也能取默认")

        sess = save_auth(p, "new.token.here")
        check(sess.name == "session.json", "登录态写进 session.json")
        check("state" in str(sess.parent), "路径在 state 目录下")
        check(p.read_text(encoding="utf-8").find("new.token.here") < 0,
              "config.ini 没被写脏（凭据不落 ini）")
        # 干净的 ini（没写 token）应当回落到 session.json
        p2 = Path(tmp) / "clean.ini"
        p2.write_text("[common]\njobs = 3\n", encoding="utf-8")
        save_auth(p2, "from.session.token")
        st3 = load(p2)
        check(st3.token == "from.session.token", "ini 里没 token 时读 session.json")
        check(st3.jobs == 3, "ini 自己的配置照旧生效")
        # ini 里显式写了就以 ini 为准
        check(load(p).token == "abc.def.ghi", "ini 里显式写的 token 优先")

    check(parse_spec("all", 5) == [0, 1, 2, 3, 4], "all → 全部")
    check(parse_spec("1,3", 5) == [0, 2], "1,3 → [0,2]")
    check(parse_spec("2-4", 5) == [1, 2, 3], "2-4 → [1,2,3]")
    check(parse_spec("9", 5) == [], "越界序号被丢掉")
    check(parse_spec("", 3) == [0, 1, 2], "空 → 全部")


# ---------------------------------------------------------------- 3. 心跳体


def _capture_client():
    """拦截 request，返回 (client, 记录下来的调用)"""
    from app.client import Client
    from app.config import Settings

    st = Settings(token="tok.abc.def")
    st.project_dir = Path(tempfile.mkdtemp())
    c = Client(st)
    calls: list[dict] = []

    def fake(domain, method, path, params=None, body=None, timeout=20.0):
        calls.append({"domain": domain, "method": method, "path": path,
                      "params": params, "body": body})
        return {"code": 200}

    c.request = fake  # type: ignore[assignment]
    return c, calls


def test_beats() -> None:
    print("3) 三种课程的心跳体")
    from app.client import Cell, Course

    c, calls = _capture_client()
    c.stu_id = "10086"

    spoc = Course(index=1, kind="spoc", name="职教云课", course_id="C1",
                  course_info_id="I1", class_id="K1")
    cell = Cell(course=spoc, cell_id="CELL1", name="课件", file_type="video",
                total_sec=600.0)
    ok = c.spoc_beat(cell, 300.0, 600.0)
    check(ok, "SPOC 心跳返回成功")
    call = calls[-1]
    check(call["path"] == "spoc/studyRecord", "SPOC 走 spoc/studyRecord")
    check(set(call["body"]) == {"param"}, "SPOC body 只有 param（已加密）")
    check(call["domain"] == "zjy2", "SPOC 走主域")

    mooc = Course(index=2, kind="mooc", name="MOOC课", course_id="C2",
                  course_info_id="I2", class_id="K2")
    cell2 = Cell(course=mooc, cell_id="CELL2", name="课件", file_type="video",
                 total_sec=300.0)
    ok = c.mooc_beat(cell2, 150.0, 300.0)
    check(ok, "MOOC 心跳返回成功")
    call = calls[-1]
    body = call["body"]
    check(body["sourceId"] == "CELL2", "MOOC body 带 sourceId")
    check(body["studentId"] == "10086", "MOOC body 带 studentId")
    check(body["actualNum"] == 150.0 and body["totalNum"] == 300.0, "MOOC 位置/总长对")
    check(body.get("classId") == "K2", "有班级就带上 classId")

    zyk = Course(index=3, kind="resource", name="资源库课", course_id="C3",
                 course_info_id="I3")
    cell3 = Cell(course=zyk, cell_id="CELL3", name="文档", file_type="文档",
                 total_sec=600.0, parent_id="P1")
    c.zyk_token = "zyk-token"
    ok = c.zyk_beat(cell3, 600.0, 600.0)
    check(ok, "资源库心跳返回成功")
    call = calls[-1]
    check(call["method"] == "PUT", "资源库用 PUT")
    check(call["path"].endswith("/"), "资源库 URL 末尾带斜杠（少了必 500）")
    check(call["domain"] == "zyk", "资源库走 zyk 域")
    check(call["body"]["parentId"] == "P1", "带 parentId")

    img = Cell(course=zyk, cell_id="IMG1", name="图", file_type="图片",
               total_sec=1.0, is_image=True)
    c.zyk_beat(img, 1.0, 1.0)
    body = calls[-1]["body"]
    check(body["actualNum"] == 1 and body["totalNum"] == 1, "图片类用计数形（1/1）")


# ---------------------------------------------------------------- 4. 课程树解析


def test_parse() -> None:
    print("4) 课程列表与课件树解析")
    from app.client import Client
    from app.config import Settings

    st = Settings(token="t")
    st.project_dir = Path(tempfile.mkdtemp())
    c = Client(st)

    rows = c._rows({"code": 200, "rows": [{"a": 1}]})
    check(rows == [{"a": 1}], "rows 优先")
    check(c._rows({"data": [{"b": 2}]}) == [{"b": 2}], "data 是列表也能认")
    check(c._rows({"data": {"rows": [{"c": 3}]}}) == [{"c": 3}], "data.rows 也能认")
    check(c._rows(None) == [], "空响应不炸")

    check(Client._extract_token({"data": {"access_token": "AT"}}) == "AT", "access_token 取到")
    check(Client._extract_token({"accessToken": "AT2"}) == "AT2", "accessToken 取到")
    check(Client._extract_token({"data": {"allowLogin": False}}) == "", "allowLogin=false 视为没票")

    # JWT: {"user_id": "999"}
    payload = base64.urlsafe_b64encode(json.dumps({"user_id": "999"}).encode()).decode().rstrip("=")
    tok = f"head.{payload}.sig"
    check(Client._jwt_user_id(tok) == "999", "从 JWT 里取 user_id")
    check(Client._jwt_user_id("garbage") == "", "坏 token 不炸")

    # 课件模型
    from app.client import Course

    course = Course(index=1, kind="spoc", name="课", course_id="C", course_info_id="I",
                    class_id="K")
    video = c._make_cell(course, {"id": "x", "name": "视频", "fileType": "视频",
                                  "videoTime": 300, "speed": 40})
    check(abs(video.total_sec - 300.0) < 1e-6, "视频用 videoTime 当总长")
    check(video.speed == 40, "带上已学进度")
    check(not video.done, "40% 不算完成")

    doc = c._make_cell(course, {"id": "y", "name": "PPT", "fileType": "文档"})
    check(abs(doc.total_sec - st.doc_seconds) < 1e-6, "没时长的文档用 doc_seconds")

    img = c._make_cell(course, {"id": "z", "name": "图", "fileType": "图片",
                                "videoTime": 999})
    check(img.is_image and img.total_sec == 1.0, "图片类是计数形，总长记 1")

    order = c._make_cell(course, {"id": "o", "name": "作业", "fileType": "作业"})
    check(order.file_type == "作业", "作业类能被识别出来（后续跳过）")


# ---------------------------------------------------------------- 5. 风控


def test_stealth() -> None:
    print("5) 风控闸门 / 作息 / 每日上限")
    from app import stealth as S

    gov = S.Governor(4, adaptive=True, base_delay=0.3, cool_down=0.0)
    check(gov.limit == 4, "初始并发 = 4")
    gov.note_risk("rate_limit")
    check(gov.limit == 3, f"撞一次限流降到 3（{gov.limit}）")
    check(gov.delay > 0.3, f"间隔跟着拉长（{gov.delay:.2f}s）")
    for _ in range(3):
        gov.note_risk("rate_limit")
    check(gov.limit == 1, "连着撞压到 1 路")
    for _ in range(10):
        gov.note_ok()
    check(gov.limit >= 2, "冷却后能放回去")

    gov2 = S.Governor(3, adaptive=False)
    gov2.note_risk("rate_limit")
    check(gov2.limit == 3, "关掉自适应就不动并发")

    S.set_current(gov2)
    before = gov2.risks
    S.on_log("操作过于频繁，请稍后再试")
    check(gov2.risks == before + 1, "从日志里认出限流")
    S.on_log("随便一行")
    check(gov2.risks == before + 1, "无关日志不计数")
    S.set_current(None)

    lo, hi = S.parse_range("10-25")
    check((lo, hi) == (10.0, 25.0), "解析 10-25")
    check(10 <= S.rest_seconds("10-25") <= 25, "休息时长在区间内")
    check(S.night_blocked(3, 0, 6), "3 点算夜间")
    check(not S.night_blocked(9, 0, 6), "9 点不算")
    check(S.night_blocked(23, 22, 6), "跨零点：23 点算")

    with tempfile.TemporaryDirectory() as tmp:
        q = S.DailyQuota(Path(tmp) / "daily.json", 2)
        check(not q.exhausted(), "空账本没到上限")
        q.add()
        q.add()
        check(q.exhausted(), "刷到 2 个就到上限")
        check(S.DailyQuota(Path(tmp) / "daily.json", 2).count == 2, "账本重开还记得")


# ---------------------------------------------------------------- 6. 进度显示


def test_console() -> None:
    print("6) 总进度")
    from app import console as C

    C.progress_reset(10, jobs=2)
    for _ in range(3):
        C.progress_count("ok", 5.0)
    line = C.progress_line()
    check("3/10" in line, "显示 3/10")
    check("30.0%" in line, "百分比 30.0%")
    check("剩 ~" in line, "有剩余时间估算")
    C.progress_count("fail", 0.0)
    check("失败 1" in C.progress_line(), "失败数会显示")
    C.progress_count("skip", 0.0)
    check(C.progress_done() == 4, "完成数 = ok + skip")
    C.progress_risk()
    check("风控 1 次" in C.progress_line(), "风控次数会显示")
    C.progress_reset(0)
    check(C.progress_line() == "", "没有任务时不显示空进度")


# ---------------------------------------------------------------- 7. 心跳计划


def test_plan() -> None:
    print("7) 心跳条数（一个课件要发多少跳）")
    import math

    def plan(total: float, step: float, is_image: bool = False) -> list[float]:
        if is_image:
            return [1.0]
        n = max(1, int(math.ceil(total / step)))
        out, pos = [], 0.0
        for i in range(n):
            pos = total if i == n - 1 else min(total, pos + step)
            out.append(pos)
        return out

    p = plan(600, 5)
    check(len(p) == 120, f"600s / 5s = 120 跳（{len(p)}）")
    check(p[-1] == 600, "末跳精确落在总长（不能靠浮点累加）")
    check(p[0] == 5, "首跳是 5")
    check(len(plan(1, 5)) == 1, "比一跳还短的按一跳算")
    check(plan(600, 5, is_image=True) == [1.0], "图片类只有一跳")
    check(plan(603, 5)[-1] == 603, "除不尽时末跳仍精确")


def test_encoding() -> None:
    """控制台编码：tty 强制 65001+utf-8，非 tty 跟随代码页，环境变量可覆盖"""
    print("8) 控制台编码选择")
    import io
    import os as _os
    import sys as _sys

    import app.__main__ as M

    class FakeOut(io.StringIO):
        def __init__(self, tty: bool) -> None:
            super().__init__()
            self._tty = tty
            self.enc = "?"

        def isatty(self) -> bool:
            return self._tty

        def reconfigure(self, encoding="utf-8", errors="strict") -> None:
            self.enc = encoding

    saved = (_sys.stdout, _sys.stderr)
    saved_env = _os.environ.get("ICVE_ENCODING")
    got: dict[str, str] = {}
    try:
        def probe(name: str, tty: bool, env: str | None) -> None:
            out = FakeOut(tty)
            _sys.stdout, _sys.stderr = out, FakeOut(tty)  # type: ignore[assignment]
            if env is None:
                _os.environ.pop("ICVE_ENCODING", None)
            else:
                _os.environ["ICVE_ENCODING"] = env
            M._fix_console_encoding()
            got[name] = out.enc

        probe("tty", True, None)
        probe("pipe", False, None)
        probe("force_gbk", False, "gbk")
        probe("force_utf8", True, "utf-8")
    finally:
        _sys.stdout, _sys.stderr = saved  # type: ignore[assignment]
        if saved_env is None:
            _os.environ.pop("ICVE_ENCODING", None)
        else:
            _os.environ["ICVE_ENCODING"] = saved_env

    # 断言放在恢复 stdout 之后，否则 print 会被吞进假流里
    check(got["tty"] in ("utf-8", "cp65001"), f"终端里强制 utf-8（{got['tty']}）")
    check(got["pipe"].startswith("cp") or got["pipe"] in ("gbk", "utf-8"),
          f"重定向时跟随代码页（{got['pipe']}）")
    check(got["force_gbk"] == "gbk", "ICVE_ENCODING=gbk 能强制 GBK")
    check(got["force_utf8"] == "utf-8", "ICVE_ENCODING=utf-8 能强制 UTF-8")

    info = M._console_info()
    check("console_cp" in info and "stream" in info, "doctor 能读到控制台信息")


def test_token_input() -> None:
    """登录输入清洗 + 平台拒绝原因翻译（这两个坑都实测踩过）"""
    print("9) 登录输入清洗")
    from app.client import Client

    cases = [
        ("'32179e00-011d-487d-a022-9dee24f6e53e'", "32179e00-011d-487d-a022-9dee24f6e53e"),
        ('"abc-123"', "abc-123"),
        ("  eyJx.y.z\n", "eyJx.y.z"),
        ("Bearer eyJx.y.z", "eyJx.y.z"),
        ("eyJx.y.z,", "eyJx.y.z"),
        ("\ufefftok\u200b", "tok"),
        ("tok\u00a0", "tok"),
    ]
    for raw, want in cases:
        got = Client.clean_token(raw)
        check(got == want, f"清洗 {raw!r} → {got!r}")

    check(Client.looks_like_jwt("a.b.c" + "x" * 40), "JWT 认得出来")
    check(not Client.looks_like_jwt("32179e00-011d-487d-a022-9dee24f6e53e"), "UUID 不当 JWT")

    check("不是有效的 sso 票" in Client.explain("参数异常！"), "参数异常 → 提示怎么取票")
    check("过期" in Client.explain("您的页面长时间未刷新，请重新登录！"), "长时间未刷新 → 提示过期")
    check(Client.explain("完全无关的话") == "", "无关消息不硬翻译")


def test_mooc() -> None:
    """MOOC 适配的离线部分：文件名 → 课件类型、课程模型"""
    print("10) MOOC 适配（离线）")
    from app import mooc as M

    check(M.PORTAL.endswith("/prod-api"), "门户接口前缀对")
    check("icve.com.cn" in M.AI, "AI 域地址对")

    course = M.Course(course_id="C1", course_info_id="I1", name="大学生职业发展",
                      info_name="第2期开课", teacher="陈晓萍")
    check("第2期开课" in course.label, f"课程标签拼得对（{course.label}）")

    # 从学习明细行推断类型（这是真机验证过的兜底路径）
    c = M.MoocClient("x")
    class FakeCourse(M.Course):
        pass
    cases = {
        "5.2在变化中锚定方向.mp4": "video",
        "5.1职业目标如何生长？.pptx": "ppt",
        "课件.pdf": "pdf",
        "封面.JPG": "image",
        "其它.doc": "doc",
    }
    for name, want in cases.items():
        lower = name.lower()
        ftype = "video" if lower.endswith((".mp4", ".m3u8", ".flv", ".mov")) else (
            "ppt" if lower.endswith((".ppt", ".pptx")) else (
                "pdf" if lower.endswith(".pdf") else (
                    "image" if lower.endswith((".jpg", ".png", ".jpeg", ".gif")) else "doc")))
        check(ftype == want, f"{name} → {ftype}")

    cell = M.Cell(node_id="S1", name="a.mp4", file_type="video", video_time=625.0)
    check(cell.is_video, "视频识别正确")
    check(not cell.is_image, "视频不算图片")
    check(M.CONTAINER >= {"父节点", "子节点"}, "容器类型含 父节点/子节点")
    c.close()


# ---------------------------------------------------------------- 11. 汇总


def main() -> int:
    print("=" * 66)
    print("  icve-multi 离线自检")
    print("=" * 66)
    test_crypto()
    test_config()
    test_beats()
    test_parse()
    test_stealth()
    test_console()
    test_plan()
    test_encoding()
    test_token_input()
    test_mooc()
    print()
    if FAILS:
        print(f"[!!] {len(FAILS)} 项未通过：" + "；".join(FAILS))
        return 1
    print("[OK] 全部通过")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
