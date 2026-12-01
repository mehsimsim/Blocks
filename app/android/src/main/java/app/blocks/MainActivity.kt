package app.blocks

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.io.File
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionResult
import androidx.media3.session.SessionToken
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private var controller by mutableStateOf<MediaController?>(null)
    private var extras by mutableStateOf(Bundle.EMPTY)
    private var connectionError by mutableStateOf(false)

    @androidx.annotation.OptIn(UnstableApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val token = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        val connection = MediaController.Builder(this, token).setListener(object : MediaController.Listener {
            @androidx.annotation.OptIn(UnstableApi::class)
            override fun onExtrasChanged(controller: MediaController, extras: Bundle) {
                this@MainActivity.extras = extras
            }
        }).buildAsync()
        connection.addListener({
            if (!isDestroyed) {
                try {
                    val player = connection.get()
                    extras = player.sessionExtras
                    controller = player
                } catch (_: Exception) {
                    connectionError = true
                }
            }
        }, ContextCompat.getMainExecutor(this))
        lifecycle.addObserver(object : androidx.lifecycle.DefaultLifecycleObserver {
            override fun onDestroy(owner: androidx.lifecycle.LifecycleOwner) {
                MediaController.releaseFuture(connection)
            }
        })
        setContent {
            BlocksScreen(controller, connectionError, extras)
        }
    }
}

private enum class Section { Home, Library, Queue, Downloads, Player, Blocks }
private val mainSections = listOf(Section.Home, Section.Library, Section.Queue, Section.Downloads)

