package com.claude.videoeditor.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

object C {
    val Accent = Color(0xFFD97757)
    val AccentSoft = Color(0x33D97757)
    val Bg = Color(0xFF0F0E12)
    val Surface = Color(0xFF19181E)
    val Surface2 = Color(0xFF232129)
    val Surface3 = Color(0xFF2E2B35)
    val OnSurface = Color(0xFFF1EFEA)
    val Muted = Color(0xFFA9A39A)
    val Text = Color(0xFF8E6CEF)
    val Caption = Color(0xFF3FB7A6)
    val Sticker = Color(0xFFE0A030)
    val Overlay = Color(0xFF5B8DEF)
    val Music = Color(0xFF4CAF7A)
    val Voice = Color(0xFFE0608A)
    val Sfx = Color(0xFF9AA0A6)
}

@Composable
fun AppTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = C.Accent,
            onPrimary = Color.White,
            primaryContainer = Color(0xFF5A2E20),
            onPrimaryContainer = Color(0xFFFFDBCF),
            secondary = Color(0xFFE8A87C),
            secondaryContainer = Color(0xFF3A2C25),
            onSecondaryContainer = Color(0xFFFFDCC6),
            background = C.Bg,
            onBackground = C.OnSurface,
            surface = C.Surface,
            onSurface = C.OnSurface,
            surfaceVariant = C.Surface2,
            onSurfaceVariant = C.Muted,
            surfaceContainer = C.Surface,
            surfaceContainerHigh = C.Surface2,
            surfaceContainerHighest = C.Surface3,
            surfaceContainerLow = C.Surface,
            outline = Color(0xFF4A4650),
            outlineVariant = Color(0xFF34313A),
        ),
        content = content,
    )
}

/** Forces LTR for timelines/sliders inside the RTL app. */
@Composable
fun Ltr(content: @Composable () -> Unit) = CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr, content = content)

@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) =
    Text(text, fontSize = 12.sp, color = C.Muted, fontWeight = FontWeight.Medium, modifier = modifier)

/** Tool panel with a header (title + done). Used for all contextual tools (inline bottom sheet). */
@Composable
fun ToolPanel(title: String, onClose: () -> Unit, modifier: Modifier = Modifier, scroll: Boolean = true, actions: @Composable () -> Unit = {}, content: @Composable ColumnScope.() -> Unit) {
    Surface(color = C.Surface, shape = RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp), modifier = modifier.fillMaxWidth()) {
        Column {
            Box(Modifier.fillMaxWidth().padding(top = 6.dp), contentAlignment = Alignment.Center) {
                Box(Modifier.size(36.dp, 4.dp).clip(CircleShape).background(C.Surface3))
            }
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(title, fontWeight = FontWeight.Bold, fontSize = 15.sp, modifier = Modifier.weight(1f))
                actions()
                IconButton(onClick = onClose) { Icon(Icons.Filled.Check, "סיום", tint = C.Accent) }
            }
            val m = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)
            Column(if (scroll) m.verticalScroll(rememberScrollState()) else m, verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
        }
    }
}

/**
 * Slider with label and value. [onChange] is called live (use a merge key for undo), [onDone] at the end of a drag.
 */
@Composable
fun LabeledSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    format: (Float) -> String,
    onDone: () -> Unit = {},
    labelWidth: Dp = 70.dp,
    onChange: (Float) -> Unit,
) {
    var v by remember(value) { mutableFloatStateOf(value) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, fontSize = 13.sp, modifier = Modifier.width(labelWidth), maxLines = 1, overflow = TextOverflow.Ellipsis)
        Ltr {
            Slider(
                value = v.coerceIn(range.start, range.endInclusive),
                onValueChange = { v = it; onChange(it) },
                onValueChangeFinished = onDone,
                valueRange = range,
                colors = SliderDefaults.colors(inactiveTrackColor = C.Surface3),
                modifier = Modifier.weight(1f).height(36.dp),
            )
        }
        Text(format(v), fontSize = 12.sp, color = C.Muted, textAlign = TextAlign.Center, modifier = Modifier.widthIn(min = 44.dp))
    }
}

@Composable
fun ToolButton(icon: ImageVector, label: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, active: Boolean = false, tint: Color? = null) {
    Column(
        modifier.widthIn(min = 64.dp).clip(RoundedCornerShape(10.dp)).clickable(enabled = enabled, onClick = onClick).padding(horizontal = 6.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        val col = when {
            !enabled -> C.Muted.copy(alpha = 0.4f)
            active -> C.Accent
            else -> tint ?: C.OnSurface
        }
        Icon(icon, label, tint = col, modifier = Modifier.size(24.dp))
        Spacer(Modifier.height(3.dp))
        Text(label, fontSize = 11.sp, color = col, maxLines = 1)
    }
}

/** Selectable chip-like tile. */
@Composable
fun ChoiceTile(label: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, top: (@Composable () -> Unit)? = null) {
    Column(
        modifier.clip(RoundedCornerShape(10.dp))
            .background(if (selected) C.AccentSoft else C.Surface2)
            .border(1.5.dp, if (selected) C.Accent else Color.Transparent, RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        top?.invoke()
        Text(label, fontSize = 12.sp, color = if (selected) C.Accent else C.OnSurface, maxLines = 1)
    }
}

@Composable
fun ColorDot(color: Color, selected: Boolean, onClick: () -> Unit, size: Dp = 30.dp) {
    Box(
        Modifier.size(size).clip(CircleShape).background(color)
            .border(if (selected) 3.dp else 1.dp, if (selected) C.Accent else Color(0x55FFFFFF), CircleShape)
            .clickable(onClick = onClick)
    )
}

val PALETTE = listOf(
    0xFFFFFFFF, 0xFF000000, 0xFFFFD60A, 0xFFFF9F0A, 0xFFD97757, 0xFFFF453A, 0xFFFF375F, 0xFFBF5AF2,
    0xFF5E5CE6, 0xFF0A84FF, 0xFF64D2FF, 0xFF30D158, 0xFFA2845E, 0xFF8E8E93,
).map { it.toInt() }

@Composable
fun EmptyHint(text: String, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().heightIn(min = 60.dp).padding(12.dp), contentAlignment = Alignment.Center) {
        Text(text, color = C.Muted, fontSize = 13.sp, textAlign = TextAlign.Center)
    }
}
