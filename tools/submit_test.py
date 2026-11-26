"""真提交一份作业试试（题库全覆盖才交，不全覆盖的会跳过）

前台跑，进度打在屏幕上。
"""

import sys

from loguru import logger

sys.path.insert(0, ".")

logger.remove()
logger.add(sys.stdout, level="INFO", format="{message}")

from app.backend import tools as TL  # noqa: E402

print("=" * 60, flush=True)
print("智慧树作业提交测试（第 1 门课，require_all 门禁开着）", flush=True)
print("=" * 60, flush=True)


def log(level: str, msg: str) -> None:
    mark = {"info": "·", "ok": "✓", "warn": "!", "err": "X", "dim": " "}.get(level, "·")
    print(f"  {mark} {msg}", flush=True)


TL.homework(log, course_index=1)

print("=" * 60, flush=True)
print("结束。看 logs/ 或平台上的作业得分确认。", flush=True)
