@file:OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)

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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.material3.Typography
import com.claude.videoeditor.R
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
    val Accent = Color(0xFFFF7A59)
    val AccentSoft = Color(0x26FF7A59)
    val Pink = Color(0xFFFF4F8B)
    val Violet = Color(0xFF8B5CF6)
    val Bg = Color(0xFF07070A)
    val Surface = Color(0xFF111015)
    val Surface2 = Color(0xFF1B1A21)
    val Surface3 = Color(0xFF29272F)
    val Glass = Color(0x14FFFFFF)
    val GlassBorder = Color(0x1FFFFFFF)
    val OnSurface = Color(0xFFF5F3F7)
    val Muted = Color(0xFF9C98A6)
    val Text = Color(0xFF8E6CEF)
    val Caption = Color(0xFF3FB7A6)
    val Sticker = Color(0xFFE0A030)
    val Overlay = Color(0xFF5B8DEF)
    val Music = Color(0xFF4CAF7A)
    val Voice = Color(0xFFE0608A)
    val Sfx = Color(0xFF9AA0A6)
}

/** Brand gradients. */
object G {
    val brand = Brush.linearGradient(listOf(Color(0xFFFF8A4C), Color(0xFFFF4F8B), Color(0xFF8B5CF6)))
    val brandH = Brush.horizontalGradient(listOf(Color(0xFFFF8A4C), Color(0xFFFF4F8B), Color(0xFF8B5CF6)))
    val warm = Brush.linearGradient(listOf(Color(0xFFFF8A4C), Color(0xFFFF4F8B)))
    val cool = Brush.linearGradient(listOf(Color(0xFF8B5CF6), Color(0xFF3B82F6)))
    val scrim = Brush.verticalGradient(listOf(Color.Transparent, Color(0xE6000000)))
    val glassBorder = Brush.linearGradient(listOf(Color(0x40FFFFFF), Color(0x08FFFFFF)))
}

private fun rubik(w: Int) = Font(R.font.rubik_variable, FontWeight(w), variationSettings = FontVariation.Settings(FontVariation.weight(w)))

val Rubik = FontFamily(rubik(300), rubik(400), rubik(500), rubik(600), rubik(700), rubik(800), rubik(900))

private fun appTypography(): Typography {
    val t = Typography()
    fun TextStyle.r() = copy(fontFamily = Rubik)
    return Typography(
        displayLarge = t.displayLarge.r(), displayMedium = t.displayMedium.r(), displaySmall = t.displaySmall.r(),
        headlineLarge = t.headlineLarge.r(), headlineMedium = t.headlineMedium.r(), headlineSmall = t.headlineSmall.r(),
        titleLarge = t.titleLarge.r(), titleMedium = t.titleMedium.r(), titleSmall = t.titleSmall.r(),
        bodyLarge = t.bodyLarge.r(), bodyMedium = t.bodyMedium.r(), bodySmall = t.bodySmall.r(),
        labelLarge = t.labelLarge.r(), labelMedium = t.labelMedium.r(), labelSmall = t.labelSmall.r(),
    )
}

/** Frosted-glass surface. */
fun Modifier.glass(shape: Shape = RoundedCornerShape(20.dp), alpha: Float = 1f): Modifier =
    this.clip(shape).background(C.Glass.copy(alpha = 0.08f * alpha)).border(1.dp, G.glassBorder, shape)

/** Pill button with the brand gradient. */
@Composable
fun GradientButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, icon: ImageVector? = null, enabled: Boolean = true, height: Dp = 44.dp) {
    Row(
        modifier.height(height).clip(CircleShape)
            .background(if (enabled) G.brandH else Brush.horizontalGradient(listOf(C.Surface3, C.Surface3)))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 18.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center,
    ) {
        if (icon != null) { Icon(icon, null, tint = Color.White, modifier = Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)) }
        Text(text, color = if (enabled) Color.White else C.Muted, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
    }
}

/** Text filled with the brand gradient. */
@Composable
fun GradientText(text: String, fontSize: androidx.compose.ui.unit.TextUnit, modifier: Modifier = Modifier, weight: FontWeight = FontWeight.Bold) {
    Text(text, modifier = modifier, style = TextStyle(brush = G.brandH, fontSize = fontSize, fontWeight = weight, fontFamily = Rubik))
}

