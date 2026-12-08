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
internal fun PlatformLoginPage(state: AppState) {
    // 每个档案的登录态独立读取一次，避免卡片间串号
    LaunchedEffect(state.profiles) {
        state.profiles.forEach { (slug, _) -> state.refreshLoginFor(slug) }
    }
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
            val flags = state.loginFlags[slug]
            ProfileLoginCard(
                state = state,
                slug = slug,
                name = name,
                isCurrent = slug == state.currentProfile,
                loginZhS = flags?.zhs ?: false,
                loginIcve = flags?.icve ?: false,
                loginCx = flags?.cx ?: false,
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
            onDismiss = { state.cancelQr(qrSession, "zhs"); qrBase64 = null; qrSession = ""; qrStatus = "" },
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
internal fun ProfileLoginCard(
    state: AppState,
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
                    if (loginZhS) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            StatusPill("已登录", T.c("success"))
                            AppButton("清除", { state.clearLogin(slug, "zhs") }, appearance = com.moriafly.salt.ui.ButtonAppearance.Subtle)
                        }
                    }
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
                    if (loginIcve) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            StatusPill("已登录", T.c("success"))
                            AppButton("清除", { state.clearLogin(slug, "icve") }, appearance = com.moriafly.salt.ui.ButtonAppearance.Subtle)
                        }
                    }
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
                    if (loginCx) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            StatusPill("已登录", T.c("success"))
                            AppButton("清除", { state.clearLogin(slug, "chaoxing") }, appearance = com.moriafly.salt.ui.ButtonAppearance.Subtle)
                        }
                    }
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
internal fun PlatformLoginRow(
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
