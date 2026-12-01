package app.blocks

import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
internal fun PlayerScreen(
    song: Song,
    player: MediaController?,
    playing: Boolean,
    position: Long,
    duration: Long,
    shuffle: Boolean,
    repeat: Int,
    playPause: () -> Unit,
    look: LookNode?,
    extras: Bundle,
    favorite: Boolean,
    toggleFavorite: () -> Unit,
    lookupLyrics: suspend (Song) -> ModuleLyrics?,
) {
    val context = LocalContext.current.applicationContext
    var inspecting by rememberSaveable { mutableStateOf(false) }
    var showingLyrics by rememberSaveable { mutableStateOf(false) }
    var playbackSettings by rememberSaveable { mutableStateOf(false) }
    if (playbackSettings && player != null) PlaybackOptions(player, extras) { playbackSettings = false }
    var lyrics by remember(song.uri) { mutableStateOf<LocalLyrics?>(null) }
    var lyricsPublisher by remember(song.uri) { mutableStateOf<String?>(null) }
    var lyricsLoaded by remember(song.uri) { mutableStateOf(false) }
    LaunchedEffect(showingLyrics, song.uri) {
        if (showingLyrics && !lyricsLoaded) {
            val result = withContext(Dispatchers.IO) {
                val local = runCatching { findLocalLyrics(context.contentResolver, Uri.parse(song.uri)) }.getOrNull()
                if (local != null) local to null else lookupLyrics(song)?.let { it.lyrics to it.publisher }
            }
            lyrics = result?.first
            lyricsPublisher = result?.second
            lyricsLoaded = true
        }
    }
    if (showingLyrics) LyricsDialog(lyrics, lyricsPublisher, lyricsLoaded, position, { player?.seekTo(it) }) { showingLyrics = false }
    var format by remember(song.uri) { mutableStateOf<String?>(null) }
    var seeking by remember(song.uri) { mutableStateOf<Float?>(null) }
    LaunchedEffect(inspecting, song.uri) {
        if (inspecting) format = withContext(Dispatchers.IO) {
            val uri = Uri.parse(song.uri)
            val rust = NativeFlac.source(context.contentResolver, uri)
            if (rust != null) return@withContext listOfNotNull(
                rust.codec.uppercase(),
                rust.rate?.let { "$it Hz" },
                rust.bits?.let { "$it-bit" },
                rust.channels?.let { "$it channels" },
            ).joinToString(" · ")
            val extractor = MediaExtractor()
            try {
                extractor.setDataSource(context, uri, null)
                val track = (0 until extractor.trackCount).asSequence().map(extractor::getTrackFormat)
                    .firstOrNull { it.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
                track?.let {
                    listOfNotNull(
                        it.getString(MediaFormat.KEY_MIME),
                        it.number(MediaFormat.KEY_SAMPLE_RATE)?.let { rate -> "$rate Hz" },
                        it.number(MediaFormat.KEY_CHANNEL_COUNT)?.let { count -> "$count channels" },
                        it.number(MediaFormat.KEY_BIT_RATE)?.let { bitrate -> "${bitrate / 1000} kbps" },
                    ).joinToString(" · ")
                } ?: "Source format unavailable."
            } catch (_: Exception) {
                "Source format unavailable."
            } finally {
                extractor.release()
            }
        }
    }
    if (inspecting) AlertDialog(
        onDismissRequest = { inspecting = false },
        title = { Text("Signal path") },
        text = {
            val decoder = extras.getString("blocks.audio.decoder")
            val route = extras.getString("blocks.audio.route")
            val rate = extras.getInt("blocks.audio.output-rate").takeIf { it > 0 }
            val encoding = when (extras.getInt("blocks.audio.output-encoding")) {
                C.ENCODING_PCM_16BIT -> "16-bit PCM"
                C.ENCODING_PCM_24BIT -> "24-bit PCM"
                C.ENCODING_PCM_32BIT -> "32-bit PCM"
                C.ENCODING_PCM_FLOAT -> "float PCM"
                else -> null
            }
            val track = listOfNotNull(rate?.let { "$it Hz" }, encoding,
                "Offload".takeIf { extras.getBoolean("blocks.audio.output-offload") }).joinToString(" · ")
            Text(listOfNotNull(
                format ?: "Reading file format…",
                decoder?.let { "Decoder · $it" },
                track.takeIf(String::isNotEmpty)?.let { "Android AudioTrack · $it" },
                route?.takeIf { rate != null }?.let { "Active device · $it" },
                "Android equalizer · on".takeIf { extras.getBoolean("blocks.effects.active") },
                "App effects bypassed".takeIf { extras.getBoolean("blocks.effects.bypass") },
                "Output goes through Android. Hardware sample rate and bit-perfect playback are unverified.",
            ).joinToString("\n\n"))
        },
        confirmButton = { TextButton(onClick = { inspecting = false }) { Text("Done") } },
    )
    val trackTitle: @Composable () -> Unit = {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            SongLabel(song, Modifier.weight(1f), prominent = true)
            TextButton(onClick = toggleFavorite) { Text(if (favorite) "Favorited" else "Favorite") }
        }
    }
    val progress: @Composable () -> Unit = {
        Column {
            Slider(
                value = seeking ?: position.coerceIn(0, duration.coerceAtLeast(0)).toFloat(),
                onValueChange = { seeking = it },
                onValueChangeFinished = {
                    seeking?.let { player?.seekTo(it.toLong()) }
                    seeking = null
                },
                valueRange = 0f..duration.coerceAtLeast(1).toFloat(),
                enabled = duration > 0 && player?.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM) == true,
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(time(seeking?.toLong() ?: position), color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(time(duration), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    val transport: @Composable () -> Unit = {
        Column {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { player?.seekToPrevious() }) { Text("Previous") }
                Button(onClick = playPause, modifier = Modifier.heightIn(min = 54.dp)) {
                    Text(if (playing) "Pause" else "Play")
                }
                TextButton(onClick = { player?.seekToNext() }) { Text("Next") }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(shuffle, onClick = { player?.shuffleModeEnabled = !shuffle }, label = { Text("Shuffle") })
                FilterChip(repeat != Player.REPEAT_MODE_OFF, onClick = { player?.repeatMode = (repeat + 1) % 3 },
                    label = { Text(when (repeat) {
                        Player.REPEAT_MODE_ONE -> "Repeat one"
                        Player.REPEAT_MODE_ALL -> "Repeat all"
                        else -> "Repeat"
                    }) })
            }
            Row {
                TextButton(onClick = { inspecting = true }) { Text("Signal path") }
                TextButton(onClick = { playbackSettings = true }, enabled = player != null) { Text("Playback options") }
            }
        }
    }
    val lyricsButton: @Composable () -> Unit = {
        TextButton(onClick = { showingLyrics = true }) { Text("Lyrics") }
    }
    if (look != null) {
        RenderLook(look, emptyList(), emptyList(), song, { _, _ -> }) { piece ->
            when (piece) {
                "track-title" -> trackTitle()
                "transport" -> transport()
                "progress" -> progress()
                "lyrics" -> lyricsButton()
                else -> Unit
            }
        }
    } else {
        LazyColumn(verticalArrangement = Arrangement.spacedBy(16.dp), contentPadding = PaddingValues(bottom = 16.dp)) {
            item(key = "artwork", contentType = "artwork") {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    TrackArtwork(song, Modifier.widthIn(max = 430.dp).fillMaxWidth().aspectRatio(1f)
                        .clip(RoundedCornerShape(24.dp)), 960)
                }
            }
            item(key = "title") { trackTitle() }
            item(key = "progress") { progress() }
            item(key = "transport") { transport() }
            item(key = "lyrics") { lyricsButton() }
        }
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
private fun PlaybackOptions(player: MediaController, extras: Bundle, close: () -> Unit) {
    var rate by remember(player) { mutableFloatStateOf(player.playbackParameters.speed) }
    val bypass = extras.getBoolean("blocks.effects.bypass")
    val presets = extras.getStringArrayList("blocks.effects.presets").orEmpty()
    val preset = extras.getInt("blocks.effects.preset", -1)
    var choosingPreset by remember { mutableStateOf(false) }
    fun effect(change: Bundle.() -> Unit) {
        player.sendCustomCommand(effectCommand, Bundle().apply(change))
    }
    val deadline = extras.getLong("blocks.timer.deadline")
    val tracks = extras.getInt("blocks.timer.tracks")
    fun timer(minutes: Int = 0, tracks: Int = 0) {
        player.sendCustomCommand(timerCommand, Bundle().apply {
            putInt("minutes", minutes)
            putInt("tracks", tracks)
        })
        close()
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Playback options") },
        text = {
            LazyColumn {
                item {
                    Text("Speed")
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        for (speed in listOf(0.75f, 1f, 1.25f, 1.5f)) {
                            FilterChip(rate == speed, onClick = { player.setPlaybackSpeed(speed); rate = speed },
                                label = { Text("${speed}×") },
                                enabled = !bypass && player.isCommandAvailable(Player.COMMAND_SET_SPEED_AND_PITCH))
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    FilterChip(bypass, onClick = {
                        effect { putBoolean("bypass", !bypass) }
                        if (!bypass) rate = 1f
                    }, label = { Text("Bypass app effects") })
                    if (presets.isNotEmpty()) {
                        Box {
                            TextButton(onClick = { choosingPreset = true }, enabled = !bypass) {
                                Text("Equalizer · ${presets.getOrNull(preset) ?: "Off"}")
                            }
                            DropdownMenu(choosingPreset, { choosingPreset = false }) {
                                DropdownMenuItem(text = { Text("Off") }, onClick = {
                                    choosingPreset = false
                                    effect { putInt("preset", -1) }
                                })
                                presets.forEachIndexed { index, name ->
                                    DropdownMenuItem(text = { Text(name) }, onClick = {
                                        choosingPreset = false
                                        effect { putInt("preset", index) }
                                    })
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Text("Sleep timer")
                    if (deadline > 0) Text("About ${((deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0) + 59_999) / 60_000} minutes left")
                    if (tracks > 0) Text("$tracks tracks left")
                    Row {
                        TextButton(onClick = { timer(minutes = 15) }) { Text("15 min") }
                        TextButton(onClick = { timer(minutes = 30) }) { Text("30 min") }
                        TextButton(onClick = { timer(minutes = 60) }) { Text("60 min") }
                    }
                    Row {
                        TextButton(onClick = { timer(tracks = 1) }) { Text("End of track") }
                        TextButton(onClick = { timer(tracks = 3) }) { Text("After 3 tracks") }
                    }
                    if (deadline > 0 || tracks > 0) TextButton(onClick = { timer() }) { Text("Cancel timer") }
                }
            }
        },
        confirmButton = { TextButton(onClick = close) { Text("Done") } },
    )
}

@Composable
private fun LyricsDialog(lyrics: LocalLyrics?, publisher: String?, loaded: Boolean, position: Long, seek: (Long) -> Unit, close: () -> Unit) {
    AlertDialog(
        onDismissRequest = close,
        title = {
            Column {
                Text("Lyrics")
                if (publisher != null) Text("Source · $publisher", style = MaterialTheme.typography.bodySmall)
            }
        },
        text = {
            val lines = lyrics?.lines.orEmpty()
            when {
                !loaded -> Text("Looking for lyrics…")
                lyrics == null -> Text("No lyrics found for this track.")
                lines.isEmpty() -> LazyColumn { item { Text(lyrics.plain) } }
                else -> {
                    val search = lines.binarySearchBy(position, selector = LyricLine::timeMs)
                    val active = if (search >= 0) search else -search - 2
                    val list = rememberLazyListState()
                    LaunchedEffect(active) { if (active >= 0) list.scrollToItem((active - 2).coerceAtLeast(0)) }
                    LazyColumn(state = list) {
                        itemsIndexed(lines, key = { index, _ -> index }) { index, line ->
                            Text(
                                line.text.ifBlank { "♪" }, color = if (index == active) MaterialTheme.colorScheme.onSurface
                                    else MaterialTheme.colorScheme.onSurfaceVariant,
                                style = if (index == active) MaterialTheme.typography.titleLarge else MaterialTheme.typography.bodyLarge,
                                modifier = Modifier.fillMaxWidth().clickable { seek(line.timeMs) }.padding(vertical = 10.dp),
                            )
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = close) { Text("Close") } },
    )
}

@Composable
internal fun SongLabel(song: Song, modifier: Modifier, prominent: Boolean = false) {
    Column(modifier) {
        Text(song.title, style = if (prominent) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.titleMedium,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(song.description(), color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

internal fun Song.description() = listOf(artist, album).filter(String::isNotBlank).joinToString(" · ").ifBlank { "Local file" }

private fun MediaFormat.number(key: String) = if (containsKey(key)) getInteger(key) else null

private fun time(ms: Long): String {
    val seconds = ms.coerceAtLeast(0) / 1000
    return "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"
}
