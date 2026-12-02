package app.blocks

import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

internal data class AppearancePreferences(
    val colorMode: ColorMode,
    val reduceMotion: Boolean,
    val coverAccents: Boolean,
)

private enum class SettingsPage(val title: String, val detail: String, val icon: StudioSymbol) {
    Appearance("Appearance", "Looks, colors, and motion", StudioSymbol.Settings),
    Playback("Playback", "ReplayGain, equalizer, and sleep timer", StudioSymbol.Play),
    Library("Music library", "Folders and rescans", StudioSymbol.Library),
    Downloads("Downloads", "Background transfer preferences", StudioSymbol.Downloads),
    Backup("Backup and restore", "Queues, playlists, and preferences", StudioSymbol.Queue),
    About("About Blocks", "App version and bundled look", StudioSymbol.More),
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SettingsScreen(
    appearance: AppearancePreferences,
    setAppearance: (AppearancePreferences) -> Unit,
    packages: List<BlockLibrary.Installed>,
    selectedLooks: Map<BlockChoice, BlockPackage>,
    lookBusy: Boolean,
    selectLook: (BlockChoice, String?) -> Unit,
    resetLooks: () -> Unit,
    openAddOns: () -> Unit,
    folders: Map<String, List<Song>>,
    scanning: Boolean,
    libraryReady: Boolean,
    backupBusy: Boolean,
    unmetered: Boolean,
    networkBusy: Boolean,
    setUnmetered: (Boolean) -> Unit,
    addFolder: () -> Unit,
    rescan: (String) -> Unit,
    remove: (String) -> Unit,
    export: () -> Unit,
    import: () -> Unit,
    openDownloads: () -> Unit,
    playback: @Composable () -> Unit,
    close: () -> Unit,
) {
    val context = LocalContext.current
    val version = remember(context) {
        @Suppress("DEPRECATION")
        context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()
    }
    var page by rememberSaveable { mutableStateOf<SettingsPage?>(null) }
    var pendingRemoval by remember { mutableStateOf<String?>(null) }
    var choosing by rememberSaveable { mutableStateOf<BlockChoice?>(null) }
    BackHandler(enabled = page != null) { page = null }
    val busy = scanning || backupBusy || !libraryReady
    pendingRemoval?.let { root ->
        AlertDialog(
            onDismissRequest = { pendingRemoval = null },
            title = { Text("Remove music folder?") },
            text = { Text("Tracks from ${folderLabel(root)} may become unavailable in saved queues. The original files stay on your device.") },
            confirmButton = { TextButton(onClick = { pendingRemoval = null; remove(root) }, enabled = !busy) { Text("Remove") } },
            dismissButton = { TextButton(onClick = { pendingRemoval = null }) { Text("Cancel") } },
        )
    }
    choosing?.let { part ->
        val choices = packages.mapNotNull { entry -> entry.block?.takeIf { part in it.choices } }
        val selected = selectedLooks[part]?.id
        AlertDialog(
            onDismissRequest = { choosing = null },
            title = { Text(part.label) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()).selectableGroup()) {
                    LookOption(bundledLookName, "Bundled with Blocks", active = selected == null, enabled = !lookBusy) {
                        if (selected != null) selectLook(part, null)
                        choosing = null
                    }
                    for (block in choices) LookOption(block.name, block.author, active = selected == block.id, enabled = !lookBusy) {
                        if (selected != block.id) selectLook(part, block.id)
                        choosing = null
                    }
                }
            },
            confirmButton = { TextButton(onClick = { choosing = null }) { Text("Close") } },
        )
    }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            StudioIconButton("Back", StudioSymbol.Back, { if (page == null) close() else page = null })
            Text(page?.title ?: "Settings", Modifier.weight(1f).semantics { heading() },
                style = MaterialTheme.typography.headlineMedium)
        }
        when (page) {
            null -> LazyVerticalGrid(
                columns = GridCells.Adaptive(280.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(bottom = 24.dp),
            ) {
                items(SettingsPage.entries, key = SettingsPage::name) { target ->
                    SettingsRow(target.title, target.detail, target.icon) { page = target }
                }
            }
            SettingsPage.Playback -> Box(Modifier.weight(1f).padding(bottom = 24.dp)) { playback() }
            else -> Column(
                Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                when (page) {
                    SettingsPage.Appearance -> {
                        SettingsHeading("Color mode")
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            for (mode in ColorMode.entries) {
                                FilterChip(appearance.colorMode == mode, { setAppearance(appearance.copy(colorMode = mode)) },
                                    label = { Text(mode.label) }, enabled = !backupBusy)
                            }
                        }
                        if (selectedLooks[BlockChoice.Theme]?.appearance?.theme?.lightColors == null &&
                            BlockChoice.Theme in selectedLooks) {
                            Text("This add-on supplies a single palette.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        SettingsToggle("Cover accents", "Tint the bundled palette with the current cover.",
                            appearance.coverAccents, !backupBusy) { setAppearance(appearance.copy(coverAccents = it)) }
                        SettingsToggle("Reduce motion", "Keep artwork steady during playback.",
                            appearance.reduceMotion, !backupBusy) { setAppearance(appearance.copy(reduceMotion = it)) }
                        SettingsHeading("Looks by surface")
                        for (part in BlockChoice.entries) {
                            SettingsRow(part.label, selectedLooks[part]?.name ?: bundledLookName, enabled = !lookBusy) { choosing = part }
                        }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(onClick = openAddOns) { Text("Manage add-ons") }
                            TextButton(onClick = resetLooks, enabled = !lookBusy && selectedLooks.isNotEmpty()) {
                                Text("Restore bundled look")
                            }
                        }
                    }
                    SettingsPage.Library -> {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = addFolder, enabled = !busy) { Text("Add folder") }
                        }
                        if (folders.isEmpty() && libraryReady) Text("Add a folder to start listening.")
                        if (scanning) LinearProgressIndicator(Modifier.fillMaxWidth())
                        for ((root, tracks) in folders) {
                            Column(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium)
                                .background(MaterialTheme.colorScheme.surface).padding(14.dp)) {
                                Text(folderLabel(root), style = MaterialTheme.typography.titleMedium)
                                Text("${tracks.size} tracks", style = MaterialTheme.typography.bodySmall)
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    TextButton(onClick = { rescan(root) }, enabled = !busy) { Text("Rescan") }
                                    TextButton(onClick = { pendingRemoval = root }, enabled = !busy) { Text("Remove") }
                                }
                            }
                        }
                    }
                    SettingsPage.Downloads -> {
                        SettingsToggle("Unmetered networks only", "Run pending in-app transfers on unmetered connections.",
                            unmetered, !networkBusy, setUnmetered)
                        SettingsRow("Open Downloads", "Track progress and manage offline files", StudioSymbol.Downloads, action = openDownloads)
                    }
                    SettingsPage.Backup -> {
                        Text("Save queues, playlists, favorites, listening history, and appearance. Add your music folders before restoring.")
                        if (backupBusy) LinearProgressIndicator(Modifier.fillMaxWidth())
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = export, enabled = !busy && !lookBusy) { Text("Save backup") }
                            OutlinedButton(onClick = import, enabled = !busy && !lookBusy) { Text("Restore backup") }
                        }
                    }
                    SettingsPage.About -> {
                        SettingsHeading("Blocks $version")
                        Text("Default appearance · $bundledLookName")
                        Text("Local playback powered by Media3 and Symphonia.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    else -> Unit
                }
            }
        }
    }
}

