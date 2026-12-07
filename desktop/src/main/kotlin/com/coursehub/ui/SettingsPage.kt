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
internal fun SettingsPage(state: AppState) {
    SectionCard("档案", "多账号数据互相隔离") {
        SettingText("当前档案", state.currentProfile)
        Subtitle("用户数据在 dist/profiles/<档案> 下，切换档案会同时切换 config/state/logs")
    }
    SectionCard("智慧树", "怕并发不怕倍速，保持 -j 1 最稳") {
        SettingSwitch("题库门禁（requireAll）", state.settings.requireAllAnswers, { v -> state.updateSettings { it.copy(requireAllAnswers = v) } })
        SettingSwitch("启用题库查询", state.settings.tikuEnabled, { v -> state.updateSettings { it.copy(tikuEnabled = v) } })
        SettingNumber("并发数", state.settings.zhsThreads, 1..1, "智慧树固定 1") { v -> state.updateSettings { it.copy(zhsThreads = v) } }
        SettingNumber("倍速", state.settings.zhsSpeed, 1..100, "4x 稳定") { v -> state.updateSettings { it.copy(zhsSpeed = v) } }
    }
    SectionCard("学习通", "能多线程，别提倍速") {
        SettingNumber("并发数", state.settings.cxThreads, 4..8, "别提倍速") { v -> state.updateSettings { it.copy(cxThreads = v) } }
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
internal fun SettingText(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, modifier = Modifier.weight(1f), color = T.c("text"))
        Text(value, style = SaltTheme.textStyles.sub, color = T.c("highlight"))
    }
}
@OptIn(UnstableSaltUiApi::class)
@Composable
internal fun SettingSwitch(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, modifier = Modifier.weight(1f), color = T.c("text"))
        AppSwitch(checked, onChange)
    }
}
/** 设置行：左侧 label + 小字 hint，右侧 － [数字] ＋ 三个 Subtle 按钮，范围用 coerceIn 限制。 */
@OptIn(UnstableSaltUiApi::class)
@Composable
internal fun SettingNumber(label: String, value: Int, range: IntRange, hint: String, onChange: (Int) -> Unit) {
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
