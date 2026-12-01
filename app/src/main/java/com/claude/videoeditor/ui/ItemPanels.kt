@file:OptIn(ExperimentalLayoutApi::class)

package com.claude.videoeditor.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.claude.videoeditor.EditorViewModel
import com.claude.videoeditor.SelKind
import com.claude.videoeditor.engine.Captioner
import com.claude.videoeditor.model.AudioItem
import com.claude.videoeditor.model.Overlay
import com.claude.videoeditor.model.Project
import com.claude.videoeditor.model.TextItem
import com.claude.videoeditor.model.formatMs
import com.claude.videoeditor.model.newId

private fun sec(ms: Long) = "%.1fש'".format(ms / 1000f)

// ============================================================ text

@Composable
fun TextPanel(vm: EditorViewModel, project: Project, t: TextItem, tab: String, close: () -> Unit) {
    val isCaption = t.kind == "caption"
    ToolPanel(if (isCaption) "כתובית" else "טקסט", close) {
        val tabs = listOf("text" to "עריכה", "text_style" to "סגנון", "text_anim" to "אנימציה", "text_timing" to "תזמון")
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            tabs.forEach { (k, l) -> ChoiceTile(l, tab == k, { vm.openPanel(k) }) }
        }
        when (tab) {
            "text_style" -> TextStyleTab(vm, t, isCaption)
            "text_anim" -> {
                val anims = listOf("none" to "ללא", "fade" to "דהייה", "pop" to "קפיצה", "slide_up" to "החלקה למעלה", "typewriter" to "מכונת כתיבה", "bounce" to "ניתור")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    anims.forEach { (k, l) -> ChoiceTile(l, t.animation == k, { vm.updateText(t.copy(animation = k)); vm.player.seekTo(t.startMs) ; vm.player.play() }) }
                }
                SectionLabel("בחירת אנימציה מנגנת את הקטע לתצוגה מקדימה")
            }
            "text_timing" -> TimingControls(vm, t.startMs, t.endMs, project.totalMs) { s, e -> vm.updateText(t.copy(startMs = s, endMs = e), "tt-${t.id}") }
            else -> {
                var v by remember(t.id) { mutableStateOf(t.text) }
                OutlinedTextField(value = v, onValueChange = { v = it; vm.updateText(t.copy(text = it), "txt-${t.id}") },
                    modifier = Modifier.fillMaxWidth(), label = { Text("התוכן") }, minLines = 1, maxLines = 4)
                SectionLabel("מיקום מהיר (אפשר גם לגרור ולצבוט על התצוגה)")
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ChoiceTile("למעלה", t.y > 0.4f, { vm.updateText(t.copy(x = 0f, y = 0.7f)) })
                    ChoiceTile("מרכז", t.y in -0.4f..0.4f, { vm.updateText(t.copy(x = 0f, y = 0f)) })
                    ChoiceTile("למטה", t.y < -0.4f, { vm.updateText(t.copy(x = 0f, y = -0.7f)) })
                }
                LabeledSlider("גודל", t.size, 0.02f..0.25f, { "%.0f".format(it * 100) }, onDone = vm::endMerge) { s -> vm.updateText(t.copy(size = s), "ts-${t.id}") }
            }
        }
    }
}

