"""PyInstaller 入口：icve-multi.exe = 解释器 + app + tools"""

from __future__ import annotations

import multiprocessing
import sys


def main() -> int:
    from app.__main__ import main as cli

    return cli(sys.argv[1:])


if __name__ == "__main__":
    multiprocessing.freeze_support()
    raise SystemExit(main())
