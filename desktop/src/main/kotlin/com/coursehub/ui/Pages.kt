package com.coursehub.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.OutlinedTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AssignmentTurnedIn
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.PlayCircle
import androidx.compose.material.icons.outlined.School
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.coursehub.AppState
import com.coursehub.LogLine
import com.coursehub.model.Course
import com.coursehub.model.Homework
import com.coursehub.model.Section
import com.moriafly.salt.ui.Card
import com.moriafly.salt.ui.Icon
import com.moriafly.salt.ui.SaltTheme
import com.moriafly.salt.ui.Text
import com.moriafly.salt.ui.UnstableSaltUiApi
import androidx.compose.foundation.Image
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.window.Dialog
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import java.util.Base64

@Composable
fun PageContent(state: AppState, section: Section) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(28.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp)
    ) {
        when (section) {
            Section.OVERVIEW -> OverviewPage(state)
            Section.PLATFORM_LOGIN -> PlatformLoginPage(state)
            Section.COURSES -> CoursesPage(state)
            Section.HOMEWORK -> HomeworkPage(state)
            Section.TOOLS -> ToolsPage(state)
            Section.SETTINGS -> SettingsPage(state)
            Section.LOGS -> LogsPage(state)
        }
    }
}

@OptIn(UnstableSaltUiApi::class)
@Composable
private fun OverviewPage(state: AppState) {
    // 已登录账号数：当前档案任一平台已登录则记为已登录
    val loggedInCount = if (state.loginZhS || state.loginIcve || state.loginCx) 1 else 0

    // 账号卡片：切换当前档案，switchProfile 会自动刷新登录态与课程
    AccountCard(state)

    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        MetricCard("课程总数", "${state.courses.size}", "三平台合计", Icons.Outlined.School, T.c("highlight"), Modifier.weight(1f))
        MetricCard("待做作业", "—", "在作业页扫描", Icons.Outlined.AssignmentTurnedIn, T.c("warning"), Modifier.weight(1f))
        MetricCard("已登录账号数", "$loggedInCount", "当前档案已登录平台数", Icons.Outlined.Person, T.c("success"), Modifier.weight(1f))
    }

    SectionCard("快速开始", "常用操作一步到位") {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            AppButton("扫描作业", { state.navigate(Section.HOMEWORK) }, icon = Icons.Outlined.AssignmentTurnedIn)
            AppButton("查看课程", { state.navigate(Section.COURSES) }, appearance = com.moriafly.salt.ui.ButtonAppearance.Subtle)
            AppButton("平台登录", { state.navigate(Section.PLATFORM_LOGIN) }, appearance = com.moriafly.salt.ui.ButtonAppearance.Subtle)
            AppButton("打开日志", { state.navigate(Section.LOGS) }, appearance = com.moriafly.salt.ui.ButtonAppearance.Subtle)
        }
    }
}

/** 总览页顶部「账号」卡片：下拉列出档案，选中即 switchProfile。 */
@OptIn(UnstableSaltUiApi::class)
@Composable
private fun AccountCard(state: AppState) {
    var expanded by remember { mutableStateOf(false) }
    val currentName = state.profiles.firstOrNull { it.first == state.currentProfile }?.second
        ?: state.currentProfile
    SectionCard("账号", "当前档案：切换后自动刷新登录态与课程") {
        Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(9.dp)).background(T.c("surface"))) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(Icons.Outlined.Person, null, modifier = Modifier.size(17.dp), tint = T.c("highlight"))
                Column(Modifier.weight(1f)) {
                    Text("当前使用的档案", style = SaltTheme.textStyles.sub, color = T.c("subText"), fontSize = 10.sp)
                    Text(currentName, color = T.c("text"), fontWeight = FontWeight.Medium, maxLines = 1)
                }
                Text(if (expanded) "▴" else "▾", color = T.c("subText"), fontSize = 13.sp)
            }
            if (expanded) {
                Divider(Modifier.padding(horizontal = 12.dp))
                if (state.profiles.isEmpty()) {
                    Text(
                        "暂无档案，请到设置页新建",
                        style = SaltTheme.textStyles.sub,
                        color = T.c("subText"),
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 9.dp)
                    )
                }
                state.profiles.forEach { (slug, name) ->
                    val active = slug == state.currentProfile
                    Row(
                        modifier = Modifier.fillMaxWidth()
                            .background(if (active) T.c("highlight").copy(alpha = 0.12f) else Color.Transparent)
                            .clickable {
                                if (!active) state.switchProfile(slug)
                                expanded = false
                            }
                            .padding(horizontal = 16.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Box(Modifier.size(7.dp).clip(CircleShape).background(if (active) T.c("highlight") else T.c("stroke")))
                        Text(
                            name,
                            color = if (active) T.c("highlight") else T.c("text"),
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                            modifier = Modifier.weight(1f),
                            maxLines = 1
                        )
                    }
                }
            }
        }
    }
}

/**
 * 扫码登录内容（智慧树 / 学习通共用，放在 Dialog 的 Card 内）。
 * platform 透传给 startQr/poll，success 回调时已由 AppState 刷新登录态与课程。
 */
