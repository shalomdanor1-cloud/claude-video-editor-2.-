@file:OptIn(ExperimentalMaterial3Api::class)

package com.claude.videoeditor.ui

import androidx.compose.ui.draw.shadow
import android.Manifest
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.AcUnit
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Animation
import androidx.compose.material.icons.filled.AspectRatio
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.ClosedCaption
import androidx.compose.material.icons.filled.Compare
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.Crop
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.EmojiEmotions
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.FilterVintage
import androidx.compose.material.icons.filled.FindReplace
import androidx.compose.material.icons.filled.FontDownload
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Hearing
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PictureInPicture
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.ZoomIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.claude.videoeditor.EditorViewModel
import com.claude.videoeditor.SelKind
import com.claude.videoeditor.Selection
import com.claude.videoeditor.model.Project
import com.claude.videoeditor.model.formatMs

private data class Tool(val icon: ImageVector, val label: String, val active: Boolean = false, val enabled: Boolean = true, val onClick: () -> Unit)

/** Shared launchers + permission helper passed to panels. */
class EditorActions(
    val pickMedia: () -> Unit,
    val pickReplace: () -> Unit,
    val pickMusic: () -> Unit,
    val pickSfx: () -> Unit,
    val pickOverlay: () -> Unit,
    val pickBeatMusic: (Int) -> Unit,
    val withMic: (() -> Unit) -> Unit,
    val openExport: () -> Unit,
    val openSettings: () -> Unit,
)

