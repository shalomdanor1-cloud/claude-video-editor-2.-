package com.claude.videoeditor

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.claude.videoeditor.ai.ChatMsg
import com.claude.videoeditor.ai.ClaudeClient
import com.claude.videoeditor.ai.DeferredAction
import com.claude.videoeditor.ai.EditTools
import com.claude.videoeditor.engine.Analyzer
import com.claude.videoeditor.engine.Exporter
import com.claude.videoeditor.model.Clip
import com.claude.videoeditor.model.AudioItem
import com.claude.videoeditor.model.Project
import com.claude.videoeditor.model.TextItem
import com.claude.videoeditor.model.newId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

data class ExportState(val running: Boolean = false, val progress: Int = 0, val resultUri: Uri? = null, val error: String? = null)

class EditorViewModel(app: Application) : AndroidViewModel(app) {

    private val ctx: Context get() = getApplication()
    private val prefs = app.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val projectFile = File(app.filesDir, "project.json")
    private val exporter = Exporter(app)

    private val _project = MutableStateFlow(loadProject())
    val project: StateFlow<Project> = _project.asStateFlow()

    private val undoStack = ArrayDeque<Project>()
    private val redoStack = ArrayDeque<Project>()
    val canUndo = MutableStateFlow(false)
    val canRedo = MutableStateFlow(false)

    val selected = MutableStateFlow(0)
    val busy = MutableStateFlow<String?>(null)
    val busyProgress = MutableStateFlow(0f)
    val toast = MutableStateFlow<String?>(null)

    val chat = MutableStateFlow(listOf<ChatMsg>())
    val aiBusy = MutableStateFlow(false)
    val export = MutableStateFlow(ExportState())

    val apiKey = MutableStateFlow(prefs.getString("api_key", "") ?: "")
    val model = MutableStateFlow(prefs.getString("model", DEFAULT_MODEL) ?: DEFAULT_MODEL)

    companion object {
        const val DEFAULT_MODEL = "claude-sonnet-5-5"
    }

    // ------------------------------------------------------------- state

    private fun loadProject(): Project = try {
        if (projectFile.exists()) Project.fromJson(JSONObject(projectFile.readText())) else Project()
    } catch (e: Exception) { Project() }

    private fun save(p: Project) {
        viewModelScope.launch(Dispatchers.IO) { try { projectFile.writeText(p.toJson().toString()) } catch (_: Exception) {} }
    }

    fun commit(newProject: Project) {
        val old = _project.value
        if (old == newProject) return
        undoStack.addLast(old); if (undoStack.size > 80) undoStack.removeFirst()
        redoStack.clear()
        _project.value = newProject
        selected.value = selected.value.coerceIn(0, (newProject.clips.size - 1).coerceAtLeast(0))
        canUndo.value = true; canRedo.value = false
        save(newProject)
    }

    fun undo() {
        val prev = undoStack.removeLastOrNull() ?: return
        redoStack.addLast(_project.value)
        _project.value = prev
        canUndo.value = undoStack.isNotEmpty(); canRedo.value = true
        selected.value = selected.value.coerceIn(0, (prev.clips.size - 1).coerceAtLeast(0))
        save(prev)
    }

    fun redo() {
        val next = redoStack.removeLastOrNull() ?: return
        undoStack.addLast(_project.value)
        _project.value = next
        canUndo.value = true; canRedo.value = redoStack.isNotEmpty()
        save(next)
    }

    fun newProject() { commit(Project()); chat.value = emptyList() }

    fun saveSettings(key: String, m: String) {
        apiKey.value = key.trim(); model.value = m.trim().ifBlank { DEFAULT_MODEL }
        prefs.edit().putString("api_key", apiKey.value).putString("model", model.value).apply()
    }

    // ------------------------------------------------------------- media

    private fun displayName(uri: Uri): String = try {
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: "clip"
    } catch (e: Exception) { "clip" }

    private fun persist(uri: Uri) {
        try { ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) {}
    }

