package app.blocks

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BlocksManager(
    packages: List<BlockLibrary.Installed>,
    bundled: BlockAppearance,
    pending: BlockLibrary.Staged?,
    busy: Boolean,
    choose: () -> Unit,
    download: (String) -> Unit,
    install: () -> Unit,
    discard: () -> Unit,
    select: (BlockChoice, String) -> Unit,
    reset: () -> Unit,
    restore: (String) -> Unit,
    remove: (String) -> Unit,
    toggleLyrics: (BlockLibrary.LyricsSource) -> Unit,
    moveLyricsEarlier: (BlockLibrary.LyricsSource) -> Unit,
) {
    var deleting by remember { mutableStateOf<BlockLibrary.Installed?>(null) }
    var restoring by remember { mutableStateOf<BlockLibrary.Installed?>(null) }
    var enteringLink by rememberSaveable { mutableStateOf(false) }
    var link by remember { mutableStateOf("") }
    val overridden = packages.flatMap { it.selected }.toSet()
    if (enteringLink) AlertDialog(
        onDismissRequest = { enteringLink = false; link = "" },
        title = { Text("Install from link") },
        text = {
            OutlinedTextField(link, { link = it.take(4096) }, label = { Text("HTTPS add-on link") }, singleLine = true)
        },
        confirmButton = {
            TextButton(onClick = {
                download(link)
                enteringLink = false
                link = ""
            }, enabled = !busy && link.isNotBlank()) { Text("Verify add-on") }
        },
        dismissButton = { TextButton(onClick = { enteringLink = false; link = "" }) { Text("Cancel") } },
    )
    deleting?.let { installed ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Remove ${installed.block?.name ?: installed.id}?") },
            confirmButton = { TextButton(onClick = { remove(installed.id); deleting = null }, enabled = !busy) { Text("Remove") } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } },
        )
    }
    restoring?.let { installed ->
        AlertDialog(
            onDismissRequest = { restoring = null },
            title = { Text("Restore version ${installed.previousVersion}?") },
            text = { Text("Blocks keeps your selections where the restored release supports them.") },
            confirmButton = { TextButton(onClick = { restore(installed.id); restoring = null }, enabled = !busy) { Text("Restore") } },
            dismissButton = { TextButton(onClick = { restoring = null }) { Text("Cancel") } },
        )
    }
    pending?.let { candidate ->
        val block = candidate.block
        AlertDialog(
            onDismissRequest = discard,
            title = { Text("${block.name} · ${block.version}") },
            text = {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    item {
                        Text("${block.author}\n${block.id}")
                        Text("Publisher SHA-256\n${block.fingerprint}", style = MaterialTheme.typography.bodySmall)
                        if (candidate.previousVersion != null) {
                            Text("Updates version ${candidate.previousVersion}.")
                        }
                        if (block.choices.isNotEmpty()) Text(block.choices.joinToString { it.label })
                    }
                    block.miniPlayer?.let { look ->
                        item {
                            Text("Mini-player preview", style = MaterialTheme.typography.labelLarge)
                            MiniPlayer(previewTrack, look, playing = false, open = {}, playPause = {}, next = {}, interactive = false)
                        }
                    }
                    items(block.endpoints, key = { it.id }) { endpoint ->
                        Text("${endpoint.label} · ${endpoint.jobs.sorted().joinToString()}")
                        val requested = endpoint.origins.sorted() + listOfNotNull(
                            "Sign-in".takeIf { endpoint.signIn },
                            "Downloads".takeIf { endpoint.downloads },
                            "JavaScript".takeIf { endpoint.javascript },
                        )
                        if (requested.isNotEmpty()) Text(requested.joinToString("\n"))
                    }
                    if (block.endpoints.isNotEmpty()) item { Text("New endpoints are disabled until you enable them.") }
                }
            },
            confirmButton = {
                TextButton(onClick = install, enabled = !busy) {
                    Text(if (candidate.previousVersion == null) "Trust publisher and install" else "Install update")
                }
            },
            dismissButton = { TextButton(onClick = discard, enabled = !busy) { Text("Cancel") } },
        )
    }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = choose, enabled = !busy) { Text("Install file") }
                TextButton(onClick = { enteringLink = true }, enabled = !busy) { Text("Install from link") }
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        item(key = "bundled-appearance") {
            Column(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.large)
                .background(MaterialTheme.colorScheme.surface).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(7.dp)) {
                Text(bundledLookName, style = MaterialTheme.typography.titleLarge)
                Text("Bundled appearance", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (bundled.choices.isNotEmpty()) {
                    Text(
                        when (overridden.size) {
                            0 -> "Active on every surface"
                            bundled.choices.size -> "All surfaces use installed looks"
                            else -> (bundled.choices - overridden).joinToString { it.label }
                        },
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                TextButton(onClick = reset, enabled = !busy && overridden.isNotEmpty()) { Text("Restore bundled look") }
            }
        }
        items(packages, key = { it.id }) { installed ->
            val block = installed.block
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(block?.name ?: installed.id, style = MaterialTheme.typography.titleLarge)
                Text(listOfNotNull(block?.author, installed.version).joinToString(" · "),
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (block == null) Text("This release couldn’t be verified. Install a newer release or remove it.")
                else if (installed.version != installed.highestVersion) {
                    Text("Restored release. Updates must be newer than ${installed.highestVersion}.")
                }
                for (endpoint in block?.endpoints.orEmpty()) {
                    if (endpoint.id in block?.offlineLyricEndpoints.orEmpty() && NativeBlockRuntime.offlineLyrics) {
                        val source = BlockLibrary.LyricsSource(installed.id, endpoint.id)
                        val rank = installed.lyricRanks[endpoint.id]
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(rank != null, { toggleLyrics(source) }, enabled = !busy,
                                label = { Text(if (rank == null) endpoint.label else "$rank · ${endpoint.label}") })
                            if (rank != null && rank > 1) {
                                TextButton(onClick = { moveLyricsEarlier(source) }, enabled = !busy) { Text("Move earlier") }
                            }
                        }
                        Text("Offline lyrics", style = MaterialTheme.typography.bodySmall)
                    } else {
                        Text("${endpoint.label} · Runtime unavailable", style = MaterialTheme.typography.bodySmall)
                    }
                }
                for (choice in block?.choices.orEmpty()) {
                    FilterChip(choice in installed.selected, { select(choice, installed.id) },
                        label = { Text(choice.label) }, enabled = !busy)
                }
                if (installed.previousVersion != null) {
                    TextButton(onClick = { restoring = installed }, enabled = !busy) {
                        Text("Restore version ${installed.previousVersion}")
                    }
                }
                TextButton(onClick = { deleting = installed }, enabled = !busy) { Text("Remove") }
                HorizontalDivider()
            }
        }
    }
}


private val previewTrack = Song("", "Night Drive", "Example Artist", "")
