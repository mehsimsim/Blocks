package app.blocks

import android.app.PendingIntent
import android.content.Intent
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.source.ShuffleOrder.DefaultShuffleOrder
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.pow

internal val addTrackCommand = SessionCommand("app.blocks.ADD_TRACK", Bundle.EMPTY)
internal val effectCommand = SessionCommand("app.blocks.EFFECTS", Bundle.EMPTY)
internal val timerCommand = SessionCommand("app.blocks.TIMER", Bundle.EMPTY)
internal val queueCommand = SessionCommand("app.blocks.QUEUE", Bundle.EMPTY)
internal val queueBackupCommand = SessionCommand("app.blocks.QUEUE_BACKUP", Bundle.EMPTY)

internal fun Player.queueEntries() = List(mediaItemCount) {
    val item = getMediaItemAt(it)
    QueueEntry(Song.from(item), item.mediaId)
}

internal fun Player.snapshot(entries: List<QueueEntry> = queueEntries(), order: List<String> = emptyList()) = QueueSnapshot(
    entries = entries,
    index = currentMediaItemIndex,
    position = currentPosition.coerceAtLeast(0),
    shuffle = shuffleModeEnabled,
    repeat = repeatMode,
    shuffleOrder = order,
)

internal fun Player.load(snapshot: QueueSnapshot) {
    repeatMode = snapshot.repeat.takeIf { it in Player.REPEAT_MODE_OFF..Player.REPEAT_MODE_ALL }
        ?: Player.REPEAT_MODE_OFF
    shuffleModeEnabled = snapshot.shuffle
    if (snapshot.entries.isEmpty()) {
        clearMediaItems()
        return
    }
    setMediaItems(
        snapshot.entries.map { it.song.mediaItem(it.id) },
        snapshot.index.coerceIn(snapshot.entries.indices),
        snapshot.position.coerceAtLeast(0),
    )
    prepare()
}