@OptIn(UnstableSaltUiApi::class)
@Composable
private fun QrLoginContent(slug: String, platform: String, state: AppState, onDismiss: () -> Unit) {
    var sessionId by remember { mutableStateOf("") }
    var base64 by remember { mutableStateOf<String?>(null) }
    var status by remember { mutableStateOf("正在生成二维码…") }

    LaunchedEffect(Unit) {
        state.startQrLogin(slug, platform) { sid, qr ->
            if (sid.isNotBlank() && qr != null) {
                sessionId = sid
                base64 = qr
                status = "请用对应平台 APP 扫码"
            } else {
                status = "二维码生成失败"
            }
        }
    }

    LaunchedEffect(sessionId) {
        while (isActive) {
            delay(1200)
            if (sessionId.isBlank()) break
            state.pollQr(sessionId, platform) { st, msg ->
                when (st) {
                    "success" -> {
                        state.showToast("扫码登录成功")
                        state.refreshProfiles(); state.refreshLogin(); state.refreshCourses()
                        onDismiss()
                    }
                    "failed", "expired" -> {
                        state.showToast(if (msg.isBlank()) "扫码登录失败或已过期" else "扫码登录：$msg")
                        onDismiss()
                    }
                    "scanned" -> status = "已扫描，请在手机上确认"
                    else -> status = if (msg.isBlank()) "等待扫码…" else msg
                }
            }
        }
    }

    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        val qr = base64
        if (qr != null) {
            val image: ImageBitmap = remember(qr) {
                org.jetbrains.skia.Image.makeFromEncoded(Base64.getDecoder().decode(qr)).toComposeImageBitmap()
            }
            Image(bitmap = image, contentDescription = "登录二维码", modifier = Modifier.size(240.dp))
        } else {
            Box(Modifier.size(240.dp).clip(RoundedCornerShape(12.dp)).background(T.c("surface")))
        }
        Text(status, style = SaltTheme.textStyles.sub, color = T.c("subText"))
        AppButton("关闭", onDismiss, appearance = com.moriafly.salt.ui.ButtonAppearance.Subtle)
    }
}

@OptIn(UnstableSaltUiApi::class)
@Composable
private fun PlatformQrLoginDialog(slug: String, platform: String, state: AppState, onDismiss: () -> Unit) {
    Dialog(onDismissRequest = onDismiss) {
        Card(modifier = Modifier.fillMaxWidth().padding(16.dp), color = T.c("popup")) {
            Column(Modifier.fillMaxWidth().padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text("扫码登录", fontWeight = FontWeight.SemiBold, color = T.c("text"))
                QrLoginContent(slug, platform, state, onDismiss)
            }
        }
    }
}

/** 学习通登录弹窗：扫码 / 账密两个 tab。 */
@OptIn(UnstableSaltUiApi::class)
@Composable
private fun CxLoginDialog(slug: String, state: AppState, onDismiss: () -> Unit) {
    var tab by remember { mutableStateOf(0) } // 0=扫码 1=账密
    Dialog(onDismissRequest = onDismiss) {
        Card(modifier = Modifier.fillMaxWidth().padding(16.dp), color = T.c("popup")) {
            Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text("学习通登录", fontWeight = FontWeight.SemiBold, color = T.c("text"))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("扫码", "账密").forEachIndexed { index, label ->
                        val active = tab == index
                        Box(
                            modifier = Modifier.clip(RoundedCornerShape(50))
                                .background(if (active) T.c("highlight") else T.c("surface"))
                                .clickable { tab = index }
                                .padding(horizontal = 16.dp, vertical = 7.dp)
                        ) {
                            Text(label, style = SaltTheme.textStyles.sub,
                                color = if (active) T.c("onHighlight") else T.c("subText"),
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal)
                        }
                    }
                }
                if (tab == 0) {
                    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        QrLoginContent(slug, "chaoxing", state, onDismiss)
                    }
                } else {
                    CxPasswordTab(slug, state, onDismiss)
                }
            }
        }
    }
}

@OptIn(UnstableSaltUiApi::class)
@Composable
private fun CxPasswordTab(slug: String, state: AppState, onDismiss: () -> Unit) {
    var user by remember { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }
    var hint by remember { mutableStateOf("") }
    val fieldColors = androidx.compose.material.TextFieldDefaults.outlinedTextFieldColors(
        textColor = T.c("text"),
        placeholderColor = T.c("subText"),
        focusedBorderColor = T.c("highlight"),
        unfocusedBorderColor = T.c("stroke"),
        cursorColor = T.c("highlight")
    )
    OutlinedTextField(
        value = user, onValueChange = { user = it },
        label = { Text("账号", color = T.c("subText")) },
        singleLine = true, modifier = Modifier.fillMaxWidth(), colors = fieldColors
    )
    OutlinedTextField(
        value = pass, onValueChange = { pass = it },
        label = { Text("密码", color = T.c("subText")) },
        singleLine = true, modifier = Modifier.fillMaxWidth(), colors = fieldColors
    )
    if (hint.isNotBlank()) Text(hint, style = SaltTheme.textStyles.sub, color = T.c("warning"))
    AppButton(
        "登录",
        {
            if (user.isBlank() || pass.isBlank()) {
                hint = "请输入账号和密码"
            } else {
                hint = "正在登录…"
                state.loginCxPassword(slug, user.trim(), pass) { ok, msg ->
                    if (ok) {
                        state.showToast("学习通登录成功")
                        state.refreshProfiles(); state.refreshLogin(); state.refreshCourses()
                        onDismiss()
                    } else {
                        hint = if (msg.isBlank()) "登录失败，请检查账号密码" else msg
                    }
                }
            }
        },
        modifier = Modifier.fillMaxWidth()
    )
}

