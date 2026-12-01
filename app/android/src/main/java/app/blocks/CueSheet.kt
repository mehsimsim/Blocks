package app.blocks

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer

internal data class CueTrack(
    val file: String,
    val number: Int,
    val startUs: Long,
    val title: String,
    val performer: String,
)

internal data class CueSheet(val title: String, val performer: String, val tracks: List<CueTrack>)

private const val cueLimit = 256 * 1024
private val cueFile = Regex("""(?:"([^"]+)"|(.+?))\s+[a-z0-9_]+""", RegexOption.IGNORE_CASE)
private val cueTrack = Regex("""([0-9]{1,2})\s+AUDIO""", RegexOption.IGNORE_CASE)
private val cueIndex = Regex("""01\s+([0-9]{1,4}):([0-5][0-9]):([0-7][0-9])""")

internal fun readCue(input: InputStream): CueSheet? {
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(4096)
    while (true) {
        val count = input.read(buffer)
        if (count < 0) break
        if (output.size() + count > cueLimit) return null
        output.write(buffer, 0, count)
    }
    val bytes = output.toByteArray()
    val text = runCatching { Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString() }
        .getOrElse { String(bytes, charset("windows-1252")) }
    return parseCue(text.removePrefix("\uFEFF"))
}

private class PendingCueTrack(val file: String, val number: Int) {
    var title = ""
    var performer = ""
    var start: Long? = null
}

internal fun parseCue(text: String): CueSheet? {
    val tracks = mutableListOf<PendingCueTrack>()
    val files = mutableSetOf<String>()
    var file: String? = null
    var track: PendingCueTrack? = null
    var title = ""
    var performer = ""
    for (raw in text.lineSequence()) {
        val line = raw.trim()
        val split = line.indexOfFirst(Char::isWhitespace)
        if (split < 0) continue
        val directive = line.substring(0, split).uppercase()
        val value = line.substring(split).trim()
        when (directive) {
            "FILE" -> {
                val match = cueFile.matchEntire(value) ?: return null
                val name = match.groupValues[1].ifEmpty { match.groupValues[2] }
                // Resolve only actual sibling documents already enumerated under the grant.
                if (name in setOf(".", "..") || name.any { it in "/\\:" || it.isISOControl() } ||
                    !files.add(name.lowercase())) return null
                file = name
                track = null
            }
            "TRACK" -> {
                val number = cueTrack.matchEntire(value)?.groupValues?.get(1)?.toIntOrNull() ?: return null
                if (number !in 1..99 || number <= (tracks.lastOrNull()?.number ?: 0)) return null
                track = PendingCueTrack(file ?: return null, number).also(tracks::add)
            }
            "TITLE", "PERFORMER" -> {
                val label = value.removeSurrounding("\"").take(256)
                if (directive == "TITLE") {
                    if (track != null) track.title = label else if (tracks.isEmpty()) title = label
                } else {
                    if (track != null) track.performer = label else if (tracks.isEmpty()) performer = label
                }
            }
            "INDEX" -> {
                val match = cueIndex.matchEntire(value) ?: continue
                val target = track ?: return null
                if (target.start != null) return null
                val minutes = match.groupValues[1].toLong()
                val seconds = match.groupValues[2].toLong()
                val frames = match.groupValues[3].toLong()
                if (frames >= 75) return null
                target.start = ((minutes * 60 + seconds) * 75 + frames) * 1_000_000 / 75
            }
        }
    }
    if (tracks.isEmpty() || tracks.any { it.start == null }) return null
    val result = tracks.map { CueTrack(it.file, it.number, checkNotNull(it.start), it.title, it.performer) }
    if (result.zipWithNext().any { (a, b) -> a.file == b.file && a.startUs >= b.startUs }) return null
    return CueSheet(title, performer, result)
}
