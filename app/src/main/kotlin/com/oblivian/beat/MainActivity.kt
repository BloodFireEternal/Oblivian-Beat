package com.oblivian.beat

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.size
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.changedToDown
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.oblivian.beat.analysis.Analysis
import com.oblivian.beat.analysis.Analyzer
import com.oblivian.beat.analysis.Difficulty
import com.oblivian.beat.analysis.DifficultyFilter
import com.oblivian.beat.analysis.Note
import com.oblivian.beat.analysis.Separator
import com.oblivian.beat.analysis.Target
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.sin
import kotlin.random.Random
import kotlin.math.roundToInt

private const val FALL_SEC = 1.7f

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            App()
        }
    }
}

private enum class Screen { HOME, LOADING, GAME, RESULT, CALIBRATE }

private class Session(val audio: DecodedAudio, val analysis: Analysis, val notes: List<Note>, val key: String)

private fun nameOf(ctx: android.content.Context, uri: Uri): String {
    try {
        ctx.contentResolver.query(uri, null, null, null, null)?.use { c ->
            val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (i >= 0 && c.moveToFirst()) return c.getString(i)
        }
    } catch (_: Exception) { }
    return uri.lastPathSegment ?: "Chosen file"
}

@Composable
private fun App() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember { Prefs(ctx) }

    var screen by remember { mutableStateOf(Screen.HOME) }
    var songUri by remember { mutableStateOf<Uri?>(null) }
    var songName by remember { mutableStateOf("") }
    var stemUri by remember { mutableStateOf<Uri?>(null) }
    var stemName by remember { mutableStateOf("") }
    var target by remember { mutableStateOf(Target.RHYTHM) }
    var difficulty by remember { mutableStateOf(Difficulty.NORMAL) }
    var status by remember { mutableStateOf("") }
    var progress by remember { mutableFloatStateOf(0f) }
    var error by remember { mutableStateOf<String?>(null) }
    var session by remember { mutableStateOf<Session?>(null) }
    var finished by remember { mutableStateOf<GameState?>(null) }
    var newBest by remember { mutableStateOf(false) }
    var latency by remember { mutableIntStateOf(prefs.latencyMs) }
    var look by remember { mutableStateOf(makeLook(prefs)) }
    var modelReady by remember { mutableStateOf(ModelManager.installed(ctx)) }
    var modelProgress by remember { mutableStateOf<Float?>(null) }
    var modelError by remember { mutableStateOf<String?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }

    val pickSong = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            try { ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) { }
            songUri = uri; songName = nameOf(ctx, uri); error = null
        }
    }
    val pickStem = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            try { ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) { }
            stemUri = uri; stemName = nameOf(ctx, uri)
        }
    }

    fun start() {
        val uri = songUri ?: return
        val stem = stemUri
        val mode = target
        val level = difficulty
        scope.launch {
            screen = Screen.LOADING; progress = 0f; error = null; status = "Opening the song…"
            try {
                val audio = withContext(Dispatchers.Default) { AudioDecoder.decode(ctx, uri) { progress = it * 0.3f } }
                var method = if (stem != null) "stem" else if (mode != Target.RHYTHM && modelReady) "ai" else "dsp"
                var key = ChartCache.key(stem ?: uri, mode, method)
                var analysis = ChartCache.load(ctx, key)
                if (analysis == null && method == "ai") {
                    try {
                        status = "Splitting vocals, guitar and drums with AI… keep the screen on"
                        val stems = withContext(Dispatchers.Default) {
                            OnnxStemModel(ctx).use { m ->
                                Separator.separate(audio.pcm, audio.channels, audio.sampleRate, m, setOf("vocals", "guitar", "drums")) { d, t ->
                                    progress = 0.3f + 0.5f * d / t
                                }
                            }
                        }
                        status = "Reading the notes…"
                        val parts = listOf("vocals" to Target.SINGING, "guitar" to Target.GUITAR, "drums" to Target.DRUM)
                        for ((i, p) in parts.withIndex()) {
                            val st = stems.getValue(p.first)
                            val a = withContext(Dispatchers.Default) { Analyzer.analyze(st.pcm, 2, st.sampleRate, p.second, isStem = true) }
                            ChartCache.save(ctx, ChartCache.key(uri, p.second, "ai"), a)
                            if (p.second == mode) analysis = a
                            progress = 0.8f + 0.2f * (i + 1) / parts.size
                        }
                    } catch (e: Throwable) {
                        notice = "The AI splitter failed (${e.message ?: e.javaClass.simpleName}), so this chart was read from the full mix."
                        method = "dsp"
                        key = ChartCache.key(uri, mode, method)
                        analysis = ChartCache.load(ctx, key)
                    }
                }
                if (analysis == null) {
                    status = "Reading the ${mode.label.lowercase()}…"
                    val source = if (stem != null) withContext(Dispatchers.Default) { AudioDecoder.decode(ctx, stem) } else audio
                    progress = 0.3f
                    analysis = withContext(Dispatchers.Default) {
                        Analyzer.analyze(source.pcm, source.channels, source.sampleRate, mode, isStem = stem != null) { progress = 0.3f + 0.7f * it }
                    }
                    ChartCache.save(ctx, key, analysis)
                }
                val notes = DifficultyFilter.apply(analysis!!.notes, level)
                if (notes.size < 5) {
                    error = "Found almost no ${mode.label.lowercase()} notes in this song. Try another mode."
                    screen = Screen.HOME
                } else {
                    session = Session(audio, analysis!!, notes, "$key-${level.name}")
                    screen = Screen.GAME
                }
            } catch (e: Throwable) {
                error = if (e is OutOfMemoryError) "This song is too long for the phone's memory." else (e.message ?: "Could not read that file.")
                screen = Screen.HOME
            }
        }
    }

    fun downloadModel() {
        modelError = null; modelProgress = 0f
        scope.launch {
            try {
                withContext(Dispatchers.IO) { ModelManager.download(ctx) { modelProgress = it } }
                modelReady = true
            } catch (e: Throwable) {
                modelError = e.message ?: "Download failed"
            }
            modelProgress = null
        }
    }

    val scheme = darkColorScheme(
        primary = look.palette.accent, onPrimary = Color.White, background = look.bg.bottom, surface = look.bg.bottom,
        onBackground = Color.White, onSurface = Color.White
    )
    MaterialTheme(colorScheme = scheme) {
    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(look.bg.top, look.bg.bottom)))) {
    when (screen) {
        Screen.HOME -> HomeScreen(
            songName = songName, stemName = stemName, target = target, difficulty = difficulty,
            latency = latency, error = error, notice = notice, look = look,
            modelReady = modelReady, modelProgress = modelProgress, modelError = modelError,
            onDownloadModel = { downloadModel() }, onRemoveModel = { ModelManager.remove(ctx); modelReady = false },
            onLook = { g, p, b ->
                prefs.gradient = g; prefs.palette = p; prefs.background = b
                look = makeLook(prefs)
            },
            onPickSong = { pickSong.launch(arrayOf("audio/*")) },
            onPickStem = { pickStem.launch(arrayOf("audio/*")) },
            onClearStem = { stemUri = null; stemName = "" },
            onTarget = { target = it }, onDifficulty = { difficulty = it },
            onPlay = { start() }, onCalibrate = { screen = Screen.CALIBRATE }
        )

        Screen.LOADING -> Column(
            Modifier.fillMaxSize().padding(32.dp), verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(status, fontSize = 18.sp)
            Spacer(Modifier.height(16.dp))
            LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(12.dp))
            Text("Only the first time per song and mode.", color = Color.Gray, fontSize = 13.sp)
        }

        Screen.GAME -> {
            val s = session!!
            GameScreen(
                session = s, latencyMs = latency, look = look,
                onFinish = { g ->
                    val best = prefs.best(s.key)
                    newBest = g.score > best
                    prefs.saveBest(s.key, g.score)
                    finished = g; screen = Screen.RESULT
                },
                onQuit = { screen = Screen.HOME }
            )
        }

        Screen.RESULT -> {
            val g = finished!!
            val s = session!!
            BackHandler { screen = Screen.HOME }
            Column(
                Modifier.fillMaxSize().padding(32.dp), verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text("${target.label} · ${difficulty.label}", color = Color.Gray)
                Spacer(Modifier.height(8.dp))
                Text("${g.score}", fontSize = 56.sp, fontWeight = FontWeight.Bold)
                if (newBest) Text("New best!", color = look.palette.accent, fontSize = 18.sp)
                else Text("Best ${prefs.best(s.key)}", color = Color.Gray)
                Spacer(Modifier.height(16.dp))
                Text("${(g.accuracy * 100).roundToInt()}% accuracy · max combo ${g.maxCombo}")
                Text("Perfect ${g.perfect} · Good ${g.good} · Miss ${g.miss}", color = Color.Gray)
                Spacer(Modifier.height(28.dp))
                Button(onClick = { start() }) { Text("Play again") }
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = { screen = Screen.HOME }) { Text("Back") }
            }
        }

        Screen.CALIBRATE -> CalibrateScreen(
            onDone = { ms -> if (ms != null) { prefs.latencyMs = ms; latency = ms }; screen = Screen.HOME }
        )
    }
    }
    }
}

