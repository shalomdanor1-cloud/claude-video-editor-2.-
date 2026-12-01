@file:OptIn(ExperimentalLayoutApi::class)

package com.claude.videoeditor.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Flip
import androidx.compose.material.icons.filled.Rotate90DegreesCw
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.claude.videoeditor.EditorViewModel
import com.claude.videoeditor.ai.ProjectOps
import com.claude.videoeditor.media.Thumbs
import com.claude.videoeditor.model.Clip
import com.claude.videoeditor.model.FILTERS
import com.claude.videoeditor.model.Project
import com.claude.videoeditor.model.TRANSITIONS
import com.claude.videoeditor.model.formatMs

private fun pct(v: Float) = "${(v * 100).toInt()}%"
private fun sgn(v: Float) = (if (v > 0) "+" else "") + "%.0f".format(v * 100)

@Composable
private fun ApplyAll(vm: EditorViewModel, label: String = "החל על כל הקליפים", f: (Clip) -> Clip) {
    TextButton(onClick = { vm.updateAllClips(f); vm.toast.value = "הוחל על כל הקליפים" }) { Text(label) }
}

@Composable
fun SpeedPanel(vm: EditorViewModel, c: Clip, close: () -> Unit) {
    ToolPanel("מהירות · ${formatMs(c.durationMs)}", close) {
        val presets = listOf(0.25f, 0.5f, 0.75f, 1f, 1.5f, 2f, 3f, 4f)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(presets) { s -> ChoiceTile("${s}x", c.speed == s, { vm.updateClip(c.id) { it.copy(speed = s) } }) }
        }
        LabeledSlider("מהירות", c.speed, 0.1f..4f, { "%.2fx".format(it) }, onDone = vm::endMerge) { v ->
            vm.updateClip(c.id, "speed-${c.id}") { it.copy(speed = (v * 20).toInt() / 20f) }
        }
        SectionLabel("אורך מקורי ${formatMs(c.trimmedMs)} → ${formatMs(c.durationMs)} · השמע נשמר בגובה הצליל המקורי")
        ApplyAll(vm) { it.copy(speed = c.speed) }
    }
}

@Composable
fun VolumePanel(vm: EditorViewModel, c: Clip, close: () -> Unit) {
    ToolPanel("עוצמת שמע", close) {
        if (!c.hasAudio) SectionLabel("לקליפ הזה אין ערוץ שמע")
        LabeledSlider("עוצמה", c.volume, 0f..2f, ::pct, onDone = vm::endMerge) { v -> vm.updateClip(c.id, "vol-${c.id}") { it.copy(volume = v) } }
        SectionLabel("מעל 100% מוגבר בייצוא בלבד")
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("השתקה", modifier = Modifier.weight(1f))
            Switch(checked = c.volume == 0f, onCheckedChange = { m -> vm.updateClip(c.id) { it.copy(volume = if (m) 0f else 1f) } })
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column1("ניקוי רעשי רקע", "מפעיל סינון רעשים בייצוא", Modifier.weight(1f))
            Switch(checked = c.denoise, onCheckedChange = { d -> vm.updateClip(c.id) { it.copy(denoise = d) } })
        }
        ApplyAll(vm) { it.copy(volume = c.volume) }
    }
}

@Composable
private fun Column1(title: String, sub: String, modifier: Modifier) {
    androidx.compose.foundation.layout.Column(modifier) { Text(title); Text(sub, fontSize = 11.sp, color = C.Muted) }
}

@Composable
fun FadesPanel(vm: EditorViewModel, c: Clip, close: () -> Unit) {
    ToolPanel("פייד לשמע הקליפ", close) {
        val max = (c.durationMs / 2).coerceIn(500, 5000).toFloat()
        LabeledSlider("פייד-אין", c.audioFadeInMs.toFloat(), 0f..max, { "%.1fש'".format(it / 1000) }, onDone = vm::endMerge) { v ->
            vm.updateClip(c.id, "fin-${c.id}") { it.copy(audioFadeInMs = v.toLong()) }
        }
        LabeledSlider("פייד-אאוט", c.audioFadeOutMs.toFloat(), 0f..max, { "%.1fש'".format(it / 1000) }, onDone = vm::endMerge) { v ->
            vm.updateClip(c.id, "fout-${c.id}") { it.copy(audioFadeOutMs = v.toLong()) }
        }
        ApplyAll(vm) { it.copy(audioFadeInMs = c.audioFadeInMs, audioFadeOutMs = c.audioFadeOutMs) }
    }
}

