# icve-multi 使用手册

面向"只想把课刷完"的人。所有命令都在项目目录下执行。

---

## 1. 它是什么

刷 <https://www.icve.com.cn>（智慧职教）的课。一份工具对三套后台：

```
             ┌─ SPOC / 职教云    zjy2.icve.com.cn   AES 加密心跳
  你的账号 ──┼─ MOOC 学院        ai.icve.com.cn     明文心跳
             └─ 资源库           zyk.icve.com.cn    明文心跳(PUT + 末尾斜杠)
```

不刷的东西：作业、测验、考试、讨论（它们没有"心跳"口径，有心跳也没用，工具会跳过并告诉你跳了几个）。

---

## 2. 环境

- Windows 10/11（Linux/macOS 也能跑，命令换成 `python -m app`）
- Python 3.10+
- 依赖：`httpx`、`pycryptodome`

```bat
py -3.10 -m venv .venv-icve
.venv-icve\Scripts\python.exe -m pip install httpx pycryptodome
```

装完 `.venv-icve` 放在项目目录里，`icve-multi.bat` 会自动用它。

### 三个入口

| 入口 | 适合谁 |
|---|---|
| **`一键刷课.cmd`** | 双击出中文菜单，不用记命令 |
| `icve-multi.bat <命令>` | 想敲命令 / 写脚本 |
| `python -m app <命令>` | 自己装了 Python 环境 |

---

## 3. 目录

```
icve-multi\
├─ 一键刷课.cmd          双击的菜单
├─ icve-multi.bat        命令入口
├─ config.ini            全部配置
├─ app\
│  ├─ __main__.py        CLI
│  ├─ client.py          三域客户端 + 心跳
│  ├─ crypto.py          AES-128-ECB(md5(token)[:16])
│  ├─ runner.py          并发编排
│  ├─ console.py         总进度 + 彩色输出
│  ├─ stealth.py         风控闸门
│  ├─ config.py          init ⇄ Settings
│  └─ paths.py           源码/打包两套路径
├─ state\                登录态缓存、上次报告、每日计数（自动建）
├─ logs\                 日志（自动建）
└─ tools\
   ├─ check_core.py      离线自检 80 项
   └─ mock_selftest.py   假平台端到端自检 25 项
```

---

## 4. 登录

### 4.1 从浏览器抠 token（推荐）

1. 浏览器打开 <https://www.icve.com.cn>，正常登录；
2. F12 → Console，敲：

```js
localStorage.getItem('token')
```

3. 复制返回的整串。它可能是 **UUID（sso 票）**，也可能是 **JWT**——两种都能直接喂给工具：
   - UUID → 工具自动 `auth/passLogin` 换成 access_token
   - JWT → 直接用

   （直接拿 UUID 当 Bearer 会被平台回 `500 内部服务器错误`，工具已经替你处理了。）

```bat
icve-multi.bat login --token eyJhbGciOiJIUzI1NiJ9.eyJ...
```

工具会顺手验一次 `system/user/getInfo`，成功会打印姓名和 `stu_id`。

### 4.2 用 sso 票

如果你手上是 `sso.icve.com.cn` 的票（登录跳转时 URL 里带的那个），可以：

```bat
icve-multi.bat login --sso <票>
```

工具会拿它去 `auth/passLogin` 换 bearer token。

### 4.3 登录态什么时候失效

平台 token 大致几小时到一天。失效表现：`status` 报"token 无效或已过期"，
或 `run` 一开始就 `[ERR] 登录失败`。重新抠一次 token 就行。

---

## 5. 选课

```bat
icve-multi.bat list
```

```
==================================================================
   1. [SPOC  ] 大学生职业生涯规划
   2. [MOOC  ] 高等数学
   3. [资源库] 电子商务专业资源库
==================================================================
  共 3 门。刷课：icve-multi.bat run -c 1,3   全部：-c all
```

`run` 不带 `-c` 时会先列出来让你输序号（`1`、`1,3`、`2-4`、留空=全部）。

只刷某一类：`-t spoc` / `-t mooc` / `-t resource`。

---

## 6. 刷课

### 6.1 先演练

```bat
icve-multi.bat run -c 1 --dry-run
```

```
  · 共 27 个课件，待刷 24，已完成 3
    · [SPOC] 大学生职业生涯规划 / 1.1 职业概述（视频，612s，已 0%）
    · [SPOC] 大学生职业生涯规划 / 1.2 自我认知（文档，600s，已 0%）
    ……
  [OK] dry-run：只列任务，不请求上报接口
```

### 6.2 真刷

```bat
icve-multi.bat run -c 1
```

跑起来的样子：

```
  并发 2｜待刷 24／共 27 个课件｜单跳 5s｜间隔 0.12s
  风控：并发 2/2、间隔 0.1s｜每 10 个休息 10-25s
------------------------------------------------------------------
总进度 [######......] 12/27  44.4%  已用 00:01:38  剩 ~00:02:04 | W1:run  [####....] 45.0% 1.7 职业决策 | W2:run  [##......] 20.0% 2.1 生涯规划
```

- `总进度`：完成条数 / 总数 / 百分比 / 已用 / **按实测吞吐估的剩余时间** / 失败·风控计数；
- `W1:run [####....] 45.0%`：每路当前那个课件申报到第几秒；
- 不是终端（重定向到文件）时改成每 30 秒打一行，`ICVE_PROGRESS_EVERY=10` 可调。

### 6.3 只有 SPOC 需要回读

`verify = true`（默认）时，SPOC 每刷完一个课件会 `getStudyCellInfo` 确认
`studentStudyRecord.speed` 到 100%，没到就判失败并列出来。资源库刷完会 `flushSpeed` 结算一次。