@Composable
private fun Choice(label: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    if (selected) {
        Button(onClick = onClick, modifier = modifier, contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp)) {
            Text(label, maxLines = 1, fontSize = 14.sp)
        }
    } else {
        OutlinedButton(
            onClick = onClick, modifier = modifier,
            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp),
            colors = ButtonDefaults.outlinedButtonColors()
        ) { Text(label, maxLines = 1, fontSize = 14.sp) }
    }
}

@Composable
private fun HomeScreen(
    songName: String, stemName: String, target: Target, difficulty: Difficulty, latency: Int, error: String?,
    notice: String?, look: Look, modelReady: Boolean, modelProgress: Float?, modelError: String?,
    onDownloadModel: () -> Unit, onRemoveModel: () -> Unit, onLook: (Boolean, Int, Int) -> Unit,
    onPickSong: () -> Unit, onPickStem: () -> Unit, onClearStem: () -> Unit,
    onTarget: (Target) -> Unit, onDifficulty: (Difficulty) -> Unit,
    onPlay: () -> Unit, onCalibrate: () -> Unit
) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp)) {
        Text("Oblivian Beat", fontSize = 30.sp, fontWeight = FontWeight.Bold)
        Text("Play any song on your phone.", color = Color.Gray)
        Spacer(Modifier.height(24.dp))

        Button(onClick = onPickSong, modifier = Modifier.fillMaxWidth()) {
            Text(if (songName.isEmpty()) "Choose a song" else "Song: $songName", maxLines = 1)
        }
        Spacer(Modifier.height(20.dp))

        Text("Follow the…", fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (t in Target.values()) Choice(t.label, t == target, { onTarget(t) }, Modifier.weight(1f))
        }
        Spacer(Modifier.height(6.dp))
        Text(target.hint, color = Color.Gray, fontSize = 13.sp)
        Spacer(Modifier.height(20.dp))

        Text("Difficulty", fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (d in Difficulty.values()) Choice(d.label, d == difficulty, { onDifficulty(d) }, Modifier.weight(1f))
        }
        Spacer(Modifier.height(24.dp))

        if (error != null) {
            Text(error, color = Color(0xFFFF6B6B))
            Spacer(Modifier.height(12.dp))
        }
        Button(onClick = onPlay, enabled = songName.isNotEmpty(), modifier = Modifier.fillMaxWidth().height(52.dp)) {
            Text("Play", fontSize = 18.sp)
        }

        if (notice != null) {
            Spacer(Modifier.height(12.dp))
            Text(notice, color = Color(0xFFFFC23D), fontSize = 13.sp)
        }

        Spacer(Modifier.height(28.dp))
        Text("Smarter Singing, Guitar and Drum", fontWeight = FontWeight.SemiBold)
        Text(
            "An AI splitter separates vocals, guitar and drums from the song first, so the notes follow the real part. " +
                "One-time download of about ${ModelManager.SIZE_MB} MB. Splitting a song takes a few minutes, needs a lot of memory, " +
                "and happens once per song.",
            color = Color.Gray, fontSize = 13.sp
        )
        Spacer(Modifier.height(8.dp))
        if (modelProgress != null) {
            LinearProgressIndicator(progress = { modelProgress }, modifier = Modifier.fillMaxWidth())
            Text("Downloading ${(modelProgress * 100).roundToInt()}%", color = Color.Gray, fontSize = 13.sp)
        } else if (modelReady) {
            Text("AI splitter installed. Used automatically for Singing, Guitar and Drum.", fontSize = 13.sp)
            OutlinedButton(onClick = onRemoveModel) { Text("Remove it") }
        } else {
            OutlinedButton(onClick = onDownloadModel) { Text("Download AI splitter (${ModelManager.SIZE_MB} MB)") }
        }
        if (modelError != null) Text(modelError, color = Color(0xFFFF6B6B), fontSize = 13.sp)

        Spacer(Modifier.height(28.dp))
        LookPicker(look, onLook)

        Spacer(Modifier.height(28.dp))
        Text("Optional", fontWeight = FontWeight.SemiBold)
        Text(
            "If you already have a separated stem, Singing and Guitar work best on it (vocals-only or guitar-only file). " +
                "Pick it here to read notes from it while the full song plays.",
            color = Color.Gray, fontSize = 13.sp
        )
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onPickStem) { Text(if (stemName.isEmpty()) "Pick stem file" else stemName, maxLines = 1) }
            if (stemName.isNotEmpty()) OutlinedButton(onClick = onClearStem) { Text("Clear") }
        }

        Spacer(Modifier.height(24.dp))
        OutlinedButton(onClick = onCalibrate) { Text("Calibrate timing (now ${latency} ms)") }
    }
}

