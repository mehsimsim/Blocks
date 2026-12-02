package app.blocks

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import android.util.JsonReader
import android.util.JsonToken
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream

internal data class SavedModule(
    val id: String,
    val fingerprint: String,
    val version: String,
    val choices: Set<BlockChoice>,
)

internal data class LibraryBackup(
    val library: Map<String, List<Song>>,
    val collection: CollectionStore.Backup,
    val reduceMotion: Boolean,
    val modules: List<SavedModule>,
    val lyricsOrder: List<BlockLibrary.LyricsSource>,
    val queues: List<SavedQueue> = emptyList(),
    val appearance: AppearancePreferences? = null,
) {
    fun matchTracks(available: Sequence<Song>): Map<String, Song> {
        val direct = available.associateBy(Song::key).toMutableMap()
        val candidates = direct.values.mapNotNull { song -> portableKey(song)?.let { it to song } }
            .groupBy({ it.first }, { it.second })
        for (archived in library.values.asSequence().flatten()) {
            if (archived.key in direct) continue
            val match = portableKey(archived)?.let(candidates::get)?.singleOrNull() ?: continue
            direct[archived.key] = match
        }
        return direct
    }

    fun write(output: OutputStream) {
        val folders = JSONArray()
        for ((root, songs) in library) {
            folders.put(JSONObject().put("root", root).put("tracks", JSONArray(songs.map(SongJson::write))))
        }
        val playlists = collection.playlists.map { JSONObject().put("name", it.name).put("tracks", JSONArray(it.uris)) }
        val history = collection.history.map {
            JSONObject().put("uri", it.uri).put("playedAt", it.playedAt).put("count", it.count)
        }
        val addons = modules.map {
            JSONObject().put("id", it.id).put("fingerprint", it.fingerprint).put("version", it.version)
                .put("choices", JSONArray(it.choices.map(BlockChoice::key)))
        }
        require(queues.sumOf { it.tracks.size.toLong() } <= maxQueueEntries) { "The backup contains more than 50,000 queue entries." }
        val savedQueues = queues.map { queue ->
            JSONObject().put("name", queue.name).put("tracks", JSONArray(queue.tracks)).put("index", queue.index)
                .put("position", queue.position).put("shuffle", queue.shuffle).put("repeat", queue.repeat)
                .put("order", JSONArray(queue.order))
        }
        val payload = JSONObject()
            .put("format", "blocks-library")
            .put("version", 1)
            .put("reduceMotion", reduceMotion)
            .put("folders", folders)
            .put("playlists", JSONArray(playlists))
            .put("favorites", JSONArray(collection.favorites))
            .put("history", JSONArray(history))
            .put("addOns", JSONArray(addons))
            .put("lyricsOrder", JSONArray(lyricsOrder.map { JSONArray().put(it.id).put(it.endpoint) }))
            .put("queues", JSONArray(savedQueues))
            .put("appearance", appearance?.let {
                JSONObject().put("colorMode", it.colorMode.name).put("coverAccents", it.coverAccents)
            })
            .toString().toByteArray(Charsets.UTF_8)
        require(payload.size <= maxBytes) { "This backup exceeds 32 MiB." }
        output.write(payload)
    }

    companion object {
        private const val maxBytes = 32 * 1024 * 1024
        private const val maxQueueEntries = 50_000L

        private data class TrackKey(
            val folder: String, val file: String, val size: Long, val duration: Long, val title: String, val artist: String, val startUs: Long?,
        )

        private fun portableKey(song: Song): TrackKey? {
            if (song.size <= 0 || song.durationMs <= 0) return null
            val id = runCatching { DocumentsContract.getDocumentId(Uri.parse(song.uri)) }.getOrNull() ?: return null
            val file = id.substringAfterLast('/').substringAfterLast(':')
            return TrackKey(song.folder, file, song.size, song.durationMs, song.title, song.artist, song.clip?.startUs)
        }

        fun grantedRoots(resolver: ContentResolver): Set<String> =
            resolver.persistedUriPermissions.filter { it.isReadPermission }.map { it.uri.toString() }.toSet()

        fun read(input: InputStream): LibraryBackup {
            val bytes = ByteArrayOutputStream()
            val buffer = ByteArray(16 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                require(bytes.size() + count <= maxBytes) { "This backup exceeds 32 MiB." }
                bytes.write(buffer, 0, count)
            }
            val document = bytes.toString(Charsets.UTF_8.name())
            validateJson(document)
            val json = JSONObject(document)
            require(json.get("format") == "blocks-library" && json.getInt("version") == 1) {
                "This backup format isn’t supported."
            }
            val folders = json.getJSONArray("folders")
            val roots = (0 until folders.length()).associate { index ->
                val folder = folders.getJSONObject(index)
                val tracks = folder.getJSONArray("tracks")
                folder.getString("root") to List(tracks.length()) { SongJson.read(tracks.getJSONObject(it)) }
            }
            val playlistList = json.getJSONArray("playlists")
            val playlists = List(playlistList.length()) { index ->
                val playlist = playlistList.getJSONObject(index)
                val name = playlist.getString("name").trim()
                require(name.isNotBlank() && name.length <= 60)
                CollectionStore.SavedPlaylist(name, playlist.getJSONArray("tracks").strings())
            }
            val stats = json.getJSONArray("history")
            val history = List(stats.length()) { index ->
                val listen = stats.getJSONObject(index)
                CollectionStore.Listen(listen.getString("uri"), listen.getLong("playedAt").coerceAtLeast(0),
                    listen.getInt("count").coerceAtLeast(0))
            }
            val addons = json.getJSONArray("addOns")
            val modules = List(addons.length()) { index ->
                val block = addons.getJSONObject(index)
                val enabled = block.getJSONArray("choices").strings().toSet()
                SavedModule(block.getString("id"), block.getString("fingerprint"), block.getString("version"),
                    BlockChoice.entries.filter { it.key in enabled }.toSet())
            }.distinctBy(SavedModule::id)
            val rank = json.getJSONArray("lyricsOrder")
            val order = List(rank.length()) { index ->
                val item = rank.getJSONArray(index)
                BlockLibrary.LyricsSource(item.getString(0), item.getString(1))
            }
            val savedQueues = json.optJSONArray("queues") ?: JSONArray()
            require(savedQueues.length() <= 100)
            var remaining = maxQueueEntries
            val queues = List(savedQueues.length()) { index ->
                val value = savedQueues.getJSONObject(index)
                val tracks = value.getJSONArray("tracks")
                remaining -= tracks.length().toLong()
                require(remaining >= 0)
                val name = value.getString("name").trim()
                require(name.isNotBlank() && name.length <= 60)
                val shuffleOrder = value.getJSONArray("order")
                require(shuffleOrder.length() <= tracks.length())
                SavedQueue(name, tracks.strings(), value.getInt("index"), value.getLong("position"),
                    value.getBoolean("shuffle"), value.getInt("repeat"),
                    List(shuffleOrder.length()) { shuffleOrder.getInt(it) })
            }
            val reduce = json.getBoolean("reduceMotion")
            val appearance = json.optJSONObject("appearance")?.let { value ->
                val mode = ColorMode.entries.firstOrNull { it.name == value.optString("colorMode") } ?: ColorMode.System
                AppearancePreferences(mode, reduce, value.optBoolean("coverAccents", true))
            }
            return LibraryBackup(roots, CollectionStore.Backup(playlists, json.getJSONArray("favorites").strings().toSet(), history),
                reduce, modules, order, queues, appearance)
        }

        private fun JSONArray.strings() = List(length()) { get(it) as String }

        private fun validateJson(document: String) {
            JsonReader(document.reader()).use { reader ->
                var depth = 0
                while (true) when (reader.peek()) {
                    JsonToken.BEGIN_ARRAY, JsonToken.BEGIN_OBJECT -> {
                        require(depth < 12) { "This backup has too many nested fields." }
                        if (reader.peek() == JsonToken.BEGIN_ARRAY) reader.beginArray() else reader.beginObject()
                        depth++
                    }
                    JsonToken.END_ARRAY, JsonToken.END_OBJECT -> {
                        if (reader.peek() == JsonToken.END_ARRAY) reader.endArray() else reader.endObject()
                        depth--
                    }
                    JsonToken.NAME -> reader.nextName()
                    JsonToken.END_DOCUMENT -> return
                    else -> reader.skipValue()
                }
            }
        }
    }
}
