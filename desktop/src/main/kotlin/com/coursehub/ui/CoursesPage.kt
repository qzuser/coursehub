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
internal fun CoursesPage(state: AppState) {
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
    TaskProgressCard(state)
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
internal fun CourseRow(course: Course, selected: Boolean, onToggle: () -> Unit) {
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
internal fun platformShort(p: String) = when (p) {
    "智慧树" -> "树"
    "智慧职教" -> "职"
    "学习通" -> "通"
    else -> "课"
}