@Composable
private fun GameScreen(session: Session, latencyMs: Int, look: Look, onFinish: (GameState) -> Unit, onQuit: () -> Unit) {
    val state = remember { GameState(session.notes) }
    val player = remember { SongPlayer(session.audio.pcm, session.audio.channels, session.audio.sampleRate) }
    var frame by remember { mutableLongStateOf(0L) }
    val flash = remember { FloatArray(4) { -10f } }
    val down = remember { BooleanArray(4) }
    val sparks = remember { ArrayList<Spark>() }
    val view = LocalView.current
    val latency = latencyMs / 1000f
    val endAt = session.audio.durationSec + player.leadInSec + 1f
    @Suppress("UNUSED_VARIABLE") val tick = frame // reading it here recomposes the HUD every frame

    BackHandler { onQuit() }
    DisposableEffect(Unit) {
        view.keepScreenOn = true
        player.start()
        onDispose { view.keepScreenOn = false; player.stop() }
    }
    LaunchedEffect(Unit) {
        while (true) {
            withFrameNanos { frame = it }
            val pos = player.positionSec()
            val now = pos - player.leadInSec - latency
            state.update(now)
            sparks.removeAll { now - it.born > 0.6f }
            if (pos > endAt) { onFinish(state); break }
        }
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween
        ) {
            OutlinedButton(onClick = onQuit) { Text("Quit") }
            Column(horizontalAlignment = Alignment.End) {
                Text("${state.score}", fontSize = 24.sp, fontWeight = FontWeight.Bold)
                Text(if (state.combo > 1) "${state.combo} combo" else "", color = Color.Gray, fontSize = 13.sp)
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            Canvas(
                Modifier.fillMaxSize().pointerInput(Unit) {
                    val holds = HashMap<PointerId, Tile>()
                    val lanes = HashMap<PointerId, Int>()
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent()
                            for (c in event.changes) {
                                if (c.changedToDown()) {
                                    val lane = (c.position.x / size.width * 4).toInt().coerceIn(0, 3)
                                    val t = player.positionSec() - player.leadInSec - latency
                                    val hit = state.tap(lane, t)
                                    flash[lane] = t
                                    down[lane] = true
                                    lanes[c.id] = lane
                                    if (hit != null) {
                                        if (hit.isHold) holds[c.id] = hit
                                        val hy = size.height * 0.82f
                                        val col = look.noteColor(lane, 1f)
                                        val cx = (lane + 0.5f) * size.width / 4f
                                        repeat(8) {
                                            val ang = Random.nextFloat() * 3.1416f
                                            val sp = 80f + Random.nextFloat() * 220f
                                            sparks.add(Spark(cx, hy, kotlin.math.cos(ang) * sp * 0.7f, -kotlin.math.sin(ang) * sp, t, col))
                                        }
                                    }
                                    c.consume()
                                } else if (c.changedToUp()) {
                                    val t = player.positionSec() - player.leadInSec - latency
                                    holds.remove(c.id)?.let { state.release(it, t) }
                                    lanes.remove(c.id)?.let { down[it] = lanes.values.contains(it) }
                                    c.consume()
                                }
                            }
                        }
                    }
                }
            ) {
                @Suppress("UNUSED_VARIABLE") val tick = frame // redraw every frame
                val now = player.positionSec() - player.leadInSec - latency
                val h = size.height
                val hitY = h * 0.82f
                val tileH = h * 0.06f
                drawBackdrop(look, now, 0.5f + 0.5f * sin(now * 1.6f))
                drawLaneLines(look, hitY, flash, now)
                drawHitLine(look, hitY)
                drawPads(look, hitY, flash, down, now)
                for (tile in state.tiles) {
                    val dt = tile.note.t - now
                    if (dt > FALL_SEC) break
                    if (tile.state == 1 || tile.end - now < -0.3f) continue
                    val holdPx = tile.note.dur / FALL_SEC * hitY
                    if (tile.state == 3) {
                        val left = ((tile.end - now) / FALL_SEC * hitY).coerceAtLeast(0f)
                        drawNote(look, tile.note.lane, hitY, hitY, tileH, left, 3)
                        drawBurst(look, tile.note.lane, hitY, (now * 6f) % 0.3f)
                    } else {
                        val y = hitY - dt / FALL_SEC * hitY
                        drawNote(look, tile.note.lane, y, hitY, tileH, holdPx, tile.state)
                    }
                }
                for (l in 0..3) drawBurst(look, l, hitY, now - flash[l])
                drawSparks(sparks, now)
            }
            if (songTime(player, latency) - state.lastJudgeTime < 0.5f) {
                Text(
                    state.lastJudge, Modifier.align(Alignment.Center), fontSize = 28.sp, fontWeight = FontWeight.Bold,
                    color = if (state.lastJudge == "Miss" || state.lastJudge == "Dropped") Color(0xFFFF6B6B) else Color.White
                )
            }
        }
    }
}

