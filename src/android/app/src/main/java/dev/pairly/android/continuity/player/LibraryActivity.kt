package dev.pairly.android.continuity.player

import android.graphics.BitmapFactory
import android.os.Bundle
import android.util.Base64
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.*
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.*
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import dev.pairly.android.continuity.Access
import dev.pairly.android.continuity.ContinuitySession
import dev.pairly.android.continuity.link.Link
import dev.pairly.android.continuity.link.PinnedTls
import dev.pairly.android.continuity.protocol.Wire
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject

private fun JSONArray.rows() = List(length()) { getJSONObject(it) }
private fun clock(seconds: Int) = "%d:%02d:%02d".format(seconds / 3600, seconds / 60 % 60, seconds % 60)

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class LibraryActivity : ComponentActivity() {
    private val host by lazy { intent.getStringExtra("host").orEmpty() }
    private lateinit var player: ExoPlayer
    private var catalog by mutableStateOf(JSONObject())
    private var vod by mutableStateOf("")
    private var marks by mutableStateOf(emptyList<JSONObject>())
    private var position by mutableIntStateOf(0)
    private var panel by mutableStateOf("Recordings")
    private var message by mutableStateOf("")
    private var trim by mutableIntStateOf(0)
    private var original by mutableStateOf(false)
    private var only by mutableStateOf(false)
    private var highlightQuery by mutableStateOf("")
    private var collection by mutableStateOf("All")
    private val selectedMarks by derivedStateOf {
        marks.filter {
            it.getBoolean("hidden") == (collection == "Hidden") &&
                (collection == "All" || collection == "Hidden" || it.optString("rating") == collection ||
                    it.optString("category") == collection || collection == "Favorites" && it.getBoolean("favorite")) &&
                (it.getString("description") + " " + it.getString("category") + " " + clock(it.getInt("start"))).contains(highlightQuery, true)
        }
    }
    private fun leadIn(clip: JSONObject) = (clip.getInt("start") - catalog.optInt("lead", 5)).coerceAtLeast(0)
    private var duration by mutableIntStateOf(1)
    private var savedAudio = JSONObject()
    private var points = emptyList<SoundPoint>()
    private var lastProgress = 0.0
    private var progressBusy = false
    private var conflict = false
    private var opening = false
    private var transfer by mutableStateOf<String?>(null)
    private var leftPlayer = false
    private var taking = false
    private var returning = false
    private var reconnecting by mutableStateOf(false)
    private var retryPlayback: Job? = null
    private var retries = 0
    private var edit by mutableStateOf<JSONObject?>(null)
    private var markPending by mutableStateOf(false)
    private val pendingMarks = mutableStateMapOf<String, JSONObject>()
    @Volatile private var videoDelayUs = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (host != Link.hostId || host.isBlank()) return finish()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val defaults = DefaultRenderersFactory(this)
        // Audio supplies the playback clock. Apply the opposite correction to video.
        val factory = RenderersFactory { handler, video, audio, text, meta ->
            defaults.createRenderers(handler, video, audio, text, meta).map { renderer ->
                if (renderer.trackType != C.TRACK_TYPE_VIDEO) renderer else object : Renderer by renderer {
                    override fun render(positionUs: Long, elapsedRealtimeUs: Long) =
                        renderer.render(positionUs - videoDelayUs, elapsedRealtimeUs)
                }
            }.toTypedArray()
        }
        player = ExoPlayer.Builder(this, factory)
            .setMediaSourceFactory(DefaultMediaSourceFactory(OkHttpDataSource.Factory(PinnedTls.newClient(Link.pcFingerprint))))
            .build()
        player.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                if (error.errorCode in 2000..2999 && retries++ < 3) retryVideo()
                else {
                    transfer = null
                    message = "Playback interrupted. Reopen the recording to retry."
                }
            }
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY) {
                    retries = 0
                    finishTransfer()
                }
            }
        })
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = Color(0xFFFFB4CE), surface = Color(0xFF17171D))) {
                Surface(Modifier.fillMaxSize()) {
                    if (ContinuitySession.grants and Access.LIBRARY == 0 || Link.hostId != host || reconnecting) {
                        LaunchedEffect(Unit) { retryVideo() }
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            TextButton(onClick = { finish() }) { Text("Reconnecting…  Cancel") }
                        }
                    } else Watch()
                }
            }
        }
        runRequest {
            catalog = ask("catalog")
            val id = intent.getStringExtra("recording")
            val session = intent.getStringExtra("session")
            if (!leftPlayer && savedInstanceState == null && id != null && !session.isNullOrBlank()) {
                check(catalog.optString("current") == id && catalog.optString("session") == session) {
                    "Playback changed. Choose a recording below."
                }
                openRecording(id, session)
            }
        }
        lifecycleScope.launch {
            while (isActive) {
                val now = player.currentPosition.coerceAtLeast(0)
                val correction = soundCorrection(points, now / 1000.0, trim, original)
                videoDelayUs = -correction * 1000L
                position = ((now - videoDelayUs / 1000).coerceAtLeast(0) / 1000).toInt()
                if (only && player.isPlaying && selectedMarks.none { position in leadIn(it) until it.getInt("end") }) {
                    val next = selectedMarks.firstOrNull { leadIn(it) > position }
                    if (next != null) seek(leadIn(next)) else { player.pause(); only = false }
                }
                delay(200)
            }
        }
        lifecycleScope.launch {
            while (isActive) { delay(12000); if (player.isPlaying) saveProgress() }
        }
    }

    private fun retryVideo() {
        if (isFinishing || retryPlayback?.isActive == true) return
        val id = vod
        val resume = player.currentPosition.coerceAtLeast(0)
        val play = player.playWhenReady
        player.pause()
        reconnecting = true
        retryPlayback = lifecycleScope.launch {
            try {
                repeat(30) {
                    delay(1000)
                    if (Link.hostId != host) return@launch finish()
                    if (!Link.isReady) return@repeat
                    if (ContinuitySession.grants and Access.LIBRARY == 0) return@launch finish()
                    if (id.isEmpty()) {
                        catalog = ask("catalog")
                        return@launch
                    }
                    val info = ask("open", id = id)
                    if (vod != id || !isActive) return@launch
                    player.setMediaItem(media(info), resume)
                    player.prepare()
                    if (play && lifecycle.currentState == androidx.lifecycle.Lifecycle.State.RESUMED) player.play()
                    return@launch
                }
                finish()
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { finish() }
            finally { reconnecting = false }
        }
    }

    private fun media(info: JSONObject) = MediaItem.fromUri("https://${Link.pcAddress}:${Link.FILE_PORT}/continuity/files/${info.getString("ticket")}")

    private fun runRequest(block: suspend () -> Unit) = lifecycleScope.launch {
        try { block() }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { message = e.message ?: "Player unavailable" }
    }

    private suspend fun ask(action: String, data: JSONObject = JSONObject(), id: String = vod) =
        LibraryLink.ask(host, action, id, data)

    private fun saveProgress() {
        if (transfer != null || returning || vod.isEmpty() || opening || progressBusy || conflict || player.playbackState != Player.STATE_READY) return
        val id = vod
        val at = player.currentPosition / 1000.0
        if (kotlin.math.abs(at - lastProgress) < 0.5) return
        progressBusy = true
        runRequest {
            try {
                val result = ask("progress", JSONObject().put("at", at).put("expected", lastProgress), id)
                if (id == vod) {
                    conflict = result.optBoolean("conflict")
                    if (conflict) message = "PC progress changed. Use Resume on PC to transfer playback."
                    else lastProgress = result.getDouble("progress")
                }
            } finally { progressBusy = false }
        }
    }

    // Buffer the pinned stream before asking Windows to stop. A stale card, an
    // inaccessible file or backing out during buffering leaves the PC playing.
    private fun finishTransfer() {
        val session = transfer ?: return
        if (taking || isFinishing || player.playbackState != Player.STATE_READY ||
            !lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) return
        taking = true
        runRequest {
            try {
                check(ContinuitySession.grants and Access.REMOTE != 0 && dev.pairly.android.continuity.sharing(this@LibraryActivity)) {
                    "Enable sharing and PC control to move playback."
                }
                val result = ask("take", JSONObject().put("session", session))
                if (transfer != session || isFinishing) return@runRequest
                lastProgress = result.getDouble("progress")
                player.seekTo((lastProgress * 1000).toLong())
                player.play()
            } finally {
                transfer = null
                taking = false
            }
        }
    }

    private fun openRecording(id: String, session: String? = null) {
        if (opening || markPending) return
        player.pause()
        saveProgress()
        opening = true
        runRequest {
            try {
                val clips = ask("marks", id = id).getJSONArray("marks").rows()
                val info = ask("open", id = id)
                val audio = info.getJSONObject("audio")
                savedAudio = audio
                trim = audio.optInt("trimMs")
                original = audio.optBoolean("originalTiming")
                points = info.getJSONArray("profile").rows().map { SoundPoint(it.getInt("second"), it.getInt("lag")) }
                lastProgress = info.optDouble("progress", 0.0)
                conflict = false
                only = false
                collection = "All"
                highlightQuery = ""
                marks = clips
                duration = catalog.getJSONArray("videos").rows().first { it.getString("id") == id }.getInt("duration")
                vod = id
                panel = ""
                position = lastProgress.toInt()
                player.setMediaItem(media(info), (lastProgress * 1000).toLong())
                transfer = session?.takeUnless { leftPlayer }
                player.prepare()
            } finally { opening = false }
        }
    }

    private fun seek(second: Int) {
        player.seekTo((second * 1000L + videoDelayUs / 1000).coerceAtLeast(0))
    }

    private suspend fun loadMarks(id: String) {
        val clips = ask("marks", id = id).getJSONArray("marks").rows()
        if (id == vod) marks = clips
    }

    private fun bookmark() {
        if (markPending || opening || vod.isEmpty() || player.playbackState != Player.STATE_READY) return
        val id = vod
        val displayed = ((player.currentPosition - videoDelayUs / 1000).coerceAtLeast(0) / 1000)
        val payload = pendingMarks.getOrPut(id) { JSONObject().put("id", Wire.newId()).put("at", displayed) }
        markPending = true
        runRequest {
            try {
                val saved = ask("mark", payload, id).getJSONObject("saved")
                pendingMarks.remove(id)
                message = "Saved " + clock(saved.getInt("start"))
                loadMarks(id)
            } finally { markPending = false }
        }
    }

    @Composable private fun Watch() {
        val wide = LocalConfiguration.current.screenWidthDp >= 650
        var full by remember { mutableStateOf(false) }
        BackHandler(full || (panel != "" && vod != "")) { if (full) full = false else panel = "" }
        LaunchedEffect(message) { if (message.isNotBlank()) { delay(4000); message = "" } }
        Column(Modifier.fillMaxSize().systemBarsPadding()) {
            if (transfer != null) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator()
                        Text("Continuing on this phone…")
                        TextButton(onClick = { finish() }) { Text("Cancel") }
                    }
                }
                return@Column
            }
            if (!full) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { finish() }) { Text("Close") }
                listOf("Recordings", "Highlights", "Chat", "Audio").forEach { tab ->
                    if (vod.isNotEmpty() || tab == "Recordings") FilterChip(
                        selected = panel == tab, modifier = Modifier.padding(horizontal = 3.dp),
                        onClick = {
                            panel = if (panel == tab && vod != "") "" else tab
                            if (panel == "Highlights") runRequest { loadMarks(vod) }
                            if (panel == "Recordings") runRequest { catalog = ask("catalog") }
                        }, label = { Text(tab) })
                }
                if (vod != "") TextButton(onClick = { full = true }) { Text("Fullscreen") }
            }
            if (message.isNotEmpty()) Text(message, Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.primary)
            val split = wide && (!full || panel == "Chat") && panel != "" && vod != ""
            Row(Modifier.fillMaxWidth().weight(1f)) {
                Column(Modifier.weight(1f)) {
                    if (vod != "") {
                        Box(Modifier.fillMaxWidth().weight(1f).background(Color.Black)) {
                            AndroidView(factory = { PlayerView(it).apply { player = this@LibraryActivity.player } },
                                modifier = Modifier.fillMaxSize())
                            if (full && !wide && panel == "Chat") {
                                Box(Modifier.align(Alignment.BottomStart).fillMaxHeight(0.82f).width(300.dp).background(Color.Black.copy(alpha = .8f))) { Chat() }
                            }
                            if (full) TextButton(onClick = { full = false }, modifier = Modifier.align(Alignment.TopEnd)) { Text("Exit fullscreen") }
                        }
                        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Button(enabled = !markPending, onClick = ::bookmark) {
                                Text(if (markPending) "Saving…" else if (pendingMarks.containsKey(vod)) "Retry bookmark" else "Bookmark")
                            }
                            if (full) TextButton(onClick = { panel = if (panel == "Chat") "" else "Chat" }) { Text("Chat") }
                            Scan(-1)
                            Scan(1)
                            TextButton(onClick = { panel = if (panel == "Timeline") "" else "Timeline"; full = false }) { Text("Timeline") }
                            var rate by remember { mutableFloatStateOf(1f) }
                            TextButton(onClick = { rate = when (rate) { 1f -> 1.25f; 1.25f -> 1.5f; 1.5f -> 2f; 2f -> 0.75f; else -> 1f }; player.setPlaybackSpeed(rate) }) { Text("$rate×") }
                            TextButton(onClick = {
                                player.pause()
                                if (!returning && !progressBusy) {
                                    returning = true
                                    runRequest {
                                        try { ask("return", JSONObject().put("at", position)); finish() }
                                        finally { if (!isFinishing) returning = false }
                                    }
                                }
                            }) { Text("Resume on PC") }
                        }
                    }
                    if (!split && !full && panel != "") Box(Modifier.weight(1f)) { Panel() }
                }
                if (split) Box(Modifier.width(330.dp).fillMaxHeight()) { Panel() }
            }
        }
        edit?.let { Editor(it) }
    }

    @Composable private fun Scan(direction: Int) {
        fun step() = seek((position + direction * 5).coerceIn(0, duration))
        Text(if (direction < 0) "−5 s" else "+5 s", Modifier
            .semantics { onClick { step(); true } }
            .pointerInput(vod, direction) {
                detectTapGestures(onPress = {
                    val held = withTimeoutOrNull(350L) { tryAwaitRelease() }
                    if (held == true) step()
                    if (held == null) {
                        val wasPlaying = player.playWhenReady
                        player.pause()
                        val start = player.currentPosition
                        val since = android.os.SystemClock.elapsedRealtime()
                        try {
                            while (withTimeoutOrNull(200L) { tryAwaitRelease() } == null) {
                                val offset = (android.os.SystemClock.elapsedRealtime() - since) * 4L
                                player.seekTo((start + direction * offset).coerceIn(0, duration * 1000L))
                            }
                        } finally { if (wasPlaying && lifecycle.currentState == androidx.lifecycle.Lifecycle.State.RESUMED) player.play() }
                    }
                })
            }.padding(16.dp))
    }

    @Composable private fun Timeline() {
        var dragging by remember(vod) { mutableStateOf<Int?>(null) }
        val at = dragging ?: position.coerceIn(0, duration)
        val center = at / 10 * 10
        Column(Modifier.fillMaxSize().padding(horizontal = 12.dp).verticalScroll(rememberScrollState())) {
            Text(clock(at) + " / " + clock(duration) + "  ·  Hold ±5 s to scan at 4×")
            Slider(at.toFloat(), { dragging = it.toInt() }, valueRange = 0f..duration.toFloat(),
                onValueChangeFinished = { dragging?.let(::seek); dragging = null })
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items((center - 20..center + 20 step 10).filter { it in 0..duration }, key = { it }) { second ->
                    Column(Modifier.clickable { seek(second) }) {
                        Preview(vod, second)
                        Text(clock(second), color = if (second == center) MaterialTheme.colorScheme.primary else Color.White)
                    }
                }
            }
        }
    }

    @Composable private fun Panel() {
        when (panel) {
            "Recordings" -> LazyColumn(Modifier.fillMaxSize().padding(horizontal = 14.dp)) {
                item { Text(catalog.optString("name", "Connecting…"), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(vertical = 16.dp)) }
                item {
                    val current = catalog.optString("current")
                    if (current.isNotEmpty()) TextButton(onClick = {
                        runRequest { ask("locate", id = current); message = "Select the moved recording on the PC" }
                    }) { Text("Locate current PC recording…") }
                }
                items(catalog.optJSONArray("videos")?.rows().orEmpty()) { row ->
                    val id = row.getString("id")
                    Row(Modifier.fillMaxWidth().clickable { openRecording(id) }.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Preview(id, row.optInt("progress").coerceAtLeast(60))
                        Column(Modifier.weight(1f).padding(start = 12.dp)) {
                            Text(row.getString("title"), fontWeight = FontWeight.SemiBold)
                            Text(clock(row.optInt("progress")) + " / " + clock(row.getInt("duration")), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
            "Timeline" -> Timeline()
            "Highlights" -> Highlights()
            "Chat" -> Chat()
            "Audio" -> Column(Modifier.padding(16.dp).verticalScroll(rememberScrollState())) {
                Text("Sound timing", style = MaterialTheme.typography.titleLarge)
                Text("Correction " + soundCorrection(points, position.toDouble(), trim, original) + " ms")
                Row {
                    TextButton(onClick = { trim = (trim - 50).coerceAtLeast(-2000) }) { Text("Earlier") }
                    TextButton(onClick = { trim = (trim + 50).coerceAtMost(2000) }) { Text("Later") }
                }
                TextButton(onClick = { trim = 0; original = !original }) { Text(if (original) "Automatic correction" else "Original timing") }
                TextButton(onClick = {
                    val id = vod
                    runRequest {
                        val response = ask("audio", JSONObject().put("previous", savedAudio).put("trim", trim).put("original", original), id)
                        if (id == vod) { savedAudio = response.getJSONObject("audio"); message = "Timing saved on PC" }
                    }
                }) { Text("Save timing for this recording") }
                Text("Playback volume")
                var volume by remember { mutableFloatStateOf(player.volume) }
                Slider(volume, { volume = it; player.volume = it })
            }
        }
    }

    @Composable private fun Preview(id: String, at: Int) {
        var bitmap by remember(id, at) { mutableStateOf<androidx.compose.ui.graphics.ImageBitmap?>(null) }
        LaunchedEffect(id, at) {
            delay(175)
            runCatching {
                val jpg = ask("preview", JSONObject().put("at", at), id).getString("jpeg")
                val bytes = Base64.decode(jpg, Base64.DEFAULT)
                bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
            }
        }
        Box(Modifier.size(106.dp, 60.dp).background(Color.Black, RoundedCornerShape(8.dp))) {
            bitmap?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
        }
    }
    @Composable private fun Highlights() {
        var gallery by remember { mutableStateOf(false) }
        val visible = selectedMarks
        Column(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
            OutlinedTextField(highlightQuery, { highlightQuery = it; only = false }, label = { Text("Search highlights") }, singleLine = true)
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                (listOf("All", "Favorites", "Standout", "Maybe", "Hidden") + choices("categories")).forEach { label ->
                    FilterChip(collection == label, { collection = label; only = false }, { Text(label) }, modifier = Modifier.padding(end = 4.dp))
                }
            }
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                fun jump(clip: JSONObject?) {
                    clip ?: return
                    seek(clip.getInt("start") - catalog.optInt("lead", 5))
                    player.play()
                }
                TextButton(onClick = {
                    runRequest { message = "Saved CSV and VLC playlists on PC in Exports / " + ask("export").getString("folder") }
                }) { Text("Export on PC") }
                TextButton(onClick = { gallery = !gallery }) { Text(if (gallery) "List" else "Gallery") }
                TextButton(onClick = { jump(visible.lastOrNull { it.getInt("start") < position }) }) { Text("Previous") }
                TextButton(onClick = { jump(visible.firstOrNull { it.getInt("start") > position }) }) { Text("Next") }
                TextButton(enabled = visible.isNotEmpty(), onClick = {
                    only = !only
                    if (only) {
                        if (position >= visible.maxOf { it.getInt("end") }) seek(leadIn(visible.first()))
                        player.play()
                    }
                }) { Text(if (only) "Full recording" else "Highlights only") }
            }
            if (gallery && visible.isNotEmpty()) LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                items(visible, key = { it.getString("id") }) { clip ->
                    val at = clip.getInt("start")
                    Column(Modifier.width(136.dp).clickable { seek(at); player.play() }) {
                        Preview(vod, at)
                        Text(clock(at) + " · " + clip.getString("category"))
                        Text(clip.getString("description"), maxLines = 2)
                        TextButton(onClick = { edit = clip }) { Text("Edit") }
                    }
                }
            } else LazyColumn {
                if (visible.isEmpty()) item { Text("No matching highlights") }
                items(visible, key = { it.getString("id") }) { clip ->
                    val at = clip.getInt("start")
                    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f).clickable { seek(at - catalog.optInt("lead", 5)); player.play() }) {
                            Text((if (clip.getBoolean("favorite")) "♥ " else "") + clock(at) + " · " + clip.getString("category"), color = MaterialTheme.colorScheme.primary)
                            Text(clip.getString("description"))
                        }
                        TextButton(onClick = { edit = clip }) { Text("Edit") }
                    }
                }
            }
        }
    }

    private fun choices(key: String) = catalog.getJSONArray(key).let { list -> List(list.length()) { list.getString(it) } }

    @Composable private fun Editor(clip: JSONObject) {
        var notes by remember { mutableStateOf(clip.getString("description")) }
        var start by remember { mutableStateOf(clip.getString("start")) }
        var end by remember { mutableStateOf(clip.getString("end")) }
        var category by remember { mutableStateOf(clip.getString("category")) }
        var rating by remember { mutableStateOf(clip.getString("rating")) }
        var favorite by remember { mutableStateOf(clip.getBoolean("favorite")) }
        var hidden by remember { mutableStateOf(clip.getBoolean("hidden")) }
        var saving by remember { mutableStateOf(false) }
        AlertDialog(onDismissRequest = { if (!saving) edit = null }, title = { Text("Edit highlight") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    OutlinedTextField(notes, { if (it.length <= 1000) notes = it }, label = { Text("Description") })
                    Row {
                        OutlinedTextField(start, { start = it }, Modifier.weight(1f), label = { Text("Start (s)") })
                        OutlinedTextField(end, { end = it }, Modifier.weight(1f), label = { Text("End (s)") })
                    }
                    Row(Modifier.horizontalScroll(rememberScrollState())) {
                        choices("categories").forEach { FilterChip(category == it, { category = it }, { Text(it) }) }
                    }
                    Row(Modifier.horizontalScroll(rememberScrollState())) {
                        choices("ratings").forEach { FilterChip(rating == it, { rating = it }, { Text(it) }) }
                    }
                    Row {
                        FilterChip(favorite, { favorite = !favorite }, { Text("Favorite") })
                        FilterChip(hidden, { hidden = !hidden }, { Text("Hidden") })
                    }
                    if (message.isNotBlank()) Text(message)
                }
            }, confirmButton = {
                TextButton(enabled = !saving && (start.toIntOrNull() ?: -1) >= 0 &&
                    (end.toIntOrNull() ?: -1) > (start.toIntOrNull() ?: -1), onClick = {
                    saving = true
                    runRequest {
                        try {
                            ask("edit", JSONObject().put("previous", clip).put("id", clip.getString("id"))
                                .put("at", start.toInt()).put("end", end.toInt()).put("description", notes)
                                .put("category", category).put("rating", rating).put("favorite", favorite).put("hidden", hidden))
                            edit = null
                            loadMarks(vod)
                        } finally { saving = false }
                    }
                }) { Text("Save") }
            }, dismissButton = { TextButton(enabled = !saving, onClick = { edit = null }) { Text("Cancel") } })
    }

    @OptIn(ExperimentalFoundationApi::class)
    @Composable private fun Chat() {
        var lines by remember(vod) { mutableStateOf(emptyList<JSONObject>()) }
        var query by remember { mutableStateOf("") }
        var author by remember { mutableStateOf("") }
        var authorLabel by remember { mutableStateOf("") }
        var field by remember { mutableStateOf("Both") }
        var role by remember { mutableStateOf("None") }
        var directory by remember { mutableStateOf("") }
        var favorites by remember { mutableStateOf(false) }
        var revision by remember { mutableIntStateOf(0) }
        var filters by remember { mutableStateOf(false) }
        var fromTime by remember { mutableStateOf("") }
        var toTime by remember { mutableStateOf("") }
        var exclude by remember { mutableStateOf("") }
        var following by remember { mutableStateOf(true) }
        var contextAt by remember { mutableStateOf<Double?>(null) }
        var page by remember { mutableIntStateOf(0) }
        var offset by remember(vod) { mutableStateOf(0.0) }
        var importing by remember { mutableStateOf(false) }
        if (importing) {
            var url by remember { mutableStateOf("") }
            AlertDialog(onDismissRequest = { importing = false }, title = { Text("Replace chat for this recording?") },
                text = {
                    Column {
                        Text("Open the same recording on Windows. Enter a Twitch video URL or leave blank to select a TXT or JSON file on your PC. Windows keeps a backup.")
                        OutlinedTextField(url, { url = it }, singleLine = true, label = { Text("Twitch VOD URL or ID") })
                    }
                }, confirmButton = {
                    TextButton(onClick = {
                        importing = false
                        runRequest {
                            ask("import", JSONObject().put("twitch", url.trim()))
                            message = "Check import progress on the PC. Reopen chat after it finishes."
                        }
                    }) { Text(if (url.isBlank()) "Choose on PC" else "Import") }
                }, dismissButton = { TextButton(onClick = { importing = false }) { Text("Cancel") } })
        }
        var align by remember(vod) { mutableStateOf<JSONObject?>(null) }
        fun sync(data: JSONObject) {
            runRequest {
                ask("sync", data)
                offset = 0.0
                revision++
                message = "Chat timing saved on PC"
            }
        }
        align?.let { row ->
            AlertDialog(onDismissRequest = { align = null }, title = { Text("Sync chat at " + clock(position) + "?") },
                text = { Text(row.getString("body")) }, confirmButton = {
                    TextButton(onClick = {
                        sync(JSONObject().put("raw", row.getDouble("raw")).put("at", position))
                        align = null
                    }) { Text("Save sync point") }
                }, dismissButton = { TextButton(onClick = { align = null }) { Text("Cancel") } })
        }
        val browsing = query.isNotEmpty() || author.isNotEmpty() || directory.isNotEmpty()
        val state = rememberLazyListState()
        LaunchedEffect(vod, query, author, page, offset, field, role, directory, favorites, revision, fromTime, toTime, exclude, contextAt) {
            delay(300)
            try {
                while (isActive) {
                    val time = (contextAt ?: (position - offset)).coerceIn(0.0, duration.toDouble())
                    lines = ask("chat", JSONObject().put("at", time).put("query", query).put("author", author).put("page", page)
                        .put("field", field).put("role", role).put("favorites", favorites).put("directory", directory).put("browse", browsing)
                        .put("exclude", exclude).put("from", fromTime.toIntOrNull()).put("to", toTime.toIntOrNull()).put("context", contextAt))
                        .getJSONArray("lines").rows()
                    if (browsing || contextAt != null || lines.isEmpty()) break
                    val from = time - 2
                    val to = lines.last().getDouble("time") - 1
                    do { delay(600) } while (position - offset in from..to || (lines.size < 250 && position - offset >= from))
                }
            } catch (e: Exception) { if (isActive) message = e.message ?: "Chat unavailable" }
        }
        var mode by remember { mutableStateOf("Animated") }
        var badges by remember { mutableStateOf(true) }
        val icons = rememberArt(lines, mode, badges) { ask("art", it) }
        val visible = if (browsing || contextAt != null) lines else lines.takeWhile { it.getDouble("time") + offset <= position }
        LaunchedEffect(visible.lastOrNull(), browsing, following) {
            if (!browsing && contextAt == null && following && visible.isNotEmpty()) state.scrollToItem(visible.lastIndex, 10000)
        }
        LaunchedEffect(state) {
            state.interactionSource.interactions.collect {
                if (it is androidx.compose.foundation.interaction.DragInteraction.Start) following = false
            }
        }
        if (filters) AlertDialog(onDismissRequest = { filters = false }, title = { Text("Filter replay") }, text = {
            Column {
                OutlinedTextField(fromTime, { fromTime = it.take(6); page = 0 }, label = { Text("From (seconds)") })
                OutlinedTextField(toTime, { toTime = it.take(6); page = 0 }, label = { Text("Through (seconds)") })
                OutlinedTextField(exclude, { exclude = it.take(240); page = 0 }, label = { Text("Exclude phrases, separated by commas") })
            }
        }, confirmButton = { TextButton(onClick = { filters = false }) { Text("Done") } },
            dismissButton = { TextButton(onClick = {
                fromTime = ""; toTime = ""; exclude = ""; role = "None"; favorites = false; page = 0
            }) { Text("Clear filters") } })
        Column(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
            OutlinedTextField(query, { query = it; page = 0 }, label = { Text(if (author == "") "Search chat or users" else authorLabel) }, singleLine = true)
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                if (!following || contextAt != null) TextButton(onClick = {
                    following = true; contextAt = null; query = ""; author = ""; directory = ""; page = 0
                }) { Text("Follow replay") }
                TextButton(onClick = { filters = true }) { Text("Filters") }
                fun next(value: String, values: List<String>) = values[(values.indexOf(value) + 1) % values.size]
                TextButton(onClick = { directory = next(directory, listOf("", "Everyone", "Favorites", "Hidden")); page = 0 }) {
                    Text(if (directory.isBlank()) "Users" else "Users · $directory")
                }
                TextButton(onClick = { role = next(role, listOf("None", "Moderator", "VIP", "Subscriber", "Broadcaster")); page = 0 }) {
                    Text(if (role == "None") "All roles" else role)
                }
                if (directory.isEmpty()) {
                    TextButton(onClick = { field = next(field, listOf("Both", "Message", "Username", "Emote")); page = 0 }) { Text("Search · $field") }
                    TextButton(onClick = { mode = next(mode, listOf("Animated", "Still", "Text")) }) { Text("Emotes · $mode") }
                    FilterChip(badges, { badges = !badges }, { Text("Badges") })
                    FilterChip(favorites, { favorites = !favorites; page = 0 }, { Text("Favorites") })
                }
            }
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                if (browsing) {
                    TextButton(onClick = { query = ""; author = ""; directory = ""; page = 0 }) { Text("Replay") }
                    TextButton(enabled = page > 0, onClick = { page-- }) { Text("Previous") }
                    TextButton(enabled = lines.size == 100, onClick = { page++ }) { Text("Next") }
                } else {
                    TextButton(onClick = { offset -= 0.1 }) { Text("Earlier") }
                    TextButton(onClick = { offset = 0.0 }) { Text("%.1f s".format(offset)) }
                    TextButton(onClick = { offset += 0.1 }) { Text("Later") }
                    TextButton(enabled = offset != 0.0, onClick = { sync(JSONObject().put("offset", offset)) }) { Text("Save offset") }
                    TextButton(onClick = { sync(JSONObject().put("reset", true)) }) { Text("Reset sync points") }
                    TextButton(onClick = { importing = true }) { Text("Import chat") }
                }
            }
            LazyColumn(state = state) {
                items(visible) { row ->
                    val at = (row.getDouble("time") + offset).toInt()
                    Row(Modifier.padding(vertical = 3.dp)) {
                        Text(clock(at), Modifier.combinedClickable(onClick = { seek(at) }, onLongClick = {
                            if (row.has("raw")) { player.pause(); align = row }
                        }), style = MaterialTheme.typography.labelSmall)
                        Spacer(Modifier.width(6.dp))
                        Column {
                            Text(row.getString("author"), Modifier.clickable {
                                author = row.optString("userKey")
                                authorLabel = row.getString("author")
                                directory = ""; query = ""; page = 0
                            }, fontWeight = FontWeight.SemiBold,
                                color = Color(android.graphics.Color.parseColor(row.optString("nameColor", "#FFB4CE"))))
                            if (directory.isNotEmpty() && row.has("hidden")) Row {
                                fun setUser(list: String, enabled: Boolean) {
                                    runRequest {
                                        ask("user", JSONObject().put("userKey", row.getString("userKey")).put("list", list).put("enabled", enabled))
                                        revision++
                                    }
                                }
                                TextButton(onClick = { setUser("favorites", !row.getBoolean("favorite")) }) {
                                    Text(if (row.getBoolean("favorite")) "Unfavorite" else "Favorite")
                                }
                                TextButton(onClick = { setUser("hidden", !row.getBoolean("hidden")) }) {
                                    Text(if (row.getBoolean("hidden")) "Unhide" else "Hide")
                                }
                            }
                            ChatBody(row, icons, mode, badges, Modifier.combinedClickable(
                                onClick = { seek(at); player.play() },
                                onLongClick = { contextAt = row.getDouble("time"); following = false }
                            ))
                        }
                    }
                }
            }
        }
    }

    override fun onPostResume() {
        super.onPostResume()
        if (::player.isInitialized) finishTransfer()
    }

    override fun onPause() {
        transfer = null
        if (::player.isInitialized) {
            player.pause()
            saveProgress()
        }
        leftPlayer = true
        super.onPause()
    }

    override fun onDestroy() {
        if (::player.isInitialized) player.release()
        super.onDestroy()
    }
}
