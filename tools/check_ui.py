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


def main() -> int:
    import tkinter as tk

    print("=" * 62)
    print("  mooc-hub 界面自检")
    print("=" * 62)

    # ---------- 1. 主题 ----------
    print("\n1) 主题")
    from app.ui import theme as T

    check(T.BG.startswith("#") and len(T.BG) == 7, f"背景色合法（{T.BG}）")
    check(T.ACCENT != T.BG, "强调色与背景不同")
    check(T.FONT_UI[0] and T.FONT_UI[1] >= 9, f"字体合法（{T.FONT_UI[0]} {T.FONT_UI[1]}）")

    # ---------- 2. 窗口 ----------
    print("\n2) 主窗口")
    from app.ui.main_window import PAGES, MainWindow

    app = MainWindow()
    app.withdraw()          # 不真显示，避免弹窗打扰

    check(len(PAGES) == 4, f"导航 4 项（{len(PAGES)}）")
    check(set(app._pages) == {"overview", "courses", "settings", "logs"},
          "四个页面都建好了")
    for key in ("overview", "courses", "settings", "logs"):
        page = app._pages[key]
        check(page.__class__.__name__.endswith("Page"), f"{key} 页是 Page 子类")
        check(bool(page.title), f"{key} 页有标题（{page.title}）")

    # ---------- 3. 页面切换 ----------
    print("\n3) 页面切换")
    for key in ("courses", "settings", "logs", "overview"):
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
    from app.backend.config import CONFIG_PATH, load_settings, save_settings

    check(CONFIG_PATH.exists(), f"config.ini 存在（{CONFIG_PATH.name}）")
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

    # ---------- 6. 课程页交互 ----------
    print("\n6) 课程页")
    cp = app._pages["courses"]
    app.show("courses")
    cp.refresh()
    rows = cp.tree.get_children()
    check(len(rows) > 0, f"刷新后有课程行（{len(rows)}）")
    cp._check_all(True)
    check(len(cp._checked) == len(rows), f"全选生效（{len(cp._checked)}）")
    cp._toggle(rows[0])
    check(rows[0] not in cp._checked, "单行取消勾选")
    cp._check_all(False)
    check(not cp._checked, "全不选清空")

    # ---------- 7. 设置页 ----------
    print("\n7) 设置页")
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