@Composable
private fun BlocksScreen(player: MediaController?, connectionError: Boolean, extras: Bundle) {
    val catalog = remember(extras) { QueueCatalog.from(extras) }
    val context = LocalContext.current.applicationContext
    val store = remember(context) { MusicStore(context) }
    val local = remember(context) { LocalMusic(context) }
    val scope = rememberCoroutineScope()
    val messages = remember { SnackbarHostState() }
    val blocks = remember(context) {
        val oldChoices = context.getSharedPreferences("block-looks", Context.MODE_PRIVATE)
        BlockLibrary(File(context.filesDir, "blocks")) { oldChoices.getString(it.key, null) }
    }
    var packages by remember(blocks) { mutableStateOf(emptyList<BlockLibrary.Installed>()) }
    var staged by remember(blocks) { mutableStateOf<BlockLibrary.Staged?>(null) }
    var packageBusy by remember(blocks) { mutableStateOf(true) }
    LaunchedEffect(blocks) {
        try {
            packages = withContext(Dispatchers.IO) { blocks.list() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            scope.launch { messages.showSnackbar("Couldn’t read installed add-ons.") }
        } finally {
            packageBusy = false
        }
    }
    fun updatePackages(after: () -> Unit = {}, operation: () -> Unit) {
        if (packageBusy) return
        scope.launch {
            packageBusy = true
            try {
                packages = withContext(Dispatchers.IO) { operation(); blocks.list() }
                after()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                scope.launch { messages.showSnackbar(when (error) {
                    is java.security.NoSuchAlgorithmException -> "This Android version lacks Ed25519 package verification."
                    is IllegalArgumentException -> error.message?.takeUnless { it == "Failed requirement." }
                        ?: "This add-on doesn’t match the supported package format."
                    else -> "Couldn’t update installed add-ons."
                }) }
            } finally {
                packageBusy = false
            }
        }
    }
    val chooseBlock = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && !packageBusy) scope.launch {
            packageBusy = true
            var candidate: BlockLibrary.Staged? = null
            try {
                staged = withContext(Dispatchers.IO) {
                    require(uri.scheme == "content")
                    requireNotNull(context.contentResolver.openInputStream(uri)).use { input ->
                        blocks.stage(input).also { candidate = it }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                val message = when (error) {
                    is java.security.NoSuchAlgorithmException -> "This Android version lacks Ed25519 package verification."
                    is IllegalArgumentException -> error.message?.takeUnless { it == "Failed requirement." }
                        ?: "Couldn’t verify this add-on. Check the package format and signature."
                    else -> "Couldn’t verify this add-on. Check the package format and signature."
                }
                scope.launch { messages.showSnackbar(message) }
            } finally {
                candidate?.takeUnless { it === staged }?.let(blocks::discard)
                packageBusy = false
            }
        }
    }
    DisposableEffect(staged) {
        val candidate = staged
        onDispose { candidate?.let(blocks::discard) }
    }
    var libraries by remember { mutableStateOf<Map<String, List<Song>>>(emptyMap()) }
    var libraryLoaded by remember { mutableStateOf(false) }
    var scanning by remember { mutableStateOf(false) }
    var section by rememberSaveable { mutableStateOf(Section.Home) }
    var previousSection by rememberSaveable { mutableStateOf(Section.Home) }
    fun openPlayer() {
        previousSection = section
        section = Section.Player
    }
    BackHandler(enabled = section == Section.Player) { section = previousSection }
    var queue by remember(player) { mutableStateOf(player?.snapshot() ?: QueueSnapshot()) }
    var isPlaying by remember(player) { mutableStateOf(player?.playWhenReady == true) }
    var position by remember(player) { mutableLongStateOf(player?.currentPosition ?: 0) }
    var duration by remember(player) { mutableLongStateOf(0) }
    val current = queue.entries.getOrNull(queue.index)?.song
    val songs = remember(libraries) { libraries.values.flatten().distinctBy(Song::uri) }
    val historyRevision = extras.getInt("blocks.history.revision")
    var collection by remember { mutableStateOf(CollectionStore.Snapshot()) }
    var collectionRevision by remember { mutableIntStateOf(0) }
    LaunchedEffect(context, historyRevision, collectionRevision) {
        collection = withContext(Dispatchers.IO) {
            runCatching { CollectionStore(context).use { it.snapshot() } }.getOrDefault(collection)
        }
    }
    fun updateCollection(error: String, operation: (CollectionStore) -> Unit) {
        scope.launch {
            try {
                withContext(Dispatchers.IO) { CollectionStore(context).use(operation) }
                collectionRevision += 1
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                messages.showSnackbar(error)
            }
        }
    }
    fun setFavorite(song: Song) {
        val value = song.uri !in collection.favorites
        updateCollection("Couldn’t update favorites.") { it.setFavorite(song.uri, value) }
    }
    fun savePlaylist(name: String) {
        val tracks = queue.entries.map(QueueEntry::song)
        updateCollection("Couldn’t save playlist. Choose a unique name.") { it.savePlaylist(name, tracks) }
    }

    var importPending by remember { mutableStateOf<PlaylistFiles.Imported?>(null) }
    val importPlaylist = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            try {
                importPending = withContext(Dispatchers.IO) { PlaylistFiles.read(context.contentResolver, uri, songs) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                messages.showSnackbar(error.message?.takeIf { error is IllegalArgumentException } ?: "Couldn’t read that playlist.")
            }
        }
    }
    var exportId by rememberSaveable { mutableStateOf<Long?>(null) }
    val exportPlaylist = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("audio/x-mpegurl")) { uri ->
        val playlist = collection.playlists.firstOrNull { it.id == exportId }
        exportId = null
        if (uri != null && playlist != null) scope.launch {
            val saved = withContext(Dispatchers.IO) {
                runCatching { PlaylistFiles.write(context.contentResolver, uri, playlist.entries) }.isSuccess
            }
            messages.showSnackbar(if (saved) "Playlist exported." else "Couldn’t export the playlist.")
        }
    }
    LaunchedEffect(store) {
        libraries = withContext(Dispatchers.IO) { store.libraries() }
        libraryLoaded = true
    }

    fun refreshFolders(added: android.net.Uri? = null) {
        if (scanning) return
        val snapshot = libraries
        scope.launch {
            scanning = true
            try {
                val (updated, failures) = withContext(Dispatchers.IO) {
                    val refreshed = snapshot.toMutableMap()
                    var failed = 0
                    if (added != null) {
                        context.contentResolver.takePersistableUriPermission(added, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    val roots = if (added != null) listOf(added.toString()) else snapshot.keys.toList()
                    for (root in roots) {
                        try {
                            refreshed[root] = local.scan(android.net.Uri.parse(root), snapshot[root].orEmpty())
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            failed += 1
                        }
                    }
                    store.saveLibraries(refreshed)
                    refreshed to failed
                }
                libraries = updated
                if (failures > 0) {
                    messages.showSnackbar("Couldn’t scan $failures folder(s). Check access and try again.")
                } else if (added != null && updated[added.toString()].isNullOrEmpty()) {
                    messages.showSnackbar("No audio files found in that folder.")
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                messages.showSnackbar("Couldn’t scan that folder. Check access and try again.")
            } finally {
                scanning = false
            }
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) refreshFolders(uri)
    }

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                val entries = if (events.contains(Player.EVENT_TIMELINE_CHANGED)) player.queueEntries() else queue.entries
                queue = player.snapshot(entries)
                isPlaying = player.playWhenReady
                position = player.currentPosition
                duration = player.duration.takeUnless { it == C.TIME_UNSET } ?: 0
            }

            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                scope.launch { messages.showSnackbar("Can’t play this file. Check the folder or skip to the next track.") }
            }
        }
        player?.addListener(listener)
        onDispose { player?.removeListener(listener) }
    }

    LaunchedEffect(player, section) {
        if (player != null && section == Section.Player) {
            while (true) {
                position = player.currentPosition
                duration = player.duration.takeUnless { it == C.TIME_UNSET } ?: 0
                delay(250)
            }
        }
    }

    fun playPause() {
        player ?: return
        when {
            player.playWhenReady -> player.pause()
            else -> {
                if (player.playbackState == Player.STATE_IDLE) player.prepare()
                if (player.playbackState == Player.STATE_ENDED) player.seekToDefaultPosition()
                player.play()
            }
        }
    }

    fun playFrom(tracks: List<Song>, index: Int) {
        player ?: return
        if (index !in tracks.indices) return
        player.setMediaItems(tracks.map { it.mediaItem() }, index, 0L)
        player.prepare()
        player.play()
    }

    fun addTrack(song: Song, next: Boolean) {
        player ?: return
        val args = Bundle().apply {
            putString("song", SongJson.write(song).toString())
            putBoolean("next", next)
        }
        val command = player.sendCustomCommand(addTrackCommand, args)
        command.addListener({
            val added = runCatching { command.get().resultCode == SessionResult.RESULT_SUCCESS }.getOrDefault(false)
            if (!added) scope.launch { messages.showSnackbar("Couldn’t add that track to the queue.") }
        }, ContextCompat.getMainExecutor(context))
    }

    fun editQueue(action: QueueAction, id: String, name: String, offset: Int) {
        player ?: return
        val args = Bundle().apply {
            putString("action", action.name)
            putString("queue", catalog.activeId)
            putString("id", id)
            putString("name", name)
            putInt("offset", offset)
        }
        val request = player.sendCustomCommand(queueCommand, args)
        request.addListener({
            val success = runCatching { request.get().resultCode == SessionResult.RESULT_SUCCESS }.getOrDefault(false)
            if (!success) scope.launch { messages.showSnackbar("Couldn’t update the queue. Use a unique name or retry.") }
        }, ContextCompat.getMainExecutor(context))
    }

    fun choice(choice: BlockChoice) = packages.firstOrNull { choice in it.selected }?.block
    val theme = choice(BlockChoice.Theme)?.theme ?: BlockTheme(emptyMap())
    val homeLook = choice(BlockChoice.Home)?.home
    val playerLook = choice(BlockChoice.Player)?.player
    val miniLook = choice(BlockChoice.MiniPlayer)?.miniPlayer
    MaterialTheme(colorScheme = if (section == Section.Blocks) BlockTheme(emptyMap()).scheme() else theme.scheme()) {
        importPending?.let { candidate ->
            val title = if (candidate.skipped == 0) "Import playlist" else "Import ${candidate.tracks.size} matched tracks"
            PlaylistNameDialog(title, candidate.name, { name ->
                updateCollection("Couldn’t import playlist. Choose a unique name.") {
                    it.savePlaylist(name, candidate.tracks)
                }
                importPending = null
            }, details = if (candidate.skipped == 0) null
                else "${candidate.skipped} entries couldn’t be matched to your music folders.") { importPending = null }
        }
        Scaffold(
            snackbarHost = { SnackbarHost(messages) },
            bottomBar = {
                Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background).navigationBarsPadding()) {
                    if (current != null && section != Section.Player) {
                        MiniPlayer(current, miniLook.takeUnless { section == Section.Blocks }, isPlaying,
                            open = ::openPlayer, playPause = ::playPause,
                            next = if (player?.hasNextMediaItem() == true) ({ player.seekToNextMediaItem() }) else null)
                    }
                    Row(Modifier.fillMaxWidth().selectableGroup().padding(horizontal = 10.dp, vertical = 4.dp)) {
                        for (item in mainSections) {
                            val selected = section == item
                            val color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                            Column(
                                Modifier.weight(1f).heightIn(min = 52.dp).clip(RoundedCornerShape(14.dp))
                                    .selectable(selected = selected, role = Role.Tab, onClick = { section = item })
                                    .padding(vertical = 5.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center,
                            ) {
                                Text(
                                    when (item) {
                                        Section.Home -> "⌂"
                                        Section.Library -> "♫"
                                        Section.Queue -> "≡"
                                        Section.Downloads -> "↓"
                                        else -> ""
                                    }, color = color, style = MaterialTheme.typography.titleLarge,
                                    modifier = Modifier.clearAndSetSemantics {},
                                )
                                Text(item.name, color = color, style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
            },
        ) { insets ->
            Column(Modifier.fillMaxSize().padding(insets).padding(horizontal = 20.dp)) {
                if (section == Section.Player) {
                    TextButton(onClick = { section = previousSection }) { Text("Back") }
                } else {
                    Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(section.name, style = MaterialTheme.typography.headlineLarge, modifier = Modifier.weight(1f))
                        if (section == Section.Home) TextButton(onClick = { section = Section.Blocks }) { Text("Add-ons") }
                        if (section == Section.Blocks) TextButton(onClick = { section = Section.Home }) { Text("Back") }
                    }
                }
                if (connectionError) Text("Playback service unavailable. Reopen Blocks to reconnect.", color = MaterialTheme.colorScheme.error)
                when (section) {
                    Section.Home -> if (homeLook == null) {
                        HomeScreen(songs, current, collection.recent, player != null, ::openPlayer,
                            openLibrary = { section = Section.Library }, play = ::playFrom)
                    } else {
                        RenderLook(homeLook, songs, collection.recent, current, ::playFrom)
                    }
                    Section.Blocks -> BlocksManager(
                        packages, staged, packageBusy, choose = { chooseBlock.launch(arrayOf("*/*")) },
                        install = {
                            staged?.let { candidate ->
                                updatePackages(after = { staged = null }) { blocks.install(candidate) }
                            }
                        },
                        discard = { if (!packageBusy) staged = null },
                        select = { part, id -> updatePackages { blocks.select(part, id) } },
                        reset = { updatePackages { blocks.restoreDefault() } },
                        restore = { id -> updatePackages { blocks.restorePrevious(id) } },
                        remove = { id -> updatePackages { blocks.remove(id) } },
                        toggleLyrics = { source -> updatePackages { blocks.toggleLyrics(source) } },
                        moveLyricsEarlier = { source -> updatePackages { blocks.moveLyricsEarlier(source) } },
                    )
                    Section.Library -> LibraryScreen(
                        songs, scanning, libraryLoaded, player != null,
                        openFolder = { picker.launch(null) }, refresh = { refreshFolders() }, hasFolders = libraries.isNotEmpty(),
                        playFrom = ::playFrom, addTrack = ::addTrack,
                        favorites = collection.favorites, mostPlayed = collection.mostPlayed, favorite = ::setFavorite,
                        playlists = collection.playlists,
                        importPlaylist = { importPlaylist.launch(arrayOf("*/*")) },
                        exportPlaylist = { playlist ->
                            exportId = playlist.id
                            exportPlaylist.launch(playlist.name.replace('/', '_') + ".m3u8")
                        },
                        renamePlaylist = { id, name ->
                            updateCollection("Couldn’t rename playlist. Choose a unique name.") { it.renamePlaylist(id, name) }
                        },
                        removePlaylist = { id ->
                            updateCollection("Couldn’t remove playlist.") { it.removePlaylist(id) }
                        },
                        editPlaylist = { id, entry, offset ->
                            updateCollection("Couldn’t save playlist changes.") { it.editPlaylist(id, entry, offset) }
                        },
                    )
                    Section.Player -> if (current == null) {
                        Text("Choose a track from your library.")
                    } else {
                        PlayerScreen(
                            current, player, isPlaying, position, duration, queue.shuffle, queue.repeat, ::playPause, playerLook, extras, current.uri in collection.favorites, { setFavorite(current) },
                            lookupLyrics = blocks::findModuleLyrics,
                        )
                    }
                    Section.Queue -> QueueScreen(queue, catalog, player != null, ::editQueue, ::savePlaylist)
                    Section.Downloads -> DownloadsScreen(player != null, messages) { playFrom(listOf(it), 0) }
                }
            }
        }
    }
}
