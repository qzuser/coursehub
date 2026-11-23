"""icve-multi 命令行入口

    icve-multi.bat login --token <bearer>     保存登录态
    icve-multi.bat list                       列课程
    icve-multi.bat run -c all                 刷课
    icve-multi.bat run -c 1 --dry-run         只看要刷什么
    icve-multi.bat status                     看登录态和上次结果
    icve-multi.bat probe -c 1 --cell 0        单个课件试探（打印平台原始响应）
    icve-multi.bat doctor                     体检
    icve-multi.bat selftest                   离线自检（不联网）
"""

from __future__ import annotations

import argparse
import os
import sys
import time
from pathlib import Path

from . import crypto, paths
from .client import Client
from .config import ENDPOINTS, Settings, load, parse_spec, save_auth
from .console import dashboard, err, info, ok, rule, say, warn


# ---------------------------------------------------------------- 基建


def _console_info() -> dict[str, Any]:
    """当前编码环境，doctor 会把这些原样打出来"""
    info: dict[str, Any] = {
        "console_cp": 0,
        "stream": getattr(sys.stdout, "encoding", "?") or "?",
        "isatty": False,
        "override": os.environ.get("ICVE_ENCODING", ""),
    }
    try:
        info["isatty"] = bool(sys.stdout.isatty())
    except Exception:  # noqa: BLE001,S110
        pass
    if os.name == "nt":
        try:
            import ctypes

            info["console_cp"] = int(ctypes.windll.kernel32.GetConsoleOutputCP() or 0)
        except Exception:  # noqa: BLE001,S110
            pass
    return info


def _fix_console_encoding() -> None:
    """让"写出去的字节"和"控制台怎么解码"一致

    这套东西在中文 Windows 上有三种常见组合，任何一种错位都是满屏乱码：

    | 控制台代码页 | Python 用什么编码写 | 结果 |
    |---|---|---|
    | 936   | cp936 | 正常 |
    | 65001 | utf-8 | 正常 |
    | 936   | utf-8 | 乱码（最常见） |
    | 65001 | cp936 | 乱码 |

    所以策略是**先把控制台切到 65001，再按 utf-8 写**——两边强制一致；
    写管道/重定向（非终端）时不给人家改控制台，按当前代码页写，
    这样 PowerShell / cmd 重定向也能正常显示。

    还嫌不对就手动指定：
        set ICVE_ENCODING=gbk      （中文控制台老式字体）
        set ICVE_ENCODING=utf-8
    """
    if os.name != "nt":
        return
    override = (os.environ.get("ICVE_ENCODING") or "").strip().lower()
    try:
        is_tty = bool(sys.stdout.isatty())
    except Exception:  # noqa: BLE001
        is_tty = False

    enc = ""
    if override in ("gbk", "cp936", "936", "ansi"):
        enc = "gbk"
    elif override in ("utf-8", "utf8", "65001", "u8"):
        enc = "utf-8"
    else:
        try:
            import ctypes

            if is_tty:
                # 终端：直接把代码页切成 65001，之后一律 utf-8，两边锁死
                ctypes.windll.kernel32.SetConsoleOutputCP(65001)
                enc = "utf-8"
            else:
                cp = int(ctypes.windll.kernel32.GetConsoleOutputCP() or 0)
                enc = f"cp{cp}" if cp > 0 else "gbk"
        except Exception:  # noqa: BLE001
            enc = "utf-8" if is_tty else "gbk"

    for stream in (sys.stdout, sys.stderr):
        try:
            stream.reconfigure(encoding=enc, errors="replace")  # type: ignore[union-attr]
        except Exception:  # noqa: BLE001,S110
            pass


def _entry() -> str:
    """当前入口名：打包后是 exe，源码跑是 bat"""
    return "icve-multi.exe" if paths.frozen() else "icve-multi.bat"


def _project_dir() -> Path:
    return paths.project_dir()


