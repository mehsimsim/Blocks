package app.blocks

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private data class ArtworkKey(val uri: String, val modified: Long, val pixels: Int)

private val artworkCache = object : LruCache<ArtworkKey, Bitmap>(6 * 1024 * 1024) {
    override fun sizeOf(key: ArtworkKey, value: Bitmap) = value.allocationByteCount
}

private val tintCache = LruCache<ArtworkKey, Color>(48)

@Composable
internal fun TrackArtwork(song: Song, modifier: Modifier, maxPixels: Int) {
    val context = LocalContext.current.applicationContext
    val key = remember(song.uri, song.modified, maxPixels) { ArtworkKey(song.uri, song.modified, maxPixels) }
    var artwork by remember(key) { mutableStateOf(artworkCache.get(key)) }
    LaunchedEffect(context, key) {
        if (song.uri.isNotBlank() && artwork == null) artwork = withContext(Dispatchers.IO) { loadArtwork(context, key) }
    }

    val start = MaterialTheme.colorScheme.primaryContainer
    val end = MaterialTheme.colorScheme.surfaceVariant
    val fallback = remember(start, end) { Brush.linearGradient(listOf(start, end)) }
    Box(modifier.clip(MaterialTheme.shapes.large).background(fallback), contentAlignment = Alignment.Center) {
        val cover = artwork
        if (cover == null) {
            Text("♫", Modifier.clearAndSetSemantics {}, style = MaterialTheme.typography.headlineLarge,
                color = MaterialTheme.colorScheme.onPrimaryContainer)
        } else {
            val bitmap = remember(cover) { cover.asImageBitmap() }
            Image(bitmap, contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
    }
}

@Composable
internal fun rememberCoverTint(track: Song?): Color? {
    val context = LocalContext.current.applicationContext
    val key = remember(track?.uri, track?.modified) { track?.let { ArtworkKey(it.uri, it.modified, 128) } }
    var tint by remember(key) { mutableStateOf(key?.let(tintCache::get)) }
    LaunchedEffect(context, key) {
        if (key != null && key.uri.isNotBlank() && tint == null) tint = withContext(Dispatchers.IO) {
            val art = loadArtwork(context, key) ?: return@withContext null
            var red = 0f
            var green = 0f
            var blue = 0f
            var total = 0f
            for (row in 1..9) for (column in 1..9) {
                val color = Color(art.getPixel(art.width * column / 10, art.height * row / 10))
                val weight = (maxOf(color.red, color.green, color.blue) - minOf(color.red, color.green, color.blue)) * color.alpha
                red += color.red * weight
                green += color.green * weight
                blue += color.blue * weight
                total += weight
            }
            if (total <= 1f) null else Color((red / total).coerceIn(0f, 1f), (green / total).coerceIn(0f, 1f),
                (blue / total).coerceIn(0f, 1f)).also { tintCache.put(key, it) }
        }
    }
    return tint
}

private fun loadArtwork(context: Context, key: ArtworkKey): Bitmap? {
    artworkCache.get(key)?.let { return it }
    val retriever = MediaMetadataRetriever()
    return try {
        retriever.setDataSource(context, Uri.parse(key.uri))
        retriever.embeddedPicture?.let { decodeArtwork(it, key.pixels) }?.also { artworkCache.put(key, it) }
    } catch (_: RuntimeException) {
        null
    } finally {
        runCatching { retriever.release() }
    }
}

private fun decodeArtwork(bytes: ByteArray, maxPixels: Int): Bitmap? {
    if (bytes.size > 16 * 1024 * 1024) return null
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    if (options.outWidth <= 0 || options.outHeight <= 0) return null
    var sampleSize = 1
    while (maxOf(options.outWidth, options.outHeight) / sampleSize > maxPixels) sampleSize *= 2
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply {
        inSampleSize = sampleSize
        inPreferredConfig = Bitmap.Config.ARGB_8888
    })
}
