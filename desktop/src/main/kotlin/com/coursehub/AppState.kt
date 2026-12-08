package com.coursehub

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.coursehub.backend.core.Backend
import com.coursehub.backend.core.CourseRow
import com.coursehub.backend.core.QrLogin
import com.coursehub.backend.core.CxLogin
import com.coursehub.model.Course
import com.coursehub.model.Homework
import com.coursehub.model.Section
import com.coursehub.model.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.nio.charset.StandardCharsets
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/** 单一应用状态：页面导航、主题、设置、日志、Java 后端直连。 */
class AppState {
    val backend: Backend by lazy {
        Backend(rootDir().toPath()) { level, msg -> log(level, msg) }
    }
    /** 每账号独立 Backend（刷课/作业用选中账号，互不干扰）。 */
    private val accountBackends = java.util.concurrent.ConcurrentHashMap<String, Backend>()
    val qrLogin: QrLogin by lazy { QrLogin(backend) }
    val cxLogin: CxLogin by lazy { CxLogin(backend) }
    // SupervisorJob：单个异步任务异常不会取消其余 UI 刷新
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    /** 刷新代数：切档案/操作账号后，旧刷新结果不得覆盖新账号数据。 */
    private val refreshGeneration = java.util.concurrent.atomic.AtomicLong(0)

    var section by mutableStateOf(Section.OVERVIEW)
    var darkTheme by mutableStateOf(true)
    var settings by mutableStateOf(Settings())
    private val logLock = Any()
    var logs by mutableStateOf(listOf<LogLine>())
    var toast by mutableStateOf<String?>(null)
    var backendStatus by mutableStateOf("就绪")
    var busy by mutableStateOf(false)

    /** 可视化任务进度：刷课/作业回调只写日志，这里同步维护 UI 可读状态。 */
    data class TaskProgress(
        val kind: String = "",        // "brush" / "homework" / ""
        val running: Boolean = false,
        val taskName: String = "",
        val detail: String = "",
        val coursePct: Int = 0,
        val doneCount: Int = 0,
        val totalCount: Int = 0,
        val courseIndex: Int = 0,
        val courseTotal: Int = 0,
        val overallPct: Int = 0
    )
    var taskProgress by mutableStateOf(TaskProgress())

    // 真实数据
    var loginZhS by mutableStateOf(false)
    var loginIcve by mutableStateOf(false)
    var loginCx by mutableStateOf(false)
    /** 每个档案的三平台登录态，UI 按 slug 取，避免卡片间串号。 */
    var loginFlags by mutableStateOf<Map<String, LoginFlags>>(emptyMap())
    var courses by mutableStateOf(listOf<Course>())
    var coursesLoading by mutableStateOf(false)
    var selectedCourses by mutableStateOf(setOf<String>())   // platformKey 集合

    var homework by mutableStateOf(listOf<Homework>())
    var homeworkLoading by mutableStateOf(false)
    var selectedHomework by mutableStateOf(setOf<String>())

    // 档案（多账号）
    var profiles by mutableStateOf(listOf<Pair<String, String>>()) // slug to displayName
    var currentProfile by mutableStateOf("default")
    var selectedProfile by mutableStateOf("")   // 空=当前档案；刷课/作业用这个账号

    private val logTime = DateTimeFormatter.ofPattern("HH:mm:ss")

    fun navigate(section: Section) {
        this.section = section
    }

    fun toggleTheme() {
        darkTheme = !darkTheme
        rootDir().resolve("theme.txt").writeText(if (darkTheme) "dark" else "light", StandardCharsets.UTF_8)
    }

    /** 自动检查更新当前只保存偏好，没有后台检查器可消费。 */
    private fun applyAutoUpdateSetting(enabled: Boolean) {
        log("info", "自动检查更新已" + (if (enabled) "开启" else "关闭") + "（当前版本未启用后台检查器）")
    }

    fun log(level: String, message: String) {
        val line = LogLine(logTime.format(LocalDateTime.now()), level, message)
        synchronized(logLock) {
            logs = (logs + line).takeLast(600)
        }
    }

    fun showToast(message: String) {
        toast = message
    }

    fun clearToast() {
        toast = null
    }

    fun updateSettings(transform: (Settings) -> Settings) {
        val previous = settings
        val next = transform(previous)
        settings = next
        saveSettings()
        applySettingsToBackend(previous, next)
    }

