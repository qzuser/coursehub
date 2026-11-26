"""界面与配置的离线自检（不开 mainloop，跑完自己退出）

    python tools\\check_ui.py
"""

from __future__ import annotations

import sys
import traceback
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT))

FAILS: list[str] = []
OKS = 0


def check(cond: object, label: str) -> None:
    global OKS
    if cond:
        OKS += 1
        print(f"  [OK] {label}")
    else:
        FAILS.append(label)
        print(f"  [!!] {label}")


def _pump(app, seconds: float) -> None:
    """跑事件循环等后台线程回来（tkinter 里必须让主线程转起来）"""
    import time as _t

    end = _t.time() + seconds
    while _t.time() < end:
        try:
            app.update()
        except Exception:  # noqa: BLE001
            break
        if not app._pages.get("courses")._busy:
            for _ in range(6):        # 再多转几圈，让 after(0, ...) 落地
                app.update()
                _t.sleep(0.03)
            return
        _t.sleep(0.05)


def _pump_tools(app, page, seconds: float) -> None:
    """等工具页那个后台动作跑完"""
    import time as _t

    end = _t.time() + seconds
    while _t.time() < end:
        try:
            app.update()
        except Exception:  # noqa: BLE001
            break
        if not page._running:
            for _ in range(8):
                app.update()
                _t.sleep(0.03)
            return
        _t.sleep(0.05)


