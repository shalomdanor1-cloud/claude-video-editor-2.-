@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package com.claude.videoeditor.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Slider
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.claude.videoeditor.EditorViewModel
import com.claude.videoeditor.ExportState
import com.claude.videoeditor.model.FILTERS
import com.claude.videoeditor.model.Project
import com.claude.videoeditor.model.TextItem
import com.claude.videoeditor.model.formatMs

@Composable
private fun PanelColumn(content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) { content() }
}

@Composable
private fun Label(text: String) = Text(text, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
private fun LabeledSlider(label: String, value: Float, range: ClosedFloatingPointRange<Float>, format: (Float) -> String, onCommit: (Float) -> Unit) {
    var v by remember(value) { mutableFloatStateOf(value) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, fontSize = 13.sp, modifier = Modifier.width(72.dp))
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            Slider(value = v, onValueChange = { v = it }, onValueChangeFinished = { onCommit(v) }, valueRange = range, modifier = Modifier.weight(1f))
        }
        Text(format(v), fontSize = 12.sp, modifier = Modifier.width(48.dp))
    }
}

// ============================================================ Edit

@Composable
fun EditPanel(vm: EditorViewModel, project: Project, selected: Int, pb: PlaybackState) {
    val clip = project.clips.getOrNull(selected) ?: return
    PanelColumn {
        Text("קליפ ${selected + 1} מתוך ${project.clips.size} · ${clip.name}", fontWeight = FontWeight.Bold, maxLines = 1)
        Label("חיתוך: ${formatMs(clip.startMs)} – ${formatMs(clip.endMs)}  (אורך ${formatMs(clip.durationMs)})")
        var range by remember(clip.id, clip.startMs, clip.endMs) { mutableStateOf(clip.startMs.toFloat()..clip.endMs.toFloat()) }
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            RangeSlider(
                value = range,
                onValueChange = { range = it },
                onValueChangeFinished = {
                    val s = range.start.toLong(); val e = range.endInclusive.toLong()
                    if (e - s >= 200) vm.updateClip(selected) { it.copy(startMs = s, endMs = e) }
                },
                valueRange = 0f..clip.sourceDurationMs.toFloat()
            )
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedButton(onClick = {
                if (pb.index == selected) vm.split(selected, clip.startMs + pb.localMs)
                else vm.toast.value = "הזז את הסמן לתוך הקליפ הנבחר"
            }) { Icon(Icons.Filled.ContentCut, null, Modifier.size(16.dp)); Spacer(Modifier.width(4.dp)); Text("פיצול בסמן") }
            OutlinedButton(onClick = { vm.duplicate(selected) }) { Icon(Icons.Filled.ContentCopy, null, Modifier.size(16.dp)); Spacer(Modifier.width(4.dp)); Text("שכפול") }
            OutlinedButton(onClick = { vm.delete(selected) }) { Icon(Icons.Filled.Delete, null, Modifier.size(16.dp)); Spacer(Modifier.width(4.dp)); Text("מחיקה") }
            IconButton(onClick = { vm.move(selected, 1) }) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "הזז קדימה") }
            IconButton(onClick = { vm.move(selected, -1) }) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, "הזז אחורה") }
        }
        Label("מהירות")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(0.25f, 0.5f, 0.75f, 1f, 1.5f, 2f, 3f, 4f).forEach { s ->
                FilterChip(selected = clip.speed == s, onClick = { vm.updateClip(selected) { it.copy(speed = s) } }, label = { Text("${s}x") })
            }
        }
        LabeledSlider("ווליום", clip.volume, 0f..2f, { "${(it * 100).toInt()}%" }) { v -> vm.updateClip(selected) { it.copy(volume = v) } }
        Label("תיקון צבע")
        LabeledSlider("בהירות", clip.brightness, -0.5f..0.5f, { "%.2f".format(it) }) { v -> vm.updateClip(selected) { it.copy(brightness = v) } }
        LabeledSlider("ניגודיות", clip.contrast, -0.5f..0.5f, { "%.2f".format(it) }) { v -> vm.updateClip(selected) { it.copy(contrast = v) } }
        LabeledSlider("רוויה", clip.saturation, -100f..100f, { "%.0f".format(it) }) { v -> vm.updateClip(selected) { it.copy(saturation = v) } }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            TextButton(onClick = { vm.applyToAll { it.copy(brightness = clip.brightness, contrast = clip.contrast, saturation = clip.saturation, filter = clip.filter) } }) { Text("החל צבע על כל הקליפים") }
            TextButton(onClick = { vm.updateClip(selected) { it.copy(brightness = 0f, contrast = 0f, saturation = 0f) } }) { Text("איפוס") }
        }
    }
}