    /** 把设置页改动同步到当前操作档案的 config.ini（固定 slug，避免读 current.txt 串号）。 */
    private fun applySettingsToBackend(previous: Settings, next: Settings) {
        val targetSlug = selectedProfile.ifBlank { currentProfile }
        scope.launch(Dispatchers.IO) {
            try {
                val fixedBackend = Backend(rootDir().toPath(), { level, msg -> log(level, msg) }, targetSlug)
                val cfg = runCatching { fixedBackend.config() }.getOrNull()
                    ?: run { log("err", "设置同步失败：无法读取档案 $targetSlug 的配置"); return@launch }
                runCatching {
                    if (previous.requireAllAnswers != next.requireAllAnswers) {
                        cfg.set("homework", "require_all", next.requireAllAnswers.toString())
                    }
                    if (previous.tikuEnabled != next.tikuEnabled) {
                        cfg.set("question_bank", "enabled", next.tikuEnabled.toString())
                    }
                    if (previous.zhsThreads != next.zhsThreads) {
                        cfg.set("plats", "zhs_jobs", next.zhsThreads.coerceIn(1, 1).toString())
                    }
                    if (previous.zhsSpeed != next.zhsSpeed) {
                        cfg.set("plats", "zhs_speed", next.zhsSpeed.coerceIn(1, 100).toString())
                    }
                    if (previous.cxThreads != next.cxThreads) {
                        cfg.set("plats", "chaoxing_jobs", next.cxThreads.coerceIn(4, 8).toString())
                    }
                    if (previous.deviceTag != next.deviceTag) {
                        cfg.set("stealth", "device_tag", next.deviceTag)
                    }
                    if (previous.autoUpdate != next.autoUpdate) {
                        launch(Dispatchers.Main) { applyAutoUpdateSetting(next.autoUpdate) }
                    }
                }.onFailure { log("err", "设置同步到后端失败：${it.message}") }
            } finally {
                // 即使中途 return / 异常也必须清掉服务缓存和账号后端。
                accountBackends.clear()
                backend.clearServiceCache()
            }
        }
    }

    fun load() {
        val root = rootDir()
        val theme = runCatching { root.resolve("theme.txt").readText(StandardCharsets.UTF_8).trim() }
            .getOrDefault("dark")
        darkTheme = theme != "light"
        settings = runCatching {
            val text = root.resolve("settings.json").readText(StandardCharsets.UTF_8)
            decodeSettings(text)
        }.getOrDefault(Settings())
        backendStatus = "就绪"
        refreshProfiles()
        backend.log("info", "CourseHub 桌面端已就绪（Java 后端直连）")
        refreshLogin()
        refreshCourses()
    }

    /** 读档案列表 + 当前档案。 */
    fun refreshProfiles() {
        scope.launch(Dispatchers.IO) {
            val list = runCatching { backend.listProfiles() }.getOrDefault(emptyList())
                .map { it[0] to it[1] }
            val cur = runCatching { backend.currentProfile() }.getOrDefault("default")
            launch(Dispatchers.Main) {
                profiles = list
                currentProfile = cur
            }
        }
    }

    /** 切档案后清掉上一个账号的勾选/数据，防止误操作。 */
    private fun resetProfileScopedData() {
        selectedCourses = emptySet()
        selectedHomework = emptySet()
        courses = emptyList()
        homework = emptyList()
        coursesLoading = false
        homeworkLoading = false
    }

    /** 切换刷课/作业操作账号：先递增代数，避免旧账号的异步刷新覆盖新账号。 */
    fun selectProfile(slug: String) {
        if (selectedProfile == slug) return
        refreshGeneration.incrementAndGet()
        selectedProfile = slug
        resetProfileScopedData()
        accountBackends.clear()
        dataSlug = selectedProfile.ifBlank { currentProfile }
    }

    /** 切换档案并重新加载登录态与课程。 */
    fun switchProfile(slug: String) {
        scope.launch(Dispatchers.IO) {
            val ok = runCatching { backend.switchProfile(slug) }
                .onFailure { log("err", "切换档案失败：${it.message}") }.isSuccess
            launch(Dispatchers.Main) {
                if (ok) {
                    selectProfile(slug)
                    currentProfile = slug
                    settings = settings.copy(profile = slug)
                    saveSettings()
                    showToast("已切换到档案：${profiles.firstOrNull { it.first == slug }?.second ?: slug}")
                    refreshProfiles()
                    refreshLogin()
                    refreshCourses()
                } else {
                    showToast("切换档案失败")
                }
            }
        }
    }

