# icve-multi — 智慧职教（ICVE）刷课工具

刷 <https://www.icve.com.cn> 上的课。一份命令，三套后台通吃：

| 后台 | 域名 | 进度上报方式 |
|---|---|---|
| SPOC / 职教云 | `zjy2.icve.com.cn/prod-api` | **AES-128-ECB 加密心跳**（`spoc/studyRecord`） |
| MOOC 学院 | `ai.icve.com.cn/prod-api` | 明文 JSON 心跳（`course/studyRecord`） |
| 资源库 | `zyk.icve.com.cn/prod-api` | 明文 JSON，`PUT teacher/studyRecord/`（末尾斜杠必需） |

> 只用于自己账号的学习进度管理。

## 先说结论：GitHub 上已经有一堆了

我在动手前按你的要求先翻了一遍 GitHub（关键词 `icve` / `智慧职教` / `职教云` / `zjy2.icve` / `icve.com.cn`），
在用的、能用的都在下面。**我这套不是重造轮子，是重造外壳**——协议是读它们的公开实现确认的，
代码是自己写的（原因见最后一段）。

| 项目 | ★ | 语言 | 覆盖 | 许可 | 结论 |
|---|---|---|---|---|---|
| [atvkh/ICVE_Toolkit](https://github.com/atvkh/ICVE_Toolkit) | 84 | Python | SPOC + MOOC + 资源库，刷课/答题/讨论/签到/补签 | PolyForm NC（禁商用） | **功能最全、最值得读**。本项目的协议细节主要对着它核对 |
| [11273/mooc-work-answer](https://github.com/11273/mooc-work-answer) | 399 | Python | MOOC 学院，刷课 + AI 答题 + 考试 | 无 | 只吃 `mooc.icve.com.cn`，带 exe 打包 |
| [11273/zjy-work-answer](https://github.com/11273/zjy-work-answer) | 47 | Python | 职教云 `zjy2`，刷课 | 无 | 同作者的旧版分支 |
| [hsjzhcq/auto-play-course](https://github.com/hsjzhcq/auto-play-course) | 144 | JS | 职教云/智慧职教/资源库的油猴脚本 | 有 | 浏览器脚本，不是接口层 |
| [ocsjs/ocsjs](https://github.com/ocsjs/ocsjs) | 4323 | TS | 超星/知到/职教云/智慧职教/中国大学MOOC 通用框架 | MIT | 通用油猴框架，覆盖面最广 |
| [a9781753/wangke-api](https://github.com/a9781753/wangke-api) | 88 | — | 只有 README，卖题库接口 | 无 | 空壳，跳过 |
| [YEwu4/zyk.icve.com.cn](https://github.com/YEwu4/zyk.icve.com.cn) | 2 | Python | 只写 `zyk` 资源库 | GPL-3.0 | `main.py` 只有 1 字节，**死仓库** |
| [Coaixy/Icve-HomeWork](https://github.com/Coaixy/Icve-HomeWork) | 0 | Python | 职教云答题 | 无 | 答题方向，不是刷课 |

**为什么不直接 fork 最全的那个？** `atvkh/ICVE_Toolkit` 是 PolyForm Noncommercial 1.0.0，
作者明确写了"禁止把原创代码/文档用于任何商业目的"，而且这个仓库本身就是因为被盗用才开源的。
拿它的代码是踩红线，读它的协议（URL、字段、加密方式这些事实）没问题——所以协议对着它核对，
实现独立写，许可证干净。

## 和 zhs-multi 一致的地方

同一套壳：`config.ini` 一把配 + `.bat` 双击 + 一行总进度 + 风控自动降级 + 离线自检 + PyInstaller 打包。

```
zhs-multi/                     icve-multi/
  app/console.py      ──────►    app/console.py      （总进度、彩色事件行）
  app/stealth.py      ──────►    app/stealth.py      （并发闸门、休息、作息、每日上限）
  app/paths.py        ──────►    app/paths.py        （源码/打包两套路径）
  config.ini + .bat   ──────►    同款
```

## 两个版本

| 版本 | 内容 | 什么时候用 |
|---|---|---|
| **单文件版** | 只有 `icve-multi.exe`（26 MB） | 双击出菜单，什么都不用配。拷到 U 盘就能用 |
| 完整版 | exe + `一键刷课.exe` + `config.ini` + 教程 | 想改配置、想要启动器 |

exe 里已经打进了 Python 3.14 运行时、`VCRUNTIME140.dll`、`ucrtbase.dll`、pycryptodome 的 C 扩展
（`pyi-archive_viewer -l` 能看到 `VCRUNTIME140.dll` / `VCRUNTIME140_1.dll` / `ucrtbase.dll` 都在包里），
所以在**没装 Python、没装 VC++ 运行库**的干净 Windows 10/11 上也能直接跑。

## 快速开始（3 步）

**1. 装依赖**（一次性）

```bat
py -3.10 -m venv .venv-icve
.venv-icve\Scripts\python.exe -m pip install httpx pycryptodome
```

**2. 登录**——浏览器打开 <https://www.icve.com.cn> 登录，然后 F12 → Console：

```js
localStorage.getItem('token')
```

把带引号的那一整串（JWT，两个点）粘进来：

```bat
icve-multi.bat login --token eyJhbGciOi....xxxxx
```

**3. 开刷**

```bat
icve-multi.bat list                     :: 先看有哪些课
icve-multi.bat run -c all --dry-run     :: 演练：只列任务
icve-multi.bat run -c 1                 :: 刷第 1 门
icve-multi.bat run -c all -j 2          :: 全部，2 路并发
```

不想敲命令就双击 **`一键刷课.cmd`**，出中文菜单（1 贴 token / 2 看课 / 3 开刷 / 4 演练 / 5 状态 / 6 体检 / 7 自检）。

## 课程是从哪来的

`list` 会同时问三个后台，并把各自条数打出来：

```
  · SPOC/职教云 2 门｜MOOC 学院 0 门｜资源库 0 门
```

| 来源 | 接口 | 是什么课 |
|---|---|---|
| SPOC / 职教云 | `spoc/courseInfoStudent/myCourseList` | 老师把你加进班级的课 |
| MOOC 学院 | `spoc/course/mooc/getMyCourseList` | 自己报名的公开课 |
| 资源库 | `teacher/courseInfoStudent/myCourseList` | 加入的专业教学资源库 |

资源库首页能搜到的那些课（`teacher/courseInfo/list`）是**平台公开目录**，不是个人课程，
所以不计入。

## 命令一览

| 命令 | 干什么 |
|---|---|
| `login --token <JWT>` | 保存登录态（顺带验一次 `getInfo`） |
| `list` | 列三门后台的课，标 `[SPOC]` / `[MOOC]` / `[资源库]` |
| `run -c 1,3 --dry-run` | 演练：展开课件、算心跳条数和预计耗时，不发上报 |
| `run -c all -j 2` | 真刷 |
| `status` | 登录态 + 三个域换票情况 + 上次结果 |
| `probe -c 1` | 单课程试探：把平台原始响应打出来（字段对不上时用它） |
| `doctor` | 环境体检（Python / httpx / pycryptodome / 四个域可达性） |
| `selftest` | 离线自检 80 项，不联网 |

## 配置速览（config.ini）

```ini
[common]
course_list =          ; 留空 = 运行时选
jobs = 2               ; 并发几个课件（同一课件的心跳永远串行）
step = 5               ; 平台口径：一跳 5 秒
time_factor = 1.0      ; 目标时长 = 真实时长 × 系数
doc_seconds = 600      ; 文档/PPT 没时长，按 600 秒申报
video_seconds = 600    ; 视频但树里没给时长时的兜底
threshold = 100        ; 回读到多少算完成
delay = 0.12           ; 心跳间隔（0.12 ≈ 8 秒刷完 10 分钟课件）
force = false
dashboard = true
verify = true          ; 刷完回读确认

[auth]
token =                ; 可留空：login 会把凭据写进 state/session.json

[stealth]
adaptive = true        ; 撞限流自动压并发 + 拉长间隔
rest_every = 10        ; 每 10 个课件休息
rest_seconds = 10-25
night_off = false      ; 0~6 点不刷
max_per_day = 0        ; 每天最多刷几个课件
```

## 它是怎么刷的

一颗任务 = 一个课件叶子。心跳的语义是"**申报**看到第几秒"：

```
一跳 5 秒：actualNum 5 → 10 → 15 → ... → 末跳精确等于课件总长
SPOC  : POST zjy2/prod-api/spoc/studyRecord   {"param": AES(md5(token)[:16], 记录)}
MOOC  : POST ai/prod-api/course/studyRecord   记录明文
资源库: PUT  zyk/prod-api/teacher/studyRecord/ 记录明文（末尾斜杠少了必 500）
```

三个坑（都是实测口径，写进自检里了）：

1. **末跳必须精确等于总长**。平台算完成度是 `末条 actualNum ÷ totalNum`，浮点累加会停在 99%。
2. **SPOC 的 body 要转义**：base64 里的 `%` `+` 先换成 `%25` `%2B`，不然服务端解不出来。
3. **资源库 URL 末尾必须有 `/`**，少了 Spring 直接 500 空 body。

## 已验证到什么程度

| 项 | 结果 |
|---|---|
| 三个域的接口路径是否真实存在 | **9/9 存在**：不带 token 请求，全部回 `{"code":401,"msg":"令牌不能为空"}`（不是 404） |
| `auth/passLogin` 的拒绝语义 | 确认：坏票回 `{allowLogin:false, notAllowLoginMsg:"参数异常！"}` |
| AES 加密 | 往返解密比对一致；`key = md5(token)[:16]` |
| 心跳体字段 | SPOC/MOOC/资源库三种都验过（含图片计数形、parentId、classId） |
| 整条链路 | `tools/mock_selftest.py` 起假平台跑通：登录 → 列课 → 展开 → 心跳 → 回读 → 汇总 → 报告，25 项全过 |
| 幂等 | 第二次跑全部按"已完成"跳过，不重复刷 |

**没验的**：真账号。这边没有你的号，`run` 打在真平台上会怎样我没法替你确认——
第一次请先 `run -c 1 --dry-run`，再 `run -c 1`，看 `status` 里的回读进度涨没涨。

## 离线自检 / 端到端自检

```bat
icve-multi.bat selftest
python tools\mock_selftest.py
```

`check_core.py` 80 项（加密、配置、三种心跳体、树解析、风控、进度、心跳条数），
`mock_selftest.py` 25 项（假平台跑整条链路）。两者都不联网、不用账号。

## 安全提醒

`token` 是**明文凭据**，写在 `config.ini` 里、等价于你的登录态。发给别人前删掉它，
或者干脆换号重登。`state/`、`logs/`、`*.json` 报告都在 `.gitignore` 里。

## 许可

本项目 MIT。协议对应的上游实现见上面表格，**没有复制** PolyForm 许可项目的代码。