// ============================================================ Smart

@Composable
fun SmartPanel(vm: EditorViewModel, project: Project) {
    val busy by vm.busy.collectAsStateWithLifecycle()
    val enabled = busy == null
    PanelColumn {
        Text("כלים אוטומטיים – רצים על הטלפון, בלי אינטרנט ובלי עלות", fontSize = 13.sp, color = MaterialTheme.colorScheme.secondary)
        SmartCard("✂️ הסרת שקטים", "מזהה קטעים שקטים (הפסקות, גמגומים) וחותך אותם אוטומטית.") {
            Button(onClick = { vm.removeSilence(false) }, enabled = enabled) { Text("בקליפ הנבחר") }
            OutlinedButton(onClick = { vm.removeSilence(true) }, enabled = enabled) { Text("בכל הקליפים") }
        }
        SmartCard("🎬 זיהוי סצנות", "מנתח את התמונה ומפצל את הקליפ הנבחר בכל מעבר סצנה.") {
            Button(onClick = { vm.splitScenes() }, enabled = enabled) { Text("פצל לסצנות") }
        }
        SmartCard("⚡ תקציר אוטומטי", "בוחר את הרגעים הכי חזקים (קול + תנועה) מכל הסרטונים ובונה מהם סרטון קצר.") {
            listOf(15, 30, 60).forEach { s ->
                OutlinedButton(onClick = { vm.highlights(s * 1000L) }, enabled = enabled) { Text("$s שניות") }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("כניסה ויציאה בהדרגה (Fade)", modifier = Modifier.weight(1f))
            Switch(checked = project.fadeInOut, onCheckedChange = { vm.commit(project.copy(fadeInOut = it)) })
        }
    }
}

@Composable
private fun SmartCard(title: String, desc: String, buttons: @Composable () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, fontWeight = FontWeight.Bold)
            Text(desc, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) { buttons() }
        }
    }
}

// ============================================================ Claude

@Composable
fun ClaudePanel(vm: EditorViewModel, onOpenSettings: () -> Unit) {
    val chat by vm.chat.collectAsStateWithLifecycle()
    val aiBusy by vm.aiBusy.collectAsStateWithLifecycle()
    val key by vm.apiKey.collectAsStateWithLifecycle()
    var input by remember { mutableStateOf("") }
    val listState = rememberLazyListState()
    LaunchedEffect(chat.size, aiBusy) { if (chat.isNotEmpty()) listState.animateScrollToItem(chat.size - 1 + if (aiBusy) 1 else 0) }

    Column(Modifier.fillMaxSize().padding(horizontal = 10.dp)) {
        if (key.isBlank()) {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant), modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("כדי ש-Claude יערוך בעצמו, הוסף מפתח API בהגדרות.", fontSize = 13.sp, modifier = Modifier.weight(1f))
                    TextButton(onClick = onOpenSettings) { Icon(Icons.Filled.Settings, null, Modifier.size(16.dp)); Text(" הגדרות") }
                }
            }
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = listState, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (chat.isEmpty()) item {
                Column(Modifier.padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("ספר ל-Claude מה לעשות עם הסרטון – הוא רואה את הקליפים ועורך בעצמו.", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(
                            "תהפוך לרילס 9:16 עם כותרת פתיחה",
                            "תוריד את כל השקטים",
                            "תן מראה קולנועי לכל הקליפים",
                            "תכין תקציר של 30 שניות",
                            "מה כדאי לשפר בסרטון?",
                        ).forEach { s -> SuggestionChip(onClick = { vm.askClaude(s) }, label = { Text(s, fontSize = 12.sp) }) }
                    }
                }
            }
            items(chat) { m ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = if (m.fromUser) Arrangement.Start else Arrangement.End) {
                    Box(
                        Modifier.widthIn(max = 300.dp).clip(RoundedCornerShape(14.dp))
                            .background(if (m.fromUser) MaterialTheme.colorScheme.primary.copy(alpha = 0.25f) else MaterialTheme.colorScheme.surfaceVariant)
                            .padding(10.dp)
                    ) { Text(m.text, fontSize = 14.sp) }
                }
            }
            if (aiBusy) item {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(6.dp)) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    Text("  Claude חושב ועורך…", fontSize = 13.sp)
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 6.dp)) {
            OutlinedTextField(
                value = input, onValueChange = { input = it },
                placeholder = { Text("למשל: תחתוך את 5 השניות הראשונות ותוסיף כתוביות") },
                modifier = Modifier.weight(1f), maxLines = 4
            )
            IconButton(
                onClick = { vm.askClaude(input); input = "" },
                enabled = input.isNotBlank() && !aiBusy,
                modifier = Modifier.padding(start = 4.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary)
            ) { Icon(Icons.AutoMirrored.Filled.Send, "שלח", tint = Color.White) }
        }
    }
}

