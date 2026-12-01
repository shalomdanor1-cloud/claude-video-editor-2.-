@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package com.claude.videoeditor.ui

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.claude.videoeditor.EditorViewModel
import com.claude.videoeditor.ExportState
import com.claude.videoeditor.model.Project
import com.claude.videoeditor.model.formatMs

/** Rough output size estimate in MB. */
fun estimateMb(p: Project): Float {
    val (w, h) = p.outputSize()
    val mbps = if (p.bitrateMbps > 0) p.bitrateMbps.toFloat() else (w.toFloat() * h * p.fps * 0.1f / 1_000_000f).coerceIn(2f, 60f)
    return (mbps + 0.13f) * (p.totalMs / 1000f) / 8f
}

@Composable
fun ExportSheet(vm: EditorViewModel, project: Project, state: ExportState, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheet, containerColor = C.Surface) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 20.dp).navigationBarsPadding(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            when {
                state.running -> {
                    Text("מייצא… ${state.progress}%", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                    LinearProgressIndicator(progress = { state.progress / 100f }, modifier = Modifier.fillMaxWidth().height(8.dp))
                    Text("אפשר להמשיך להשתמש בטלפון; אל תסגור את האפליקציה.", color = C.Muted, fontSize = 12.sp)
                    OutlinedButton(onClick = { vm.cancelExport() }) { Text("ביטול") }
                }
                state.resultUri != null -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.CheckCircle, null, tint = Color(0xFF4CAF50), modifier = Modifier.size(32.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("הסרטון נשמר בגלריה!", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                    }
                    Text("Movies/ClaudeEditor", color = C.Muted, fontSize = 12.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = {
                            val i = Intent(Intent.ACTION_SEND).setType("video/mp4").putExtra(Intent.EXTRA_STREAM, state.resultUri)
                                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            ctx.startActivity(Intent.createChooser(i, "שיתוף הסרטון"))
                        }) { Icon(Icons.Filled.Share, null); Spacer(Modifier.width(6.dp)); Text("שיתוף") }
                        OutlinedButton(onClick = {
                            try {
                                ctx.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(state.resultUri, "video/mp4").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                            } catch (e: Exception) { vm.toast.value = "אין אפליקציה לפתיחת וידאו" }
                        }) { Icon(Icons.Filled.PlayCircle, null); Spacer(Modifier.width(6.dp)); Text("פתח") }
                        TextButton(onClick = onDismiss) { Text("סגור") }
                    }
                }
                state.error != null -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.ErrorOutline, null, tint = Color(0xFFFF6B6B), modifier = Modifier.size(28.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("הייצוא נכשל", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                    }
                    Text(state.error, fontSize = 12.sp, color = C.Muted)
                    Text("טיפ: נסה רזולוציה נמוכה יותר או 30fps.", fontSize = 12.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { vm.dismissExport(); vm.startExport() }) { Text("נסה שוב") }
                        TextButton(onClick = { vm.dismissExport() }) { Text("הגדרות") }
                    }
                }
                else -> {
                    Text("ייצוא סרטון", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                    val (w, h) = project.outputSize()
                    Text("${w}×${h} · ${formatMs(project.totalMs)} · יחס ${if (project.aspect == "original") "מקורי" else project.aspect}", color = C.Muted, fontSize = 12.sp)
                    SectionLabel("רזולוציה")
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(480 to "480p", 720 to "720p", 1080 to "1080p", 1440 to "2K", 2160 to "4K").forEach { (q, l) ->
                            ChoiceTile(l, project.quality == q, { vm.updateProject { it.copy(quality = q) } })
                        }
                    }
                    SectionLabel("קצב פריימים")
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(24, 30, 60).forEach { f -> ChoiceTile("$f fps", project.fps == f, { vm.updateProject { it.copy(fps = f) } }) }
                    }
                    SectionLabel("קצב נתונים")
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(0 to "אוטומטי", 8 to "8 Mbps", 16 to "16 Mbps", 32 to "32 Mbps").forEach { (b, l) ->
                            ChoiceTile(l, project.bitrateMbps == b, { vm.updateProject { it.copy(bitrateMbps = b) } })
                        }
                    }
                    Text("גודל משוער: ~${"%.0f".format(estimateMb(project).coerceAtLeast(1f))} MB", fontSize = 13.sp)
                    if (project.quality >= 1440) Text("4K/2K דורש מכשיר חזק; אם הייצוא נכשל נסה 1080p.", fontSize = 11.sp, color = C.Muted)
                    Button(onClick = { vm.startExport() }, enabled = project.clips.isNotEmpty(), modifier = Modifier.fillMaxWidth().height(48.dp)) {
                        Icon(Icons.Filled.FileUpload, null); Spacer(Modifier.width(8.dp)); Text("ייצא לגלריה", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}