private fun songTime(p: SongPlayer, latency: Float) = p.positionSec() - p.leadInSec - latency

@Composable
private fun CalibrateScreen(onDone: (Int?) -> Unit) {
    val sr = 44100
    val clickCount = 16
    val interval = 0.6f
    val track = remember { SongPlayer.clickTrack(sr, clickCount, interval) }
    val player = remember { SongPlayer(track.first, 1, sr, leadInSec = 0.5f) }
    val taps = remember { mutableListOf<Float>() }
    var tapCount by remember { mutableIntStateOf(0) }
    var result by remember { mutableStateOf<Int?>(null) }
    val offsetSec = player.leadInSec

    BackHandler { onDone(null) }
    DisposableEffect(Unit) {
        player.start()
        onDispose { player.stop() }
    }
    LaunchedEffect(Unit) {
        while (true) {
            withFrameNanos { }
            if (result == null && player.positionSec() > offsetSec + (clickCount + 1) * interval) {
                // each tap is compared with the nearest click; the median is the average lateness
                val diffs = taps.map { t ->
                    val rel = t - offsetSec
                    val idx = (rel / interval).roundToInt().coerceIn(1, clickCount)
                    rel - idx * interval
                }.filter { abs(it) < 0.4f }.sorted()
                result = if (diffs.size >= 5) (diffs[diffs.size / 2] * 1000f).roundToInt() else -9999
                break
            }
        }
    }

    Column(
        Modifier.fillMaxSize().pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent()
                    for (c in event.changes) if (c.changedToDown() && result == null) {
                        taps.add(player.positionSec()); tapCount = taps.size; c.consume()
                    }
                }
            }
        }.padding(32.dp),
        verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally
    ) {
        val r = result
        if (r == null) {
            Text("Tap anywhere with each click", fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(8.dp))
            Text("Use the same headphones or speaker you play with.", color = Color.Gray)
            Spacer(Modifier.height(24.dp))
            Text("$tapCount taps", fontSize = 18.sp)
        } else if (r == -9999) {
            Text("Not enough taps. Try again.", fontSize = 20.sp)
            Spacer(Modifier.height(16.dp))
            OutlinedButton(onClick = { onDone(null) }) { Text("Back") }
        } else {
            Text("Your taps average $r ms ${if (r >= 0) "late" else "early"}.", fontSize = 20.sp)
            Spacer(Modifier.height(16.dp))
            Button(onClick = { onDone(r) }) { Text("Save") }
            Spacer(Modifier.height(8.dp))
            OutlinedButton(onClick = { onDone(null) }) { Text("Discard") }
        }
    }
}