// ============================================================ Filters

@Composable
fun FilterPanel(vm: EditorViewModel, project: Project, selected: Int) {
    val clip = project.clips.getOrNull(selected) ?: return
    var all by remember { mutableStateOf(false) }
    PanelColumn {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("החל על כל הקליפים", modifier = Modifier.weight(1f))
            Switch(checked = all, onCheckedChange = { all = it })
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FILTERS.forEach { (key, name) ->
                val sel = clip.filter == key
                Box(
                    Modifier.size(86.dp, 56.dp).clip(RoundedCornerShape(10.dp))
                        .background(filterSwatch(key))
                        .border(if (sel) 3.dp else 0.dp, if (sel) MaterialTheme.colorScheme.primary else Color.Transparent, RoundedCornerShape(10.dp))
                        .clickable { if (all) vm.applyToAll { it.copy(filter = key) } else vm.updateClip(selected) { it.copy(filter = key) } },
                    contentAlignment = Alignment.BottomCenter
                ) {
                    Text(name, fontSize = 12.sp, color = Color.White, fontWeight = FontWeight.Bold,
                        modifier = Modifier.fillMaxWidth().background(Color(0x88000000)).padding(2.dp))
                }
            }
        }
    }
}

private fun filterSwatch(key: String): Color = when (key) {
    "vivid" -> Color(0xFFE0457B)
    "cinematic" -> Color(0xFF2B5D6B)
    "warm" -> Color(0xFFD9822B)
    "cool" -> Color(0xFF3B7DD8)
    "vintage" -> Color(0xFF9C8A5A)
    "sepia" -> Color(0xFF8E6B43)
    "bw" -> Color(0xFF777777)
    "noir" -> Color(0xFF222222)
    "invert" -> Color(0xFF5B3FA0)
    else -> Color(0xFF4A4752)
}

// ============================================================ Text

@Composable
fun TextPanel(vm: EditorViewModel, project: Project, pb: PlaybackState) {
    var editing by remember { mutableStateOf<TextItem?>(null) }
    PanelColumn {
        Button(onClick = {
            val g = pb.globalMs(project)
            editing = TextItem(text = "", startMs = g, endMs = (g + 3000).coerceAtMost(project.totalMs.coerceAtLeast(g + 500)))
        }) { Text("+ הוסף טקסט בנקודת הסמן") }
        if (project.texts.isEmpty()) Label("אין עדיין טקסטים. אפשר גם לבקש מ-Claude להוסיף כותרות.")
        project.texts.sortedBy { it.startMs }.forEach { t ->
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant), modifier = Modifier.fillMaxWidth()) {
                Row(Modifier.padding(horizontal = 10.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).clickable { pb.seekGlobal(t.startMs) }) {
                        Text(t.text, fontWeight = FontWeight.Bold, maxLines = 1)
                        Text("${formatMs(t.startMs)} – ${formatMs(t.endMs)}", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    IconButton(onClick = { editing = t }) { Icon(Icons.Filled.Edit, "ערוך") }
                    IconButton(onClick = { vm.deleteText(t.id) }) { Icon(Icons.Filled.Delete, "מחק") }
                }
            }
        }
    }
    editing?.let { t -> TextEditDialog(t, project.totalMs, onDismiss = { editing = null }) { vm.upsertText(it); editing = null } }
}

