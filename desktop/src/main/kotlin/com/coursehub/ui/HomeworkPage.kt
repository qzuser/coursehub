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
internal fun HomeworkPage(state: AppState) {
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
    // 做作业按钮 + 实时进度面板
    Row(modifier = Modifier.fillMaxWidth()) {
        AppButton(
            "做选中作业（会真实提交）",
            { state.doSelectedHomework() },
            enabled = !state.busy && state.selectedHomework.isNotEmpty(),
            modifier = Modifier.fillMaxWidth()
        )
    }
    TaskProgressCard(state)
}
@OptIn(UnstableSaltUiApi::class)
@Composable
internal fun HomeworkRow(hw: Homework, selected: Boolean, onToggle: () -> Unit) {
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
