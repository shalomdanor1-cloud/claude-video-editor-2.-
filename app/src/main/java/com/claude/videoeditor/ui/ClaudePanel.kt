package com.claude.videoeditor.ui

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.claude.videoeditor.EditorViewModel
import com.claude.videoeditor.ai.ChatMsg
import com.claude.videoeditor.ai.ClaudeClient

@Composable
fun ClaudePanel(vm: EditorViewModel, a: EditorActions, close: () -> Unit) {
    val chat by vm.chat.collectAsStateWithLifecycle()
    val aiBusy by vm.aiBusy.collectAsStateWithLifecycle()
    val apiKey by vm.apiKey.collectAsStateWithLifecycle()
    val tts by vm.ttsEnabled.collectAsStateWithLifecycle()
    val conversation by vm.conversation.collectAsStateWithLifecycle()
    val voice = vm.voice
    var input by remember { mutableStateOf("") }
    val list = rememberLazyListState()

    LaunchedEffect(chat.size) { if (chat.isNotEmpty()) list.animateScrollToItem(chat.lastIndex) }

    ToolPanel("Claude", { vm.stopConversation(); close() }, scroll = false, actions = {
        IconButton(onClick = { vm.setTts(!tts) }) {
            Icon(if (tts) Icons.AutoMirrored.Filled.VolumeUp else Icons.AutoMirrored.Filled.VolumeOff, if (tts) "השתק קול" else "הפעל קול", tint = if (tts) C.Accent else C.Muted)
        }
        IconButton(onClick = { vm.clearChat() }) { Icon(Icons.Filled.DeleteSweep, "נקה שיחה") }
        IconButton(onClick = a.openSettings) { Icon(Icons.Filled.Settings, "הגדרות") }
    }) {
        if (apiKey.isBlank()) {
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Color(0x22FFB300)).clickable(onClick = a.openSettings).padding(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Filled.Key, null, tint = Color(0xFFFFC107), modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("מצב פקודות בסיסי (בלי מפתח API). אפשר לדבר: \"חתוך כאן\", \"מהירות פי 2\"… להוספת מפתח לחץ כאן.", fontSize = 11.sp)
            }
        }
        LazyColumn(Modifier.fillMaxWidth().weight(1f), state = list, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (chat.isEmpty()) item { Suggestions { vm.submit(it) } }
            items(chat, key = { it.id }) { m -> Bubble(m) }
            if (aiBusy) item {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(4.dp)) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                    Text("Claude עובד…", fontSize = 12.sp, color = C.Muted, modifier = Modifier.weight(1f))
                    TextButton(onClick = { vm.stopAgent() }) { Text("עצור") }
                }
            }
        }
        // live voice status
        if (voice.listening || voice.speaking) {
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(C.Surface2).padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (voice.listening) {
                    PulsingDot(voice.level)
                    Spacer(Modifier.width(10.dp))
                    Text(voice.partial.ifBlank { "מקשיב… דבר עכשיו" }, fontStyle = FontStyle.Italic, fontSize = 14.sp, modifier = Modifier.weight(1f))
                    TextButton(onClick = { voice.stopListening() }) { Text("סיימתי") }
                } else {
                    Text("🔊 Claude מדבר…", fontSize = 13.sp, modifier = Modifier.weight(1f))
                    TextButton(onClick = { voice.stopSpeaking() }) { Text("השתק") }
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = input, onValueChange = { input = it }, modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                placeholder = { Text("בקש עריכה… למשל: תעשה מזה רילס של 30 שניות", fontSize = 13.sp) },
                maxLines = 3, enabled = !aiBusy,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { vm.submit(input); input = "" }),
            )
            IconButton(onClick = { vm.submit(input); input = "" }, enabled = input.isNotBlank() && !aiBusy) { Icon(Icons.AutoMirrored.Filled.Send, "שלח", tint = C.Accent) }
            IconButton(onClick = { a.withMic { vm.listenOnce() } }, enabled = !aiBusy) {
                Icon(Icons.Filled.Mic, "דבר", tint = if (voice.listening && !conversation) C.Accent else C.OnSurface)
            }
        }
        Button(
            onClick = { if (conversation) vm.stopConversation() else a.withMic { vm.startConversation() } },
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(containerColor = if (conversation) Color(0xFFB3261E) else C.Accent),
        ) {
            Icon(if (conversation) Icons.Filled.Stop else Icons.Filled.RecordVoiceOver, null)
            Spacer(Modifier.width(8.dp))
            Text(if (conversation) "סיים שיחה" else "מצב שיחה – דבר עם Claude", fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun PulsingDot(level: Float) {
    val inf = rememberInfiniteTransition(label = "pulse")
    val p by inf.animateFloat(0.85f, 1.15f, infiniteRepeatable(tween(600), RepeatMode.Reverse), label = "p")
    Box(Modifier.size(28.dp), contentAlignment = Alignment.Center) {
        Box(Modifier.size(28.dp).scale(p * (0.8f + level * 0.6f)).clip(CircleShape).background(C.Accent.copy(alpha = 0.35f)))
        Box(Modifier.size(14.dp).clip(CircleShape).background(C.Accent))
    }
}

@Composable
private fun Suggestions(onPick: (String) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text("שלום! אני Claude. אפשר לדבר איתי בקול או בכתב, ואני עורך בשבילך.", fontSize = 13.sp, color = C.Muted)
        Spacer(Modifier.size(6.dp))
        val s = listOf("מה אתה יודע לעשות?", "תעשה מזה רילס של 30 שניות", "הוסף כתוביות", "תסיר שקטים", "פילטר קולנועי לכל הקליפים", "הוסף מעברים", "יחס 9 על 16")
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(s) { q -> ChoiceTile(q, false, { onPick(if (q == "מה אתה יודע לעשות?") "עזרה" else q) }) }
        }
    }
}

