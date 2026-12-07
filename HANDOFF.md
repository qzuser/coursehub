# 交接：CourseHub（刷课中枢）

## 当前状态（2026-12-01）

- 仓库：`D:\Docker\git clone\coursehub`，分支 `master`，跟踪 `origin/master`。
- HEAD：`a43a339` 桌面 exe 内置三平台登录，去掉 Web 依赖，修 cfg 别名。
- 工作区包含原有未提交改动和 2026-12-01 整理改动；本次整理在原有改动基础上继续，未回退已有内容和源码行为。
- 正式产物：`dist/CourseHub.exe`（Kotlin 桌面便携版）、根目录 `刷课中枢.exe`（安装包）、`web-go/coursehub-web.exe`（Go Web 单文件）。

## 代码结构

`desktop/` 是当前桌面端，Kotlin + Compose Desktop + SaltUI；`src/main/kotlin/` 负责 UI 和 AppState，`src/main/java/` 是三平台后端、题库、登录和 HTTP 协议实现。

`web-go/` 是当前 Web 端，Go 后端 + `go:embed` 内嵌 `index.html`/`app.js`，单文件 exe；协议实现在 `internal/platform/`，服务与适配层在 `internal/web/`。

`app/`（Python/tkinter）和 `web/`（Java Web）是历史实现，保留作参考；`upstream/` 下两个目录是上游源码留档。新功能优先落在 Kotlin 桌面端和 Go Web 端。

2026-12-01 模块化整理：Kotlin 桌面端 `ui/Pages.kt` 已按页面拆为 `OverviewPage.kt`、`CoursesPage.kt`、`HomeworkPage.kt`、`ToolsPage.kt`、`SettingsPage.kt`、`LogsPage.kt`、`PlatformLoginPage.kt`，共享组件在 `PageComponents.kt`，路由在 `PageContent.kt`。Go Web 端 `internal/web/server.go` 的 API 分发已拆到 `routes.go`，任务执行与映射已拆到 `tasks.go`，并新增 `routes_test.go`。

## 关键约束

- 便携版数据根目录是 exe 所在目录。桌面端登录态在 `dist/profiles/default/state/`；Go Web 端在 exe 同目录的 `profiles/`。
- 重新打包桌面端使用根目录 `打包.ps1`，它会保留 `dist/profiles/`。不要删除该目录。
- 多账号路径必须由函数动态生成，不能把配置路径写成常量。
- 智慧树不能并发，`-j 1`；倍速可到 4x。学习通能并发，不要提倍速。智慧职教只查看作业，没有答题接口。
- 智慧树 `device_tag` 保持 `zhs`，改成 `auto` 会导致 `-1`。
- 作业提交前题库门禁 `requireAllAnswers=true` 时，一题没答案整份不提交。

## 验证记录

`全量测试报告.md`（2026-11-29）记录了：Go 与 Kotlin 编译通过、Go API 全端点 200、真实课程/作业数据、QR/账密登录链路、任务进度回调、六个前端页面渲染、桌面 exe 启动、Release 资产完整性。

2026-12-01 模块化后验证：`desktop/gradlew.bat clean compileKotlin compileJava --no-daemon` 通过；`web-go` 中 `go test ./...` 与 `go vet ./...` 通过；根目录 `ruff check .` 通过（上游留档已在 `pyproject.toml` 排除）。

2026-12-01 刷课链路修复：Go Web 课程列表返回 `extra`，前端提交刷课任务时回传选中课程行，任务按 `keys + extra` 重建课程，避免智慧树 `rac/courseId` 和学习通 `clazzId/cpi` 在 API 层丢失；学习通视频上报补齐上游要求的 `videoFaceCaptureEnc`、`attDuration`、`attDurationEnc` 可选字段。新增测试覆盖课程元数据从 API 到任务的传递。真实平台刷课仍需有效登录态，离线环境只能验证链路，不能证明服务端完成进度。

当时未覆盖：智慧树 CASTGC 过期后未跑真实作业提交；智慧职教未登录；桌面端界面观感需要人眼确认。

## Web 登录修复（2026-12-01）

- `web-go/main.go` 新增 `dataRoot()`：exe 目录有 `profiles/` 或 `current.txt` 时沿用便携版行为；`go run .` 的 exe 临时目录没有数据时回退到当前工作目录，Web 端因此能读到仓库根 `profiles/default/state/` 的登录态。
- `web-go/internal/platform/chaoxing.go` / `cx_login.go`：新增 `saveCookiesToStateDir()` / `saveCookiesToPath()`，学习通二维码登录成功后直接写绝对路径 `stateDir/chaoxing_cookies.txt`，修复把完整 state 目录再传给 `saveCookiesForRoot()` 导致多拼一层 `profiles/<slug>/state` 的问题。
- `web-go/internal/core/profiles.go` 新增 `ProfileLoginStatus(slug)`；`web-go/internal/web/tasks.go` 的 `/api/accounts` 现在返回每个账号的 `zhs` / `icve` / `chaoxing` 布尔字段；`web-go/internal/web/web/app.js` 的登录卡在验证前使用这些字段显示“已登录/未登录”，“刷新”只验证当前账号。
- 登录验证真实状态未改变：`default` 账号 `chaoxing=VALID`、`zhs=EXPIRED`、`icve=NONE`；`new` 和 `text` 三个平台均为 `NONE`。没有声称智慧树或智慧职教真实登录成功。

