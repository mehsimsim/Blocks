package app.blocks

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
internal fun MiniPlayer(
    song: Song,
    look: MiniPlayerLook?,
    playing: Boolean,
    open: () -> Unit,
    playPause: () -> Unit,
    next: (() -> Unit)?,
    interactive: Boolean = true,
) {
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)
        .clip(RoundedCornerShape(20.dp)).background(MaterialTheme.colorScheme.surfaceVariant)) {
        val supportsNext = maxWidth >= 300.dp && LocalDensity.current.fontScale <= 1.3f
        val pieces = look?.pieces ?: defaultPieces
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TrackArtwork(song, Modifier.size(42.dp), 128)
            for (piece in pieces) when (piece) {
                MiniPlayerPiece.TrackDetails, MiniPlayerPiece.TrackTitle -> {
                    val modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                        .clickable(enabled = interactive, role = Role.Button, onClickLabel = "Open Now Playing", onClick = open)
                        .padding(horizontal = 4.dp, vertical = 6.dp)
                    Box(modifier, contentAlignment = Alignment.CenterStart) {
                        if (piece == MiniPlayerPiece.TrackDetails) SongLabel(song, Modifier.fillMaxWidth())
                        else Text(song.title, style = MaterialTheme.typography.titleMedium,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                MiniPlayerPiece.PlayPause -> TextButton(onClick = playPause, enabled = interactive, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(if (playing) "Pause" else "Play", maxLines = 1)
                }
                MiniPlayerPiece.Next -> if (supportsNext && next != null) {
                    TextButton(onClick = next, enabled = interactive, modifier = Modifier.heightIn(min = 48.dp)) { Text("Next", maxLines = 1) }
                }
            }
        }
    }
}

private val defaultPieces = listOf(MiniPlayerPiece.TrackDetails, MiniPlayerPiece.PlayPause)
