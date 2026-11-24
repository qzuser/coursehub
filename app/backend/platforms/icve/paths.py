"""运行时路径：源码跑用项目根目录，PyInstaller 打包后用 exe 旁边

打包后 `sys.frozen` 为 True：
- 配置 / 登录态 / 日志 落到 **exe 所在目录**（用户看得见、放得下）
- 打进包里的资源（tools/*.py）从 `sys._MEIPASS` 读
"""

from __future__ import annotations

import os
import sys
from pathlib import Path


def frozen() -> bool:
    return bool(getattr(sys, "frozen", False))


def bundle_dir() -> Path:
    """打包后 PyInstaller 解包目录；源码运行 = 项目根"""
    if frozen():
        return Path(getattr(sys, "_MEIPASS", Path(sys.executable).parent))
    return Path(__file__).resolve().parents[1]


def project_dir() -> Path:
    """配置文件、state、logs 的落点"""
    if frozen():
        return Path(sys.executable).resolve().parent
    return Path(__file__).resolve().parents[1]


def tool_path(name: str) -> Path:
    """tools 下的脚本：源码跑指向 tools/，打包后指向解包目录里的同名副本"""
    return bundle_dir() / "tools" / name


def default_config() -> Path:
    """找 config.ini：exe 旁边 → 项目根"""
    for base in (project_dir(), bundle_dir()):
        p = base / "config.ini"
        if p.exists():
            return p
    return project_dir() / "config.ini"