@Composable
fun EditorScreen(vm: EditorViewModel) {
    val context = LocalContext.current
    val project by vm.project.collectAsStateWithLifecycle()
    val selection by vm.selection.collectAsStateWithLifecycle()
    val panel by vm.panel.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val busyProgress by vm.busyProgress.collectAsStateWithLifecycle()
    val toast by vm.toast.collectAsStateWithLifecycle()
    val canUndo by vm.canUndo.collectAsStateWithLifecycle()
    val canRedo by vm.canRedo.collectAsStateWithLifecycle()
    val exportState by vm.export.collectAsStateWithLifecycle()
    val fullscreen by vm.fullscreen.collectAsStateWithLifecycle()
    val pp = vm.player

    var showSettings by remember { mutableStateOf(false) }
    var showExport by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var beatCut by remember { mutableStateOf(0) }
    var pendingMic by remember { mutableStateOf<(() -> Unit)?>(null) }

    LaunchedEffect(toast) {
        toast?.let { Toast.makeText(context, it, Toast.LENGTH_SHORT).show(); vm.toast.value = null }
    }
    LaunchedEffect(exportState.running) { if (exportState.running) showExport = true }
    LaunchedEffect(pp.error) { pp.error?.let { Toast.makeText(context, "שגיאת נגן: $it", Toast.LENGTH_SHORT).show(); pp.error = null } }

    val pickMedia = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { vm.addMedia(it) }
    val pickReplace = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val id = selection?.takeIf { it.kind == SelKind.CLIP }?.id
        if (uri != null && id != null) vm.replaceClip(id, uri)
    }
    val pickMusic = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { vm.addMusic(it, "music") } }
    val pickSfx = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { vm.addMusic(it, "sfx") } }
    val pickOverlay = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { vm.addOverlayMedia(it) } }
    val pickBeat = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { vm.pickMusicForBeatSync(it, beatCut) } }
    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val a = pendingMic
        pendingMic = null
        if (granted) a?.invoke() else vm.toast.value = "בלי הרשאת מיקרופון אי אפשר להקליט או לדבר עם Claude"
    }

    val actions = remember {
        EditorActions(
            pickMedia = { pickMedia.launch(arrayOf("video/*", "image/*")) },
            pickReplace = { pickReplace.launch(arrayOf("video/*", "image/*")) },
            pickMusic = { pickMusic.launch(arrayOf("audio/*")) },
            pickSfx = { pickSfx.launch(arrayOf("audio/*")) },
            pickOverlay = { pickOverlay.launch(arrayOf("image/*", "video/*")) },
            pickBeatMusic = { n -> beatCut = n; pickBeat.launch(arrayOf("audio/*")) },
            withMic = { action ->
                if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) action()
                else { pendingMic = action; micPermission.launch(Manifest.permission.RECORD_AUDIO) }
            },
            openExport = { pp.pause(); showExport = true },
            openSettings = { showSettings = true },
        )
    }

    BackHandler {
        when {
            fullscreen -> vm.fullscreen.value = false
            panel != null -> vm.openPanel(null)
            selection != null -> vm.deselect()
            else -> vm.closeProject()
        }
    }

    Surface(color = C.Bg, modifier = Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().systemBarsPadding().imePadding()) {
            if (!fullscreen) TopBar(vm, project, onRename = { renaming = true }, onExport = actions.openExport)
            if (busy != null) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp)) {
                    Text("✨ " + (busy ?: ""), fontSize = 12.sp, color = C.Accent, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium)
                    Spacer(Modifier.height(3.dp))
                    if (busyProgress > 0f) LinearProgressIndicator(progress = { busyProgress }, modifier = Modifier.fillMaxWidth().height(4.dp).clip(CircleShape), color = C.Pink, trackColor = C.Surface3)
                    else LinearProgressIndicator(Modifier.fillMaxWidth().height(4.dp).clip(CircleShape), color = C.Pink, trackColor = C.Surface3)
                }
            }
            Box(Modifier.fillMaxWidth().weight(1f).padding(horizontal = if (fullscreen) 0.dp else 10.dp).clip(RoundedCornerShape(if (fullscreen) 0.dp else 22.dp)).background(Color.Black)) {
                if (project.clips.isEmpty()) EmptyEditor(onPick = actions.pickMedia, onClaude = { vm.openPanel("claude") })
                else PreviewStage(vm, project, selection, Modifier.fillMaxSize())
            }
            Transport(vm, project, canUndo, canRedo, fullscreen)
            if (!fullscreen) {
                val p = panel
                if (p != null) {
                    Box(Modifier.fillMaxWidth().heightIn(max = if (p == "claude") 420.dp else 330.dp)) {
                        PanelHost(vm, p, project, selection, actions)
                    }
                } else {
                    if (project.clips.isNotEmpty()) {
                        Timeline(vm, project, selection, Modifier.fillMaxWidth().height(200.dp), onAddMedia = actions.pickMedia,
                            onQuickAdd = { what ->
                                when (what) {
                                    "audio" -> vm.openPanel("audio")
                                    "text" -> { vm.addText(); vm.openPanel("text") }
                                    "captions" -> vm.openPanel("captions")
                                }
                            })
                    }
                    Toolbar(vm, project, selection, actions)
                }
            }
        }
    }

    if (renaming) {
        var name by remember { mutableStateOf(project.name) }
        AlertDialog(
            onDismissRequest = { renaming = false },
            title = { Text("שם הפרויקט") },
            text = { OutlinedTextField(value = name, onValueChange = { name = it }, singleLine = true) },
            confirmButton = { TextButton(onClick = { vm.renameProject(project.id, name); renaming = false }) { Text("שמור") } },
            dismissButton = { TextButton(onClick = { renaming = false }) { Text("ביטול") } },
        )
    }
    if (showSettings) SettingsDialog(vm) { showSettings = false }
    if (showExport) ExportSheet(vm, project, exportState) { showExport = false; if (!exportState.running) vm.dismissExport() }
}