def _load_settings(args: argparse.Namespace) -> Settings:
    cfg = getattr(args, "config", "") or str(paths.default_config())
    st = load(cfg)
    st.project_dir = Path(cfg).resolve().parent if Path(cfg).exists() else _project_dir()
    if getattr(args, "jobs", None):
        st.jobs = int(args.jobs)
    if getattr(args, "force", False):
        st.force = True
    if getattr(args, "limit", None):
        st.limit = int(args.limit)
    if getattr(args, "type", None):
        st.course_type = args.type
    return st.normalized()


def _client(st: Settings) -> Client:
    c = Client(st)
    if not c.login():
        err(c.last_error or "登录失败")
        say()
        info("没登录就这么来：浏览器打开 https://www.icve.com.cn 登录后，")
        info("  F12 → Console → 敲 localStorage.getItem('token') 复制那一串（JWT），然后")
        info(f"  {_entry()} login --token <那一串>")
        raise SystemExit(2)
    return c


def _watch_progress(st: Settings) -> None:
    """非 dashboard 时也每 2 秒报一下，避免长时间没输出像死了"""
    if st.dashboard:
        return


# ---------------------------------------------------------------- 命令


def cmd_login(args: argparse.Namespace) -> int:
    st = _load_settings(args)
    token = (args.token or st.token or "").strip()
    sso = (args.sso or st.sso_token or "").strip()
    if not token and not sso:
        c = Client(st)
        c.sso_token = sso
        c.token = token
        err("没有给 --token 或 --sso")
        say()
        info("从浏览器抠 token（推荐）：")
        info("  1) 浏览器登录 https://www.icve.com.cn")
        info("  2) F12 → Console → localStorage.getItem('token')")
        info(f"  3) {_entry()} login --token <复制到的 JWT>")
        return 2

    st.token = token
    st.sso_token = sso
    c = Client(st)
    if not c.login():
        err(c.last_error or "token 不可用")
        return 2
    save_auth(st.config_path, c.token, c.sso_token or sso)
    ok(f"登录成功：{c.user_name or '(未取到姓名)'}  stu_id={c.stu_id or '(未知)'}")
    if c.sso_token and c.sso_token != c.token:
        info("（输入的是 sso 票，已换成 access_token 并两个都存下了）")
    info(f"凭据已写入 {paths.project_dir() / 'state' / 'session.json'}")
    return 0


def cmd_status(args: argparse.Namespace) -> int:
    st = _load_settings(args)
    rule("=")
    say(f"  配置    : {st.config_path}")
    say(f"  并发/跳 : {st.jobs} 路 / 单跳 {st.step:g}s / 间隔 {st.delay:g}s")
    say(f"  风控    : " + ("自适应开" if st.adaptive else "自适应关")
        + (f"，每 {st.rest_every} 个课件休息 {st.rest_seconds}s" if st.rest_every else ""))
    rule("=")
    c = Client(st)
    if not c.login():
        err(c.last_error or "没有登录态")
        info(f"先登录：{_entry()} login --token <JWT>")
        return 2
    ok(f"登录有效：{c.user_name}  stu_id={c.stu_id}")
    info(f"AI 域  ：{'已换票' if c.ensure_ai() else '不可用 — ' + (c.last_error or '')}")
    info(f"资源库  ：{'已换票' if c.ensure_zyk() else '不可用 — ' + (c.last_error or '')}")
    report = st.state_dir / "last-run.json"
    if report.exists():
        import json

        try:
            data = json.loads(report.read_text(encoding="utf-8"))
            cnt = data.get("counts") or {}
            say()
            info(f"上次运行：{data.get('time')}  "
                 f"完成 {cnt.get('ok', 0)}｜跳过 {cnt.get('skip', 0)}｜"
                 f"失败 {cnt.get('fail', 0)}｜中止 {cnt.get('stopped', 0)}")
            if data.get("stop_reason"):
                warn(f"  停因：{data['stop_reason']}")
        except Exception:  # noqa: BLE001,S110
            pass
    return 0