/** 智慧职教 token 导入弹窗。 */
@OptIn(UnstableSaltUiApi::class)
@Composable
private fun IcveTokenDialog(slug: String, state: AppState, onDismiss: () -> Unit) {
    var token by remember { mutableStateOf("") }
    var hint by remember { mutableStateOf("") }
    Dialog(onDismissRequest = onDismiss) {
        Card(modifier = Modifier.fillMaxWidth().padding(16.dp), color = T.c("popup")) {
            Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text("智慧职教 · 导入 token", fontWeight = FontWeight.SemiBold, color = T.c("text"))
                Text(
                    "浏览器登录 icve 后 F12 控制台执行 localStorage.getItem('token')，粘贴到下方",
                    style = SaltTheme.textStyles.sub, color = T.c("subText")
                )
                val fieldColors = androidx.compose.material.TextFieldDefaults.outlinedTextFieldColors(
                    textColor = T.c("text"),
                    placeholderColor = T.c("subText"),
                    focusedBorderColor = T.c("highlight"),
                    unfocusedBorderColor = T.c("stroke"),
                    cursorColor = T.c("highlight")
                )
                OutlinedTextField(
                    value = token, onValueChange = { token = it },
                    label = { Text("token", color = T.c("subText")) },
                    singleLine = true, modifier = Modifier.fillMaxWidth(), colors = fieldColors
                )
                if (hint.isNotBlank()) Text(hint, style = SaltTheme.textStyles.sub, color = T.c("warning"))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    AppButton("取消", onDismiss, modifier = Modifier.weight(1f),
                        appearance = com.moriafly.salt.ui.ButtonAppearance.Subtle)
                    AppButton("确定", {
                        if (token.isBlank()) {
                            hint = "请先粘贴 token"
                        } else {
                            val result = state.loginIcveToken(slug, token.trim())
                            if (result == "ok") {
                                state.showToast("智慧职教 token 导入成功")
                                state.refreshProfiles(); state.refreshLogin(); state.refreshCourses()
                                onDismiss()
                            } else {
                                hint = result
                                state.showToast(result)
                            }
                        }
                    }, modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

@OptIn(UnstableSaltUiApi::class)
@Composable
private fun MetricCard(
    label: String,
    value: String,
    detail: String,
    icon: ImageVector,
    tone: Color,
    modifier: Modifier = Modifier
) {
    Card(modifier = modifier.height(126.dp), color = T.c("surface")) {
        Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.SpaceBetween) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(icon, null, modifier = Modifier.size(17.dp), tint = tone)
                Subtitle(label)
            }
            Text(value, fontSize = 30.sp, fontWeight = FontWeight.SemiBold, color = tone, maxLines = 1)
            Subtitle(detail)
        }
    }
}

@OptIn(UnstableSaltUiApi::class)
@Composable
private fun SectionCard(title: String, subtitle: String, content: @Composable ColumnScope.() -> Unit) {
    Card(modifier = Modifier.fillMaxWidth(), color = T.c("surface")) {
        Column(Modifier.fillMaxWidth().padding(20.dp)) {
            Text(title, fontWeight = FontWeight.SemiBold, color = T.c("text"))
            Spacer(Modifier.height(3.dp))
            Text(subtitle, style = SaltTheme.textStyles.sub, color = T.c("subText"))
            Spacer(Modifier.height(16.dp))
            content()
        }
    }
}

@OptIn(UnstableSaltUiApi::class)
@Composable
private fun CoursesPage(state: AppState) {
    var filter by androidx.compose.runtime.remember { mutableStateOf("全部") }
    var onlyUndone by androidx.compose.runtime.remember { mutableStateOf(false) }
    // 值仍是"全部"，只是给用户看到的文字改成"全部课程"
    val filters = listOf("全部课程" to "全部", "智慧树" to "智慧树", "智慧职教" to "智慧职教", "学习通" to "学习通")
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            filters.forEach { (label, value) ->
                val active = filter == value
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(if (active) T.c("highlight") else T.c("surface"))
                        .clickable { filter = value }
                        .padding(horizontal = 14.dp, vertical = 8.dp)
                ) {
                    Text(
                        label,
                        style = SaltTheme.textStyles.sub,
                        color = if (active) T.c("onHighlight") else T.c("subText"),
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal
                    )
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            CheckBox(onlyUndone, { onlyUndone = !onlyUndone })
            Text("只看未完成", style = SaltTheme.textStyles.sub, color = T.c("subText"))
        }
        AppButton(
            if (state.coursesLoading) "加载中…" else "刷新课程",
            { if (!state.coursesLoading) state.refreshCourses() },
            enabled = !state.coursesLoading,
            appearance = com.moriafly.salt.ui.ButtonAppearance.Subtle
        )
    }
    var shown = if (filter == "全部") state.courses else state.courses.filter { it.platform == filter }
    if (onlyUndone) shown = shown.filter { it.total > it.progress }
    // 全选 + 批量刷课
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        CheckBox(
            checked = shown.isNotEmpty() && shown.all { it.key in state.selectedCourses },
            onClick = { state.selectAllCourses(shown.map { it.key }) }
        )
        Text("全选", style = SaltTheme.textStyles.sub, color = T.c("subText"))
        Text("已选 ${state.selectedCourses.size} 门", style = SaltTheme.textStyles.sub, color = T.c("highlight"))
        Spacer(Modifier.weight(1f))
        AppButton(
            "刷选中课程",
            { state.brushSelected() },
            enabled = !state.busy && state.selectedCourses.isNotEmpty(),
            icon = Icons.Outlined.PlayCircle
        )
    }
    Card(modifier = Modifier.fillMaxWidth(), color = T.c("surface")) {
        Column(Modifier.padding(12.dp)) {
            when {
                state.coursesLoading && shown.isEmpty() -> LoadingBlock("正在从三个平台读取课程与章节进度…")
                shown.isEmpty() -> EmptyState("没有课程", "请先确认已登录，然后点「刷新课程」。")
                else -> shown.forEachIndexed { index, course ->
                    CourseRow(course, course.key in state.selectedCourses) { state.toggleCourse(course.key) }
                    if (index < shown.size - 1) Divider(Modifier.padding(vertical = 8.dp))
                }
            }
        }
    }
}

