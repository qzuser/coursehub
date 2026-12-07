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
internal fun LogsPage(state: AppState) {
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
internal fun LoadingBlock(text: String) {
    Box(Modifier.fillMaxWidth().padding(vertical = 56.dp), contentAlignment = Alignment.Center) {
        Text(text, style = SaltTheme.textStyles.sub, color = T.c("subText"))
    }
}
@OptIn(UnstableSaltUiApi::class)
@Composable
internal fun LogRow(line: LogLine) {
    val level = line.level.lowercase()
    val color = when (level) {
        "err", "error" -> T.c("error")
        "warn" -> T.c("warning")
        "ok" -> T.c("success")
        "info", "dim" -> T.c("subText")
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
