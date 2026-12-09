# CourseHub（刷课中枢）

智慧树（知到 / Hike / AI 智课）、智慧职教、学习通三平台的刷课与作业工具。提供图形桌面端与 Web 端两种形态，账号状态、课程进度、作业任务、题库查询各自独立管理。

当前版本：**v1.0.0**（2026-12-09 发布）。

## 下载与运行（推荐）

GitHub Release：https://github.com/qzuser/coursehub/releases/tag/v1.0.0

| 包 | 适用 | 运行方式 |
|---|---|---|
| `CourseHub-Web-Go-1.0.0-windows.zip` | 免 Java，单文件 | 解压后双击 `coursehub-web.exe`，自动打开 `http://localhost:8090` |
| `CourseHub-Web-1.0.0-windows.zip` | 已装 Java 21+ | 解压后双击 `启动Web服务.bat`，访问 `http://localhost:8090` |

两个包都经过脱敏：不含任何账号、Cookie、登录态、题库 token、缓存或日志。敏感数据在你首次运行时本地生成并保存在 exe 同目录（或解压目录）的 `profiles/`、`web-data/` 中。请勿外传这些目录。

关闭服务：关闭对应的命令行窗口即可。

## 功能

### 平台登录
- 智慧树：APP 扫码登录
- 学习通：扫码或账密登录，成功后显示账号昵称，便于确认是否登对账号
- 智慧职教：浏览器登录后用 `localStorage.getItem('token')` 导入
- 多账号按 `profiles/<账号>/state/` 隔离，可单独刷新三平台登录态

### 课程
- 列表缓存到服务端，进页面秒开；「重新扫描」才联网更新
- 含章节进度、只看未完成两个筛选实时生效，不改动缓存
- 支持多选批量刷课
- 无视频任务的课程（纯题目/测验）不进课程列表，归入作业页

### 刷课
- 学习通按上游协议实现：渐进式心跳上报、rt 回退、403 恢复；多线程并发，线程数在设置中配置
- 智慧树按播放秒数上报；智慧职教按课件进度上报
- 总览页实时显示：总进度、当前课程进度、每路并发视频的已刷秒数 / 总时长
- 平台边界（请遵守，避免触发风控）：

| 平台 | 并发 | 倍速 | 说明 |
|---|---|---|---|
| 智慧树 | 1 | 可调（4x 实测稳定） | 播放器令牌互斥，多开会报 -10 |
| 智慧职教 | 2–4 | 1.0 | 上游无答题接口 |
| 学习通 | 4–8（可设置） | 1.0（界面锁定） | 按真实观看时长校验，倍速易触发风控 |

### 作业与题库
- 学习通章节里的题目（workid）与刷课进度分离，统一进作业页，不占用刷课进度
- 作业支持缓存、按平台/课程/只看未完成筛选、整行勾选、批量提交
- 题库（enncy）：查询先查本地缓存，未命中才联网；缓存去重、落盘、跨重启保留，跨端共享，避免重复扣次数
- 题库 token 在「设置 → 题库」中填写，不随发布包分发

### 设置与日志
- 设置全局生效，按平台分组：智慧树 / 智慧职教 / 学习通 / 通用 / 作业 / 题库
- 学习通与智慧职教倍速锁定 1.0，点击提示不能修改；智慧树线程数改动前二次确认
- 日志页提供「实时日志」与「全量日志」两种视图，全量日志落盘保留，含每个账号的登录、刷课、作业、课程扫描等全部动态，可按账号筛选

## 源码结构

| 目录 | 说明 |
|---|---|
| `web/` | Java Web 版（HttpServer + 内嵌前端），本轮功能主实现，v1.0.0 的 Java 包由此构建 |
| `web-go/` | Go Web 版（内嵌前端、单文件 exe），v1.0.0 的 Go 包由此构建 |
| `desktop/` | Kotlin + Compose Desktop 图形版，打包脚本 `打包.ps1` |
| `app/` | Python 历史实现，保留作参考与回归对照 |
| `upstream/` | 上游源码留档 submodule（zhs-multi、icve-multi） |
| `profiles/`、`web-data/` | 运行时数据（登录态、配置、缓存、日志），已 gitignore |

## 开发者构建

```powershell
# Java Web 版（JDK 21）
cd web
./gradlew test --no-daemon
./gradlew jar --no-daemon
# 产物：web/build/libs/CourseHubWeb-1.0.0.jar
# 运行：java -cp "CourseHubWeb.jar;lib\jsoup-1.18.3.jar" com.coursehub.web.WebServer . 8090

# Go Web 版
cd web-go
go test ./...
go build -o coursehub-web.exe .

# Kotlin 桌面版
cd desktop
./gradlew test --no-daemon
# 仓库根目录：.\打包.ps1
```

`打包.ps1` 会重建 `dist/app`、`dist/runtime` 和启动器，并保留 `dist/profiles/` 中的登录态；打包前不要删除 `dist/profiles`。

## 文档

- `HANDOFF.md`：交接状态、验证记录、已知风险
- `PROJECT.md`：目录结构与实现速查
- `全量测试报告.md`：Go Web 与 Kotlin 桌面端全量测试记录
- `web-go/三平台协议说明.md`：三平台接口与风控细节
- `docs/decision-saltui-stack.md`：桌面端技术选型背景
- `desktop/README.md`、`web/README.md`、`web-go/使用说明.txt`：各实现的使用说明

## 隐私

- 发布包已脱敏；账号、Cookie、题库 token、缓存、日志仅存于本地运行时目录
- 不要把 `profiles/`、`web-data/`、`shared/`、`question-bank.json` 提交或上传
- 题库 token 建议在程序设置页填写，不要写进源码或配置模板

## 许可

GPL-3.0。上游来源与许可见各实现目录中的 LICENSE/README；`app/backend/platforms/chaoxing/` 为上游 GPL 源码，导入改动保持最小化。
