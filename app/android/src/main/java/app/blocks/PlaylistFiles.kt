package app.blocks

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import java.io.ByteArrayOutputStream

internal object PlaylistFiles {
    private const val maxBytes = 2 * 1024 * 1024
    private const val maxTracks = 10_000
    data class Imported(val name: String, val tracks: List<Song>, val skipped: Int)

    fun read(resolver: ContentResolver, uri: Uri, library: List<Song>): Imported {
        require(uri.scheme == "content")
        val bytes = requireNotNull(resolver.openInputStream(uri)).use { input ->
            val data = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val size = input.read(buffer)
                if (size < 0) break
                require(data.size() + size <= maxBytes) { "Playlist exceeds 2 MiB." }
                data.write(buffer, 0, size)
            }
            data.toByteArray()
        }
        val byUri = library.associateBy(Song::key)
        val byPath = library.filter { it.clip == null }.mapNotNull { song -> path(song)?.let { it to song } }.groupBy({ it.first }, { it.second })
        val byName = byPath.entries.flatMap { (path, songs) -> songs.map { path.substringAfterLast('/') to it } }
            .groupBy({ it.first }, { it.second })
        val tracks = ArrayList<Song>()
        var skipped = 0
        val lines = bytes.toString(Charsets.UTF_8).removePrefix("\uFEFF").lineSequence()
        for (line in lines) {
            val value = line.trim()
            if (value.isBlank() || value.startsWith('#')) continue
            require(tracks.size + skipped < maxTracks) { "Playlist exceeds 10,000 entries." }
            val reference = Uri.parse(value)
            val normalized = when {
                reference.scheme == "file" -> reference.path.orEmpty()
                reference.scheme == null || value.getOrNull(1) == ':' -> value
                else -> ""
            }.replace('\\', '/').removePrefix("./")
            val song = byUri[value] ?: byPath[normalized]?.singleOrNull()
                ?: byName[normalized.substringAfterLast('/')]?.singleOrNull()
            if (song == null) skipped++ else tracks.add(song)
        }
        require(tracks.isNotEmpty()) { "This playlist has no tracks in your granted library folders." }
        val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }?.substringBeforeLast('.')?.take(60)?.trim()
        return Imported(name.orEmpty().ifBlank { "Imported playlist" }, tracks, skipped)
    }

    fun write(resolver: ContentResolver, uri: Uri, entries: List<QueueEntry>) {
        require(uri.scheme == "content" && entries.size <= maxTracks)
        requireNotNull(resolver.openOutputStream(uri, "wt")).bufferedWriter(Charsets.UTF_8).use { writer ->
            writer.appendLine("#EXTM3U")
            for ((song) in entries) {
                val duration = if (song.durationMs > 0) song.durationMs / 1000 else -1
                val label = listOf(song.artist, song.title).filter(String::isNotBlank).joinToString(" - ")
                    .replace('\n', ' ').replace('\r', ' ')
                val relative = path(song)?.takeUnless { it.any { char -> char == '\n' || char == '\r' } }
                val reference = when {
                    song.clip != null -> song.key
                    relative?.startsWith('#') == true -> "./$relative"
                    else -> relative ?: song.uri
                }
                writer.appendLine("#EXTINF:$duration,$label").appendLine(reference)
            }
        }
    }

    private fun path(song: Song): String? {
        val uri = Uri.parse(song.uri)
        if (!DocumentsContract.isTreeUri(uri)) return null
        return runCatching {
            val root = DocumentsContract.getTreeDocumentId(uri)
            val id = DocumentsContract.getDocumentId(uri)
            val prefix = if (root.endsWith(':')) root else "$root/"
            id.takeIf { it.startsWith(prefix) }?.removePrefix(prefix)?.takeUnless(String::isBlank)
        }.getOrNull()
    }
}