@Composable
private fun TextStyleTab(vm: EditorViewModel, t: TextItem, isCaption: Boolean) {
    if (isCaption) SectionLabel("לכתוביות יש סגנון משותף (בלשונית כתוביות). כאן משנים צבע/גופן לכתובית הזו בסגנון \"קלאסי\".")
    val fonts = listOf("default" to "רגיל", "serif" to "סריף", "mono" to "מונו", "condensed" to "צר", "rounded" to "מעוגל", "handwriting" to "כתב יד")
    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        items(fonts) { (k, l) ->
            ChoiceTile(l, t.font == k, { vm.updateText(t.copy(font = k)) }) {
                Text("אבג Aa", fontFamily = fontFamily(k), fontSize = 15.sp, fontWeight = if (t.bold) FontWeight.Bold else FontWeight.Normal)
            }
        }
    }
    SectionLabel("צבע")
    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(PALETTE) { col -> ColorDot(Color(col), t.color == col, { vm.updateText(t.copy(color = col)) }) }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        ChoiceTile("מודגש", t.bold, { vm.updateText(t.copy(bold = !t.bold)) })
        ChoiceTile("קו מתאר", t.outline, { vm.updateText(t.copy(outline = !t.outline)) })
        ChoiceTile("צל", t.shadow, { vm.updateText(t.copy(shadow = !t.shadow)) })
        ChoiceTile("רקע", t.background, { vm.updateText(t.copy(background = !t.background)) })
    }
    if (t.background) {
        SectionLabel("צבע רקע")
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(PALETTE) { col ->
                val withAlpha = (col and 0x00FFFFFF) or (0xB4 shl 24)
                ColorDot(Color(withAlpha), t.bgColor == withAlpha, { vm.updateText(t.copy(bgColor = withAlpha)) })
            }
        }
    }
    LabeledSlider("גודל", t.size, 0.02f..0.25f, { "%.0f".format(it * 100) }, onDone = vm::endMerge) { s -> vm.updateText(t.copy(size = s), "ts-${t.id}") }
    LabeledSlider("סיבוב", t.rotation, -180f..180f, { "%.0f°".format(it) }, onDone = vm::endMerge) { r -> vm.updateText(t.copy(rotation = r), "tr-${t.id}") }
}

@Composable
fun TimingControls(vm: EditorViewModel, start: Long, end: Long, total: Long, onChange: (Long, Long) -> Unit) {
    val pp = vm.player
    Text("${formatMs(start)} – ${formatMs(end)}  (${sec(end - start)})", fontSize = 13.sp)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        OutlinedButton(onClick = { val len = end - start; onChange(pp.timeMs, pp.timeMs + len); vm.endMerge() }) { Text("התחל בסמן") }
        OutlinedButton(onClick = { if (pp.timeMs > start + 200) { onChange(start, pp.timeMs); vm.endMerge() } else vm.toast.value = "הסמן לפני ההתחלה" }) { Text("סיים בסמן") }
        OutlinedButton(onClick = { onChange(0, total.coerceAtLeast(500)); vm.endMerge() }) { Text("כל הסרטון") }
    }
    LabeledSlider("משך", (end - start).toFloat(), 300f..maxOf(15000f, (end - start).toFloat()), { sec(it.toLong()) }, onDone = vm::endMerge) { d ->
        onChange(start, start + d.toLong())
    }
}

// ============================================================ overlay

@Composable
fun OverlayPanel(vm: EditorViewModel, o: Overlay, close: () -> Unit) {
    val title = when (o.kind) { "sticker" -> "סטיקר ${o.emoji}"; "video" -> "שכבת וידאו"; else -> "שכבת תמונה" }
    ToolPanel(title, close) {
        SectionLabel("גרור על התצוגה כדי להזיז, צבוט כדי לשנות גודל ולסובב")
        LabeledSlider("גודל", o.scale, 0.05f..1.2f, { "%.0f%%".format(it * 100) }, onDone = vm::endMerge) { v -> vm.updateOverlay(o.copy(scale = v), "os-${o.id}") }
        LabeledSlider("סיבוב", o.rotation, -180f..180f, { "%.0f°".format(it) }, onDone = vm::endMerge) { v -> vm.updateOverlay(o.copy(rotation = v), "or-${o.id}") }
        LabeledSlider("שקיפות", o.opacity, 0.05f..1f, { "%.0f%%".format(it * 100) }, onDone = vm::endMerge) { v -> vm.updateOverlay(o.copy(opacity = v), "oo-${o.id}") }
        if (o.kind == "video") LabeledSlider("עוצמה", o.volume, 0f..1f, { "%.0f%%".format(it * 100) }, onDone = vm::endMerge) { v -> vm.updateOverlay(o.copy(volume = v), "ov-${o.id}") }
        SectionLabel("מיקום מהיר")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val pos = listOf("↖" to (-0.55f to 0.6f), "↗" to (0.55f to 0.6f), "מרכז" to (0f to 0f), "↙" to (-0.55f to -0.6f), "↘" to (0.55f to -0.6f))
            pos.forEach { (l, xy) -> ChoiceTile(l, false, { vm.updateOverlay(o.copy(x = xy.first, y = xy.second)) }) }
        }
        TimingControls(vm, o.startMs, o.endMs, vm.project.value.totalMs) { s, e -> vm.updateOverlay(o.copy(startMs = s, endMs = e), "ot-${o.id}") }
    }
}

