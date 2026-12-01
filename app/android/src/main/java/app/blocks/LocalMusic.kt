package app.blocks

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

internal data class Song(
    val uri: String,
    val title: String,
    val artist: String,
    val album: String,
    val folder: String = "",
    val number: Int = 0,
    val albumArtist: String = "",
    val genre: String = "",
    val disc: Int = 0,
    val durationMs: Long = 0,
    val size: Long = -1,
    val modified: Long = -1,
    val clip: TrackClip? = null,
    val cueScanned: Boolean = false,
) {
    val key: String get() = clip?.let { "$uri#blocks-cue-${it.startUs}" } ?: uri

    @androidx.annotation.OptIn(UnstableApi::class)
    fun mediaItem(entryId: String = UUID.randomUUID().toString()) = MediaItem.Builder()
        .setMediaId(entryId)
        .setUri(uri)
        .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(Uri.parse(uri)).build())
        .apply {
            clip?.let {
                setClippingConfiguration(MediaItem.ClippingConfiguration.Builder()
                    .setStartPositionUs(it.startUs).setEndPositionUs(it.endUs ?: C.TIME_END_OF_SOURCE).build())
            }
        }
        .setMediaMetadata(MediaMetadata.Builder().setTitle(title).setArtist(artist).setAlbumTitle(album)
            .setTrackNumber(number.takeIf { it > 0 })
            .setAlbumArtist(albumArtist.takeIf(String::isNotBlank)).setGenre(genre.takeIf(String::isNotBlank))
            .setDiscNumber(disc.takeIf { it > 0 }).setExtras(android.os.Bundle().apply {
                putString("blocks.folder", folder)
                putLong("blocks.duration", durationMs)
                putLong("blocks.size", size)
                putLong("blocks.modified", modified)
                clip?.let {
                    putLong("blocks.cue.start", it.startUs)
                    it.endUs?.let { end -> putLong("blocks.cue.end", end) }
                }
            }).build())
        .build()

    companion object {
        fun playbackUri(item: MediaItem): Uri? = item.requestMetadata.mediaUri
            ?: item.localConfiguration?.uri ?: Uri.parse(item.mediaId).takeIf { it.scheme == "content" }


        fun from(item: MediaItem) = Song(
            playbackUri(item)?.toString().orEmpty(),
            item.mediaMetadata.title?.toString().orEmpty(),
            item.mediaMetadata.artist?.toString().orEmpty(),
            item.mediaMetadata.albumTitle?.toString().orEmpty(),
            item.mediaMetadata.extras?.getString("blocks.folder").orEmpty(),
            item.mediaMetadata.trackNumber ?: 0,
            item.mediaMetadata.albumArtist?.toString().orEmpty(),
            item.mediaMetadata.genre?.toString().orEmpty(),
            item.mediaMetadata.discNumber ?: 0,
            item.mediaMetadata.extras?.getLong("blocks.duration") ?: 0,
            item.mediaMetadata.extras?.getLong("blocks.size", -1) ?: -1,
            item.mediaMetadata.extras?.getLong("blocks.modified", -1) ?: -1,
            item.mediaMetadata.extras?.let { extras ->
                TrackClip.from(extras.getLong("blocks.cue.start", -1), extras.getLong("blocks.cue.end", -1))
            },
        )
    }
}

internal data class TrackClip(val startUs: Long, val endUs: Long?) {
    companion object {
        fun from(start: Long, end: Long) = when {
            start < 0 -> null
            end < 0 -> TrackClip(start, null)
            end > start -> TrackClip(start, end)
            else -> null
        }
    }
}

internal class LocalMusic(private val context: Context) {
    private data class Document(val id: String, val name: String, val mime: String, val size: Long, val modified: Long)

    private val extensions = setOf("mp3", "flac", "m4a", "aac", "wav", "ogg", "opus", "oga", "amr", "mka", "aif", "aiff")
    private val columns = arrayOf(
        DocumentsContract.Document.COLUMN_DOCUMENT_ID,
        DocumentsContract.Document.COLUMN_DISPLAY_NAME,
        DocumentsContract.Document.COLUMN_MIME_TYPE,
        DocumentsContract.Document.COLUMN_SIZE,
        DocumentsContract.Document.COLUMN_LAST_MODIFIED,
    )

