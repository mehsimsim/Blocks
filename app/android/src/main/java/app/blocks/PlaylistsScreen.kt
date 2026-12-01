package app.blocks

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
internal fun PlaylistNameDialog(title: String, initial: String, confirm: (String) -> Unit,
    details: String? = null, close: () -> Unit) {
    var value by rememberSaveable(initial) { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (details != null) Text(details)
                OutlinedTextField(value, { value = it.take(60) }, label = { Text("Playlist name") }, singleLine = true)
            }
        },
        confirmButton = { TextButton(onClick = { confirm(value.trim()) }, enabled = value.isNotBlank()) { Text("Save") } },
        dismissButton = { TextButton(onClick = close) { Text("Cancel") } },
    )
}

@Composable
internal fun PlaylistsScreen(
    playlists: List<CollectionStore.Playlist>,
    search: String,
    connected: Boolean,
    play: (List<Song>, Int) -> Unit,
    rename: (Long, String) -> Unit,
    remove: (Long) -> Unit,
    edit: (Long, String, Int) -> Unit,
    importList: () -> Unit,
    exportList: (CollectionStore.Playlist) -> Unit,
) {
    var id by rememberSaveable { mutableStateOf<Long?>(null) }
    var renaming by rememberSaveable { mutableStateOf(false) }
    var deleting by rememberSaveable { mutableStateOf(false) }
    val selected = playlists.firstOrNull { it.id == id }
    if (selected == null) {
        TextButton(onClick = importList) { Text("Import playlist") }
        if (playlists.isEmpty()) Text("Save a queue as a playlist to keep it in your library.", Modifier.padding(top = 16.dp))
        LazyColumn {
            items(playlists.filter { it.name.contains(search.trim(), true) }, key = { it.id }) { playlist ->
                ListItem(
                    headlineContent = { Text(playlist.name) },
                    supportingContent = { Text("${playlist.entries.size} tracks") },
                    modifier = Modifier.clickable { id = playlist.id },
                )
            }
        }
        return
    }

    if (renaming) PlaylistNameDialog("Rename playlist", selected.name, {
        rename(selected.id, it)
        renaming = false
    }) { renaming = false }
    if (deleting) AlertDialog(
        onDismissRequest = { deleting = false },
        title = { Text("Delete ${selected.name}?") },
        text = { Text("Tracks stay in your library.") },
        confirmButton = { TextButton(onClick = {
            remove(selected.id)
            deleting = false
            id = null
        }) { Text("Delete") } },
        dismissButton = { TextButton(onClick = { deleting = false }) { Text("Cancel") } },
    )

    val tracks = remember(selected.entries) { selected.entries.map(QueueEntry::song) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = { id = null }) { Text("Back") }
        Text(selected.name, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge,
            overflow = TextOverflow.Ellipsis, maxLines = 1)
        TextButton(onClick = { play(tracks, 0) }, enabled = connected && tracks.isNotEmpty()) { Text("Play all") }
    }
    Row {
        TextButton(onClick = { renaming = true }) { Text("Rename") }
        TextButton(onClick = { exportList(selected) }, enabled = tracks.isNotEmpty()) { Text("Export") }
        TextButton(onClick = { deleting = true }) { Text("Delete") }
    }
    LazyColumn {
        itemsIndexed(selected.entries, key = { _, entry -> entry.id }) { index, entry ->
            val song = entry.song
            val title = song.title
            ListItem(
                headlineContent = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                supportingContent = { Text(song.description(), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                trailingContent = {
                    QueueTrackMenu(true, index, tracks.lastIndex,
                        move = { offset -> edit(selected.id, entry.id, offset) },
                        remove = { edit(selected.id, entry.id, 0) },
                    )
                },
                modifier = Modifier.clickable(enabled = connected) { play(tracks, index) },
            )
        }
    }
}
