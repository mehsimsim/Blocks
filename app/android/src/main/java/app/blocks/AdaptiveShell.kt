package app.blocks

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi

internal enum class Section(val title: String, val symbol: StudioSymbol? = null) {
    Home("Home", StudioSymbol.Home),
    Library("Library", StudioSymbol.Library),
    Queue("Queue", StudioSymbol.Queue),
    Downloads("Downloads", StudioSymbol.Downloads),
    Player("Now Playing"),
    Blocks("Add-ons"),
    Settings("Settings"),
}

private val mainSections = listOf(Section.Home, Section.Library, Section.Queue, Section.Downloads)

@Composable
internal fun AdaptiveShell(
    section: Section,
    activeNavigation: Section,
    messages: SnackbarHostState,
    navigate: (Section) -> Unit,
    mini: @Composable () -> Unit,
    hasTrack: Boolean,
    navigation: NavigationLook?,
    playbackPane: @Composable () -> Unit,
    content: @Composable (Boolean) -> Unit,
) {
    val keyboardVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    val tabs = navigation?.tabs?.mapNotNull { name -> mainSections.firstOrNull { it.name.lowercase() == name } }
        ?: mainSections
    val showIcons = navigation?.showIcons != false
    BoxWithConstraints(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)
        .safeDrawingPadding().imePadding()) {
        val useRail = maxWidth >= 600.dp && maxHeight >= 280.dp
        val usePlaybackPane = useRail && maxWidth >= 900.dp && maxHeight >= 360.dp &&
            hasTrack && section in mainSections
        val paneWidth = (maxWidth * 0.34f).coerceIn(300.dp, 380.dp)
        val selected = activeNavigation.takeIf { it in mainSections }
        Scaffold(
            contentWindowInsets = WindowInsets(0),
            snackbarHost = { SnackbarHost(messages) },
            bottomBar = {
                if (!useRail && !keyboardVisible) {
                    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background)) {
                        mini()
                        Row(Modifier.fillMaxWidth().selectableGroup().padding(horizontal = 8.dp, vertical = 4.dp)) {
                            for (item in tabs) {
                                NavigationLabel(item, item == selected, showIcons, Modifier.weight(1f)) { navigate(item) }
                            }
                        }
                    }
                }
            },
        ) { insets ->
            Row(Modifier.fillMaxSize().padding(insets)) {
                if (useRail) {
                    Column(
                        Modifier.width(104.dp).fillMaxHeight().padding(horizontal = 6.dp).selectableGroup(),
                        verticalArrangement = Arrangement.Center,
                    ) {
                        for (item in tabs) {
                            NavigationLabel(item, item == selected, showIcons, Modifier.fillMaxWidth()) { navigate(item) }
                        }
                    }
                    VerticalDivider(Modifier.fillMaxHeight())
                }
                Column(Modifier.weight(1f).fillMaxHeight()) {
                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                        Box(Modifier.widthIn(max = 1040.dp).fillMaxSize()) { content(usePlaybackPane) }
                    }
                    if (useRail && !usePlaybackPane && !keyboardVisible) {
                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                            Box(Modifier.widthIn(max = 720.dp).fillMaxWidth()) { mini() }
                        }
                    }
                }
                if (usePlaybackPane) {
                    VerticalDivider(Modifier.fillMaxHeight())
                    Box(Modifier.width(paneWidth).fillMaxHeight().background(MaterialTheme.colorScheme.surface)) {
                        playbackPane()
                    }
                }
            }
        }
    }
}

@Composable
private fun NavigationLabel(section: Section, selected: Boolean, showIcons: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier.heightIn(min = 54.dp).clip(MaterialTheme.shapes.medium)
            .background(if (selected) colors.secondaryContainer else colors.background)
            .selectable(selected, role = Role.Tab, onClick = onClick).padding(horizontal = 2.dp, vertical = 5.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
    ) {
        val color = if (selected) colors.onSecondaryContainer else colors.onSurfaceVariant
        if (showIcons) section.symbol?.let { StudioIcon(it, color = color) }
        Text(section.title, color = color, style = MaterialTheme.typography.labelSmall, textAlign = TextAlign.Center)
    }
}

@Composable
internal fun PlaybackPane(
    track: Song,
    connected: Boolean,
    playing: Boolean,
    upcoming: List<QueueEntry>,
    miniLook: MiniPlayerLook?,
    playPause: () -> Unit,
    openPlayer: () -> Unit,
    openQueue: () -> Unit,
    next: (() -> Unit)?,
    play: (QueueEntry) -> Unit,
) {
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "now-playing") {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Now Playing", Modifier.weight(1f).semantics { heading() },
                    style = MaterialTheme.typography.titleLarge)
                TextButton(onClick = openPlayer) { Text("Expand") }
            }
            TrackArtwork(track, Modifier.fillMaxWidth().aspectRatio(1f), maxPixels = 700)
            MiniPlayer(track, miniLook, playing, openPlayer, playPause, next, interactive = connected)
        }
        item(key = "next") {
            HorizontalDivider()
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Up next", Modifier.weight(1f).semantics { heading() },
                    style = MaterialTheme.typography.titleLarge)
                TextButton(onClick = openQueue) { Text("Queue") }
            }
            if (upcoming.isEmpty()) Text("No upcoming tracks", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        items(upcoming, key = QueueEntry::id) { entry ->
            SongLabel(entry.song, Modifier.fillMaxWidth().heightIn(min = 48.dp)
                .clickable(enabled = connected, role = Role.Button, onClickLabel = "Play track") { play(entry) }
                .padding(vertical = 8.dp))
        }
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
internal fun upcomingTracks(timeline: Timeline, queue: QueueSnapshot): List<QueueEntry> {
    if (timeline.windowCount != queue.entries.size || queue.index !in queue.entries.indices ||
        queue.repeat == Player.REPEAT_MODE_ONE) return emptyList()
    return buildList {
        var index = queue.index
        repeat(6) {
            index = timeline.getNextWindowIndex(index, queue.repeat, queue.shuffle)
            if (index == C.INDEX_UNSET || index == queue.index) return@buildList
            add(queue.entries[index])
        }
    }
}
