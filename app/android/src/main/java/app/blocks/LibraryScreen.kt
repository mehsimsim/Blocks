package app.blocks

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

private enum class LibraryView { Tracks, Albums, Artists, Folders, Genres, Favorites, MostPlayed, Playlists }

@Composable
internal fun LibraryScreen(
    songs: List<Song>,
    scanning: Boolean,
    libraryLoaded: Boolean,
    connected: Boolean,
    openFolder: () -> Unit,
    refresh: () -> Unit,
    hasFolders: Boolean,
    playFrom: (List<Song>, Int) -> Unit,
    addTrack: (Song, Boolean) -> Unit,
    favorites: Set<String>,
    mostPlayed: List<Song>,
    favorite: (Song) -> Unit,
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
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Text(if (scanning) "Scanning folder…" else if (!libraryLoaded) "Loading…" else "${songs.size} tracks")
        Row {
            if (hasFolders) TextButton(onClick = refresh, enabled = !scanning) { Text("Rescan") }
            Button(onClick = openFolder, enabled = libraryLoaded && !scanning) { Text("Add folder") }
        }
    }
    if (songs.isEmpty() && mostPlayed.isEmpty() && playlists.isEmpty()) {
        if (libraryLoaded && !scanning) Text("Choose a music folder to start listening.", Modifier.padding(top = 24.dp))
        return
    }
    OutlinedTextField(search, { search = it }, label = { Text("Search library") }, singleLine = true,
        modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp))
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (item in LibraryView.entries) {
            FilterChip(view == item, onClick = { view = item; group = null }, label = { Text(if (item == LibraryView.MostPlayed) "Most played" else item.name) })
        }
    }
    if (view == LibraryView.Playlists) {
        PlaylistsScreen(playlists, search, connected, playFrom, renamePlaylist, removePlaylist, editPlaylist,
            importPlaylist, exportPlaylist)
        return
    }
    val visible = remember(songs, search, view, favorites, mostPlayed) {
        val source = when (view) {
            LibraryView.Favorites -> songs.filter { it.uri in favorites }
            LibraryView.MostPlayed -> mostPlayed
            else -> songs
        }
        val query = search.trim()
        source.filter { song -> listOf(song.title, song.artist, song.album, song.folder, song.genre, song.albumArtist).any { it.contains(query, true) } }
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
    if (visible.isEmpty()) Text(when {
        search.isNotBlank() -> "No matching tracks."
        view == LibraryView.Favorites -> "No favorite tracks."
        view == LibraryView.MostPlayed -> "Play music to see it here."
        else -> "No matching tracks."
    }, Modifier.padding(top = 12.dp))
    LazyColumn {
        if (grouped && group == null) {
            items(groups.keys.sortedBy(String::lowercase), key = { it }) { name ->
                ListItem(
                    headlineContent = { Text(name) },
                    supportingContent = { Text("${groups.getValue(name).size} tracks") },
                    modifier = Modifier.clickable { group = name },
                )
            }
        } else {
            itemsIndexed(tracks, key = { _, song -> song.uri }) { index, song ->
                ListItem(
                    headlineContent = { Text(song.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    supportingContent = { Text(song.description(), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    trailingContent = {
                        AddTrackMenu(connected, song.uri in favorites, { favorite(song) }) { next -> addTrack(song, next) }
                    },
                    modifier = Modifier.clickable(enabled = connected) { playFrom(tracks, index) },
                )
            }
        }
    }
}

@Composable
private fun AddTrackMenu(enabled: Boolean, favorite: Boolean, toggleFavorite: () -> Unit, add: (Boolean) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { expanded = true }, enabled = enabled) { Text("Add") }
        DropdownMenu(expanded, { expanded = false }) {
            DropdownMenuItem({ Text("Play next") }, { expanded = false; add(true) })
            DropdownMenuItem({ Text("Add to end") }, { expanded = false; add(false) })
            DropdownMenuItem({ Text(if (favorite) "Remove favorite" else "Add to favorites") }, {
                expanded = false
                toggleFavorite()
            })
        }
    }
}
