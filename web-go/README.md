# CourseHub Web · 刷课中枢（Go 单文件版）

一个**本机运行**的多平台刷课/Web 管控中枢。Go 编写，编译后是**单个 exe**，启动后自动打开 `http://localhost:8090` 的前端页面，数据全部落在本机 `profiles/` 目录，无需数据库。

支持平台：**智慧树（zhs）**、**智慧职教（icve）**、**学习通（chaoxing）**。

## 快速开始

```powershell
# 开发态：直接跑
go run .

# 编译便携版（产物 coursehub-web.exe，放到任意目录即可运行）
go build -o coursehub-web.exe .

# 编译后双击 exe，或命令行启动
.\coursehub-web.exe
```

启动后：

- 服务地址：`http://localhost:8090`（仅监听 `127.0.0.1`，带 CSRF 防护）
- 关闭控制台窗口即停止服务
- 数据根 = **exe 所在目录**（便携版解压即用）

## 功能

- **账号档案**：多账号隔离（`profiles/<slug>/`），可创建/切换/删除，登录态独立
- **登录**：账密登录（学习通 AES 加密）、二维码登录（智慧树 / 学习通）、智慧职教 token 导入
- **课程列表**：三平台统一课程模型，可选深度统计（章节视频进度）
- **刷课**：任务队列（并发 4）、进度回调、取消任务；学习通按 5 线程并发处理章节任务
- **作业**：扫描/做作业/题库答题提交（智慧树）；学习通章节检测题库提交
- **日志**：滚动日志（最近 500 条）、游标增量拉取
- **题库**：共享题库缓存 `question-bank.json`（enncy API + 本地缓存）

## 目录结构

```
coursehub-web-go/
├── main.go                     # 入口：确定数据根、启动 Web、开浏览器
├── go.mod                      # module coursehub，Go 1.23，零外部依赖
├── internal/
│   ├── core/                   # 无平台依赖的公共层
│   │   ├── http.go             # 轻量 HTTP 客户端（cookie jar / UA / 重定向）
│   │   ├── json.go             # JSON 解析 helpers（JObj/JArr/JStr/JNum/M）
│   │   ├── profiles.go         # 账号档案、课程/作业数据模型、登录态文件判定
│   │   ├── taskqueue.go        # 并发任务队列（submit/cancel/list/stats）
│   │   └── taskqueue_test.go
│   ├── platform/               # 各平台协议实现（重点：chaoxing.go）
│   │   ├── chaoxing.go         # 学习通：登录/课程/刷课/作业（协议见 docs/PROTOCOLS.md）
│   │   ├── zhs.go              # 智慧树主逻辑
│   │   ├── brush.go            # 智慧树刷课（videolist→prelearningNote→saveDatabaseIntervalTimeV2）
│   │   ├── homework.go         # 智慧树作业 + 题库（BankQuery / DoHomework）
│   │   ├── zhs_crypto.go       # 智慧树加密
│   │   ├── icve.go             # 智慧职教
│   │   ├── polymas.go / qrlogin.go
│   │   └── *_test.go
│   └── web/                    # Web 层
│       ├── server.go           # HTTP 路由 + CSRF + 任务执行
│       ├── adapter.go          # 平台实现注入（Wire）
│       ├── embed.go            # 前端静态资源 go:embed
│       └── web/                # 前端 index.html / app.js
├── profiles/<slug>/state/      # 运行时：cookie / token / 二维码
├── docs/
│   ├── DEVELOPMENT.md          # 开发手册
│   └── PROTOCOLS.md            # 已确认的平台协议（本地存档）
└── current.txt                 # 当前档案 slug
```

## 前端

前端是内嵌的单页（`internal/web/web/`），`go:embed` 打包进 exe，改前端后需重新 `go build`。

## 文档

- [开发手册](docs/DEVELOPMENT.md) — 架构、API、数据结构、扩展平台、调试
- [已确认协议](docs/PROTOCOLS.md) — 学习通等平台实测/源码确认的请求协议（本地存档）

## 构建与测试

```powershell
go build ./...
go test ./...
```

零外部依赖（仅 Go 标准库），`go mod` 无 require 项。

## 说明

本项目为本地个人工具。学习通协议细节来自 `chaoxing` 项目源码（`coursehub/app/backend/platforms/chaoxing/`）与实测验证，逐条记录在 [docs/PROTOCOLS.md](docs/PROTOCOLS.md)，便于后续维护时对照。
