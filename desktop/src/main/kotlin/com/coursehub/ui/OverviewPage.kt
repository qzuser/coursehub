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
import androidx.compose.ui.text.input.PasswordVisualTransformation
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

@OptIn(UnstableSaltUiApi::class)
@Composable
internal fun OverviewPage(state: AppState) {
    // 已登录账号数：当前档案任一平台已登录则记为已登录
    val loggedInCount = if (state.loginZhS || state.loginIcve || state.loginCx) 1 else 0
    // 账号卡片：切换当前档案，switchProfile 会自动刷新登录态与课程
    AccountCard(state)
    TaskProgressCard(state)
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
internal fun AccountCard(state: AppState) {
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
internal fun QrLoginContent(slug: String, platform: String, state: AppState, onDismiss: () -> Unit) {
    var sessionId by remember { mutableStateOf("") }
    var base64 by remember { mutableStateOf<String?>(null) }
    var status by remember { mutableStateOf("正在生成二维码…") }
    // 关闭弹窗（含成功/失败自动关闭）时取消会话，避免后台继续轮询。
    fun dismiss() {
        state.cancelQr(sessionId, platform)
        onDismiss()
    }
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
                        dismiss()
                    }
                    "failed", "expired" -> {
                        state.showToast(if (msg.isBlank()) "扫码登录失败或已过期" else "扫码登录：$msg")
                        dismiss()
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
        if (!qr.isNullOrBlank()) {
            val image: ImageBitmap? = remember(qr) {
                runCatching {
                    org.jetbrains.skia.Image.makeFromEncoded(Base64.getDecoder().decode(qr))
                        .toComposeImageBitmap()
                }.getOrElse {
                    state.showToast("二维码解码失败：${it.message}")
                    null
                }
            }
            if (image != null) {
                Image(bitmap = image, contentDescription = "登录二维码", modifier = Modifier.size(240.dp))
            } else {
                Box(Modifier.size(240.dp).clip(RoundedCornerShape(12.dp)).background(T.c("surface")))
            }
        } else {
            Box(Modifier.size(240.dp).clip(RoundedCornerShape(12.dp)).background(T.c("surface")))
        }
        Text(status, style = SaltTheme.textStyles.sub, color = T.c("subText"))
        AppButton("关闭", ::dismiss, appearance = com.moriafly.salt.ui.ButtonAppearance.Subtle)
    }
}
/** 学习通登录弹窗：扫码 / 账密两个 tab。 */
@OptIn(UnstableSaltUiApi::class)
@Composable
internal fun CxLoginDialog(slug: String, state: AppState, onDismiss: () -> Unit) {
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
internal fun CxPasswordTab(slug: String, state: AppState, onDismiss: () -> Unit) {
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
        singleLine = true, modifier = Modifier.fillMaxWidth(), colors = fieldColors,
        visualTransformation = PasswordVisualTransformation()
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
                    pass = ""  // 无论成功失败都清掉内存中的密码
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
    androidx.compose.runtime.DisposableEffect(Unit) {
        onDispose { pass = "" }  // 弹窗销毁时清理敏感输入
    }
}
/** 智慧职教 token 导入弹窗。 */
@OptIn(UnstableSaltUiApi::class)
@Composable
internal fun IcveTokenDialog(slug: String, state: AppState, onDismiss: () -> Unit) {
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
