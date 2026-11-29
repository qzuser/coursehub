package com.coursehub.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.DarkMode
import androidx.compose.material.icons.outlined.LightMode
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.coursehub.model.Section
import com.moriafly.salt.ui.Button
import com.moriafly.salt.ui.ButtonAppearance
import com.moriafly.salt.ui.ButtonIntent
import com.moriafly.salt.ui.Card
import com.moriafly.salt.ui.ControlSize
import com.moriafly.salt.ui.Icon
import com.moriafly.salt.ui.SaltTheme
import com.moriafly.salt.ui.Switcher
import com.moriafly.salt.ui.Text
import com.moriafly.salt.ui.UnstableSaltUiApi

/** koliten 字体分级：字重表达层级，颜色只表达状态。 */
@OptIn(UnstableSaltUiApi::class)
@Composable
fun Title(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier = modifier, style = SaltTheme.textStyles.largeTitle, color = T.c("text"))
}

@OptIn(UnstableSaltUiApi::class)
@Composable
fun Subtitle(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier = modifier, style = SaltTheme.textStyles.sub, color = T.c("subText"))
}

@OptIn(UnstableSaltUiApi::class)
@Composable
fun Body(text: String, modifier: Modifier = Modifier, color: Color = T.c("text"), maxLines: Int = Int.MAX_VALUE) {
    Text(text, modifier = modifier, style = SaltTheme.textStyles.main, color = color, maxLines = maxLines, overflow = TextOverflow.Ellipsis)
}

@Composable
fun Caption(text: String, modifier: Modifier = Modifier) {
    Text(
        text.uppercase(),
        modifier = modifier.padding(horizontal = 4.dp),
        fontSize = 11.sp,
        fontWeight = FontWeight.SemiBold,
        color = T.c("subText")
    )
}

@OptIn(UnstableSaltUiApi::class)
@Composable
fun SurfaceCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Card(modifier = modifier, color = T.c("surface")) {
        Column(content = content)
    }
}

@OptIn(UnstableSaltUiApi::class)
@Composable
fun PageHeader(
    section: Section,
    connected: Boolean,
    darkTheme: Boolean,
    onRefresh: () -> Unit,
    onToggleTheme: () -> Unit,
    actions: (@Composable RowScope.() -> Unit)? = null
) {
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(modifier = Modifier.weight(1f)) {
            Title(section.title)
            Spacer(Modifier.height(4.dp))
            Subtitle(section.subtitle)
        }
        StatusPill(if (connected) "引擎就绪" else "引擎未就绪", if (connected) T.c("success") else T.c("error"))
        Spacer(Modifier.width(10.dp))
        actions?.invoke(this)
        CircleIconButton(Icons.Outlined.Refresh, "刷新", onRefresh)
        Spacer(Modifier.width(8.dp))
        CircleIconButton(if (darkTheme) Icons.Outlined.LightMode else Icons.Outlined.DarkMode, "切换主题", onToggleTheme)
    }
}

/** 勾选框（SaltUI 配色）。 */
@Composable
fun CheckBox(checked: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(20.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(if (checked) T.c("highlight") else Color.Transparent)
            .border(2.dp, if (checked) T.c("highlight") else T.c("stroke"), RoundedCornerShape(6.dp))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        if (checked) Icon(Icons.Outlined.Check, null, modifier = Modifier.size(14.dp), tint = T.c("onHighlight"))
    }
}

@Composable
fun CircleIconButton(icon: ImageVector, description: String, onClick: () -> Unit, enabled: Boolean = true) {
    Box(
        modifier = Modifier
            .size(36.dp)
            .clip(CircleShape)
            .background(T.c("surface"))
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            icon,
            contentDescription = description,
            tint = if (enabled) T.c("text") else T.c("subText"),
            modifier = Modifier.size(18.dp)
        )
    }
}

@Composable
fun StatusPill(text: String, color: Color, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .background(color.copy(alpha = 0.12f))
            .padding(horizontal = 11.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        Box(Modifier.size(7.dp).clip(CircleShape).background(color))
        Text(text, style = SaltTheme.textStyles.sub, color = color, fontWeight = FontWeight.Medium)
    }
}

@OptIn(UnstableSaltUiApi::class)
@Composable
fun AppButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    appearance: ButtonAppearance = ButtonAppearance.Filled,
    intent: ButtonIntent = ButtonIntent.Normal,
    icon: ImageVector? = null
) {
    Button(
        onClick = onClick,
        text = text,
        modifier = modifier,
        enabled = enabled,
        appearance = appearance,
        intent = intent,
        size = ControlSize.Regular,
        leadingIcon = icon?.let { { Icon(it, contentDescription = null, modifier = Modifier.size(16.dp)) } }
    )
}

@OptIn(UnstableSaltUiApi::class)
@Composable
fun AppSwitch(checked: Boolean, onChange: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    Switcher(state = checked, onChange = onChange, modifier = modifier)
}

@Composable
fun TextField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    singleLine: Boolean = true
) {
    val shape = RoundedCornerShape(10.dp)
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier
            .clip(shape)
            .background(T.c("surface"))
            .border(1.dp, T.c("stroke"), shape),
        singleLine = singleLine,
        textStyle = SaltTheme.textStyles.main.copy(color = T.c("text")),
        cursorBrush = SolidColor(T.c("highlight")),
        decorationBox = { inner ->
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(if (singleLine) 44.dp else 110.dp)
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                contentAlignment = if (singleLine) Alignment.CenterStart else Alignment.TopStart
            ) {
                if (value.isBlank()) Subtitle(placeholder)
                inner()
            }
        }
    )
}

@Composable
fun Divider(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().height(1.dp).background(T.c("stroke")))
}

@OptIn(UnstableSaltUiApi::class)
@Composable
fun EmptyState(title: String, description: String) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(vertical = 72.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Title(title)
        Spacer(Modifier.height(8.dp))
        Subtitle(description)
    }
}