@Composable
private fun EmptyEditor(onPick: () -> Unit, onClaude: () -> Unit) {
    Column(Modifier.fillMaxSize().padding(28.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Box(Modifier.size(84.dp).clip(RoundedCornerShape(28.dp)).background(G.brand), contentAlignment = Alignment.Center) {
            Icon(Icons.Filled.Movie, null, Modifier.size(42.dp), tint = Color.White)
        }
        Spacer(Modifier.height(12.dp))
        Text("הפרויקט ריק", fontSize = 20.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(6.dp))
        Text("הוסף סרטונים ותמונות כדי להתחיל לערוך. אפשר גם לדבר עם Claude.", color = C.Muted, textAlign = TextAlign.Center)
        Spacer(Modifier.height(18.dp))
        GradientButton("הוסף מדיה", onClick = onPick, icon = Icons.Filled.Add)
        TextButton(onClick = onClaude) { Text("דבר עם Claude") }
    }
}

@Composable
private fun TopBar(vm: EditorViewModel, project: Project, onRename: () -> Unit, onExport: () -> Unit) {
    var quick by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.padding(start = 6.dp).size(40.dp).glass(CircleShape).clickable { vm.closeProject() }, contentAlignment = Alignment.Center) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, "חזרה לפרויקטים", modifier = Modifier.size(20.dp))
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f).clickable(onClick = onRename).padding(vertical = 4.dp)) {
            Text(project.name, fontWeight = FontWeight.Bold, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("${project.clips.size} קליפים · ${formatMs(project.totalMs)}", fontSize = 11.sp, color = C.Muted, maxLines = 1)
        }
        Box {
            Text("${project.quality}p · ${project.fps}", fontSize = 12.sp, color = C.OnSurface, fontWeight = FontWeight.Medium,
                modifier = Modifier.glass(CircleShape).clickable { quick = true }.padding(horizontal = 12.dp, vertical = 8.dp))
            DropdownMenu(expanded = quick, onDismissRequest = { quick = false }) {
                Text("רזולוציה", fontSize = 12.sp, color = C.Muted, modifier = Modifier.padding(horizontal = 12.dp))
                listOf(480, 720, 1080, 1440, 2160).forEach { q ->
                    DropdownMenuItem(text = { Text("${q}p" + if (q == project.quality) "  ✓" else "") }, onClick = { vm.updateProject { it.copy(quality = q) } })
                }
                HorizontalDivider()
                Text("קצב פריימים", fontSize = 12.sp, color = C.Muted, modifier = Modifier.padding(horizontal = 12.dp))
                listOf(24, 30, 60).forEach { f ->
                    DropdownMenuItem(text = { Text("$f fps" + if (f == project.fps) "  ✓" else "") }, onClick = { vm.updateProject { it.copy(fps = f) }; quick = false })
                }
            }
        }
        Spacer(Modifier.width(8.dp))
        GradientButton("ייצוא", onClick = onExport, icon = Icons.Filled.FileUpload, enabled = project.clips.isNotEmpty(), height = 40.dp)
        Spacer(Modifier.width(8.dp))
    }
}