// ============================================================ audio item

@Composable
fun AudioItemPanel(vm: EditorViewModel, project: Project, a: AudioItem, close: () -> Unit) {
    val pp = vm.player
    ToolPanel(a.name, close) {
        LabeledSlider("עוצמה", a.volume, 0f..1f, { "%.0f%%".format(it * 100) }, onDone = vm::endMerge) { v -> vm.updateAudio(a.copy(volume = v), "av-${a.id}") }
        LabeledSlider("פייד-אין", a.fadeInMs.toFloat(), 0f..8000f, { sec(it.toLong()) }, onDone = vm::endMerge) { v -> vm.updateAudio(a.copy(fadeInMs = v.toLong()), "afi-${a.id}") }
        LabeledSlider("פייד-אאוט", a.fadeOutMs.toFloat(), 0f..8000f, { sec(it.toLong()) }, onDone = vm::endMerge) { v -> vm.updateAudio(a.copy(fadeOutMs = v.toLong()), "afo-${a.id}") }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("לופ עד סוף הסרטון", modifier = Modifier.weight(1f))
            Switch(checked = a.loop, onCheckedChange = { l -> vm.updateAudio(a.copy(loop = l)) })
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedButton(onClick = { vm.updateAudio(a.copy(startMs = pp.timeMs)) }) { Text("הזז לסמן") }
            OutlinedButton(onClick = {
                val r = pp.audioRange(a, project)
                val t = pp.timeMs
                if (t <= r.first + 200 || t >= r.last - 200 || a.loop) vm.toast.value = "מקם את הסמן בתוך קטע השמע (ללא לופ)"
                else {
                    val srcAt = a.sourceStartMs + (t - a.startMs)
                    val first = a.copy(sourceEndMs = srcAt, fadeOutMs = 0)
                    val second = a.copy(id = newId(), startMs = t, sourceStartMs = srcAt, fadeInMs = 0)
                    vm.updateProject { p -> p.copy(audios = p.audios.flatMap { if (it.id == a.id) listOf(first, second) else listOf(it) }) }
                }
            }) { Icon(Icons.Filled.ContentCut, null, Modifier.size(16.dp)); Spacer(Modifier.width(4.dp)); Text("פיצול בסמן") }
            OutlinedButton(onClick = { vm.updateAudio(a.copy(startMs = 0, sourceStartMs = 0, sourceEndMs = 0)) }) { Text("איפוס חיתוך") }
        }
    }
}

// ============================================================ audio (global)