@Composable
fun AppTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        typography = appTypography(),
        colorScheme = darkColorScheme(
            primary = C.Accent,
            onPrimary = Color.White,
            primaryContainer = Color(0xFF4A2030),
            onPrimaryContainer = Color(0xFFFFD9E2),
            secondary = C.Pink,
            secondaryContainer = Color(0xFF35203A),
            onSecondaryContainer = Color(0xFFF5D9FF),
            tertiary = C.Violet,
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
            outline = Color(0xFF3E3B46),
            outlineVariant = Color(0xFF26242C),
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
    val shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
    Surface(color = C.Surface, shape = shape, modifier = modifier.fillMaxWidth().border(1.dp, G.glassBorder, shape)) {
        Column {
            Box(Modifier.fillMaxWidth().padding(top = 8.dp), contentAlignment = Alignment.Center) {
                Box(Modifier.size(40.dp, 4.dp).clip(CircleShape).background(C.Surface3))
            }
            Row(Modifier.fillMaxWidth().padding(start = 18.dp, end = 10.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(title, fontWeight = FontWeight.Bold, fontSize = 17.sp, modifier = Modifier.weight(1f))
                actions()
                Box(
                    Modifier.size(34.dp).clip(CircleShape).background(G.brand).clickable(onClick = onClose),
                    contentAlignment = Alignment.Center,
                ) { Icon(Icons.Filled.Check, "סיום", tint = Color.White, modifier = Modifier.size(20.dp)) }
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
                colors = SliderDefaults.colors(thumbColor = Color.White, activeTrackColor = C.Accent, inactiveTrackColor = C.Surface3),
                modifier = Modifier.weight(1f).height(36.dp),
            )
        }
        Text(format(v), fontSize = 12.sp, color = C.Muted, textAlign = TextAlign.Center, modifier = Modifier.widthIn(min = 44.dp))
    }
}

@Composable
fun ToolButton(icon: ImageVector, label: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, active: Boolean = false, tint: Color? = null) {
    Column(
        modifier.widthIn(min = 62.dp).clip(RoundedCornerShape(14.dp)).clickable(enabled = enabled, onClick = onClick).padding(horizontal = 4.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        val shape = RoundedCornerShape(15.dp)
        val tile = when {
            active && enabled -> Modifier.clip(shape).background(G.brand)
            else -> Modifier.clip(shape).background(C.Surface2).border(1.dp, G.glassBorder, shape)
        }
        val col = when {
            !enabled -> C.Muted.copy(alpha = 0.35f)
            active -> Color.White
            else -> tint ?: C.OnSurface
        }
        Box(Modifier.size(46.dp).then(tile), contentAlignment = Alignment.Center) {
            Icon(icon, label, tint = col, modifier = Modifier.size(22.dp))
        }
        Spacer(Modifier.height(5.dp))
        Text(label, fontSize = 11.sp, color = if (!enabled) C.Muted.copy(alpha = 0.35f) else if (active) C.OnSurface else C.Muted, maxLines = 1, fontWeight = FontWeight.Medium)
    }
}

/** Selectable chip-like tile. */
@Composable
fun ChoiceTile(label: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, top: (@Composable () -> Unit)? = null) {
    Column(
        modifier.clip(RoundedCornerShape(14.dp))
            .background(if (selected) C.AccentSoft else C.Surface2)
            .border(1.5.dp, if (selected) G.brand else G.glassBorder, RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        top?.invoke()
        Text(label, fontSize = 12.sp, color = if (selected) Color.White else C.OnSurface, maxLines = 1, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal)
    }
}

@Composable
fun ColorDot(color: Color, selected: Boolean, onClick: () -> Unit, size: Dp = 30.dp) {
    Box(
        Modifier.size(size).clip(CircleShape).background(color)
            .border(if (selected) 3.dp else 1.dp, if (selected) G.brand else SolidColor(Color(0x55FFFFFF)), CircleShape)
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
