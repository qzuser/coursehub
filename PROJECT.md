# CourseHub 项目结构速查

## 当前实现

| 目录 | 作用 | 主要入口 |
|---|---|---|
| `desktop/` | Kotlin + Compose Desktop + SaltUI 桌面端；`src/main/kotlin` 是 UI 和 AppState，`src/main/java` 是三平台后端 | `打包.ps1` → `dist/CourseHub.exe` |
| `web-go/` | Go 后端 + `go:embed` 内嵌 Web 前端；协议实现在 `internal/platform`，HTTP 服务在 `internal/web` | `go build -o coursehub-web.exe .` |

## 历史实现与留档

| 目录 | 作用 |
|---|---|
| `app/` | Python/tkinter 桌面端与三平台后端，保留用于参考和回归对照 |
| `web/` | Java Web（`HttpServer`）历史实现，保留用于参考 |
| `upstream/zhs-multi/`、`upstream/icve-multi/` | 上游源码留档 |

## 根目录文件

| 文件 | 作用 |
|---|---|
| `README.md` | 用户向总览、快速开始、平台边界 |
| `HANDOFF.md` | 交接状态、验证记录、已知风险、下一步 |
| `全量测试报告.md` | Go Web 端与 Kotlin 桌面端测试记录 |
| `docs/decision-saltui-stack.md` | 桌面端技术选型背景 |
| `打包.ps1` | 桌面端一键重建 `dist/`，保留 `dist/profiles/` |
| `config.ini`、`theme.txt`、`settings.json` | 本地配置；账号凭据和题库缓存不要提交 |

## 数据与产物

- 便携端数据根目录是 exe 所在目录：桌面端看 `dist/profiles/default/state/`，Go Web 端看 exe 同目录的 `profiles/`。
- `dist/`、`build/`、`*.exe`、日志文件、`profiles/`、题库缓存均按 `.gitignore` 排除。
- 根目录 `刷课中枢.exe` 是安装包；`dist/CourseHub.exe` 是桌面便携版；`web-go/coursehub-web.exe` 是 Go Web 单文件版。
