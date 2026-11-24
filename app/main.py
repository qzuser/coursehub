"""程序入口"""
from __future__ import annotations

import sys


def main() -> int:
    from .ui.main_window import MainWindow

    app = MainWindow()
    app.mainloop()
    return 0


if __name__ == "__main__":
    sys.exit(main())