    suspend fun scan(tree: Uri, previous: List<Song> = emptyList()): List<Song> {
        val indexed = previous.filter { it.clip == null }.associateBy(Song::uri)
        val resolver = context.contentResolver
        val rootId = DocumentsContract.getTreeDocumentId(tree)
        val folders = ArrayDeque<Pair<String, String>>()
        folders.add(rootId to "")
        val visited = mutableSetOf<String>()
        val songs = mutableListOf<Song>()
        while (folders.isNotEmpty()) {
            currentCoroutineContext().ensureActive()
            val (folderId, path) = folders.removeFirst()
            if (!visited.add(folderId)) continue
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, folderId)
            val documents = checkNotNull(resolver.query(children, columns, null, null, null)) {
                "Could not read the selected folder."
            }.use { cursor ->
                buildList {
                    while (cursor.moveToNext()) {
                        val id = cursor.getString(0) ?: continue
                        val size = if (cursor.isNull(3)) -1 else cursor.getLong(3)
                        val modified = if (cursor.isNull(4)) -1 else cursor.getLong(4)
                        add(Document(id, cursor.getString(1).orEmpty(), cursor.getString(2).orEmpty(), size, modified))
                    }
                }
            }
            val audio = mutableListOf<Pair<Document, Song>>()
            for (document in documents) {
                currentCoroutineContext().ensureActive()
                if (document.mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                    folders.add(document.id to listOf(path, document.name).filter(String::isNotEmpty).joinToString("/"))
                } else if (document.name.endsWith(".cue", ignoreCase = true)) {
                    continue
                } else if (document.mime.startsWith("audio/") || document.name.substringAfterLast('.', "").lowercase() in extensions) {
                    val uri = DocumentsContract.buildDocumentUriUsingTree(tree, document.id)
                    val cached = indexed[uri.toString()]
                    val track = if (cached != null && document.modified > 0 && document.size >= 0 &&
                        document.modified == cached.modified && document.size == cached.size
                    ) cached.copy(folder = path) else readSong(uri, document.name, path).copy(size = document.size, modified = document.modified)
                    audio.add(document to track)
                }
            }
            val byName = audio.groupBy({ it.first.name.lowercase() }, { it.second })
            val split = mutableMapOf<String, List<Song>>()
            val sheets = documents.filter { it.name.endsWith(".cue", ignoreCase = true) }.sortedBy { it.name.lowercase() }
            for (sheet in sheets) {
                currentCoroutineContext().ensureActive()
                val cue = try {
                    resolver.openInputStream(DocumentsContract.buildDocumentUriUsingTree(tree, sheet.id))?.use(::readCue)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                } ?: continue
                for ((name, segments) in cue.tracks.groupBy { it.file.lowercase() }) {
                    val source = byName[name]?.singleOrNull() ?: continue
                    if (source.uri in split || (source.durationMs > 0 &&
                        segments.last().startUs / 1_000 >= source.durationMs)) continue
                    split[source.uri] = segments.mapIndexed { index, segment ->
                        val endUs = segments.getOrNull(index + 1)?.startUs
                        val duration = ((endUs?.div(1_000) ?: source.durationMs) - segment.startUs / 1_000).coerceAtLeast(0)
                        source.copy(
                            title = segment.title.ifBlank { "${source.title} · ${segment.number}" },
                            artist = segment.performer.ifBlank { cue.performer.ifBlank { source.artist } },
                            album = cue.title.ifBlank { source.album },
                            albumArtist = cue.performer.ifBlank { source.albumArtist },
                            number = segment.number,
                            durationMs = duration,
                            clip = TrackClip(segment.startUs, endUs),
                        )
                    }
                }
            }
            for ((document, track) in audio) {
                currentCoroutineContext().ensureActive()
                val external = split[track.uri]
                if (external != null) {
                    songs.addAll(external)
                } else if (!track.cueScanned && (document.name.endsWith(".flac", ignoreCase = true) ||
                    document.mime.equals("audio/flac", ignoreCase = true))) {
                    val inspected = NativeFlac.source(resolver, Uri.parse(track.uri))
                    val embedded = inspected?.cueBoundaries.orEmpty().zipWithNext()
                    if (embedded.isEmpty()) songs.add(track.copy(cueScanned = inspected != null))
                    else for ((index, range) in embedded.withIndex()) {
                        val (start, end) = range
                        songs.add(track.copy(
                            title = "${track.title} · ${index + 1}",
                            number = index + 1,
                            durationMs = (end - start) / 1_000,
                            clip = TrackClip(start, end),
                        ))
                    }
                } else {
                    songs.add(track)
                }
            }
        }
        return songs.distinctBy(Song::key).sortedWith(compareBy({ it.folder.lowercase() }, { it.disc }, { it.number }, { it.title.lowercase() }))
    }

    fun readSong(uri: Uri, fileName: String, folder: String = ""): Song {
        val fallback = Song(uri.toString(), fileName.substringBeforeLast('.').ifBlank { "Untitled track" }, "", "", folder)
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, uri)
            fallback.copy(
                title = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)?.takeIf(String::isNotBlank)
                    ?: fallback.title,
                artist = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST).orEmpty(),
                album = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM).orEmpty(),
                number = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER)
                    ?.substringBefore('/')?.toIntOrNull() ?: 0,
                disc = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DISC_NUMBER)
                    ?.substringBefore('/')?.toIntOrNull() ?: 0,
                albumArtist = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST).orEmpty(),
                genre = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_GENRE).orEmpty(),
                durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0,
            )
        } catch (_: RuntimeException) {
            fallback
        } finally {
            runCatching { retriever.release() }
        }
    }

    fun readSelectedSong(uri: Uri): Song {
        require(uri.scheme == "content")
        val resolver = context.contentResolver
        val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }.orEmpty()
        val mime = resolver.getType(uri).orEmpty()
        require(mime.startsWith("audio/") || name.substringAfterLast('.', "").lowercase() in extensions) {
            "Choose a supported audio file."
        }
        return readSong(uri, name)
    }
}