    fun addVideos(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            busy.value = "טוען סרטונים…"
            val clips = withContext(Dispatchers.IO) {
                uris.mapNotNull { uri ->
                    persist(uri)
                    val pr = Analyzer.probe(ctx, uri) ?: return@mapNotNull null
                    Clip(uri = uri.toString(), name = displayName(uri), sourceDurationMs = pr.durationMs,
                        width = pr.width, height = pr.height, hasAudio = pr.hasAudio)
                }
            }
            busy.value = null
            if (clips.size < uris.size) toast.value = "חלק מהקבצים לא נטענו"
            val p = _project.value
            commit(p.copy(clips = p.clips + clips))
        }
    }

    fun setMusic(uri: Uri) {
        persist(uri)
        commit(_project.value.withMusic(AudioItem(kind = "music", uri = uri.toString(), name = displayName(uri), volume = _project.value.music?.volume ?: 0.5f, loop = true)))
    }

    fun updateClip(index: Int, f: (Clip) -> Clip) {
        val p = _project.value
        if (index !in p.clips.indices) return
        commit(p.copy(clips = p.clips.toMutableList().also { it[index] = f(it[index]) }))
    }

    fun applyToAll(f: (Clip) -> Clip) {
        val p = _project.value
        commit(p.copy(clips = p.clips.map(f)))
    }

    fun split(index: Int, atSourceMs: Long) {
        val p = _project.value
        val c = p.clips.getOrNull(index) ?: return
        if (atSourceMs <= c.startMs + 100 || atSourceMs >= c.endMs - 100) { toast.value = "מקם את הסמן בתוך הקליפ"; return }
        commit(p.copy(clips = p.clips.toMutableList().also {
            it[index] = c.copy(endMs = atSourceMs)
            it.add(index + 1, c.copy(id = newId(), startMs = atSourceMs))
        }))
    }

    fun delete(index: Int) {
        val p = _project.value
        if (index !in p.clips.indices) return
        commit(p.copy(clips = p.clips.toMutableList().also { it.removeAt(index) }))
    }

    fun duplicate(index: Int) {
        val p = _project.value
        if (index !in p.clips.indices) return
        commit(p.copy(clips = p.clips.toMutableList().also { it.add(index + 1, it[index].copy(id = newId())) }))
        selected.value = index + 1
    }

    fun move(index: Int, delta: Int) {
        val p = _project.value
        val to = index + delta
        if (index !in p.clips.indices || to !in p.clips.indices) return
        commit(p.copy(clips = p.clips.toMutableList().also { val c = it.removeAt(index); it.add(to, c) }))
        selected.value = to
    }

    fun upsertText(t: TextItem) {
        val p = _project.value
        val exists = p.texts.any { it.id == t.id }
        commit(p.copy(texts = if (exists) p.texts.map { if (it.id == t.id) t else it } else p.texts + t))
    }

    fun deleteText(id: String) {
        val p = _project.value
        commit(p.copy(texts = p.texts.filterNot { it.id == id }))
    }

    // ------------------------------------------------------------- smart tools (offline)

    suspend fun removeSilenceInternal(clipIds: List<String>) {
        for ((n, id) in clipIds.withIndex()) {
            val p = _project.value
            val idx = p.clips.indexOfFirst { it.id == id }
            if (idx < 0) continue
            val clip = p.clips[idx]
            if (!clip.hasAudio) continue
            busy.value = "מסיר שקטים (${n + 1}/${clipIds.size})…"
            val ranges = withContext(Dispatchers.IO) {
                Analyzer.removeSilenceRanges(ctx, clip) { busyProgress.value = it }
            }
            val pieces = ranges.mapIndexed { i, (s, e) -> clip.copy(id = if (i == 0) clip.id else newId(), startMs = s, endMs = e) }
            val cur = _project.value
            val ci = cur.clips.indexOfFirst { it.id == id }
            if (ci >= 0) commit(cur.copy(clips = cur.clips.toMutableList().also { it.removeAt(ci); it.addAll(ci, pieces) }))
        }
    }

    suspend fun splitScenesInternal(clipId: String) {
        val p = _project.value
        val clip = p.clips.firstOrNull { it.id == clipId } ?: return
        busy.value = "מזהה סצנות…"
        val cuts = withContext(Dispatchers.IO) { Analyzer.sceneCuts(ctx, clip) { busyProgress.value = it } }
        if (cuts.isEmpty()) { toast.value = "לא נמצאו מעברי סצנה"; return }
        val bounds = listOf(clip.startMs) + cuts + listOf(clip.endMs)
        val pieces = bounds.zipWithNext().mapIndexed { i, (s, e) -> clip.copy(id = if (i == 0) clip.id else newId(), startMs = s, endMs = e) }
        val cur = _project.value
        val ci = cur.clips.indexOfFirst { it.id == clipId }
        if (ci >= 0) commit(cur.copy(clips = cur.clips.toMutableList().also { it.removeAt(ci); it.addAll(ci, pieces) }))
        toast.value = "חולק ל-${pieces.size} סצנות"
    }

    suspend fun highlightsInternal(targetMs: Long) {
        val p = _project.value
        if (p.clips.isEmpty()) return
        busy.value = "בונה תקציר רגעים חזקים…"
        val picks = withContext(Dispatchers.IO) { Analyzer.highlights(ctx, p.clips, targetMs) { busyProgress.value = it } }
        if (picks.isEmpty()) { toast.value = "לא הצלחתי לנתח את הסרטונים"; return }
        val clips = picks.map { (ci, s, e) -> p.clips[ci].copy(id = newId(), startMs = s, endMs = e) }
        commit(_project.value.copy(clips = clips))
        toast.value = "נוצר תקציר של ${clips.size} קטעים"
    }

    private fun runTool(block: suspend () -> Unit) {
        if (busy.value != null) return
        viewModelScope.launch {
            try { block() } catch (e: Exception) { toast.value = "שגיאה: ${e.message}" }
            busy.value = null; busyProgress.value = 0f
        }
    }

    fun removeSilence(all: Boolean) = runTool {
        val p = _project.value
        val ids = if (all) p.clips.map { it.id } else listOfNotNull(p.clips.getOrNull(selected.value)?.id)
        removeSilenceInternal(ids)
    }

    fun splitScenes() = runTool { _project.value.clips.getOrNull(selected.value)?.let { splitScenesInternal(it.id) } }

    fun highlights(targetMs: Long) = runTool { highlightsInternal(targetMs) }

    // ------------------------------------------------------------- Claude

    fun askClaude(text: String) {
        if (text.isBlank() || aiBusy.value) return
        val key = apiKey.value
        chat.value = chat.value + ChatMsg(true, text)
        if (key.isBlank()) {
            chat.value = chat.value + ChatMsg(false, "כדי שאוכל לערוך בעצמי צריך מפתח API של Anthropic. לחץ על ⚙️ למעלה והדבק מפתח מ-console.anthropic.com. (מנוי Claude רגיל לא כולל גישת API.)")
            return
        }
        aiBusy.value = true
        viewModelScope.launch {
            try {
                val p = _project.value
                val frames = withContext(Dispatchers.IO) { collectFrames(p) }
                val reply = withContext(Dispatchers.IO) {
                    ClaudeClient(key, model.value).ask(chat.value.dropLast(1), EditTools.describe(p), frames, text)
                }
                var answer = reply.text.ifBlank { "בוצע." }
                val ops = reply.operations
                if (ops != null && ops.length() > 0) {
                    val (np, deferred, log) = EditTools.apply(_project.value, ops)
                    commit(np)
                    if (log.isNotEmpty()) answer += "\n" + log.joinToString("\n")
                    chat.value = chat.value + ChatMsg(false, answer)
                    // resolve indices to ids now, then run analysis actions
                    val resolved = deferred.map { d ->
                        when (d) {
                            is DeferredAction.RemoveSilence -> d to np.clips.getOrNull(d.clip)?.id
                            is DeferredAction.SplitScenes -> d to np.clips.getOrNull(d.clip)?.id
                            else -> d to null
                        }
                    }
                    val silenceIds = resolved.filter { it.first is DeferredAction.RemoveSilence }.mapNotNull { it.second }
                    if (silenceIds.isNotEmpty()) { removeSilenceInternal(silenceIds); busy.value = null }
                    resolved.filter { it.first is DeferredAction.SplitScenes }.mapNotNull { it.second }.forEach { splitScenesInternal(it); busy.value = null }
                    resolved.map { it.first }.filterIsInstance<DeferredAction.Highlights>().lastOrNull()?.let { highlightsInternal(it.targetMs); busy.value = null }
                    if (deferred.any { it is DeferredAction.Export }) startExport()
                } else {
                    chat.value = chat.value + ChatMsg(false, answer)
                }
            } catch (e: Exception) {
                chat.value = chat.value + ChatMsg(false, "⚠️ ${e.message ?: e.toString()}")
            } finally {
                aiBusy.value = false; busy.value = null; busyProgress.value = 0f
            }
        }
    }

    private fun collectFrames(p: Project): List<Pair<String, String>> {
        val out = mutableListOf<Pair<String, String>>()
        val perClip = when {
            p.clips.size <= 2 -> 4
            p.clips.size <= 4 -> 2
            else -> 1
        }
        for ((i, c) in p.clips.withIndex()) {
            if (out.size >= 14) break
            for (k in 0 until perClip) {
                val t = c.startMs + (c.trimmedMs * (k + 0.5) / perClip).toLong()
                val bmp = Analyzer.frame(ctx, Uri.parse(c.uri), t, 512) ?: continue
                out += "קליפ [$i] בזמן מקור ${"%.1f".format(t / 1000f)}ש':" to Analyzer.jpegBase64(bmp)
                bmp.recycle()
            }
        }
        return out
    }

    // ------------------------------------------------------------- export

    fun startExport() {
        val p = _project.value
        if (p.clips.isEmpty()) { toast.value = "אין קליפים לייצוא"; return }
        if (export.value.running) return
        export.value = ExportState(running = true)
        exporter.export(p,
            onProgress = { export.value = export.value.copy(progress = it) },
            onDone = { uri, err -> export.value = ExportState(running = false, progress = 100, resultUri = uri, error = err) })
    }

    fun cancelExport() { exporter.cancel(); export.value = ExportState() }
    fun dismissExport() { export.value = ExportState() }
}
