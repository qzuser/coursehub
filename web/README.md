# CourseHub Web

把 CourseHub 从桌面工具升级成 Web 服务：REST API + Web 前端，整合三平台刷课内核，新增代理池、多账号、队列池、计划任务。

## 启动

```powershell
$env:JAVA_HOME='D:\Java\jdk-21'
$env:PATH="$env:JAVA_HOME\bin;$env:PATH"
cd 'D:\Docker\git clone\coursehub-web'
.\gradlew.bat runWeb --no-daemon
```

- 前端：http://localhost:8090
- 健康检查：http://localhost:8090/api/health
- 数据根：`D:\Docker\git clone\coursehub`（复用已有 profiles 登录态），运行数据在 `coursehub\web-data\`

## 架构

Java 21 + JDK 自带 `com.sun.net.httpserver`，零 Web 框架依赖。通过 Gradle sourceSet 直接复用 `coursehub/desktop/src/main/java` 的已验证后端（三平台协议 / Backend / Http / Json）。

```
src/main/java/com/coursehub/
  backend/...          ← 复用桌面版 Java 后端（zhs/icve/chaoxing）
  web/
    WebServer.java     ← HTTP 服务 + 全部 API 路由 + 静态前端
  web/module/
    ProxyPool.java     ← 代理池：CRUD/批量导入/TCP健康检查/轮询·随机·最少用策略/持久化
    AccountManager.java← 多账号：每档案独立 Backend，并发隔离，登录态
    TaskQueue.java     ← 队列池：固定并发、提交/取消/进度/历史
    Scheduler.java     ← 计划任务：cron(分时时日月周)/interval/once，触发投递队列
src/main/resources/web/
  index.html, app.js   ← 零依赖 SPA，koliten 风格（明暗主题/字重分级/圆角卡片/状态色）