### 6.4 退出码

| 码 | 含义 |
|---|---|
| 0 | 全部完成 |
| 2 | 参数/登录问题（没 token、没课程、没选课） |
| 3 | 有失败或被平台中止（看 `last-run.json` 的 `stop_reason`） |
| 130 | Ctrl+C |

---

## 7. 三套后台的差别（看这里排查）

| | SPOC / 职教云 | MOOC 学院 | 资源库 |
|---|---|---|---|
| 课程列表 | `spoc/courseInfoStudent/myCourseList` | `spoc/course/mooc/getMyCourseList` | `teacher/courseInfoStudent/myCourseList` |
| 课件树 | `spoc/courseDesign/study/record`（递归 level/parentId） | `course/courseDesign/getStudentDesignList` → `getCellList` | `teacher/courseContent/studyMoudleList` → `studyList` |
| 进度上报 | `POST spoc/studyRecord`，**AES** | `POST course/studyRecord`，明文 | `PUT teacher/studyRecord/`，明文，**末尾斜杠** |
| 进度回读 | `spoc/courseDesign/getStudyCellInfo` | 树里带 `speed` | `teacher/studyRecord/flushSpeed` |
| 需要额外换票 | 否 | 是（`X-AI-Token`） | 是（`Authorization` 换成 zyk 票） |

树接口字段对不上时（`probe` 解析出 0 个课件），跑：

```bat
icve-multi.bat probe -c 1
```

它会把平台的**原始响应**打出来，把那一段发我就能对症改字段。

---

## 8. 配置项全表

### [common]

| 键 | 默认 | 说明 |
|---|---|---|
| `course_list` | 空 | 留空=运行时选 |
| `course_type` | `all` | `all`/`spoc`/`mooc`/`resource` |
| `jobs` | `2` | 并发几个**课件**（同一课件内的跳永远串行） |
| `step` | `5` | 一跳申报几秒，平台口径 5 |
| `time_factor` | `1.0` | 目标时长 = 真实时长 × 系数 |
| `doc_seconds` | `600` | 文档/PPT 没时长时按这个申报 |
| `video_seconds` | `600` | 视频但树里没时长时的兜底 |
| `threshold` | `100` | 回读到多少算完成 |
| `limit` | `0` | 本轮时间上限（分钟） |
| `delay` | `0.12` | 心跳间隔；0.12 ≈ 8 秒刷完 10 分钟课件 |
| `force` | `false` | 已完成的也重刷 |
| `dashboard` | `true` | 一行总进度 |
| `verify` | `true` | 刷完回读确认 |

### [auth]

| 键 | 说明 |
|---|---|
| `token` | bearer token。通常不用手填：`login` 会写进 `state/session.json`（不污染 ini，注释不丢）；这里显式写了就以这里为准 |
| `sso_token` | sso 票（可选） |
| `cookie` | 整条 Cookie（一般不用） |

### [stealth]

| 键 | 默认 | 说明 |
|---|---|---|
| `adaptive` | `true` | 撞 "操作过于频繁"/429 就压并发 + 拉长间隔 |
| `rest_every` | `10` | 每 N 个课件长休息（0=不休息） |
| `rest_seconds` | `10-25` | 那次休息睡多久 |
| `night_off` | `false` | 0~6 点只等不刷 |
| `night_from`/`night_to` | `0`/`6` | 支持跨零点（如 22~6） |
| `max_per_day` | `0` | 每天最多刷几个课件，计数在 `state/daily.json` |

---

## 9. 会不会被平台发现

**会。** 平台侧对这套东西并不陌生，能看到的至少这些：

| 平台看得到 | 说明 |
|---|---|
| 同一课件心跳过一个固定的 5 秒步长 | 人看视频上报是抖动的 |
| 同一个 token 在短时间内跑几十个课件 | 时长曲线不像人 |
| 请求间隔过于整齐 | 所以有 `delay` 抖动 + 自适应 |

工具里能做的是把"节奏"做得不像脚本：`delay × 0.85~1.30` 抖动、撞限流自动降并发、
每 N 个课件休息、可选夜间不刷和每日上限。做不了的是**协议层的事实**——你就是在一跳一跳地申报。

所以：**课程进度大概率能刷满，但别指望平台永远不管**。真被盯上的表现是
"操作过于频繁"、整课"非开课时间"、或者某一门课怎么刷都 0%。遇到就停手，过几小时再来。

---

## 10. 常见问题

**Q：`list` 一门课都没有？**
先看 `status` 三个域是不是都"已换票"。资源库/MOOC 换票失败会表现为 0 门课，
`status` 会把平台的原话打出来（比如 `notAllowLoginMsg`）。

**Q：`probe` 解析出 0 个课件？**
说明树接口的字段和我猜的不一样。把 `probe` 打出来的原始响应发我，改一行就好。

**Q：刷完进度不涨？**
先 `run -c 1 --dry-run` 看总长对不对（`视频，612s`）。总长错了就是树里的时长字段没取到，
用 `video_seconds` / `doc_seconds` 顶一下。再不行跑 `probe`，把原始响应发我。

**Q：能不能刷作业/测验/考试？**
这套不做。它们没有心跳口径，要的是真答案，那是另一个问题。

**Q：安全吗？**
`config.ini` 里的 `token` 就是你的登录态明文，别外传。工具只调用学习相关接口，不碰成绩/个人信息。

---

## 11. 自检

```bat
icve-multi.bat selftest              :: 80 项，不联网
python tools\mock_selftest.py        :: 25 项，起假平台跑整条链路
```

`selftest` 挂了说明代码和平台口径对不上，别急着跑真活。
