package app.blocks

import android.net.Uri
import android.provider.DocumentsContract
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SettingsScreen(
    reduceMotion: Boolean,
    setReduceMotion: (Boolean) -> Unit,
    folders: Map<String, List<Song>>,
    scanning: Boolean,
    libraryReady: Boolean,
    backupBusy: Boolean,
    canRestore: Boolean,
    addFolder: () -> Unit,
    rescan: (String) -> Unit,
    remove: (String) -> Unit,
    export: () -> Unit,
    import: () -> Unit,
) {
    var pendingRemoval by remember { mutableStateOf<String?>(null) }
    pendingRemoval?.let { root ->
        AlertDialog(
            onDismissRequest = { pendingRemoval = null },
            title = { Text("Remove music folder?") },
            text = { Text("Tracks from ${folderLabel(root)} will leave the library and may be unavailable in saved queues. Your files stay on the device.") },
            confirmButton = { TextButton(onClick = { pendingRemoval = null; remove(root) }) { Text("Remove") } },
            dismissButton = { TextButton(onClick = { pendingRemoval = null }) { Text("Cancel") } },
        )
    }
    val busy = scanning || backupBusy || !libraryReady
    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(bottom = 24.dp)) {
        item("appearance") {
            SettingsHeading("Appearance")
            Row(
                Modifier.fillMaxWidth().heightIn(min = 56.dp)
                    .toggleable(reduceMotion, enabled = !backupBusy, role = Role.Switch, onValueChange = setReduceMotion),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f).padding(end = 12.dp)) {
                    Text("Reduce motion")
                    Text("Keep artwork still during playback.", style = MaterialTheme.typography.bodySmall)
                }
                Switch(reduceMotion, onCheckedChange = null, enabled = !backupBusy)
            }
        }
        item("folders") {
            HorizontalDivider(Modifier.padding(bottom = 12.dp))
            SettingsHeading("Music folders")
            if (folders.isEmpty() && libraryReady) Text("Choose folders to include in your library.")
            TextButton(onClick = addFolder, enabled = !busy) { Text("Add folder") }
            if (scanning) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        items(folders.keys.toList(), key = { "folder:$it" }) { root ->
            Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                Text(folderLabel(root), style = MaterialTheme.typography.titleMedium)
                Text("${folders.getValue(root).size} tracks", style = MaterialTheme.typography.bodySmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { rescan(root) }, enabled = !busy) { Text("Rescan") }
                    TextButton(onClick = { pendingRemoval = root }, enabled = !busy) { Text("Remove") }
                }
            }
        }
        item("backup") {
            HorizontalDivider(Modifier.padding(bottom = 12.dp))
            SettingsHeading("Backup and restore")
            Text("Save queues, playlists, favorites, listening history, and appearance settings to a file. On another device, add the matching music folders before restoring.")
            if (backupBusy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 12.dp))
            FlowRow(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = export, enabled = !busy && canRestore) { Text("Save backup") }
                OutlinedButton(onClick = import, enabled = !busy && canRestore) { Text("Restore backup") }
            }
        }
    }
}

@Composable
private fun SettingsHeading(title: String) {
    Text(title, Modifier.semantics { heading() }.padding(bottom = 4.dp), style = MaterialTheme.typography.titleLarge)
}

private fun folderLabel(root: String): String {
    val uri = Uri.parse(root)
    return runCatching { DocumentsContract.getTreeDocumentId(uri) }.getOrNull()?.takeIf(String::isNotBlank)
        ?: uri.authority.orEmpty().ifBlank { "Music folder" }
}