```

## REST API

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | /api/health | 健康检查 |
| GET | /api/status | 登录态 + 队列/代理/计划统计 |
| GET | /api/courses?platform=zhs&deep=1&account= | 课程（deep=章节进度） |
| GET | /api/homework?platform=&account= | 作业扫描 |
| GET | /api/logs?since=N | 日志 |
| GET | /api/proxies | 代理列表 + 统计 |
| POST | /api/proxies/add / remove / import / check / strategy | 代理操作 |
| GET | /api/accounts | 账号列表 + 登录态 |
| POST | /api/accounts/create / switch | 账号操作 |
| GET | /api/tasks?status= / /api/tasks/get?id= | 队列任务 |
| POST | /api/tasks/submit / cancel | 提交/取消任务 |
| GET | /api/schedules | 计划列表 |
| POST | /api/schedules/create / remove / toggle | 计划操作 |
| POST | /api/logs/clear | 清空日志 |

提交任务：`POST /api/tasks/submit {"action":"brush","platform":"zhs","name":"刷课"}`，action 支持 `brush` / `scanHomework` / `scanCourses`。

## 新增功能（Web + 桌面同步）

- **多账号扫码登录**：账号页每个档案有「扫码」按钮，用智慧树 APP 扫码后登录态保存到该档案自己的 `profiles/<slug>/state/cookies.json`；也支持手动导入 Cookie。Web 顶栏可切换账号，课程/作业/刷课/计划都用选中的账号。
- **只看未完成**：课程页/作业页都有勾选框，过滤掉已完成的。
- **刷课真实现**：智慧树 `brush()` 从占位改为真实协议——videolist → prelearningNote → saveDatabaseIntervalTimeV2 推进度到 91%，含 -10 刷 token 重试、-12 停止、-9 终止。
- **计划任务按账号+课程**：计划页可指定平台、账号、课程（留空=全部），触发时用指定账号刷指定课程。
- **所有平台选项中文**：智慧树/智慧职教/学习通，不显示代号。

API 新增：`/api/qrlogin/start|poll|import|clear`、`/api/status?account=`、`/api/courses|homework?only_undone=1&account=`、`/api/tasks/submit` 支持 `account`/`keys`/`courseKey`/`only_undone`。

## 第二轮完善（刷课/作业全链路）

三平台刷课从占位改为真实执行：
- **智慧树**：videolist → queryStuyInfo（真实 watchState）→ prelearningNote → saveDatabaseIntervalTimeV2（encode_ev/watchPoint/token/courseInfo.courseId/uuid+zhs），91% 判定，-10 刷 token 重试/-12 停止/-9 终止。修复了"完成判定错把已完成当未完成导致 421"（单视频课 small.id=0，watchState 在 lesson 维度）。
- **学习通**：studentcourse 章节 → knowledge/cards（mArg）→ ananas/status 拿 dtoken → multimedia/log 上报（get_enc MD5 签名）。实测刷课 8/9 章节成功。
- **智慧职教**：getCellStudyList 课件 → course/studyRecord 逐段上报（明文 JSON，speed=100）。实测按主人要求删除了职教 cookie。
- **多账号**：扫码登录（QrLogin）保存各档案；刷课/作业/计划用选中账号；Web 顶栏账号选择器。
- **作业提交**：智慧树 CAS SSO → doHomework → enncy 题库查答案 → saveStudentAnswer → submit（含 require_all 门禁，一题没答案整份跳过）。
- **刷课参数自动适配**：BrushProfile 按平台给并发/倍速（智慧树 1 并发倍速可调、职教 2-4 并发倍速1、学习通 4-8 并发倍速1）。
- **UI**：选课页"全部课程"选项、作业按课程分组、课程筛选、只看未完成、平台中文显示。
- **Web 独有**：代理池、REST API、计划任务（按账号+课程）。

### 端到端测试（真实账号）
- 智慧树课程进度：23/23 正确识别为已完成（之前错显 0/23）
- 学习通刷课：8/9 章节上报成功
- 全部课程 API：23 门（智慧树2+学习通21），中文平台名
- 作业扫描：24 项未完成（按课程分组：大学生职业规划23、Python程序设计1）
- 作业提交流程：假 key 安全返回未找到

## 第三轮：多账号独立登录

- **三平台分开登录**：总览页选账号后，每个平台独立登录入口
  - 智慧树：二维码（QrLogin，含 status=2 过期重取二维码重试、pwd URL 编码）
  - 学习通：二维码（CxLogin，passport2 createqr + getauthstatus/v2 轮询）+ 账号密码（AES-128-CBC key=iv="u2oh6Vu^HWe4_AES" 加密 uname/password）
  - 智慧职教：token 导入（icve 本身无二维码 API，用户在浏览器 F12 执行 localStorage.getItem('token') 粘贴）
- **登录态按档案隔离**：智慧树→cookies.json，学习通→chaoxing_cookies.txt，职教→session.json，都在 profiles/<slug>/state/
- **课程页/作业页强制选账号**：页面内必须先选具体账号才查找，不再只靠右上角全局选择
- **总览页登录入口**：账号选择器 + 每平台「登录」按钮
- API：`/api/qrlogin/start`（带 platform）、`/api/login/poll`、`/api/login/password`、`/api/login/icve/token`

### 智慧树作业扫不出来的原因（诊断结论）
用 Python 原版交叉验证，同一份 cookie 的 `exam_sso_login()` 也报"CASTGC 已过期"——**是登录态真的过期，不是 Java 代码 bug**。视频刷课能用（study 域 cookie 有效期长），但作业域（studentexam）的 CASTGC 已失效。修复方式：重新扫码登录（扫码登录已修好支持过期重试）。

## 第四轮：登录态真实校验

- 账号状态从"文件存在即已登录"改为**三态**：`VALID`（有效）/ `EXPIRED`（已失效，需重新登录）/ `NONE`（未登录）
- 真实探测：
  - 智慧树：videolist 探视频域 + CAS 探 CASTGC（视频有效但 CASTGC 过期 → EXPIRED，正是之前"作业扫不出来"的根因）
  - 学习通：courselistdata 一次，看是否登录页
  - 职教：换票 + myCourse 一次
- 总览页加「验证所有账号状态」按钮：点击遍历所有账号 × 三平台，弹表格显示每格状态（有效绿/已失效红/未登录灰）
- API：`GET /api/accounts/verify`
- 实测结果：`default` 账号 → 智慧树 EXPIRED（CASTGC 过期）、职教 NONE、学习通 VALID

## 验证

- compileJava BUILD SUCCESSFUL（Web 与桌面都通过）
- 桌面版重新打包进 dist，jar 内确认含 QrLogin/QrLoginDialog/startQrLogin/pollQr/brushSelected 等新 class
- 全部 API 端点 200；扫码 start 返回真实二维码 PNG；账号按 slug 显示登录态；only_undone 过滤生效
- 刷课任务走真实协议（不再立刻空结束）；智慧树 cookie 已过期(401)，重新扫码后可验证真实进度推进
- 前端 Edge headless dump-dom 确认中文选项、账号选择器、服务在线都渲染
