package app.blocks

import android.app.DownloadManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun DownloadsScreen(connected: Boolean, messages: SnackbarHostState, pageStyle: PageStyle, play: (Song) -> Unit) {
    val context = LocalContext.current.applicationContext
    val downloads = remember(context) { Downloads(context) }
    val scope = rememberCoroutineScope()
    var rows by remember { mutableStateOf<List<Download>?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    var adding by rememberSaveable { mutableStateOf(false) }
    var url by rememberSaveable { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var sending by remember { mutableStateOf(false) }
    var pendingExport by rememberSaveable { mutableStateOf<Long?>(null) }
    var pendingRemove by rememberSaveable { mutableStateOf<Long?>(null) }
    var changing by remember { mutableStateOf<Long?>(null) }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val id = pendingExport
        pendingExport = null
        if (uri != null && id != null) scope.launch {
            changing = id
            val result = withContext(Dispatchers.IO) { runCatching { downloads.export(id, uri) } }
            changing = null
            messages.showSnackbar(if (result.isSuccess) "Audio file saved." else "Couldn’t finish saving the audio file.")
        }
    }
    fun change(download: Download, operation: () -> Unit) {
        if (changing != null) return
        scope.launch {
            changing = download.id
            val result = withContext(Dispatchers.IO) { runCatching(operation) }
            changing = null
            if (result.isSuccess) refresh++ else messages.showSnackbar("Couldn’t update the download.")
        }
    }
    rows.orEmpty().firstOrNull { it.id == pendingRemove }?.let { download ->
        AlertDialog(
            onDismissRequest = { pendingRemove = null },
            title = { Text("Remove downloaded file?") },
            text = { Text(download.title) },
            confirmButton = { TextButton(onClick = {
                pendingRemove = null
                change(download) { downloads.remove(download) }
            }) { Text("Remove") } },
            dismissButton = { TextButton(onClick = { pendingRemove = null }) { Text("Cancel") } },
        )
    }

    LaunchedEffect(downloads, refresh) {
        while (true) {
            rows = withContext(Dispatchers.IO) { runCatching(downloads::list).getOrNull() }
            val active = rows.orEmpty().any { !it.complete && !it.failed && !it.paused }
            delay(if (active) 1_500L else 5_000L)
        }
    }

    if (adding) {
        AlertDialog(
            onDismissRequest = { if (!sending) adding = false },
            title = { Text("Download audio") },
            text = {
                OutlinedTextField(url, { url = it.take(4096); error = null }, label = { Text("HTTPS audio link") },
                    singleLine = true, isError = error != null, supportingText = { error?.let { Text(it) } })
            },
            confirmButton = {
                TextButton(enabled = url.isNotBlank() && !sending, onClick = {
                    scope.launch {
                        sending = true
                        val result = withContext(Dispatchers.IO) { runCatching { downloads.enqueue(url) } }
                        sending = false
                        result.onSuccess {
                            url = ""
                            adding = false
                            refresh++
                        }.onFailure {
                            error = if (it is IllegalArgumentException) it.message else "Couldn’t queue the download."
                        }
                    }
                }) { Text("Download") }
            },
            dismissButton = { TextButton(enabled = !sending, onClick = { adding = false }) { Text("Cancel") } },
        )
    }

    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(bottom = 16.dp)) {
        item(key = "actions", contentType = "action") {
            Button(onClick = { error = null; adding = true }) { Text("Add download") }
        }
        if (rows.orEmpty().isEmpty()) item(key = "empty", contentType = "status") {
            Text(if (rows == null) "Checking downloads…" else "Downloaded tracks are available offline.")
        }
        items(rows.orEmpty(), key = Download::id, contentType = { "download" }) { download ->
            ListItem(
                headlineContent = { Text(download.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                modifier = Modifier.pageItem(pageStyle),
                colors = pageItemColors(pageStyle),
                leadingContent = if (pageStyle == PageStyle.Gallery) {
                    { StudioIcon(StudioSymbol.Downloads, Modifier.size(34.dp), MaterialTheme.colorScheme.primary) }
                } else null,
                supportingContent = {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(when (download.status) {
                            DownloadManager.STATUS_SUCCESSFUL -> "Available offline"
                            DownloadManager.STATUS_FAILED -> when (download.reason) {
                                DownloadManager.ERROR_INSUFFICIENT_SPACE -> "Not enough space"
                                DownloadManager.ERROR_CANNOT_RESUME -> "This transfer needs to restart"
                                404, 410 -> "File is unavailable at the source"
                                else -> "Download failed"
                            }
                            DownloadManager.STATUS_RUNNING -> "Downloading"
                            DownloadManager.STATUS_PAUSED -> if (download.paused) "Paused" else "Waiting to resume"
                            else -> "Queued"
                        })
                        if (download.total > 0 && !download.complete && !download.failed) {
                            LinearProgressIndicator(
                                progress = { (download.received.toFloat() / download.total).coerceIn(0f, 1f) },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                },
                trailingContent = {
                    Row {
                        if (download.complete) TextButton(enabled = connected, onClick = {
                            scope.launch {
                                val song = withContext(Dispatchers.IO) { runCatching { downloads.song(download) }.getOrNull() }
                                if (song != null) play(song) else messages.showSnackbar("File is unavailable.")
                            }
                        }) { Text("Play") }
                        var expanded by remember { mutableStateOf(false) }
                        Box {
                            TextButton(onClick = { expanded = true }, enabled = changing == null) { Text("Options") }
                            DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
                                if (download.complete) DropdownMenuItem(text = { Text("Save a copy") }, onClick = {
                                    expanded = false
                                    pendingExport = download.id
                                    export.launch(download.title)
                                })
                                if (download.failed || download.paused) DropdownMenuItem(
                                    text = { Text(if (download.paused) "Resume" else "Retry") }, onClick = {
                                    expanded = false
                                    change(download) { downloads.retry(download) }
                                })
                                if (download.managed && !download.failed && !download.paused && !download.complete) {
                                    DropdownMenuItem(text = { Text("Pause") }, onClick = {
                                        expanded = false
                                        change(download) { downloads.pause(download) }
                                    })
                                }
                                DropdownMenuItem(text = { Text(if (download.complete || download.failed) "Remove" else "Cancel") },
                                    onClick = {
                                        expanded = false
                                        if (download.complete) pendingRemove = download.id
                                        else change(download) { downloads.remove(download) }
                                    })
                            }
                        }
                    }
                },
            )
        }
    }
}