@Composable
private fun SettingsRow(
    title: String, detail: String, icon: StudioSymbol? = null, enabled: Boolean = true, action: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().heightIn(min = 68.dp).clip(MaterialTheme.shapes.large)
        .background(colors.surface).clickable(enabled = enabled, role = Role.Button, onClick = action).padding(14.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        icon?.let { StudioIcon(it, color = colors.primary) }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(detail, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        }
        StudioIcon(StudioSymbol.Open, Modifier.size(18.dp), color = colors.onSurfaceVariant)
    }
}

@Composable
private fun SettingsToggle(title: String, detail: String, checked: Boolean, enabled: Boolean, toggle: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 65.dp).clip(MaterialTheme.shapes.large)
        .background(MaterialTheme.colorScheme.surface).toggleable(checked, enabled = enabled,
            role = Role.Switch, onValueChange = toggle).padding(14.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(detail, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        }
        Switch(checked, onCheckedChange = null, enabled = enabled)
    }
}

@Composable
private fun LookOption(name: String, detail: String, active: Boolean, enabled: Boolean, choose: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 54.dp).selectable(active, enabled = enabled,
        role = Role.RadioButton, onClick = choose).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        RadioButton(active, onClick = null, enabled = enabled)
        Column {
            Text(name, style = MaterialTheme.typography.titleMedium)
            Text(detail, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun SettingsHeading(title: String) {
    Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
}

private fun folderLabel(root: String): String {
    val uri = Uri.parse(root)
    return runCatching { DocumentsContract.getTreeDocumentId(uri) }.getOrNull()?.takeIf(String::isNotBlank)
        ?: uri.authority.orEmpty().ifBlank { "Music folder" }
}