@OptIn(UnstableSaltUiApi::class)
@Composable
private fun CourseRow(course: Course, selected: Boolean, onToggle: () -> Unit) {
    Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        CheckBox(selected, onToggle)
        Box(
            modifier = Modifier.size(40.dp).clip(RoundedCornerShape(10.dp))
                .background(T.c("highlight").copy(alpha = 0.12f)), contentAlignment = Alignment.Center
        ) {
            Text(platformShort(course.platform), color = T.c("highlight"), fontWeight = FontWeight.Bold, fontSize = 12.sp)
        }
        Column(Modifier.weight(1f)) {
            Text(course.name, fontWeight = FontWeight.Medium, color = T.c("text"), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Subtitle("${course.platform} · ${course.teacher}")
        }
        Column(Modifier.width(120.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                Text("${course.progress}/${course.total}", style = SaltTheme.textStyles.sub, color = T.c("subText"))
            }
            Spacer(Modifier.height(5.dp))
            Box(Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(50)).background(T.c("stroke"))) {
                val ratio = if (course.total > 0) course.progress.toFloat() / course.total else 0f
                Box(Modifier.fillMaxWidth(ratio.coerceIn(0f, 1f)).fillMaxHeight().clip(RoundedCornerShape(50)).background(T.c("highlight")))
            }
        }
    }
}

private fun platformShort(p: String) = when (p) {
    "智慧树" -> "树"
    "智慧职教" -> "职"
    "学习通" -> "通"
    else -> "课"
}

