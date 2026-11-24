"""学习通（超星）平台适配

源码来自 https://github.com/Samueli924/chaoxing （GPL-3.0），
这里只做「搬到 mooc-hub 里 + 包一层统一接口」，api/ 和 main.py 保持原样。

为什么搬源码而不是调用现成的 chaoxing.exe：
exe 是纯 CLI（`-l 课程ID列表` 手动指定），拿不到课程列表、也读不到实时进度；
搬源码才能用 Chaoxing.get_course_list() 和它自己的进度上报流程。
"""

from __future__ import annotations

__upstream__ = "https://github.com/Samueli924/chaoxing"
__license__ = "GPL-3.0"