@Composable
private fun Bubble(m: ChatMsg) {
    when (m.role) {
        "tool" -> Text(m.text, fontSize = 11.sp, color = C.Muted, modifier = Modifier.padding(horizontal = 8.dp))
        "info" -> Text(m.text, fontSize = 12.sp, color = Color(0xFFFFC107), modifier = Modifier.padding(horizontal = 8.dp))
        else -> {
            val user = m.role == "user"
            val err = m.role == "error"
            Row(Modifier.fillMaxWidth(), horizontalArrangement = if (user) Arrangement.Start else Arrangement.End) {
                Surface(
                    color = when { user -> C.Accent; err -> Color(0x33FF5252); else -> C.Surface2 },
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.widthIn(max = 300.dp),
                ) { Text(m.text, fontSize = 14.sp, color = if (user) Color.White else C.OnSurface, modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) }
            }
        }
    }
}

@Composable
fun SettingsDialog(vm: EditorViewModel, onDismiss: () -> Unit) {
    var key by remember { mutableStateOf(vm.apiKey.value) }
    var model by remember { mutableStateOf(vm.model.value) }
    var tts by remember { mutableStateOf(vm.ttsEnabled.value) }
    var rate by remember { mutableFloatStateOf(vm.speechRate.value) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("הגדרות Claude וקול") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "מנוי Claude (Pro/Max) אינו כולל מפתח API. כדי ש-Claude יערוך בחופשיות צריך מפתח מ-console.anthropic.com ← API Keys (בתשלום לפי שימוש). " +
                        "בלי מפתח האפליקציה עדיין מדברת ומבצעת פקודות קוליות בסיסיות.",
                    fontSize = 12.sp, color = C.Muted,
                )
                OutlinedTextField(
                    value = key, onValueChange = { key = it }, label = { Text("מפתח API (sk-ant-…)") }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth(),
                )
                SectionLabel("מודל")
                ClaudeClient.MODELS.forEach { (id, label) ->
                    ChoiceTile(label, model == id, { model = id }, Modifier.fillMaxWidth())
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("הקראת תשובות בקול")
                        Text("Claude עונה בדיבור בעברית", fontSize = 11.sp, color = C.Muted)
                    }
                    Switch(checked = tts, onCheckedChange = { tts = it })
                }
                LabeledSlider("קצב דיבור", rate, 0.6f..1.8f, { "%.1fx".format(it) }) { rate = it }
                if (!vm.voice.ttsHebrew) Text("לא נמצא קול עברי במכשיר. התקן/עדכן 'Speech Services by Google' והורד את חבילת העברית.", fontSize = 11.sp, color = Color(0xFFFFC107))
            }
        },
        confirmButton = { TextButton(onClick = { vm.saveSettings(key, model, tts, rate); onDismiss() }) { Text("שמור") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("ביטול") } },
    )
}
