"""界面上的几个工具动作：点验证码 / 体检 / 探测上报 / 做作业

都是把原命令行子命令里那段逻辑抽出来，包一层给 UI 用。
"""

from __future__ import annotations

from typing import Any, Callable

LogFn = Callable[[str, str], None]


def _settings():
    from .config import load_settings

    return load_settings()


def _zhs_config(settings: Any):
    from .platforms.zhs.session_factory import build_zhs_config

    return build_zhs_config(settings)


def _zhs_courses(sess: Any) -> list[Any]:
    from .platforms.zhs.courses import list_courses

    return [e for e in list_courses(sess) if getattr(e, "kind", "") == "zhidao"]


# ---------------------------------------------------------------- 验证码


def solve_captcha(log: LogFn, course_index: int = 0, tries: int = 6) -> bool:
    """自动点掉图形验证码。course_index=0 表示所有知到课挨个点"""
    from .config import state_dir
    from .platforms.zhs.captcha import available, solve

    ok, why = available()
    if not ok:
        log("warn", f"点验证码不可用：{why}")
        return False

    targets: list[str] = [""]
    if course_index <= 0:
        try:
            from .platforms.zhs.session_factory import load_cookies, new_session

            st = _settings()
            cookies = load_cookies(st.cookies_path)
            if cookies:
                sess = new_session(st, cookies)
                targets = [e.rac_id for e in _zhs_courses(sess) if e.rac_id] or [""]
        except Exception as exc:  # noqa: BLE001
            log("warn", f"列课程失败，只点默认那门：{type(exc).__name__}")
    else:
        try:
            from .platforms.zhs.session_factory import load_cookies, new_session

            st = _settings()
            cookies = load_cookies(st.cookies_path)
            sess = new_session(st, cookies)
            entries = _zhs_courses(sess)
            targets = [entries[course_index - 1].rac_id]
        except Exception:  # noqa: BLE001
            targets = [""]

    all_ok = True
    for idx, rac in enumerate(targets, 1):
        log("info", f"[{idx}/{len(targets)}] 正在点验证码…")
        try:
            okc, out = solve(tries=tries, rac_id=rac, state_dir=str(state_dir()))
        except Exception as exc:  # noqa: BLE001
            log("err", f"点验证码出错：{type(exc).__name__}: {exc}")
            all_ok = False
            continue
        for line in str(out).splitlines()[-6:]:
            if line.strip():
                log("ok" if okc else "dim", "  " + line.strip())
        log("ok" if okc else "warn", f"[{idx}/{len(targets)}] " + ("通过" if okc else "没通过"))
        all_ok = all_ok and okc
    return all_ok


# ---------------------------------------------------------------- 探测


def probe(log: LogFn, course_index: int = 1, seconds: int = 45) -> str:
    """试播一小段，判断当前是不是被 -12 拦着

    返回 ok / captcha / limit / error
    """
    from .platforms.zhs.courses import collect_video_tasks
    from .platforms.zhs.runner import probe as _probe
    from .platforms.zhs.session_factory import load_cookies, new_session

    st = _settings()
    cookies = load_cookies(st.cookies_path)
    if not cookies:
        log("warn", "智慧树还没登录")
        return "error"

    sess = new_session(st, cookies)
    entries = _zhs_courses(sess)
    if not entries:
        log("warn", "没有知到课程")
        return "error"
    idx = max(1, min(course_index, len(entries)))
    entry = entries[idx - 1]

    from zhs.zhidao.course import ZhidaoCourseManager

    log("info", f"展开 {entry.label} …")
    ctx = ZhidaoCourseManager(sess).get_context(entry.rac_id)
    tasks = collect_video_tasks(entry, sess, ctx)
    if not tasks:
        log("warn", "这门课没有视频")
        return "error"
    pend = [t for t in tasks if not t.done] or tasks
    video = pend[0]

    log("info", f"试播 {video.name[:20]}（{seconds} 秒）…")
    result = _probe(st, cookies, entry.rac_id, video.video_id, seconds=seconds)
    tip = {
        "ok": ("ok", "能正常上报（-12 已解除）"),
        "captcha": ("warn", "仍然要求图形验证码"),
        "limit": ("warn", "撞到学习时长上限"),
        "error": ("err", "其它异常"),
    }.get(result, ("dim", result))
    log(tip[0], tip[1])
    return result


# ---------------------------------------------------------------- 体检


