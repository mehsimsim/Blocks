package app.blocks

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
    LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(bottom = 20.dp)) {
        if (current != null) item(key = "now-playing", contentType = "feature") {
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
        if (selection.isEmpty()) item(key = "empty-library", contentType = "feature") {
            Card(shape = MaterialTheme.shapes.extraLarge) {
                Column(Modifier.fillMaxWidth().padding(24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Your music collection", style = MaterialTheme.typography.headlineSmall)
                    Text("Add a folder to listen offline.")
                    Button(onClick = openLibrary) { Text("Open library") }
                }
            }
        } else {
            item(key = "library-heading", contentType = "heading") {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(if (recent.isEmpty()) "From your library" else "Recently played", style = MaterialTheme.typography.titleLarge)
                    TextButton(onClick = openLibrary) { Text("See all") }
                }
            }
            itemsIndexed(selection, key = { _, song -> song.uri }, contentType = { _, _ -> "song" }) { index, song ->
                SongLabel(song, Modifier.fillMaxWidth().clickable(enabled = connected) { play(tracks, index) }
                    .padding(horizontal = 6.dp, vertical = 7.dp))
            }
        }
    }
}
