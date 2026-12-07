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

@OptIn(UnstableSaltUiApi::class)
@Composable
internal fun ToolsPage(state: AppState) {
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
                            state.selectProfile("")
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
                                state.selectProfile(slug)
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
        Subtitle("Token 存储于 state/secrets.ini，本地备份 question-bank.db")
    }
    if (qrBase64 != null) {
        QrLoginDialog(
            base64 = qrBase64!!,
            sessionId = qrSession,
            status = qrStatus,
            onStatus = { qrStatus = it },
            onDismiss = { state.cancelQr(qrSession); qrBase64 = null; qrSession = ""; qrStatus = "" },
            onPoll = { sid, cb -> state.pollQr(sid, cb) },
            onSuccess = { state.showToast("扫码登录成功") },
            onToast = { msg -> state.showToast(msg) }
        )
    }
}
@OptIn(UnstableSaltUiApi::class)
@Composable
internal fun QrLoginDialog(
    base64: String,
    sessionId: String,
    status: String,
    onStatus: (String) -> Unit,
    onDismiss: () -> Unit,
    onPoll: (String, (String, String) -> Unit) -> Unit,
    onSuccess: () -> Unit,
    onToast: (String) -> Unit
) {
    val image: ImageBitmap? = remember(base64) {
        runCatching {
            org.jetbrains.skia.Image.makeFromEncoded(Base64.getDecoder().decode(base64))
                .toComposeImageBitmap()
        }.getOrNull()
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
                if (image != null) {
                    Image(bitmap = image, contentDescription = "登录二维码", modifier = Modifier.size(240.dp))
                } else {
                    Box(Modifier.size(240.dp).clip(RoundedCornerShape(12.dp)).background(T.c("surface")))
                    Text("二维码解码失败", style = SaltTheme.textStyles.sub, color = T.c("error"))
                }
                Text(status, style = SaltTheme.textStyles.sub, color = T.c("subText"))
                AppButton("关闭", onDismiss, appearance = com.moriafly.salt.ui.ButtonAppearance.Subtle)
            }
        }
    }
}
@OptIn(UnstableSaltUiApi::class)
@Composable
internal fun ToolRow(name: String, detail: String, icon: ImageVector, onClick: () -> Unit) {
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
