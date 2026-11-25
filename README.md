# CourseHub（刷课中枢）

> 项目英文名 CourseHub，中文名「刷课中枢」。

智慧树（知到 / Hike / AI 智课）+ 智慧职教（icve）+ 学习通（超星）三平台的图形化刷课工具。

把原来两个终端项目合并成一个，界面用 tkinter 重写——双击就开，不再是黑框滚屏。

## 状态

**v0.6.0 — 三个平台合并完成（智慧树 + 智慧职教 + 学习通），全部功能图形化**

| 部分 | 状态 |
|---|---|
| 深色主题 + 五页导航（总览 / 课程 / 工具 / 设置 / 日志） | ✅ 完成 |
| 两个平台的后端代码合并进 `app/backend/platforms/` | ✅ 完成（26 个 py） |
| 配置统一到一份 `config.ini` | ✅ 完成（读写验证过） |
| 界面自检 `tools/check_ui.py` | ✅ 39 项全过 |
| 课程列表接真实后端 | ✅ 完成（异步加载，未登录会明确提示） |
| 扫码登录（智慧树二维码画在界面里 / 智慧职教粘 token） | ✅ 完成 |
| 开刷 + 实时进度 | ✅ 完成（console 输出导到日志面板） |
| PyInstaller 打包成单文件 exe | ✅ 完成（40.6 MB，双击即用） |

## 跑起来

**普通用户**：直接双击 `CourseHub.exe`（单文件，43 MB，不用装 Python、不用解压）
第一次启动会在 exe 旁边自动生成 `config.ini`、`state\`、`logs\`。

**开发**：

```bat
CourseHub.bat
```

或者：

```bat
..\.venv-zhs\Scripts\python.exe -m app
```

需要和 `D:\Docker\git clone\.venv-zhs` 这个 venv 配合（里面装了 zhs、httpx、pycryptodome）。

## 打包

```bat
tools\pack\build.bat
```

PyInstaller onefile + windowed，产物在 `dist\CourseHub.exe`（约 43 MB，带图标）。
用 `--collect-submodules app --collect-submodules zhs` 把两个包整个收进去——
zhs 里有不少动态 import，漏了就会在运行时报 `ModuleNotFoundError`。

## 自检

```bat
..\.venv-zhs\Scripts\python.exe tools\check_ui.py
```

会创建窗口（隐藏）然后逐项检查：主题、四页建成、页面切换、日志总线、配置读写、课程页勾选、设置页回填。

## 结构

```
coursehub/
  app/
    __main__.py          入口
    main.py
    backend/
      config.py          统一配置（读写 config.ini + state/secrets.ini）
      service.py         平台服务层：CourseRow + ZhsService / IcveService
      platforms/
        zhs/             智慧树（从 zhs-multi 整包搬来，16 个 py）
        icve/            智慧职教（从 icve-multi 整包搬来，10 个 py）
        chaoxing/        学习通（Samueli924/chaoxing 的 api/ + main.py + resource/）
        chaoxing_service.py  学习通的统一接口包装
    ui/
      theme.py           配色 + ttk 样式
      widgets.py         侧边栏 / 卡片 / 日志面板 / 进度行
      main_window.py     主窗口 + 页面容器
      pages/
        overview.py      总览：账号状态、平台进度、当前任务
        tools.py         工具：点验证码 / 体检 / 探测上报 / 做作业
        courses.py       课程：合并列表、勾选、开刷
        settings.py      设置：倍速 / 线程 / 题库 / 账号
        logs.py          日志：后端输出实时汇总
  tools/
    check_ui.py          界面自检
  config.ini
  state/                 登录态、secrets.ini（不进 git）
  logs/
```

## 为什么选 tkinter

这台机器上 pywebview / PyQt5 / PySide6 都没装，只有 tkinter 8.6（标准库）。

好处是打包成 exe 不用带 Qt 那一坨（PyQt5 单打包 80 MB+），坏处是没法做网页那种动效。
用 ttk 的 clam 主题 + 自定义配色可以做得像样，改主题只动 `theme.py` 一个文件。

## 界面自适应

窗口尺寸按屏幕可用空间算，不写死：

```
宽 = min(1280, 屏幕宽 - 24)
高 = min(840,  屏幕高 - 96)     ← 扣掉标题栏和任务栏
居中显示
最小尺寸 = min(860, 可用宽) x min(560, 可用高)
```

实测过的尺寸：

| 窗口 | 课程名那一列 | 设置页 | 说明文字换行 |
|---|---|---|---|
| 1440×900 | 693 px | 滚动条 | 760 |
| 1280×840 | 541 px | 滚动条 | 744 |
| 1280×672 | 539 px | 滚动条 | 744 |
| 1100×620 | 364 px | 滚动条 | 564 |
| 960×570 | 224 px | 滚动条 | 424 |
| 860×560 | 159 px | 滚动条 | 324 |

1366×768 的老笔记本可用高度只有 ~672，写死 740 会被裁掉底边——现在按屏幕算就没这个问题。

设置页和工具页套了 `ScrollFrame`：内容比窗口高时自动出竖向滚动条，
矮时把滚动条收起来。验证过 860×560 下滚到底「保存设置」按钮依然可见。
滚轮只在指针进入该区域时才接管（用 `<Enter>`/`<Leave>`，不是 `bind_all`）。

## 平台边界

三个平台的耐受度**完全相反**，别拿一套参数通吃。

| 平台 | 线程 | 倍速 | 说明 |
|---|---|---|---|
| 智慧树 | **1**（不能多开） | **1.5 ~ 4.0** | 怕并发怕到 2 路就报 `-10`；倍速随便提 |
| 智慧职教 | 2 ~ 4 | 1.0 | 能吃一点并发；倍速它对不上 |
| 学习通 | **4 ~ 8** | **1.0** | 并发随便开；倍速容易被判作弊 |

**为什么相反**：

- 智慧树按「播放秒数」上报，服务器另外按「账号 + 播放器令牌」做互斥
  → 多开必撞 `-10 疑是多窗口观看`，但倍速不影响它
- 学习通按**真实观看时长**校验，每个任务点是独立请求
  → 并发没问题，倍速会被当成异常

实测数据（智慧树）：

```
-j 1   65 分钟 0 次 -10、0 次 -12
-j 2   每 16.7 秒一次 -10，4 分钟升级成 -12
-j 4   5 分钟 52 次 -10

1.5 倍速  65 分钟 7 个视频，0 风控
4 倍速    13 分钟 13 个，0 风控
100 倍速  7 分钟 29 个，第 30 个要验证码
```

学习通的并发能开，是上游源码里就写着的（默认 `jobs=4`）；倍速的风险也是上游注释写的：
视频上报限流 `RateLimiter(2)` 并注明「上报进度极其容易卡验证码」。

这些数字在「设置」页顶部有一张表，绿色 = 吃得住，橙色 = 别碰。

## 许可

GPL-3.0。三个平台的后端分别来自：

| 平台 | 来源 | 许可 |
|---|---|---|
| 智慧树 | `zhs-multi`（本项目前身） | GPL-3.0 |
| 智慧职教 | `icve-multi`（本项目前身） | GPL-3.0 |
| 学习通 | [Samueli924/chaoxing](https://github.com/Samueli924/chaoxing) | GPL-3.0 |

`app/backend/platforms/chaoxing/api/` 与 `main.py` 保持上游原样，只把
`from api.x` 改成了相对导入；`resource_path()` 改成相对本文件定位。
