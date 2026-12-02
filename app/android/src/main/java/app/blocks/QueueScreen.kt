package app.blocks

import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex

@Composable
@OptIn(ExperimentalLayoutApi::class)
internal fun QueueScreen(
    queue: QueueSnapshot,
    catalog: QueueCatalog,
    connected: Boolean,
    canUndoRemoval: Boolean,
    pageStyle: PageStyle,
    edit: (QueueAction, String, String, Int, List<String>) -> Unit,
    moveTo: (String, String) -> Unit,
    savePlaylist: (String) -> Unit,
) {
    val active = catalog.queues.first { it.id == catalog.activeId }
    fun command(action: QueueAction, id: String = "", name: String = "", offset: Int = 0) {
        edit(action, id, name, offset, emptyList())
    }
    var selecting by rememberSaveable(active.id) { mutableStateOf(false) }
    var selectedIds by rememberSaveable(active.id) { mutableStateOf<List<String>>(emptyList()) }
    var clearing by rememberSaveable(active.id) { mutableStateOf(false) }
    val list = rememberLazyListState()
    val reorder by rememberUpdatedState(moveTo)
    var dragged by remember(active.id) { mutableStateOf<String?>(null) }
    var dragDistance by remember(active.id) { mutableFloatStateOf(0f) }
    fun dragTarget(): String? {
        val visible = list.layoutInfo.visibleItemsInfo
        val source = visible.firstOrNull { it.key == dragged } ?: return null
        val center = source.offset + source.size / 2f + dragDistance
        return visible.filter { it.key is String }.minByOrNull {
            kotlin.math.abs(it.offset + it.size / 2f - center)
        }?.key as? String
    }
    fun finishDrag() {
        dragged = null
        dragDistance = 0f
    }
    val selectedEntries = remember(selectedIds, queue.entries) {
        val ids = selectedIds.toHashSet()
        queue.entries.mapNotNull { it.id.takeIf(ids::contains) }
    }
    fun toggle(id: String) {
        selectedIds = if (id in selectedIds) selectedEntries - id
            else if (selectedEntries.size < 1_000) selectedEntries + id else selectedIds
    }
    fun endSelection() {
        selecting = false
        selectedIds = emptyList()
    }
    if (clearing) AlertDialog(
        onDismissRequest = { clearing = false },
        title = { Text("Clear ${active.name}?") },
        text = { Text("Remove all tracks from this queue.") },
        confirmButton = {
            TextButton(onClick = {
                command(QueueAction.Clear)
                endSelection()
                clearing = false
            }, enabled = connected) { Text("Clear queue") }
        },
        dismissButton = { TextButton(onClick = { clearing = false }) { Text("Cancel") } },
    )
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
            command(QueueAction.Delete, target.id)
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
                command(action, active.id, name.trim())
                naming = null
            }, enabled = connected && name.isNotBlank()) { Text("Save") } },
            dismissButton = { TextButton(onClick = { naming = null }) { Text("Cancel") } },
        )
    }
    LazyColumn(state = list) {
        item {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (saved in catalog.queues) {
                    val selectedQueue = saved.id == active.id
                    AssistChip(
                        onClick = { command(QueueAction.Switch, saved.id) },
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
            if (selecting) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.Center) {
                    Text("${selectedEntries.size} selected", Modifier.align(Alignment.CenterVertically))
                    TextButton(onClick = { selectedIds = queue.entries.map(QueueEntry::id) },
                        enabled = queue.entries.size <= 1_000) { Text("Select all") }
                    TextButton(onClick = {
                        edit(QueueAction.RemoveSelected, "", "", 0, selectedEntries)
                        endSelection()
                    }, enabled = connected && selectedEntries.isNotEmpty()) { Text("Remove") }
                    TextButton(onClick = ::endSelection) { Text("Done") }
                }
            } else Row(verticalAlignment = Alignment.CenterVertically) {
                Text("${queue.entries.size} tracks", Modifier.weight(1f))
                TextButton(onClick = { name = ""; naming = QueueAction.Create }, enabled = connected) { Text("New queue") }
                Box {
                    TextButton(onClick = { menu = true }, enabled = connected) { Text("Manage") }
                    DropdownMenu(menu, { menu = false }) {
                        DropdownMenuItem({ Text("Select tracks") }, {
                            menu = false
                            selecting = true
                        }, enabled = queue.entries.isNotEmpty())
                        DropdownMenuItem({ Text("Clear queue") }, {
                            menu = false
                            clearing = true
                        }, enabled = queue.entries.isNotEmpty())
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
            if (canUndoRemoval && !selecting) TextButton(
                onClick = { command(QueueAction.UndoRemoval) }, enabled = connected,
            ) { Text("Undo removal") }
            if (queue.entries.isEmpty()) Text("Start playing or add a track from the library.", Modifier.padding(top = 16.dp))
        }
        itemsIndexed(queue.entries, key = { _, entry -> entry.id }) { index, entry ->
            val song = entry.song
            val dragging = dragged == entry.id
            ListItem(
                headlineContent = { Text(song.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                supportingContent = { Text(if (index == queue.index) "Current track" else song.description(), maxLines = 1) },
                leadingContent = if (pageStyle == PageStyle.Gallery) {
                    { TrackArtwork(song, Modifier.size(42.dp), 128) }
                } else null,
                trailingContent = {
                    if (selecting) Checkbox(checked = entry.id in selectedIds, onCheckedChange = null)
                    else Row(verticalAlignment = Alignment.CenterVertically) {
                        if (connected && queue.entries.size > 1) {
                            Box(Modifier.size(48.dp).pointerInput(active.id, entry.id) {
                                detectVerticalDragGestures(
                                    onDragStart = { dragged = entry.id },
                                    onDragCancel = { finishDrag() },
                                    onDragEnd = {
                                        val target = dragTarget()
                                        if (target != null && target != entry.id) reorder(entry.id, target)
                                        finishDrag()
                                    },
                                    onVerticalDrag = { change, amount ->
                                        change.consume()
                                        dragDistance += amount
                                    },
                                )
                            }, contentAlignment = Alignment.Center) {
                                Text("≡", Modifier.clearAndSetSemantics {}, style = MaterialTheme.typography.titleLarge)
                            }
                        }
                        QueueTrackMenu(connected, index, queue.entries.lastIndex,
                            move = { command(QueueAction.Move, entry.id, offset = it) },
                            remove = { command(QueueAction.Remove, entry.id) },
                            moveToEnd = { end ->
                                val target = if (end) queue.entries.last() else queue.entries.first()
                                moveTo(entry.id, target.id)
                            },
                        )
                    }
                },
                colors = pageItemColors(pageStyle, selected = index == queue.index),
                modifier = (if (dragging) Modifier.zIndex(1f).graphicsLayer { translationY = dragDistance }
                else if (selecting) Modifier.toggleable(
                    value = entry.id in selectedIds, role = Role.Checkbox, onValueChange = { toggle(entry.id) },
                )
                else Modifier.clickable(enabled = connected) { command(QueueAction.Play, entry.id) }).pageItem(pageStyle),
            )
        }
    }
}

@Composable
internal fun QueueTrackMenu(
    connected: Boolean, index: Int, lastIndex: Int, move: (Int) -> Unit, remove: () -> Unit,
    moveToEnd: ((Boolean) -> Unit)? = null,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { expanded = true }, enabled = connected) { Text("Edit") }
        DropdownMenu(expanded, { expanded = false }) {
            DropdownMenuItem({ Text("Move up") }, { expanded = false; move(-1) }, enabled = index > 0)
            DropdownMenuItem({ Text("Move down") }, { expanded = false; move(1) }, enabled = index < lastIndex)
            if (moveToEnd != null) {
                DropdownMenuItem({ Text("Move to top") }, { expanded = false; moveToEnd(false) }, enabled = index > 0)
                DropdownMenuItem({ Text("Move to bottom") }, { expanded = false; moveToEnd(true) }, enabled = index < lastIndex)
            }
            DropdownMenuItem({ Text("Remove") }, { expanded = false; remove() })
        }
    }
}
