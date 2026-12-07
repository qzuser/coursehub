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
internal fun MetricCard(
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
internal fun SectionCard(title: String, subtitle: String, content: @Composable ColumnScope.() -> Unit) {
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

/** 可视化实时进度面板：刷课/作业不必看日志也能看到当前跑到哪。 */
@OptIn(UnstableSaltUiApi::class)
@Composable
internal fun TaskProgressCard(state: com.coursehub.AppState) {
    val p = state.taskProgress
    Card(modifier = Modifier.fillMaxWidth(), color = T.c("surface")) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            val title = when (p.kind) {
                "brush" -> "正在刷课"
                "homework" -> "正在做作业"
                else -> "暂无任务"
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(title, fontWeight = FontWeight.SemiBold, color = T.c("text"))
                if (p.running) StatusPill("进行中", T.c("highlight"))
            }

            if (p.kind.isEmpty()) {
                Text("开始刷课或做作业后，这里会实时显示进度。",
                    style = SaltTheme.textStyles.sub, color = T.c("subText"))
            } else if (!p.running) {
                Text("上次任务已完成：${if (p.kind == "brush") "刷课" else "做作业"} · ${p.taskName}",
                    style = SaltTheme.textStyles.sub, color = T.c("success"))
            } else {
                // 总进度：((courseIndex-1)*100 + coursePct)/courseTotal
                ProgressRow(
                    label = "总进度 ${p.overallPct}%（第 ${p.courseIndex}/${p.courseTotal} 门）",
                    pct = p.overallPct,
                    tone = T.c("highlight")
                )
                Spacer(Modifier.height(2.dp))
                Text(p.taskName, fontWeight = FontWeight.Medium, color = T.c("text"), maxLines = 1, overflow = TextOverflow.Ellipsis)
                ProgressRow(
                    label = "课程进度 ${p.coursePct}%",
                    pct = p.coursePct,
                    tone = T.c("success")
                )
                if (p.detail.isNotBlank()) {
                    Text(p.detail, style = SaltTheme.textStyles.sub, color = T.c("subText"),
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                if (p.totalCount > 0) {
                    Text("已完成 ${p.doneCount}/${p.totalCount}",
                        style = SaltTheme.textStyles.sub, color = T.c("highlight"))
                }
            }
        }
    }
}

/** 一条标签 + 进度条，复用 CourseRow 的圆角条形视觉。 */
@Composable
private fun ProgressRow(label: String, pct: Int, tone: Color) {
    Text(label, style = SaltTheme.textStyles.sub, color = T.c("subText"))
    Spacer(Modifier.height(5.dp))
    Box(Modifier.fillMaxWidth().height(7.dp).clip(RoundedCornerShape(50)).background(T.c("stroke"))) {
        Box(
            Modifier.fillMaxWidth((pct.coerceIn(0, 100) / 100f)).fillMaxHeight()
                .clip(RoundedCornerShape(50)).background(tone)
        )
    }
}
