package app.blocks

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

@Composable
internal fun HomeScreen(
    songs: List<Song>,
    current: Song?,
    recent: List<Song>,
    connected: Boolean,
    openPlayer: () -> Unit,
    openLibrary: () -> Unit,
    play: (List<Song>, Int) -> Unit,
) {
    val tracks = recent.ifEmpty { songs }
    val selection = remember(tracks) { tracks.take(12) }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val artworkGrid = maxWidth >= 550.dp && LocalDensity.current.fontScale <= 1.4f
        LazyVerticalGrid(
            columns = if (artworkGrid) GridCells.Adaptive(164.dp) else GridCells.Fixed(1),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalArrangement = Arrangement.spacedBy(if (artworkGrid) 14.dp else 6.dp),
            contentPadding = PaddingValues(bottom = 20.dp),
        ) {
            if (current != null) item(key = "now-playing", contentType = "feature", span = { GridItemSpan(maxLineSpan) }) {
                Card(onClick = openPlayer, shape = MaterialTheme.shapes.extraLarge) {
                    Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        TrackArtwork(current, Modifier.size(80.dp), 256)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("Now playing", style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary)
                            SongLabel(current, Modifier.fillMaxWidth(), prominent = true)
                        }
                    }
                }
            }
            if (selection.isEmpty()) item(key = "empty-library", contentType = "feature", span = { GridItemSpan(maxLineSpan) }) {
                Card(shape = MaterialTheme.shapes.extraLarge) {
                    Column(Modifier.fillMaxWidth().padding(24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("Your music collection", style = MaterialTheme.typography.headlineSmall)
                        Text("Add a folder to listen offline.")
                        Button(onClick = openLibrary) { Text("Open library") }
                    }
                }
            } else {
                item(key = "library-heading", contentType = "heading", span = { GridItemSpan(maxLineSpan) }) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically) {
                        Text(if (recent.isEmpty()) "From your library" else "Recently played",
                            Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
                        TextButton(onClick = openLibrary) { Text("See all") }
                    }
                }
                itemsIndexed(selection, key = { _, song -> song.uri }, contentType = { _, _ -> "song" }) { index, song ->
                    if (artworkGrid) {
                        Card(onClick = { play(tracks, index) }, enabled = connected, shape = MaterialTheme.shapes.large) {
                            TrackArtwork(song, Modifier.fillMaxWidth().aspectRatio(1f), 420)
                            SongLabel(song, Modifier.padding(horizontal = 10.dp, vertical = 8.dp))
                        }
                    } else {
                        SongLabel(song, Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .clickable(enabled = connected, role = Role.Button, onClickLabel = "Play track") { play(tracks, index) }
                            .padding(horizontal = 6.dp, vertical = 7.dp))
                    }
                }
            }
        }
    }
}