@Composable
fun AudioPanel(vm: EditorViewModel, project: Project, a: EditorActions, close: () -> Unit) {
    val recording by vm.recording.collectAsStateWithLifecycle()
    val level by vm.recordLevel.collectAsStateWithLifecycle()
    val elapsed by vm.recordElapsed.collectAsStateWithLifecycle()
    ToolPanel("שמע", { if (recording) vm.stopRecording(); close() }) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = a.pickMusic, modifier = Modifier.weight(1f)) { Icon(Icons.Filled.LibraryMusic, null, Modifier.size(18.dp)); Spacer(Modifier.width(4.dp)); Text("מוזיקה") }
            OutlinedButton(onClick = a.pickSfx, modifier = Modifier.weight(1f)) { Icon(Icons.Filled.GraphicEq, null, Modifier.size(18.dp)); Spacer(Modifier.width(4.dp)); Text("אפקט קולי") }
        }
        // voiceover recorder
        Surface(color = C.Surface2, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
            Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(54.dp).clip(CircleShape).background(if (recording) Color(0xFFE53935) else C.Accent)
                        .clickable { if (recording) vm.stopRecording() else a.withMic { vm.startRecording() } },
                    contentAlignment = Alignment.Center,
                ) { Icon(if (recording) Icons.Filled.Stop else Icons.Filled.Mic, if (recording) "עצור הקלטה" else "הקלט", tint = Color.White, modifier = Modifier.size(28.dp)) }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(if (recording) "מקליט… ${formatMs(elapsed)}" else "הקלטת קריינות", fontWeight = FontWeight.SemiBold)
                    if (recording) {
                        Ltr {
                            Box(Modifier.padding(top = 6.dp).fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)).background(C.Surface3)) {
                                Box(Modifier.fillMaxHeight().fillMaxWidth(level.coerceIn(0.02f, 1f)).background(if (level > 0.85f) Color(0xFFFF5252) else Color(0xFF4CAF50)))
                            }
                        }
                    } else Text("מתחיל מהסמן ומנגן את הסרטון בזמן ההקלטה (מושתק)", fontSize = 11.sp, color = C.Muted)
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("הנמכת מוזיקה מתחת לדיבור")
                Text("מוזיקה יורדת אוטומטית כשיש קריינות/דיבור", fontSize = 11.sp, color = C.Muted)
            }
            Switch(checked = project.duckMusic, onCheckedChange = { d -> vm.updateProject { it.copy(duckMusic = d) } })
        }
        if (project.audios.isNotEmpty()) {
            SectionLabel("ערוצי שמע")
            project.audios.forEach { au ->
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(C.Surface2)
                        .clickable { vm.select(SelKind.AUDIO, au.id); vm.openPanel("audio_item") }.padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(if (au.kind == "voiceover") "🎙" else if (au.kind == "sfx") "🔔" else "♪", fontSize = 16.sp)
                    Spacer(Modifier.width(8.dp))
                    Text(au.name, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(formatMs(au.startMs), fontSize = 11.sp, color = C.Muted)
                }
            }
        } else EmptyHint("עוד אין שמע. הוסף מוזיקה, אפקט או הקלט קריינות.")
        TextButton(onClick = { vm.openPanel("smart") }) { Text("🥁 סנכרון חיתוכים לביט של המוזיקה ←") }
    }
}

// ============================================================ stickers