def main() -> int:

    print("=" * 62)
    print("  CourseHub 界面自检")
    print("=" * 62)

    # ---------- 1. 主题 ----------
    print("\n1) 主题")
    from app.ui import theme as T

    check(T.c("bg").startswith("#") and len(T.c("bg")) == 7,
          f"背景色合法（{T.c('bg')}）")
    check(T.c("accent") != T.c("bg"), "强调色与背景不同")
    check(len(T.LIGHT) > 10 and len(T.DARK) > 10, "明暗两套调色板都在")
    check(T.FONT_UI[0] and T.FONT_UI[1] >= 9, f"字体合法（{T.FONT_UI[0]} {T.FONT_UI[1]}）")

    # ---------- 2. 窗口 ----------
    print("\n2) 主窗口")
    from app.ui.main_window import PAGES, MainWindow

    app = MainWindow()
    app.withdraw()          # 不真显示，避免弹窗打扰

    check(len(PAGES) == 6, f"导航 6 项（{len(PAGES)}）")
    check(set(app._pages) == {"overview", "courses", "homework", "tools", "settings", "logs"},
          "六个页面都建好了")
    for key in ("overview", "courses", "homework", "tools", "settings", "logs"):
        page = app._pages[key]
        check(page.__class__.__name__.endswith("Page"), f"{key} 页是 Page 子类")
        check(bool(page.title), f"{key} 页有标题（{page.title}）")

    # ---------- 3. 页面切换 ----------
    print("\n3) 页面切换")
    for key in ("courses", "homework", "tools", "settings", "logs", "overview"):
        app.show(key)
        check(app._current == key, f"切到 {key}")
        check(app.page_title.cget("text") == app._pages[key].title,
              f"顶部标题跟着变（{app.page_title.cget('text')}）")
        check(app._pages[key].winfo_manager() == "pack", f"{key} 页已显示")

    # ---------- 4. 日志总线 ----------
    print("\n4) 日志")
    app.log("ok", "自检写入的一行")
    app.log("warn", "警告行")
    app.log("err", "错误行")
    text = app._pages["logs"].view.text
    content = text.get("1.0", "end")
    check("自检写入的一行" in content, "info/ok 能写进日志面板")
    check("警告行" in content and "错误行" in content, "warn/err 也能写")

    # ---------- 5. 配置读写 ----------
    print("\n5) 配置")
    from app.backend.config import config_path, load_settings, save_settings

    check(config_path().exists(), f"config.ini 存在（{config_path().name}）")
    st = load_settings()
    check(hasattr(st, "speed") and hasattr(st, "jobs"), "读到 speed / jobs")
    check(0.1 <= float(st.speed) <= 100.0, f"倍速在合法范围（{st.speed}）")
    check(1 <= int(st.jobs) <= 32, f"线程在合法范围（{st.jobs}）")

    old_speed = st.speed
    st.speed = 3.5
    st.normalize()
    save_settings(st)
    st2 = load_settings()
    check(abs(float(st2.speed) - 3.5) < 0.01, f"改写后能读回（{st2.speed}）")
    st.speed = old_speed
    save_settings(st)
    check(abs(float(load_settings().speed) - old_speed) < 0.01, "改回原值")

    # ---------- 6. 课程页（真实 service，未登录分支）----------
    print("\n6) 课程页 · 未登录分支")
    cp = app._pages["courses"]
    app.show("courses")
    cp.refresh()
    _pump(app, 12.0)
    check(not cp._busy, "刷新线程跑完了")
    rows = cp.tree.get_children()
    check(len(rows) >= 1, f"未登录时也有提示行（{len(rows)}）")
    texts = [cp.tree.set(i, "status") for i in rows]
    check(all(isinstance(s, str) and s for s in texts),
          f"提示行都有内容（登录了就显示待统计，没登录就显示未登录）（{texts[:2]}）")

    # ---------- 7. 课程页（mock service，勾选逻辑）----------
    print("\n7) 课程页 · 勾选（假数据）")
    from app.backend import service as SVC

    real_make = SVC.make

    class FakeSvc(SVC.PlatformService):
        key = "zhs"
        label = "假平台"

        def logged_in(self) -> bool:
            return True

        def courses(self, deep: bool = False) -> list:
            return [
                SVC.CourseRow("zhs", "1", "[知到] 测试课一", 32, 32, "已完成"),
                SVC.CourseRow("zhs", "2", "[知到] 测试课二", 19, 5, "待刷 14"),
                SVC.CourseRow("hike", "3", "[Hike] 测试课三", 12, 0, "待刷 12"),
            ]

    def fake_make(platform, log=None):
        if platform == "zhs":
            return FakeSvc(log)
        raise SVC.NotLoggedIn("另一个平台未登录")

    SVC.make = fake_make
    try:
        cp.refresh()
        _pump(app, 12.0)
        rows = cp.tree.get_children()
        pickable = [i for i in rows if i in cp._rows]
        check(len(pickable) == 3, f"mock 三行都进了 _rows（{len(pickable)}）")
        check(cp.tree.set(pickable[0], "progress") == "32 / 32", "进度列格式对")
        check(cp.tree.set(pickable[1], "status") == "待刷 14", "状态列回显")

        cp._check_all(True)
        check(len(cp._checked) == 3, f"全选只勾可刷行（{len(cp._checked)}）")
        cp._toggle(pickable[0])
        check(pickable[0] not in cp._checked, "单行取消")
        check(cp.tree.set(pickable[0], "pick") == "☐", "勾选标记变回 ☐")
        cp._check_all(False)
        check(not cp._checked, "全不选")
    finally:
        SVC.make = real_make

    # ---------- 8. 设置页 ----------
        # ---------- 9. 设置页账号行 ----------
    print("\n9) 设置页 · 账号")
    sp = app._pages["settings"]
    check(hasattr(sp, "acc_zhs") and hasattr(sp, "acc_icve")
          and hasattr(sp, "acc_chaoxing"), "三个账号行都建了（含学习通）")
    check(sp.acc_zhs.platform == "zhs" and sp.acc_icve.platform == "icve"
          and sp.acc_chaoxing.platform == "chaoxing", "平台标识对")

    # 智慧树：只验证扫码区的构件在，不真去连服务器（会留后台轮询线程）
    check(sp.acc_zhs.qr_label is not None, "智慧树有二维码占位控件")
    check(sp.acc_zhs.hint is not None, "智慧树有提示标签")
    check(hasattr(sp.acc_zhs, "_login_zhs"), "智慧树有扫码入口方法")

    # 智慧职教：点开后出现 token 输入框
    sp.acc_icve.open_login()
    has_entry = any(isinstance(w, object) and hasattr(w, "get")
                    for w in sp.acc_icve.panel.winfo_children()
                    if w.winfo_class() in ("TEntry",))
    check(has_entry, "token 输入框出现")

    # 学习通：账号密码输入框
    sp.acc_chaoxing.open_login()
    check(hasattr(sp.acc_chaoxing, "cx_user"), "学习通有手机号输入")
    check(hasattr(sp.acc_chaoxing, "cx_pwd"), "学习通有密码输入")

    # ---------- 10. 开刷通路 ----------
    print("\n10) 开刷通路")
    from app.backend import service as SVC2

    check(SVC2.ZhsService.brush is not SVC2.PlatformService.brush,
          "ZhsService.brush 已覆盖基类")
    check(SVC2.IcveService.brush is not SVC2.PlatformService.brush,
          "IcveService.brush 已覆盖基类")
    check("chaoxing" in SVC2.SERVICES, "学习通也注册进 SERVICES")
    if "chaoxing" in SVC2.SERVICES:
        CX = SVC2.SERVICES["chaoxing"]
        check(CX.brush is not SVC2.PlatformService.brush, "ChaoxingService.brush 已覆盖")
        check(CX.label == "学习通", f"标签对（{CX.label}）")
    check(hasattr(SVC2.ZhsService, "hook_console"), "有输出导流钩子")

    # hook 幂等（装两次不叠加）
    zs = SVC2.ZhsService(lambda lv, m: None)
    zs.hook_console()
    from app.backend.platforms.zhs import console as zc

    first = zc.info
    zs.hook_console()
    check(zc.info is first, "hook_console 幂等")

    # 用 FakeSvc 跑一遍 start()，验证进度回调与收尾
    class RunSvc(SVC2.PlatformService):
        key = "zhs"
        label = "假"

        def logged_in(self) -> bool:
            return True

        def courses(self, deep: bool = False) -> list:
            return [SVC2.CourseRow("zhs", "9", "[知到] 假课", 3, 0, "待刷 3")]

        def brush(self, rows, on_progress, stop) -> None:
            for i in range(1, 4):
                on_progress(f"视频{i}", i / 3 * 100, "ok")
            on_progress("完成", 100.0, "3/3")

    real2 = SVC2.make
    SVC2.make = lambda plat, log=None: RunSvc(log)
    try:
        cp.refresh()
        _pump(app, 10.0)
        cp._check_all(True)
        cp.start()
        _pump(app, 10.0)
        check(float(cp.row_task.bar["value"]) >= 99.0,
              f"进度条走到 100（{cp.row_task.bar['value']}）")
        logtext = app._pages["logs"].view.text.get("1.0", "end")
        check("开始刷" in logtext, "开刷有日志")
        check(str(cp.btn_run.cget("state")) != "disabled", "结束后按钮恢复可用")
    finally:
        SVC2.make = real2

    # ---------- 12. 工具页 ----------
    print("\n12) 工具页")
    tp = app._pages["tools"]
    app.show("tools")
    expect = {"captcha", "probe", "doctor", "homework", "hw_status"}
    check(set(tp.buttons) == expect,
          f"五个动作按钮都在（{sorted(tp.buttons)}）")
    check(str(tp.buttons["doctor"].cget("state")) != "disabled", "按钮初始可用")

    # 跑「环境体检」——不需要登录，安全
    tp.run_action("doctor")
    check(tp._running, "动作开始后标记为运行中")
    _pump_tools(app, tp, 25.0)
    check(not tp._running, "动作跑完了")
    body = tp.out.get("1.0", "end")
    check("Python" in body, "结果区打出了 Python 版本")
    check("智慧树" in body and "智慧职教" in body, "两个平台的登录态都检查了")
    check(str(tp.buttons["doctor"].cget("state")) != "disabled", "结束后按钮恢复")

    # ---------- 13. 多账号档案 ----------
    print("\n13) 多账号档案")
    from app.backend import profiles as PF

    cur0 = PF.current()
    check(bool(cur0.slug) and cur0.dir.exists(), f"当前档案存在（{cur0.label}）")
    check(PF.CURRENT_FILE.exists(), "current.txt 已落盘")

    lg = PF.has_login(cur0.slug)
    check(set(lg) == {"zhs", "icve", "chaoxing"}, f"登录态探测覆盖三平台（{lg}）")

    # 各平台路径要真的跟着档案走
    from app.backend.config import config_path, state_dir

    check(config_path().parent == cur0.dir, "config.ini 在当前档案目录里")
    check(state_dir() == cur0.state_dir, "state 在当前档案目录里")

    # 新建一个临时档案
    tmp_name = "__自检临时账号__"
    prof = PF.create(tmp_name, activate=True)
    try:
        check(PF.current().slug == prof.slug, f"新建后自动切过去（{prof.slug}）")
        check(config_path() == prof.config_path, "配置路径跟着变了")
        check(state_dir() == prof.state_dir, "state 路径跟着变了")
        check(config_path().exists(), "新档案自动生成了 config.ini")
        check(PF.rename(prof.slug, "改名后"), "能重命名")
        check(any(p.label == "改名后" for p in PF.list_profiles()), "改名生效")

        # 切回去
        PF.activate_profile(cur0.slug)
        check(PF.current().slug == cur0.slug, "能切回原档案")
        check(config_path() == cur0.config_path, "切回后配置路径也回来了")

        # 删掉临时档案
        check(PF.delete(prof.slug), "能删除非当前档案")
        check(PF.get(prof.slug) is None, "删完就没了")
    finally:
        PF.activate_profile(cur0.slug)
        if PF.get(prof.slug) is not None:
            PF.delete(prof.slug)

    check(not PF.delete(cur0.slug), "当前档案不允许删自己")

    # 切换器控件
    check(hasattr(app, "switcher"), "顶栏有档案切换器")
    app.switcher.refresh()
    check(app.switcher.name.cget("text") != "—", f"切换器显示了名字（{app.switcher.name.cget('text')}）")

    # ---------- 14. 分辨率自适应 ----------
    print("\n14) 分辨率自适应")
    check(hasattr(app, "_screen"), "按屏幕算过尺寸")
    if hasattr(app, "_screen"):
        sw, sh, uw, uh = app._screen
        gw, gh = app.winfo_width(), app.winfo_height()
        check(gw <= sw and gh <= sh, f"窗口不超屏幕（{gw}x{gh} <= {sw}x{sh}）")
        check(gw <= uw + 8 and gh <= uh + 8, f"也放得进可用区（{uw}x{uh}）")
        mw, mh = app.minsize()
        check(mw <= gw and mh <= gh, f"最小尺寸不超初始尺寸（{mw}x{mh}）")
        check(mh <= uh, f"最小高度塞得进可用区（{mh} <= {uh}）")

    # ScrollFrame：设置页内容比窗口高时必须能滚
    from app.ui.widgets import ScrollFrame

    def _find_scroll(w):
        for c in w.winfo_children():
            if isinstance(c, ScrollFrame):
                return c
            r = _find_scroll(c)
            if r is not None:
                return r
        return None

    app.show("settings")
    _pump(app, 3.0)
    sc = _find_scroll(app._pages["settings"])
    check(sc is not None, "设置页套了 ScrollFrame")
    if sc is not None:
        check(sc.inner.winfo_height() > 0, "内容高度测到了")
        sc.canvas.yview_moveto(1.0)
        _pump(app, 1.2)
        bottom = sc.canvas.yview()[1]
        check(bottom >= 0.99, f"能滚到最底（yview 底={bottom:.2f}）")
        sc.canvas.yview_moveto(0.0)
        _pump(app, 0.6)

    # 课程表列宽随窗口变
    cp2 = app._pages["courses"]
    app.show("courses")
    _pump(app, 2.5)
    w_before = int(cp2.tree.column("name", "width"))
    app.geometry(f"{max(880, app.winfo_width() - 240)}x{app.winfo_height()}")
    _pump(app, 2.5)
    w_after = int(cp2.tree.column("name", "width"))
    check(w_after <= w_before, f"窗口变窄后名字列跟着收（{w_before} → {w_after}）")
    app.geometry(f"{app._screen[2] if hasattr(app, '_screen') else 1280}x"""
                 f"{app._screen[3] if hasattr(app, '_screen') else 800}")
    _pump(app, 1.2)

    # ---------- 15. 智慧树二维码 ----------
    print("\n15) 智慧树二维码显示")
    acc = sp.acc_zhs
    check(hasattr(acc, "_login_zhs"), "有扫码入口")
    acc.open_login()                     # 真去要一张码（无害）
    img_id = ""
    for _ in range(40):                  # 最多等 20 秒
        app.update()
        import time as _t
        _t.sleep(0.5)
        try:
            img_id = acc.qr_label.cget("image")
        except Exception:  # noqa: BLE001
            img_id = ""
        if img_id:
            break
    check(bool(img_id), f"二维码画到 Label 上了（image={img_id or '空'}）")
    if img_id:
        w, h = acc.qr_label.winfo_width(), acc.qr_label.winfo_height()
        check(w >= 100 and h >= 100, f"尺寸合理（{w}x{h}）")
        check("扫一扫" in acc.hint.cget("text"), "给了扫码提示")
        check(getattr(acc, "_photo", None) is not None, "留了 PhotoImage 引用（防 GC）")

    # ---------- 16. 三平台作业 ----------
    print("\n16) 作业：三个平台都有入口")
    from app.backend import tools as TL

    for fn in ("_hw_zhs", "_hw_icve", "_hw_chaoxing", "homework_status"):
        check(hasattr(TL, fn), f"有 {fn}()")
    import inspect

    sig = inspect.signature(TL.homework_status)
    check("platform" in sig.parameters, "homework_status 支持按平台筛")
    check(sig.parameters["platform"].default == "", "默认扫全部三个")

    # 未登录的智慧树要给出明确提示而不是报错
    got = TL.homework_status(lambda lv, m: None, platform="zhs")
    check(isinstance(got, list), "未登录时返回列表（不炸）")

    # ---------- 17. 作业页 ----------
    print("\n17) 作业页")
    hp = app._pages["homework"]
    check(hasattr(hp, "row") and hasattr(hp, "cur"), "有进度条和进度文字")
    check(hasattr(hp, "btn_run") and hasattr(hp, "btn_stop"), "有开始/停止按钮")
    check(hasattr(hp, "tree") and hasattr(hp, "_rows"), "有作业表格")

    # 进度回调真的能推动进度条（用假数据，不提交任何东西）
    def _set_text(label, text):
        label.configure(text=text)

    def fake_progress(name, cur, tot, note=""):
        hp._ui(hp.row.set, min(100.0, cur / max(tot, 1) * 100.0))
        hp._ui(_set_text, hp.cur, f"{cur}/{tot}　{name[:30]}")
        hp._ui(_set_text, hp.note, note)

    fake_progress("第一章单元测试", 1, 4, "正在查题库…")
    _pump(app, 1.2)
    check("1/4" in hp.cur.cget("text"), f"进度文字更新了（{hp.cur.cget('text')}）")
    check("正在查题库" in hp.note.cget("text"), "备注也更新了")
    fake_progress("全部完成", 4, 4, "达标 1")
    _pump(app, 1.2)
    check("4/4" in hp.cur.cget("text"), "完成态显示 4/4")

    # 后端回调链路
    from app.backend import tools as TL2
    import inspect
    sig = inspect.signature(TL2.homework)
    check("on_progress" in sig.parameters, "tools.homework 支持 on_progress")
    from app.backend.platforms.zhs import runner as ZR
    sig2 = inspect.signature(ZR._run_homework)
    check("on_progress" in sig2.parameters, "runner._run_homework 支持 on_progress")

    # ---------- 18. 明暗主题 ----------
    print("\n18) 明暗主题（koliten 风格）")
    import app.ui.theme as TH

    check(hasattr(app, "theme_btn"), "顶部有主题切换按钮")
    check(hasattr(TH, "LIGHT") and hasattr(TH, "DARK"), "两套调色板")
    before = TH.is_dark()
    app.toggle_theme()
    _pump(app, 1.0)
    check(TH.is_dark() != before, f"切换生效（dark={TH.is_dark()}）")
    check(TH.c("bg").startswith("#"), "切换后取色仍正常")
    app.toggle_theme()          # 切回来
    _pump(app, 1.0)
    check(TH.is_dark() == before, "能切回原主题")

    # PageHeader 风格组件
    from app.ui.widgets import IconButton, PageHeader

    check(hasattr(PageHeader, "pill"), "有状态药丸组件")
    check(hasattr(app, "pill"), "顶部有状态药丸")

    print("\n11) 设置页值")
    sp = app._pages["settings"]
    sp.reload()
    check(sp.f_speed.get() != "", f"倍速框有值（{sp.f_speed.get()}）")
    check(sp.f_qb_url.get().startswith("http"), "题库地址回填")

    app.destroy()

    print("\n" + "=" * 62)
    if FAILS:
        print(f"[!!] {len(FAILS)} 项未通过：")
        for f in FAILS:
            print(f"     - {f}")
        return 1
    print(f"[OK] 界面自检全部通过（{OKS} 项）")
    return 0


if __name__ == "__main__":
    try:
        sys.exit(main())
    except Exception:  # noqa: BLE001
        traceback.print_exc()
        sys.exit(2)
