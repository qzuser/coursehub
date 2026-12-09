# 开发手册

面向后续维护者。先读 [README](../README.md) 了解定位，本文讲架构、数据流、API、扩展点与调试。协议细节见 [PROTOCOLS.md](PROTOCOLS.md)。

## 1. 架构总览

```
main.go ──> web.NewServer(root).Wire() ──> http.Listen(127.0.0.1:8090)
                 │                              │
                 │ Wire() 注入函数               │ HTTP 请求
                 ▼                              ▼
        platform.NewZhs / NewIcve / NewChaoxing   server.api
                 │                              │
                 └──── 平台实现（协议）──────────┘
                                │
                                ▼
                     core.{Http, Profiles, TaskQueue, json}
```

- **零循环依赖**：`web` 不直接 import `platform`，全部通过 `Server` 的函数字段（fn 注入）解耦，`adapter.go:Wire()` 负责接线。
- **数据根 `root`** = exe 所在目录（`main.go:16-20`），所有相对路径（`profiles/`、`current.txt`）都基于它。
- **线程模型**：HTTP handler 并发；刷课任务由 `core.TaskQueue` 以并发 4 调度；学习通章节内部再开 5 线程池。

## 2. 分层说明

### internal/core（公共层，不碰平台协议）

| 文件 | 职责 | 关键符号 |
|---|---|---|
| `http.go` | 轻量客户端 | `Http.Get/PostForm/PostJSON`、`SetCookie/Cookie`、`CookieHeader`、`GetFollowCookies`、`UA` |
| `json.go` | JSON helpers | `Parse/JObj/JArr/JStr/JNum/JBool/M`、`ParseErr` |
| `profiles.go` | 档案/模型 | `Profiles.Create/Switch/Delete/List`、`CourseRow`、`HomeworkItem`、`ProfileLoginStatus` |
| `taskqueue.go` | 任务队列 | `TaskQueue.Submit/Cancel/Get/List/Stats/Concurrency`、`Task.Cancelled()` |

**Http 要点**：cookie 无域隔离（全量发所有请求，对齐 Java 版）；`absorb()` 吸收 `Set-Cookie`；响应体上限 8 MB；`GetFollowCookies` 用于 CAS 换票链。

### internal/platform（协议层）

每种平台一个（组）文件，对外暴露统一方法集：

```go
Courses(deep bool) ([]core.CourseRow, error)
ScanHomework() []core.HomeworkItem
Brush(rows []core.CourseRow, cb func(name string, pct float64, detail string)) error
VerifyLogin() string     // VALID / EXPIRED / NONE
```

- `chaoxing.go` — 学习通（含二维码登录 `StartCxQR/PollCxQR`、账密 `LoginPassword`）
- `zhs.go` + `brush.go` + `homework.go` + `zhs_crypto.go` — 智慧树
- `icve.go` — 智慧职教（`SaveToken` 导入 token）
- `qrlogin.go` — 智慧树二维码状态机

### internal/web（Web 层）

- `server.go`：`api()` 是全部 `/api/*` 路由；`csrfGuard()` 做同源校验；`runTask()` 执行 brush/doHomework。
- `adapter.go`：`Wire()` 把平台函数挂到 `Server` 字段。
- `embed.go`：`//go:embed web/*` 打包前端。

## 3. HTTP API

所有 API 返回 JSON。POST 要求 `Content-Type: application/json`，请求体上限 1 MB。

### GET（读）

| 路径 | 参数 | 返回 |
|---|---|---|
| `/api/health` | — | `{ok, service, version}` |
| `/api/status` | `account` | `{logged_in:{zhs,icve,chaoxing}, account}` |
| `/api/accounts` | — | `{items:[{slug,name,created,current,zhs,icve,chaoxing}]}` |
| `/api/accounts/verify` | `account` | `{items:[{slug,name,zhs,icve,chaoxing}]}`（真实校验，会写缓存） |
| `/api/courses` | `platform`,`account`,`deep=1` | `{platform,count,courses:[课程行]}` |
| `/api/homework` | `platform`,`account`,`only_undone=1` | `{count,items:[作业项]}` |
| `/api/tasks` | `status` | `{items,stats,concurrency}` |
| `/api/tasks/get` | `id` | 任务对象 / `{error}` |
| `/api/logs` | `after`（游标） | `{logs:[...], next}` |
| `/api/login/poll` | `platform`,`id` | 登录会话状态 / `{error}` |

### POST（写）

| 路径 | body 字段 | 返回 |
|---|---|---|
| `/api/accounts/create` | `name` | `{ok,slug}` |
| `/api/accounts/switch` | `slug` | `{ok}` |
| `/api/accounts/delete` | `slug` | `{ok}`（当前档案不可删） |
| `/api/tasks/submit` | `action`(brush/doHomework),`name`,`account`,`platform`,`keys` | `{ok,task_id}` |
| `/api/tasks/cancel` | `id` | `{ok}` |
| `/api/logs/clear` | — | `{ok}` |
| `/api/login/password` | `slug`,`username`,`password` | `{ok,message}` |
| `/api/login/icve/token` | `slug`,`token` | `{ok}` |
| `/api/qrlogin/start` | `platform`,`slug` | `{id,slug,qr,platform}` |