@androidx.annotation.OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {
    private lateinit var player: ExoPlayer
    private lateinit var store: QueueStore
    private lateinit var catalog: QueueCatalog
    private var decoderName: String? = null
    private var route: AudioDeviceInfo? = null
    private var mixerFormats: List<String>? = null
    private var mixerScan: Job? = null
    private var output: AudioSink.AudioTrackConfig? = null
    private lateinit var renderers: BlocksRenderers
    private lateinit var effects: PlaybackEffects
    private val gainCache = android.util.LruCache<Pair<String, Long>, Gains>(64)
    private data class Gains(val track: Float?, val album: Float?)
    private var gainScan: Job? = null
    private var gainSource: Pair<String, Long>? = null
    private var activeGain: Float? = null
    private var session: MediaSession? = null
    private val handler = Handler(Looper.getMainLooper())
    private var timerDeadline = 0L
    private var remainingTracks = 0
    private val stopOnTimer = Runnable { stopForTimer() }
    private var lastSnapshot: QueueSnapshot? = null
    private var undoRemoval: QueueRemoval? = null
    private val historyJobs = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob())
    private var historyRevision = 0
    private var listeningItem: MediaItem? = null
    private var listeningDuration = Long.MAX_VALUE
    private var listeningSince = 0L
    private var listenedMs = 0L
    private var counted = false

    private val callbacks = object : MediaSession.Callback {
        override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult {
            val allowed = MediaSession.ConnectionResult.AcceptedResultBuilder(session)
            if (controller.uid != applicationInfo.uid) {
                if (!controller.isTrusted) return MediaSession.ConnectionResult.reject()
                return allowed.setAvailablePlayerCommands(
                    session.player.availableCommands.buildUpon().remove(Player.COMMAND_CHANGE_MEDIA_ITEMS).build(),
                ).build()
            }
            val commands = MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon()
                .add(addTrackCommand).add(queueCommand).add(queueBackupCommand).add(timerCommand).add(effectCommand).build()
            return allowed.setAvailableSessionCommands(commands).build()
        }

        override fun onPostConnect(session: MediaSession, controller: MediaSession.ControllerInfo) {
            if (controller.uid == applicationInfo.uid) session.setSessionExtras(controller, extras())
        }

        @Suppress("OVERRIDE_DEPRECATION")
        override fun onPlayerCommandRequest(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            playerCommand: Int,
        ): Int = if (effects.bypass && playerCommand == Player.COMMAND_SET_SPEED_AND_PITCH) {
            SessionError.ERROR_PERMISSION_DENIED
        } else {
            SessionResult.RESULT_SUCCESS
        }

        override fun onAddMediaItems(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: List<MediaItem>,
        ): ListenableFuture<List<MediaItem>> {
            if (controller.uid != applicationInfo.uid) {
                return Futures.immediateFailedFuture(SecurityException("Only Blocks may change the queue."))
            }
            val resolved = mediaItems.map { item ->
                val uri = Song.playbackUri(item)
                if (uri?.scheme != "content") return Futures.immediateFailedFuture(IllegalArgumentException("Expected a folder document"))
                item.buildUpon().setUri(uri).build()
            }
            return Futures.immediateFuture(resolved)
        }

        override fun onSetMediaItems(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: List<MediaItem>,
            startIndex: Int,
            startPositionMs: Long,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            val resolved = onAddMediaItems(session, controller, mediaItems)
            return Futures.transform(resolved, { items ->
                if (catalog.activeId != defaultQueueId) switchQueue(defaultQueueId)
                player.shuffleModeEnabled = false
                publishExtras()
                MediaSession.MediaItemsWithStartPosition(checkNotNull(items), startIndex, startPositionMs)
            }, com.google.common.util.concurrent.MoreExecutors.directExecutor())
        }

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            command: SessionCommand,
            args: Bundle,
        ): ListenableFuture<SessionResult> {
            if (controller.uid == applicationInfo.uid && command == effectCommand) {
                val changed = when {
                    args.containsKey("preset") -> effects.choose(args.getInt("preset"))
                    args.containsKey("bypass") -> effects.bypass(args.getBoolean("bypass")).also {
                        if (it) player.playbackParameters = effects.tuning()
                    }
                    args.containsKey("gain") -> GainMode.entries.firstOrNull { it.name == args.getString("gain") }
                        ?.let { effects.selectGain(it); true } ?: false
                    else -> false
                }
                if (changed) {
                    updateGain(force = true)
                    publishExtras()
                }
                return Futures.immediateFuture(SessionResult(if (changed) SessionResult.RESULT_SUCCESS else SessionError.ERROR_BAD_VALUE))
            }
            if (controller.uid == applicationInfo.uid && command == timerCommand) {
                val minutes = args.getInt("minutes")
                val tracks = args.getInt("tracks")
                if (minutes !in 0..120 || tracks !in 0..20 || (minutes != 0 && tracks != 0)) {
                    return Futures.immediateFuture(SessionResult(SessionError.ERROR_BAD_VALUE))
                }
                handler.removeCallbacks(stopOnTimer)
                timerDeadline = if (minutes > 0) SystemClock.elapsedRealtime() + minutes * 60_000L else 0L
                remainingTracks = tracks
                player.pauseAtEndOfMediaItems = tracks == 1
                if (minutes > 0) handler.postDelayed(stopOnTimer, minutes * 60_000L)
                publishExtras()
                return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
            }
            if (controller.uid == applicationInfo.uid && command == queueCommand) {
                val result = if (changeQueue(args)) SessionResult.RESULT_SUCCESS else SessionError.ERROR_BAD_VALUE
                return Futures.immediateFuture(SessionResult(result))
            }
            if (controller.uid == applicationInfo.uid && command == queueBackupCommand) {
                if (args.getBoolean("checkpoint")) {
                    persist(timelineChanged = true)
                    return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                }
                val imported = args.getString("restore")?.let(QueueRestoreRequests::take)
                    ?: return Futures.immediateFuture(SessionResult(SessionError.ERROR_BAD_VALUE))
                val skipped = importQueues(imported)
                return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS,
                    Bundle().apply { putInt("skipped", skipped) }))
            }
            if (command != addTrackCommand || controller.uid != applicationInfo.uid) {
                return super.onCustomCommand(session, controller, command, args)
            }
            val song = runCatching { SongJson.read(org.json.JSONObject(args.getString("song").orEmpty())) }.getOrNull()
            if (song == null || Uri.parse(song.uri).scheme != "content") {
                return Futures.immediateFuture(SessionResult(SessionError.ERROR_BAD_VALUE))
            }
            insert(song, args.getBoolean("next"))
            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
        }
    }

    private fun importQueues(queues: List<PreparedQueue>): Int {
        val ids = catalog.queues.mapTo(hashSetOf(), NamedQueue::id)
        val names = catalog.queues.mapTo(hashSetOf()) { it.name.lowercase() }
        val added = mutableListOf<PreparedQueue>()
        var skipped = 0
        for (entry in queues) {
            if (!ids.add(entry.queue.id)) continue
            if (catalog.queues.size + added.size >= 100) {
                skipped++
                continue
            }
            var name = entry.queue.name
            var version = 2
            while (!names.add(name.lowercase())) {
                val suffix = " ($version)"
                name = entry.queue.name.take(60 - suffix.length) + suffix
                version++
            }
            added += entry.copy(queue = entry.queue.copy(name = name))
        }
        if (added.isNotEmpty()) {
            val next = catalog.copy(queues = catalog.queues + added.map(PreparedQueue::queue))
            store.saveImported(next, added)
            catalog = next
            publishExtras()
        }
        return skipped
    }

    private fun changeQueue(args: Bundle): Boolean {
        val action = QueueAction.entries.firstOrNull { it.name == args.getString("action") } ?: return false
        val id = args.getString("id").orEmpty()
        val name = args.getString("name").orEmpty().trim()
        val existing = catalog.queues.firstOrNull { it.id == id }
        when (action) {
            QueueAction.Create, QueueAction.Duplicate, QueueAction.Rename -> {
                if (name.isBlank() || name.length > 60 || catalog.queues.any {
                        (action != QueueAction.Rename || it.id != id) && it.name.equals(name, ignoreCase = true)
                    }
                ) return false
                if (action == QueueAction.Rename) {
                    if (existing == null) return false
                    catalog = catalog.copy(queues = catalog.queues.map {
                        if (it.id == id) it.copy(name = name) else it
                    })
                    store.saveCatalog(catalog)
                } else {
                    if (catalog.queues.size >= 100) return false
                    persist(timelineChanged = true)
                    val entry = NamedQueue(java.util.UUID.randomUUID().toString(), name)
                    val old = lastSnapshot
                    val saved = if (action == QueueAction.Duplicate && old != null) {
                        val entries = old.entries.map { QueueEntry(it.song) }
                        val ids = old.entries.zip(entries).associate { (original, copy) -> original.id to copy.id }
                        old.copy(entries = entries, shuffleOrder = old.shuffleOrder.mapNotNull(ids::get))
                    } else QueueSnapshot()
                    catalog = catalog.copy(queues = catalog.queues + entry)
                    store.saveCatalog(catalog, added = entry.id to saved)
                    switchQueue(entry.id)
                }
            }
            QueueAction.Switch -> {
                if (existing == null) return false
                switchQueue(id)
            }
            QueueAction.Delete -> {
                if (existing == null || id == defaultQueueId) return false
                if (id == catalog.activeId) switchQueue(defaultQueueId)
                catalog = catalog.copy(queues = catalog.queues.filter { it.id != id })
                store.saveCatalog(catalog, removed = id)
            }
            QueueAction.Clear -> {
                if (args.getString("queue") != catalog.activeId || player.mediaItemCount == 0) return false
                val removal = removal(player.queueEntries().map(QueueEntry::id).toSet())
                player.pause()
                player.clearMediaItems()
                undoRemoval = removal
                publishExtras()
                return true
            }
            QueueAction.RemoveSelected -> {
                if (args.getString("queue") != catalog.activeId) return false
                val ids = args.getStringArrayList("selected") ?: return false
                if (ids.isEmpty() || ids.size > 1_000) return false
                val selected = ids.toSet()
                val count = player.mediaItemCount
                val indices = (0 until count).filter { player.getMediaItemAt(it).mediaId in selected }
                if (indices.size != selected.size) return false
                val removal = removal(selected)
                if (indices.size == count) player.pause()
                var end = indices.last() + 1
                var start = end - 1
                for (index in indices.asReversed().drop(1)) {
                    if (index + 1 != start) {
                        player.removeMediaItems(start, end)
                        end = index + 1
                    }
                    start = index
                }
                player.removeMediaItems(start, end)
                undoRemoval = removal
                publishExtras()
                return true
            }
            QueueAction.UndoRemoval -> {
                if (args.getString("queue") != catalog.activeId) return false
                val undo = undoRemoval ?: return false
                val remaining = List(player.mediaItemCount) { player.getMediaItemAt(it).mediaId }
                if (undo.queueId != catalog.activeId || remaining != undo.remaining) return false
                undoRemoval = null
                if (remaining.isEmpty()) {
                    restore(undo.before.copy(shuffle = player.shuffleModeEnabled, repeat = player.repeatMode))
                } else {
                    for ((index, entries) in undo.insertions()) {
                        player.addMediaItems(index, entries.map { it.song.mediaItem(it.id) })
                    }
                    restoreShuffleOrder(undo.before)
                }
                publishExtras()
                return true
            }
            QueueAction.Play, QueueAction.Move, QueueAction.MoveTo, QueueAction.Remove -> {
                if (args.getString("queue") != catalog.activeId) return false
                val index = (0 until player.mediaItemCount).firstOrNull {
                    player.getMediaItemAt(it).mediaId == id
                } ?: return false
                when (action) {
                    QueueAction.Play -> {
                        player.seekToDefaultPosition(index)
                        if (player.playbackState == Player.STATE_IDLE) player.prepare()
                        player.play()
                    }
                    QueueAction.Move -> {
                        val offset = args.getInt("offset")
                        val target = index + offset
                        if ((offset != -1 && offset != 1) || target !in 0 until player.mediaItemCount) return false
                        player.moveMediaItem(index, target)
                    }
                    QueueAction.MoveTo -> {
                        val targetId = args.getString("target")
                        val target = (0 until player.mediaItemCount).firstOrNull {
                            player.getMediaItemAt(it).mediaId == targetId
                        } ?: return false
                        if (target != index) player.moveMediaItem(index, target)
                    }
                    QueueAction.Remove -> {
                        val removal = removal(setOf(id))
                        if (player.mediaItemCount == 1) player.pause()
                        player.removeMediaItem(index)
                        undoRemoval = removal
                        publishExtras()
                    }
                    else -> return false
                }
                return true
            }
        }
        publishExtras()
        return true
    }

    private fun switchQueue(id: String) {
        if (catalog.activeId == id) return
        undoRemoval = null
        trackListen()
        player.removeListener(listener)
        persist(timelineChanged = true)
        player.pause()
        val saved = store.load(id)
        restore(saved)
        catalog = catalog.copy(activeId = id)
        store.saveCatalog(catalog)
        lastSnapshot = saved
        resetListen()
        player.addListener(listener)
        updateGain()
    }

    private fun restore(snapshot: QueueSnapshot) {
        player.load(snapshot)
        restoreShuffleOrder(snapshot)
    }

    private fun restoreShuffleOrder(snapshot: QueueSnapshot) {
        val indices = snapshot.entries.mapIndexed { index, entry -> entry.id to index }.toMap()
        val order = snapshot.shuffleOrder.mapNotNull(indices::get)
        if (order.size == indices.size && order.isNotEmpty() && order.toSet().size == indices.size) {
            player.setShuffleOrder(DefaultShuffleOrder(order.toIntArray(), System.nanoTime()))
        }
    }

    private fun stopForTimer() {
        handler.removeCallbacks(stopOnTimer)
        timerDeadline = 0
        remainingTracks = 0
        player.pauseAtEndOfMediaItems = false
        player.pause()
        publishExtras()
    }

    private fun extras() = Bundle().apply {
        catalog.writeTo(this)
        putBoolean("blocks.queue.undo", undoRemoval != null)
        effects.writeTo(this)
        activeGain?.let { putFloat("blocks.audio.applied-gain-db", it) }
        putString("blocks.audio.decoder", decoderName)
        route?.let { device ->
            putString("blocks.audio.route", device.productName.toString())
            putString("blocks.audio.route-kind", device.routeLabel())
        }
        mixerFormats?.let { putStringArrayList("blocks.audio.usb-mixers", ArrayList(it)) }
        putInt("blocks.audio.output-rate", output?.sampleRate ?: 0)
        putInt("blocks.audio.output-encoding", output?.encoding ?: 0)
        putInt("blocks.audio.output-channels", output?.channelConfig?.let(Integer::bitCount) ?: 0)
        putBoolean("blocks.audio.output-offload", output?.offload == true)
        putLong("blocks.timer.deadline", timerDeadline)
        putInt("blocks.timer.tracks", remainingTracks)
        putInt("blocks.history.revision", historyRevision)
    }

    private fun publishExtras() {
        val current = session ?: return
        val extras = extras()
        current.connectedControllers.filter { it.uid == applicationInfo.uid }.forEach {
            current.setSessionExtras(it, extras)
        }
    }

    private fun updateRoute(device: AudioDeviceInfo?) {
        if (route?.id == device?.id) return
        route = device
        mixerFormats = null
        mixerScan?.cancel()
        publishExtras()
        if (device?.routeLabel() != "USB" || android.os.Build.VERSION.SDK_INT < 34) return
        mixerScan = historyJobs.launch {
            val formats = withContext(Dispatchers.IO) {
                runCatching { getSystemService(AudioManager::class.java).usbMixerFormats(device) }.getOrNull()
            }
            if (route?.id == device.id) {
                mixerFormats = formats
                publishExtras()
            }
        }
    }

    private fun applyGain(tags: Gains?) {
        activeGain = when {
            effects.bypass || effects.gainMode == GainMode.Off -> null
            effects.gainMode == GainMode.Album -> tags?.album ?: tags?.track
            else -> tags?.track
        }?.takeIf { it.isFinite() && it in -48f..0f }
        player.volume = activeGain?.let { 10f.pow(it / 20f) } ?: 1f
    }

    private fun updateGain(force: Boolean = false) {
        val song = player.currentMediaItem?.let(Song::from)
        val key = if (effects.bypass || effects.gainMode == GainMode.Off || song == null) null
            else song.uri to song.modified
        if (!force && key == gainSource) return
        gainSource = key
        gainScan?.cancel()
        val cached = key?.let(gainCache::get)
        applyGain(cached)
        publishExtras()
        if (key == null || cached != null) return
        gainScan = historyJobs.launch {
            val tags = withContext(Dispatchers.IO) {
                NativeFlac.source(contentResolver, Uri.parse(key.first)).let { Gains(it?.trackGainDb, it?.albumGainDb) }
            }
            if (gainSource == key) {
                gainCache.put(key, tags)
                applyGain(tags)
                publishExtras()
            }
        }
    }

    private fun insert(song: Song, next: Boolean) {
        val count = player.mediaItemCount
        val current = player.currentMediaItemIndex
        val index = if (next && count > 0) current + 1 else count
        val order = if (player.shuffleModeEnabled && count > 0) {
            val timeline = player.currentTimeline
            buildList {
                var step = timeline.getFirstWindowIndex(true)
                while (step != C.INDEX_UNSET) {
                    add(if (step >= index) step + 1 else step)
                    if (next && step == current) add(index)
                    step = timeline.getNextWindowIndex(step, Player.REPEAT_MODE_OFF, true)
                }
                if (!next) add(index)
            }.toIntArray()
        } else null
        player.addMediaItem(index, song.mediaItem())
        if (order != null && order.size == count + 1) {
            player.setShuffleOrder(DefaultShuffleOrder(order, System.nanoTime()))
        }
        if (player.playbackState == Player.STATE_IDLE) player.prepare()
    }

    private fun resetListen() {
        listeningItem = player.currentMediaItem
        listeningDuration = player.duration.takeIf { it > 0 } ?: Long.MAX_VALUE
        listeningSince = if (player.isPlaying) SystemClock.elapsedRealtime() else 0L
        listenedMs = 0L
        counted = false
    }

    private fun trackListen() {
        val item = player.currentMediaItem
        if (item?.mediaId != listeningItem?.mediaId) {
            finishListen()
            resetListen()
        }
        listeningDuration = player.duration.takeIf { it > 0 } ?: Long.MAX_VALUE
        finishListen()
        listeningSince = if (player.isPlaying) SystemClock.elapsedRealtime() else 0L
    }

    private fun finishListen() {
        val item = listeningItem ?: return
        val now = SystemClock.elapsedRealtime()
        if (listeningSince > 0) listenedMs += (now - listeningSince).coerceAtLeast(0)
        listeningSince = 0L
        if (!counted && listenedMs >= minOf(30_000L, (listeningDuration / 2).coerceAtLeast(1))) {
            counted = true
            val song = Song.from(item)
            if (song.uri.isBlank()) return
            historyJobs.launch {
                val saved = withContext(Dispatchers.IO) {
                    runCatching { CollectionStore(this@PlaybackService).use { it.record(song, System.currentTimeMillis()) } }
                        .isSuccess
                }
                if (saved) {
                    historyRevision += 1
                    publishExtras()
                }
            }
        }
    }

    private val checkpoint = object : Runnable {
        override fun run() {
            if (timerDeadline > 0 && SystemClock.elapsedRealtime() >= timerDeadline) stopForTimer()
            if (player.isPlaying) {
                trackListen()
                persist()
            }
            handler.postDelayed(this, 5_000)
        }
    }

    private val listener = object : Player.Listener {
        override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) {
            effects.rememberTuning(playbackParameters)
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            finishListen()
            resetListen()
            updateGain()
            if (remainingTracks > 0 &&
                (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO || reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT)
            ) {
                remainingTracks -= 1
                if (remainingTracks == 0) {
                    stopForTimer()
                } else {
                    player.pauseAtEndOfMediaItems = remainingTracks == 1
                    publishExtras()
                }
            }
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (!playWhenReady && remainingTracks == 1 && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM) {
                stopForTimer()
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_ENDED && remainingTracks > 0) stopForTimer()
        }

        override fun onEvents(player: Player, events: Player.Events) {
            if (timerDeadline > 0 && SystemClock.elapsedRealtime() >= timerDeadline) stopForTimer()
            if (events.contains(Player.EVENT_TIMELINE_CHANGED)) {
                val undo = undoRemoval
                if (undo != null && (player.mediaItemCount != undo.remaining.size ||
                        undo.remaining.indices.any { player.getMediaItemAt(it).mediaId != undo.remaining[it] })) {
                    undoRemoval = null
                    publishExtras()
                }
            }
            if (events.contains(Player.EVENT_IS_PLAYING_CHANGED)) trackListen()
            if (events.containsAny(
                    Player.EVENT_TIMELINE_CHANGED, Player.EVENT_POSITION_DISCONTINUITY,
                    Player.EVENT_PLAY_WHEN_READY_CHANGED, Player.EVENT_REPEAT_MODE_CHANGED,
                    Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED,
                )
            ) persist(events.contains(Player.EVENT_TIMELINE_CHANGED))
        }
    }

    override fun onCreate() {
        super.onCreate()
        store = QueueStore(this)
        catalog = store.catalog()
        val saved = store.load(catalog.activeId)
        effects = PlaybackEffects(this)
        renderers = BlocksRenderers(
            this,
            onRouteChanged = ::updateRoute,
            onTrackCreated = { sessionId ->
                effects.attach(sessionId)
                publishExtras()
            },
        )
        player = ExoPlayer.Builder(this, renderers).build().apply {
            setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(),
                true,
            )
            setHandleAudioBecomingNoisy(true)
            addAnalyticsListener(object : AnalyticsListener {
                override fun onAudioTrackInitialized(eventTime: AnalyticsListener.EventTime, audioTrackConfig: AudioSink.AudioTrackConfig) {
                    output = audioTrackConfig
                    publishExtras()
                }

                override fun onAudioTrackReleased(eventTime: AnalyticsListener.EventTime, audioTrackConfig: AudioSink.AudioTrackConfig) {
                    if (output === audioTrackConfig) {
                        output = null
                        publishExtras()
                    }
                }

                override fun onAudioDecoderInitialized(
                    eventTime: AnalyticsListener.EventTime,
                    decoderName: String,
                    initializedTimestampMs: Long,
                    initializationDurationMs: Long,
                ) {
                    this@PlaybackService.decoderName = decoderName
                    publishExtras()
                }

                override fun onAudioDecoderReleased(eventTime: AnalyticsListener.EventTime, decoderName: String) {
                    if (this@PlaybackService.decoderName == decoderName) {
                        this@PlaybackService.decoderName = null
                        publishExtras()
                    }
                }
            })
        }
        player.playbackParameters = effects.tuning()
        restore(saved)
        updateGain()
        lastSnapshot = saved
        player.addListener(listener)
        val activity = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        session = MediaSession.Builder(this, player).setSessionActivity(activity).setCallback(callbacks).build()
        publishExtras()
        handler.postDelayed(checkpoint, 5_000)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onDestroy() {
        handler.removeCallbacks(checkpoint)
        handler.removeCallbacks(stopOnTimer)
        historyJobs.cancel()
        persist(timelineChanged = true)
        player.removeListener(listener)
        session?.release()
        session = null
        player.release()
        renderers.releaseObserver()
        effects.close()
        super.onDestroy()
    }

    private fun shuffleOrder(entries: List<QueueEntry>): List<String> {
        val timeline = player.currentTimeline
        return buildList {
            var step = timeline.getFirstWindowIndex(true)
            while (step != C.INDEX_UNSET) {
                entries.getOrNull(step)?.let { add(it.id) }
                step = timeline.getNextWindowIndex(step, Player.REPEAT_MODE_OFF, true)
            }
        }
    }

    private fun removal(removed: Set<String>): QueueRemoval {
        val entries = player.queueEntries()
        return QueueRemoval(catalog.activeId, player.snapshot(entries, shuffleOrder(entries)), removed)
    }

    private fun persist(timelineChanged: Boolean = false) {
        val previous = lastSnapshot
        val entries = if (timelineChanged || previous == null) player.queueEntries() else previous.entries
        val order = if (timelineChanged || previous == null || previous.shuffleOrder.size != entries.size) {
            shuffleOrder(entries)
        } else previous.shuffleOrder
        val snapshot = player.snapshot(entries, order)
        if (snapshot != previous) {
            lastSnapshot = snapshot
            store.checkpoint(catalog.activeId, snapshot, previous?.entries != entries)
        }
    }
}
