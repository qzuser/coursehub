package com.coursehub.model

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Assignment
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.Dashboard
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.automirrored.outlined.Login
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.ui.graphics.vector.ImageVector

enum class Section(
    val title: String,
    val subtitle: String,
    val icon: ImageVector
) {
    OVERVIEW("总览", "一切从这里开始，掌握刷课全局", Icons.Outlined.Dashboard),
    PLATFORM_LOGIN("平台登录", "智慧树扫码登录，账号状态一目了然", Icons.AutoMirrored.Outlined.Login),
    COURSES("课程", "三个平台的所有课程，一目了然", Icons.Outlined.Description),
    HOMEWORK("作业", "扫描、做题、提交，进度尽在掌握", Icons.Outlined.Assignment),
    TOOLS("工具", "登录态、题库、缓存等实用工具", Icons.Outlined.Build),
    SETTINGS("设置", "按你的节奏调整每个细节", Icons.Outlined.Settings),
    LOGS("日志", "每一次运行都有迹可循", Icons.Outlined.Terminal)
}

data class Settings(
    val profile: String = "default",
    val deviceTag: String = "zhs",
    val zhsThreads: Int = 1,
    val zhsSpeed: Int = 4,
    val cxThreads: Int = 4,
    val requireAllAnswers: Boolean = true,
    val tikuEnabled: Boolean = true,
    val autoUpdate: Boolean = true
)

data class Course(
    val platform: String,
    val name: String,
    val teacher: String = "",
    val progress: Int = 0,
    val total: Int = 0,
    val key: String = "",
    val platformKey: String = ""
)

data class Homework(
    val platform: String,
    val courseName: String,
    val title: String,
    val total: Int,
    val submitted: Int,
    val state: String = "未提交",
    val key: String = "",
    val courseIndex: Int = 0
)
