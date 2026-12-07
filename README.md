# CourseHub（刷课中枢）

智慧树（知到 / Hike / AI 智课）、智慧职教、学习通三平台刷课与作业工具。项目同时在两条当前实现线上演进：Kotlin 桌面端 + Go Web 端；Python 和 Java Web 版本作为历史实现保留。

## 当前实现

| 形态 | 源码 | 入口 | 说明 |
|---|---|---|---|
| Kotlin 桌面端 | `desktop/` | `打包.ps1` → `dist/CourseHub.exe` | Kotlin + Compose Desktop + SaltUI，六页图形界面；刷课协议由 Kotlin/Java 后端直接实现 |
| Go Web 端 | `web-go/` | `go build`，或双击 `web-go/coursehub-web.exe` | Go + 内嵌 Web 前端，单文件 exe；`http://localhost:8090` |
| Python 历史版 | `app/` | `CourseHub.bat` | tkinter 界面，三平台后端；保留作参考和回归对照 |
| Java Web 历史版 | `web/` | `web/启动Web服务.bat` | JDK `HttpServer` + Java 后端；保留作参考 |

仓库内另有两个 submodule（上游源码留档）：`upstream/zhs-multi/` 和 `upstream/icve-multi/`。

## 快速开始

普通用户使用打包产物：

- 桌面端：双击 `dist/CourseHub.exe`，安装包为根目录 `刷课中枢.exe`。
- Web 端：双击 `web-go/coursehub-web.exe`，浏览器打开 `http://localhost:8090`；关闭命令行窗口即停止服务。

开发者构建：

```powershell
# Kotlin 桌面端（JDK 21）
$env:JAVA_HOME = 'D:\Java\jdk-21'
$env:PATH = "$env:JAVA_HOME\bin;$env:PATH"
cd desktop
.\gradlew.bat run --no-daemon
.\gradlew.bat compileKotlin --no-daemon

# 重新生成 dist 和安装包（在仓库根目录运行）
cd ..
.\打包.ps1

# Go Web 端（Go 工具链）
cd web-go
go build -o coursehub-web.exe .
.\coursehub-web.exe
```

`打包.ps1` 会重建 `dist/app`、`dist/runtime` 和启动器，并保留 `dist/profiles/` 中的登录态。打包前不要删除 `dist/profiles`。

## 登录与数据

- 平台登录：智慧树 APP 扫码；学习通扫码或账密；智慧职教在浏览器登录后用 `localStorage.getItem('token')` 导入。
- 多账号数据按 `profiles/<账号>/state/` 隔离。
- 便携版数据根目录是 exe 所在目录。桌面端排查登录态看 `dist/profiles/default/state/`；Go Web 端看 `web-go/coursehub-web.exe` 同目录下的 `profiles/`。
- `theme.txt` 保存明暗主题选择；题库缓存和账号凭据不要提交到 Git。

## 平台边界

| 平台 | 并发 | 倍速 | 作业 |
|---|---|---|---|
| 智慧树 | 1，不能多开 | 可调，4x 实测稳定 | 可扫描并提交，有题库门禁 |
| 智慧职教 | 2 至 4 | 1.0 | 只能查看，上游无答题接口 |
| 学习通 | 4 至 8 | 1.0，倍速易触发风控 | 取决于题库配置，默认不实际作答 |

智慧树按播放秒数上报且对播放器令牌互斥，多开会报 `-10`；学习通按真实观看时长校验，能并发但不要提倍速。各端设置页也应保持这些约束。

## 文档与验证

- `HANDOFF.md`：当前交接状态、验证记录、已知风险和下一步。
- `PROJECT.md`：目录结构与当前/历史实现的速查索引。
- `全量测试报告.md`：Go Web 端和 Kotlin 桌面端的全量测试记录。
- `web-go/三平台协议说明.md`：三平台接口与风控细节。
- `docs/decision-saltui-stack.md`：桌面端技术选型背景。
- `desktop/README.md`、`web/README.md`、`web-go/使用说明.txt`：各实现的使用说明。

2026-12-01 已完成代码模块化：Kotlin 桌面端按页面拆分 UI 文件，Go Web 端拆分 API 路由、任务执行与映射逻辑，并补充 Go 路由测试。

## 许可

GPL-3.0。上游来源与许可见原实现目录中的 LICENSE/README；`app/backend/platforms/chaoxing/` 为上游 GPL 源码，导入改动应保持最小化。