private val STICKERS = linkedMapOf(
    "פופולרי" to "😂 ❤️ 🔥 👍 😍 🙏 😭 🥳 ✨ 💯 👏 😎 🤯 😱 🎉 💪 🤣 😊 🥰 😅",
    "פרצופים" to "😀 😃 😄 😁 😆 😅 🤣 😊 😇 🙂 😉 😌 😍 🥰 😘 😋 😜 🤪 🤨 🧐 🤓 😎 🤩 😏 😒 😔 😢 😭 😤 😠 😡 🤬 🤯 😳 🥵 🥶 😱 🤗 🤔 🤭 🤫 😴 🤤 😵 🥴 🤢 🤮 😷",
    "ידיים" to "👍 👎 👏 🙌 🤝 🙏 ✌️ 🤞 🤟 🤘 👌 🤌 👈 👉 👆 👇 ☝️ ✋ 👋 🤙 💪 ✍️ 🫶",
    "לבבות" to "❤️ 🧡 💛 💚 💙 💜 🖤 🤍 🤎 💔 ❣️ 💕 💞 💓 💗 💖 💘 💝",
    "חגיגה" to "🎉 🎊 🎈 🎁 🎂 🥳 🍾 🥂 🎆 🎇 ✨ ⭐ 🌟 💫 🔥 💥 🏆 🥇 🎯 🕯️ 🇮🇱",
    "טבע" to "☀️ 🌙 ⭐ 🌈 ☁️ ⛅ 🌧️ ⚡ ❄️ 🌊 🌸 🌺 🌻 🌹 🍀 🌴 🌵 🐶 🐱 🦁 🐼 🦄 🦋 🐝",
    "אוכל" to "🍕 🍔 🍟 🌭 🍿 🥗 🍣 🍜 🍩 🍪 🍰 🍫 🍦 ☕ 🍺 🍷 🍉 🍓 🍎 🥑 🥙 🧆",
    "סמלים" to "✅ ❌ ⚠️ ❗ ❓ 💯 🔴 🟠 🟡 🟢 🔵 🟣 ⬆️ ⬇️ ➡️ ⬅️ 🔝 🆕 🆒 💬 💭 🔊 📍 📌 ⏰ 🎵 🎶 📸 🎬",
)

@Composable
fun StickersPanel(vm: EditorViewModel, close: () -> Unit) {
    var cat by remember { mutableStateOf(STICKERS.keys.first()) }
    ToolPanel("סטיקרים", close, scroll = false) {
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(STICKERS.keys.toList()) { k -> ChoiceTile(k, cat == k, { cat = k }) }
        }
        val list = STICKERS[cat].orEmpty().split(" ").filter { it.isNotBlank() }
        LazyVerticalGrid(GridCells.Adaptive(52.dp), modifier = Modifier.fillMaxWidth().height(200.dp)) {
            items(list) { e ->
                Box(Modifier.size(52.dp).clip(RoundedCornerShape(10.dp)).clickable { vm.addSticker(e) }, contentAlignment = Alignment.Center) {
                    Text(e, fontSize = 30.sp)
                }
            }
        }
    }
}

// ============================================================ captions

@Composable
fun CaptionsPanel(vm: EditorViewModel, project: Project, close: () -> Unit) {
    val ctx = LocalContext.current
    val available = remember { try { Captioner.isAvailable(ctx) } catch (e: Throwable) { false } }
    val lang by vm.captionLang.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val lastMsg by vm.lastCaptionMessage.collectAsStateWithLifecycle()
    val caps = project.texts.filter { it.kind == "caption" }.sortedBy { it.startMs }
    ToolPanel("כתוביות אוטומטיות", close) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("שפת הדיבור:", fontSize = 13.sp)
            ChoiceTile("עברית", lang == "he-IL", { vm.setCaptionLang("he-IL") })
            ChoiceTile("English", lang == "en-US", { vm.setCaptionLang("en-US") })
        }
        Button(onClick = { vm.generateCaptions(lang) }, enabled = busy == null && project.clips.isNotEmpty(), modifier = Modifier.fillMaxWidth()) {
            Text(if (caps.isEmpty()) "✨ צור כתוביות מהדיבור" else "✨ צור מחדש")
        }
        if (!available) {
            Surface(color = Color(0x33FFB300), shape = RoundedCornerShape(10.dp)) {
                Text(com.claude.videoeditor.CAPTIONS_UNAVAILABLE, fontSize = 12.sp, modifier = Modifier.padding(10.dp))
            }
        }
        lastMsg?.let { if (it != com.claude.videoeditor.CAPTIONS_UNAVAILABLE) Text(it, fontSize = 12.sp, color = C.Muted) }
        SectionLabel("סגנון")
        val styles = listOf("classic" to "קלאסי", "bold_yellow" to "צהוב בולט", "boxed" to "קופסה", "karaoke" to "קריוקי", "minimal" to "מינימלי")
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(styles) { (k, l) ->
                ChoiceTile(l, project.captionStyle == k, { vm.updateProject { it.copy(captionStyle = k) } }) {
                    Box(Modifier.size(96.dp, 44.dp).clip(RoundedCornerShape(6.dp)).background(Color(0xFF3A3F4A)), contentAlignment = Alignment.Center) {
                        val st = textStyleFor(TextItem(text = "", startMs = 0, endMs = 1, kind = "caption"), k)
                        StyledText(AnnotatedString("שלום עולם"), st.copy(karaoke = false), 34f, 260f)
                    }
                    Spacer(Modifier.height(4.dp))
                }
            }
        }
        if (caps.isNotEmpty()) {
            val first = caps.first()
            LabeledSlider("גובה", first.y, -0.95f..0.95f, { "%.0f".format(it * 100) }, onDone = vm::endMerge) { y ->
                vm.updateProject("capy") { p -> p.copy(texts = p.texts.map { if (it.kind == "caption") it.copy(y = y) else it }) }
            }
            LabeledSlider("גודל", first.size, 0.03f..0.12f, { "%.0f".format(it * 100) }, onDone = vm::endMerge) { s ->
                vm.updateProject("caps") { p -> p.copy(texts = p.texts.map { if (it.kind == "caption") it.copy(size = s) else it }) }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                SectionLabel("${caps.size} כתוביות · הקש על זמן כדי לקפוץ", Modifier.weight(1f))
                TextButton(onClick = { vm.deleteAllCaptions() }) { Text("מחק הכל", color = Color(0xFFFF6B6B)) }
            }
            caps.forEach { c -> CaptionRow(vm, c) }
        } else if (available) EmptyHint("עוד אין כתוביות. לחץ על הכפתור כדי לתמלל את הדיבור בסרטון.")
    }
}