    /** 新建档案。 */
    fun createProfile(name: String) {
        scope.launch(Dispatchers.IO) {
            val slug = runCatching { backend.createProfile(name).slug() }.getOrNull()
            launch(Dispatchers.Main) {
                if (slug != null) {
                    showToast("已新建档案：$name")
                    refreshGeneration.incrementAndGet()
                    resetProfileScopedData()
                    accountBackends.clear()
                    refreshProfiles()
                    refreshLogin()
                    refreshCourses()
                } else {
                    showToast("新建档案失败")
                }
            }
        }
    }

    /** 刷课/作业使用的 Backend：选中账号优先，固定到该档案不读全局 current.txt。 */
    private fun activeBackend(): Backend = accountBackend(selectedProfile.ifBlank { currentProfile })

    /** 取固定 slug 的账号 Backend（缓存复用）。 */
    private fun accountBackend(slug: String): Backend =
        accountBackends.getOrPut(slug) {
            Backend(rootDir().toPath(), { level, msg -> log(level, msg) }, slug)
        }

    /** 扫码登录（智慧树，兼容现有 UI 调用）。 */
    fun startQrLogin(slug: String, onResult: (String, String?) -> Unit) = startQrLogin(slug, "zhs", onResult)

    /** 扫码登录：platform=zhs/chaoxing，返回 sessionId 与二维码 base64。 */
    fun startQrLogin(slug: String, platform: String, onResult: (String, String?) -> Unit) {
        scope.launch(Dispatchers.IO) {
            val pair = try {
                if (platform == "chaoxing") {
                    val s = cxLogin.startQr(slug); Pair(s.id, s.qrBase64)
                } else {
                    val s = qrLogin.start(slug); Pair(s.id, s.qrBase64)
                }
            } catch (e: Exception) { null }
            launch(Dispatchers.Main) {
                if (pair != null && !pair.second.isNullOrBlank()) {
                    onResult(pair.first, pair.second)
                    log("info", "二维码已生成，请扫码（$platform）")
                } else {
                    onResult("", null)
                    showToast("二维码生成失败")
                    log("err", "二维码生成失败（$platform）：返回内容为空")
                }
            }
        }
    }

    /** 取消正在进行的扫码会话（关闭二维码弹窗/切换账号时调用）。 */
    fun cancelQr(sessionId: String, platform: String = "zhs") {
        if (sessionId.isBlank()) return
        try {
            if (platform == "chaoxing") cxLogin.cancel(sessionId) else qrLogin.cancel(sessionId)
        } catch (e: Exception) {
            log("warn", "取消扫码会话失败：${e.message}")
        }
    }

    /** 轮询扫码状态（智慧树，兼容现有 UI 调用）。 */
    fun pollQr(sessionId: String, onState: (String, String) -> Unit) = pollQr(sessionId, "zhs", onState)

    /** 轮询扫码状态；platform=zhs/chaoxing。 */
    fun pollQr(sessionId: String, platform: String, onState: (String, String) -> Unit) {
        scope.launch(Dispatchers.IO) {
            val st: String
            val msg: String
            if (platform == "chaoxing") {
                val s = cxLogin.poll(sessionId); st = s?.state ?: "failed"; msg = s?.message ?: ""
            } else {
                val s = qrLogin.poll(sessionId); st = s?.state ?: "failed"; msg = s?.message ?: ""
            }
            launch(Dispatchers.Main) {
                onState(st, msg)
                if (st == "success") {
                    log("ok", "扫码登录成功：$sessionId")
                    val slug = sessions_slug_of(sessionId)
                    loginFlags = loginFlags - slug
                    refreshGeneration.incrementAndGet()
                    // 登录成功立即重读该档案登录态并回写缓存，避免 UI 仍显示未登录
                    if (slug.isNotBlank()) refreshLoginFor(slug)
                    refreshProfiles()
                }
            }
        }
    }

