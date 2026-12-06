package com.personal.miplayer

import android.app.PictureInPictureParams
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.Settings
import android.util.Rational
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlinx.coroutines.delay
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.util.VLCVideoLayout
import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

class PlayerActivity : ComponentActivity() {
    lateinit var prefs: Prefs
    lateinit var player: MediaPlayer
    private lateinit var vlc: LibVLC
    private var ready = false
    private var attached = false
    private var pfd: ParcelFileDescriptor? = null
    private var uris: List<Uri> = emptyList()
    private var names: List<String> = emptyList()
    private var swFallbackTried = false
    private var landscape = true

    var index by mutableIntStateOf(0)
    var videoTitle by mutableStateOf("")
    var hw by mutableStateOf(true)
    var repeatMode by mutableIntStateOf(0)          // 0 no repetir, 1 repetir uno, 2 repetir todo
    var inPip by mutableStateOf(false)
    var sleepAt by mutableLongStateOf(0L)

    val hasPrev get() = index > 0
    val hasNext get() = index < uris.size - 1

    private val subPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) addSubtitle(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)

        val list = intent.getStringArrayListExtra("uris")
        val data = intent.data
        var start = 0
        if (list != null && list.isNotEmpty()) {
            uris = list.map { Uri.parse(it) }
            names = intent.getStringArrayListExtra("titles") ?: uris.map { displayName(this, it) }
            start = intent.getIntExtra("index", 0).coerceIn(0, uris.size - 1)
        } else if (data != null) {
            uris = listOf(data)
            names = listOf(intent.getStringExtra("title") ?: displayName(this, data))
        } else {
            finish(); return
        }

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }

        hw = prefs.hwDecoder
        vlc = LibVLC(this, arrayListOf("--no-drop-late-frames", "--no-skip-frames"))
        player = MediaPlayer(vlc)
        ready = true
        player.setEventListener(MediaPlayer.EventListener { ev ->
            when (ev.type) {
                MediaPlayer.Event.EndReached -> window.decorView.post { onEnded() }
                MediaPlayer.Event.EncounteredError -> window.decorView.post { onError() }
            }
        })

        load(start)

        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = Accent)) { PlayerScreen(this) }
        }
    }

    // ---------- carga / navegación ----------

    fun load(i: Int, startMs: Long = -1L) {
        saveProgress()
        index = i
        videoTitle = names.getOrElse(i) { "Video" }
        val uri = uris[i]
        val old = pfd
        pfd = null

        val scheme = uri.scheme?.lowercase() ?: ""
        val remote = scheme in setOf("http", "https", "rtsp", "rtmp", "mms", "udp", "rtp")
        val media: Media = if (remote) {
            Media(vlc, uri)
        } else {
            pfd = try { contentResolver.openFileDescriptor(uri, "r") } catch (e: Exception) { null }
            val p = pfd
            if (p != null) Media(vlc, p.fileDescriptor) else Media(vlc, uri)
        }
        media.setHWDecoderEnabled(hw, false)
        val resume = if (startMs >= 0) startMs else prefs.pos(uri)
        if (resume > 3000) {
            media.addOption(":start-time=" + String.format(Locale.US, "%.2f", resume / 1000.0))
        }
        player.setMedia(media)
        media.release()
        if (attached) player.play()
        old?.close()
    }

    fun next() { if (hasNext) load(index + 1) }
    fun prev() { if (hasPrev) load(index - 1) }

    private fun onEnded() {
        when {
            repeatMode == 1 -> load(index, 0L)
            hasNext -> load(index + 1)
            repeatMode == 2 -> load(0, 0L)
            else -> {
                prefs.savePos(uris[index], 0L, player.length)
                finish()
            }
        }
    }

    private fun onError() {
        if (hw && !swFallbackTried) {
            swFallbackTried = true
            hw = false
            Toast.makeText(this, "Reintentando con decodificador por software", Toast.LENGTH_SHORT).show()
            load(index)
        } else {
            Toast.makeText(this, "No se pudo reproducir este archivo", Toast.LENGTH_LONG).show()
        }
    }

    fun setDecoder(useHw: Boolean) {
        hw = useHw
        prefs.hwDecoder = useHw
        load(index, player.time)
    }

    private fun saveProgress() {
        if (!ready || uris.isEmpty()) return
        val len = player.length
        val pos = player.time
        if (len > 0 && pos >= 0) {
            prefs.savePos(uris[index], if (pos > len - 5000) 0L else pos, len)
        }
    }

    // ---------- vistas ----------

    fun attach(layout: VLCVideoLayout) {
        player.attachViews(layout, null, false, false)
        player.setVideoScale(MediaPlayer.ScaleType.SURFACE_BEST_FIT)
        attached = true
        player.play()
    }

    fun detach() {
        attached = false
        player.detachViews()
    }

    fun toggleOrientation() {
        landscape = !landscape
        requestedOrientation = if (landscape) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        else ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
    }

    // ---------- subtítulos externos ----------

    fun pickSubtitle() { subPicker.launch(arrayOf("*/*")) }

    private fun addSubtitle(uri: Uri) {
        try {
            val ext = (uri.lastPathSegment ?: "").substringAfterLast('.', "srt").lowercase()
                .takeIf { it in setOf("srt", "ass", "ssa", "vtt", "sub", "smi") } ?: "srt"
            val f = File(cacheDir, "sub_${System.currentTimeMillis()}.$ext")
            contentResolver.openInputStream(uri)?.use { input -> f.outputStream().use { input.copyTo(it) } }
            // 0 = tipo "subtítulo" en libvlc
            player.addSlave(0, Uri.fromFile(f), true)
            Toast.makeText(this, "Subtítulos cargados", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(this, "No se pudo cargar el subtítulo", Toast.LENGTH_SHORT).show()
        }
    }

    // ---------- Picture in Picture ----------

    fun enterPip() {
        if (Build.VERSION.SDK_INT >= 26) {
            try {
                enterPictureInPictureMode(
                    PictureInPictureParams.Builder().setAspectRatio(Rational(16, 9)).build()
                )
            } catch (e: Exception) { /* no disponible */ }
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (ready && player.isPlaying) enterPip()
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        inPip = isInPictureInPictureMode
    }

    // ---------- ciclo de vida ----------

    override fun onStop() {
        super.onStop()
        if (ready) {
            saveProgress()
            if (!isInPictureInPictureMode) player.pause()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        val lp = window.attributes
        lp.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        window.attributes = lp
        if (ready) {
            saveProgress()
            player.setEventListener(null)
            player.stop()
            player.release()
            vlc.release()
            pfd?.close()
        }
    }
}

enum class Panel { NONE, AUDIO, SUBS, SPEED, SLEEP }

@Composable
fun PlayerScreen(a: PlayerActivity) {
    val player = a.player
    val ctx = LocalContext.current
    val audio = remember { ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    val aspects = remember {
        listOf(
            "Ajustar" to MediaPlayer.ScaleType.SURFACE_BEST_FIT,
            "Zoom (recortar)" to MediaPlayer.ScaleType.SURFACE_FIT_SCREEN,
            "Estirar" to MediaPlayer.ScaleType.SURFACE_FILL,
            "16:9" to MediaPlayer.ScaleType.SURFACE_16_9,
            "4:3" to MediaPlayer.ScaleType.SURFACE_4_3,
            "Original" to MediaPlayer.ScaleType.SURFACE_ORIGINAL
        )
    }
    val speeds = remember { listOf(0.25f, 0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f, 3f, 4f) }

    var showControls by remember { mutableStateOf(true) }
    var touch by remember { mutableIntStateOf(0) }
    var locked by remember { mutableStateOf(false) }
    var playing by remember { mutableStateOf(true) }
    var position by remember { mutableLongStateOf(0L) }
    var duration by remember { mutableLongStateOf(0L) }
    var dragging by remember { mutableStateOf(false) }
    var dragValue by remember { mutableFloatStateOf(0f) }
    var aspect by remember { mutableIntStateOf(0) }
    var speed by remember { mutableFloatStateOf(1f) }
    var hud by remember { mutableStateOf<String?>(null) }
    var hudTick by remember { mutableIntStateOf(0) }
    var panel by remember { mutableStateOf(Panel.NONE) }
    var menu by remember { mutableStateOf(false) }
    var multi by remember { mutableStateOf(false) }
    var audioDelay by remember { mutableLongStateOf(0L) }
    var subDelay by remember { mutableLongStateOf(0L) }
    var brightness by remember {
        mutableFloatStateOf(
            try {
                Settings.System.getInt(ctx.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128) / 255f
            } catch (e: Exception) { 0.5f }
        )
    }

    val showHud: (String) -> Unit = { hud = it; hudTick++ }

    fun setAspect(i: Int) {
        aspect = i
        player.setVideoScale(aspects[i].second)
        showHud(aspects[i].first)
    }

    fun seekBy(delta: Long) {
        val len = player.length
        if (len <= 0) return
        player.setTime((player.time + delta).coerceIn(0L, len))
        showHud(if (delta > 0) "+10 s" else "-10 s")
        touch++
    }

    LaunchedEffect(Unit) {
        while (true) {
            if (!dragging) position = player.time
            duration = player.length
            playing = player.isPlaying
            if (playing && abs(player.rate - speed) > 0.01f) player.setRate(speed)
            delay(300)
        }
    }
    LaunchedEffect(showControls, playing, touch, panel, menu) {
        if (showControls && playing && panel == Panel.NONE && !menu) {
            delay(3500)
            showControls = false
        }
    }
    LaunchedEffect(hudTick) { if (hud != null) { delay(900); hud = null } }
    LaunchedEffect(a.sleepAt) {
        if (a.sleepAt > 0L) {
            while (System.currentTimeMillis() < a.sleepAt) delay(1000)
            player.pause()
            a.sleepAt = 0L
            showHud("Temporizador: en pausa")
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .pointerInput(locked) {
                detectTapGestures(
                    onTap = { showControls = !showControls; touch++ },
                    onDoubleTap = { o ->
                        if (!locked) seekBy(if (o.x < size.width / 2f) -10_000L else 10_000L)
                    }
                )
            }
            .pointerInput(locked) {
                if (locked) return@pointerInput
                // 0 sin decidir, 1 avanzar/retroceder, 2 brillo, 3 volumen
                var mode = 0
                var startX = 0f
                var acc = 0f
                var startPos = 0L
                var target = 0L
                var vol = 0f
                detectDragGestures(
                    onDragStart = { o -> mode = 0; startX = o.x; acc = 0f },
                    onDragEnd = {
                        if (mode == 1) { player.setTime(target); position = target }
                        mode = 0
                    },
                    onDragCancel = { mode = 0 },
                    onDrag = { change, d ->
                        if (!multi) {
                            change.consume()
                            if (mode == 0) {
                                mode = if (abs(d.x) > abs(d.y)) 1
                                else if (startX < size.width / 2f) 2 else 3
                                if (mode == 1) startPos = player.time
                                if (mode == 3) vol = audio.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat()
                            }
                            when (mode) {
                                1 -> {
                                    acc += d.x
                                    val delta = (acc / size.width * 120_000f).toLong()
                                    target = (startPos + delta).coerceIn(0L, maxOf(player.length, 0L))
                                    showHud(
                                        formatTime(target) + "  (" + (if (delta >= 0) "+" else "-") +
                                            formatTime(abs(delta)) + ")"
                                    )
                                }
                                2 -> {
                                    brightness = (brightness - d.y / size.height * 1.3f).coerceIn(0.02f, 1f)
                                    val lp = a.window.attributes
                                    lp.screenBrightness = brightness
                                    a.window.attributes = lp
                                    showHud("Brillo  " + (brightness * 100).roundToInt() + "%")
                                }
                                3 -> {
                                    val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).toFloat()
                                    vol = (vol - d.y / size.height * max * 1.3f).coerceIn(0f, max)
                                    audio.setStreamVolume(AudioManager.STREAM_MUSIC, vol.roundToInt(), 0)
                                    showHud("Volumen  " + (vol / max * 100).roundToInt() + "%")
                                }
                            }
                        }
                    }
                )
            }
            .pointerInput(locked) {
                if (locked) return@pointerInput
                // Pellizcar: abrir = zoom (recortar), cerrar = ajustar
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    var zoom = 1f
                    do {
                        val ev = awaitPointerEvent()
                        if (ev.changes.size >= 2) {
                            multi = true
                            zoom *= ev.calculateZoom()
                        }
                    } while (ev.changes.any { it.pressed })
                    multi = false
                    if (zoom > 1.2f) setAspect(1) else if (zoom < 0.8f) setAspect(0)
                }
            }
    ) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { c -> VLCVideoLayout(c).also { a.attach(it) } }
        )
        DisposableEffect(Unit) { onDispose { a.detach() } }

        hud?.let {
            Text(
                it, color = Color.White, fontSize = 20.sp,
                modifier = Modifier.align(Alignment.Center)
                    .background(Color(0x99000000), RoundedCornerShape(24.dp))
                    .padding(horizontal = 20.dp, vertical = 10.dp)
            )
        }

        // --- modo bloqueado ---
        if (locked && !a.inPip) {
            AnimatedVisibility(
                showControls, enter = fadeIn(), exit = fadeOut(),
                modifier = Modifier.align(Alignment.CenterStart).padding(start = 24.dp)
            ) {
                IconButton(
                    onClick = { locked = false; touch++ },
                    modifier = Modifier.size(56.dp).clip(CircleShape).background(Color(0x99000000))
                ) { Icon(Icons.Rounded.LockOpen, "Desbloquear", tint = Color.White) }
            }
        }

        // --- controles ---
        AnimatedVisibility(showControls && !locked && !a.inPip, enter = fadeIn(), exit = fadeOut()) {
            Box(Modifier.fillMaxSize()) {
                Box(
                    Modifier.fillMaxWidth().height(110.dp).align(Alignment.TopCenter)
                        .background(Brush.verticalGradient(listOf(Color(0xCC000000), Color.Transparent)))
                )
                Box(
                    Modifier.fillMaxWidth().height(170.dp).align(Alignment.BottomCenter)
                        .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xDD000000))))
                )

                // Barra superior
                Row(
                    Modifier.fillMaxWidth().align(Alignment.TopCenter)
                        .statusBarsPadding().padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = { a.finish() }) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Volver", tint = Color.White)
                    }
                    Text(a.videoTitle, color = Color.White, fontSize = 16.sp, maxLines = 1, modifier = Modifier.weight(1f))
                    IconButton(onClick = { panel = Panel.SUBS }) {
                        Icon(Icons.Rounded.Subtitles, "Subtítulos", tint = Color.White)
                    }
                    IconButton(onClick = { panel = Panel.AUDIO }) {
                        Icon(Icons.Rounded.Audiotrack, "Audio", tint = Color.White)
                    }
                    Box {
                        IconButton(onClick = { menu = true }) {
                            Icon(Icons.Rounded.MoreVert, "Más", tint = Color.White)
                        }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            DropdownMenuItem(
                                text = { Text("Velocidad (" + speed + "x)") },
                                onClick = { menu = false; panel = Panel.SPEED }
                            )
                            DropdownMenuItem(
                                text = { Text("Temporizador de apagado") },
                                onClick = { menu = false; panel = Panel.SLEEP }
                            )
                            DropdownMenuItem(
                                text = { Text("Decodificador: " + if (a.hw) "HW (hardware)" else "SW (software)") },
                                onClick = { menu = false; a.setDecoder(!a.hw) }
                            )
                            DropdownMenuItem(
                                text = { Text("Picture-in-picture") },
                                onClick = { menu = false; a.enterPip() }
                            )
                        }
                    }
                }

                // Controles centrales: anterior | -10 | play/pausa | +10 | siguiente
                Row(
                    Modifier.align(Alignment.Center),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    IconButton(onClick = { a.prev(); touch++ }, enabled = a.hasPrev, modifier = Modifier.size(52.dp)) {
                        Icon(Icons.Rounded.SkipPrevious, "Anterior", tint = Color.White,
                            modifier = Modifier.size(34.dp).alpha(if (a.hasPrev) 1f else 0.35f))
                    }
                    IconButton(onClick = { seekBy(-10_000L) }, modifier = Modifier.size(56.dp)) {
                        Icon(Icons.Rounded.Replay10, "Retroceder 10 s", tint = Color.White, modifier = Modifier.size(38.dp))
                    }
                    Box(
                        Modifier.size(72.dp).clip(CircleShape).background(Accent),
                        contentAlignment = Alignment.Center
                    ) {
                        IconButton(
                            onClick = {
                                if (player.isPlaying) player.pause() else player.play()
                                playing = player.isPlaying
                                touch++
                            },
                            modifier = Modifier.fillMaxSize()
                        ) {
                            Icon(
                                if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                if (playing) "Pausar" else "Reproducir",
                                tint = Color.White, modifier = Modifier.size(42.dp)
                            )
                        }
                    }
                    IconButton(onClick = { seekBy(10_000L) }, modifier = Modifier.size(56.dp)) {
                        Icon(Icons.Rounded.Forward10, "Avanzar 10 s", tint = Color.White, modifier = Modifier.size(38.dp))
                    }
                    IconButton(onClick = { a.next(); touch++ }, enabled = a.hasNext, modifier = Modifier.size(52.dp)) {
                        Icon(Icons.Rounded.SkipNext, "Siguiente", tint = Color.White,
                            modifier = Modifier.size(34.dp).alpha(if (a.hasNext) 1f else 0.35f))
                    }
                }

                // Barra inferior: progreso + botones
                Column(
                    Modifier.fillMaxWidth().align(Alignment.BottomCenter)
                        .navigationBarsPadding().padding(horizontal = 20.dp, vertical = 6.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val shown = if (dragging) (dragValue * duration).toLong() else position
                        Text(formatTime(shown), color = Color.White, fontSize = 12.sp)
                        Slider(
                            value = if (dragging) dragValue
                            else if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f,
                            onValueChange = { dragging = true; dragValue = it; touch++ },
                            onValueChangeFinished = {
                                player.setTime((dragValue * duration).toLong())
                                position = (dragValue * duration).toLong()
                                dragging = false
                            },
                            modifier = Modifier.weight(1f).padding(horizontal = 10.dp),
                            colors = SliderDefaults.colors(
                                thumbColor = Accent, activeTrackColor = Accent,
                                inactiveTrackColor = Color(0x55FFFFFF)
                            )
                        )
                        Text(formatTime(duration), color = Color.White, fontSize = 12.sp)
                    }
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        IconButton(onClick = { locked = true; showControls = false }) {
                            Icon(Icons.Rounded.Lock, "Bloquear", tint = Color.White)
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                speed.toString() + "x", color = Color.White, fontSize = 14.sp,
                                modifier = Modifier.clip(RoundedCornerShape(8.dp))
                                    .clickable { panel = Panel.SPEED }
                                    .padding(horizontal = 10.dp, vertical = 6.dp)
                            )
                            IconButton(onClick = { setAspect((aspect + 1) % aspects.size); touch++ }) {
                                Icon(Icons.Rounded.AspectRatio, "Relación de aspecto", tint = Color.White)
                            }
                            IconButton(onClick = {
                                a.repeatMode = (a.repeatMode + 1) % 3
                                showHud(
                                    when (a.repeatMode) {
                                        1 -> "Repetir este video"
                                        2 -> "Repetir todo"
                                        else -> "No repetir"
                                    }
                                )
                                touch++
                            }) {
                                Icon(
                                    if (a.repeatMode == 1) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat,
                                    "Repetir", tint = if (a.repeatMode == 0) Color(0x88FFFFFF) else Accent
                                )
                            }
                            IconButton(onClick = { a.toggleOrientation(); touch++ }) {
                                Icon(Icons.Rounded.ScreenRotation, "Rotar", tint = Color.White)
                            }
                            IconButton(onClick = { a.enterPip() }) {
                                Icon(Icons.Rounded.PictureInPictureAlt, "Picture-in-picture", tint = Color.White)
                            }
                        }
                    }
                }
            }
        }
    }

    // ---------- paneles ----------
    val close: () -> Unit = { panel = Panel.NONE; touch++ }
    when (panel) {
        Panel.AUDIO -> {
            val tracks = player.getAudioTracks()?.toList() ?: emptyList()
            val cur = player.getAudioTrack()
            ChoiceDialog(
                "Pista de audio",
                tracks.map { if (it.id == -1) "Desactivar" else it.name },
                tracks.indexOfFirst { it.id == cur },
                onPick = { i -> player.setAudioTrack(tracks[i].id); close() },
                onDismiss = close
            ) {
                DelayRow("Retraso de audio", audioDelay) { v ->
                    audioDelay = v; player.setAudioDelay(v * 1000L)
                }
            }
        }
        Panel.SUBS -> {
            val tracks = player.getSpuTracks()?.toList() ?: emptyList()
            val cur = player.getSpuTrack()
            ChoiceDialog(
                "Subtítulos",
                tracks.map { if (it.id == -1) "Desactivar" else it.name },
                tracks.indexOfFirst { it.id == cur },
                onPick = { i -> player.setSpuTrack(tracks[i].id); close() },
                onDismiss = close
            ) {
                TextButton(onClick = { close(); a.pickSubtitle() }) { Text("Cargar archivo de subtítulos…") }
                DelayRow("Retraso de subtítulos", subDelay) { v ->
                    subDelay = v; player.setSpuDelay(v * 1000L)
                }
            }
        }
        Panel.SPEED -> {
            ChoiceDialog(
                "Velocidad de reproducción",
                speeds.map { it.toString() + "x" },
                speeds.indexOfFirst { abs(it - speed) < 0.01f },
                onPick = { i -> speed = speeds[i]; player.setRate(speed); close() },
                onDismiss = close
            ) {}
        }
        Panel.SLEEP -> {
            val mins = listOf(0, 15, 30, 45, 60, 90)
            ChoiceDialog(
                "Temporizador de apagado",
                mins.map { if (it == 0) "Desactivado" else "$it minutos" },
                -1,
                onPick = { i ->
                    val m = mins[i]
                    a.sleepAt = if (m == 0) 0L else System.currentTimeMillis() + m * 60_000L
                    showHud(if (m == 0) "Temporizador desactivado" else "Se pausará en $m min")
                    close()
                },
                onDismiss = close
            ) {}
        }
        Panel.NONE -> {}
    }
}

@Composable
fun ChoiceDialog(
    title: String,
    options: List<String>,
    selected: Int,
    onPick: (Int) -> Unit,
    onDismiss: () -> Unit,
    extra: @Composable () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (options.isEmpty()) {
                    Text("No hay pistas disponibles", color = Muted)
                }
                options.forEachIndexed { i, o ->
                    Row(
                        Modifier.fillMaxWidth().clickable { onPick(i) },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(selected = i == selected, onClick = { onPick(i) })
                        Text(o)
                    }
                }
                extra()
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Cerrar") } }
    )
}

@Composable
fun DelayRow(label: String, valueMs: Long, onChange: (Long) -> Unit) {
    Column(Modifier.padding(top = 12.dp)) {
        Text(label, fontSize = 13.sp, color = Muted)
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { onChange(valueMs - 100) }) { Text("-100 ms") }
            Text("$valueMs ms", modifier = Modifier.weight(1f), textAlign = TextAlign.Center)
            TextButton(onClick = { onChange(valueMs + 100) }) { Text("+100 ms") }
        }
    }
}
