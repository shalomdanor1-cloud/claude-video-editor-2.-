@file:OptIn(ExperimentalMaterial3Api::class)
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.claude.videoeditor.ui

import android.graphics.Bitmap
import android.net.Uri
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.claude.videoeditor.EditorViewModel
import com.claude.videoeditor.engine.Analyzer
import com.claude.videoeditor.engine.VideoEffects
import com.claude.videoeditor.model.Clip
import com.claude.videoeditor.model.Project
import com.claude.videoeditor.model.formatMs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Shared playback state for panels. */
class PlaybackState {
    var index by mutableIntStateOf(0)
    var localMs by mutableLongStateOf(0L)   // media time inside current clip (relative to trim start)
    var playing by mutableStateOf(false)
    var seekGlobal: (Long) -> Unit = {}
    var seekClip: (Int) -> Unit = {}
    fun globalMs(p: Project): Long {
        val c = p.clips.getOrNull(index) ?: return 0
        return p.offsetOf(index) + (localMs / c.speed).toLong()
    }
}

@Composable
fun EditorScreen(vm: EditorViewModel) {
    val context = LocalContext.current
    val project by vm.project.collectAsStateWithLifecycle()
    val selected by vm.selected.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val busyProgress by vm.busyProgress.collectAsStateWithLifecycle()
    val toast by vm.toast.collectAsStateWithLifecycle()
    val canUndo by vm.canUndo.collectAsStateWithLifecycle()
    val canRedo by vm.canRedo.collectAsStateWithLifecycle()
    val exportState by vm.export.collectAsStateWithLifecycle()

    var showSettings by remember { mutableStateOf(false) }
    var tab by rememberSaveable { mutableIntStateOf(0) }

    LaunchedEffect(toast) {
        toast?.let { Toast.makeText(context, it, Toast.LENGTH_SHORT).show(); vm.toast.value = null }
    }

    val pickVideos = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        vm.addVideos(uris)
    }

    // ---------------------------------------------------------- players
    val player = remember { ExoPlayer.Builder(context).build().apply { repeatMode = Player.REPEAT_MODE_OFF } }
    val musicPlayer = remember { ExoPlayer.Builder(context).build().apply { repeatMode = Player.REPEAT_MODE_ONE } }
    val pb = remember { PlaybackState() }
    var lastEffectsKey by remember { mutableStateOf("") }

    val currentProject by rememberUpdatedState(project)

    fun applyClip(i: Int) {
        val c = currentProject.clips.getOrNull(i) ?: return
        player.setPlaybackSpeed(c.speed)
        player.volume = c.volume.coerceIn(0f, 1f)
        val key = "${c.filter}|${c.brightness}|${c.contrast}|${c.saturation}"
        if (key != lastEffectsKey) {
            lastEffectsKey = key
            try { player.setVideoEffects(VideoEffects.colorEffects(c)) } catch (_: Exception) {}
        }
    }

    DisposableEffect(Unit) {
        onDispose { player.release(); musicPlayer.release() }
    }

    LaunchedEffect(project.clips) {
        val clips = project.clips
        if (clips.isEmpty()) { player.clearMediaItems(); return@LaunchedEffect }
        val idx = player.currentMediaItemIndex.coerceIn(0, clips.size - 1)
        val pos = player.currentPosition.coerceIn(0, (clips[idx].trimmedMs - 50).coerceAtLeast(0))
        val items = clips.map { c ->
            MediaItem.Builder().setUri(Uri.parse(c.uri)).setMediaId(c.id)
                .setClippingConfiguration(
                    MediaItem.ClippingConfiguration.Builder().setStartPositionMs(c.startMs).setEndPositionMs(c.endMs).build()
                ).build()
        }
        player.setMediaItems(items, idx, pos)
        player.prepare()
        applyClip(idx)
    }

    LaunchedEffect(project.music) {
        val m = project.music
        if (m == null) musicPlayer.clearMediaItems()
        else { musicPlayer.setMediaItem(MediaItem.fromUri(Uri.parse(m.uri))); musicPlayer.prepare() }
        musicPlayer.volume = m?.volume ?: 0f
    }

    DisposableEffect(player) {
        val l = object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) { applyClip(player.currentMediaItemIndex) }
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (isPlaying && currentProject.music != null) {
                    val dur = musicPlayer.duration
                    val g = pb.globalMs(currentProject)
                    if (dur > 0) musicPlayer.seekTo(g % dur)
                    musicPlayer.play()
                } else musicPlayer.pause()
            }
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_ENDED) { player.pause(); player.seekTo(0, 0) }
            }
        }
        player.addListener(l)
        onDispose { player.removeListener(l) }
    }

    pb.seekGlobal = { g ->
        var acc = 0L
        var done = false
        for ((i, c) in project.clips.withIndex()) {
            if (g < acc + c.durationMs || i == project.clips.lastIndex) {
                player.seekTo(i, ((g - acc).coerceAtLeast(0) * c.speed).toLong().coerceAtMost((c.trimmedMs - 10).coerceAtLeast(0)))
                done = true
                break
            }
            acc += c.durationMs
        }
        if (!done) player.seekTo(0, 0)
    }
    pb.seekClip = { i -> if (i in project.clips.indices) player.seekTo(i, 0) }

    LaunchedEffect(Unit) {
        while (true) {
            pb.index = player.currentMediaItemIndex
            pb.localMs = player.currentPosition
            pb.playing = player.isPlaying
            delay(50)
        }
    }

    // ---------------------------------------------------------- layout
    Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().systemBarsPadding().imePadding()) {
            // top bar
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.AutoAwesome, null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(6.dp))
                Text("Claude Studio", fontWeight = FontWeight.Bold, fontSize = 18.sp, modifier = Modifier.weight(1f))
                IconButton(onClick = vm::undo, enabled = canUndo) { Icon(Icons.AutoMirrored.Filled.Undo, "בטל") }
                IconButton(onClick = vm::redo, enabled = canRedo) { Icon(Icons.AutoMirrored.Filled.Redo, "בצע שוב") }
                IconButton(onClick = { showSettings = true }) { Icon(Icons.Filled.Settings, "הגדרות") }
                Button(onClick = { player.pause(); vm.startExport() }, enabled = project.clips.isNotEmpty()) {
                    Icon(Icons.Filled.FileDownload, null, Modifier.size(18.dp)); Spacer(Modifier.width(4.dp)); Text("ייצוא")
                }
            }

            if (busy != null) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                    Text(busy ?: "", fontSize = 13.sp, color = MaterialTheme.colorScheme.primary)
                    if (busyProgress > 0f) LinearProgressIndicator(progress = { busyProgress }, modifier = Modifier.fillMaxWidth())
                    else LinearProgressIndicator(Modifier.fillMaxWidth())
                }
            }

            if (project.clips.isEmpty()) {
                EmptyState(onPick = { pickVideos.launch(arrayOf("video/*")) }, onRestore = if (canUndo) vm::undo else null)
            } else {
            Preview(project, player, pb)
            Transport(project, player, pb)
            Timeline(project, selected, pb,
                onSelect = { vm.selected.value = it; pb.seekClip(it) },
                onAdd = { pickVideos.launch(arrayOf("video/*")) })

            val tabs = listOf("עריכה", "✨ חכם", "Claude", "פילטרים", "טקסט", "שמע", "פורמט")
            ScrollableTabRow(selectedTabIndex = tab, edgePadding = 8.dp, containerColor = MaterialTheme.colorScheme.background) {
                tabs.forEachIndexed { i, t -> Tab(selected = tab == i, onClick = { tab = i }, text = { Text(t) }) }
            }
            Box(Modifier.fillMaxWidth().weight(1f)) {
                when (tab) {
                    0 -> EditPanel(vm, project, selected, pb)
                    1 -> SmartPanel(vm, project)
                    2 -> ClaudePanel(vm, onOpenSettings = { showSettings = true })
                    3 -> FilterPanel(vm, project, selected)
                    4 -> TextPanel(vm, project, pb)
                    5 -> AudioPanel(vm, project)
                    6 -> FormatPanel(vm, project)
                }
            }
            }
        }
    }

    if (showSettings) SettingsDialog(vm) { showSettings = false }
    if (exportState.running || exportState.resultUri != null || exportState.error != null) ExportDialog(vm, exportState)
}