    /** poll 成功后让对应 slug 的缓存登录态失效（从 session 反查 slug）。 */
    private fun sessions_slug_of(sessionId: String): String = try {
        (if (sessionId.startsWith("CXQ")) cxLogin.poll(sessionId)?.slug
        else qrLogin.poll(sessionId)?.slug) ?: ""
    } catch (e: Exception) { "" }

    /** 学习通账号密码登录。 */
    fun loginCxPassword(slug: String, user: String, pass: String, onResult: (Boolean, String) -> Unit) {
        scope.launch(Dispatchers.IO) {
            val r = try { cxLogin.loginPassword(slug, user, pass) } catch (e: Exception) { mapOf("ok" to false, "message" to e.message) }
            launch(Dispatchers.Main) {
                val ok = r["ok"] == true
                onResult(ok, r["message"]?.toString() ?: "")
                if (ok) {
                    accountBackends.remove(slug)
                    loginFlags = loginFlags - slug
                    refreshGeneration.incrementAndGet()
                    refreshLoginFor(slug)   // 立即重读登录态，避免 UI 仍显示未登录
                    refreshProfiles()
                }
            }
        }
    }

    /** 智慧职教 token 导入（浏览器 localStorage 的 token）。 */
    fun loginIcveToken(slug: String, token: String): String {
        return try {
            val dir = rootDir().resolve("profiles").resolve(slug).resolve("state")
            dir.mkdirs()
            // 用 Json 构造，正确转义引号、反斜杠、换行，避免损坏 JSON。
            val json = buildJsonObject {
                put("sso_token", token.trim().trim('"'))
                put("saved_at", System.currentTimeMillis())
            }.toString()
            java.io.File(dir, "session.json").writeText(json, StandardCharsets.UTF_8)
            accountBackends.remove(slug)
            loginFlags = loginFlags - slug
            refreshGeneration.incrementAndGet()
            refreshLogin()
            log("ok", "智慧职教 token 已保存：$slug")
            "ok"
        } catch (e: Exception) { "失败：${e.message}" }
    }

    /** 清除指定档案某平台的登录态文件，并让该档案的 Backend 重建、重读登录态。 */
    fun clearLogin(slug: String, platform: String) {
        val stateDir = rootDir().resolve("profiles").resolve(slug).resolve("state")
        when (platform) {
            "zhs" -> {
                File(stateDir, "cookies.json").delete()
            }
            "chaoxing" -> {
                File(stateDir, "chaoxing_cookies.txt").delete()
                File(stateDir, "qrcode_cx.png").delete()
            }
            "icve" -> {
                File(stateDir, "session.json").delete()
                File(stateDir, "mooc_token.json").delete()
                clearIcveAuthTokens(slug)
            }
        }
        accountBackends.remove(slug)
        loginFlags = loginFlags - slug
        refreshGeneration.incrementAndGet()
        refreshProfiles()
        refreshLogin()
        showToast("已清除 $platform 登录态")
        log("ok", "已清除档案 $slug 的 $platform 登录态")
    }

    /** 只把 config.ini [auth] 段内的 token/sso_token 置空，不动其他段（尤其 [question_bank]）。 */
    private fun clearIcveAuthTokens(slug: String) {
        try {
            val path = File(rootDir(), "profiles${File.separator}$slug${File.separator}config.ini").toPath()
            if (!File(path.toString()).exists()) return
            val cfg = com.coursehub.backend.core.Config(path)
            cfg.set("auth", "token", "")
            cfg.set("auth", "sso_token", "")
        } catch (e: Exception) {
            log("err", "清除 config.ini [auth] token 失败：${e.message}")
        }
    }

    /** 验证所有档案的三平台登录态，结果主线程回调。 */
    fun verifyAllAccounts(onResult: (List<Map<String,String>>) -> Unit) {
        scope.launch(Dispatchers.IO) {
            val result = try {
                backend.verifyAllAccounts().map { row ->
                    row.mapValues { (_, v) -> v?.toString() ?: "NONE" }
                }
            } catch (e: java.io.IOException) {
                log("err", "验证账号状态失败：${e.message}")
                emptyList()
            }
            launch(Dispatchers.Main) { onResult(result) }
        }
    }

    /** 读三平台登录态：一次锁定 slug/backend，按 slug 存标志；代际不符则丢弃旧结果。 */
    fun refreshLogin() = refreshLoginFor(selectedProfile.ifBlank { currentProfile })

