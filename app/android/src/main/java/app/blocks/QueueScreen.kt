package app.blocks

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
internal fun QueueScreen(
    queue: QueueSnapshot,
    catalog: QueueCatalog,
    connected: Boolean,
    edit: (QueueAction, String, String, Int) -> Unit,
    savePlaylist: (String) -> Unit,
) {
    val active = catalog.queues.first { it.id == catalog.activeId }
    var naming by rememberSaveable { mutableStateOf<QueueAction?>(null) }
    var name by rememberSaveable { mutableStateOf("") }
    var menu by remember { mutableStateOf(false) }
    var namingPlaylist by rememberSaveable { mutableStateOf(false) }
    if (namingPlaylist) PlaylistNameDialog("Save as playlist", "", {
        savePlaylist(it)
        namingPlaylist = false
    }) { namingPlaylist = false }
    var deleting by rememberSaveable { mutableStateOf<String?>(null) }
    val target = catalog.queues.firstOrNull { it.id == deleting }
    if (target != null) AlertDialog(
        onDismissRequest = { deleting = null },
        title = { Text("Delete ${target.name}?") },
        text = { Text("Tracks stay in your library.") },
        confirmButton = { TextButton(onClick = {
            edit(QueueAction.Delete, target.id, "", 0)
            deleting = null
        }, enabled = connected) { Text("Delete") } },
        dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } },
    )
    naming?.let { action ->
        AlertDialog(
            onDismissRequest = { naming = null },
            title = { Text(when (action) {
                QueueAction.Rename -> "Rename queue"
                QueueAction.Duplicate -> "Duplicate queue"
                else -> "New queue"
            }) },
            text = { OutlinedTextField(name, { name = it.take(60) }, label = { Text("Queue name") }, singleLine = true) },
            confirmButton = { TextButton(onClick = {
                edit(action, active.id, name.trim(), 0)
                naming = null
            }, enabled = connected && name.isNotBlank()) { Text("Save") } },
            dismissButton = { TextButton(onClick = { naming = null }) { Text("Cancel") } },
        )
    }
    LazyColumn {
        item {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (saved in catalog.queues) {
                    val selectedQueue = saved.id == active.id
                    AssistChip(
                        onClick = { edit(QueueAction.Switch, saved.id, "", 0) },
                        label = { Text(saved.name) },
                        enabled = connected,
                        modifier = Modifier.semantics { selected = selectedQueue },
                        colors = AssistChipDefaults.assistChipColors(
                            containerColor = if (selectedQueue) MaterialTheme.colorScheme.secondaryContainer
                                else androidx.compose.ui.graphics.Color.Transparent,
                        ),
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("${queue.entries.size} tracks", Modifier.weight(1f))
                TextButton(onClick = { name = ""; naming = QueueAction.Create }, enabled = connected) { Text("New queue") }
                Box {
                    TextButton(onClick = { menu = true }, enabled = connected) { Text("Manage") }
                    DropdownMenu(menu, { menu = false }) {
                        DropdownMenuItem({ Text("Save as playlist") }, {
                            menu = false
                            namingPlaylist = true
                        }, enabled = queue.entries.isNotEmpty())
                        DropdownMenuItem({ Text("Duplicate queue") }, {
                            menu = false
                            name = ""
                            naming = QueueAction.Duplicate
                        })
                        DropdownMenuItem({ Text("Rename queue") }, {
                            menu = false
                            name = active.name
                            naming = QueueAction.Rename
                        })
                        DropdownMenuItem({ Text("Delete queue") }, {
                            menu = false
                            deleting = active.id
                        }, enabled = active.id != defaultQueueId)
                    }
                }
            }
            if (queue.entries.isEmpty()) Text("Start playing or add a track from the library.", Modifier.padding(top = 16.dp))
        }
        itemsIndexed(queue.entries, key = { _, entry -> entry.id }) { index, entry ->
            val song = entry.song
            ListItem(
                headlineContent = { Text(song.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                supportingContent = { Text(if (index == queue.index) "Current track" else song.description(), maxLines = 1) },
                trailingContent = {
                    QueueTrackMenu(connected, index, queue.entries.lastIndex,
                        move = { edit(QueueAction.Move, entry.id, "", it) },
                        remove = { edit(QueueAction.Remove, entry.id, "", 0) },
                    )
                },
                modifier = Modifier.clickable(enabled = connected) { edit(QueueAction.Play, entry.id, "", 0) },
            )
        }
    }
}

@Composable
internal fun QueueTrackMenu(connected: Boolean, index: Int, lastIndex: Int, move: (Int) -> Unit, remove: () -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { expanded = true }, enabled = connected) { Text("Edit") }
        DropdownMenu(expanded, { expanded = false }) {
            DropdownMenuItem({ Text("Move up") }, { expanded = false; move(-1) }, enabled = index > 0)
            DropdownMenuItem({ Text("Move down") }, { expanded = false; move(1) }, enabled = index < lastIndex)
            DropdownMenuItem({ Text("Remove") }, { expanded = false; remove() })
        }
    }
}
