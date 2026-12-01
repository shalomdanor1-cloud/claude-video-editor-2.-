@file:OptIn(ExperimentalMaterial3Api::class)

package com.claude.videoeditor.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.filled.Image
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.vector.ImageVector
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

    Box(Modifier.fillMaxSize().background(C.Bg)) {
    AuroraBackground()
    Scaffold(
        containerColor = Color.Transparent,
        modifier = Modifier.systemBarsPadding(),
        floatingActionButton = {
            GradientButton("פרויקט חדש", onClick = { pick.launch(arrayOf("video/*", "image/*")) }, icon = Icons.Filled.Add, height = 56.dp,
                modifier = Modifier.shadow(18.dp, CircleShape, ambientColor = C.Pink, spotColor = C.Pink))
        },
    ) { pad ->
        LazyVerticalGrid(
            columns = GridCells.Adaptive(160.dp),
            contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = pad.calculateTopPadding() + 8.dp, bottom = 110.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
                        Box(Modifier.size(36.dp).clip(RoundedCornerShape(11.dp)).background(G.brand), contentAlignment = Alignment.Center) {
                            Icon(Icons.Filled.AutoAwesome, null, tint = Color.White, modifier = Modifier.size(20.dp))
                        }
                        Spacer(Modifier.width(10.dp))
                        Text("Claude Studio", fontSize = 19.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                        Box(Modifier.size(42.dp).glass(CircleShape).clickable { showSettings = true }, contentAlignment = Alignment.Center) {
                            Icon(Icons.Filled.Settings, "הגדרות", modifier = Modifier.size(20.dp))
                        }
                    }
                    Spacer(Modifier.height(26.dp))
                    Text("שלום 👋", fontSize = 16.sp, color = C.Muted)
                    GradientText("מה ניצור היום?", fontSize = 32.sp, weight = FontWeight.ExtraBold)
                    Spacer(Modifier.height(18.dp))
                    HeroCard(onNew = { pick.launch(arrayOf("video/*", "image/*")) }, onEmpty = { vm.createProject() })
                    Spacer(Modifier.height(18.dp))
                    QuickActions(
                        onVideo = { pick.launch(arrayOf("video/*")) },
                        onPhotos = { pick.launch(arrayOf("image/*")) },
                        onEmpty = { vm.createProject() },
                    )
                    Spacer(Modifier.height(26.dp))
                    if (projects.isNotEmpty()) Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("הפרויקטים שלי", fontWeight = FontWeight.Bold, fontSize = 20.sp, modifier = Modifier.weight(1f))
                        Text("${projects.size}", fontSize = 13.sp, color = C.Muted,
                            modifier = Modifier.glass(CircleShape).padding(horizontal = 12.dp, vertical = 4.dp))
                    }
                }
            }
            if (projects.isEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Column(Modifier.fillMaxWidth().padding(top = 24.dp).glass(RoundedCornerShape(24.dp)).padding(28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(Icons.Filled.Movie, null, tint = C.Muted, modifier = Modifier.size(48.dp))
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
private fun AuroraBackground() {
    val t = rememberInfiniteTransition(label = "aurora")
    val a by t.animateFloat(0f, 1f, infiniteRepeatable(tween(14000, easing = LinearEasing), RepeatMode.Reverse), label = "a")
    val b by t.animateFloat(0f, 1f, infiniteRepeatable(tween(19000, easing = LinearEasing), RepeatMode.Reverse), label = "b")
    Canvas(Modifier.fillMaxSize()) {
        val w = size.width; val h = size.height
        fun blob(cx: Float, cy: Float, r: Float, c: Color) =
            drawCircle(Brush.radialGradient(listOf(c, Color.Transparent), center = Offset(cx, cy), radius = r), r, Offset(cx, cy))
        blob(w * (0.15f + 0.25f * a), h * (0.08f + 0.06f * b), w * 0.75f, Color(0x55FF6A3D))
        blob(w * (0.9f - 0.3f * b), h * (0.22f + 0.05f * a), w * 0.7f, Color(0x45FF2E7E))
        blob(w * (0.5f + 0.2f * a), h * (0.45f - 0.08f * b), w * 0.9f, Color(0x308B5CF6))
    }
}

@Composable
private fun HeroCard(onNew: () -> Unit, onEmpty: () -> Unit) {
    val shape = RoundedCornerShape(28.dp)
    Box(
        Modifier.fillMaxWidth().clip(shape)
            .background(Brush.linearGradient(listOf(Color(0xFF2A1420), Color(0xFF1A1230), Color(0xFF101018))))
            .border(1.dp, G.glassBorder, shape)
            .padding(22.dp)
    ) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("✨ AI", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = Color.White,
                    modifier = Modifier.clip(CircleShape).background(G.brandH).padding(horizontal = 10.dp, vertical = 3.dp))
                Spacer(Modifier.width(8.dp))
                Text("עורך שמדבר איתך", fontSize = 12.sp, color = C.Muted)
            }
            Spacer(Modifier.height(12.dp))
            Text("סרטון מקצועי\nבכמה נגיעות", fontWeight = FontWeight.ExtraBold, fontSize = 26.sp, lineHeight = 30.sp)
            Spacer(Modifier.height(8.dp))
            Text("כתוביות אוטומטיות, מעברים, סטיקרים, סנכרון לביט – ו-Claude שעורך בשבילך בקול.",
                color = C.Muted, fontSize = 13.sp, lineHeight = 19.sp)
            Spacer(Modifier.height(18.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                GradientButton("התחל ליצור", onClick = onNew, icon = Icons.Filled.Add)
                Spacer(Modifier.width(10.dp))
                Row(Modifier.height(44.dp).glass(CircleShape).clickable(onClick = onEmpty).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.Mic, null, modifier = Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("פרויקט ריק", fontSize = 14.sp)
                }
            }
        }
    }
}

@Composable
private fun QuickActions(onVideo: () -> Unit, onPhotos: () -> Unit, onEmpty: () -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        QuickAction(Icons.Filled.Movie, "סרטון", Brush.linearGradient(listOf(Color(0xFFFF8A4C), Color(0xFFFF4F8B))), onVideo)
        QuickAction(Icons.Filled.Image, "תמונות", Brush.linearGradient(listOf(Color(0xFFFF4F8B), Color(0xFF8B5CF6))), onPhotos)
        QuickAction(Icons.Filled.Mic, "קריינות", Brush.linearGradient(listOf(Color(0xFF8B5CF6), Color(0xFF3B82F6))), onEmpty)
        QuickAction(Icons.Filled.AutoAwesome, "Claude", Brush.linearGradient(listOf(Color(0xFF22D3EE), Color(0xFF8B5CF6))), onEmpty)
    }
}