    /** 读取指定档案的登录态，结果按 slug 存入 loginFlags。 */
    fun refreshLoginFor(slug: String) {
        val generation = refreshGeneration.get()
        scope.launch(Dispatchers.IO) {
            val st = runCatching { accountBackend(slug).loginStatus() }.getOrNull()
            if (generation != refreshGeneration.get()) return@launch
            launch(Dispatchers.Main) {
                if (st != null) {
                    val flags = LoginFlags(st.zhs(), st.icve(), st.chaoxing())
                    loginFlags = loginFlags + (slug to flags)
                    // 兼容旧 UI 的全局标志：仅当刷新的是当前操作账号时更新
                    if (slug == selectedProfile.ifBlank { currentProfile }) {
                        loginZhS = flags.zhs; loginIcve = flags.icve; loginCx = flags.cx
                    }
                    log("info", "登录态（$slug）：智慧树=${yn(flags.zhs)} 职教=${yn(flags.icve)} 学习通=${yn(flags.cx)}")
                } else {
                    backendStatus = "读取登录态失败：$slug"
                }
            }
        }
    }

    /** 当前 profile-scoped 数据所属的 slug；变化时清空勾选，防止跨账号误操作。 */
    private var dataSlug: String = ""
    private fun ensureDataSlug() {
        val effective = selectedProfile.ifBlank { currentProfile }
        if (dataSlug.isNotEmpty() && dataSlug != effective) {
            refreshGeneration.incrementAndGet()
            resetProfileScopedData()
            accountBackends.clear()
        }
        dataSlug = effective
    }

    /** 异步拉三平台课程 + 详情（deep=true 自动获取章节/进度）。 */
    fun refreshCourses() {
        ensureDataSlug()
        val generation = refreshGeneration.get()
        val slug = selectedProfile.ifBlank { currentProfile }
        val target = activeBackend()   // 循环外只解析一次，切账号不会混用
        coursesLoading = true
        scope.launch(Dispatchers.IO) {
            val all = mutableListOf<Course>()
            var failed = 0
            for (plat in listOf("zhs", "icve", "chaoxing")) {
                try {
                    val rows = target.courses(plat, true)   // deep：拉真实详情
                    rows.forEach { all += it.toCourse() }
                } catch (e: Exception) {
                    failed++
                    log("err", "${plat} 课程读取失败：${e.message}")
                }
            }
            launch(Dispatchers.Main) {
                if (generation != refreshGeneration.get()) return@launch
                courses = all
                coursesLoading = false
                backendStatus = if (failed == 0) "就绪" else "课程读取失败（$failed 个平台）"
                selectedCourses = selectedCourses.filter { key -> all.any { it.key == key } }.toSet()
                log("ok", "课程加载完成（$slug），共 ${all.size} 门（含章节进度）")
            }
        }
    }

    private fun CourseRow.toCourse(): Course {
        val plat = when (this.platform()) {
            "zhs" -> "智慧树"; "icve" -> "智慧职教"; "chaoxing" -> "学习通"; else -> this.platform()
        }
        return Course(
            platform = plat,
            name = this.name(),
            teacher = this.status().ifBlank { "-" },
            progress = this.done(),
            total = this.total(),
            key = "${this.platform()}:${this.key()}",
            platformKey = this.key()
        )
    }

    // ---- 课程勾选 ----
    fun toggleCourse(key: String) {
        selectedCourses = if (key in selectedCourses) selectedCourses - key else selectedCourses + key
    }
    fun selectAllCourses(keys: List<String>) {
        selectedCourses = if (keys.all { it in selectedCourses }) setOf() else keys.toSet()
    }

