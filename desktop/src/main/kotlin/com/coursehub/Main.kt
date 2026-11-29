package com.coursehub

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import com.coursehub.ui.AppRoot
import com.moriafly.salt.ui.SaltConfigs
import com.moriafly.salt.ui.SaltTheme
import com.moriafly.salt.ui.UnstableSaltUiApi
import com.moriafly.salt.ui.window.DesktopCaptionBar
import com.moriafly.salt.ui.window.LocalSaltWindowInfo
import com.moriafly.salt.ui.window.SaltWindow
import com.moriafly.salt.ui.window.SaltWindowBackgroundType
import com.moriafly.salt.ui.window.SaltWindowProperties

@OptIn(ExperimentalComposeUiApi::class, UnstableSaltUiApi::class)
fun main() = application {
    val state = remember { AppState() }
    val appIcon = painterResource("app-icon.png")
    LaunchedEffect(Unit) {
        state.load()
    }

    SaltTheme(configs = SaltConfigs.default(isDarkTheme = state.darkTheme)) {
        SaltWindow(
            onCloseRequest = ::exitApplication,
            state = rememberWindowState(
                size = DpSize(1280.dp, 820.dp),
                position = WindowPosition.Aligned(Alignment.Center)
            ),
            title = "CourseHub · 刷课中枢",
            icon = appIcon,
            resizable = true,
            properties = SaltWindowProperties.default(
                captionButtonIsDarkTheme = state.darkTheme,
                backgroundType = when {
                    SaltWindowBackgroundType.Mica.isSupported() -> SaltWindowBackgroundType.Mica
                    SaltWindowBackgroundType.Vibrancy.isSupported() -> SaltWindowBackgroundType.Vibrancy
                    else -> SaltWindowBackgroundType.None
                },
                backgroundIsDarkTheme = state.darkTheme
            )
        ) {
            AppRoot(state)
            DesktopCaptionBar {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.CenterStart
                ) {
                    androidx.compose.material.Text(
                        "CourseHub · 刷课中枢",
                        color = com.moriafly.salt.ui.SaltTheme.colors.text,
                        style = com.moriafly.salt.ui.SaltTheme.textStyles.sub
                    )
                }
            }
            com.moriafly.salt.ui.window.CaptionBarHitTest()
        }
    }
}
