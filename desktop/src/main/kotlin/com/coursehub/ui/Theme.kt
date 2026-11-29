package com.coursehub.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import com.moriafly.salt.ui.SaltTheme
import com.moriafly.salt.ui.UnstableSaltUiApi

/**
 * 语义色板，对齐 Python 版 koliten 的 `T.c("key")` 设计语言：
 * 颜色只表达状态或交互，不用于单纯分区。底层委托 SaltUI 主题，天然支持明暗双主题。
 */
object T {
    @OptIn(UnstableSaltUiApi::class)
    @Composable
    fun c(key: String): Color = when (key) {
        "bg" -> SaltTheme.colors.background
        "surface" -> SaltTheme.colors.subBackground
        "text" -> SaltTheme.colors.text
        "subText" -> SaltTheme.colors.subText
        "stroke" -> SaltTheme.colors.stroke
        "highlight" -> SaltTheme.colors.highlight
        "onHighlight" -> SaltTheme.colors.onHighlight
        "success" -> SaltTheme.colors.success
        "warning" -> SaltTheme.colors.warning
        "error" -> SaltTheme.colors.error
        "popup" -> SaltTheme.colors.popup
        else -> SaltTheme.colors.text
    }
}
