# CourseHub 技术校正：SaltUI 不是 Java 库

## 结论

SaltUI（Moriafly/SaltUI）是 **Kotlin + Compose Multiplatform** 组件库，官方没有 Java API，无法用 Java 直接调用。要用 SaltUI「完全重构界面」，唯一可行技术栈是 Kotlin + Compose Desktop；Java 仅能用于与刷课 Python 后端的桥接层，不能承载 SaltUI 界面。

## 已核实的依据（来自主人知识库）

- `2026-11-18 知识.md`：SaltUI 要求 Kotlin 2.4.20 + Compose Multiplatform 1.12.2，是 Kotlin/Compose 的库；"要引用它就必须换成 Kotlin 重写"。
- `2026-11-24 知识.md`：SaltUI HEAD `6606118d`，1263 提交，477 个 .kt，78,553 行，Apache-2.0；定位 Compose Multiplatform 的 UI 组件库。
- 本机参考项目 `C:\Users\admin\Desktop\全自动打靶\desktop\` 的桌面端是 `*.kt`，构建文件是 `build.gradle.kts`。

## 本机工具链现状

- Java：`javac 27.0.1` 可用；Gradle、kotlin 编译器未安装到 PATH。
- 可用 `gradlew` 从参考项目复制 wrapper 后，让 wrapper 自动下载 Gradle；Compose/SaltUI 依赖由 Gradle 解析。

## 执行决策

采用 Kotlin + Compose Desktop + SaltUI 完全重写六页 UI（总览/课程/作业/工具/设置/日志），Java 只做可选桥接。保留 Python 刷课后端并通过本地 API 桥接，避免重写已验证的刷课逻辑。