def cmd_list(args: argparse.Namespace) -> int:
    st = _load_settings(args)
    c = _client(st)
    courses = c.list_courses()
    st_ = getattr(c, "list_stats", {}) or {}
    if not courses:
        warn("一门课都没读到")
        info(f"SPOC/职教云 {st_.get('spoc', 0)} 门｜MOOC 学院 {st_.get('mooc', 0)} 门"
             f"｜资源库 {st_.get('resource', 0)} 门")
        for n in st_.get("notes") or []:
            warn(n)
        if c.last_error:
            info(f"平台说：{c.last_error}")
        return 2
    rule("=")
    for i, course in enumerate(courses, 1):
        say(f"  {i:>2}. [{course.tag:<6}] {course.name}")
    rule("=")
    info(f"SPOC/职教云 {st_.get('spoc', 0)} 门｜MOOC 学院 {st_.get('mooc', 0)} 门"
         f"｜资源库 {st_.get('resource', 0)} 门")
    for n in st_.get("notes") or []:
        warn(n)
    info(f"共 {len(courses)} 门。刷课：{_entry()} run -c 1,3   全部：-c all")
    return 0


def cmd_run(args: argparse.Namespace) -> int:
    from . import runner

    st = _load_settings(args)
    c = _client(st)
    ok(f"登录有效：{c.user_name or c.stu_id}")

    courses = c.list_courses()
    if not courses:
        err("没读到课程")
        return 2
    if st.course_type != "all":
        courses = [x for x in courses if x.kind == st.course_type]
        if not courses:
            err(f"没有 {st.course_type} 类型的课程")
            return 2

    picked_idx = parse_spec(args.courses or st.course_list, len(courses))
    if not picked_idx:
        say()
        rule("=")
        for i, course in enumerate(courses, 1):
            say(f"  {i:>2}. [{course.tag:<6}] {course.name}")
        rule("=")
        try:
            raw = input("  选课（留空=全部，可写 1,3 或 2-4）：").strip()
        except (EOFError, KeyboardInterrupt):
            say()
            return 2
        picked_idx = parse_spec(raw, len(courses))
        if not picked_idx:
            info("没选课，退出")
            return 2
    picked = [courses[i] for i in picked_idx]
    ok("已选 " + "、".join(x.name for x in picked))

    cells = runner.collect(st, c, picked)
    if not cells:
        err("没有可执行的课件")
        return 2
    if st.probe_duration:
        try:
            runner.resolve_durations(c, cells)
        except Exception as exc:  # noqa: BLE001
            warn(f"量时长失败（不影响刷课，用兜底值）：{exc}")

    if args.dry_run:
        say()
        pending = [x for x in cells if not x.done or st.force]
        info(f"共 {len(cells)} 个课件，待刷 {len(pending)}，已完成 {len(cells) - len(pending)}")
        for x in pending[:20]:
            say(f"    · [{x.course.tag}] {x.course.name} / {x.name} "
                f"（{x.file_type or '未知类型'}，{x.total_sec:g}s，已 {x.speed:.0f}%）")
        if len(pending) > 20:
            say(f"    …… 还有 {len(pending) - 20} 个")
        say()
        ok("dry-run：只列任务，不请求上报接口")
        return 0

    total_beats = sum(
        (1 if x.is_image else max(1, int((x.total_sec or 1) / max(1.0, st.step))))
        for x in cells if not x.done or st.force
    )
    info(f"预计 {total_beats} 次心跳，按 {st.jobs} 路并发、{st.delay:g}s 间隔，"
         f"约 {total_beats * max(st.delay, 0.05) / max(1, st.jobs) / 60:.1f} 分钟")

    with dashboard(st.dashboard):
        summary = runner.run_cells(st, c.token, c.sso_token, cells)
    runner.print_summary(summary)

    # 资源库刷完要 flush 一下才能看到进度
    for course in picked:
        if course.kind == "resource":
            try:
                c.zyk_flush(course.course_info_id)
            except Exception:  # noqa: BLE001,S110
                pass

    try:
        p = runner.save_report(st, summary)
        info(f"本轮报告：{p}")
    except Exception as exc:  # noqa: BLE001
        warn(f"写报告失败：{exc}")

    if summary.stopped:
        return 3
    return 0 if not summary.failed else 3


