"""程序入口"""

from __future__ import annotations

import sys
import traceback


def _install_crash_log() -> None:
    """windowed 模式（打包成 exe 后没有控制台）崩溃时什么都看不到

    这里把未捕获异常写进 logs/crash.log，用户至少能把这个文件发过来。
    """
    from .backend.config import global_log_dir

    crash = global_log_dir() / "crash.log"

    def hook(exc_type, exc_value, exc_tb):  # noqa: ANN001
        try:
            with crash.open("a", encoding="utf-8") as fh:
                fh.write("=" * 60 + "\n")
                traceback.print_exception(exc_type, exc_value, exc_tb, file=fh)
            sys.__excepthook__(exc_type, exc_value, exc_tb)
        except Exception:  # noqa: BLE001,S110
            pass

    sys.excepthook = hook


def main() -> int:
    from .backend.profiles import current, migrate_legacy

    moved = migrate_legacy()      # 老的单账号数据搬进 profiles/
    if moved:
        print(f"[CourseHub] 已把原来的配置和登录态迁到档案「{moved}」")

    from .backend.config import ensure_config

    current()                     # 保证至少有一个档案
    ensure_config()               # 当前档案没有 config.ini 就落一份
    _install_crash_log()

    from .ui.main_window import MainWindow

    app = MainWindow()

    def tk_hook(exc_type, exc_value, exc_tb):  # noqa: ANN001
        """tkinter 回调里的异常默认只 print 到 stderr，windowed 下就吞了"""
        try:
            from .backend.config import global_log_dir

            with (global_log_dir() / "crash.log").open("a", encoding="utf-8") as fh:
                fh.write("--- tkinter callback ---\n")
                traceback.print_exception(exc_type, exc_value, exc_tb, file=fh)
        except Exception:  # noqa: BLE001,S110
            pass
        try:
            app.log("err", f"界面回调出错：{exc_type.__name__}: {exc_value}")
        except Exception:  # noqa: BLE001,S110
            pass

    app.report_callback_exception = tk_hook
    app.mainloop()
    return 0


if __name__ == "__main__":
    sys.exit(main())