@Composable
fun CropPanel(vm: EditorViewModel, c: Clip, close: () -> Unit) {
    ToolPanel("חיתוך, סיבוב והיפוך", close) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { vm.updateClip(c.id) { it.copy(rotation = (it.rotation + 90) % 360) } }) {
                Icon(Icons.Filled.Rotate90DegreesCw, null, Modifier.size(18.dp)); Spacer(Modifier.width(4.dp)); Text("סובב ${c.rotation}°")
            }
            OutlinedButton(onClick = { vm.updateClip(c.id) { it.copy(flipH = !it.flipH) } }) {
                Icon(Icons.Filled.Flip, null, Modifier.size(18.dp)); Spacer(Modifier.width(4.dp)); Text("מראה")
            }
            OutlinedButton(onClick = { vm.updateClip(c.id) { it.copy(flipV = !it.flipV) } }) {
                Icon(Icons.Filled.Flip, null, Modifier.size(18.dp).graphicsLayer { rotationZ = 90f }); Spacer(Modifier.width(4.dp)); Text("הפוך")
            }
        }
        SectionLabel("חיתוך מהיר לפי יחס")
        val presets = listOf<Pair<String, Float?>>("ללא" to null, "9:16" to 9f / 16f, "1:1" to 1f, "4:5" to 0.8f, "16:9" to 16f / 9f, "21:9" to 21f / 9f)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(presets) { (l, r) -> ChoiceTile(l, false, { vm.updateClip(c.id) { ProjectOps.cropForAspect(it, r) } }) }
        }
        LabeledSlider("שמאל", c.cropL, 0f..0.45f, ::pct, onDone = vm::endMerge) { v -> vm.updateClip(c.id, "cl-${c.id}") { it.copy(cropL = v) } }
        LabeledSlider("ימין", c.cropR, 0f..0.45f, ::pct, onDone = vm::endMerge) { v -> vm.updateClip(c.id, "cr-${c.id}") { it.copy(cropR = v) } }
        LabeledSlider("למעלה", c.cropT, 0f..0.45f, ::pct, onDone = vm::endMerge) { v -> vm.updateClip(c.id, "ct-${c.id}") { it.copy(cropT = v) } }
        LabeledSlider("למטה", c.cropB, 0f..0.45f, ::pct, onDone = vm::endMerge) { v -> vm.updateClip(c.id, "cb-${c.id}") { it.copy(cropB = v) } }
        TextButton(onClick = { vm.updateClip(c.id) { it.copy(cropL = 0f, cropR = 0f, cropT = 0f, cropB = 0f, rotation = 0, flipH = false, flipV = false) } }) { Text("איפוס") }
    }
}

@Composable
fun KenBurnsPanel(vm: EditorViewModel, c: Clip, close: () -> Unit) {
    ToolPanel("תנועת מצלמה (קן ברנס)", close) {
        val opts = listOf("none" to "ללא", "zoom_in" to "זום פנימה", "zoom_out" to "זום החוצה", "pan_left" to "תנועה שמאלה", "pan_right" to "תנועה ימינה")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            opts.forEach { (k, l) -> ChoiceTile(l, c.kenBurns == k, { vm.updateClip(c.id) { it.copy(kenBurns = k) } }) }
        }
        SectionLabel("מתאים במיוחד לתמונות. נגן כדי לראות את התנועה.")
        ApplyAll(vm, "החל על כל התמונות") { if (it.type == "image") it.copy(kenBurns = c.kenBurns) else it }
    }
}

