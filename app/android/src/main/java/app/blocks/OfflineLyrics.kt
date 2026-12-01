package app.blocks

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONObject

internal object NativeBlockRuntime {
    val offlineLyrics: Boolean by lazy {
        NativeFlac.available && runCatching { supportsOfflineLyrics() }.getOrDefault(false)
    }

    private external fun supportsOfflineLyrics(): Boolean

    external fun lyrics(
        component: ByteArray,
        endpoint: String,
        title: String,
        artist: String,
        album: String,
        durationMs: Long,
    ): ByteArray?
}

internal data class ModuleLyrics(val lyrics: LocalLyrics, val publisher: String)

internal suspend fun BlockLibrary.findModuleLyrics(song: Song): ModuleLyrics? {
    if (!NativeBlockRuntime.offlineLyrics) return null
    val enabled = runCatching { lyricsOrder() }.getOrDefault(emptyList())
    for (source in enabled) {
        currentCoroutineContext().ensureActive()
        val component = runCatching { lyricsComponent(source) }.getOrNull() ?: continue
        val result = runCatching {
            val bytes = NativeBlockRuntime.lyrics(component.bytes, source.endpoint,
                song.title.take(256), song.artist.take(256), song.album.take(256), song.durationMs)
                ?: return@runCatching null
            val payload = JSONObject(bytes.toString(Charsets.UTF_8))
            val lines = payload.optJSONArray("lines")
            if (lines == null) LocalLyrics(emptyList(), payload.getString("plain")) else {
                LocalLyrics(List(lines.length()) { index ->
                    val line = lines.getJSONObject(index)
                    LyricLine(line.getLong("time_ms"), line.getString("text"))
                }, "")
            }
        }.getOrNull()
        currentCoroutineContext().ensureActive()
        if (result != null && runCatching { lyricsStillEnabled(source, component.digest) }.getOrDefault(false)) {
            return ModuleLyrics(result, component.publisher)
        }
    }
    return null
}
