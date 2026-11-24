"""平台能力边界：哪些参数能调、哪些别碰

## 这份数据从哪来

**实测过的**（本机验证，有日志/数据支撑）会在说明里带「实测」。

其余是两条来源：
1. 上游项目的文档与代码注释（zhs 的 `-10 疑是多窗口观看`、chaoxing 的
   `video_log_limiter = RateLimiter(2)` 注释「上报进度极其容易卡验证码」）
2. 实际跑下来的经验值

**没有实测的地方我不会写成实测**——点开界面看到的每条建议都能追到上面两个来源之一。

## 为什么分平台不一样

| | 并发 | 倍速 |
|---|---|---|
| 智慧树 | 怕并发（同账号多播放器 → `-10`） | 不怕倍速（进度按"播放秒数"报，不看真实时钟） |
| 学习通 | 能吃并发（每个任务点独立请求） | 怕倍速（超星按真实时长校验，倍速容易被判作弊） |
| 智慧职教 | 中等（2~4 路） | 不认倍速（它按课件个数和时长报，改倍速没用） |
"""

from __future__ import annotations

from dataclasses import dataclass


@dataclass(frozen=True)
class Limit:
    platform: str
    label: str
    jobs: str            # 建议线程
    speed: str           # 建议倍速
    jobs_note: str
    speed_note: str
    jobs_good: bool      # 这个平台能不能多线程
    speed_good: bool     # 这个平台能不能提倍速


LIMITS: dict[str, Limit] = {
    "zhs": Limit(
        platform="zhs",
        label="智慧树",
        jobs="1",
        speed="1.5 ~ 4.0",
        jobs_note="只能单线程。同账号多播放器会触发 -10「疑是多窗口观看」，"
                  "2 路约每 17 秒一次、4 分钟就升级成 -12 验证码（实测）",
        speed_note="可以提倍速。进度按播放秒数上报、不看真实时钟。"
                   "4 倍速实测跑 13 分钟 0 风控；100 倍速跑 29 个后要验证码（实测）",
        jobs_good=False,
        speed_good=True,
    ),
    "icve": Limit(
        platform="icve",
        label="智慧职教",
        jobs="2 ~ 4",
        speed="1.0",
        jobs_note="能吃一点并发。4 路时有 ReadTimeout，2 路稳（实测，见 icve-multi 时期）",
        speed_note="倍速基本无效——它按课件个数和时长上报，不看播放速度",
        jobs_good=True,
        speed_good=False,
    ),
    "chaoxing": Limit(
        platform="chaoxing",
        label="学习通",
        jobs="4 ~ 8",
        speed="1.0",
        jobs_note="可以多线程。每个任务点是独立请求，上游默认就是 jobs=4",
        speed_note="别开倍速。超星按真实观看时长校验，上游源码里视频上报限流是 2 秒一次"
                   "并注明「上报进度极其容易卡验证码」",
        jobs_good=True,
        speed_good=False,
    ),
}


def for_platform(key: str) -> Limit | None:
    return LIMITS.get(key)


def summary_line(key: str) -> str:
    """一行摘要，给设置页显示用"""
    lim = LIMITS.get(key)
    if lim is None:
        return ""
    j = f"线程 {lim.jobs}" + ("" if lim.jobs_good else "（不能多开）")
    s = f"倍速 {lim.speed}" + ("" if lim.speed_good else "（提了没用/有风险）")
    return f"{j}　{s}"
