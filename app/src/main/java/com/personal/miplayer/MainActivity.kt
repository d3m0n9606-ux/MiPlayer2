package com.personal.miplayer

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.text.format.Formatter
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import coil.ImageLoader
import coil.compose.AsyncImage
import coil.decode.VideoFrameDecoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

val Accent = Color(0xFF7C5CFF)
val Bg = Color(0xFF0E0E12)
val Surface1 = Color(0xFF17171E)
val Muted = Color(0xFF9A9AA8)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(primary = Accent, background = Bg, surface = Surface1)
            ) { LibraryScreen() }
        }
    }
}

// ---------- utilidades ----------

fun displayName(ctx: Context, uri: Uri): String {
    try {
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) {
                val n = it.getString(0)
                if (n != null) return n
            }
        }
    } catch (e: Exception) { /* ignorar */ }
    return uri.lastPathSegment?.substringAfterLast('/') ?: "Video"
}

fun formatTime(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    val h = s / 3600
    val m = (s % 3600) / 60
    val sec = s % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%02d:%02d".format(m, sec)
}

/** Abre un solo video (archivo elegido a mano o URL). */
fun playUri(ctx: Context, uri: Uri, title: String) {
    ctx.startActivity(Intent(ctx, PlayerActivity::class.java).apply {
        data = uri
        putExtra("title", title)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    })
}

/** Abre una lista de reproducción (para siguiente / anterior / auto-avance). */
fun playList(ctx: Context, list: List<VideoItem>, index: Int) {
    val start = maxOf(0, index - 100)
    val slice = list.subList(start, minOf(list.size, start + 200))
    ctx.startActivity(Intent(ctx, PlayerActivity::class.java).apply {
        data = list[index].uri
        putStringArrayListExtra("uris", ArrayList(slice.map { it.uri.toString() }))
        putStringArrayListExtra("titles", ArrayList(slice.map { it.title }))
        putExtra("index", index - start)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    })
}

data class FolderItem(val id: String, val name: String, val count: Int, val cover: VideoItem)

