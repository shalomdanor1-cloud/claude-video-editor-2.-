@file:OptIn(ExperimentalMaterial3Api::class)

package com.claude.videoeditor.ui

import android.graphics.BitmapFactory
import android.text.format.DateUtils
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.claude.videoeditor.EditorViewModel
import com.claude.videoeditor.data.ProjectMeta
import com.claude.videoeditor.model.formatMs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun HomeScreen(vm: EditorViewModel) {
    val projects by vm.projects.collectAsStateWithLifecycle()
    var showSettings by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<ProjectMeta?>(null) }
    var deleting by remember { mutableStateOf<ProjectMeta?>(null) }

    LaunchedEffect(Unit) { vm.refreshProjects() }

    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) vm.createProject(uris)
    }

    Scaffold(
        containerColor = C.Bg,
        modifier = Modifier.systemBarsPadding(),
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = { pick.launch(arrayOf("video/*", "image/*")) },
                containerColor = C.Accent, contentColor = Color.White,
                icon = { Icon(Icons.Filled.Add, null) },
                text = { Text("פרויקט חדש", fontWeight = FontWeight.Bold) },
            )
        },
    ) { pad ->
        LazyVerticalGrid(
            columns = GridCells.Adaptive(160.dp),
            contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = pad.calculateTopPadding() + 8.dp, bottom = 96.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.AutoAwesome, null, tint = C.Accent, modifier = Modifier.size(26.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Claude Studio", fontSize = 24.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                        IconButton(onClick = { showSettings = true }) { Icon(Icons.Filled.Settings, "הגדרות") }
                    }
                    Spacer(Modifier.height(12.dp))
                    HeroCard(onNew = { pick.launch(arrayOf("video/*", "image/*")) }, onEmpty = { vm.createProject() })
                    Spacer(Modifier.height(16.dp))
                    if (projects.isNotEmpty()) Text("הפרויקטים שלי (${projects.size})", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                }
            }
            if (projects.isEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Column(Modifier.fillMaxWidth().padding(top = 32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(Icons.Filled.Movie, null, tint = C.Muted, modifier = Modifier.size(56.dp))
                        Spacer(Modifier.height(8.dp))
                        Text("עדיין אין פרויקטים", color = C.Muted)
                        Text("לחץ על \"פרויקט חדש\" ובחר סרטונים ותמונות", color = C.Muted, fontSize = 13.sp)
                    }
                }
            }
            items(projects, key = { it.id }) { meta ->
                ProjectCard(meta,
                    onOpen = { vm.openProject(meta.id) },
                    onRename = { renaming = meta },
                    onDuplicate = { vm.duplicateProject(meta.id) },
                    onDelete = { deleting = meta })
            }
        }
    }

    renaming?.let { meta ->
        var name by remember(meta.id) { mutableStateOf(meta.name) }
        AlertDialog(
            onDismissRequest = { renaming = null },
            title = { Text("שינוי שם") },
            text = { OutlinedTextField(value = name, onValueChange = { name = it }, singleLine = true) },
            confirmButton = { TextButton(onClick = { vm.renameProject(meta.id, name); renaming = null }) { Text("שמור") } },
            dismissButton = { TextButton(onClick = { renaming = null }) { Text("ביטול") } },
        )
    }
    deleting?.let { meta ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("למחוק את \"${meta.name}\"?") },
            text = { Text("הפרויקט יימחק לצמיתות. קובצי המדיה המקוריים בגלריה לא יימחקו.") },
            confirmButton = { TextButton(onClick = { vm.deleteProject(meta.id); deleting = null }) { Text("מחק", color = Color(0xFFFF6B6B)) } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("ביטול") } },
        )
    }
    if (showSettings) SettingsDialog(vm) { showSettings = false }
}

@Composable
private fun HeroCard(onNew: () -> Unit, onEmpty: () -> Unit) {
    Box(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp))
            .background(Brush.linearGradient(listOf(Color(0xFF3B2219), Color(0xFF1E1A24))))
            .padding(18.dp)
    ) {
        Column {
            Text("עורך וידאו מקצועי שמדבר איתך", fontWeight = FontWeight.Bold, fontSize = 18.sp)
            Spacer(Modifier.height(6.dp))
            Text("ציר זמן מרובה ערוצים, כתוביות אוטומטיות, קריינות, סטיקרים, פילטרים, סנכרון לביט – ו-Claude שעורך בשבילך בקול.",
                color = C.Muted, fontSize = 13.sp)
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onNew) { Icon(Icons.Filled.Add, null); Spacer(Modifier.width(4.dp)); Text("בחר מדיה") }
                TextButton(onClick = onEmpty) { Icon(Icons.Filled.Mic, null, modifier = Modifier.size(18.dp)); Spacer(Modifier.width(4.dp)); Text("פרויקט ריק") }
            }
        }
    }
}

@Composable
private fun ProjectCard(meta: ProjectMeta, onOpen: () -> Unit, onRename: () -> Unit, onDuplicate: () -> Unit, onDelete: () -> Unit) {
    val thumb by produceState<ImageBitmap?>(null, meta.thumb, meta.updatedAt) {
        value = withContext(Dispatchers.IO) { meta.thumb?.let { f -> try { BitmapFactory.decodeFile(f.absolutePath)?.asImageBitmap() } catch (e: Exception) { null } } }
    }
    var menu by remember { mutableStateOf(false) }
    Column(Modifier.clip(RoundedCornerShape(14.dp)).background(C.Surface).clickable(onClick = onOpen)) {
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 10f).background(C.Surface2)) {
            thumb?.let { Image(it, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
                ?: Icon(Icons.Filled.Movie, null, tint = C.Muted, modifier = Modifier.align(Alignment.Center).size(36.dp))
            Text(formatMs(meta.durationMs), fontSize = 11.sp, color = Color.White,
                modifier = Modifier.align(Alignment.BottomStart).padding(6.dp).clip(RoundedCornerShape(4.dp)).background(Color(0x99000000)).padding(horizontal = 5.dp, vertical = 1.dp))
            Text(meta.aspect.let { if (it == "original") "" else it }, fontSize = 10.sp, color = Color.White,
                modifier = Modifier.align(Alignment.TopStart).padding(6.dp))
        }
        Row(Modifier.fillMaxWidth().padding(start = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                Text(meta.name, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    "${DateUtils.getRelativeTimeSpanString(meta.updatedAt, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS)} · ${meta.clipCount} קליפים",
                    fontSize = 11.sp, color = C.Muted, maxLines = 1, textAlign = TextAlign.Start,
                )
            }
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, "אפשרויות") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text("שינוי שם") }, leadingIcon = { Icon(Icons.Filled.Edit, null) }, onClick = { menu = false; onRename() })
                    DropdownMenuItem(text = { Text("שכפול") }, leadingIcon = { Icon(Icons.Filled.ContentCopy, null) }, onClick = { menu = false; onDuplicate() })
                    DropdownMenuItem(text = { Text("מחיקה") }, leadingIcon = { Icon(Icons.Filled.Delete, null) }, onClick = { menu = false; onDelete() })
                }
            }
        }
    }
}
