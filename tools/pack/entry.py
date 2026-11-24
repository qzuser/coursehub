"""PyInstaller 入口：把 app 包拉起来

单独一个文件是因为 PyInstaller 需要一个脚本当入口，
而 app/__main__.py 是包内文件（打包后路径会变）。
"""

from __future__ import annotations

import sys
from pathlib import Path

# 源码运行时把项目根塞进 sys.path（打包后 PyInstaller 自己处理）
_HERE = Path(__file__).resolve()
if len(_HERE.parents) >= 3:
    sys.path.insert(0, str(_HERE.parents[2]))

from app.main import main  # noqa: E402

if __name__ == "__main__":
    raise SystemExit(main())