@Composable
private fun Transport(vm: EditorViewModel, project: Project, canUndo: Boolean, canRedo: Boolean, fullscreen: Boolean) {
    val pp = vm.player
    Ltr {
        Row(Modifier.fillMaxWidth().height(58.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { vm.undo() }, enabled = canUndo) { Icon(Icons.AutoMirrored.Filled.Undo, "בטל") }
            IconButton(onClick = { vm.redo() }, enabled = canRedo) { Icon(Icons.AutoMirrored.Filled.Redo, "שחזר") }
            Row(Modifier.weight(1f), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                Text(formatMs(pp.timeMs), fontSize = 13.sp, color = C.OnSurface, fontWeight = FontWeight.SemiBold)
                Text(" / ${formatMs(project.totalMs)}", fontSize = 12.sp, color = C.Muted)
            }
            Box(
                Modifier.size(48.dp).shadow(14.dp, CircleShape, ambientColor = C.Pink, spotColor = C.Pink).clip(CircleShape).background(G.brand)
                    .clickable(enabled = project.clips.isNotEmpty()) { pp.toggle() },
                contentAlignment = Alignment.Center,
            ) { Icon(if (pp.playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, if (pp.playing) "עצור" else "נגן", tint = Color.White, modifier = Modifier.size(28.dp)) }
            Spacer(Modifier.weight(1f))
            IconButton(onClick = { vm.fullscreen.value = !fullscreen }) { Icon(if (fullscreen) Icons.Filled.FullscreenExit else Icons.Filled.Fullscreen, "מסך מלא") }
        }
    }
}

@Composable
private fun Toolbar(vm: EditorViewModel, project: Project, selection: Selection?, a: EditorActions) {
    val tools: List<Tool> = when (selection?.kind) {
        SelKind.CLIP -> {
            val c = project.clips.firstOrNull { it.id == selection.id }
            val idx = project.clips.indexOfFirst { it.id == selection.id }
            listOf(
                Tool(Icons.Filled.ContentCut, "פיצול") { vm.splitAtPlayhead() },
                Tool(Icons.Filled.Speed, "מהירות") { vm.openPanel("speed") },
                Tool(Icons.AutoMirrored.Filled.VolumeUp, "עוצמה") { vm.openPanel("volume") },
                Tool(Icons.Filled.GraphicEq, "פייד שמע") { vm.openPanel("fades") },
                Tool(Icons.Filled.FilterVintage, "פילטרים") { vm.openPanel("filters") },
                Tool(Icons.Filled.Tune, "התאמה") { vm.openPanel("adjust") },
                Tool(Icons.Filled.Crop, "חיתוך/סיבוב") { vm.openPanel("crop") },
                Tool(Icons.Filled.ZoomIn, "קן ברנס", active = c?.kenBurns != "none") { vm.openPanel("kenburns") },
                Tool(Icons.Filled.Compare, "מעבר", active = c?.transitionIn != "none") {
                    if (idx == 0) vm.toast.value = "המעבר מוגדר בכניסה לקליפ – בחר קליפ שאינו הראשון" else vm.openPanel("transition")
                },
                Tool(Icons.Filled.ContentCopy, "שכפול") { vm.duplicateSelected() },
                Tool(Icons.Filled.FindReplace, "החלפה") { a.pickReplace() },
                Tool(Icons.Filled.AcUnit, "הקפאה", enabled = c?.type == "video") { vm.freezeFrame() },
                Tool(Icons.Filled.Replay, "הפוך", active = c?.reversed == true, enabled = c?.type == "video") {
                    c?.let { cc -> vm.updateClip(cc.id) { it.copy(reversed = !it.reversed) }; vm.toast.value = if (!cc.reversed) "הקליפ יתנגן הפוך בייצוא" else "בוטל" }
                },
                Tool(Icons.Filled.Hearing, "ניקוי רעש", active = c?.denoise == true, enabled = c?.hasAudio == true) {
                    c?.let { cc -> vm.updateClip(cc.id) { it.copy(denoise = !it.denoise) }; vm.toast.value = if (!cc.denoise) "ניקוי רעשים יופעל בייצוא" else "ניקוי רעשים כבוי" }
                },
                Tool(Icons.Filled.Delete, "מחיקה") { vm.deleteSelected() },
            )
        }
        SelKind.TEXT -> listOf(
            Tool(Icons.Filled.Edit, "עריכה") { vm.openPanel("text") },
            Tool(Icons.Filled.FontDownload, "סגנון") { vm.openPanel("text_style") },
            Tool(Icons.Filled.Animation, "אנימציה") { vm.openPanel("text_anim") },
            Tool(Icons.Filled.Timer, "תזמון") { vm.openPanel("text_timing") },
            Tool(Icons.Filled.ContentCopy, "שכפול") { vm.duplicateSelected() },
            Tool(Icons.Filled.Delete, "מחיקה") { vm.deleteSelected() },
        )
        SelKind.OVERLAY -> listOf(
            Tool(Icons.Filled.Tune, "הגדרות") { vm.openPanel("overlay") },
            Tool(Icons.Filled.ContentCopy, "שכפול") { vm.duplicateSelected() },
            Tool(Icons.Filled.Delete, "מחיקה") { vm.deleteSelected() },
        )
        SelKind.AUDIO -> listOf(
            Tool(Icons.Filled.Tune, "עוצמה ופייד") { vm.openPanel("audio_item") },
            Tool(Icons.Filled.ContentCopy, "שכפול") { vm.duplicateSelected() },
            Tool(Icons.Filled.Delete, "מחיקה") { vm.deleteSelected() },
        )
        null -> listOf(
            Tool(Icons.Filled.ContentCut, "עריכה", enabled = project.clips.isNotEmpty()) { vm.selectClipAtPlayhead() },
            Tool(Icons.Filled.MusicNote, "שמע") { vm.openPanel("audio") },
            Tool(Icons.Filled.TextFields, "טקסט") { vm.addText(); vm.openPanel("text") },
            Tool(Icons.Filled.ClosedCaption, "כתוביות") { vm.openPanel("captions") },
            Tool(Icons.Filled.EmojiEmotions, "סטיקרים") { vm.openPanel("stickers") },
            Tool(Icons.Filled.PictureInPicture, "שכבה") { a.pickOverlay() },
            Tool(Icons.Filled.FilterVintage, "פילטרים", enabled = project.clips.isNotEmpty()) { vm.selectClipAtPlayhead(); vm.openPanel("filters") },
            Tool(Icons.Filled.Tune, "התאמה", enabled = project.clips.isNotEmpty()) { vm.selectClipAtPlayhead(); vm.openPanel("adjust") },
            Tool(Icons.Filled.AspectRatio, "קנבס") { vm.openPanel("canvas") },
            Tool(Icons.Filled.AutoAwesome, "חכם ✨") { vm.openPanel("smart") },
            Tool(Icons.Filled.Forum, "Claude", active = true) { vm.openPanel("claude") },
        )
    }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp).glass(RoundedCornerShape(26.dp)).height(84.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (selection != null) {
            Box(Modifier.padding(start = 8.dp).size(38.dp).clip(CircleShape).background(C.Surface3).clickable { vm.deselect() }, contentAlignment = Alignment.Center) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, "סגור", modifier = Modifier.size(18.dp))
            }
        }
        LazyRow(Modifier.weight(1f), contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 6.dp)) {
            items(tools, key = { it.label }) { t -> ToolButton(t.icon, t.label, t.onClick, enabled = t.enabled, active = t.active) }
        }
    }
}