internal class MusicStore(context: Context) {
    private val prefs = context.getSharedPreferences("music", Context.MODE_PRIVATE)

    fun libraries(): Map<String, List<Song>> {
        val roots = JSONObject(prefs.getString("libraries", "{}") ?: "{}")
        return roots.keys().asSequence().associateWith { key ->
            val songs = roots.getJSONArray(key)
            List(songs.length()) { SongJson.read(songs.getJSONObject(it)) }
        }
    }

    fun saveLibraries(libraries: Map<String, List<Song>>) {
        val roots = JSONObject()
        for ((uri, songs) in libraries) roots.put(uri, JSONArray(songs.map(SongJson::write)))
        prefs.edit().putString("libraries", roots.toString()).apply()
    }
}

internal object SongJson {
    fun read(value: JSONObject) = Song(
        value.getString("uri"), value.getString("title"), value.optString("artist"),
        value.optString("album"), value.optString("folder"), value.optInt("number"),
        value.optString("albumArtist"), value.optString("genre"), value.optInt("disc"), value.optLong("duration"),
        value.optLong("size", -1), value.optLong("modified", -1),
        TrackClip.from(value.optLong("cueStartUs", -1), value.optLong("cueEndUs", -1)),
        value.optBoolean("cueScanned"),
    )

    fun write(song: Song) = JSONObject()
        .put("uri", song.uri).put("title", song.title).put("artist", song.artist)
        .put("album", song.album).put("folder", song.folder).put("number", song.number)
        .put("albumArtist", song.albumArtist).put("genre", song.genre).put("disc", song.disc)
        .put("duration", song.durationMs).put("size", song.size).put("modified", song.modified)
        .put("cueScanned", song.cueScanned)
        .apply {
            song.clip?.let {
                put("cueStartUs", it.startUs)
                it.endUs?.let { end -> put("cueEndUs", end) }
            }
        }
}