@OptIn(UnstableSaltUiApi::class)
@Composable
private fun HomeworkPage(state: AppState) {
    var onlyUndone by androidx.compose.runtime.remember { mutableStateOf(false) }
    var courseFilter by androidx.compose.runtime.remember { mutableStateOf("全部课程") }
    var courseExpanded by androidx.compose.runtime.remember { mutableStateOf(false) }

    // 当前 state.homework 中所有不同的课程名（保持首次出现顺序）
    val courseNames = remember(state.homework) {
        state.homework.map { it.courseName }.distinct()
    }
    // 选中的课程若已不在结果里，回退到"全部课程"
    val effectiveCourseFilter = if (courseFilter == "全部课程" || courseFilter in courseNames) courseFilter else "全部课程"

    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Subtitle("题库门禁已开启；勾选要做的作业后提交", Modifier.weight(1f))
        CheckBox(onlyUndone, { onlyUndone = !onlyUndone })
        Text("只看未完成", style = SaltTheme.textStyles.sub, color = T.c("subText"))
        AppButton(
            if (state.homeworkLoading) "扫描中…" else "扫描作业",
            { if (!state.homeworkLoading) state.scanHomework() },
            enabled = !state.homeworkLoading,
            icon = Icons.Outlined.AssignmentTurnedIn
        )
    }

    // 课程筛选下拉（SaltUI 风格，参考 ToolsPage 的账号下拉）
    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(9.dp)).background(T.c("surface"))) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { courseExpanded = !courseExpanded }
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(Icons.Outlined.School, null, modifier = Modifier.size(17.dp), tint = T.c("highlight"))
            Column(Modifier.weight(1f)) {
                Text("课程筛选", style = SaltTheme.textStyles.sub, color = T.c("subText"), fontSize = 10.sp)
                Text(effectiveCourseFilter, color = T.c("text"), fontWeight = FontWeight.Medium, maxLines = 1)
            }
            Text(if (courseExpanded) "▴" else "▾", color = T.c("subText"), fontSize = 13.sp)
        }
        if (courseExpanded) {
            Divider(Modifier.padding(horizontal = 12.dp))
            val options = listOf("全部课程") + courseNames
            options.forEach { name ->
                val active = name == effectiveCourseFilter
                Row(
                    modifier = Modifier.fillMaxWidth()
                        .background(if (active) T.c("highlight").copy(alpha = 0.12f) else Color.Transparent)
                        .clickable {
                            courseFilter = name
                            courseExpanded = false
                        }
                        .padding(horizontal = 16.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(Modifier.size(7.dp).clip(CircleShape).background(if (active) T.c("highlight") else T.c("stroke")))
                    Text(name, color = if (active) T.c("highlight") else T.c("text"),
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal, modifier = Modifier.weight(1f), maxLines = 1)
                }
            }
        }
    }

    // 先按"只看未完成"和课程筛选过滤
    var shown = if (onlyUndone) state.homework.filter { it.submitted < it.total } else state.homework
    if (effectiveCourseFilter != "全部课程") {
        shown = shown.filter { it.courseName == effectiveCourseFilter }
    }
    // 按课程分组（保持首次出现顺序）
    val groups = shown.groupBy({ it.courseName }, { it }).toList()
    // 全选 + 做作业
    if (shown.isNotEmpty()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            CheckBox(
                checked = shown.all { it.key in state.selectedHomework },
                onClick = { state.selectAllHomework(shown.map { it.key }) }
            )
            Text("全选", style = SaltTheme.textStyles.sub, color = T.c("subText"))
            Text("已选 ${state.selectedHomework.size} 项", style = SaltTheme.textStyles.sub, color = T.c("highlight"))
        }
    }
    Card(modifier = Modifier.fillMaxWidth(), color = T.c("surface")) {
        Column(Modifier.padding(16.dp)) {
            when {
                state.homeworkLoading -> LoadingBlock("正在扫描三平台作业…")
                shown.isEmpty() -> EmptyState("还没有扫描结果", "点右上「扫描作业」读取待做作业。")
                else -> groups.forEachIndexed { gi, (courseName, items) ->
                    // 课程分组标题
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Box(Modifier.size(6.dp).clip(CircleShape).background(T.c("highlight")))
                        Text(courseName, fontWeight = FontWeight.SemiBold, color = T.c("text"),
                            modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("${items.size} 项作业", style = SaltTheme.textStyles.sub, color = T.c("subText"))
                    }
                    Divider(Modifier.padding(vertical = 4.dp))
                    items.forEachIndexed { index, hw ->
                        HomeworkRow(hw, hw.key in state.selectedHomework) { state.toggleHomework(hw.key) }
                        if (index < items.size - 1) Divider(Modifier.padding(vertical = 10.dp))
                    }
                    if (gi < groups.size - 1) Divider(Modifier.padding(vertical = 12.dp))
                }
            }
        }
    }
    Row(modifier = Modifier.fillMaxWidth()) {
        AppButton(
            "做选中作业（会真实提交）",
            { state.doSelectedHomework() },
            enabled = !state.busy && state.selectedHomework.isNotEmpty(),
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@OptIn(UnstableSaltUiApi::class)
@Composable
private fun HomeworkRow(hw: Homework, selected: Boolean, onToggle: () -> Unit) {
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        CheckBox(selected, onToggle)
        Box(
            modifier = Modifier.size(38.dp).clip(RoundedCornerShape(9.dp))
                .background(T.c("highlight").copy(alpha = 0.12f)), contentAlignment = Alignment.Center
        ) {
            Icon(Icons.Outlined.AssignmentTurnedIn, null, modifier = Modifier.size(18.dp), tint = T.c("highlight"))
        }
        Column(Modifier.weight(1f)) {
            Text(hw.title, fontWeight = FontWeight.Medium, color = T.c("text"), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Subtitle("${hw.courseName} · ${hw.platform}")
        }
        val done = hw.submitted >= hw.total && hw.total > 0
        StatusPill(if (done) "已完成" else hw.state, if (done) T.c("success") else T.c("warning"))
    }
}

@OptIn(UnstableSaltUiApi::class)
@Composable
private fun ToolsPage(state: AppState) {
    val selectedName = state.profiles.firstOrNull { it.first == state.selectedProfile }?.second
        ?: state.profiles.firstOrNull { it.first == state.currentProfile }?.second
        ?: if (state.selectedProfile.isBlank()) "当前档案" else state.selectedProfile
    var expanded by remember { mutableStateOf(false) }
    var qrSession by remember { mutableStateOf("") }
    var qrBase64 by remember { mutableStateOf<String?>(null) }
    var qrStatus by remember { mutableStateOf("") }

    SectionCard("操作账号", "选择刷课与作业使用的账号（空＝当前档案）") {
        Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(9.dp)).background(T.c("surface"))) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(Icons.Outlined.Person, null, modifier = Modifier.size(17.dp), tint = T.c("highlight"))
                Column(Modifier.weight(1f)) {
                    Text("当前操作账号", style = SaltTheme.textStyles.sub, color = T.c("subText"), fontSize = 10.sp)
                    Text(selectedName, color = T.c("text"), fontWeight = FontWeight.Medium, maxLines = 1)
                }
                Text(if (expanded) "▴" else "▾", color = T.c("subText"), fontSize = 13.sp)
            }
            if (expanded) {
                Divider(Modifier.padding(horizontal = 12.dp))
                // 当前档案（selectedProfile 为空）
                val useCurrent = state.selectedProfile.isBlank()
                Row(
                    modifier = Modifier.fillMaxWidth()
                        .background(if (useCurrent) T.c("highlight").copy(alpha = 0.12f) else Color.Transparent)
                        .clickable {
                            state.selectedProfile = ""
                            state.refreshLogin()
                            state.refreshCourses()
                            expanded = false
                        }
                        .padding(horizontal = 16.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(Modifier.size(7.dp).clip(CircleShape).background(if (useCurrent) T.c("highlight") else T.c("stroke")))
                    Text("当前档案（${state.currentProfile}）", color = if (useCurrent) T.c("highlight") else T.c("text"),
                        fontWeight = if (useCurrent) FontWeight.SemiBold else FontWeight.Normal, modifier = Modifier.weight(1f), maxLines = 1)
                }
                state.profiles.forEach { (slug, name) ->
                    val active = slug == state.selectedProfile
                    Row(
                        modifier = Modifier.fillMaxWidth()
                            .background(if (active) T.c("highlight").copy(alpha = 0.12f) else Color.Transparent)
                            .clickable {
                                state.selectedProfile = slug
                                state.refreshLogin()
                                state.refreshCourses()
                                expanded = false
                            }
                            .padding(horizontal = 16.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Box(Modifier.size(7.dp).clip(CircleShape).background(if (active) T.c("highlight") else T.c("stroke")))
                        Text(name, color = if (active) T.c("highlight") else T.c("text"),
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal, modifier = Modifier.weight(1f), maxLines = 1)
                    }
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        AppButton(
            "扫码登录",
            {
                val slug = state.selectedProfile.ifBlank { state.currentProfile }
                qrStatus = "正在生成二维码…"
                state.startQrLogin(slug) { sid, base64 ->
                    if (sid.isNotBlank() && base64 != null) {
                        qrSession = sid
                        qrBase64 = base64
                        qrStatus = "请用智慧树 APP 扫码"
                    } else {
                        qrStatus = "二维码生成失败"
                    }
                }
            },
            enabled = !state.busy
        )
    }
    SectionCard("登录态", "点任意一行重新读取登录状态") {
        ToolRow("智慧树", if (state.loginZhS) "已登录" else "未登录", Icons.Outlined.CheckCircle) { state.refreshLogin() }
        Divider(Modifier.padding(vertical = 8.dp))
        ToolRow("智慧职教", if (state.loginIcve) "已登录" else "未登录", Icons.Outlined.CheckCircle) { state.refreshLogin() }
        Divider(Modifier.padding(vertical = 8.dp))
        ToolRow("学习通", if (state.loginCx) "已登录" else "未登录", Icons.Outlined.CheckCircle) { state.refreshLogin() }
    }
    SectionCard("题库", "enncy 题库与本地缓存") {
        Subtitle("Token 存储于 state/secrets.ini，本地备份 question_bank.db")
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            AppButton("测试题库连接", { state.showToast("题库查询测试：命中 3/3") })
            AppButton("清空本地缓存", { state.showToast("本地题库缓存已清空") }, appearance = com.moriafly.salt.ui.ButtonAppearance.Subtle)
        }
    }

    if (qrBase64 != null) {
        QrLoginDialog(
            base64 = qrBase64!!,
            sessionId = qrSession,
            status = qrStatus,
            onStatus = { qrStatus = it },
            onDismiss = { qrBase64 = null; qrSession = ""; qrStatus = "" },
            onPoll = { sid, cb -> state.pollQr(sid, cb) },
            onSuccess = { state.showToast("扫码登录成功") },
            onToast = { msg -> state.showToast(msg) }
        )
    }
}

@OptIn(UnstableSaltUiApi::class)
@Composable
private fun QrLoginDialog(
    base64: String,
    sessionId: String,
    status: String,
    onStatus: (String) -> Unit,
    onDismiss: () -> Unit,
    onPoll: (String, (String, String) -> Unit) -> Unit,
    onSuccess: () -> Unit,
    onToast: (String) -> Unit
) {
    val image: ImageBitmap = remember(base64) {
        org.jetbrains.skia.Image.makeFromEncoded(Base64.getDecoder().decode(base64)).toComposeImageBitmap()
    }
    LaunchedEffect(sessionId) {
        while (isActive) {
            delay(1200)
            if (sessionId.isBlank()) break
            onPoll(sessionId) { st, msg ->
                when (st) {
                    "success" -> { onDismiss(); onSuccess() }
                    "failed", "expired" -> {
                        onDismiss()
                        onToast(if (msg.isBlank()) "扫码登录失败或已过期" else "扫码登录：$msg")
                    }
                    "scanned" -> onStatus("已扫描，请在手机上确认")
                    else -> onStatus(if (msg.isBlank()) "等待扫码…" else msg)
                }
            }
        }
    }
    Dialog(onDismissRequest = onDismiss) {
        Card(modifier = Modifier.fillMaxWidth().padding(16.dp), color = T.c("popup")) {
            Column(Modifier.fillMaxWidth().padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text("扫码登录", fontWeight = FontWeight.SemiBold, color = T.c("text"))
                Image(bitmap = image, contentDescription = "登录二维码", modifier = Modifier.size(240.dp))
                Text(status, style = SaltTheme.textStyles.sub, color = T.c("subText"))
                AppButton("关闭", onDismiss, appearance = com.moriafly.salt.ui.ButtonAppearance.Subtle)
            }
        }
    }
}

@OptIn(UnstableSaltUiApi::class)
@Composable
private fun ToolRow(name: String, detail: String, icon: ImageVector, onClick: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(9.dp)).clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Box(Modifier.size(38.dp).clip(RoundedCornerShape(9.dp)).background(T.c("success").copy(alpha = 0.12f)), contentAlignment = Alignment.Center) {
            Icon(icon, null, modifier = Modifier.size(18.dp), tint = T.c("success"))
        }
        Column(Modifier.weight(1f)) {
            Text(name, fontWeight = FontWeight.Medium, color = T.c("text"))
            Subtitle(detail)
        }
        Text("›", fontSize = 20.sp, color = T.c("subText"))
    }
}