@Composable
fun FiltersPanel(vm: EditorViewModel, c: Clip, close: () -> Unit) {
    val ctx = LocalContext.current
    val thumb by produceState<Bitmap?>(null, c.uri, c.startMs) { value = Thumbs.frame(ctx, c.uri, c.type, c.startMs + 300, 160) }
    ToolPanel("פילטרים", close) {
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(FILTERS.entries.toList()) { (k, label) ->
                ChoiceTile(label, c.filter == k, { vm.updateClip(c.id) { it.copy(filter = k, filterStrength = if (it.filter == k) it.filterStrength else 1f) } }) {
                    val b = thumb
                    if (b != null) Image(
                        b.asImageBitmap(), null, contentScale = ContentScale.Crop,
                        colorFilter = if (k == "none") null else ColorFilter.colorMatrix(ColorMatrix(colorMatrixFor(k, 1f, 0f, 0f, 0f, 0f))),
                        modifier = Modifier.size(58.dp).clip(RoundedCornerShape(8.dp)),
                    ) else Spacer(Modifier.size(58.dp))
                    Spacer(Modifier.size(4.dp))
                }
            }
        }
        if (c.filter != "none") LabeledSlider("עוצמה", c.filterStrength, 0f..1f, ::pct, onDone = vm::endMerge) { v ->
            vm.updateClip(c.id, "fs-${c.id}") { it.copy(filterStrength = v) }
        }
        ApplyAll(vm) { it.copy(filter = c.filter, filterStrength = c.filterStrength) }
    }
}

@Composable
fun AdjustPanel(vm: EditorViewModel, c: Clip, close: () -> Unit) {
    ToolPanel("התאמת צבע ותאורה", close) {
        LabeledSlider("בהירות", c.brightness, -0.6f..0.6f, ::sgn, onDone = vm::endMerge) { v -> vm.updateClip(c.id, "br-${c.id}") { it.copy(brightness = v) } }
        LabeledSlider("ניגודיות", c.contrast, -0.6f..0.6f, ::sgn, onDone = vm::endMerge) { v -> vm.updateClip(c.id, "co-${c.id}") { it.copy(contrast = v) } }
        LabeledSlider("רוויה", c.saturation, -100f..100f, { "%.0f".format(it) }, onDone = vm::endMerge) { v -> vm.updateClip(c.id, "sa-${c.id}") { it.copy(saturation = v) } }
        LabeledSlider("חמימות", c.warmth, -1f..1f, ::sgn, onDone = vm::endMerge) { v -> vm.updateClip(c.id, "wa-${c.id}") { it.copy(warmth = v) } }
        LabeledSlider("וינייטה", c.vignette, 0f..1f, ::pct, onDone = vm::endMerge) { v -> vm.updateClip(c.id, "vi-${c.id}") { it.copy(vignette = v) } }
        Row {
            TextButton(onClick = { vm.updateClip(c.id) { it.copy(brightness = 0f, contrast = 0f, saturation = 0f, warmth = 0f, vignette = 0f) } }) { Text("איפוס") }
            ApplyAll(vm) { it.copy(brightness = c.brightness, contrast = c.contrast, saturation = c.saturation, warmth = c.warmth, vignette = c.vignette) }
        }
    }
}

@Composable
fun TransitionPanel(vm: EditorViewModel, project: Project, c: Clip, close: () -> Unit) {
    val idx = project.clips.indexOfFirst { it.id == c.id }
    ToolPanel("מעבר לפני קליפ ${idx + 1}", close) {
        if (idx <= 0) SectionLabel("לקליפ הראשון אין מעבר כניסה. בחר קליפ אחר או השתמש בפייד בקנבס.")
        else {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            TRANSITIONS.forEach { (k, l) -> ChoiceTile(l, c.transitionIn == k, { vm.updateClip(c.id) { it.copy(transitionIn = k) } }) }
        }
        if (c.transitionIn != "none") LabeledSlider("משך", c.transitionMs.toFloat(), 200f..2000f, { "%.1fש'".format(it / 1000) }, onDone = vm::endMerge) { v ->
            vm.updateClip(c.id, "tr-${c.id}") { it.copy(transitionMs = (v / 50).toLong() * 50) }
        }
        TextButton(onClick = {
            vm.updateProject { p -> p.copy(clips = p.clips.mapIndexed { i, cl -> if (i == 0) cl else cl.copy(transitionIn = c.transitionIn, transitionMs = c.transitionMs) }) }
            vm.toast.value = "המעבר הוחל בין כל הקליפים"
        }) { Text("החל בין כל הקליפים") }
        }
    }
}