    /** 刷选中的课程。 */
    fun brushSelected() {
        ensureDataSlug()
        val picked = courses.filter { it.key in selectedCourses }
        if (picked.isEmpty()) { showToast("请先勾选要刷的课程"); return }
        busy = true
        taskProgress = TaskProgress(kind = "brush", running = true, courseTotal = picked.size,
            overallPct = 0, courseIndex = 0, taskName = "准备中…")
        showToast("开始刷 ${picked.size} 门课，进度见日志页与进度面板")
        log("warn", "刷课启动：${picked.joinToString("、") { it.name }}")
        scope.launch(Dispatchers.IO) {
            val b = activeBackend()
            val progressRegex = Regex("(\\d+)\\s*/\\s*(\\d+)")
            for ((idx, c) in picked.withIndex()) {
                val ci = idx + 1
                launch(Dispatchers.Main) {
                    taskProgress = taskProgress.copy(courseIndex = ci, courseTotal = picked.size,
                        taskName = c.name, detail = "", coursePct = 0, overallPct = 0)
                }
                try {
                    val plat = when (c.platform) {
                        "智慧树" -> "zhs"; "智慧职教" -> "icve"; "学习通" -> "chaoxing"; else -> "zhs"
                    }
                    val row = b.courses(plat, false).firstOrNull { it.key() == c.platformKey }
                    if (row == null) { log("err", "找不到课程：${c.name}"); continue }
                    b.brush(plat, listOf(row)) { name, pct, detail ->
                        log("info", "[$name] ${pct.toInt()}% $detail")
                        val m = progressRegex.find(detail)
                        val done = m?.groupValues?.getOrNull(1)?.toIntOrNull()
                        val total = m?.groupValues?.getOrNull(2)?.toIntOrNull()
                        launch(Dispatchers.Main) {
                            val prev = taskProgress
                            val cp = pct.toInt().coerceIn(0, 100)
                            val d = if (done != null && total != null) done else prev.doneCount
                            val t = if (done != null && total != null) total else prev.totalCount
                            val overall = if (prev.courseTotal > 0)
                                (((prev.courseIndex - 1) * 100 + cp) / prev.courseTotal).coerceIn(0, 100)
                            else 0
                            taskProgress = prev.copy(
                                kind = "brush", running = true,
                                taskName = if (name.isNotBlank()) name else prev.taskName,
                                detail = detail, coursePct = cp,
                                doneCount = d, totalCount = t,
                                courseIndex = if (prev.courseIndex > 0) prev.courseIndex else ci,
                                courseTotal = prev.courseTotal, overallPct = overall
                            )
                        }
                    }
                } catch (e: Exception) {
                    log("err", "刷 ${c.name} 失败：${e.message}")
                }
            }
            launch(Dispatchers.Main) {
                busy = false
                taskProgress = taskProgress.copy(running = false, overallPct = 100)
                showToast("刷课流程结束")
            }
        }
    }

    // ---- 作业勾选 + 扫描/提交 ----
    fun toggleHomework(key: String) {
        selectedHomework = if (key in selectedHomework) selectedHomework - key else selectedHomework + key
    }
    fun selectAllHomework(keys: List<String>) {
        selectedHomework = if (keys.all { it in selectedHomework }) setOf() else keys.toSet()
    }

    /** 扫描三平台作业进度。 */
    fun scanHomework() {
        ensureDataSlug()
        homeworkLoading = true
        scope.launch(Dispatchers.IO) {
            val result = runCatching { activeBackend().homework("") }
            val items = result.getOrDefault(emptyList())
            launch(Dispatchers.Main) {
                homework = items.map { h ->
                    Homework(
                        platform = when (h.platform()) {
                            "zhs" -> "智慧树"; "icve" -> "智慧职教"; "chaoxing" -> "学习通"; else -> h.platform()
                        },
                        courseName = h.course(),
                        title = h.name(),
                        total = 1,
                        submitted = if (h.state().contains("完成")) 1 else 0,
                        state = h.state(),
                        key = h.key(),
                        courseIndex = h.courseIndex()
                    )
                }
                homeworkLoading = false
                selectedHomework = selectedHomework.filter { key -> homework.any { it.key == key } }.toSet()
                result.onFailure { backendStatus = "作业扫描失败：${it.message}" }
                showToast("作业扫描完成，共 ${homework.size} 项")
                log("ok", "作业扫描：${homework.size} 项")
            }
        }
    }