@Composable
private fun LookPicker(look: Look, onLook: (Boolean, Int, Int) -> Unit) {
    val pi = Palettes.indexOf(look.palette)
    val bi = Backgrounds.indexOf(look.bg)
    Text("Look", fontWeight = FontWeight.SemiBold)
    Spacer(Modifier.height(8.dp))
    Canvas(Modifier.fillMaxWidth().height(150.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(16.dp))) {
        drawBackdrop(look, 0f, 0.5f)
        val hitY = size.height * 0.85f
        val th = size.height * 0.12f
        drawHitLine(look, hitY)
        drawNote(look, 0, hitY * 0.78f, hitY, th, 0f, 0)
        drawNote(look, 1, hitY * 0.5f, hitY, th, hitY * 0.3f, 0)
        drawNote(look, 2, hitY * 0.95f, hitY, th, 0f, 0)
        drawNote(look, 3, hitY * 0.35f, hitY, th, 0f, 0)
        drawNote(look, 3, hitY * 0.9f, hitY, th, 0f, 0)
    }
    Spacer(Modifier.height(10.dp))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Choice("Gradient", look.gradient, { onLook(true, pi, bi) }, Modifier.weight(1f))
        Choice("Solid", !look.gradient, { onLook(false, pi, bi) }, Modifier.weight(1f))
    }
    Spacer(Modifier.height(10.dp))
    Text("Notes", color = Color.Gray, fontSize = 13.sp)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        for ((i, p) in Palettes.withIndex()) {
            Box(
                Modifier.size(38.dp).clip(CircleShape)
                    .background(Brush.horizontalGradient(p.lanes))
                    .border(if (i == pi) 3.dp else 0.dp, Color.White, CircleShape)
                    .clickable { onLook(look.gradient, i, bi) }
            )
        }
    }
    Spacer(Modifier.height(10.dp))
    Text("Background", color = Color.Gray, fontSize = 13.sp)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        for ((i, b) in Backgrounds.withIndex()) {
            Box(
                Modifier.size(38.dp).clip(CircleShape)
                    .background(Brush.verticalGradient(listOf(b.top, b.bottom)))
                    .border(if (i == bi) 3.dp else 1.dp, if (i == bi) Color.White else Color.Gray, CircleShape)
                    .clickable { onLook(look.gradient, pi, i) }
            )
        }
    }
}
