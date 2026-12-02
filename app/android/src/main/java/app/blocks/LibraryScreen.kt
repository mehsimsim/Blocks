package app.blocks

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

private enum class LibraryView { Tracks, Albums, Artists, Folders, Genres, Favorites, MostPlayed, Playlists }
private enum class TrackSort(val label: String) {
    LibraryOrder("Library order"), Title("Title"), Artist("Artist"), Album("Album"), Duration("Duration");
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LibraryScreen(
    songs: List<Song>,
    scanning: Boolean,
    libraryLoaded: Boolean,
    connected: Boolean,
    pageStyle: PageStyle,
    openFolder: () -> Unit,
    openFile: () -> Unit,
    refresh: () -> Unit,
    hasFolders: Boolean,
    playFrom: (List<Song>, Int) -> Unit,
    addTrack: (Song, Boolean) -> Unit,
    favorites: Set<String>,
    mostPlayed: List<Song>,
    favorite: (Song) -> Unit,
    share: (Song) -> Unit,
    playlists: List<CollectionStore.Playlist>,
    importPlaylist: () -> Unit,
    exportPlaylist: (CollectionStore.Playlist) -> Unit,
    renamePlaylist: (Long, String) -> Unit,
    removePlaylist: (Long) -> Unit,
    editPlaylist: (Long, String, Int) -> Unit,
) {
    var search by rememberSaveable { mutableStateOf("") }
    var view by rememberSaveable { mutableStateOf(LibraryView.Tracks) }
    var group by rememberSaveable { mutableStateOf<String?>(null) }
    var sort by rememberSaveable { mutableStateOf(TrackSort.LibraryOrder) }
    val keyboardVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    if (!keyboardVisible) FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(if (scanning) "Updating library…" else if (!libraryLoaded) "Loading…" else "${songs.size} tracks",
            Modifier.align(Alignment.CenterVertically))
        if (hasFolders) TextButton(onClick = refresh, enabled = !scanning) { Text("Rescan") }
        Button(onClick = openFolder, enabled = libraryLoaded && !scanning) { Text("Add folder") }
        TextButton(onClick = openFile, enabled = connected) { Text("Open file") }
    }
    if (songs.isEmpty() && mostPlayed.isEmpty() && playlists.isEmpty()) {
        if (libraryLoaded && !scanning) Text("Choose a music folder to start listening.", Modifier.padding(top = 24.dp))
        return
    }
    OutlinedTextField(search, { search = it }, label = { Text("Search library") }, singleLine = true,
        modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp))
    if (!keyboardVisible) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (item in LibraryView.entries) {
            FilterChip(view == item, onClick = { view = item; group = null }, label = { Text(if (item == LibraryView.MostPlayed) "Most played" else item.name) })
        }
    }
    if (view == LibraryView.Playlists) {
        PlaylistsScreen(playlists, search, connected, playFrom, renamePlaylist, removePlaylist, editPlaylist,
            importPlaylist, exportPlaylist)
        return
    }
    val visible = remember(songs, search, view, favorites, mostPlayed, sort) {
        val source = when (view) {
            LibraryView.Favorites -> songs.filter { it.key in favorites }
            LibraryView.MostPlayed -> mostPlayed
            else -> songs
        }
        val query = search.trim()
        val matching = if (query.isEmpty()) source else source.filter { song ->
            listOf(song.title, song.artist, song.album, song.folder, song.genre, song.albumArtist).any { it.contains(query, true) }
        }
        if (view != LibraryView.Tracks && view != LibraryView.Favorites) matching else when (sort) {
            TrackSort.LibraryOrder -> matching
            TrackSort.Title -> matching.sortedBy { it.title.lowercase() }
            TrackSort.Artist -> matching.sortedWith(compareBy({ it.artist.lowercase() }, { it.title.lowercase() }))
            TrackSort.Album -> matching.sortedWith(compareBy({ it.album.lowercase() }, Song::disc, Song::number))
            TrackSort.Duration -> matching.sortedByDescending(Song::durationMs)
        }
    }
    val grouped = view in setOf(LibraryView.Albums, LibraryView.Artists, LibraryView.Folders, LibraryView.Genres)
    val groups = remember(visible, view) {
        when (view) {
            LibraryView.Tracks, LibraryView.Favorites, LibraryView.MostPlayed, LibraryView.Playlists -> emptyMap()
            LibraryView.Albums -> visible.groupBy {
                val credited = it.albumArtist.ifBlank { it.artist }
                listOf(it.album.ifBlank { "Unknown album" }, credited).filter(String::isNotBlank).joinToString(" · ")
            }.mapValues { (_, tracks) -> tracks.sortedWith(compareBy(Song::disc, Song::number)) }
            LibraryView.Artists -> visible.groupBy { it.artist.ifBlank { "Unknown artist" } }
            LibraryView.Folders -> visible.groupBy { it.folder.ifBlank { "Root folder" } }
            LibraryView.Genres -> visible.groupBy { it.genre.ifBlank { "Unknown genre" } }
        }
    }
    val tracks = if (!grouped) visible else group?.let(groups::get).orEmpty()
    if (group != null) TextButton(onClick = { group = null }) { Text("‹  ${group.orEmpty()}") }
    if (!keyboardVisible && (view == LibraryView.Tracks || view == LibraryView.Favorites)) {
        SortTracks(sort) { sort = it }
    }
    if (visible.isEmpty()) Text(when {
        search.isNotBlank() -> "No matching tracks."
        view == LibraryView.Favorites -> "No favorite tracks."
        view == LibraryView.MostPlayed -> "Play music to see it here."
        else -> "No matching tracks."
    }, Modifier.padding(top = 12.dp))
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val showGroups = grouped && group == null
        val tiles = showGroups && pageStyle != PageStyle.Compact && LocalDensity.current.fontScale <= 1.4f &&
            maxWidth >= if (pageStyle == PageStyle.Gallery) 275.dp else 520.dp
        val names = remember(groups) { groups.keys.sortedBy(String::lowercase) }
        LazyVerticalGrid(
            if (tiles) GridCells.Adaptive(130.dp) else GridCells.Fixed(1),
            contentPadding = PaddingValues(bottom = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(if (tiles) 12.dp else 0.dp),
        ) {
            if (showGroups) {
                items(names, key = { it }) { name ->
                    val entries = groups.getValue(name)
                    if (tiles) {
                        Column(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                                .clickable(role = Role.Button) { group = name }.padding(bottom = 8.dp),
                        ) {
                            TrackArtwork(entries.first(), Modifier.fillMaxWidth().aspectRatio(1f), maxPixels = 320)
                            Text(name, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleSmall,
                                maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text("${entries.size} tracks", style = MaterialTheme.typography.bodySmall)
                        }
                    } else {
                        ListItem(
                            headlineContent = { Text(name) },
                            supportingContent = { Text("${entries.size} tracks") },
                            modifier = Modifier.clickable(role = Role.Button) { group = name },
                        )
                    }
                }
            } else {
                itemsIndexed(tracks, key = { _, song -> song.key }) { index, song ->
                    ListItem(
                        headlineContent = { Text(song.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        supportingContent = { Text(song.description(), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        leadingContent = if (pageStyle == PageStyle.Gallery) {
                            { TrackArtwork(song, Modifier.size(44.dp), 128) }
                        } else null,
                        trailingContent = {
                            TrackMenu(connected, song.key in favorites, { favorite(song) }, { share(song) }) { next -> addTrack(song, next) }
                        },
                        colors = pageItemColors(pageStyle),
                        modifier = Modifier.pageItem(pageStyle)
                            .clickable(enabled = connected, role = Role.Button) { playFrom(tracks, index) },
                    )
                }
            }
        }
    }
}

@Composable
private fun SortTracks(sort: TrackSort, change: (TrackSort) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { expanded = true }) { Text("Sort by ${sort.label.lowercase()}") }
        DropdownMenu(expanded, { expanded = false }) {
            for (option in TrackSort.entries) {
                DropdownMenuItem({ Text(option.label) }, {
                    expanded = false
                    change(option)
                })
            }
        }
    }
}

@Composable
private fun TrackMenu(enabled: Boolean, favorite: Boolean, toggleFavorite: () -> Unit, share: () -> Unit, add: (Boolean) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { expanded = true }) { Text("Options") }
        DropdownMenu(expanded, { expanded = false }) {
            DropdownMenuItem({ Text("Play next") }, { expanded = false; add(true) }, enabled = enabled)
            DropdownMenuItem({ Text("Add to end") }, { expanded = false; add(false) }, enabled = enabled)
            DropdownMenuItem({ Text(if (favorite) "Remove favorite" else "Add to favorites") }, {
                expanded = false
                toggleFavorite()
            })
            DropdownMenuItem({ Text("Share audio file") }, {
                expanded = false
                share()
            })
        }
    }
}
