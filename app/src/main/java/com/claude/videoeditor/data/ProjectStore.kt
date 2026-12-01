package com.claude.videoeditor.data

import android.content.Context
import android.graphics.Bitmap
import com.claude.videoeditor.model.Project
import com.claude.videoeditor.model.newId
import org.json.JSONObject
import java.io.File

data class ProjectMeta(
    val id: String,
    val name: String,
    val updatedAt: Long,
    val durationMs: Long,
    val clipCount: Int,
    val aspect: String,
    val thumb: File?,
)

/** Stores every project as JSON in filesDir/projects/{id}.json (+ {id}.jpg thumbnail). Call off the main thread. */
class ProjectStore(context: Context) {
    private val root = context.filesDir
    private val dir = File(root, "projects").apply { mkdirs() }

    private fun file(id: String) = File(dir, "$id.json")
    fun thumbFile(id: String) = File(dir, "$id.jpg")

    /** Moves the legacy single project.json into the projects folder (once). */
    fun migrate() {
        val old = File(root, "project.json")
        if (!old.exists()) return
        try {
            val p = Project.fromJson(JSONObject(old.readText()))
            if (p.clips.isNotEmpty() || p.texts.isNotEmpty()) save(if (file(p.id).exists()) p.copy(id = newId()) else p)
        } catch (_: Exception) {
        }
        old.renameTo(File(root, "project.json.migrated"))
    }

    fun list(): List<ProjectMeta> = (dir.listFiles { f -> f.extension == "json" } ?: emptyArray())
        .mapNotNull { f ->
            try {
                val p = Project.fromJson(JSONObject(f.readText()))
                val id = f.nameWithoutExtension
                ProjectMeta(id, p.name, p.updatedAt, p.totalMs, p.clips.size, p.aspect, thumbFile(id).takeIf { it.exists() })
            } catch (e: Exception) {
                null
            }
        }
        .sortedByDescending { it.updatedAt }

    fun load(id: String): Project? = try {
        val f = file(id)
        if (f.exists()) Project.fromJson(JSONObject(f.readText())).copy(id = id) else null
    } catch (e: Exception) {
        null
    }

    @Synchronized
    fun save(p: Project) {
        val tmp = File(dir, "${p.id}.json.tmp")
        tmp.writeText(p.toJson().toString())
        val target = file(p.id)
        if (!tmp.renameTo(target)) {
            target.writeText(tmp.readText()); tmp.delete()
        }
    }

    fun saveThumb(id: String, bmp: Bitmap) {
        try {
            thumbFile(id).outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 80, it) }
        } catch (_: Exception) {
        }
    }

    fun delete(id: String) {
        file(id).delete(); thumbFile(id).delete()
    }

    fun duplicate(id: String, newName: String): Project? {
        val p = load(id) ?: return null
        val copy = p.copy(id = newId(), name = newName, updatedAt = System.currentTimeMillis())
        save(copy)
        thumbFile(id).takeIf { it.exists() }?.copyTo(thumbFile(copy.id), overwrite = true)
        return copy
    }
}