@Composable
private fun EmptyState(onPick: () -> Unit, onRestore: (() -> Unit)?) {
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(Icons.Filled.Movie, null, Modifier.size(72.dp), tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(16.dp))
        Text("עורך וידאו חכם עם Claude", fontSize = 22.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        Text(
            "בחר סרטונים כדי להתחיל. חיתוך, פילטרים, טקסטים, מוזיקה, הסרת שקטים אוטומטית, זיהוי סצנות, תקציר אוטומטי – ו-Claude שעורך בשבילך.",
            textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(24.dp))
        Button(onClick = onPick) { Icon(Icons.Filled.Add, null); Spacer(Modifier.width(6.dp)); Text("בחר סרטונים") }
        if (onRestore != null) {
            Spacer(Modifier.height(8.dp))
            androidx.compose.material3.TextButton(onClick = onRestore) { Text("שחזר פרויקט קודם") }
        }
    }
}

@Composable
private fun Preview(project: Project, player: ExoPlayer, pb: PlaybackState) {
    val (ow, oh) = project.outputSize()
    val ratio = ow.toFloat() / oh
    Box(Modifier.fillMaxWidth().height(250.dp).background(Color.Black), contentAlignment = Alignment.Center) {
        BoxWithConstraints(Modifier.fillMaxHeight().aspectRatio(ratio, matchHeightConstraintsFirst = true).clip(RoundedCornerShape(4.dp))) {
            AndroidView(
                factory = { ctx ->
                    PlayerView(ctx).apply {
                        useController = false
                        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                        this.player = player
                        setShutterBackgroundColor(android.graphics.Color.BLACK)
                    }
                },
                update = {
                    it.resizeMode = if (project.fill) AspectRatioFrameLayout.RESIZE_MODE_ZOOM else AspectRatioFrameLayout.RESIZE_MODE_FIT
                },
                modifier = Modifier.fillMaxSize()
            )
            val g = pb.globalMs(project)
            val boxH = maxHeight
            val density = LocalDensity.current
            project.texts.filter { g in it.startMs until it.endMs }.forEach { t ->
                val fontSp = with(density) { (boxH * t.size).toSp() }
                Box(Modifier.fillMaxSize(), contentAlignment = BiasAlignment(t.x, -t.y)) {
                    Text(
                        " ${t.text} ", color = Color(t.color), fontSize = fontSp, fontWeight = FontWeight.Bold,
                        modifier = if (t.background) Modifier.background(Color(0x96000000)) else Modifier
                    )
                }
            }
            if (project.fadeInOut) {
                val total = project.totalMs
                val k = minOf(1f, g / 600f, (total - g) / 600f).coerceIn(0f, 1f)
                if (k < 1f) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 1f - k)))
            }
        }
    }
}

