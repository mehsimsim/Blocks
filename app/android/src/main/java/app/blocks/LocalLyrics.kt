package app.blocks

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract

internal data class LyricLine(val timeMs: Long, val text: String)
internal data class LocalLyrics(val lines: List<LyricLine>, val plain: String)

internal fun LocalLyrics.forClip(clip: TrackClip): LocalLyrics? {
    val startMs = clip.startUs / 1_000
    val endMs = clip.endUs?.div(1_000) ?: Long.MAX_VALUE
    val relevant = lines.filter { it.timeMs in startMs until endMs }
        .map { it.copy(timeMs = it.timeMs - startMs) }
    return relevant.takeIf(List<LyricLine>::isNotEmpty)?.let { LocalLyrics(it, "") }
}

private val lrcTime = Regex("\\[(\\d{1,4}):([0-5]\\d)(?:[.:](\\d{1,3}))?]")
private val lrcOffset = Regex("^\\[offset:([+-]?\\d{1,8})]$", RegexOption.IGNORE_CASE)
private val lrcTag = Regex("^\\[[a-zA-Z]+:.*]$")
private const val lyricLimit = 256 * 1024

internal fun findLocalLyrics(resolver: ContentResolver, uri: Uri): LocalLyrics? {
    if (!DocumentsContract.isTreeUri(uri)) {
        return NativeFlac.source(resolver, uri)?.lyrics?.let(::parseLyrics)
    }
    val id = DocumentsContract.getDocumentId(uri)
    // Only providers using a canonical, path-shaped document ID can resolve siblings this way.
    val separator = id.lastIndexOf('/')
    if (separator < 0 && ':' !in id) return NativeFlac.source(resolver, uri)?.lyrics?.let(::parseLyrics)
    val parent = if (separator >= 0) id.substring(0, separator) else id.substringBefore(':') + ":"
    val baseName = id.substringAfterLast('/').substringAfterLast(':').substringBeforeLast('.')
    val children = DocumentsContract.buildChildDocumentsUriUsingTree(uri, parent)
    val columns = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME)
    val candidates = runCatching { resolver.query(children, columns, null, null, null)?.use {
        buildMap {
            while (it.moveToNext()) {
                val name = it.getString(1) ?: continue
                if (name.equals("$baseName.lrc", ignoreCase = true)) put("lrc", it.getString(0))
                if (name.equals("$baseName.txt", ignoreCase = true)) put("txt", it.getString(0))
            }
        }
    } }.getOrNull().orEmpty()
    for (extension in listOf("lrc", "txt")) {
        val sibling = candidates[extension] ?: continue
        val source = DocumentsContract.buildDocumentUriUsingTree(uri, sibling)
        val bytes = resolver.openInputStream(source)?.use { stream ->
            val result = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(4096)
            while (true) {
                val length = stream.read(buffer)
                if (length < 0) break
                if (result.size() + length > lyricLimit) return@use null
                result.write(buffer, 0, length)
            }
            result.toByteArray()
        } ?: continue
        parseLyrics(bytes.toString(Charsets.UTF_8))?.let { return it }
    }
    return NativeFlac.source(resolver, uri)?.lyrics?.let(::parseLyrics)
}

private fun parseLyrics(text: String): LocalLyrics? {
    val lines = text.removePrefix("\uFEFF").lineSequence().map(String::trimEnd).filter(String::isNotBlank).toList()
    val offset = lines.firstNotNullOfOrNull { lrcOffset.matchEntire(it)?.groupValues?.get(1)?.toLongOrNull() } ?: 0L
    val timed = lines.asSequence().flatMap { line ->
        var start = 0
        val timestamps = lrcTime.findAll(line).takeWhile {
            if (it.range.first != start) return@takeWhile false
            start = it.range.last + 1
            true
        }.toList()
        val content = line.substring(start).trim()
        timestamps.map { match ->
            val (_, minutes, seconds, fraction) = match.groupValues
            val milliseconds = fraction.padEnd(3, '0').toInt()
            LyricLine(((minutes.toLong() * 60 + seconds.toLong()) * 1000 + milliseconds + offset).coerceAtLeast(0), content)
        }
    }.take(4_000).sortedBy(LyricLine::timeMs).toList()
    val plain = lines.filterNot(lrcTag::matches).joinToString("\n")
    return if (timed.isNotEmpty() || plain.isNotBlank()) LocalLyrics(timed, plain) else null
}