def cmd_probe(args: argparse.Namespace) -> int:
    """单个课件试探：把平台的原始响应打出来，用于排查"""
    import json

    st = _load_settings(args)
    c = _client(st)
    courses = c.list_courses()
    if not courses:
        err("没读到课程")
        return 2
    idx = parse_spec(args.courses or "1", len(courses))
    if not idx:
        err("课程序号不对")
        return 2
    course = courses[idx[0]]
    ok(f"课程：{course.name}（{course.tag}）")
    info(f"courseId={course.course_id}  courseInfoId={course.course_info_id}  "
         f"classId={course.class_id}")

    raw = c.request(
        "zyk" if course.kind == "resource" else ("ai" if course.kind == "mooc" else "zjy2"),
        "GET",
        "teacher/courseContent/studyMoudleList" if course.kind == "resource"
        else ("course/courseDesign/getStudentDesignList" if course.kind == "mooc"
              else "spoc/courseDesign/study/record"),
        params={"courseInfoId": course.course_info_id, "courseId": course.course_id,
                "classId": course.class_id, "level": "1", "parentId": "0"},
    )
    say()
    say(json.dumps(raw, ensure_ascii=False, indent=2)[:3000])

    cells = c.cells(course)
    say()
    info(f"解析出 {len(cells)} 个课件" + ("（0 个说明树接口字段对不上，把上面原始响应发我）"
                                          if not cells else ""))
    for x in cells[:15]:
        say(f"    · {x.name}｜{x.file_type}｜{x.total_sec:g}s｜{x.speed:.0f}%｜id={x.cell_id}")
    return 0