证据：`web-go` 下 `go test ./... -count=1`、`go vet ./...`、`go build ./...` 通过；`node --check internal/web/web/app.js` 通过；`git diff --check` 仅有 LF/CRLF 提示、无错误。以仓库根为工作目录启动 `web-go` 服务后，`/api/accounts` 返回 `default` 的 `chaoxing=true`；`/api/courses?platform=chaoxing` 返回 `count=21`，首门课程为 `劳动教育Ⅰ`；`/api/accounts/verify` 返回上述真实三平台状态；`/app.js` HTTP 200 且包含 `qrSrc` 与账号状态字段。测试进程已停止，临时 exe、pid 与日志已清理。

- 登录态持久化修复：`/api/accounts/verify` 会把每个账号的真实三态结果写入 `profiles/<slug>/state/login_status.json`；`/api/accounts` 优先读取该文件，刷新页面或重启进程后仍保持验证后的状态。前端“验证所有账号状态”在验证完成后重新加载账号列表，登录二维码成功后也会触发验证再刷新。
- 二维码轮询修复：`handleGet()` 原先误用 `http.Header` 读取 URL 查询参数，导致 `id` / `platform` 为空，`/api/login/poll` 返回 `not found`；已改为 `url.Values(q)`，并补充学习通 `CXQ` 会话兜底轮询。
- 二次证据：真实 HTTP 回归中 `/api/accounts` 在验证前后都保持 `default` 的 `chaoxing=true`、`zhs=false`；重启进程后仍为该状态；`/api/courses?platform=chaoxing` 仍为 `count=21`；`/api/qrlogin/start` 返回 `CXQ` 会话和二维码后，`/api/login/poll` 返回同一 `id`、`platform=chaoxing`、`state=waiting`。`go test ./... -count=1`、`go vet ./...`、`node --check internal/web/web/app.js` 均通过。测试进程已停止，8090 端口已关闭。
- 查询参数回归：`handleGet()` 统一使用 `url.Values(q)` 后，新增 `TestTaskGetRouteFindsSubmittedTask`，覆盖 `/api/tasks/submit` 返回 `task_id` 后 `/api/tasks/get?id=...` 能取回同一任务；原先的 `/api/tasks/get` `not found` 属于同一查询参数误解析的连锁症状，已在路由层测试中确认修复。
- 最终回归证据：真实 HTTP 下 `/api/health` 正常；`/api/accounts` 为 `default` `chaoxing=true`、`zhs=false`、`icve=false`；`/api/courses?platform=chaoxing` `count=21`；`/api/status` 与账号列表一致；`/api/qrlogin/start` + `/api/login/poll` 返回同一 `CXQ` id、`platform=chaoxing`、`state=waiting`；`/` 与 `/app.js` 均 HTTP 200。测试进程已停止，8090 端口已关闭。
- 桌面端设置项审计（2026-12-02）：`SettingsPage.kt` 的所有开关/步进器都通过 `state.updateSettings { ... }` 修改 `Settings` 并调用 `saveSettings()` 写 `settings.json`；主题通过 `toggleTheme()` 写 `theme.txt`。当前根目录 `settings.json`/`theme.txt` 存在且可反序列化。`gradlew.bat clean compileKotlin compileJava --no-daemon` 通过。
- 设置生效边界：`requireAllAnswers` 在 Go 端作业提交路径有实际判断；Java 桌面端智慧树作业读取的是 `config.ini [homework] require_all`，不读设置页字段，二者目前未打通。`tikuEnabled` 与 `autoUpdate` 除保存/显示外没有消费点。`zhsThreads`、`zhsSpeed`、`cxThreads` 在设置页可修改并保存，但 Java 后端实际由 `BrushProfile` 读取 `config.ini [plats]`，不是这些字段；其中智慧树并发被 `BrushProfile` 固定为 1，学习通无倍速能力。`deviceTag` 有默认值和序列化，但设置页没有可编辑控件；`profile` 只作显示，真实档案切换走 `currentProfile/selectedProfile` 与后端档案 API。结论：设置项“保存成立”，但并非全部“对后端行为生效”。
- 设置生效接入（2026-12-02）：`AppState.updateSettings()` 现在同步把变更写入当前档案 `profiles/<slug>/config.ini`：`requireAllAnswers -> [homework] require_all`、`tikuEnabled -> [question_bank] enabled`、`zhsThreads -> [plats] zhs_jobs`、`zhsSpeed -> [plats] zhs_speed`、`cxThreads -> [plats] chaoxing_jobs`、`deviceTag -> [stealth] device_tag`，并清空后端服务缓存以便下次操作重读配置。`BankClient` 新增 enabled 开关；关闭题库查询时直接返回空答案。`BrushProfile` 允许智慧树倍速到 100，学习通并发由 UI 限制在 4-8。设置页步进范围同步为智慧树并发 1..1、学习通并发 4..8。`autoUpdate` 仍无后台检查器，改变时只记录日志，不声称实际检查更新。
- 设置回归证据：新增 `ConfigWriteTest`（验证 config.ini 写入和重读）与 `BankClientEnabledTest`（验证关闭题库时查询返回空）；`gradlew.bat clean test compileKotlin compileJava --no-daemon` 通过，两个测试均 1/1 通过。`web-go` 的 `go test ./... -count=1` 与 `go vet ./...` 仍通过。真实平台操作仍受登录态约束，不声称已跑真实智慧树/职教作业。
- 测试缺口审计（2026-12-02）：当前自动测试通过项包括 Go 18 项（root 解析、登录态持久化、cookie 路径、QR 会话、路由/任务/课程 extra、查询参数）和桌面端 2 项（config.ini 写入重读、题库关闭）。缺口集中在真实平台与发布验证：智慧树重新扫码后的真实刷课/作业提交与题库门禁、智慧职教 token 登录后的课程/作业扫描、学习通真实刷课完成后的服务端进度、二维码扫码完成后的状态收敛、多账号全套流程、打包 exe 从 `dist/profiles` / `web-go/profiles` 读登录态、桌面端界面观感与点击交互、协议负向测试（验证码/401/过期/网络失败）以及高并发队列边界。
- 登录卡片与设置页（2026-12-02）：Web 登录卡片未刷新时显示“已登录（未刷新）/未登录”，刷新验证后显示“有效/已失效/未登录”，两类状态底色不同；Web 新增“设置”页与 `/api/settings`，保存后写入当前账号 `config.ini` 的 `[plats]`、`[homework]`、`[question_bank]`。课程读取日志改用中文平台名（智慧树/智慧职教/学习通）。
- 真实验证（2026-12-02）：Web 服务启动后 `/api/accounts/verify` 显示 `default` 账号 `zhs=VALID`、`chaoxing=VALID`、`icve=NONE`；课程列表智慧树 2 门、学习通 21 门。`/api/settings` 写入测试成功修改 `zhs_speed=9`、`require_all=false`，随后已恢复为 `4` 和 `true`。`app.js` HTTP 200，包含设置页、未刷新样式和设置导航。
- 单 exe 端验证（2026-12-02）：`desktop/gradlew.bat createDistributable -x downloadWix -x unzipWix --no-daemon` 通过并生成 `desktop/build/compose/binaries/main/app/刷课中枢/刷课中枢.exe`；启动后进程名为 `刷课中枢`、响应正常。`backendCheck` 显示 `default` 账号 `zhs=VALID`、`icve=NONE`、`chaoxing=VALID`，智慧树 2 门课程、学习通 21 门课程，作业扫描成功；桌面 exe 测试进程已停止。完整安装包 `packageExe` 因 `downloadWix` 下载 WiX 时 SSL PKIX 证书链失败未生成，不影响 app-image 单 exe 启动验证。
- 真实刷课有界测试（2026-12-02）：Web 端提交学习通课程 `大学生职业生涯规划`（key `266911718`）刷课任务，初始进度 `38/43`，任务 `T1796213754610-1` 约 5 秒后状态 `done`，回调消息“学习通刷课结束 8/9 章节”；复查课程详情仍是 `38/43`。结论：链路可运行，但服务端课程统计未变化，不能声称该课程真实刷课进度生效。需要继续核对学习通 `studyVideo` 上报返回值/响应体与统计口径。

## 下一步

1. 确认工作区未提交改动是否需要单独提交；其中 `AppState.kt` 处理 jpackage `APPDIR` 指向 `app/` 的路径问题，`打包.ps1` 仅补了 UTF-8 BOM。
2. 如果继续做桌面端发布，运行 `.\打包.ps1` 并验证 `dist/CourseHub.exe` 从 `dist/profiles/` 读登录态。
3. 智慧树重新扫码后再验证作业提交和 CASTGC 有效期。
4. 如果只做文档整理，当前 README、HANDOFF 和各端 README 已同步到现有代码结构。
