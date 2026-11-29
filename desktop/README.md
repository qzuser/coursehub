# CourseHub Desktop（Kotlin + Compose + SaltUI）

## 技术栈

| 项 | 值 |
|---|---|
| 语言 | Kotlin 2.4.20（JVM） |
| UI | Compose Multiplatform 1.12.2（Desktop） |
| 组件库 | SaltUI 3.0.0（io.github.moriafly:salt-ui） |
| 构建 | Gradle 9.3.1（wrapper） |
| JDK | Java 21（`D:\Java\jdk-21`） |

> 说明：SaltUI 是 Kotlin/Compose 组件库，没有 Java API。要用 SaltUI 就必须用 Kotlin（跑在 JVM 上）。刷课逻辑继续由 Python 内核承担，本模块只重做界面。

## 六个页面

总览 / 课程 / 作业 / 工具 / 设置 / 日志。

设计对齐 koliten：字重表达层级、颜色只表达状态或交互；`T.c("key")` 语义色板；明暗双主题（顶栏圆形按钮切换，写入 `theme.txt`）。

## 构建

```powershell
$env:JAVA_HOME='D:\Java\jdk-21'
$env:PATH="$env:JAVA_HOME\bin;$env:PATH"
cd 'D:\Docker\git clone\coursehub\desktop'
.\gradlew.bat compileKotlin --no-daemon     # 编译检查
.\gradlew.bat run --no-daemon               # 直接运行
.\gradlew.bat packageExe --no-daemon        # 打 exe 安装包
```

## 关键约束（沿用 Python 版）

- 便携版用户数据在 exe 同目录的 `profiles\`，排查登录态看 `dist\profiles\default\state\`。
- `device_tag` 保持 `zhs`，不要改成 `auto`。
- 智慧树 `-j 1` 不并发、倍速 4x 稳；学习通能多线程、别提倍速。
- 题库 `requireAllAnswers=true` 时一题没答案整份不提交。
- 改完代码必须重新打包给用户，别只改源码。

## 当前进度

- [x] 项目骨架、Gradle wrapper、依赖解析
- [x] 设计系统（T.c 语义色、字重分级、PageHeader、明暗主题）
- [x] 六页 UI
- [x] 编译通过验证（compileKotlin BUILD SUCCESSFUL）
- [x] 运行验证（gradlew run，窗口正常渲染）
- [ ] 真实界面观感人眼确认（shots/01-overview.png）
- [ ] Python 内核桥接（列课程/作业/提交）——当前为示例数据
- [ ] 打 exe 包（packageExe）