@Composable
private fun CaptionRow(vm: EditorViewModel, c: TextItem) {
    var v by remember(c.id) { mutableStateOf(c.text) }
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(C.Surface2).padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(formatMs(c.startMs), fontSize = 11.sp, color = C.Accent, modifier = Modifier.clickable { vm.player.seekTo(c.startMs); vm.select(SelKind.TEXT, c.id) }.padding(4.dp))
        BasicTextField(
            value = v, onValueChange = { v = it; vm.updateText(c.copy(text = it), "cap-${c.id}") },
            textStyle = TextStyle(color = C.OnSurface, fontSize = 14.sp), cursorBrush = SolidColor(C.Accent),
            modifier = Modifier.weight(1f).padding(horizontal = 6.dp),
        )
        IconButton(onClick = { vm.updateProject { p -> p.copy(texts = p.texts.filterNot { it.id == c.id }) } }, modifier = Modifier.size(28.dp)) {
            Icon(Icons.Filled.Close, "מחק", modifier = Modifier.size(16.dp), tint = C.Muted)
        }
    }
}

// ============================================================ canvas

@Composable
fun CanvasPanel(vm: EditorViewModel, project: Project, close: () -> Unit) {
    ToolPanel("קנבס ופורמט", close) {
        val aspects = listOf("original" to "מקורי", "9:16" to "9:16 טיקטוק", "16:9" to "16:9 יוטיוב", "1:1" to "1:1 ריבוע", "4:5" to "4:5 אינסטגרם", "21:9" to "21:9 קולנוע")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            aspects.forEach { (k, l) -> ChoiceTile(l, project.aspect == k, { vm.updateProject { it.copy(aspect = k) } }) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            ChoiceTile("מילוי (חיתוך)", project.fill, { vm.updateProject { it.copy(fill = true) } })
            ChoiceTile("התאמה (רקע)", !project.fill, { vm.updateProject { it.copy(fill = false) } })
        }
        if (!project.fill) {
            SectionLabel("רקע")
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("black" to "שחור", "white" to "לבן", "blur" to "טשטוש", "color" to "צבע").forEach { (k, l) ->
                    ChoiceTile(l, project.background == k, { vm.updateProject { it.copy(background = k) } })
                }
            }
            if (project.background == "color") LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(PALETTE) { col -> ColorDot(Color(col), project.backgroundColor == col, { vm.updateProject { it.copy(backgroundColor = col) } }) }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("פייד מהשחור בהתחלה ולשחור בסוף", modifier = Modifier.weight(1f))
            Switch(checked = project.fadeInOut, onCheckedChange = { f -> vm.updateProject { it.copy(fadeInOut = f) } })
        }
    }
}

