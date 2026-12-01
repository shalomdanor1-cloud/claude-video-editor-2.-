package com.claude.videoeditor

import android.app.Application
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.claude.videoeditor.ai.AgentTools
import com.claude.videoeditor.ai.ChatMsg
import com.claude.videoeditor.ai.ClaudeClient
import com.claude.videoeditor.ai.Cmd
import com.claude.videoeditor.ai.LocalCommands
import com.claude.videoeditor.ai.ProjectOps
import com.claude.videoeditor.data.ProjectMeta
import com.claude.videoeditor.data.ProjectStore
import com.claude.videoeditor.engine.Analyzer
import com.claude.videoeditor.engine.BeatDetector
import com.claude.videoeditor.engine.Captioner
import com.claude.videoeditor.engine.Exporter
import com.claude.videoeditor.engine.VoiceRecorder
import com.claude.videoeditor.media.Thumbs
import com.claude.videoeditor.model.AudioItem
import com.claude.videoeditor.model.Clip
import com.claude.videoeditor.model.FILTERS
import com.claude.videoeditor.model.Overlay
import com.claude.videoeditor.model.Project
import com.claude.videoeditor.model.TRANSITIONS
import com.claude.videoeditor.model.TextItem
import com.claude.videoeditor.model.newId
import com.claude.videoeditor.player.PreviewPlayer
import com.claude.videoeditor.voice.VoiceController
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class ExportState(val running: Boolean = false, val progress: Int = 0, val resultUri: Uri? = null, val error: String? = null)

enum class SelKind { CLIP, TEXT, OVERLAY, AUDIO }
data class Selection(val kind: SelKind, val id: String)

internal class ToolResult(val content: Any, val isError: Boolean = false)

class EditorViewModel(app: Application) : AndroidViewModel(app) {

    private val ctx: Context get() = getApplication()
    private val prefs = app.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val store = ProjectStore(app)
    private val exporter = Exporter(app)

    val player = PreviewPlayer(app)
    val voice = VoiceController(app)

    // ------------------------------------------------------------- state
    val projects = MutableStateFlow<List<ProjectMeta>>(emptyList())
    val openId = MutableStateFlow<String?>(null)

    private val _project = MutableStateFlow(Project())
    val project: StateFlow<Project> = _project.asStateFlow()

    private val undoStack = ArrayDeque<Project>()
    private val redoStack = ArrayDeque<Project>()
    private var lastMergeKey: String? = null
    val canUndo = MutableStateFlow(false)
    val canRedo = MutableStateFlow(false)

    val selection = MutableStateFlow<Selection?>(null)
    val panel = MutableStateFlow<String?>(null)
    val fullscreen = MutableStateFlow(false)
    val busy = MutableStateFlow<String?>(null)
    val busyProgress = MutableStateFlow(0f)
    val toast = MutableStateFlow<String?>(null)

    val chat = MutableStateFlow(listOf<ChatMsg>())
    val aiBusy = MutableStateFlow(false)
    val export = MutableStateFlow(ExportState())

    val apiKey = MutableStateFlow(prefs.getString("api_key", "") ?: "")
    val model = MutableStateFlow(prefs.getString("model", DEFAULT_MODEL) ?: DEFAULT_MODEL)
    val ttsEnabled = MutableStateFlow(prefs.getBoolean("tts", true))
    val speechRate = MutableStateFlow(prefs.getFloat("speech_rate", 1.0f))
    val conversation = MutableStateFlow(false)
    val captionLang = MutableStateFlow(prefs.getString("caption_lang", "he-IL") ?: "he-IL")

    val recording = MutableStateFlow(false)
    val recordLevel = MutableStateFlow(0f)
    val recordElapsed = MutableStateFlow(0L)
    private var recorder: VoiceRecorder? = null
    private var recordStartMs = 0L

    private var saveJob: Job? = null
    private var agentJob: Job? = null
    private var agentMergeKey: String? = null
    private var lastThumbKey: String? = null
    private val convo = mutableListOf<Pair<String, String>>()
    private var listenRetries = 0

    companion object {
        const val DEFAULT_MODEL = "claude-sonnet-5-5"
        const val MAX_AGENT_STEPS = 8
        const val IMAGE_SOURCE_MS = 600_000L
        const val IMAGE_DEFAULT_MS = 3_000L
    }

    init {
        viewModelScope.launch(Dispatchers.IO) {
            store.migrate()
            projects.value = store.list()
        }
        viewModelScope.launch {
            while (isActive) {
                player.tick()
                delay(33)
            }
        }
        voice.speechRate = speechRate.value
        voice.onResult = { text ->
            listenRetries = 0
            submit(text, viaVoice = true)
        }
        voice.onError = { msg, noSpeech ->
            if (conversation.value && noSpeech && listenRetries < 2) {
                listenRetries++
                viewModelScope.launch { delay(250); if (conversation.value) voice.startListening() }
            } else {
                listenRetries = 0
                if (conversation.value && noSpeech) {
                    conversation.value = false
                    addChat("info", "מצב שיחה הופסק – לא שמעתי כלום. לחץ שוב כדי להמשיך.")
                } else if (!noSpeech) {
                    conversation.value = false
                    addChat("error", msg)
                } else toast.value = msg
            }
        }
        voice.onSpeakDone = {
            if (conversation.value && !aiBusy.value) {
                viewModelScope.launch { delay(350); if (conversation.value && !voice.speaking && !voice.listening) voice.startListening() }
            }
        }
    }

    override fun onCleared() {
        flushSave()
        player.release()
        voice.release()
        try { recorder?.stop() } catch (_: Exception) {}
        super.onCleared()
    }

    // ------------------------------------------------------------- projects

    fun refreshProjects() {
        viewModelScope.launch(Dispatchers.IO) { projects.value = store.list() }
    }

    fun openProject(id: String) {
        viewModelScope.launch {
            val p = withContext(Dispatchers.IO) { store.load(id) } ?: run { toast.value = "לא ניתן לפתוח את הפרויקט"; return@launch }
            enter(p)
        }
    }

    private fun enter(p: Project) {
        undoStack.clear(); redoStack.clear(); lastMergeKey = null
        canUndo.value = false; canRedo.value = false
        selection.value = null; panel.value = null; fullscreen.value = false
        chat.value = emptyList(); convo.clear()
        lastThumbKey = null
        _project.value = p
        player.setProject(p)
        player.seekTo(0)
        openId.value = p.id
    }

    fun createProject(uris: List<Uri> = emptyList()) {
        val name = "פרויקט " + SimpleDateFormat("d.M HH:mm", Locale.getDefault()).format(Date())
        val p = Project(name = name)
        viewModelScope.launch {
            withContext(Dispatchers.IO) { store.save(p) }
            enter(p)
            if (uris.isNotEmpty()) addMedia(uris)
        }
    }