@Composable
private fun PanelHost(vm: EditorViewModel, name: String, project: Project, selection: Selection?, a: EditorActions) {
    val close = { vm.openPanel(null); vm.endMerge() }
    val clip = selection?.takeIf { it.kind == SelKind.CLIP }?.let { s -> project.clips.firstOrNull { it.id == s.id } }
    val text = selection?.takeIf { it.kind == SelKind.TEXT }?.let { s -> project.texts.firstOrNull { it.id == s.id } }
    val overlay = selection?.takeIf { it.kind == SelKind.OVERLAY }?.let { s -> project.overlays.firstOrNull { it.id == s.id } }
    val audio = selection?.takeIf { it.kind == SelKind.AUDIO }?.let { s -> project.audios.firstOrNull { it.id == s.id } }
    when (name) {
        "speed" -> clip?.let { SpeedPanel(vm, it, close) } ?: Gone(close)
        "volume" -> clip?.let { VolumePanel(vm, it, close) } ?: Gone(close)
        "fades" -> clip?.let { FadesPanel(vm, it, close) } ?: Gone(close)
        "crop" -> clip?.let { CropPanel(vm, it, close) } ?: Gone(close)
        "kenburns" -> clip?.let { KenBurnsPanel(vm, it, close) } ?: Gone(close)
        "filters" -> clip?.let { FiltersPanel(vm, it, close) } ?: Gone(close)
        "adjust" -> clip?.let { AdjustPanel(vm, it, close) } ?: Gone(close)
        "transition" -> clip?.let { TransitionPanel(vm, project, it, close) } ?: Gone(close)
        "text", "text_style", "text_anim", "text_timing" -> text?.let { TextPanel(vm, project, it, name, close) } ?: Gone(close)
        "overlay" -> overlay?.let { OverlayPanel(vm, it, close) } ?: Gone(close)
        "audio_item" -> audio?.let { AudioItemPanel(vm, project, it, close) } ?: Gone(close)
        "audio" -> AudioPanel(vm, project, a, close)
        "stickers" -> StickersPanel(vm, close)
        "captions" -> CaptionsPanel(vm, project, close)
        "canvas" -> CanvasPanel(vm, project, close)
        "smart" -> SmartPanel(vm, project, a, close)
        "claude" -> ClaudePanel(vm, a, close)
        else -> Gone(close)
    }
}

@Composable
private fun Gone(close: () -> Unit) {
    LaunchedEffect(Unit) { close() }
}