// ============================================================ smart tools

@Composable
fun SmartPanel(vm: EditorViewModel, project: Project, a: EditorActions, close: () -> Unit) {
    val busy by vm.busy.collectAsStateWithLifecycle()
    var target by remember { mutableFloatStateOf(30f) }
    var beatsPerCut by remember { mutableStateOf(0) }
    val idle = busy == null && project.clips.isNotEmpty()
    ToolPanel("כלים חכמים ✨", close) {
        SmartCard("🔇 הסרת שקטים", "מזהה קטעי שתיקה בדיבור ומוחק אותם. הכתוביות והטקסטים זזים בהתאם.") {
            Button(onClick = { vm.removeSilence(true) }, enabled = idle) { Text("כל הקליפים") }
            OutlinedButton(onClick = { vm.removeSilence(false) }, enabled = idle) { Text("קליפ נבחר") }
        }
        SmartCard("🎬 פיצול לסצנות", "מזהה מעברי סצנה בקליפ (שבסמן / הנבחר) ומפצל אוטומטית.") {
            Button(onClick = { vm.splitScenes() }, enabled = idle) { Text("זהה סצנות") }
        }
        SmartCard("⭐ תקציר אוטומטי", "בוחר את הרגעים החזקים (קול + תנועה) מכל הקליפים.") {
            Column(Modifier.fillMaxWidth()) {
                LabeledSlider("אורך", target, 10f..120f, { "${it.toInt()}ש'" }) { target = it }
                Button(onClick = { vm.highlights((target * 1000).toLong()) }, enabled = idle) { Text("בנה תקציר") }
            }
        }
        SmartCard("🥁 סנכרון לביט", "מזהה ביטים במוזיקה ומיישר את החיתוכים בין הקליפים לקצב.") {
            Column(Modifier.fillMaxWidth()) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(0 to "יישור בלבד", 1 to "כל ביט", 2 to "כל 2", 4 to "כל 4").forEach { (n, l) -> ChoiceTile(l, beatsPerCut == n, { beatsPerCut = n }) }
                }
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Button(onClick = { a.pickBeatMusic(beatsPerCut) }, enabled = idle) { Text("בחר שיר") }
                    if (project.audios.any { it.kind == "music" }) OutlinedButton(onClick = { vm.beatSync(null, beatsPerCut) }, enabled = idle) { Text("המוזיקה הקיימת") }
                }
            }
        }
        SmartCard("💬 כתוביות אוטומטיות", "תמלול הדיבור לכתוביות מעוצבות.") {
            Button(onClick = { vm.openPanel("captions") }) { Text("פתח") }
        }
        SmartCard("🤖 Claude", "בקש בקול או בכתב: \"תחתוך את החלק שבו אני מדבר על המחיר\", \"תעשה מזה רילס של 30 שניות\".") {
            Button(onClick = { vm.openPanel("claude") }, colors = ButtonDefaults.buttonColors(containerColor = C.Accent)) { Text("דבר עם Claude") }
        }
    }
}

@Composable
private fun SmartCard(title: String, desc: String, actions: @Composable () -> Unit) {
    Surface(color = C.Surface2, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Text(title, fontWeight = FontWeight.Bold)
            Text(desc, fontSize = 12.sp, color = C.Muted)
            Spacer(Modifier.height(8.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { actions() }
        }
    }
}