    fun closeProject() {
        player.pause()
        if (recording.value) stopRecording()
        stopConversation()
        agentJob?.cancel()
        val p = _project.value
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                store.save(p.copy(updatedAt = System.currentTimeMillis()))
                saveThumbIfNeeded(p)
                projects.value = store.list()
            }
            openId.value = null
            _project.value = Project()
            player.setProject(Project())
        }
    }

    fun renameProject(id: String, name: String) {
        val n = name.trim().ifBlank { return }
        if (openId.value == id) { commit(_project.value.copy(name = n)); return }
        viewModelScope.launch(Dispatchers.IO) {
            store.load(id)?.let { store.save(it.copy(name = n)) }
            projects.value = store.list()
        }
    }

    fun duplicateProject(id: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val meta = projects.value.firstOrNull { it.id == id }
            store.duplicate(id, (meta?.name ?: "פרויקט") + " (עותק)")
            projects.value = store.list()
        }
    }

    fun deleteProject(id: String) {
        viewModelScope.launch(Dispatchers.IO) {
            store.delete(id)
            projects.value = store.list()
        }
    }

    private fun scheduleSave(p: Project) {
        saveJob?.cancel()
        saveJob = viewModelScope.launch(Dispatchers.IO) {
            delay(500)
            try { store.save(p.copy(updatedAt = System.currentTimeMillis())) } catch (_: Exception) {}
            saveThumbIfNeeded(p)
        }
    }

    private fun flushSave() {
        val p = _project.value
        if (openId.value == null) return
        try { store.save(p.copy(updatedAt = System.currentTimeMillis())) } catch (_: Exception) {}
    }

    private fun saveThumbIfNeeded(p: Project) {
        val c = p.clips.firstOrNull() ?: return
        val key = "${p.id}|${c.uri}|${c.startMs}"
        if (key == lastThumbKey && store.thumbFile(p.id).exists()) return
        val bmp = Thumbs.frameBlocking(ctx, c.uri, c.type, c.startMs + 300, 360) ?: return
        store.saveThumb(p.id, bmp)
        lastThumbKey = key
    }

    // ------------------------------------------------------------- undo / commit

    /**
     * Applies a new project state. Consecutive commits with the same non-null [mergeKey] collapse into
     * one undo step (live slider drags, a whole Claude run).
     */
    fun commit(newProject: Project, mergeKey: String? = null) {
        val old = _project.value
        if (old == newProject) return
        if (mergeKey == null || mergeKey != lastMergeKey) {
            undoStack.addLast(old)
            if (undoStack.size > 120) undoStack.removeFirst()
        }
        lastMergeKey = mergeKey
        redoStack.clear()
        apply(newProject)
    }

    /** Ends a merge group (call when a slider drag finishes). */
    fun endMerge() { lastMergeKey = null }

    private fun apply(p: Project) {
        _project.value = p
        player.setProject(p)
        canUndo.value = undoStack.isNotEmpty(); canRedo.value = redoStack.isNotEmpty()
        selection.value?.let { s ->
            val exists = when (s.kind) {
                SelKind.CLIP -> p.clips.any { it.id == s.id }
                SelKind.TEXT -> p.texts.any { it.id == s.id }
                SelKind.OVERLAY -> p.overlays.any { it.id == s.id }
                SelKind.AUDIO -> p.audios.any { it.id == s.id }
            }
            if (!exists) { selection.value = null; panel.value = null }
        }
        scheduleSave(p)
    }

    fun undo(): Boolean {
        val prev = undoStack.removeLastOrNull() ?: return false
        redoStack.addLast(_project.value)
        lastMergeKey = null
        apply(prev)
        return true
    }

    fun redo(): Boolean {
        val next = redoStack.removeLastOrNull() ?: return false
        undoStack.addLast(_project.value)
        lastMergeKey = null
        apply(next)
        return true
    }

    fun updateProject(mergeKey: String? = null, f: (Project) -> Project) = commit(f(_project.value), mergeKey)

    // ------------------------------------------------------------- settings

    fun saveSettings(key: String, m: String, tts: Boolean, rate: Float) {
        apiKey.value = key.trim(); model.value = m.trim().ifBlank { DEFAULT_MODEL }
        ttsEnabled.value = tts; speechRate.value = rate
        voice.speechRate = rate
        prefs.edit().putString("api_key", apiKey.value).putString("model", model.value)
            .putBoolean("tts", tts).putFloat("speech_rate", rate).apply()
        if (!tts) voice.stopSpeaking()
    }

    fun setTts(on: Boolean) = saveSettings(apiKey.value, model.value, on, speechRate.value)

    fun setCaptionLang(l: String) {
        captionLang.value = l
        prefs.edit().putString("caption_lang", l).apply()
    }

    // ------------------------------------------------------------- selection helpers

    fun select(kind: SelKind, id: String) {
        selection.value = Selection(kind, id)
        if (panel.value != null && !panelFits(panel.value!!, kind)) panel.value = null
    }

    fun deselect() { selection.value = null; panel.value = null }

    private fun panelFits(panel: String, kind: SelKind) = when (kind) {
        SelKind.CLIP -> panel in setOf("speed", "volume", "fades", "crop", "kenburns", "filters", "adjust", "transition", "claude")
        SelKind.TEXT -> panel.startsWith("text") || panel == "claude"
        SelKind.OVERLAY -> panel == "overlay" || panel == "claude"
        SelKind.AUDIO -> panel == "audio_item" || panel == "claude"
    }

    fun openPanel(name: String?) { panel.value = name }

    val selectedClip: Clip? get() = selection.value?.takeIf { it.kind == SelKind.CLIP }?.let { s -> _project.value.clips.firstOrNull { it.id == s.id } }

    /** Selected clip index, or the clip under the playhead. */
    fun targetClipIndex(): Int {
        val p = _project.value
        selectedClip?.let { c -> return p.clips.indexOfFirst { it.id == c.id } }
        return ProjectOps.clipIndexAt(p, player.timeMs)
    }

    /** Selects the clip under the playhead (if nothing is selected) and returns it. */
    fun selectClipAtPlayhead(): Clip? {
        val i = targetClipIndex()
        val c = _project.value.clips.getOrNull(i) ?: return null
        selection.value = Selection(SelKind.CLIP, c.id)
        return c
    }

    // ------------------------------------------------------------- media

    private fun displayName(uri: Uri): String = try {
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: uri.lastPathSegment ?: "media"
    } catch (e: Exception) { "media" }

    private fun persist(uri: Uri) {
        try { ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) {}
    }

    private fun isImage(uri: Uri): Boolean {
        val t = try { ctx.contentResolver.getType(uri) } catch (e: Exception) { null }
        if (t != null) return t.startsWith("image/")
        val s = uri.toString().lowercase()
        return listOf(".jpg", ".jpeg", ".png", ".webp", ".heic", ".gif", ".bmp").any { s.endsWith(it) }
    }

    private fun probeClip(uri: Uri): Clip? {
        persist(uri)
        return if (isImage(uri)) {
            val (w, h) = Thumbs.imageSize(ctx, uri.toString()) ?: return null
            Clip(uri = uri.toString(), name = displayName(uri), sourceDurationMs = IMAGE_SOURCE_MS, startMs = 0, endMs = IMAGE_DEFAULT_MS,
                width = w, height = h, hasAudio = false, type = "image", kenBurns = "zoom_in")
        } else {
            val pr = Analyzer.probe(ctx, uri) ?: return null
            Clip(uri = uri.toString(), name = displayName(uri), sourceDurationMs = pr.durationMs, width = pr.width, height = pr.height, hasAudio = pr.hasAudio)
        }
    }

    /** Adds videos/photos at the clip boundary nearest the playhead. */
    fun addMedia(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            busy.value = "טוען מדיה…"
            val clips = withContext(Dispatchers.IO) { uris.mapNotNull { probeClip(it) } }
            busy.value = null
            if (clips.size < uris.size) toast.value = "חלק מהקבצים לא נטענו"
            if (clips.isEmpty()) return@launch
            val p = _project.value
            val at = if (p.clips.isEmpty()) 0 else {
                val i = ProjectOps.clipIndexAt(p, player.timeMs)
                val c = p.clips[i]
                if (player.timeMs - p.offsetOf(i) < c.durationMs / 2) i else i + 1
            }
            val np = p.copy(clips = p.clips.toMutableList().also { it.addAll(at, clips) })
            commit(np)
            player.seekTo(np.offsetOf(at))
        }
    }

    fun replaceClip(id: String, uri: Uri) {
        viewModelScope.launch {
            val n = withContext(Dispatchers.IO) { probeClip(uri) } ?: run { toast.value = "לא ניתן לטעון את הקובץ"; return@launch }
            val p = _project.value
            val old = p.clips.firstOrNull { it.id == id } ?: return@launch
            val len = old.trimmedMs
            val replaced = if (n.type == "image") n.copy(id = old.id, endMs = len.coerceAtLeast(500))
            else n.copy(id = old.id, startMs = 0, endMs = len.coerceAtMost(n.sourceDurationMs))
            commit(ProjectOps.updateClip(p, id) {
                replaced.copy(speed = old.speed, volume = old.volume, filter = old.filter, filterStrength = old.filterStrength,
                    brightness = old.brightness, contrast = old.contrast, saturation = old.saturation, warmth = old.warmth,
                    vignette = old.vignette, transitionIn = old.transitionIn, transitionMs = old.transitionMs)
            })
            toast.value = "הקליפ הוחלף"
        }
    }

    fun addMusic(uri: Uri, kind: String = "music") {
        viewModelScope.launch {
            persist(uri)
            val pr = withContext(Dispatchers.IO) { Analyzer.probe(ctx, uri) }
            val a = AudioItem(kind = kind, uri = uri.toString(), name = displayName(uri), startMs = player.timeMs.coerceAtMost((_project.value.totalMs - 500).coerceAtLeast(0)),
                sourceDurationMs = pr?.durationMs ?: 0, volume = if (kind == "music") 0.6f else 1f)
            commit(_project.value.copy(audios = _project.value.audios + a))
            selection.value = Selection(SelKind.AUDIO, a.id)
            toast.value = "נוסף: ${a.name}"
        }
    }

    fun addOverlayMedia(uri: Uri) {
        viewModelScope.launch {
            persist(uri)
            val img = isImage(uri)
            val (w, h, dur) = withContext(Dispatchers.IO) {
                if (img) { val s = Thumbs.imageSize(ctx, uri.toString()); Triple(s?.first ?: 0, s?.second ?: 0, 0L) }
                else { val pr = Analyzer.probe(ctx, uri); Triple(pr?.width ?: 0, pr?.height ?: 0, pr?.durationMs ?: 0L) }
            }
            val t = player.timeMs
            val len = if (img) 3000L else dur.coerceIn(500, 8000)
            val o = Overlay(kind = if (img) "image" else "video", uri = uri.toString(), name = displayName(uri), startMs = t,
                endMs = t + len, x = 0.45f, y = 0.45f, scale = 0.4f, width = w, height = h, volume = 0f)
            commit(_project.value.copy(overlays = _project.value.overlays + o))
            selection.value = Selection(SelKind.OVERLAY, o.id)
            panel.value = "overlay"
        }
    }

    fun addSticker(emoji: String) {
        val t = player.timeMs
        val o = Overlay(kind = "sticker", emoji = emoji, name = emoji, startMs = t, endMs = t + 3000, x = 0f, y = 0.2f, scale = 0.25f)
        commit(_project.value.copy(overlays = _project.value.overlays + o))
        selection.value = Selection(SelKind.OVERLAY, o.id)
    }

    fun addText(text: String = "טקסט חדש"): TextItem {
        val t = player.timeMs
        val item = TextItem(text = text, startMs = t, endMs = t + 3000, y = 0f, size = 0.08f, background = false, shadow = true, animation = "pop")
        commit(_project.value.copy(texts = _project.value.texts + item))
        selection.value = Selection(SelKind.TEXT, item.id)
        return item
    }

    // ------------------------------------------------------------- clip ops

    fun splitAtPlayhead(): Boolean {
        val p = _project.value
        val np = ProjectOps.splitAt(p, player.timeMs)
        if (np == null) { toast.value = "הסמן קרוב מדי לקצה הקליפ"; return false }
        commit(np)
        val i = ProjectOps.clipIndexAt(np, player.timeMs)
        np.clips.getOrNull(i)?.let { selection.value = Selection(SelKind.CLIP, it.id) }
        return true
    }

    fun deleteSelected(): String {
        val s = selection.value
        val p = _project.value
        return when (s?.kind) {
            SelKind.TEXT -> { commit(p.copy(texts = p.texts.filterNot { it.id == s.id })); "מחקתי את הטקסט." }
            SelKind.OVERLAY -> { commit(p.copy(overlays = p.overlays.filterNot { it.id == s.id })); "מחקתי את השכבה." }
            SelKind.AUDIO -> { commit(p.copy(audios = p.audios.filterNot { it.id == s.id })); "מחקתי את ערוץ השמע." }
            else -> {
                val i = targetClipIndex()
                if (i < 0) return "אין מה למחוק."
                commit(ProjectOps.deleteClip(p, i))
                selection.value = null
                "מחקתי את הקליפ."
            }
        }
    }

    fun duplicateSelected() {
        val s = selection.value
        val p = _project.value
        when (s?.kind) {
            SelKind.TEXT -> p.texts.firstOrNull { it.id == s.id }?.let { t ->
                val d = t.copy(id = newId(), startMs = t.endMs, endMs = t.endMs + (t.endMs - t.startMs))
                commit(p.copy(texts = p.texts + d)); selection.value = Selection(SelKind.TEXT, d.id)
            }
            SelKind.OVERLAY -> p.overlays.firstOrNull { it.id == s.id }?.let { o ->
                val d = o.copy(id = newId(), x = (o.x + 0.1f).coerceAtMost(1f), y = (o.y - 0.1f).coerceAtLeast(-1f))
                commit(p.copy(overlays = p.overlays + d)); selection.value = Selection(SelKind.OVERLAY, d.id)
            }
            SelKind.AUDIO -> p.audios.firstOrNull { it.id == s.id }?.let { a ->
                val d = a.copy(id = newId(), startMs = a.startMs + player.audioLength(a))
                commit(p.copy(audios = p.audios + d)); selection.value = Selection(SelKind.AUDIO, d.id)
            }
            else -> {
                val i = targetClipIndex()
                if (i < 0) return
                val np = ProjectOps.duplicateClip(p, i)
                commit(np)
                selection.value = Selection(SelKind.CLIP, np.clips[i + 1].id)
            }
        }
    }

    fun updateClip(id: String, mergeKey: String? = null, f: (Clip) -> Clip) = commit(ProjectOps.updateClip(_project.value, id, f), mergeKey)

    fun updateAllClips(f: (Clip) -> Clip) = commit(_project.value.copy(clips = _project.value.clips.map(f)))

    fun moveClip(from: Int, to: Int) {
        commit(ProjectOps.moveClip(_project.value, from, to))
    }

    fun updateText(t: TextItem, mergeKey: String? = null) = commit(ProjectOps.upsertText(_project.value, t), mergeKey)
    fun updateOverlay(o: Overlay, mergeKey: String? = null) = commit(ProjectOps.upsertOverlay(_project.value, o), mergeKey)
    fun updateAudio(a: AudioItem, mergeKey: String? = null) = commit(ProjectOps.upsertAudio(_project.value, a), mergeKey)

    fun deleteAllCaptions() {
        val p = _project.value
        commit(p.copy(texts = p.texts.filterNot { it.kind == "caption" }))
    }

    /** Inserts a 2 s still of the current frame at the playhead. */
    fun freezeFrame() {
        val p = _project.value
        val i = ProjectOps.clipIndexAt(p, player.timeMs)
        val c = p.clips.getOrNull(i) ?: return
        if (c.type == "image") { toast.value = "זו כבר תמונה"; return }
        val src = ProjectOps.sourceAt(p, i, player.timeMs)
        viewModelScope.launch {
            busy.value = "יוצר הקפאת פריים…"
            val file = withContext(Dispatchers.IO) {
                val bmp = Thumbs.frameBlocking(ctx, c.uri, c.type, src, 1920) ?: return@withContext null
                val dir = File(ctx.filesDir, "media").apply { mkdirs() }
                val f = File(dir, "freeze_${System.currentTimeMillis()}.jpg")
                f.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 92, it) }
                f to (bmp.width to bmp.height)
            }
            busy.value = null
            if (file == null) { toast.value = "לא הצלחתי לחלץ פריים"; return@launch }
            val (f, size) = file
            val still = Clip(uri = Uri.fromFile(f).toString(), name = "הקפאה", sourceDurationMs = IMAGE_SOURCE_MS, endMs = 2000,
                width = size.first, height = size.second, hasAudio = false, type = "image", filter = c.filter, filterStrength = c.filterStrength,
                brightness = c.brightness, contrast = c.contrast, saturation = c.saturation, warmth = c.warmth, vignette = c.vignette)
            val cur = _project.value
            val split = ProjectOps.splitAt(cur, player.timeMs)
            val base = split ?: cur
            val insertAt = if (split != null) ProjectOps.clipIndexAt(cur, player.timeMs) + 1 else ProjectOps.clipIndexAt(cur, player.timeMs) + 1
            commit(base.copy(clips = base.clips.toMutableList().also { it.add(insertAt.coerceIn(0, it.size), still) }))
            selection.value = Selection(SelKind.CLIP, still.id)
            toast.value = "נוספה הקפאת פריים של 2 שניות"
        }
    }

    // ------------------------------------------------------------- long-running tools

    private fun clipIdsFor(indices: List<Int>?): List<String> {
        val p = _project.value
        return if (indices == null || indices.isEmpty() || indices.contains(-1)) p.clips.map { it.id }
        else indices.mapNotNull { p.clips.getOrNull(it)?.id }
    }

    suspend fun removeSilenceRun(clipIds: List<String>, minSilenceMs: Long = 700, mergeKey: String? = null): String {
        val before = _project.value.totalMs
        var touched = 0
        for ((n, id) in clipIds.withIndex()) {
            val clip = _project.value.clips.firstOrNull { it.id == id } ?: continue
            if (!clip.hasAudio || clip.type == "image") continue
            busy.value = "מסיר שקטים (${n + 1}/${clipIds.size})…"
            val ranges = withContext(Dispatchers.IO) { Analyzer.removeSilenceRanges(ctx, clip, minSilenceMs) { busyProgress.value = it } }
            val np = ProjectOps.keepSourceRanges(_project.value, id, ranges)
            if (np != _project.value) { commit(np, mergeKey); touched++ }
        }
        val saved = before - _project.value.totalMs
        return if (saved > 200) "הסרתי ${"%.1f".format(saved / 1000f)} שניות של שקט מ-$touched קליפים. האורך עכשיו ${"%.1f".format(_project.value.totalMs / 1000f)} שניות."
        else "לא נמצאו שקטים משמעותיים להסרה."
    }

    suspend fun splitScenesRun(clipId: String, mergeKey: String? = null): String {
        val clip = _project.value.clips.firstOrNull { it.id == clipId } ?: return "קליפ לא נמצא"
        if (clip.type == "image") return "זו תמונה, אין סצנות"
        busy.value = "מזהה סצנות…"
        val cuts = withContext(Dispatchers.IO) { Analyzer.sceneCuts(ctx, clip) { busyProgress.value = it } }
        if (cuts.isEmpty()) return "לא נמצאו מעברי סצנה בקליפ."
        val bounds = listOf(clip.startMs) + cuts + listOf(clip.endMs)
        val pieces = bounds.zipWithNext().mapIndexed { i, (s, e) -> clip.copy(id = if (i == 0) clip.id else newId(), startMs = s, endMs = e, transitionIn = if (i == 0) clip.transitionIn else "none") }
        val cur = _project.value
        val ci = cur.clips.indexOfFirst { it.id == clipId }
        if (ci >= 0) commit(cur.copy(clips = cur.clips.toMutableList().also { it.removeAt(ci); it.addAll(ci, pieces) }), mergeKey)
        return "חילקתי ל-${pieces.size} סצנות."
    }

    suspend fun highlightsRun(targetMs: Long, mergeKey: String? = null): String {
        val p = _project.value
        val videos = p.clips.filter { it.type == "video" }
        if (videos.isEmpty()) return "אין קליפי וידאו לניתוח."
        busy.value = "בונה תקציר רגעים חזקים…"
        val picks = withContext(Dispatchers.IO) { Analyzer.highlights(ctx, videos, targetMs) { busyProgress.value = it } }
        if (picks.isEmpty()) return "לא הצלחתי לנתח את הסרטונים."
        val clips = picks.map { (ci, s, e) -> videos[ci].copy(id = newId(), startMs = s, endMs = e, transitionIn = "none") }
        commit(_project.value.copy(clips = clips, texts = _project.value.texts.filterNot { it.kind == "caption" }), mergeKey)
        return "נוצר תקציר של ${clips.size} קטעים, ${"%.1f".format(_project.value.totalMs / 1000f)} שניות."
    }

    suspend fun captionsRun(lang: String, clipIds: List<String>, mergeKey: String? = null): String {
        if (!Captioner.isAvailable(ctx)) return Captioner.unavailableReason(ctx) ?: CAPTIONS_UNAVAILABLE
        val created = mutableListOf<TextItem>()
        val processed = mutableListOf<Pair<Long, Long>>()
        var lastStatus = ""
        for ((n, id) in clipIds.withIndex()) {
            val p = _project.value
            val idx = p.clips.indexOfFirst { it.id == id }
            if (idx < 0) continue
            val clip = p.clips[idx]
            if (clip.type == "image" || !clip.hasAudio) continue
            busy.value = "מתמלל קליפ ${n + 1}/${clipIds.size}…"
            busyProgress.value = 0f
            val caps = try {
                Captioner.transcribe(ctx, clip, lang, onProgress = { busyProgress.value = it }, onStatus = { s -> lastStatus = s; busy.value = s })
            } catch (e: CancellationException) { throw e } catch (e: Exception) { lastStatus = e.message ?: ""; emptyList() }
            val cur = _project.value
            val ci = cur.clips.indexOfFirst { it.id == id }
            if (ci < 0) continue
            val o0 = cur.offsetOf(ci)
            processed += o0 to (o0 + cur.clips[ci].durationMs)
            for (c in caps) {
                val s = cur.sourceToOutput(ci, c.startMs.coerceIn(clip.startMs, clip.endMs)) ?: continue
                val e = cur.sourceToOutput(ci, c.endMs.coerceIn(clip.startMs, clip.endMs)) ?: continue
                if (e - s < 120 || c.text.isBlank()) continue
                created += TextItem(text = c.text.trim(), startMs = s, endMs = e, kind = "caption", x = 0f, y = -0.68f, size = 0.055f,
                    background = false, shadow = true)
            }
        }
        if (created.isEmpty()) {
            return "לא זוהה דיבור בקליפים." + (if (lastStatus.isNotBlank()) " ($lastStatus)" else "") +
                " ודא שיש דיבור ברור ושהשפה שנבחרה נכונה."
        }
        val cur = _project.value
        val keep = cur.texts.filterNot { t -> t.kind == "caption" && processed.any { (a, b) -> t.startMs < b && t.endMs > a } }
        commit(cur.copy(texts = keep + created), mergeKey)
        return "נוצרו ${created.size} כתוביות."
    }

    suspend fun beatSyncRun(audioId: String?, beatsPerCut: Int, mergeKey: String? = null): String {
        val p = _project.value
        val a = p.audios.firstOrNull { it.id == audioId } ?: p.audios.firstOrNull { it.kind == "music" } ?: p.audios.firstOrNull()
            ?: return "אין מוזיקה בפרויקט. הוסף שיר קודם."
        busy.value = "מזהה ביטים…"
        val beats = withContext(Dispatchers.IO) { try { BeatDetector.beats(ctx, a.uri) { busyProgress.value = it } } catch (e: Exception) { emptyList() } }
        if (beats.size < 2) return "לא הצלחתי לזהות ביטים בשיר (או שזיהוי הביטים עדיין לא זמין בגרסה הזו)."
        val len = player.audioLength(a)
        val out = beats.filter { it >= a.sourceStartMs && (a.loop || it <= a.sourceStartMs + len) }.map { a.startMs + it - a.sourceStartMs }
        val loopBeats = if (a.loop && beats.isNotEmpty()) {
            val period = len
            (1..20).flatMap { k -> out.map { it + k * period } }
        } else emptyList()
        val np = ProjectOps.beatSync(_project.value, out + loopBeats, beatsPerCut)
        commit(np, mergeKey)
        return "סנכרנתי ${np.clips.size} קליפים ל-${beats.size} ביטים של \"${a.name}\"."
    }

    private fun runLong(block: suspend () -> String, onDone: (String) -> Unit = { toast.value = it }) {
        if (busy.value != null) { toast.value = "פעולה אחרת עדיין רצה"; return }
        viewModelScope.launch {
            busy.value = "עובד…"
            val r = try { block() } catch (e: CancellationException) { throw e } catch (e: Exception) { "שגיאה: ${e.message}" }
            busy.value = null; busyProgress.value = 0f
            onDone(r)
        }
    }

    fun removeSilence(all: Boolean) = runLong({
        val ids = if (all) _project.value.clips.map { it.id } else listOfNotNull(_project.value.clips.getOrNull(targetClipIndex())?.id)
        removeSilenceRun(ids)
    })

    fun splitScenes() = runLong({ _project.value.clips.getOrNull(targetClipIndex())?.let { splitScenesRun(it.id) } ?: "בחר קליפ" })
    fun highlights(targetMs: Long) = runLong({ highlightsRun(targetMs) })
    fun generateCaptions(lang: String = captionLang.value) = runLong({ captionsRun(lang, _project.value.clips.map { it.id }) }) { r ->
        if (r == CAPTIONS_UNAVAILABLE) addChat("info", r)
        toast.value = r.take(120)
        lastCaptionMessage.value = r
    }
    val lastCaptionMessage = MutableStateFlow<String?>(null)

    fun beatSync(audioId: String?, beatsPerCut: Int) = runLong({ beatSyncRun(audioId, beatsPerCut) })

    fun pickMusicForBeatSync(uri: Uri, beatsPerCut: Int) {
        viewModelScope.launch {
            persist(uri)
            val pr = withContext(Dispatchers.IO) { Analyzer.probe(ctx, uri) }
            val a = AudioItem(kind = "music", uri = uri.toString(), name = displayName(uri), startMs = 0, sourceDurationMs = pr?.durationMs ?: 0, volume = 0.7f)
            commit(_project.value.copy(audios = _project.value.audios + a))
            beatSync(a.id, beatsPerCut)
        }
    }

    // ------------------------------------------------------------- voiceover recording

    fun startRecording() {
        if (recording.value) return
        val r = VoiceRecorder(ctx)
        val ok = try { r.start() } catch (e: Exception) { false }
        if (!ok) { toast.value = "ההקלטה לא זמינה (בדוק הרשאת מיקרופון)"; return }
        recorder = r
        recordStartMs = player.timeMs
        recording.value = true
        player.muted = true
        if (_project.value.clips.isNotEmpty()) player.play()
        val started = System.currentTimeMillis()
        viewModelScope.launch {
            while (recording.value) {
                recordLevel.value = try { r.level() } catch (e: Exception) { 0f }
                recordElapsed.value = System.currentTimeMillis() - started
                delay(50)
            }
            recordLevel.value = 0f
        }
    }

    fun stopRecording() {
        val r = recorder ?: return
        recorder = null
        recording.value = false
        player.pause()
        player.muted = false
        viewModelScope.launch {
            val f = withContext(Dispatchers.IO) { try { r.stop() } catch (e: Exception) { null } }
            if (f == null || !f.exists()) { toast.value = "ההקלטה נכשלה"; return@launch }
            val uri = Uri.fromFile(f)
            val dur = withContext(Dispatchers.IO) { Analyzer.probe(ctx, uri)?.durationMs } ?: recordElapsed.value
            val n = _project.value.audios.count { it.kind == "voiceover" } + 1
            val a = AudioItem(kind = "voiceover", uri = uri.toString(), name = "קריינות $n", startMs = recordStartMs, sourceDurationMs = dur, volume = 1f)
            commit(_project.value.copy(audios = _project.value.audios + a))
            selection.value = Selection(SelKind.AUDIO, a.id)
            toast.value = "הקריינות נוספה"
        }
    }

    // ------------------------------------------------------------- export

    fun startExport() {
        val p = _project.value
        if (p.clips.isEmpty()) { toast.value = "אין קליפים לייצוא"; return }
        if (export.value.running) return
        player.pause()
        flushSaveAsync()
        export.value = ExportState(running = true)
        try {
            exporter.export(p,
                onProgress = { export.value = export.value.copy(progress = it) },
                onDone = { uri, err -> export.value = ExportState(running = false, progress = 100, resultUri = uri, error = err) })
        } catch (e: Exception) {
            export.value = ExportState(error = e.message ?: e.toString())
        }
    }

    private fun flushSaveAsync() { val p = _project.value; viewModelScope.launch(Dispatchers.IO) { try { store.save(p) } catch (_: Exception) {} } }

    fun cancelExport() { exporter.cancel(); export.value = ExportState() }
    fun dismissExport() { export.value = ExportState() }

    // ------------------------------------------------------------- chat / voice

    private fun addChat(role: String, text: String) { chat.value = chat.value + ChatMsg(role, text) }

    fun clearChat() { chat.value = emptyList(); convo.clear() }

    fun startConversation() {
        conversation.value = true
        listenRetries = 0
        voice.warmUp()
        if (!aiBusy.value) voice.startListening()
    }

    fun stopConversation() {
        conversation.value = false
        voice.cancelListening()
        voice.stopSpeaking()
    }

    fun listenOnce() {
        if (voice.listening) { voice.stopListening(); return }
        voice.warmUp()
        voice.startListening()
    }

    private fun respond(text: String) {
        addChat("assistant", text)
        speakOrContinue(text)
    }

    private fun speakOrContinue(text: String) {
        if (ttsEnabled.value) voice.speak(text)
        else if (conversation.value) viewModelScope.launch { delay(300); if (conversation.value) voice.startListening() }
    }

    /** Entry point for typed or spoken requests. */
    fun submit(text: String, viaVoice: Boolean = false) {
        val t = text.trim()
        if (t.isBlank()) return
        if (aiBusy.value) { toast.value = "Claude עדיין עובד…"; return }
        addChat("user", t)
        val hasKey = apiKey.value.isNotBlank()
        val cmd = LocalCommands.parse(t, strict = hasKey)
        if (cmd != null) {
            val reply = executeLocal(cmd)
            if (reply.isNotBlank()) respond(reply) else speakOrContinue("")
            return
        }
        if (!hasKey) {
            respond("לא הבנתי את הבקשה. בלי מפתח API אני מבין פקודות פשוטות, למשל: חתוך כאן, מחק, בטל, מהירות פי 2, פילטר קולנועי, הוסף כתוביות, הסר שקטים, יחס 9 על 16, ייצא. כדי לבקש כל דבר במילים חופשיות הוסף מפתח API בהגדרות.")
            return
        }
        runAgent(t)
    }

    private fun needsClips(): String? = if (_project.value.clips.isEmpty()) "אין עדיין קליפים בפרויקט. הוסף סרטונים או תמונות קודם." else null

    private fun executeLocal(cmd: Cmd): String {
        val p = _project.value
        fun clipTargets(all: Boolean): List<String> = if (all) p.clips.map { it.id } else listOfNotNull(p.clips.getOrNull(targetClipIndex())?.id)
        fun longOp(start: String, block: suspend () -> String): String {
            if (busy.value != null) return "פעולה אחרת עדיין רצה, נסה עוד רגע."
            runLong(block) { r -> respond(r) }
            return start
        }
        return when (cmd) {
            Cmd.Undo -> if (undo()) "ביטלתי." else "אין מה לבטל."
            Cmd.Redo -> if (redo()) "שחזרתי." else "אין מה לשחזר."
            Cmd.Play -> needsClips() ?: run { player.play(); "" }
            Cmd.Pause -> { player.pause(); "" }
            Cmd.GoStart -> { player.seekTo(0); "חזרתי להתחלה." }
            Cmd.GoEnd -> { player.seekTo(p.totalMs); "קפצתי לסוף." }
            is Cmd.Seek -> { player.seekTo((cmd.seconds * 1000).toLong()); "קפצתי לשנייה ${fmtNum(cmd.seconds)}." }
            Cmd.Fullscreen -> { fullscreen.value = !fullscreen.value; "" }
            Cmd.Split -> needsClips() ?: if (splitAtPlayhead()) "חתכתי בשנייה ${fmtNum(player.timeMs / 1000f)}." else "הסמן קרוב מדי לקצה של קליפ, הזז אותו קצת."
            Cmd.Delete -> needsClips() ?: deleteSelected()
            Cmd.Duplicate -> needsClips() ?: run { duplicateSelected(); "שכפלתי." }
            Cmd.Export -> needsClips() ?: run { startExport(); "מתחיל לייצא את הסרטון לגלריה." }
            Cmd.RemoveSilence -> needsClips() ?: longOp("מסיר שקטים מכל הקליפים, זה ייקח רגע.") { removeSilenceRun(p.clips.map { it.id }) }
            Cmd.SplitScenes -> needsClips() ?: longOp("מחפש מעברי סצנה.") { splitScenesRun(clipTargets(false).first()) }
            is Cmd.Highlights -> needsClips() ?: longOp("בונה תקציר של ${cmd.seconds} שניות.") { highlightsRun(cmd.seconds * 1000L) }
            is Cmd.Captions -> needsClips() ?: if (!Captioner.isAvailable(ctx)) (Captioner.unavailableReason(ctx) ?: CAPTIONS_UNAVAILABLE)
            else longOp("מתמלל את הדיבור ויוצר כתוביות.") { captionsRun(cmd.lang, p.clips.map { it.id }) }
            Cmd.DeleteCaptions -> { deleteAllCaptions(); "מחקתי את כל הכתוביות." }
            is Cmd.Aspect -> { commit(p.copy(aspect = cmd.value)); if (cmd.value == "original") "חזרתי ליחס המקורי." else "עברתי ליחס ${cmd.value.replace(":", " על ")}." }
            is Cmd.Speed -> needsClips() ?: run {
                val ids = clipTargets(false).toSet()
                commit(p.copy(clips = p.clips.map { if (it.id in ids) it.copy(speed = cmd.value) else it }))
                "המהירות עכשיו פי ${fmtNum(cmd.value)}."
            }
            is Cmd.Filter -> needsClips() ?: run {
                val ids = clipTargets(cmd.all).toSet()
                commit(p.copy(clips = p.clips.map { if (it.id in ids) it.copy(filter = cmd.key) else it }))
                if (cmd.key == "none") "הסרתי את הפילטר." else "הוספתי פילטר ${FILTERS[cmd.key]}${if (cmd.all) " לכל הקליפים" else ""}."
            }
            is Cmd.Transition -> needsClips() ?: run {
                if (p.clips.size < 2) return "צריך לפחות שני קליפים בשביל מעבר."
                val ids = if (cmd.all) p.clips.drop(1).map { it.id }.toSet()
                else setOf(p.clips[targetClipIndex().coerceAtLeast(1)].id)
                commit(p.copy(clips = p.clips.map { if (it.id in ids) it.copy(transitionIn = cmd.key) else it }))
                if (cmd.key == "none") "הסרתי את המעברים." else "הוספתי מעבר ${TRANSITIONS[cmd.key]}${if (cmd.all) " בין כל הקליפים" else ""}."
            }
            Cmd.Mute -> needsClips() ?: run { val ids = clipTargets(false).toSet(); commit(p.copy(clips = p.clips.map { if (it.id in ids) it.copy(volume = 0f) else it })); "השתקתי את הקליפ." }
            Cmd.Unmute -> needsClips() ?: run { val ids = clipTargets(false).toSet(); commit(p.copy(clips = p.clips.map { if (it.id in ids) it.copy(volume = 1f) else it })); "הקול חזר." }
            is Cmd.Volume -> needsClips() ?: run {
                val ids = clipTargets(false).toSet()
                commit(p.copy(clips = p.clips.map { if (it.id in ids) it.copy(volume = (it.volume + if (cmd.up) 0.25f else -0.25f).coerceIn(0f, 2f)) else it }))
                if (cmd.up) "הגברתי." else "הנמכתי."
            }
            Cmd.Rotate -> needsClips() ?: run { val ids = clipTargets(false).toSet(); commit(p.copy(clips = p.clips.map { if (it.id in ids) it.copy(rotation = (it.rotation + 90) % 360) else it })); "סובבתי ב-90 מעלות." }
            Cmd.Mirror -> needsClips() ?: run { val ids = clipTargets(false).toSet(); commit(p.copy(clips = p.clips.map { if (it.id in ids) it.copy(flipH = !it.flipH) else it })); "הפכתי כמו מראה." }
            Cmd.Fade -> { commit(p.copy(fadeInOut = true)); "הוספתי פייד לשחור בהתחלה ובסוף." }
            is Cmd.KenBurns -> needsClips() ?: run { val ids = clipTargets(false).toSet(); commit(p.copy(clips = p.clips.map { if (it.id in ids) it.copy(kenBurns = cmd.key) else it })); "הוספתי תנועת זום." }
            is Cmd.AddText -> { addText(cmd.text); panel.value = "text"; "הוספתי את הטקסט." }
            Cmd.Help -> LocalCommands.HELP
            Cmd.StopConversation -> { conversation.value = false; voice.cancelListening(); "סיימנו. אני כאן כשתצטרך." }
        }
    }

    private fun fmtNum(f: Float): String = if (f == f.toInt().toFloat()) f.toInt().toString() else "%.1f".format(f)

    fun stopAgent() {
        agentJob?.cancel()
        aiBusy.value = false
        busy.value = null
        addChat("info", "הופסק.")
    }

    // ------------------------------------------------------------- Claude agent

    private fun runAgent(text: String) {
        aiBusy.value = true
        voice.cancelListening()
        val mergeKey = "claude-${System.nanoTime()}"
        agentMergeKey = mergeKey
        agentJob = viewModelScope.launch {
            var finalText = ""
            try {
                val client = ClaudeClient(apiKey.value, model.value)
                val tools = AgentTools.tools()
                val messages = JSONArray()
                var lastRole = ""
                for ((role, t) in convo.takeLast(12).dropWhile { it.first != "user" }) {
                    if (role == lastRole) continue
                    messages.put(JSONObject().put("role", role).put("content", t)); lastRole = role
                }
                if (lastRole == "user") messages.remove(messages.length() - 1)

                val p = _project.value
                val content = JSONArray()
                val frames = withContext(Dispatchers.IO) { initialFrames(p) }
                for ((label, b64) in frames) {
                    content.put(JSONObject().put("type", "text").put("text", label))
                    content.put(imageBlock(b64))
                }
                content.put(JSONObject().put("type", "text").put("text",
                    "מצב הפרויקט:\n${AgentTools.describe(p, player.timeMs, selectionLabel())}\n\nבקשת המשתמש: $text"))
                messages.put(JSONObject().put("role", "user").put("content", content))

                var step = 0
                while (true) {
                    val resp = withContext(Dispatchers.IO) { client.send(ClaudeClient.SYSTEM_PROMPT, tools, messages) }
                    val blocks = resp.getJSONArray("content")
                    messages.put(JSONObject().put("role", "assistant").put("content", blocks))
                    val uses = mutableListOf<JSONObject>()
                    for (i in 0 until blocks.length()) {
                        val b = blocks.getJSONObject(i)
                        when (b.optString("type")) {
                            "text" -> b.optString("text").trim().takeIf { it.isNotBlank() }?.let { addChat("assistant", it); finalText = it }
                            "tool_use" -> uses += b
                        }
                    }
                    if (uses.isEmpty() || resp.optString("stop_reason") != "tool_use") break
                    step++
                    if (step > MAX_AGENT_STEPS) { addChat("info", "הגעתי למספר הצעדים המרבי ($MAX_AGENT_STEPS)."); break }
                    val results = JSONArray()
                    for (u in uses) {
                        val name = u.optString("name")
                        val input = u.optJSONObject("input") ?: JSONObject()
                        addChat("tool", toolLabel(name, input))
                        val r = try { execTool(name, input, mergeKey) } catch (e: CancellationException) { throw e } catch (e: Exception) {
                            ToolResult("Error: ${e.message ?: e.toString()}", true)
                        }
                        busy.value = null; busyProgress.value = 0f
                        results.put(JSONObject().put("type", "tool_result").put("tool_use_id", u.optString("id"))
                            .put("content", r.content).apply { if (r.isError) put("is_error", true) })
                    }
                    messages.put(JSONObject().put("role", "user").put("content", results))
                }
                if (finalText.isBlank()) { finalText = "בוצע."; addChat("assistant", finalText) }
                convo += "user" to text
                convo += "assistant" to finalText
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                finalText = "⚠️ ${e.message ?: e.toString()}"
                addChat("error", finalText)
            } finally {
                aiBusy.value = false
                busy.value = null; busyProgress.value = 0f
                agentMergeKey = null
                if (lastMergeKey == mergeKey) lastMergeKey = null
            }
            speakOrContinue(finalText)
        }
    }

    private fun selectionLabel(): String? {
        val s = selection.value ?: return null
        val p = _project.value
        return when (s.kind) {
            SelKind.CLIP -> "קליפ [${p.clips.indexOfFirst { it.id == s.id }}]"
            SelKind.TEXT -> "טקסט id=${s.id}"
            SelKind.OVERLAY -> "שכבה id=${s.id}"
            SelKind.AUDIO -> "שמע id=${s.id}"
        }
    }

    private fun imageBlock(b64: String) = JSONObject().put("type", "image").put("source",
        JSONObject().put("type", "base64").put("media_type", "image/jpeg").put("data", b64))

    private fun initialFrames(p: Project): List<Pair<String, String>> {
        if (p.clips.isEmpty()) return emptyList()
        val n = minOf(4, p.clips.size.coerceAtLeast(2))
        val out = mutableListOf<Pair<String, String>>()
        for (k in 0 until n) {
            val t = (p.totalMs * (k + 0.5) / n).toLong()
            frameAt(p, t, 384)?.let { out += "פריים בזמן פלט ${"%.1f".format(t / 1000f)}ש':" to it }
        }
        return out
    }

    private fun frameAt(p: Project, t: Long, side: Int): String? {
        val i = ProjectOps.clipIndexAt(p, t)
        val c = p.clips.getOrNull(i) ?: return null
        val src = ProjectOps.sourceAt(p, i, t)
        val bmp = Thumbs.frameBlocking(ctx, c.uri, c.type, src, side) ?: return null
        return Analyzer.jpegBase64(bmp, 70)
    }

    private fun toolLabel(name: String, input: JSONObject): String = when (name) {
        "get_project" -> "🔎 בודק את מצב הפרויקט"
        "get_frames" -> "👁 מסתכל על פריימים"
        "trim_clip" -> "✂️ חותך קליפ"
        "split" -> "✂️ מפצל"
        "delete_clips" -> "🗑 מוחק קליפים"
        "delete_range" -> "✂️ מוחק קטע ${input.optDouble("start_sec", 0.0).let { "%.1f".format(it) }}–${input.optDouble("end_sec", 0.0).let { "%.1f".format(it) }}ש'"
        "move_clip" -> "↔️ מזיז קליפ"
        "duplicate_clip" -> "⧉ משכפל קליפ"
        "set_clip_props" -> "🎛 מעדכן קליפים"
        "add_text" -> "🅣 מוסיף טקסט"
        "update_text" -> "🅣 מעדכן טקסט"
        "delete_texts" -> "🗑 מוחק טקסטים"
        "generate_captions" -> "💬 יוצר כתוביות"
        "set_captions" -> "💬 מעדכן כתוביות"
        "set_caption_style" -> "💬 סגנון כתוביות"
        "add_sticker" -> "😀 מוסיף סטיקר"
        "add_overlay_from_clip" -> "🖼 מוסיף שכבה"
        "update_overlay" -> "🖼 מעדכן שכבה"
        "delete_overlays" -> "🗑 מוחק שכבות"
        "update_audio" -> "🎵 מעדכן שמע"
        "delete_audio" -> "🗑 מוחק שמע"
        "beat_sync" -> "🥁 מסנכרן לביט"
        "set_canvas" -> "🖼 קנבס ופורמט"
        "set_export_settings" -> "⚙️ הגדרות ייצוא"
        "remove_silence" -> "🔇 מסיר שקטים"
        "split_scenes" -> "🎬 מזהה סצנות"
        "highlights" -> "⭐ בונה תקציר"
        "playback" -> "▶️ נגן"
        "undo" -> "↩️ ביטול"
        "export" -> "📤 ייצוא"
        else -> "🔧 $name"
    }

    // ------------------------------------------------------------- tool execution

    private fun JSONObject.ms(k: String): Long? = if (has(k) && !isNull(k)) (getDouble(k) * 1000).toLong() else null
    private fun JSONObject.fl(k: String): Float? = if (has(k) && !isNull(k)) getDouble(k).toFloat() else null
    private fun JSONObject.bo(k: String): Boolean? = if (has(k) && !isNull(k)) optBoolean(k) else null
    private fun JSONObject.st(k: String): String? = if (has(k) && !isNull(k)) optString(k) else null
    private fun JSONObject.ints(k: String): List<Int>? = optJSONArray(k)?.let { a -> (0 until a.length()).map { a.optInt(it, -1) } }
    private fun JSONObject.strs(k: String): List<String>? = optJSONArray(k)?.let { a -> (0 until a.length()).map { a.optString(it) } }

    private fun ok(msg: String, brief: Boolean = false) = ToolResult(if (brief) msg + "\n" + AgentTools.clipsBrief(_project.value) else msg)
    private fun err(msg: String) = ToolResult(msg, true)

    private suspend fun execTool(name: String, o: JSONObject, mk: String): ToolResult {
        val p = _project.value
        fun clipIdx(): Int? = if (o.has("clip")) o.optInt("clip", -999).takeIf { it in p.clips.indices } else null
        return when (name) {
            "get_project" -> ok(AgentTools.describe(p, player.timeMs, selectionLabel()))
            "get_frames" -> {
                val times = (o.optJSONArray("times_sec") ?: JSONArray()).let { a -> (0 until minOf(6, a.length())).map { (a.optDouble(it) * 1000).toLong() } }
                if (times.isEmpty()) return err("times_sec is empty")
                val arr = JSONArray()
                withContext(Dispatchers.IO) {
                    for (t in times) {
                        val tt = t.coerceIn(0, (p.totalMs - 1).coerceAtLeast(0))
                        val b64 = frameAt(p, tt, 512)
                        arr.put(JSONObject().put("type", "text").put("text", "זמן פלט ${"%.2f".format(tt / 1000f)}ש'${if (b64 == null) " (לא ניתן לחלץ)" else ""}"))
                        if (b64 != null) arr.put(imageBlock(b64))
                    }
                }
                ToolResult(arr)
            }
            "trim_clip" -> {
                val i = clipIdx() ?: return err("invalid clip index")
                val c = p.clips[i]
                val s = (o.ms("start_sec") ?: c.startMs).coerceIn(0, c.sourceDurationMs - ProjectOps.MIN_CLIP_MS)
                val e = (o.ms("end_sec") ?: c.endMs).coerceIn(s + ProjectOps.MIN_CLIP_MS, c.sourceDurationMs)
                commit(ProjectOps.updateClip(p, c.id) { it.copy(startMs = s, endMs = e) }, mk)
                ok("trimmed clip $i to source ${s / 1000f}-${e / 1000f}s", true)
            }
            "split" -> {
                val np = o.ms("output_sec")?.let { ProjectOps.splitAt(p, it) }
                    ?: clipIdx()?.let { i -> o.ms("source_sec")?.let { ProjectOps.splitClip(p, i, it) } }
                    ?: return err("cannot split there (too close to a clip edge or bad arguments)")
                commit(np, mk); ok("split done", true)
            }
            "delete_clips" -> {
                val idx = o.ints("clips")?.filter { it in p.clips.indices }?.toSet() ?: return err("clips missing")
                if (idx.isEmpty()) return err("no valid indices")
                commit(p.copy(clips = p.clips.filterIndexed { i, _ -> i !in idx }), mk)
                ok("deleted ${idx.size} clips", true)
            }
            "delete_range" -> {
                val s = o.ms("start_sec") ?: return err("start_sec missing")
                val e = o.ms("end_sec") ?: return err("end_sec missing")
                if (e <= s) return err("end must be after start")
                commit(ProjectOps.rippleDelete(p, s, e), mk)
                ok("removed ${(e - s) / 1000f}s; later texts/captions shifted", true)
            }
            "move_clip" -> {
                val i = clipIdx() ?: return err("invalid clip")
                commit(ProjectOps.moveClip(p, i, o.optInt("to", i)), mk); ok("moved", true)
            }
            "duplicate_clip" -> {
                val i = clipIdx() ?: return err("invalid clip")
                commit(ProjectOps.duplicateClip(p, i), mk); ok("duplicated", true)
            }
            "set_clip_props" -> {
                val idx = o.ints("clips").let { l -> if (l == null || l.isEmpty() || l.contains(-1)) p.clips.indices.toList() else l.filter { it in p.clips.indices } }
                if (idx.isEmpty()) return err("no valid clips")
                val ids = idx.map { p.clips[it].id }.toSet()
                o.st("filter")?.let { if (it !in FILTERS) return err("unknown filter $it") }
                o.st("transition_in")?.let { if (it !in TRANSITIONS) return err("unknown transition $it") }
                commit(p.copy(clips = p.clips.map { c ->
                    if (c.id !in ids) c else c.copy(
                        speed = o.fl("speed")?.coerceIn(0.1f, 4f) ?: c.speed,
                        volume = o.fl("volume")?.coerceIn(0f, 2f) ?: c.volume,
                        filter = o.st("filter") ?: c.filter,
                        filterStrength = o.fl("filter_strength")?.coerceIn(0f, 1f) ?: c.filterStrength,
                        brightness = o.fl("brightness")?.coerceIn(-1f, 1f) ?: c.brightness,
                        contrast = o.fl("contrast")?.coerceIn(-1f, 1f) ?: c.contrast,
                        saturation = o.fl("saturation")?.coerceIn(-100f, 100f) ?: c.saturation,
                        warmth = o.fl("warmth")?.coerceIn(-1f, 1f) ?: c.warmth,
                        vignette = o.fl("vignette")?.coerceIn(0f, 1f) ?: c.vignette,
                        rotation = if (o.has("rotation")) ((o.optInt("rotation") % 360 + 360) % 360 / 90 * 90) else c.rotation,
                        flipH = o.bo("flip_h") ?: c.flipH, flipV = o.bo("flip_v") ?: c.flipV,
                        cropL = o.fl("crop_l")?.coerceIn(0f, 0.45f) ?: c.cropL, cropT = o.fl("crop_t")?.coerceIn(0f, 0.45f) ?: c.cropT,
                        cropR = o.fl("crop_r")?.coerceIn(0f, 0.45f) ?: c.cropR, cropB = o.fl("crop_b")?.coerceIn(0f, 0.45f) ?: c.cropB,
                        kenBurns = o.st("ken_burns")?.takeIf { it in AgentTools.KEN_BURNS } ?: c.kenBurns,
                        transitionIn = o.st("transition_in") ?: c.transitionIn,
                        transitionMs = if (o.has("transition_ms")) o.optLong("transition_ms").coerceIn(100, 3000) else c.transitionMs,
                        audioFadeInMs = if (o.has("audio_fade_in_ms")) o.optLong("audio_fade_in_ms").coerceIn(0, 10000) else c.audioFadeInMs,
                        audioFadeOutMs = if (o.has("audio_fade_out_ms")) o.optLong("audio_fade_out_ms").coerceIn(0, 10000) else c.audioFadeOutMs,
                        reversed = o.bo("reversed") ?: c.reversed, denoise = o.bo("denoise") ?: c.denoise,
                    )
                }), mk)
                ok("updated ${ids.size} clips", o.has("speed"))
            }
            "add_text", "update_text" -> {
                val base = if (name == "update_text") p.texts.firstOrNull { it.id == o.optString("id") } ?: return err("text id not found")
                else TextItem(text = o.optString("text").ifBlank { return err("text missing") }, startMs = player.timeMs, endMs = player.timeMs + 3000,
                    y = 0f, size = 0.08f, background = false)
                val y = o.fl("y")
                val t = base.copy(
                    text = o.st("text") ?: base.text,
                    startMs = o.ms("start_sec")?.coerceAtLeast(0) ?: base.startMs,
                    endMs = o.ms("end_sec") ?: (if (name == "add_text" && o.has("start_sec")) (o.ms("start_sec")!! + 3000) else base.endMs),
                    x = o.fl("x")?.coerceIn(-1f, 1f) ?: base.x, y = y?.coerceIn(-1f, 1f) ?: base.y,
                    size = o.fl("size")?.coerceIn(0.02f, 0.3f) ?: base.size,
                    color = o.st("color")?.let { ProjectOps.parseColor(it, base.color) } ?: base.color,
                    font = o.st("font")?.takeIf { it in AgentTools.FONTS } ?: base.font,
                    bold = o.bo("bold") ?: base.bold, outline = o.bo("outline") ?: base.outline, shadow = o.bo("shadow") ?: base.shadow,
                    background = o.bo("background") ?: base.background,
                    bgColor = o.st("bg_color")?.let { ProjectOps.parseColor(it, base.bgColor) } ?: base.bgColor,
                    animation = o.st("animation")?.takeIf { it in AgentTools.ANIMS } ?: base.animation,
                    rotation = o.fl("rotation") ?: base.rotation,
                )
                if (t.endMs <= t.startMs) return err("end must be after start")
                commit(ProjectOps.upsertText(p, t), mk)
                ok("${if (name == "add_text") "added" else "updated"} text id=${t.id}")
            }
            "delete_texts" -> {
                val ids = o.strs("ids")?.toSet()
                val kind = o.st("kind")
                val np = when {
                    ids != null && ids.isNotEmpty() -> p.copy(texts = p.texts.filterNot { it.id in ids })
                    kind == "all" -> p.copy(texts = emptyList())
                    kind == "text" -> p.copy(texts = p.texts.filterNot { it.kind != "caption" })
                    kind == "caption" -> p.copy(texts = p.texts.filterNot { it.kind == "caption" })
                    else -> return err("give ids or kind")
                }
                commit(np, mk); ok("deleted ${p.texts.size - np.texts.size} texts")
            }
            "generate_captions" -> {
                val lang = o.st("language")?.takeIf { it == "he-IL" || it == "en-US" } ?: captionLang.value
                val r = captionsRun(lang, clipIdsFor(o.ints("clips")), mk)
                if (r == CAPTIONS_UNAVAILABLE) err("On-device speech recognition is unavailable on this device. Tell the user (in Hebrew): $r")
                else {
                    val caps = _project.value.texts.filter { it.kind == "caption" }.sortedBy { it.startMs }
                    ok(r + "\n" + caps.joinToString("\n") { "id=${it.id} ${"%.2f".format(it.startMs / 1000f)}–${"%.2f".format(it.endMs / 1000f)}: ${it.text}" })
                }
            }
            "set_captions" -> {
                val a = o.optJSONArray("captions") ?: return err("captions missing")
                val style = p.texts.firstOrNull { it.kind == "caption" }
                val list = (0 until a.length()).mapNotNull { k ->
                    val c = a.optJSONObject(k) ?: return@mapNotNull null
                    val s = c.ms("start_sec") ?: return@mapNotNull null
                    val e = c.ms("end_sec") ?: return@mapNotNull null
                    val txt = c.optString("text").trim()
                    if (txt.isBlank() || e <= s) null
                    else (style?.copy(id = newId(), text = txt, startMs = s, endMs = e)
                        ?: TextItem(text = txt, startMs = s, endMs = e, kind = "caption", x = 0f, y = -0.68f, size = 0.055f, background = false))
                }
                commit(p.copy(texts = p.texts.filterNot { it.kind == "caption" } + list), mk)
                ok("captions replaced: ${list.size}")
            }
            "set_caption_style" -> {
                val s = o.optString("style").takeIf { it in AgentTools.CAPTION_STYLES } ?: return err("unknown style")
                commit(p.copy(captionStyle = s), mk); ok("caption style = $s")
            }
            "add_sticker" -> {
                val e = o.optString("emoji").ifBlank { return err("emoji missing") }
                val s = o.ms("start_sec") ?: player.timeMs
                val ov = Overlay(kind = "sticker", emoji = e, name = e, startMs = s, endMs = o.ms("end_sec") ?: (s + 3000),
                    x = o.fl("x") ?: 0f, y = o.fl("y") ?: 0.3f, scale = o.fl("scale")?.coerceIn(0.03f, 1f) ?: 0.25f, rotation = o.fl("rotation") ?: 0f)
                commit(p.copy(overlays = p.overlays + ov), mk); ok("added sticker id=${ov.id}")
            }
            "add_overlay_from_clip" -> {
                val i = clipIdx() ?: return err("invalid clip")
                val c = p.clips[i]
                val s = o.ms("start_sec") ?: player.timeMs
                val ov = Overlay(kind = if (c.type == "image") "image" else "video", uri = c.uri, name = c.name, startMs = s,
                    endMs = o.ms("end_sec") ?: (s + 4000), sourceStartMs = o.ms("source_sec") ?: c.startMs,
                    x = o.fl("x") ?: 0.5f, y = o.fl("y") ?: 0.5f, scale = o.fl("scale")?.coerceIn(0.05f, 1f) ?: 0.35f, width = c.width, height = c.height)
                commit(p.copy(overlays = p.overlays + ov), mk); ok("added overlay id=${ov.id}")
            }
            "update_overlay" -> {
                val ov = p.overlays.firstOrNull { it.id == o.optString("id") } ?: return err("overlay not found")
                commit(ProjectOps.upsertOverlay(p, ov.copy(
                    startMs = o.ms("start_sec") ?: ov.startMs, endMs = o.ms("end_sec") ?: ov.endMs,
                    x = o.fl("x")?.coerceIn(-1.2f, 1.2f) ?: ov.x, y = o.fl("y")?.coerceIn(-1.2f, 1.2f) ?: ov.y,
                    scale = o.fl("scale")?.coerceIn(0.03f, 1.5f) ?: ov.scale, rotation = o.fl("rotation") ?: ov.rotation,
                    opacity = o.fl("opacity")?.coerceIn(0f, 1f) ?: ov.opacity, volume = o.fl("volume")?.coerceIn(0f, 1f) ?: ov.volume,
                )), mk); ok("overlay updated")
            }
            "delete_overlays" -> {
                val np = if (o.optBoolean("all")) p.copy(overlays = emptyList()) else {
                    val ids = o.strs("ids")?.toSet() ?: return err("ids missing"); p.copy(overlays = p.overlays.filterNot { it.id in ids })
                }
                commit(np, mk); ok("deleted ${p.overlays.size - np.overlays.size} overlays")
            }
            "update_audio" -> {
                val a = p.audios.firstOrNull { it.id == o.optString("id") } ?: return err("audio not found")
                commit(ProjectOps.upsertAudio(p, a.copy(
                    volume = o.fl("volume")?.coerceIn(0f, 1f) ?: a.volume,
                    fadeInMs = if (o.has("fade_in_ms")) o.optLong("fade_in_ms").coerceIn(0, 20000) else a.fadeInMs,
                    fadeOutMs = if (o.has("fade_out_ms")) o.optLong("fade_out_ms").coerceIn(0, 20000) else a.fadeOutMs,
                    loop = o.bo("loop") ?: a.loop, startMs = o.ms("start_sec")?.coerceAtLeast(0) ?: a.startMs,
                    sourceStartMs = o.ms("source_start_sec")?.coerceAtLeast(0) ?: a.sourceStartMs,
                    sourceEndMs = o.ms("source_end_sec")?.coerceAtLeast(0) ?: a.sourceEndMs,
                )), mk); ok("audio updated")
            }
            "delete_audio" -> {
                val np = if (o.optBoolean("all")) p.copy(audios = emptyList()) else {
                    val ids = o.strs("ids")?.toSet() ?: return err("ids missing"); p.copy(audios = p.audios.filterNot { it.id in ids })
                }
                commit(np, mk); ok("deleted ${p.audios.size - np.audios.size} audio tracks")
            }
            "beat_sync" -> ok(beatSyncRun(o.st("audio_id"), o.optInt("beats_per_cut", 0).coerceIn(0, 16), mk), true)
            "set_canvas" -> {
                val aspect = o.st("aspect")?.let { if (it in AgentTools.ASPECTS) it else return err("bad aspect") } ?: p.aspect
                val bg = o.st("background")?.takeIf { it in listOf("black", "white", "color", "blur") } ?: p.background
                commit(p.copy(aspect = aspect, fill = o.bo("fill") ?: p.fill, background = bg,
                    backgroundColor = o.st("background_color")?.let { ProjectOps.parseColor(it, p.backgroundColor) } ?: p.backgroundColor,
                    fadeInOut = o.bo("fade_in_out") ?: p.fadeInOut, duckMusic = o.bo("duck_music") ?: p.duckMusic), mk)
                ok("canvas updated: aspect=$aspect")
            }
            "set_export_settings" -> {
                val q = if (o.has("quality")) o.optInt("quality").takeIf { it in listOf(480, 720, 1080, 1440, 2160) } ?: return err("bad quality") else p.quality
                val f = if (o.has("fps")) o.optInt("fps").takeIf { it in listOf(24, 25, 30, 50, 60) } ?: return err("bad fps") else p.fps
                val b = if (o.has("bitrate_mbps")) o.optInt("bitrate_mbps").coerceIn(0, 100) else p.bitrateMbps
                commit(p.copy(quality = q, fps = f, bitrateMbps = b), mk); ok("export settings: ${q}p ${f}fps ${if (b == 0) "auto" else "$b Mbps"}")
            }
            "remove_silence" -> ok(removeSilenceRun(clipIdsFor(o.ints("clips")), o.optLong("min_silence_ms", 700).coerceIn(200, 5000), mk), true)
            "split_scenes" -> { val i = clipIdx() ?: return err("invalid clip"); ok(splitScenesRun(p.clips[i].id, mk), true) }
            "highlights" -> ok(highlightsRun(((o.fl("target_sec") ?: 30f) * 1000).toLong().coerceIn(3000, 600_000), mk), true)
            "playback" -> {
                when (o.optString("action")) {
                    "play" -> player.play()
                    "pause" -> player.pause()
                    "seek" -> player.seekTo(o.ms("time_sec") ?: 0)
                    else -> return err("bad action")
                }
                ok("ok")
            }
            "undo" -> if (undo()) ok("undone") else err("nothing to undo")
            "export" -> { startExport(); ok("export started (progress is shown to the user)") }
            else -> err("unknown tool $name")
        }
    }
}

const val CAPTIONS_UNAVAILABLE = "זיהוי דיבור על המכשיר אינו זמין במכשיר הזה, ולכן אי אפשר ליצור כתוביות אוטומטיות. " +
    "צריך Android 13 ומעלה עם שירות זיהוי הדיבור של Google ומודל השפה שהורד (הגדרות ← מערכת ← שפות ← זיהוי דיבור במכשיר). " +
    "בינתיים אפשר להוסיף כתוביות ידנית דרך 'טקסט'."