@Composable
private fun QuickAction(icon: ImageVector, label: String, brush: Brush, onClick: () -> Unit) {
    Column(Modifier.clip(RoundedCornerShape(18.dp)).clickable(onClick = onClick).padding(4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(64.dp).glass(RoundedCornerShape(22.dp)), contentAlignment = Alignment.Center) {
            Box(Modifier.size(40.dp).clip(RoundedCornerShape(14.dp)).background(brush), contentAlignment = Alignment.Center) {
                Icon(icon, null, tint = Color.White, modifier = Modifier.size(22.dp))
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(label, fontSize = 12.sp, color = C.OnSurface, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun ProjectCard(meta: ProjectMeta, onOpen: () -> Unit, onRename: () -> Unit, onDuplicate: () -> Unit, onDelete: () -> Unit) {
    val thumb by produceState<ImageBitmap?>(null, meta.thumb, meta.updatedAt) {
        value = withContext(Dispatchers.IO) { meta.thumb?.let { f -> try { BitmapFactory.decodeFile(f.absolutePath)?.asImageBitmap() } catch (e: Exception) { null } } }
    }
    var menu by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(24.dp)
    Box(Modifier.fillMaxWidth().aspectRatio(0.8f).clip(shape).background(C.Surface2).border(1.dp, G.glassBorder, shape).clickable(onClick = onOpen)) {
        thumb?.let { Image(it, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
            ?: Box(Modifier.fillMaxSize().background(Brush.linearGradient(listOf(Color(0xFF2A1420), Color(0xFF1A1230)))), contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.Movie, null, tint = C.Muted, modifier = Modifier.size(40.dp))
            }
        Box(Modifier.fillMaxWidth().fillMaxHeight(0.55f).align(Alignment.BottomCenter).background(G.scrim))
        Row(Modifier.fillMaxWidth().align(Alignment.TopCenter).padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(formatMs(meta.durationMs), fontSize = 11.sp, color = Color.White, fontWeight = FontWeight.Medium,
                modifier = Modifier.clip(CircleShape).background(Color(0x80000000)).padding(horizontal = 8.dp, vertical = 3.dp))
            Spacer(Modifier.weight(1f))
            Box {
                Box(Modifier.size(32.dp).clip(CircleShape).background(Color(0x80000000)).clickable { menu = true }, contentAlignment = Alignment.Center) {
                    Icon(Icons.Filled.MoreVert, "אפשרויות", tint = Color.White, modifier = Modifier.size(18.dp))
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text("שינוי שם") }, leadingIcon = { Icon(Icons.Filled.Edit, null) }, onClick = { menu = false; onRename() })
                    DropdownMenuItem(text = { Text("שכפול") }, leadingIcon = { Icon(Icons.Filled.ContentCopy, null) }, onClick = { menu = false; onDuplicate() })
                    DropdownMenuItem(text = { Text("מחיקה") }, leadingIcon = { Icon(Icons.Filled.Delete, null) }, onClick = { menu = false; onDelete() })
                }
            }
        }
        Column(Modifier.align(Alignment.BottomStart).padding(12.dp)) {
            Text(meta.name, fontWeight = FontWeight.Bold, fontSize = 15.sp, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                "${DateUtils.getRelativeTimeSpanString(meta.updatedAt, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS)} · ${meta.clipCount} קליפים",
                fontSize = 11.sp, color = Color(0xCCFFFFFF), maxLines = 1, textAlign = TextAlign.Start,
            )
            if (meta.aspect != "original") Text(meta.aspect, fontSize = 10.sp, color = Color.White,
                modifier = Modifier.padding(top = 4.dp).clip(CircleShape).background(Color(0x40FFFFFF)).padding(horizontal = 7.dp, vertical = 1.dp))
        }
    }
}
