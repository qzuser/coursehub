package com.coursehub.ui

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Person
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.coursehub.AppState
import com.coursehub.model.Section
import com.moriafly.salt.ui.Card
import com.moriafly.salt.ui.Icon
import com.moriafly.salt.ui.SaltTheme
import com.moriafly.salt.ui.Text
import com.moriafly.salt.ui.UnstableSaltUiApi
import kotlinx.coroutines.delay

@OptIn(UnstableSaltUiApi::class)
@Composable
fun AppRoot(state: AppState) {
    state.toast?.let { message ->
        LaunchedEffect(message) {
            delay(2600)
            state.clearToast()
        }
    }
    Row(Modifier.fillMaxSize().background(T.c("bg"))) {
        Sidebar(state)
        Column(Modifier.weight(1f)) { MainSurface(state) }
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
        state.toast?.let { message ->
            Box(
                modifier = Modifier
                    .padding(bottom = 28.dp)
                    .clip(RoundedCornerShape(50))
                    .background(T.c("popup"))
                    .padding(horizontal = 20.dp, vertical = 11.dp)
            ) {
                Text(message, style = SaltTheme.textStyles.main, color = T.c("text"))
            }
        }
    }
}

@Composable
private fun MainSurface(state: AppState) {
    Column(Modifier.fillMaxSize().background(T.c("bg"))) {
        Box(Modifier.fillMaxWidth().padding(horizontal = 30.dp, vertical = 20.dp)) {
            PageHeader(
                section = state.section,
                connected = state.backendStatus == "就绪",
                darkTheme = state.darkTheme,
                onRefresh = {
                    state.refreshProfiles(); state.refreshLogin(); state.refreshCourses()
                    state.showToast("已刷新当前页面")
                },
                onToggleTheme = { state.toggleTheme() }
            )
        }
        Divider()
        Box(Modifier.weight(1f).fillMaxWidth()) {
            Crossfade(
                targetState = state.section,
                animationSpec = tween(durationMillis = 180),
                label = "page"
            ) { target ->
                PageContent(state, target)
            }
        }
    }
}

@OptIn(UnstableSaltUiApi::class)
@Composable
private fun Sidebar(state: AppState) {
    val sidebarColor = if (state.darkTheme) Color(0xFF141A21) else Color(0xFFF5F6F8)
    Column(
        modifier = Modifier
            .width(232.dp)
            .fillMaxHeight()
            .background(sidebarColor)
            .padding(14.dp)
    ) {
        Brand(state)
        Spacer(Modifier.height(10.dp))
        ProfileSwitcher(state)
        Spacer(Modifier.height(14.dp))
        Caption("工作台")
        Spacer(Modifier.height(6.dp))
        LazyColumn(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            items(Section.entries) { section ->
                NavRow(
                    section = section,
                    active = state.section == section,
                    onClick = { state.navigate(section) }
                )
            }
        }
        StatusCard(state)
    }
}

@OptIn(UnstableSaltUiApi::class)
@Composable
private fun Brand(state: AppState) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            modifier = Modifier.size(40.dp).clip(RoundedCornerShape(11.dp))
                .background(T.c("highlight").copy(alpha = 0.14f)),
            contentAlignment = Alignment.Center
        ) {
            Text("C", color = T.c("highlight"), fontWeight = FontWeight.Bold, fontSize = 20.sp)
        }
        Column(Modifier.weight(1f)) {
            Text("CourseHub", color = T.c("text"), fontWeight = FontWeight.Bold, fontSize = 17.sp)
            Text("刷课中枢", style = SaltTheme.textStyles.sub, color = T.c("subText"))
        }
        Box(
            Modifier.size(8.dp).clip(CircleShape)
                .background(if (state.backendStatus == "就绪") T.c("success") else T.c("subText"))
        )
    }
}

@OptIn(UnstableSaltUiApi::class)
@Composable
private fun ProfileSwitcher(state: AppState) {
    var expanded by remember { mutableStateOf(false) }
    var newName by remember { mutableStateOf("") }
    var showNew by remember { mutableStateOf(false) }
    val currentName = state.profiles.firstOrNull { it.first == state.currentProfile }?.second
        ?: state.currentProfile

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(T.c("surface"))
    ) {
        // 当前档案行（点击展开/收起）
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
                Text("当前档案", style = SaltTheme.textStyles.sub, color = T.c("subText"), fontSize = 10.sp)
                Text(currentName, color = T.c("text"), fontWeight = FontWeight.Medium, maxLines = 1)
            }
            Icon(
                if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                null, modifier = Modifier.size(18.dp), tint = T.c("subText")
            )
        }

        if (expanded) {
            Divider(Modifier.padding(horizontal = 12.dp))
            // 档案列表
            state.profiles.forEach { (slug, name) ->
                val active = slug == state.currentProfile
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(if (active) T.c("highlight").copy(alpha = 0.12f) else Color.Transparent)
                        .clickable {
                            if (!active) state.switchProfile(slug)
                            expanded = false
                        }
                        .padding(horizontal = 16.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        Modifier.size(7.dp).clip(CircleShape)
                            .background(if (active) T.c("highlight") else T.c("stroke"))
                    )
                    Text(name, color = if (active) T.c("highlight") else T.c("text"),
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                        modifier = Modifier.weight(1f), maxLines = 1)
                    if (active) Text("✓", color = T.c("highlight"), fontSize = 12.sp)
                }
            }
            Divider(Modifier.padding(horizontal = 12.dp))
            // 新建档案
            if (showNew) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Box(Modifier.weight(1f)) {
                        TextField(newName, { newName = it }, "档案名称")
                    }
                    AppButton("加", {
                        if (newName.isNotBlank()) {
                            state.createProfile(newName.trim())
                            newName = ""
                            showNew = false
                            expanded = false
                        }
                    })
                }
            } else {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { showNew = true }
                        .padding(horizontal = 16.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text("＋", color = T.c("highlight"), fontSize = 15.sp)
                    Text("新建档案", style = SaltTheme.textStyles.sub, color = T.c("highlight"))
                }
            }
        }
    }
}

@OptIn(UnstableSaltUiApi::class)
@Composable
private fun NavRow(section: Section, active: Boolean, onClick: () -> Unit) {
    val background = if (active) T.c("highlight").copy(alpha = 0.13f) else Color.Transparent
    val foreground = if (active) T.c("highlight") else T.c("text")
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(9.dp))
            .background(background)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Icon(section.icon, section.title, modifier = Modifier.size(18.dp), tint = foreground)
        Text(
            section.title,
            modifier = Modifier.weight(1f),
            color = foreground,
            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1
        )
    }
}

@OptIn(UnstableSaltUiApi::class)
@Composable
private fun StatusCard(state: AppState) {
    Card(modifier = Modifier.fillMaxWidth().padding(top = 10.dp), color = T.c("surface")) {
        Column(Modifier.padding(13.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(
                    if (state.backendStatus == "就绪") Icons.Outlined.CheckCircle else Icons.Outlined.CloudOff,
                    null,
                    modifier = Modifier.size(16.dp),
                    tint = if (state.backendStatus == "就绪") T.c("success") else T.c("error")
                )
                Text("引擎：${state.backendStatus}", style = SaltTheme.textStyles.sub,
                    color = if (state.backendStatus == "就绪") T.c("subText") else T.c("error"))
            }
            Text("档案：${state.currentProfile}", style = SaltTheme.textStyles.sub, color = T.c("subText"))
        }
    }
}
