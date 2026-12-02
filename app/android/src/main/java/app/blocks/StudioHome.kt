package app.blocks

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

internal fun HomeLookData.hasContent(shelf: String): Boolean = when (shelf) {
    "recent" -> recent.isNotEmpty()
    "favorites" -> favorites.isNotEmpty() && library.any { it.key in favorites }
    "albums" -> library.any { it.album.isNotBlank() }
    else -> library.isNotEmpty()
}

@Composable
internal fun RenderHomeLookNode(node: LookNode, current: Song?, home: HomeLookData) {
    val colors = MaterialTheme.colorScheme
    when (node.type) {
        "now-playing" -> if (current != null) {
            val gradient = remember(colors.primaryContainer, colors.surface) {
                Brush.horizontalGradient(listOf(colors.primaryContainer, colors.surface))
            }
            Row(
                Modifier.fillMaxWidth().clip(MaterialTheme.shapes.extraLarge).background(gradient)
                    .clickable(role = Role.Button, onClickLabel = "Open Now Playing", onClick = home.openPlayer)
                    .padding(14.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TrackArtwork(current, Modifier.size(88.dp), 360)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text("Now Playing", color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelLarge)
                    SongLabel(current, Modifier.fillMaxWidth(), prominent = true)
                }
                StudioIcon(StudioSymbol.Open, Modifier.size(18.dp))
            }
        }
        "library-empty" -> {
            Column(
                Modifier.fillMaxWidth().clip(MaterialTheme.shapes.extraLarge).background(colors.surface).padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                StudioIcon(StudioSymbol.Library, Modifier.size(28.dp), color = colors.primary)
                Text("Your music collection", Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
                Text("Add a folder to listen offline.", color = colors.onSurfaceVariant)
                TextButton(onClick = home.openLibrary) { Text("Open library") }
            }
        }
        "music-shelf" -> MusicShelf(node, home)
    }
}

@Composable
private fun MusicShelf(node: LookNode, home: HomeLookData) {
    val albums = node.value == "albums"
    val playlist = remember(node.value, home.library, home.recent, home.favorites) {
        when (node.value) {
            "albums" -> emptyList()
            "recent" -> home.recent
            "favorites" -> home.library.filter { it.key in home.favorites }
            else -> home.library
        }
    }
    val groups = remember(albums, playlist, home.library) {
        if (albums) home.library.filter { it.album.isNotBlank() }
                .groupBy { it.albumArtist.ifBlank { it.artist } to it.album }.values.take(16)
        else playlist.take(16).map { listOf(it) }
    }
    val largeType = LocalDensity.current.fontScale > 1.4f
    val tileWidth = if (largeType) 180.dp else 146.dp
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(node.title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(end = 4.dp)) {
            itemsIndexed(groups, key = { _, tracks -> tracks.first().key }) { index, tracks ->
                val song = tracks.first()
                Column(
                    Modifier.width(tileWidth).clip(MaterialTheme.shapes.large).background(MaterialTheme.colorScheme.surface)
                        .clickable(enabled = home.connected, role = Role.Button, onClickLabel = if (albums) "Play album" else "Play track") {
                            if (albums) home.play(tracks, 0) else home.play(playlist, index)
                        },
                ) {
                    TrackArtwork(song, Modifier.fillMaxWidth().aspectRatio(1f), 348)
                    Column(Modifier.padding(horizontal = 10.dp, vertical = 9.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(if (albums) song.album else song.title, style = MaterialTheme.typography.titleMedium,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(if (albums) song.albumArtist.ifBlank { song.artist.ifBlank { "${tracks.size} tracks" } }
                        else song.artist.ifBlank { song.description() }, style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}