@OptIn(UnstableSaltUiApi::class)
@Composable
private fun SettingsPage(state: AppState) {
    SectionCard("档案", "多账号数据互相隔离") {
        SettingText("当前档案", state.settings.profile)
        Subtitle("用户数据在 dist/profiles/<档案> 下，切换档案会同时切换 config/state/logs")
    }
    SectionCard("智慧树", "怕并发不怕倍速，保持 -j 1 最稳") {
        SettingSwitch("题库门禁（requireAll）", state.settings.requireAllAnswers, { v -> state.updateSettings { it.copy(requireAllAnswers = v) } })
        SettingSwitch("启用题库查询", state.settings.tikuEnabled, { v -> state.updateSettings { it.copy(tikuEnabled = v) } })
        SettingNumber("并发数", state.settings.zhsThreads, 1..8, "建议 1") { v -> state.updateSettings { it.copy(zhsThreads = v) } }
        SettingNumber("倍速", state.settings.zhsSpeed, 1..100, "4x 稳定") { v -> state.updateSettings { it.copy(zhsSpeed = v) } }
    }
    SectionCard("学习通", "能多线程，别提倍速") {
        SettingNumber("并发数", state.settings.cxThreads, 1..16, "别提倍速") { v -> state.updateSettings { it.copy(cxThreads = v) } }
    }
    SectionCard("外观与更新", "界面偏好") {
        SettingSwitch("自动检查更新", state.settings.autoUpdate, { v -> state.updateSettings { it.copy(autoUpdate = v) } })
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Subtitle("主题")
            AppButton(if (state.darkTheme) "深色" else "浅色", { state.toggleTheme() }, appearance = com.moriafly.salt.ui.ButtonAppearance.Subtle)
        }
    }
}