def cmd_mooc(args: argparse.Namespace) -> int:
    """MOOC 学院：门户列课 + AI 域拉章节/课件/进度

    默认**只读**；`--brush` 才会上报（用户要求：程序写完再试）。
    """
    from . import mooc as M

    st = _load_settings(args)
    sso = (args.sso or st.sso_token or st.token or "").strip()
    if not sso:
        err("没有 sso 票：先 login --token <浏览器 localStorage 里的 token>")
        return 2
    c = M.MoocClient(sso)
    c.state_dir = st.state_dir
    if not c.login():
        err(c.last_error or "登录失败")
        return 2
    ok(f"登录有效：{c.user_name or '(未取到姓名)'}（门户票 + AI 域票都拿到了）")

    courses = c.my_courses()
    if not courses:
        warn("门户里没有 MOOC 课程（mooc/myCourse 与 mooc/myLearn 都是空的）")
        return 2
    rule("=")
    for i, x in enumerate(courses, 1):
        say(f"  {i:>2}. {x.label}" + (f"  —— {x.teacher}" if x.teacher else ""))
    rule("=")
    info(f"共 {len(courses)} 门 MOOC")

    if not args.course:
        info("展开某一门看课件：icve-multi.exe mooc --course 1")
        return 0

    pick = parse_spec(str(args.course), len(courses))
    if not pick:
        err("--course 序号不对")
        return 2
    course = courses[pick[0]]
    say()
    info(f"展开：{course.label}")
    cells = c.cells(course)
    done = c.done_ids(course)
    for cell in cells:
        cell.done = cell.node_id in done
    info(f"  共 {len(cells)} 个课件，平台记已完成 {len(done)} 个")
    say()
    for cell in cells[:40]:
        mark = "[OK]" if cell.done else "    "
        extra = f"{cell.video_time:g}s" if cell.video_time else cell.file_type
        say(f"    {mark} {cell.label}  ({extra})")
    if len(cells) > 40:
        say(f"    …… 还有 {len(cells) - 40} 个")

    rows = c.study_rows(course)
    info(f"  学习明细接口返回 {len(rows)} 行")

    if not args.brush:
        say()
        ok("只读完成：没有发出任何上报请求（要真刷加 --brush）")
        return 0

    # ---- 真刷：按模式决定"像不像人"
    from . import stealth
    from .console import (
        clear_status, dashboard, flash, progress_count, progress_reset, set_status,
    )

    mode = (args.mode or "normal").lower()
    # 平台单跳 studyDuration 上限就是 5 秒（实测发 30 只记 5），所以 beat 不能大于 5。
    # 三档模式真正的差别只剩「跳间隔」和「并发」——不是每跳报多少。
    beat = float(args.beat or st.step)
    if beat > 5.0:
        warn(f"--beat {beat:g} 超过平台单跳上限 5 秒，会被截成 5（学习时长按跳数累加）")
        beat = 5.0
    beat = max(1.0, beat)
    pace = {"human": 2.6, "normal": float(st.delay), "fast": 0.0}.get(mode, float(st.delay))
    work = max(1, min(int(args.workers or (st.jobs if st.jobs else 4)), 8))

    # 先把每个课件平台已记的学习时长读出来
    credited: dict[str, float] = {}
    for row in c.study_rows(course):
        sid = str(row.get("sourceId") or "")
        try:
            credited[sid] = float(row.get("studyDurations") or 0)
        except (TypeError, ValueError):
            credited[sid] = 0.0

    def target_of(cell) -> float:
        real = float(cell.video_time or 0)
        if args.seconds:
            return float(args.seconds)
        if real > 0:
            return real
        if cell.is_image:
            return 1.0
        return st.doc_seconds

    def short_of(cell) -> float:
        """还差多少秒没记上（>0 就要补）"""
        return max(0.0, target_of(cell) - credited.get(cell.node_id, 0.0))

    todo = []
    for x in cells:
        if args.skip_done and x.done:
            continue
        if args.force or (not x.done) or short_of(x) > 1.0:
            todo.append(x)
    if args.cells:
        todo = todo[: max(1, int(args.cells))]
    if not todo:
        ok("全部课件都已完成，没有要刷的")
        return 0

    plan_all: list[tuple[object, float, float]] = []   # (cell, target_total, remaining)
    for cell in todo:
        target = target_of(cell)
        have = credited.get(cell.node_id, 0.0)
        remaining = max(0.0, target - have)
        if remaining <= 1.0 and not args.force:
            progress_count("skip", 0.0)
            continue
        if remaining <= 1.0:
            remaining = target          # --force 且已满：整段重来（平台只加不减，会超）
        plan_all.append((cell, target, remaining))

    if not plan_all:
        ok("没有需要补的课件")
        return 0

    def beat_count(cell, remaining: float) -> int:
        if cell.is_image:
            return 1
        return max(1, int(-(-remaining // beat)))

    total_beats = sum(beat_count(c, r) for c, _t2, r in plan_all)
    say()
    info(f"要刷 {len(plan_all)} 个课件，约 {total_beats} 次上报")
    info(f"模式 {mode}：每跳 {beat:g}s（平台上限），跳间隔 {pace:g}s，并发 {work}")
    if mode == "human":
        info("（human：每跳 5 秒 + 2.6 秒间隔 ≈ 2 倍速看课，最像人）")
    elif mode == "fast":
        info("（fast：每跳 5 秒、跳间不等待、4 线程并发——学习时长照样精确）")

    gov = stealth.Governor(work, adaptive=st.adaptive, base_delay=pace,
                           min_delay=min(0.05, pace) if pace else 0.0)
    stealth.set_current(gov)

    import queue as _q
    import threading as _th
    import time as _t

    queue_: "_q.Queue[tuple[object, float, float] | None]" = _q.Queue()
    for item in plan_all:
        queue_.put(item)
    lock = _th.Lock()
    stat = {"ok": 0, "fail": 0}
    failures: list[str] = []
    progress_reset(len(plan_all), jobs=work)

    def worker(no: int) -> None:
        name = f"W{no}"
        mc = c.fork()          # 每线程一份连接池，避免 keep-alive 并发串线
        while True:
            try:
                item = queue_.get_nowait()
            except _q.Empty:
                return
            cell, target, remaining = item
            set_status(name, label=cell.label[:18], state="run  ", pct=0)
            n = beat_count(cell, remaining)
            sent = 0.0
            ok_all = True
            for k in range(n):
                if cell.is_image:
                    pos, dur = 1.0, 1.0
                else:
                    # actualNum 要严格增大平台才会推进「进度」；
                    # 学习时长则按 studyDuration 每跳 +5 累加（单跳上限 5 秒）
                    pos = min(target, credited.get(cell.node_id, 0.0) + sent + beat)
                    dur = beat if k < n - 1 else max(0.01, min(beat, remaining - sent))
                def _send() -> bool:
                    try:
                        return bool(mc.submit(course, cell, pos, target, duration=dur))
                    except Exception as _exc:  # noqa: BLE001
                        mc.last_error = f"{type(_exc).__name__}: {str(_exc)[:60]}"
                        return False

                if not _send():
                    _t.sleep(1.0)
                    if not _send():
                        with lock:
                            stat["fail"] += 1
                            progress_count("fail", 0.0)
                            failures.append(f"{cell.label[:36]} — {mc.last_error}")
                        flash(f"{name} 失败：{cell.label[:24]}")
                        ok_all = False
                        break
                sent += dur
                set_status(name, pct=min(100.0, sent * 100.0 / max(remaining, 1)))
                if pace:
                    _t.sleep(pace * stealth.random.uniform(0.8, 1.25))
            clear_status(name)
            if ok_all:
                with lock:
                    stat["ok"] += 1
                    progress_count("ok", 0.0)
                gov.note_ok()
                flash(f"完成 {cell.label[:30]}")
        try:
            mc.close()
        except Exception:  # noqa: BLE001,S110
            pass

    threads = [_th.Thread(target=worker, args=(i + 1,), daemon=True) for i in range(work)]
    with dashboard(st.dashboard):
        for th_ in threads:
            th_.start()
        for th_ in threads:
            th_.join()
    stealth.set_current(None)
    done_ok = stat["ok"]
    todo = [x[0] for x in plan_all]

    say()
    ok(f"本轮：成功 {done_ok}/{len(todo)}")
    if failures:
        for line in failures[:10]:
            warn(f"失败：{line}")
        if len(failures) > 10:
            warn(f"…… 共 {len(failures)} 个失败，其余见 state/last-run.json")

    # 回读：学习记录里记的秒数 vs 视频真实时长
    rows_after = {str(r.get("sourceId")): r for r in c.study_rows(course)}
    mismatch = 0
    checked = 0
    say()
    info("对账（学习记录 vs 视频时长）：")
    targets = {x[0].node_id: x[1] for x in plan_all}
    for cell in todo[:20]:
        row = rows_after.get(cell.node_id) or {}
        try:
            rec = float(row.get("studyDurations") or 0)
        except (TypeError, ValueError):
            rec = 0.0
        real = float(cell.video_time or targets.get(cell.node_id) or 0)
        if real <= 0:
            continue
        checked += 1
        flag = "一致" if abs(rec - real) <= max(2.0, real * 0.02) else "不一致"
        if flag == "不一致":
            mismatch += 1
        mark = "[OK]" if flag == "一致" else "[!!]"
        say(f"    {mark} {cell.label[:34]:<34} 记录 {rec:6.0f}s / 视频 {real:6.0f}s  {flag}")
    if len(todo) > 20:
        say(f"    …… 只看了前 20 个（共 {len(todo)}）")
    done_after = c.done_ids(course)
    info(f"  平台记已完成 {len(done_after)} 个（刷之前 {len(done)} 个）")
    if checked and mismatch:
        warn(f"{mismatch}/{checked} 个对不上——多半是之前用 --seconds 刷过，加 --force 重刷即可")
    return 0 if done_ok == len(todo) else 3


def cmd_doctor(args: argparse.Namespace) -> int:
    st = _load_settings(args)
    rule("=")
    say("  icve-multi 体检")
    rule("=")
    say(f"  Python     : {sys.version.split()[0]}")
    ci = _console_info()
    say(f"  控制台代码页: {ci['console_cp'] or '未知'}｜输出流编码: {ci['stream']}"
        f"｜终端: {'是' if ci['isatty'] else '否（重定向）'}"
        + (f"｜强制: {ci['override']}" if ci["override"] else ""))
    say(f"  编码自检   : 中文 ｜ ¥ ｜ ─ ｜ ✓" + "  ← 这行不乱码就说明编码对上了")
    say(f"  项目目录   : {st.project_dir}")
    say(f"  配置       : {st.config_path} {'（存在）' if st.config_path.exists() else '（缺失，用默认值）'}")
    say(f"  pycryptodome: {'OK' if crypto.available() else '缺失（SPOC 心跳要用）'}")
    try:
        import httpx

        say(f"  httpx      : {httpx.__version__}")
    except Exception:  # noqa: BLE001
        say("  httpx      : 缺失")
    for name, base in ENDPOINTS.items():
        try:
            import httpx

            r = httpx.get(base + "/", timeout=8.0)
            say(f"  {name:<10} : 可达（HTTP {r.status_code}）")
        except Exception as exc:  # noqa: BLE001
            say(f"  {name:<10} : 不可达（{type(exc).__name__}）")
    rule("=")
    return 0


def cmd_selftest(args: argparse.Namespace) -> int:
    """离线自检：不联网，跑 tools/check_core.py"""
    import runpy
    import subprocess

    script = paths.tool_path("check_core.py")
    if not script.exists():
        err(f"找不到自检脚本：{script}")
        return 2
    if paths.frozen():
        # 打包后 sys.executable 就是自己，不能再拉起一次 CLI：直接在本进程里跑
        try:
            runpy.run_path(str(script), run_name="__main__")
            return 0
        except SystemExit as exc:
            return int(exc.code or 0)
    proc = subprocess.run([sys.executable, str(script)], cwd=str(_project_dir()))
    return proc.returncode


# ---------------------------------------------------------------- 参数


def build_parser() -> argparse.ArgumentParser:
    entry = "icve-multi.exe" if paths.frozen() else "icve-multi.bat"
    p = argparse.ArgumentParser(
        prog="icve-multi",
        description="智慧职教（ICVE）刷课工具：SPOC / MOOC / 资源库",
        epilog=f"例：{entry} run -c all -j 2",
    )
    p.add_argument("-C", "--config", default="", help="config.ini 路径")
    p.add_argument("-j", "--jobs", type=int, default=None, help="并发路数")
    p.add_argument("-l", "--limit", type=int, default=None, help="本轮时间上限（分钟）")
    p.add_argument("--force", action="store_true", help="已完成的课件也重刷")
    p.add_argument("-t", "--type", default=None,
                   choices=["all", "spoc", "mooc", "resource"], help="只刷某类课程")
    p.add_argument("-v", "--verbose", action="store_true")

    sub = p.add_subparsers(dest="cmd", metavar="<命令>")

    sp = sub.add_parser("login", help="保存登录态")
    sp.add_argument("--token", default="", help="bearer token（JWT）")
    sp.add_argument("--sso", default="", help="sso 票（可选）")
    sp.set_defaults(func=cmd_login)

    sp = sub.add_parser("list", help="列课程")
    sp.set_defaults(func=cmd_list)

    sp = sub.add_parser("run", help="开刷")
    sp.add_argument("-c", "--courses", default="", help="课程序号：1 / 1,3 / 2-4 / all")
    sp.add_argument("--dry-run", action="store_true", help="只列任务，不真刷")
    sp.set_defaults(func=cmd_run)

    sp = sub.add_parser("status", help="登录态 + 上次结果")
    sp.set_defaults(func=cmd_status)

    sp = sub.add_parser("probe", help="单课程试探，打印平台原始响应")
    sp.add_argument("-c", "--courses", default="1", help="课程序号")
    sp.add_argument("--cell", default="", help="（预留）")
    sp.set_defaults(func=cmd_probe)

    sp = sub.add_parser("mooc", help="MOOC 学院：列课 / 展开课件（默认只读）")
    sp.add_argument("--sso", default="", help="sso 票（默认用 session.json 里的）")
    sp.add_argument("--course", default="", help="课程序号：1 / 1,3")
    sp.add_argument("--brush", action="store_true", help="真的上报（默认关）")
    sp.add_argument("--cells", type=int, default=0, help="只刷前 N 个课件（试水用）")
    sp.add_argument("--seconds", type=float, default=0,
                    help="强制申报多少秒（试水用；会和学习记录不符，正常别给）")
    sp.add_argument("--force", action="store_true", help="已完成的也重刷（平台只加不减，慎用）")
    sp.add_argument("--skip-done", action="store_true",
                    help="跳过平台已判完成的（默认会补齐时长不足的）")
    sp.add_argument("--mode", default="normal", choices=["human", "normal", "fast"],
                    help="human=像人但慢 normal=折中 fast=整段一跳(最快最显眼)")
    sp.add_argument("--beat", type=float, default=0, help="每跳申报多少秒（默认 step=5）")
    sp.add_argument("--workers", type=int, default=0, help="并发路数（默认 4）")
    sp.set_defaults(func=cmd_mooc)

    sp = sub.add_parser("doctor", help="环境体检")
    sp.set_defaults(func=cmd_doctor)

    sp = sub.add_parser("selftest", help="离线自检")
    sp.set_defaults(func=cmd_selftest)

    sp = sub.add_parser("menu", help="进交互菜单（双击 exe 时自动进）")
    sp.set_defaults(func=lambda a: _menu())

    return p


def _menu() -> int:
    """双击 exe（没有参数）时的交互菜单

    这样**一个 icve-multi.exe 就够用**，不用再配启动器：双击出菜单，
    带参数还是走命令行。
    """
    while True:
        say("=" * 66)
        say("   智慧职教（ICVE）刷课工具  ·  SPOC / MOOC / 资源库")
        say("=" * 66)
        say("   1. 保存登录态（贴 token）")
        say("   2. 看有哪些课")
        say("   3. 开刷（全部课程）")
        say("   4. 只演练不真刷")
        say("   5. 看登录态 / 上次结果")
        say("   6. 环境体检")
        say("   7. 离线自检")
        say("   0. 退出")
        say("=" * 66)
        say("   直接回车 = 5（只看状态，不会误开刷）")
        say("")
        try:
            choice = input("  选一个（0-7）：").strip() or "5"
        except (EOFError, KeyboardInterrupt):
            say()
            return 0

        args = argparse.Namespace(config="", jobs=None, limit=None, force=False,
                                  verbose=False, type=None, cmd="", func=None)
        try:
            if choice == "0":
                return 0
            if choice == "1":
                say("")
                say("  浏览器登录 https://www.icve.com.cn 后：F12 → Console，敲")
                say("      localStorage.getItem('token')")
                say("  把引号里那一整串（JWT，两个点）粘到这里：")
                try:
                    token = input("\n  token> ").strip()
                except (EOFError, KeyboardInterrupt):
                    say()
                    return 0
                args.token, args.sso = token, ""
                code = cmd_login(args)
            elif choice == "2":
                code = cmd_list(args)
            elif choice == "3":
                try:
                    spec = input("\n  课程序号（留空=全部，可写 1,3 或 2-4）：").strip()
                except (EOFError, KeyboardInterrupt):
                    say()
                    return 0
                args.courses, args.dry_run = spec or "all", False
                code = cmd_run(args)
            elif choice == "4":
                args.courses, args.dry_run = "all", True
                code = cmd_run(args)
            elif choice == "5":
                code = cmd_status(args)
            elif choice == "6":
                code = cmd_doctor(args)
            elif choice == "7":
                code = cmd_selftest(args)
            else:
                warn(f"看不懂这个选项：{choice}")
                code = 1
        except SystemExit as exc:
            code = int(exc.code or 0)
        except KeyboardInterrupt:
            say()
            return 130
        say("")
        try:
            input("  按回车回到菜单…")
        except (EOFError, KeyboardInterrupt):
            return 0
        say("")
        if code not in (0, 2, 3):
            return code


def main(argv: list[str] | None = None) -> int:
    _fix_console_encoding()
    raw = list(sys.argv[1:] if argv is None else argv)
    # 双击（没有参数）直接进菜单：一个 exe 就能用，不用配启动器
    if not raw and sys.stdin is not None and sys.stdin.isatty():
        return _menu()
    parser = build_parser()
    args = parser.parse_args(raw)
    if not getattr(args, "func", None):
        parser.print_help()
        return 1
    try:
        return int(args.func(args) or 0)
    except SystemExit as exc:
        return int(exc.code or 0)
    except KeyboardInterrupt:
        say()
        info("已中断")
        return 130


if __name__ == "__main__":
    raise SystemExit(main())