def doctor(log: LogFn) -> None:
    """依赖 / 配置文件 / 两个平台登录态"""
    import sys

    from .config import ROOT, config_path, log_dir, state_dir
    from .service import SERVICES, NotLoggedIn

    log("info", f"Python      : {sys.version.split()[0]}")
    log("info", f"项目根      : {ROOT}")
    log("info", f"配置文件    : {config_path()}  " + ("（存在）" if config_path().exists() else "（缺失）"))
    log("info", f"state       : {state_dir()}")
    log("info", f"logs        : {log_dir()}")

    for mod in ("httpx", "pydantic", "loguru", "zhs", "Crypto"):
        try:
            m = __import__(mod)
            ver = getattr(m, "__version__", "?")
            log("ok", f"{mod:<10} {ver}")
        except Exception as exc:  # noqa: BLE001
            log("err", f"{mod:<10} 导入失败：{type(exc).__name__}")

    for _key, svc_cls in SERVICES.items():
        svc = svc_cls()
        try:
            logged = svc.logged_in()
            log("ok" if logged else "warn",
                f"{svc.label:<10} " + ("已登录" if logged else "未登录"))
        except NotLoggedIn as exc:
            log("warn", f"{svc.label:<10} {exc}")
        except Exception as exc:  # noqa: BLE001
            log("err", f"{svc.label:<10} 检查失败：{type(exc).__name__}: {exc}")

    try:

        bank = _bank_status()
        log("ok" if bank else "warn", "题库        " + ("已配置" if bank else "没配 token"))
    except Exception:  # noqa: BLE001,S110
        pass


def _bank_status() -> bool:

    st = _settings()
    return bool(getattr(st, "qb_enabled", False) and getattr(st, "qb_token", ""))


# ---------------------------------------------------------------- 作业进度


def homework_status(log: LogFn, course_index: int = 0) -> list[dict]:
    """扫一遍作业，把每份的状态和得分列出来（只读，不改任何东西）

    状态码是平台给的：1=未提交  4=已提交（还能重做）  5=已重置（可重做）
    未提交时 score 是 None。
    """
    from .platforms.zhs.session_factory import load_cookies, new_session

    st = _settings()
    cookies = load_cookies(st.cookies_path)
    if not cookies:
        log("warn", "智慧树还没登录 —— 到「设置」页扫码后再看")
        return []

    sess = new_session(st, cookies)
    entries = _zhs_courses(sess)
    if not entries:
        log("warn", "没有知到课程")
        return []
    if course_index > 0:
        entries = [entries[min(course_index, len(entries)) - 1]]

    from zhs.zhidao.homework.scanner import HomeworkScanner

    cfg = _zhs_config(st)
    out: list[dict] = []
    for entry in entries:
        log("info", f"扫描 {entry.label} 的作业…")
        try:
            scanner = HomeworkScanner(sess, cfg)      # 构造里会做作业域 SSO
            items = scanner.scan_homework(str(entry.recruit_id),
                                          int(entry.course_id or 0))
        except Exception as exc:  # noqa: BLE001
            log("err", f"  {entry.label}：扫描失败 {type(exc).__name__}: {str(exc)[:110]}")
            continue

        if not items:
            log("dim", "  没有作业")
            continue

        done = sum(1 for i in items if getattr(i, "state", 1) in (4, 5))
        log("ok", f"  {entry.label}：{len(items)} 份，已做过 {done} 份")
        for it in items:
            state = getattr(it, "state", 1)
            score = getattr(it, "score", None)
            label = {1: "未提交", 4: "已提交", 5: "已重置"}.get(state, f"state={state}")
            total = getattr(it, "total_score", "?")
            name = getattr(it, "exam_name", "?")
            score_txt = f"{score}/{total}" if score not in (None, "") else f"—/{total}"
            lvl = "ok" if state in (4, 5) and score else ("warn" if state != 1 else "dim")
            log(lvl, f"    [{label:<4}] {score_txt:>9}  {name[:34]}")
            out.append({"course": entry.label, "name": name, "state": state,
                        "score": score, "total": total})
    return out


# ---------------------------------------------------------------- 作业


def homework(log: LogFn, course_index: int = 0) -> None:
    """做章节作业（题库优先，require_all 时不全命中就不提交）"""
    from .platforms.zhs.session_factory import load_cookies, new_session
    from .platforms.zhs.runner import _run_homework

    st = _settings()
    cookies = load_cookies(st.cookies_path)
    if not cookies:
        log("warn", "智慧树还没登录")
        return
    sess = new_session(st, cookies)
    entries = _zhs_courses(sess)
    if not entries:
        log("warn", "没有知到课程")
        return
    if course_index > 0:
        entries = [entries[min(course_index, len(entries)) - 1]]

    try:
        sess.exam_sso_login()
        log("ok", "作业域 CAS 认证通过")
    except Exception as exc:  # noqa: BLE001
        log("err", f"作业域认证失败：{type(exc).__name__}: {str(exc)[:100]}")
        log("info", "需要重新扫码登录")
        return

    _run_homework(st, sess, entries)