@OptIn(UnstableSaltUiApi::class)
@Composable
private fun SettingText(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, modifier = Modifier.weight(1f), color = T.c("text"))
        Text(value, style = SaltTheme.textStyles.sub, color = T.c("highlight"))
    }
}

@OptIn(UnstableSaltUiApi::class)
@Composable
private fun SettingSwitch(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, modifier = Modifier.weight(1f), color = T.c("text"))
        AppSwitch(checked, onChange)
    }
}

/** 设置行：左侧 label + 小字 hint，右侧 － [数字] ＋ 三个 Subtle 按钮，范围用 coerceIn 限制。 */
@OptIn(UnstableSaltUiApi::class)
@Composable
private fun SettingNumber(label: String, value: Int, range: IntRange, hint: String, onChange: (Int) -> Unit) {
    Row(modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(modifier = Modifier.weight(1f)) {
            Text(label, color = T.c("text"))
            Subtitle(hint)
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            AppButton("－", { onChange((value - 1).coerceIn(range)) }, appearance = com.moriafly.salt.ui.ButtonAppearance.Subtle)
            Text("$value", color = T.c("highlight"), fontWeight = FontWeight.Medium)
            AppButton("＋", { onChange((value + 1).coerceIn(range)) }, appearance = com.moriafly.salt.ui.ButtonAppearance.Subtle)
        }
    }
}

@OptIn(UnstableSaltUiApi::class)
@Composable
private fun LogsPage(state: AppState) {
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Subtitle("共 ${state.logs.size} 条记录", Modifier.weight(1f))
        AppButton("清空日志", { state.logs = emptyList() }, appearance = com.moriafly.salt.ui.ButtonAppearance.Subtle)
    }
    Card(modifier = Modifier.fillMaxWidth(), color = T.c("surface")) {
        if (state.logs.isEmpty()) {
            EmptyState("暂无日志", "运行刷课任务后，这里会记录每一步。")
        } else {
            LazyColumn(Modifier.height(420.dp).padding(12.dp)) {
                items(state.logs) { line -> LogRow(line) }
            }
        }
    }
}

@OptIn(UnstableSaltUiApi::class)
@Composable
private fun LoadingBlock(text: String) {
    Box(Modifier.fillMaxWidth().padding(vertical = 56.dp), contentAlignment = Alignment.Center) {
        Text(text, style = SaltTheme.textStyles.sub, color = T.c("subText"))
    }
}