@Composable
private fun TextEditDialog(initial: TextItem, totalMs: Long, onDismiss: () -> Unit, onSave: (TextItem) -> Unit) {
    var t by remember { mutableStateOf(initial) }
    val colors = listOf(0xFFFFFFFF, 0xFFFFD84D, 0xFFD97757, 0xFF4DD0E1, 0xFF7CFC8A, 0xFFFF5C8A, 0xFF000000).map { it.toInt() }
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = { if (t.text.isNotBlank()) onSave(t) }) { Text("שמור") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("ביטול") } },
        title = { Text("טקסט על המסך") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(t.text, { t = t.copy(text = it) }, label = { Text("טקסט") }, modifier = Modifier.fillMaxWidth())
                Label("זמן: ${formatMs(t.startMs)} – ${formatMs(t.endMs)}")
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    RangeSlider(
                        value = t.startMs.toFloat()..t.endMs.toFloat(),
                        onValueChange = { t = t.copy(startMs = it.start.toLong(), endMs = it.endInclusive.toLong().coerceAtLeast(it.start.toLong() + 200)) },
                        valueRange = 0f..totalMs.coerceAtLeast(1000).toFloat()
                    )
                }
                Label("מיקום")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("למעלה" to 0.75f, "מרכז" to 0f, "למטה" to -0.72f).forEach { (n, y) ->
                        FilterChip(selected = t.y == y, onClick = { t = t.copy(y = y) }, label = { Text(n) })
                    }
                }
                Label("גודל")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("קטן" to 0.045f, "בינוני" to 0.065f, "גדול" to 0.1f, "ענק" to 0.14f).forEach { (n, s) ->
                        FilterChip(selected = t.size == s, onClick = { t = t.copy(size = s) }, label = { Text(n) })
                    }
                }
                Label("צבע")
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    colors.forEach { c ->
                        Box(Modifier.size(28.dp).clip(CircleShape).background(Color(c))
                            .border(if (t.color == c) 3.dp else 1.dp, if (t.color == c) MaterialTheme.colorScheme.primary else Color.Gray, CircleShape)
                            .clickable { t = t.copy(color = c) })
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("רקע כהה", modifier = Modifier.weight(1f))
                    Switch(checked = t.background, onCheckedChange = { t = t.copy(background = it) })
                }
            }
        }
    )
}

// ============================================================ Audio

@Composable
fun AudioPanel(vm: EditorViewModel, project: Project) {
    val pickMusic = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { vm.setMusic(it) } }
    PanelColumn {
        Text("מוזיקת רקע", fontWeight = FontWeight.Bold)
        val m = project.music
        if (m == null) {
            Button(onClick = { pickMusic.launch(arrayOf("audio/*")) }) { Icon(Icons.Filled.MusicNote, null); Text(" בחר שיר") }
        } else {
            Text("🎵 ${m.name}", maxLines = 1)
            LabeledSlider("ווליום", m.volume, 0f..1f, { "${(it * 100).toInt()}%" }) { v -> vm.commit(project.copy(music = m.copy(volume = v))) }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(onClick = { pickMusic.launch(arrayOf("audio/*")) }) { Text("החלף") }
                OutlinedButton(onClick = { vm.commit(project.copy(music = null)) }) { Text("הסר") }
            }
        }
        Spacer(Modifier.height(8.dp))
        Text("שמע מקורי של הקליפים", fontWeight = FontWeight.Bold)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedButton(onClick = { vm.applyToAll { it.copy(volume = 0f) } }) { Text("השתק הכל") }
            OutlinedButton(onClick = { vm.applyToAll { it.copy(volume = 1f) } }) { Text("החזר ל-100%") }
            OutlinedButton(onClick = { vm.applyToAll { it.copy(volume = 0.3f) } }) { Text("הנמך (30%)") }
        }
    }
}