// ---------- pantalla principal ----------

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun LibraryScreen() {
    val ctx = LocalContext.current
    val prefs = remember { Prefs(ctx) }
    val perm = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_VIDEO
    else Manifest.permission.READ_EXTERNAL_STORAGE

    var granted by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(ctx, perm) == PackageManager.PERMISSION_GRANTED)
    }
    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it }
    val pickLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) playUri(ctx, uri, displayName(ctx, uri))
    }
    LaunchedEffect(Unit) { if (!granted) permLauncher.launch(perm) }

    var tick by remember { mutableIntStateOf(0) }
    var videos by remember { mutableStateOf<List<VideoItem>?>(null) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { tick++ }
    LaunchedEffect(granted, tick) {
        if (granted) videos = withContext(Dispatchers.IO) { VideoRepository.load(ctx) }
    }

    var tab by remember { mutableIntStateOf(0) }                 // 0 carpetas, 1 videos
    var openFolder by remember { mutableStateOf<FolderItem?>(null) }
    var searching by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var sortBy by remember { mutableIntStateOf(prefs.sortBy) }
    var asc by remember { mutableStateOf(prefs.ascending) }
    var grid by remember { mutableStateOf(prefs.grid) }
    var sortMenu by remember { mutableStateOf(false) }
    var moreMenu by remember { mutableStateOf(false) }
    var urlDialog by remember { mutableStateOf(false) }
    var urlText by remember { mutableStateOf("") }
    var info by remember { mutableStateOf<VideoItem?>(null) }

    val loader = remember { ImageLoader.Builder(ctx).components { add(VideoFrameDecoder.Factory()) }.build() }

    BackHandler(enabled = openFolder != null || searching) {
        if (searching) { searching = false; query = "" } else openFolder = null
    }

    val all = videos ?: emptyList()
    val scoped = if (tab == 0 && openFolder != null) all.filter { it.folderId == openFolder!!.id } else all
    val filtered = if (query.isBlank()) scoped else scoped.filter { it.title.contains(query, ignoreCase = true) }
    val cmp: Comparator<VideoItem> = when (sortBy) {
        1 -> compareBy<VideoItem> { it.title.lowercase() }
        2 -> compareBy<VideoItem> { it.durationMs }
        3 -> compareBy<VideoItem> { it.size }
        else -> compareBy<VideoItem> { it.dateAdded }
    }
    val sorted = filtered.sortedWith(if (asc) cmp else cmp.reversed())
    val folders = all.groupBy { it.folderId }
        .map { (id, l) -> FolderItem(id, l.first().folderName, l.size, l.first()) }
        .filter { query.isBlank() || it.name.contains(query, ignoreCase = true) }
        .sortedBy { it.name.lowercase() }
    val showFolders = tab == 0 && openFolder == null

    Scaffold(
        containerColor = Bg,
        topBar = {
            TopAppBar(
                navigationIcon = {
                    if (openFolder != null) {
                        IconButton(onClick = { openFolder = null }) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Atrás", tint = Color.White)
                        }
                    }
                },
                title = {
                    if (searching) {
                        TextField(
                            value = query, onValueChange = { query = it },
                            placeholder = { Text("Buscar…") }, singleLine = true,
                            colors = TextFieldDefaults.colors(
                                focusedContainerColor = Color.Transparent,
                                unfocusedContainerColor = Color.Transparent,
                                focusedIndicatorColor = Color.Transparent,
                                unfocusedIndicatorColor = Color.Transparent
                            )
                        )
                    } else {
                        Text(
                            openFolder?.name ?: if (tab == 0) "Carpetas" else "Videos",
                            fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Bg, titleContentColor = Color.White),
                actions = {
                    IconButton(onClick = { if (searching) { searching = false; query = "" } else searching = true }) {
                        Icon(if (searching) Icons.Rounded.Close else Icons.Rounded.Search, "Buscar", tint = Color.White)
                    }
                    Box {
                        IconButton(onClick = { sortMenu = true }) { Icon(Icons.Rounded.SwapVert, "Ordenar", tint = Color.White) }
                        DropdownMenu(expanded = sortMenu, onDismissRequest = { sortMenu = false }) {
                            listOf("Fecha", "Nombre", "Duración", "Tamaño").forEachIndexed { i, label ->
                                DropdownMenuItem(
                                    text = {
                                        Text(if (sortBy == i) "$label  ${if (asc) "↑" else "↓"}" else label,
                                            color = if (sortBy == i) Accent else Color.Unspecified)
                                    },
                                    onClick = {
                                        if (sortBy == i) asc = !asc else { sortBy = i; asc = (i == 1) }
                                        prefs.sortBy = sortBy; prefs.ascending = asc
                                        sortMenu = false
                                    }
                                )
                            }
                        }
                    }
                    Box {
                        IconButton(onClick = { moreMenu = true }) { Icon(Icons.Rounded.MoreVert, "Más", tint = Color.White) }
                        DropdownMenu(expanded = moreMenu, onDismissRequest = { moreMenu = false }) {
                            DropdownMenuItem(
                                text = { Text(if (grid) "Vista de lista" else "Vista de cuadrícula") },
                                onClick = { grid = !grid; prefs.grid = grid; moreMenu = false }
                            )
                            DropdownMenuItem(
                                text = { Text("Abrir archivo…") },
                                onClick = { moreMenu = false; pickLauncher.launch(arrayOf("*/*")) }
                            )
                            DropdownMenuItem(
                                text = { Text("Transmisión de red (URL)") },
                                onClick = { moreMenu = false; urlDialog = true }
                            )
                            DropdownMenuItem(text = { Text("Actualizar") }, onClick = { moreMenu = false; tick++ })
                        }
                    }
                }
            )
        },
        bottomBar = {
            NavigationBar(containerColor = Surface1) {
                NavigationBarItem(
                    selected = tab == 0, onClick = { tab = 0; openFolder = null },
                    icon = { Icon(Icons.Rounded.Folder, null) }, label = { Text("Carpetas") }
                )
                NavigationBarItem(
                    selected = tab == 1, onClick = { tab = 1; openFolder = null },
                    icon = { Icon(Icons.Rounded.VideoLibrary, null) }, label = { Text("Videos") }
                )
            }
        }
    ) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            when {
                !granted -> EmptyState("Necesito permiso para ver tus videos") {
                    Button(onClick = { permLauncher.launch(perm) }) { Text("Dar permiso") }
                }
                videos == null -> CircularProgressIndicator(Modifier.align(Alignment.Center), color = Accent)
                all.isEmpty() -> EmptyState("No se encontraron videos") {
                    Button(onClick = { pickLauncher.launch(arrayOf("*/*")) }) { Text("Buscar archivo") }
                }
                showFolders -> LazyColumn(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)) {
                    items(folders, key = { it.id }) { f ->
                        FolderRow(f, loader) { openFolder = f; query = ""; searching = false }
                    }
                }
                sorted.isEmpty() -> EmptyState("Sin resultados") {}
                grid -> LazyVerticalGrid(
                    columns = GridCells.Adaptive(170.dp),
                    contentPadding = PaddingValues(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    gridItems(sorted, key = { it.id }) { v ->
                        Column(
                            Modifier.clip(RoundedCornerShape(14.dp)).combinedClickable(
                                onClick = { playList(ctx, sorted, sorted.indexOf(v)) },
                                onLongClick = { info = v }
                            )
                        ) {
                            VideoThumb(v, loader, prefs, tick, Modifier.fillMaxWidth().aspectRatio(16f / 9f))
                            Text(v.title, color = Color.White, fontSize = 13.sp, maxLines = 2,
                                overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
                        }
                    }
                }
                else -> LazyColumn(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)) {
                    items(sorted, key = { it.id }) { v ->
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 6.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .combinedClickable(
                                    onClick = { playList(ctx, sorted, sorted.indexOf(v)) },
                                    onLongClick = { info = v }
                                ).padding(4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            VideoThumb(v, loader, prefs, tick, Modifier.width(128.dp).height(74.dp))
                            Spacer(Modifier.width(14.dp))
                            Column(Modifier.weight(1f)) {
                                Text(v.title, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Medium,
                                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Spacer(Modifier.height(4.dp))
                                val res = if (v.height > 0) "${v.width}×${v.height} · " else ""
                                Text(res + Formatter.formatShortFileSize(ctx, v.size), color = Muted, fontSize = 12.sp)
                            }
                        }
                    }
                }
            }
        }
    }

    if (urlDialog) {
        AlertDialog(
            onDismissRequest = { urlDialog = false },
            title = { Text("Transmisión de red") },
            text = {
                OutlinedTextField(
                    value = urlText, onValueChange = { urlText = it }, singleLine = true,
                    placeholder = { Text("http://… rtsp://…") }
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val u = urlText.trim()
                    if (u.contains("://")) { urlDialog = false; playUri(ctx, Uri.parse(u), u.substringAfterLast('/')) }
                }) { Text("Reproducir") }
            },
            dismissButton = { TextButton(onClick = { urlDialog = false }) { Text("Cancelar") } }
        )
    }

    info?.let { v ->
        AlertDialog(
            onDismissRequest = { info = null },
            title = { Text(v.title, maxLines = 3, overflow = TextOverflow.Ellipsis) },
            text = {
                Text(
                    "Duración: ${formatTime(v.durationMs)}\n" +
                        "Tamaño: ${Formatter.formatShortFileSize(ctx, v.size)}\n" +
                        (if (v.height > 0) "Resolución: ${v.width}×${v.height}\n" else "") +
                        "Carpeta: ${v.folderName}"
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val send = Intent(Intent.ACTION_SEND).apply {
                        type = "video/*"
                        putExtra(Intent.EXTRA_STREAM, v.uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    ctx.startActivity(Intent.createChooser(send, "Compartir"))
                    info = null
                }) { Text("Compartir") }
            },
            dismissButton = { TextButton(onClick = { info = null }) { Text("Cerrar") } }
        )
    }
}