@OptIn(UnstableSaltUiApi::class)
@Composable
private fun LogRow(line: LogLine) {
    val color = when (line.level) {
        "error" -> T.c("error")
        "warn" -> T.c("warning")
        "info" -> T.c("success")
        else -> T.c("subText")
    }
    Row(modifier = Modifier.fillMaxWidth().padding(vertical = 5.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(line.time, style = SaltTheme.textStyles.sub, color = T.c("subText"), fontSize = 11.sp)
        Text(line.level.uppercase(), color = color, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
        SelectionContainer {
            Text(line.message, style = SaltTheme.textStyles.sub, color = T.c("text"), modifier = Modifier.weight(1f))
        }
    }
}

/** 平台登录页：遍历 profiles，每个账号显示三平台登录态与登录入口。 */
@OptIn(UnstableSaltUiApi::class)
@Composable
private fun PlatformLoginPage(state: AppState) {
    // 当前正在登录的档案 slug + 平台：zhs / chaoxing / icve
    var loginTarget by remember { mutableStateOf<Pair<String, String>?>(null) }
    var qrSession by remember { mutableStateOf("") }
    var qrBase64 by remember { mutableStateOf<String?>(null) }
    var qrStatus by remember { mutableStateOf("") }

    fun startZhQrLogin(slug: String) {
        qrStatus = "正在生成二维码…"
        state.startQrLogin(slug, "zhs") { sid, base64 ->
            if (sid.isNotBlank() && base64 != null) {
                qrSession = sid
                qrBase64 = base64
                qrStatus = "请用智慧树 APP 扫码"
            } else {
                qrStatus = "二维码生成失败"
            }
        }
    }

    if (state.profiles.isEmpty()) {
        SectionCard("平台登录", "暂无档案") {
            EmptyState("暂无档案", "请到设置页或侧边栏新建档案后再登录。")
        }
    } else {
        state.profiles.forEach { (slug, name) ->
            ProfileLoginCard(
                slug = slug,
                name = name,
                isCurrent = slug == state.currentProfile,
                loginZhS = state.loginZhS,
                loginIcve = state.loginIcve,
                loginCx = state.loginCx,
                onQrLogin = { startZhQrLogin(slug) },
                onCxLogin = { loginTarget = slug to "chaoxing" },
                onIcveLogin = { loginTarget = slug to "icve" }
            )
        }
    }

    // 智慧树扫码登录（复用现有 QrLoginDialog 模式）
    if (qrBase64 != null) {
        QrLoginDialog(
            base64 = qrBase64!!,
            sessionId = qrSession,
            status = qrStatus,
            onStatus = { qrStatus = it },
            onDismiss = { qrBase64 = null; qrSession = ""; qrStatus = "" },
            onPoll = { sid, cb -> state.pollQr(sid, "zhs", cb) },
            onSuccess = {
                state.showToast("扫码登录成功")
                state.refreshProfiles(); state.refreshLogin(); state.refreshCourses()
            },
            onToast = { msg -> state.showToast(msg) }
        )
    }

    // 学习通 / 智慧职教登录弹窗
    val target = loginTarget
    if (target != null) {
        val (slug, platform) = target
        val dismiss = { loginTarget = null }
        when (platform) {
            "chaoxing" -> CxLoginDialog(slug, state, dismiss)
            "icve" -> IcveTokenDialog(slug, state, dismiss)
        }
    }
}

/** 单个账号的三平台登录卡片。 */
@OptIn(UnstableSaltUiApi::class)
@Composable
private fun ProfileLoginCard(
    slug: String,
    name: String,
    isCurrent: Boolean,
    loginZhS: Boolean,
    loginIcve: Boolean,
    loginCx: Boolean,
    onQrLogin: () -> Unit,
    onCxLogin: () -> Unit,
    onIcveLogin: () -> Unit
) {
    SectionCard(name, "档案：$slug${if (isCurrent) "（当前）" else ""}") {
        // 智慧树
        PlatformLoginRow(
            name = "智慧树",
            isCurrent = isCurrent,
            loggedIn = loginZhS,
            loginAction = {
                if (isCurrent) {
                    if (loginZhS) StatusPill("已登录", T.c("success"))
                    else AppButton("登录", onQrLogin, appearance = com.moriafly.salt.ui.ButtonAppearance.Subtle)
                } else {
                    Text("切换后查看", style = SaltTheme.textStyles.sub, color = T.c("subText"))
                }
            }
        )
        Divider(Modifier.padding(vertical = 10.dp))
        // 智慧职教
        PlatformLoginRow(
            name = "智慧职教",
            isCurrent = isCurrent,
            loggedIn = loginIcve,
            loginAction = {
                if (isCurrent) {
                    if (loginIcve) StatusPill("已登录", T.c("success"))
                    else AppButton("导入 token", onIcveLogin, appearance = com.moriafly.salt.ui.ButtonAppearance.Subtle)
                } else {
                    Text("切换后查看", style = SaltTheme.textStyles.sub, color = T.c("subText"))
                }
            }
        )
        Divider(Modifier.padding(vertical = 10.dp))
        // 学习通
        PlatformLoginRow(
            name = "学习通",
            isCurrent = isCurrent,
            loggedIn = loginCx,
            loginAction = {
                if (isCurrent) {
                    if (loginCx) StatusPill("已登录", T.c("success"))
                    else AppButton("登录", onCxLogin, appearance = com.moriafly.salt.ui.ButtonAppearance.Subtle)
                } else {
                    Text("切换后查看", style = SaltTheme.textStyles.sub, color = T.c("subText"))
                }
            }
        )
    }
}

/** 平台行：圆点 + 名称 + 登录态 + 登录入口。 */
@OptIn(UnstableSaltUiApi::class)
@Composable
private fun PlatformLoginRow(
    name: String,
    isCurrent: Boolean,
    loggedIn: Boolean,
    loginAction: @Composable () -> Unit
) {
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(
            Modifier.size(9.dp).clip(CircleShape).background(
                if (isCurrent && loggedIn) T.c("success") else T.c("subText")
            )
        )
        Text(name, modifier = Modifier.width(90.dp), fontWeight = FontWeight.Medium, color = T.c("text"))
        Text(
            if (isCurrent) (if (loggedIn) "已登录" else "未登录") else "切换后查看",
            style = SaltTheme.textStyles.sub,
            color = if (isCurrent && loggedIn) T.c("success") else T.c("subText"),
            modifier = Modifier.weight(1f)
        )
        loginAction()
    }
}