**CSRF 约束**（`csrfGuard`）：只允许回环 Host；有 `Origin` 时必须同源（含端口）；`Sec-Fetch-Site` 仅接受 `same-origin`/`none`；POST 必须 JSON。`/api/accounts/verify` 额外限制 `Sec-Fetch-Dest` 为 `document`/`empty`。

## 4. 数据模型（internal/core/profiles.go）

```go
type CourseRow struct {
    Platform, Key, Name, Status string
    Total, Done int
    Extra map[string]string   // 平台私有：clazzId/cpi（cx）、rac/recruitId（zhs）
}
func (r *CourseRow) Pct() float64            // Done/Total*100
func (r *CourseRow) Brushable() bool         // Total>0 && Done<Total

type HomeworkItem struct {
    Platform, Course, Name, State, Key string
    CourseIndex int
    Extra map[string]string
}
```

**档案存储**：`profiles/<slug>/state/`（登录态）与 `profiles/<slug>/logs/`；登录态文件——

| 平台 | 文件 |
|---|---|
| 智慧树 | `cookies.json` |
| 智慧职教 | `session.json` 或 `mooc_token.json` |
| 学习通 | `chaoxing_cookies.txt`（`k=v;k=v` 格式） |

二维码临时图：`state/qrcode.png`（智慧树）、`state/qrcode_cx.png`（学习通）。

## 5. 扩展新平台（checklist）

1. 在 `internal/platform/` 新建 `xxx.go`，实现第 2 节的统一方法集；HTTP 一律用 `core.NewHttp()`。
2. Cookie 持久化：`stateCookiePath`-style 函数写到 `profiles/<slug>/state/xxx_cookies.txt`。
3. 在 `adapter.go:Wire()` 的 `CoursesFn/HomeworkFn/BrushFn/VerifyFn/LoginStartFn/LoginPollFn` 各 switch 增加 `case "xxx"`。
4. `web/server.go` 的 `plats` 列表、`platName()` 增加 `xxx`。
5. 前端 `internal/web/web/app.js` 的平台下拉与文案。
6. 协议确认后追加到 [PROTOCOLS.md](PROTOCOLS.md)，写清 URL / 方法 / 参数 / 加密 / 判定条件。

## 6. 学习通实现要点（易踩坑）

- **签名 `enc`**：`md5([clazzId][userid][jobid][objectId][playingTime*1000][d_yHJ!$pdA~5][duration*1000][0_duration])`，见 `cxEnc()`。**每次上报按当前 playTime 重算**，不是固定值。
- **首次探测**：刷视频先发一次 `isdrag=4` + `playingTime=duration`，通过即完成；否则进循环，循环用 `isdrag=3`。
- **rt**：`job.rt` → `otherInfo` 的 `-rt_([1d])`（d→0.9，1→1）→ 缺省轮询 0.9/1；403 切 rt。
- **403 恢复**：重载 cookie → 重拉 `ananas/status` 换 dtoken，最多 2 次；失败返回错误。
- **dtype**：Video 传 `Video`、Audio 传 `Audio`；失败自动回退 Audio（换 `AUDIO_HEADERS`）。
- **附加字段**：`videoFaceCaptureEnc/attDuration/attDurationEnc` 有值才带。
- **并发**：章节内部 5 线程池（`processChapter`），限速 0–200ms 随机；学习通不建议倍速，`speed` 固定 1。
- **题库提交**：见 PROTOCOLS.md 第 4 节；当前 Go 实现是简化版，完整题库（字体反混淆/验证码/错误反馈重做）在参考项目 `answer.py`。

完整请求清单见 [PROTOCOLS.md](PROTOCOLS.md)。

## 7. 调试

- **日志**：Web 日志（`s.log`）同时打印到控制台与 `/api/logs`；学习通刷课进度通过回调 `cb(name, pct, detail)` 推给前端。
- **抓包对照**：参考项目 `chaoxing.log` 有 TRACE 级上报记录（rt、isPassed）。改协议时先抓一份真实请求逐字段比对。
- **单测**：`go test ./...`。`paths_test.go`/`chaoxing_qr_test.go`/`server_test.go` 覆盖路径安全、二维码解析、API 行为。
- **前端不热更新**：`go:embed` 打包，改 `internal/web/web/*` 后必须重新 `go build`。

## 8. 常见维护场景

| 场景 | 操作 |
|---|---|
| 学习通登录失效 | 前端重新扫码/账密登录；cookie 写回 `chaoxing_cookies.txt` |
| 某课程刷课卡住 | 看 `/api/logs` 的 detail；对照 PROTOCOLS.md 检查该任务点类型分支 |
| 加了新 API | `server.go:api()` 的 GET/POST switch + `csrfGuard` 约束确认 |
| 协议变更 | 更新实现 → 更新 PROTOCOLS.md（标注日期与来源）→ 跑 `go test ./...` |