// ---------- componentes ----------

@Composable
fun VideoThumb(v: VideoItem, loader: ImageLoader, prefs: Prefs, tick: Int, modifier: Modifier) {
    // 'tick' fuerza a releer el progreso guardado cuando vuelves del reproductor
    val len = prefs.len(v.uri).takeIf { tick >= 0 } ?: 0L
    val frac = if (len > 0) (prefs.pos(v.uri).toFloat() / len).coerceIn(0f, 1f) else 0f
    val isNew = !prefs.seen(v.uri) && (System.currentTimeMillis() / 1000 - v.dateAdded) < 7 * 86400

    Box(modifier.clip(RoundedCornerShape(12.dp)).background(Surface1)) {
        AsyncImage(
            model = v.uri, imageLoader = loader, contentDescription = null,
            contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()
        )
        Text(
            formatTime(v.durationMs), color = Color.White, fontSize = 11.sp,
            modifier = Modifier.align(Alignment.BottomEnd).padding(start = 6.dp, end = 6.dp, bottom = 8.dp)
                .background(Color(0xAA000000), RoundedCornerShape(6.dp))
                .padding(horizontal = 6.dp, vertical = 2.dp)
        )
        if (isNew) {
            Text(
                "NUEVO", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.align(Alignment.TopStart).padding(6.dp)
                    .background(Accent, RoundedCornerShape(6.dp))
                    .padding(horizontal = 6.dp, vertical = 2.dp)
            )
        }
        if (frac > 0f) {
            LinearProgressIndicator(
                progress = { frac },
                modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(3.dp),
                color = Accent, trackColor = Color(0x66000000)
            )
        }
    }
}

@Composable
fun FolderRow(f: FolderItem, loader: ImageLoader, onClick: () -> Unit) {
    val ctx = LocalContext.current
    Row(
        Modifier.fillMaxWidth().padding(vertical = 6.dp)
            .clip(RoundedCornerShape(14.dp))
            .combinedClickableSafe(onClick).padding(4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(64.dp).clip(RoundedCornerShape(12.dp)).background(Surface1)) {
            AsyncImage(
                model = f.cover.uri, imageLoader = loader, contentDescription = null,
                contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()
            )
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(f.name, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Medium, maxLines = 1,
                overflow = TextOverflow.Ellipsis)
            Text("${f.count} ${if (f.count == 1) "video" else "videos"}", color = Muted, fontSize = 12.sp)
        }
        Icon(Icons.Rounded.ChevronRight, null, tint = Muted)
    }
}

@OptIn(ExperimentalFoundationApi::class)
fun Modifier.combinedClickableSafe(onClick: () -> Unit): Modifier = this.combinedClickable(onClick = onClick)

@Composable
fun EmptyState(text: String, action: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(Icons.Rounded.VideoLibrary, null, tint = Accent, modifier = Modifier.size(56.dp))
        Spacer(Modifier.height(12.dp))
        Text(text, color = Color(0xFFB8B8C6))
        Spacer(Modifier.height(16.dp))
        action()
    }
}