// ============================================================ Format

@Composable
fun FormatPanel(vm: EditorViewModel, project: Project) {
    PanelColumn {
        Label("יחס תמונה")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("original" to "מקורי", "9:16" to "9:16 רילס/טיקטוק", "16:9" to "16:9 יוטיוב", "1:1" to "1:1 ריבוע", "4:5" to "4:5 פוסט").forEach { (k, n) ->
                FilterChip(selected = project.aspect == k, onClick = { vm.commit(project.copy(aspect = k)) }, label = { Text(n) })
            }
        }
        Label("התאמה למסגרת")
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(selected = project.fill, onClick = { vm.commit(project.copy(fill = true)) }, label = { Text("מילוי (חיתוך שוליים)") })
            FilterChip(selected = !project.fill, onClick = { vm.commit(project.copy(fill = false)) }, label = { Text("התאמה (פסים שחורים)") })
        }
        Label("איכות")
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(720 to "720p", 1080 to "1080p HD", 1440 to "2K").forEach { (q, n) ->
                FilterChip(selected = project.quality == q, onClick = { vm.commit(project.copy(quality = q)) }, label = { Text(n) })
            }
        }
        val (w, h) = project.outputSize()
        Label("גודל פלט: ${w}×${h} · אורך ${formatMs(project.totalMs)}")
        Spacer(Modifier.height(8.dp))
        OutlinedButton(onClick = { vm.newProject() }) { Text("פרויקט חדש") }
    }
}

// ============================================================ Dialogs

@Composable
fun SettingsDialog(vm: EditorViewModel, onDismiss: () -> Unit) {
    var key by remember { mutableStateOf(vm.apiKey.value) }
    var model by remember { mutableStateOf(vm.model.value) }
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = { vm.saveSettings(key, model); onDismiss() }) { Text("שמור") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("ביטול") } },
        title = { Text("הגדרות Claude") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("מפתח API מ-console.anthropic.com (נשמר רק בטלפון שלך). מנוי Claude Pro/Max לא כולל API.", fontSize = 13.sp)
                OutlinedTextField(key, { key = it }, label = { Text("API Key") }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), modifier = Modifier.fillMaxWidth())
                OutlinedTextField(model, { model = it }, label = { Text("מודל") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("claude-sonnet-5-5", "claude-opus-5-5", "claude-haiku-5-5").forEach { m ->
                        FilterChip(selected = model == m, onClick = { model = m }, label = { Text(m.removePrefix("claude-"), fontSize = 11.sp) })
                    }
                }
            }
        }
    )
}

@Composable
fun ExportDialog(vm: EditorViewModel, st: ExportState) {
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = {},
        title = { Text(if (st.running) "מייצא סרטון…" else if (st.error != null) "הייצוא נכשל" else "הסרטון מוכן! 🎉") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (st.running) {
                    LinearProgressIndicator(progress = { st.progress / 100f }, modifier = Modifier.fillMaxWidth())
                    Text("${st.progress}%")
                } else if (st.error != null) Text(st.error)
                else Text("נשמר בגלריה בתיקייה Movies/ClaudeEditor")
            }
        },
        confirmButton = {
            if (st.running) TextButton(onClick = vm::cancelExport) { Text("ביטול") }
            else if (st.resultUri != null) Row {
                TextButton(onClick = {
                    val send = Intent(Intent.ACTION_SEND).setType("video/mp4").putExtra(Intent.EXTRA_STREAM, st.resultUri)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    context.startActivity(Intent.createChooser(send, "שתף"))
                }) { Text("שתף") }
                TextButton(onClick = {
                    context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(st.resultUri, "video/mp4").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                }) { Text("צפה") }
                TextButton(onClick = vm::dismissExport) { Text("סגור") }
            } else TextButton(onClick = vm::dismissExport) { Text("סגור") }
        }
    )
}
