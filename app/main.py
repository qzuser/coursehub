"""程序入口"""

from __future__ import annotations

import sys
import traceback


def _install_crash_log() -> None:
    """windowed 模式（打包成 exe 后没有控制台）崩溃时什么都看不到

    这里把未捕获异常写进 logs/crash.log，用户至少能把这个文件发过来。
    """
    from .backend.config import LOG_DIR

    crash = LOG_DIR / "crash.log"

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
    from .backend.config import ensure_config

    ensure_config()          # 首次启动落一份 config.ini 到 exe 旁边
    _install_crash_log()

    from .ui.main_window import MainWindow

    app = MainWindow()

    def tk_hook(exc_type, exc_value, exc_tb):  # noqa: ANN001
        """tkinter 回调里的异常默认只 print 到 stderr，windowed 下就吞了"""
        try:
            from .backend.config import LOG_DIR

            with (LOG_DIR / "crash.log").open("a", encoding="utf-8") as fh:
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
