package app.blocks

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.core.content.ContextCompat
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture

class PlaybackTile : TileService() {
    private var connection: ListenableFuture<MediaController>? = null
    private var player: MediaController? = null
    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            if (events.containsAny(Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_PLAY_WHEN_READY_CHANGED)) render()
        }
    }

    override fun onStartListening() {
        disconnect()
        render()
        val token = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        val future = MediaController.Builder(this, token).buildAsync()
        connection = future
        future.addListener({
            if (connection === future) {
                player = runCatching { future.get() }.getOrNull()
                player?.addListener(listener)
                render()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    override fun onStopListening() = disconnect()

    override fun onDestroy() {
        disconnect()
        super.onDestroy()
    }

    override fun onClick() {
        if (isLocked) unlockAndRun(::toggle) else toggle()
    }

    @SuppressLint("StartActivityAndCollapseDeprecated") // The Intent overload is used only through Android 13.
    private fun toggle() {
        val control = player
        if (control == null || control.currentMediaItem == null) {
            val launch = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (Build.VERSION.SDK_INT >= 34) {
                startActivityAndCollapse(PendingIntent.getActivity(this, 0, launch, PendingIntent.FLAG_IMMUTABLE))
            } else {
                @Suppress("DEPRECATION")
                startActivityAndCollapse(launch)
            }
        } else if (control.playWhenReady) {
            control.pause()
        } else {
            if (control.playbackState == Player.STATE_IDLE) control.prepare()
            if (control.playbackState == Player.STATE_ENDED) control.seekToDefaultPosition()
            control.play()
        }
    }

    private fun disconnect() {
        player?.removeListener(listener)
        player = null
        val previous = connection
        connection = null
        previous?.let(MediaController::releaseFuture)
    }

    private fun render() {
        val tile = qsTile ?: return
        val playing = player?.playWhenReady == true && player?.currentMediaItem != null
        tile.state = if (playing) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = if (playing) "Pause Blocks" else "Play Blocks"
        if (Build.VERSION.SDK_INT >= 29) {
            tile.subtitle = if (isLocked) null else player?.currentMediaItem?.mediaMetadata?.title
        }
        tile.updateTile()
    }
}