@Composable
private fun Transport(project: Project, player: ExoPlayer, pb: PlaybackState) {
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { if (player.isPlaying) player.pause() else player.play() }) {
                Icon(if (pb.playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, "נגן")
            }
            val total = project.totalMs.coerceAtLeast(1)
            val g = pb.globalMs(project)
            Slider(
                value = (g.toFloat() / total).coerceIn(0f, 1f),
                onValueChange = { pb.seekGlobal((it * total).toLong()) },
                modifier = Modifier.weight(1f)
            )
            Text("${formatMs(g)} / ${formatMs(total)}", fontSize = 12.sp, modifier = Modifier.padding(start = 6.dp))
        }
    }
}

@Composable
private fun Thumb(clip: Clip, modifier: Modifier) {
    val context = LocalContext.current
    val bmp by produceState<Bitmap?>(null, clip.uri, clip.startMs) {
        value = withContext(Dispatchers.IO) { Analyzer.frame(context, Uri.parse(clip.uri), clip.startMs + 200, 200) }
    }
    Box(modifier.background(Color(0xFF2A2830))) {
        bmp?.let { Image(it.asImageBitmap(), null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
    }
}

@Composable
private fun Timeline(project: Project, selected: Int, pb: PlaybackState, onSelect: (Int) -> Unit, onAdd: () -> Unit) {
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
            LazyRow(
                Modifier.fillMaxWidth().height(70.dp),
                horizontalArrangement = Arrangement.spacedBy(3.dp),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp)
            ) {
                itemsIndexed(project.clips, key = { _, c -> c.id }) { i, c ->
                    val w = (c.durationMs / 1000f * 22f).coerceIn(56f, 240f).dp
                    val isSel = i == selected
                    Box(
                        Modifier.width(w).fillMaxHeight().clip(RoundedCornerShape(6.dp))
                            .border(if (isSel) 2.dp else 0.dp, if (isSel) MaterialTheme.colorScheme.primary else Color.Transparent, RoundedCornerShape(6.dp))
                            .clickable { onSelect(i) }
                    ) {
                        Thumb(c, Modifier.fillMaxSize())
                        Text(
                            formatMs(c.durationMs) + if (c.speed != 1f) " ${c.speed}x" else "",
                            fontSize = 10.sp, color = Color.White,
                            modifier = Modifier.align(Alignment.BottomStart).background(Color(0x99000000)).padding(horizontal = 3.dp)
                        )
                        if (c.filter != "none") Text("🎨", fontSize = 10.sp, modifier = Modifier.align(Alignment.TopEnd).padding(2.dp))
                        if (i == pb.index && c.trimmedMs > 0) {
                            val f = (pb.localMs.toFloat() / c.trimmedMs).coerceIn(0f, 1f)
                            Box(Modifier.fillMaxHeight().width(2.dp).align(BiasAlignment(f * 2 - 1, 0f)).background(Color.White))
                        }
                    }
                }
                item {
                    Box(
                        Modifier.size(56.dp, 70.dp).clip(RoundedCornerShape(6.dp)).background(MaterialTheme.colorScheme.surfaceVariant).clickable { onAdd() },
                        contentAlignment = Alignment.Center
                    ) { Icon(Icons.Filled.Add, "הוסף") }
                }
            }
            if (project.texts.isNotEmpty() || project.music != null) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                    project.music?.let {
                        Icon(Icons.Filled.MusicNote, null, Modifier.size(14.dp), tint = MaterialTheme.colorScheme.secondary)
                        Text(it.name, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.width(110.dp))
                    }
                    if (project.texts.isNotEmpty()) Text("  T × ${project.texts.size}", fontSize = 11.sp, color = MaterialTheme.colorScheme.secondary)
                }
            }
        }
    }
}
