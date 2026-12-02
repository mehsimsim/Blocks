package app.blocks

import android.content.ComponentName
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import java.io.File
import java.util.concurrent.TimeUnit
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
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
    private var incomingFile by mutableStateOf<Uri?>(null)

    @androidx.annotation.OptIn(UnstableApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        incomingFile = if (savedInstanceState == null) audioFile(intent)
            else savedInstanceState.getString("incoming-audio")?.let(Uri::parse)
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
            BlocksScreen(controller, connectionError, extras, incomingFile) { incomingFile = null }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        incomingFile = audioFile(intent)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        incomingFile?.let { outState.putString("incoming-audio", it.toString()) }
    }

    private fun audioFile(intent: Intent?): Uri? = intent?.data?.takeIf {
        intent.action == Intent.ACTION_VIEW && it.scheme == "content" &&
            intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BlocksScreen(
    player: MediaController?,
    connectionError: Boolean,
    extras: Bundle,
    incomingFile: Uri?,
    consumeIncomingFile: () -> Unit,
) {
    val catalog = remember(extras) { QueueCatalog.from(extras) }
    val activity = LocalContext.current
    val context = activity.applicationContext
    val store = remember(context) { MusicStore(context) }
    val local = remember(context) { LocalMusic(context) }
    val preferences = remember(context) { context.getSharedPreferences("appearance", Context.MODE_PRIVATE) }
    val studio = remember(context) { runCatching { BlockAppearance.bundled(context.assets) }.getOrDefault(BlockAppearance()) }
    var appearance by remember(preferences) {
        mutableStateOf(AppearancePreferences(
            ColorMode.entries.firstOrNull { it.name == preferences.getString("color-mode", null) } ?: ColorMode.System,
            preferences.getBoolean("reduce-motion", false), preferences.getBoolean("cover-accents", true),
        ))
    }
    fun setAppearance(value: AppearancePreferences) {
        appearance = value
        preferences.edit().putString("color-mode", value.colorMode.name)
            .putBoolean("reduce-motion", value.reduceMotion).putBoolean("cover-accents", value.coverAccents).apply()
    }
    val scope = rememberCoroutineScope()
    val messages = remember { SnackbarHostState() }
    val transfers = remember(context) { TransferStore(context) }
    var unmetered by remember(transfers) { mutableStateOf(transfers.unmeteredOnly()) }
    var networkBusy by remember { mutableStateOf(false) }
    fun setUnmetered(value: Boolean) {
        if (networkBusy) return
        networkBusy = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) { transfers.setUnmeteredOnly(value) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                launch { messages.showSnackbar("Couldn’t update download preferences.") }
            } finally {
                unmetered = transfers.unmeteredOnly()
                networkBusy = false
            }
        }
    }
    val blocks = remember(context) {
        val oldChoices = context.getSharedPreferences("block-looks", Context.MODE_PRIVATE)
        BlockLibrary(File(context.filesDir, "blocks")) { oldChoices.getString(it.key, null) }
    }
    var packages by remember(blocks) { mutableStateOf(emptyList<BlockLibrary.Installed>()) }
    var staged by remember(blocks) { mutableStateOf<BlockLibrary.Staged?>(null) }
    var packageBusy by remember(blocks) { mutableStateOf(true) }
    var backupBusy by remember { mutableStateOf(false) }
    var restorePending by remember { mutableStateOf<LibraryBackup?>(null) }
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
        if (packageBusy || backupBusy) return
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
    fun stagePackage(operation: suspend () -> BlockLibrary.Staged) {
        if (packageBusy || backupBusy || staged != null) return
        packageBusy = true
        scope.launch {
            var candidate: BlockLibrary.Staged? = null
            try {
                staged = withContext(Dispatchers.IO) { operation().also { candidate = it } }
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
    val chooseBlock = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) stagePackage {
            require(uri.scheme == "content")
            requireNotNull(context.contentResolver.openInputStream(uri)).use(blocks::stage)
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
    var addOnsReturn by rememberSaveable { mutableStateOf(Section.Home) }
    var settingsReturn by rememberSaveable { mutableStateOf(Section.Home) }
    val screenState = rememberSaveableStateHolder()
    fun openSettings() {
        settingsReturn = section
        section = Section.Settings
    }
    fun openAddOns() {
        addOnsReturn = section
        section = Section.Blocks
    }
    fun openPlayer() {
        previousSection = section
        section = Section.Player
    }
    BackHandler(enabled = section in setOf(Section.Player, Section.Blocks, Section.Settings)) {
        section = when (section) {
            Section.Player -> previousSection
            Section.Blocks -> addOnsReturn
            else -> settingsReturn
        }
    }
    var queue by remember(player) { mutableStateOf(player?.snapshot() ?: QueueSnapshot()) }
    var isPlaying by remember(player) { mutableStateOf(player?.playWhenReady == true) }
    var position by remember(player) { mutableLongStateOf(player?.currentPosition ?: 0) }
    val readPosition = remember(player) { { position } }
    var duration by remember(player) { mutableLongStateOf(0) }
    val current = queue.entries.getOrNull(queue.index)?.song
    val songs = remember(libraries) { libraries.values.flatten().distinctBy(Song::key) }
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
        val value = song.key !in collection.favorites
        updateCollection("Couldn’t update favorites.") { it.setFavorite(song.key, value) }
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
        libraries = withContext(Dispatchers.IO) {
            runCatching { transfers.recover() }
            store.libraries()
        }
        libraryLoaded = true
    }

    suspend fun queueBackupRequest(args: Bundle): SessionResult? {
        val request = player?.sendCustomCommand(queueBackupCommand, args) ?: return null
        return withContext(Dispatchers.IO) {
            runCatching { request.get(5, TimeUnit.SECONDS) }.getOrNull()
                ?.takeIf { it.resultCode == SessionResult.RESULT_SUCCESS }
        }
    }

    fun runBackup(errorMessage: String, operation: suspend () -> Unit) {
        if (scanning || backupBusy || packageBusy || !libraryLoaded) return
        backupBusy = true
        scope.launch {
            try {
                operation()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                val detail = error.message?.takeUnless { it == "Failed requirement." }
                launch { messages.showSnackbar(if (error is IllegalArgumentException && detail != null) detail else errorMessage) }
            } finally {
                backupBusy = false
            }
        }
    }
    val saveBackup = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) runBackup("Couldn’t save your backup.") {
            val folders = libraries
            val preferencesSnapshot = appearance
            queueBackupRequest(Bundle().apply { putBoolean("checkpoint", true) })
            withContext(Dispatchers.IO) {
                val installed = blocks.list().mapNotNull { entry ->
                    entry.block?.let { SavedModule(it.id, it.fingerprint, it.version, entry.selected) }
                }
                val backup = LibraryBackup(folders, CollectionStore(context).use { it.backup() }, preferencesSnapshot.reduceMotion,
                    installed, blocks.lyricsOrder(), QueueStore(context).backup(), preferencesSnapshot)
                check(uri.scheme == "content")
                checkNotNull(context.contentResolver.openOutputStream(uri, "wt")).use(backup::write)
            }
            scope.launch { messages.showSnackbar("Backup saved.") }
        }
    }
    val openBackup = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) runBackup("Couldn’t read that Blocks backup.") {
            restorePending = withContext(Dispatchers.IO) {
                check(uri.scheme == "content")
                checkNotNull(context.contentResolver.openInputStream(uri)).use(LibraryBackup::read)
            }
        }
    }
    fun restoreBackup(backup: LibraryBackup) {
        restorePending = null
        runBackup("Couldn’t finish restoring the backup. You can retry safely.") {
            val live = libraries
            val (updated, skippedFolders, restoredQueues) = withContext(Dispatchers.IO) {
                val granted = LibraryBackup.grantedRoots(context.contentResolver)
                val combined = live.toMutableMap()
                var skipped = 0
                for (root in backup.library.keys) {
                    if (root !in granted) {
                        skipped++
                    } else if (root !in live || live.getValue(root).isEmpty()) {
                        try {
                            combined[root] = local.scan(Uri.parse(root))
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            skipped++
                        }
                    }
                }
                // Match backup references against Android's actual indexed documents.
                val playable = backup.matchTracks(combined.filterKeys(granted::contains).values.asSequence().flatten())
                CollectionStore(context).use { it.restore(backup.collection, playable) }
                store.saveLibraries(combined)
                Triple(combined, skipped, QueueStore(context).prepare(backup.queues, playable))
            }
            libraries = updated
            collectionRevision += 1
            setAppearance(backup.appearance ?: appearance.copy(reduceMotion = backup.reduceMotion))
            var skippedQueues = backup.queues.size - restoredQueues.size
            if (restoredQueues.isNotEmpty()) {
                val token = QueueRestoreRequests.stage(restoredQueues)
                try {
                    val result = queueBackupRequest(Bundle().apply { putString("restore", token) })
                    skippedQueues += result?.extras?.getInt("skipped") ?: restoredQueues.size
                } finally {
                    QueueRestoreRequests.take(token)
                }
            }
            val (skippedModules, installed) = withContext(Dispatchers.IO) {
                blocks.restoreAppearance(backup.modules, backup.lyricsOrder) to blocks.list()
            }
            packages = installed
            val details = listOfNotNull(
                if (skippedFolders > 0) "$skippedFolders music folder(s) need access." else null,
                if (skippedModules > 0) "$skippedModules add-on(s) didn’t match installed copies." else null,
                if (skippedQueues > 0) "$skippedQueues queue(s) couldn’t be restored." else null,
            )
            scope.launch { messages.showSnackbar((listOf("Backup restored.") + details).joinToString(" ")) }
        }
    }

    fun refreshFolders(added: Uri? = null, onlyRoot: String? = null) {
        if (scanning || backupBusy || !libraryLoaded) return
        val snapshot = libraries
        scanning = true
        scope.launch {
            try {
                val (updated, failures) = withContext(Dispatchers.IO) {
                    val refreshed = snapshot.toMutableMap()
                    var failed = 0
                    if (added != null) {
                        context.contentResolver.takePersistableUriPermission(added, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    val roots = when {
                        added != null -> listOf(added.toString())
                        onlyRoot != null -> listOf(onlyRoot)
                        else -> snapshot.keys.toList()
                    }
                    for (root in roots) {
                        try {
                            refreshed[root] = local.scan(Uri.parse(root), snapshot[root].orEmpty())
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            // Keep the root visible so it can be rescanned or removed.
                            refreshed.putIfAbsent(root, emptyList())
                            failed += 1
                        }
                    }
                    store.saveLibraries(refreshed)
                    refreshed to failed
                }
                libraries = updated
                if (failures > 0) {
                    launch { messages.showSnackbar("Couldn’t scan $failures folder(s). Check access and try again.") }
                } else if (added != null && updated[added.toString()].isNullOrEmpty()) {
                    launch { messages.showSnackbar("No audio files found in that folder.") }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                launch { messages.showSnackbar("Couldn’t scan that folder. Check access and try again.") }
            } finally {
                scanning = false
            }
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) refreshFolders(uri)
    }
    fun removeFolder(root: String) {
        if (scanning || backupBusy || root !in libraries) return
        val updated = libraries - root
        scanning = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    store.saveLibraries(updated)
                    runCatching { context.contentResolver.releasePersistableUriPermission(Uri.parse(root), Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                }
                libraries = updated
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                launch { messages.showSnackbar("Couldn’t remove that folder.") }
            } finally {
                scanning = false
            }
        }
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

    var pendingFile by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(incomingFile) {
        if (incomingFile != null) {
            runCatching { context.contentResolver.takePersistableUriPermission(incomingFile, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            pendingFile = incomingFile.toString()
            consumeIncomingFile()
        }
    }
    val openFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            try {
                require(uri.scheme == "content")
                context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                pendingFile = uri.toString()
            } catch (_: Exception) {
                scope.launch { messages.showSnackbar("Couldn’t access that audio file.") }
            }
        }
    }
    LaunchedEffect(player, pendingFile) {
        val uri = pendingFile?.let(Uri::parse) ?: return@LaunchedEffect
        if (player == null) return@LaunchedEffect
        try {
            val track = withContext(Dispatchers.IO) { local.readSelectedSong(uri) }
            playFrom(listOf(track), 0)
            if (section != Section.Player) openPlayer()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            val message = if (error is IllegalArgumentException) "Choose a supported audio file." else "Couldn’t open that audio file."
            scope.launch { messages.showSnackbar(message) }
        }
        pendingFile = null
    }
    fun shareTrack(song: Song) {
        val uri = Uri.parse(song.uri)
        if (uri.scheme != "content") return
        scope.launch {
            try {
                val mime = withContext(Dispatchers.IO) {
                    context.contentResolver.getType(uri)?.takeIf { it.startsWith("audio/") } ?: "audio/*"
                }
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = mime
                    putExtra(Intent.EXTRA_STREAM, uri)
                    clipData = ClipData.newRawUri(song.title, uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                activity.startActivity(Intent.createChooser(send, "Share audio file"))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                messages.showSnackbar("Couldn’t share that audio file.")
            }
        }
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

    fun editQueue(action: QueueAction, id: String, name: String, offset: Int, selected: List<String> = emptyList(), target: String? = null) {
        player ?: return
        val args = Bundle().apply {
            putString("action", action.name)
            putString("queue", catalog.activeId)
            putString("id", id)
            putString("name", name)
            putInt("offset", offset)
            if (target != null) putString("target", target)
            if (selected.isNotEmpty()) putStringArrayList("selected", ArrayList(selected))
        }
        val request = player.sendCustomCommand(queueCommand, args)
        request.addListener({
            val success = runCatching { request.get().resultCode == SessionResult.RESULT_SUCCESS }.getOrDefault(false)
            if (!success) scope.launch { messages.showSnackbar("Couldn’t update the queue. Use a unique name or retry.") }
        }, ContextCompat.getMainExecutor(context))
    }

    val selectedLooks = remember(packages) {
        packages.flatMap { entry -> entry.selected.mapNotNull { part -> entry.block?.let { part to it } } }.toMap()
    }
    fun look(choice: BlockChoice) = selectedLooks[choice]?.appearance ?: studio
    val protected = section == Section.Blocks || section == Section.Settings
    val authorTheme = selectedLooks[BlockChoice.Theme]?.appearance?.theme
    val light = when (appearance.colorMode) {
        ColorMode.System -> !isSystemInDarkTheme()
        ColorMode.Light -> true
        ColorMode.Dark -> false
    }
    val tint = rememberCoverTint(current.takeIf { appearance.coverAccents && !protected && authorTheme == null })
    val activeTheme = remember(studio, authorTheme, protected) {
        authorTheme.takeUnless { protected } ?: studio.theme ?: BlockTheme(emptyMap())
    }
    val colors = remember(activeTheme, light, tint) {
        activeTheme.scheme(light).withCoverTint(tint)
    }
    val typography = remember(activeTheme.tokens) { activeTheme.tokens.typography() }
    val shapes = remember(activeTheme.tokens) { activeTheme.tokens.shapes() }
    SideEffect {
        (activity as? android.app.Activity)?.window?.let { window ->
            val lightBars = colors.background.luminance() > 0.5f
            WindowCompat.getInsetsController(window, window.decorView).apply {
                isAppearanceLightStatusBars = lightBars
                isAppearanceLightNavigationBars = lightBars
            }
        }
    }
    val upcoming = remember(player, queue.entries, queue.index, queue.shuffle, queue.repeat) {
        player?.currentTimeline?.let { upcomingTracks(it, queue) }.orEmpty()
    }
    val next = player?.takeIf { it.hasNextMediaItem() }?.let { { it.seekToNextMediaItem() } }
    val homeLook = look(BlockChoice.Home).home
    val playerLook = look(BlockChoice.Player).player
    val miniLook = if (protected) studio.miniPlayer else look(BlockChoice.MiniPlayer).miniPlayer
    val page = when (section) {
        Section.Library -> BlockChoice.Library
        Section.Queue -> BlockChoice.Queue
        Section.Downloads -> BlockChoice.Downloads
        else -> null
    }?.let { look(it).pages[it] }
    val style = page?.style ?: PageStyle.Compact
    MaterialTheme(colorScheme = colors, typography = typography, shapes = shapes) {
        restorePending?.let { candidate ->
            AlertDialog(
                onDismissRequest = { restorePending = null },
                title = { Text("Restore backup?") },
                text = { Text("Merge queues, playlists, favorites, and listening history for accessible music. Appearance changes apply to compatible installed add-ons.") },
                confirmButton = { TextButton(onClick = { restoreBackup(candidate) }) { Text("Restore") } },
                dismissButton = { TextButton(onClick = { restorePending = null }) { Text("Cancel") } },
            )
        }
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
        AdaptiveShell(
            section,
            if (section == Section.Player) previousSection else section,
            messages,
            navigate = { section = it },
            mini = {
                if (current != null && section != Section.Player) {
                    MiniPlayer(current, miniLook,
                        isPlaying, open = ::openPlayer, playPause = ::playPause, next = next)
                }
            },
            hasTrack = current != null,
            navigation = if (protected) studio.navigation else look(BlockChoice.Navigation).navigation,
            playbackPane = {
                current?.let { track ->
                    PlaybackPane(track, player != null, isPlaying, upcoming, miniLook,
                        ::playPause, ::openPlayer, { section = Section.Queue }, next,
                        play = { editQueue(QueueAction.Play, it.id, "", 0) })
                }
            },
        ) { hasPlaybackPane ->
            Column(Modifier.fillMaxSize().padding(horizontal = 20.dp)) {
                if (section != Section.Settings) {
                    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (section == Section.Player || section == Section.Blocks) {
                            StudioIconButton("Back", StudioSymbol.Back, {
                                section = if (section == Section.Player) previousSection else addOnsReturn
                            })
                        }
                        Text(page?.heading ?: section.title, style = if (section == Section.Player)
                            MaterialTheme.typography.titleLarge else MaterialTheme.typography.headlineLarge,
                            modifier = Modifier.weight(1f).semantics { heading() })
                        if (section != Section.Blocks && section != Section.Player) {
                            if (section == Section.Home) StudioIconButton("Add-ons", StudioSymbol.Modules, ::openAddOns)
                            StudioIconButton("Settings", StudioSymbol.Settings, ::openSettings)
                        }
                    }
                }
                if (connectionError) Text("Playback service unavailable. Reopen Blocks to reconnect.", color = MaterialTheme.colorScheme.error)
                screenState.SaveableStateProvider(section.name) { when (section) {
                    Section.Home -> if (homeLook == null) {
                        HomeScreen(songs, if (hasPlaybackPane) null else current, collection.recent, player != null, ::openPlayer,
                            openLibrary = { section = Section.Library }, play = ::playFrom)
                    } else {
                        RenderLook(homeLook, if (hasPlaybackPane) null else current,
                            home = HomeLookData(songs, collection.recent, collection.favorites, player != null, ::openPlayer,
                                { section = Section.Library }, ::playFrom))
                    }
                    Section.Blocks -> BlocksManager(
                        packages, studio, staged, packageBusy || backupBusy, choose = { chooseBlock.launch(arrayOf("*/*")) },
                        download = { link -> stagePackage { blocks.stageFromLink(link) } },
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
                        songs, scanning || backupBusy, libraryLoaded, player != null, style,
                        openFolder = { picker.launch(null) }, refresh = { refreshFolders() }, hasFolders = libraries.isNotEmpty(),
                        openFile = { openFile.launch(arrayOf("audio/*", "application/octet-stream")) },
                        playFrom = ::playFrom, addTrack = ::addTrack,
                        favorites = collection.favorites, mostPlayed = collection.mostPlayed, favorite = ::setFavorite,
                        share = ::shareTrack,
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
                            current, player, isPlaying, readPosition, duration, queue.shuffle, queue.repeat, ::playPause,
                            playerLook, extras, current.key in collection.favorites, { setFavorite(current) },
                            share = { shareTrack(current) }.takeIf { Uri.parse(current.uri).scheme == "content" },
                            lookupLyrics = blocks::findModuleLyrics, reduceMotion = appearance.reduceMotion,
                            coverMotion = activeTheme.tokens.coverMotion,
                            openQueue = { section = Section.Queue },
                        )
                    }
                    Section.Queue -> QueueScreen(
                        queue, catalog, player != null, extras.getBoolean("blocks.queue.undo"), style,
                        edit = { action, id, name, offset, selected -> editQueue(action, id, name, offset, selected) },
                        moveTo = { id, target -> editQueue(QueueAction.MoveTo, id, "", 0, target = target) },
                        savePlaylist = ::savePlaylist,
                    )
                    Section.Settings -> SettingsScreen(
                        appearance, ::setAppearance, packages, selectedLooks, packageBusy || backupBusy,
                        selectLook = { part, id -> updatePackages { blocks.select(part, id) } },
                        resetLooks = { updatePackages { blocks.restoreDefault() } }, openAddOns = ::openAddOns,
                        folders = libraries, scanning = scanning, libraryReady = libraryLoaded, backupBusy = backupBusy,
                        unmetered = unmetered, networkBusy = networkBusy, setUnmetered = ::setUnmetered,
                        addFolder = { picker.launch(null) }, rescan = { refreshFolders(onlyRoot = it) },
                        remove = ::removeFolder, export = { saveBackup.launch("Blocks-backup.json") },
                        import = { openBackup.launch(arrayOf("application/json", "application/octet-stream", "text/plain")) },
                        openDownloads = { section = Section.Downloads },
                        playback = {
                            if (player == null) Text("Playback is unavailable.")
                            else PlaybackControls(player, extras)
                        },
                        close = { section = settingsReturn },
                    )
                    Section.Downloads -> DownloadsScreen(player != null, messages, style) { playFrom(listOf(it), 0) }
                } }
            }
        }
    }
}
