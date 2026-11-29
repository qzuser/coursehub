---

## 交接：CourseHub（刷课中枢）项目

### 1. 项目是什么

把三个刷课项目合并成一个 **tkinter 图形界面**应用，双击 exe 即用。

| 项 | 值 |
|---|---|
| 路径 | `D:\Docker\git clone\coursehub` |
| 交付物 | `dist\CourseHub.exe`（43 MB，单文件，双击即跑，不用装 Python） |
| 最新 commit | `40972ba v0.11.x` |
| Git 分支 | master，仓库干净（提交前确认） |
| venv | `D:\Docker\git clone\.venv-zhs`（Python 3.14） |

合并进来的三个平台（`app/backend/platforms/`）：
- `zhs/` — 智慧树（知到 / Hike / AI智课），来自 zhs-multi
- `icve/` — 智慧职教，来自 icve-multi
- `chaoxing/` — 学习通，**上游 GPL 源码** https://github.com/Samueli924/chaoxing，**不要改**

自检：`python tools/check_ui.py`（当前 **135 项全过**）
Lint：`python -m ruff check`（pyproject.toml 配了 F+B 规则）

### 2. 界面

六个页面：总览 / 课程 / **作业** / 工具 / 设置 / 日志。

设计照搬 `C:\Users\admin\Desktop\全自动打靶` 的 **koliten（Compose Desktop + Salt UI）** 版本：
- 原则："表面划分区域，字重表达层级，颜色只表达状态或交互"
- PageHeader（大标题+副标题+状态药丸+圆形图标按钮）、明暗双主题（点顶栏 ◐ 切换，记在 `theme.txt`）
- 主题 API 是 `T.c("key")`，不是 `T.BG`；换肤靠 role 标记 + `apply_tree`

### 3. 关键机制（别踩回去的坑）

- **多账号**：`profiles/<账号>/` 各自一套 config/state/logs。`config.py` 里路径全是**函数**（`config_path()` 等），不能退回常量——`from .config import CONFIG_PATH` 会绑死导致切账号写错目录。
- **exe 是便携版**：`ROOT = exe 所在目录`。用户数据实际在 `coursehub\dist\profiles\`，**不在源码目录的 `profiles\`**。排查登录态先看 `dist\profiles\default\state\`。
- **跨平台线程**：tkinter 非线程安全。子线程只往 `queue.Queue` 丢，主线程 `after(80ms)` drain。**任何**控件操作（连 `StringVar.get()`、`self.app.log()`）都不能在子线程做。
- **`RoundButton(width=N)` 是字符数不是像素**。
- **ttk.Scrollbar 不认 `width` 参数**。
- **`device_tag` 必须留 `zhs`**，改 `auto` 会让智慧树报 `-1`。
- **智慧树**：怕并发不怕倍速（`-j 1` 干净，`-j 2` 每 17 秒一个 `-10`；倍速 4x 稳，100x 跑 29 个后要验证码）。
- **学习通**：反过来——能多线程，别提倍速。
- **题库**：enncy，token 在 `state/secrets.ini`（`d3e4...`），带 SQLite 本地备份 `question_bank.db`（查过的不重复扣次数）。`require_all=true` 时有一题没答案整份不提交。

### 4. 平台能力边界（已确认）

| 平台 | 列课程 | 作业进度 | 能做题 |
|---|---|---|---|
| 智慧树 | ✅ | ✅ | ✅ 题库门禁 |
| 智慧职教 | ✅ | ✅ | ❌ 上游没有答题接口 |
| 学习通 | ✅ | ✅ | ⚠️ 取决于 Tiku 配置，上游默认 `return SUCCESS`（等于不做） |

### 5. 验证到哪一步了

**验证过**：
- 三平台登录态、列课程（学习通 21 门 / 职教 5 门 / 智慧树 2 门）
- 智慧树作业扫描（大学生职业生涯规划 6 份未提交）
- 题库查询与本地缓存（命中 3/3，第二次走缓存）
- 作业页进度回调（1/4 → 4/4）
- exe 干净目录启动、自动生成 profiles/logs、无 crash.log
- 135 项自检、ruff 全过

**没验证**：
- **真提交作业**：上次卡在 `exam_sso_login()` 失败（CASTGC 过期，隔了约 20 小时）。重新扫码后要重试。
- 三个平台的完整刷课流程没跑过（只验证了列课程和代码路径）。
- 界面"好不好看"——我看不了图，需要人眼确认（`dist/shots/koliten-*.png` 有 7 张截图）。

### 6. 下一步建议

1. 若用户已重新扫码：先 `python -c "..."` 验证 `exam_sso_login()`，再点作业页「开始做作业」（会真提交）。
2. 每次改完代码**必须重新打包** exe（用户会直接双击 exe 看效果，改源码不打包等于没改）。打包命令：
```
pyinstaller --noconfirm --clean --onefile --windowed --name CourseHub --icon tools\pack\app.ico --paths . --collect-submodules app --collect-submodules zhs --hidden-import app --add-data "app\backend\platforms\chaoxing\resource;resource" tools\pack\entry.py
```
打包前**别删 `dist\profiles`**（登录态在里面），打包后确认还在。

### 7. 用户偏好

- 长任务要在**可见前台窗口**跑，不要后台重定向藏输出。
- 改完代码要同步更新 exe。
- 回复用简体中文，直接、别绕弯。
