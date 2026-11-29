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
import kotlinx.coroutines.launch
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
    private val accountBackends = mutableMapOf<String, Backend>()
    val qrLogin: QrLogin by lazy { QrLogin(backend) }
    val cxLogin: CxLogin by lazy { CxLogin(backend) }
    private val scope = CoroutineScope(Dispatchers.Main)

    var section by mutableStateOf(Section.OVERVIEW)
    var darkTheme by mutableStateOf(true)
    var settings by mutableStateOf(Settings())
    var logs by mutableStateOf(listOf<LogLine>())
    var toast by mutableStateOf<String?>(null)
    var backendStatus by mutableStateOf("就绪")
    var busy by mutableStateOf(false)

    // 真实数据
    var loginZhS by mutableStateOf(false)
    var loginIcve by mutableStateOf(false)
    var loginCx by mutableStateOf(false)
    var courses by mutableStateOf(listOf<Course>())
    var coursesLoading by mutableStateOf(false)
    var coursePlatform by mutableStateOf("全部")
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

    fun log(level: String, message: String) {
        val line = LogLine(logTime.format(LocalDateTime.now()), level, message)
        logs = (logs + line).takeLast(600)
    }

    fun showToast(message: String) {
        toast = message
    }

    fun clearToast() {
        toast = null
    }

    fun updateSettings(transform: (Settings) -> Settings) {
        settings = transform(settings)
        saveSettings()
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
        backend.log("info", "CourseHub 桌面端已就绪（Java 后端直连）")
        refreshProfiles()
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

    /** 切换档案并重新加载登录态与课程。 */
    fun switchProfile(slug: String) {
        scope.launch(Dispatchers.IO) {
            runCatching { backend.switchProfile(slug) }
                .onFailure { log("err", "切换档案失败：${it.message}") }
            launch(Dispatchers.Main) {
                currentProfile = slug
                showToast("已切换到档案：${profiles.firstOrNull { it.first == slug }?.second ?: slug}")
                refreshLogin()
                refreshCourses()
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
                    refreshProfiles()
                    refreshLogin()
                    refreshCourses()
                } else {
                    showToast("新建档案失败")
                }
            }
        }
    }

    /** 刷课/作业使用的 Backend：选中账号优先。 */
    private fun activeBackend(): Backend {
        val slug = selectedProfile.ifBlank { currentProfile }
        return accountBackends.getOrPut(slug) {
            Backend(rootDir().toPath()) { level, msg -> log(level, msg) }
        }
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
                if (pair != null && pair.second != null) {
                    onResult(pair.first, pair.second)
                    log("info", "二维码已生成，请扫码（$platform）")
                } else {
                    onResult("", null)
                    showToast("二维码生成失败")
                }
            }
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
                    refreshProfiles(); refreshLogin(); refreshCourses()
                }
            }
        }
    }

    /** 学习通账号密码登录。 */
    fun loginCxPassword(slug: String, user: String, pass: String, onResult: (Boolean, String) -> Unit) {
        scope.launch(Dispatchers.IO) {
            val r = try { cxLogin.loginPassword(slug, user, pass) } catch (e: Exception) { mapOf("ok" to false, "message" to e.message) }
            launch(Dispatchers.Main) {
                val ok = r["ok"] == true
                onResult(ok, r["message"]?.toString() ?: "")
                if (ok) { refreshProfiles(); refreshLogin(); refreshCourses() }
            }
        }
    }

    /** 智慧职教 token 导入（浏览器 localStorage 的 token）。 */
    fun loginIcveToken(slug: String, token: String): String {
        return try {
            val dir = rootDir().resolve("profiles").resolve(slug).resolve("state")
            dir.mkdirs()
            val clean = token.replace("\"", "")
            val json = "{\"sso_token\":\"" + clean + "\",\"saved_at\":" + System.currentTimeMillis() + "}"
            java.io.File(dir, "session.json").writeText(json, StandardCharsets.UTF_8)
            accountBackends.remove(slug)
            log("ok", "智慧职教 token 已保存：$slug")
            "ok"
        } catch (e: Exception) { "失败：${e.message}" }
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

    /** 读三平台登录态（按选中账号）。 */
    fun refreshLogin() {
        scope.launch(Dispatchers.IO) {
            val st = runCatching { activeBackend().loginStatus() }.getOrNull()
            launch(Dispatchers.Main) {
                if (st != null) {
                    loginZhS = st.zhs(); loginIcve = st.icve(); loginCx = st.chaoxing()
                    log("info", "登录态：智慧树=${yn(st.zhs())} 职教=${yn(st.icve())} 学习通=${yn(st.chaoxing())}")
                }
            }
        }
    }

    /** 异步拉三平台课程 + 详情（deep=true 自动获取章节/进度）。 */
    fun refreshCourses() {
        coursesLoading = true
        scope.launch(Dispatchers.IO) {
            val all = mutableListOf<Course>()
            for (plat in listOf("zhs", "icve", "chaoxing")) {
                try {
                    val rows = activeBackend().courses(plat, true)   // deep：拉真实详情
                    rows.forEach { all += it.toCourse() }
                } catch (e: Exception) {
                    log("err", "${plat} 课程读取失败：${e.message}")
                }
            }
            launch(Dispatchers.Main) {
                courses = all
                coursesLoading = false
                log("ok", "课程加载完成，共 ${all.size} 门（含章节进度）")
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
        val picked = courses.filter { it.key in selectedCourses }
        if (picked.isEmpty()) { showToast("请先勾选要刷的课程"); return }
        busy = true
        showToast("开始刷 ${picked.size} 门课，进度见日志页")
        log("warn", "刷课启动：${picked.joinToString("、") { it.name }}")
        scope.launch(Dispatchers.IO) {
            val b = activeBackend()
            for (c in picked) {
                try {
                    val plat = when (c.platform) {
                        "智慧树" -> "zhs"; "智慧职教" -> "icve"; "学习通" -> "chaoxing"; else -> "zhs"
                    }
                    val row = b.courses(plat, false).firstOrNull { it.key() == c.platformKey }
                    if (row == null) { log("err", "找不到课程：${c.name}"); continue }
                    b.brush(plat, listOf(row)) { name, pct, detail ->
                        log("info", "[$name] ${pct.toInt()}% $detail")
                    }
                } catch (e: Exception) {
                    log("err", "刷 ${c.name} 失败：${e.message}")
                }
            }
            launch(Dispatchers.Main) {
                busy = false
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
        homeworkLoading = true
        scope.launch(Dispatchers.IO) {
            val items = runCatching { activeBackend().homework("") }.getOrDefault(emptyList())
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
                showToast("作业扫描完成，共 ${homework.size} 项")
                log("ok", "作业扫描：${homework.size} 项")
            }
        }
    }

    /** 做勾选的作业（真提交）。 */
    fun doSelectedHomework() {
        val picked = homework.filter { it.key in selectedHomework }
        if (picked.isEmpty()) { showToast("请先勾选要做的作业"); return }
        busy = true
        showToast("开始做 ${picked.size} 份作业，进度见日志页")
        log("warn", "作业提交启动：${picked.joinToString("、") { it.title }}")
        scope.launch(Dispatchers.IO) {
            try {
                backend.doHomework(picked.map { it.key }) { name, pct, detail ->
                    log("info", "[$name] ${pct.toInt()}% $detail")
                }
            } catch (e: Exception) {
                log("err", "作业提交失败：${e.message}")
            }
            launch(Dispatchers.Main) {
                busy = false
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
            if (!prop.isNullOrBlank()) return File(prop).apply { mkdirs() }
            // 开发模式：desktop/ 的父目录就是 coursehub 项目根（登录态在 coursehub/dist/profiles 或 profiles）
            val dev = File(System.getProperty("user.dir"))
            val candidate = if (dev.name.equals("desktop", true)) dev.parentFile else dev
            return candidate.apply { mkdirs() }
        }
    }
}

data class LogLine(val time: String, val level: String, val message: String)

private fun decodeSettings(text: String): Settings {
    fun field(key: String): String {
        val regex = Regex("\"$key\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"")
        return regex.find(text)?.groupValues?.get(1)?.replace("\\\"", "\"")?.replace("\\\\", "\\").orEmpty()
    }
    fun bool(key: String, default: Boolean): Boolean {
        val regex = Regex("\"$key\"\\s*:\\s*(true|false)")
        return regex.find(text)?.groupValues?.get(1)?.toBooleanStrictOrNull() ?: default
    }
    fun int(key: String, default: Int): Int {
        val regex = Regex("\"$key\"\\s*:\\s*(\\d+)")
        return regex.find(text)?.groupValues?.get(1)?.toIntOrNull() ?: default
    }
    return Settings(
        profile = field("profile").ifBlank { "default" },
        deviceTag = field("deviceTag").ifBlank { "zhs" },
        zhsThreads = int("zhsThreads", 1),
        zhsSpeed = int("zhsSpeed", 4),
        cxThreads = int("cxThreads", 4),
        requireAllAnswers = bool("requireAllAnswers", true),
        tikuEnabled = bool("tikuEnabled", true),
        autoUpdate = bool("autoUpdate", true)
    )
}

private fun encodeSettings(s: Settings): String = buildString {
    append("{\n")
    append("  \"profile\": \"${s.profile.replace("\"", "\\\"")}\",\n")
    append("  \"deviceTag\": \"${s.deviceTag.replace("\"", "\\\"")}\",\n")
    append("  \"zhsThreads\": ${s.zhsThreads},\n")
    append("  \"zhsSpeed\": ${s.zhsSpeed},\n")
    append("  \"cxThreads\": ${s.cxThreads},\n")
    append("  \"requireAllAnswers\": ${s.requireAllAnswers},\n")
    append("  \"tikuEnabled\": ${s.tikuEnabled},\n")
    append("  \"autoUpdate\": ${s.autoUpdate}\n")
    append("}\n")
}