    /** 做勾选的作业（真提交）。 */
    fun doSelectedHomework() {
        ensureDataSlug()
        val picked = homework.filter { it.key in selectedHomework }
        if (picked.isEmpty()) { showToast("请先勾选要做的作业"); return }
        busy = true
        taskProgress = TaskProgress(kind = "homework", running = true, courseTotal = picked.size,
            overallPct = 0, courseIndex = 0, taskName = "准备中…")
        showToast("开始做 ${picked.size} 份作业，进度见日志页与进度面板")
        log("warn", "作业提交启动：${picked.joinToString("、") { it.title }}")
        scope.launch(Dispatchers.IO) {
            val progressRegex = Regex("(\\d+)\\s*/\\s*(\\d+)")
            try {
                activeBackend().doHomework(picked.map { it.key }) { name, pct, detail ->
                    log("info", "[$name] ${pct.toInt()}% $detail")
                    val m = progressRegex.find(detail)
                    val done = m?.groupValues?.getOrNull(1)?.toIntOrNull()
                    val total = m?.groupValues?.getOrNull(2)?.toIntOrNull()
                    launch(Dispatchers.Main) {
                        val prev = taskProgress
                        val cp = pct.toInt().coerceIn(0, 100)
                        val d = if (done != null && total != null) done else prev.doneCount
                        val t = if (done != null && total != null) total else prev.totalCount
                        // name 可能对应课程名或作业标题，尝试匹配以推进课程索引
                        val matched = picked.indexOfFirst { it.title == name || it.courseName == name || it.key == name }
                        val ci = if (matched >= 0) matched + 1 else if (prev.courseIndex > 0) prev.courseIndex else 1
                        val overall = if (prev.courseTotal > 0)
                            (((ci - 1) * 100 + cp) / prev.courseTotal).coerceIn(0, 100)
                        else 0
                        taskProgress = prev.copy(
                            kind = "homework", running = true,
                            taskName = if (name.isNotBlank()) name else prev.taskName,
                            detail = detail, coursePct = cp,
                            doneCount = d, totalCount = t,
                            courseIndex = ci, courseTotal = prev.courseTotal, overallPct = overall
                        )
                    }
                }
            } catch (e: Exception) {
                log("err", "作业提交失败：${e.message}")
            }
            launch(Dispatchers.Main) {
                busy = false
                taskProgress = taskProgress.copy(running = false, overallPct = 100)
                showToast("作业流程结束")
            }
        }
    }

    private fun yn(b: Boolean) = if (b) "已登录" else "未登录"

    fun saveSettings() {
        runCatching {
            rootDir().resolve("settings.json").writeText(encodeSettings(settings), StandardCharsets.UTF_8)
        }
    }

    companion object {
        /** 便携版：exe 所在目录（与 Python 版 ROOT 语义一致）。 */
        fun rootDir(): File {
            val prop = System.getProperty("coursehub.root")
            if (!prop.isNullOrBlank()) {
                var f = File(prop)
                // jpackage 的 APPDIR 指向 app/（jar 目录），数据根取其父目录（exe 所在目录）
                if (f.name.equals("app", true) && f.parentFile != null) f = f.parentFile
                return f.apply { mkdirs() }
            }
            // 开发模式：desktop/ 的父目录就是 coursehub 项目根（登录态在 coursehub/dist/profiles 或 profiles）
            val dev = File(System.getProperty("user.dir"))
            val candidate = if (dev.name.equals("desktop", true)) dev.parentFile else dev
            return candidate.apply { mkdirs() }
        }
    }
}

data class LogLine(val time: String, val level: String, val message: String)

/** 单个档案的三平台登录态，UI 按 slug 索引，避免多卡片串号。 */
data class LoginFlags(val zhs: Boolean, val icve: Boolean, val cx: Boolean)

@Serializable
private data class SettingsJson(
    val profile: String = "default",
    val deviceTag: String = "zhs",
    val zhsThreads: Int = 1,
    val zhsSpeed: Int = 4,
    val cxThreads: Int = 4,
    val requireAllAnswers: Boolean = true,
    val tikuEnabled: Boolean = true,
    val autoUpdate: Boolean = true
) {
    fun toSettings() = Settings(profile, deviceTag, zhsThreads, zhsSpeed, cxThreads,
        requireAllAnswers, tikuEnabled, autoUpdate)
}

private val settingsJsonFormat = Json { ignoreUnknownKeys = true; prettyPrint = true }

private fun decodeSettings(text: String): Settings =
    runCatching { settingsJsonFormat.decodeFromString<SettingsJson>(text).toSettings() }
        .getOrElse { Settings() }

private fun encodeSettings(s: Settings): String =
    settingsJsonFormat.encodeToString(
        SettingsJson(s.profile, s.deviceTag, s.zhsThreads, s.zhsSpeed, s.cxThreads,
            s.requireAllAnswers, s.tikuEnabled, s.autoUpdate)
    )
