package app.blocks

import android.content.Context
import android.os.Bundle
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

internal data class QueueEntry(val song: Song, val id: String = UUID.randomUUID().toString())

internal data class QueueSnapshot(
    val entries: List<QueueEntry> = emptyList(),
    val index: Int = 0,
    val position: Long = 0,
    val shuffle: Boolean = false,
    val repeat: Int = 0,
    val shuffleOrder: List<String> = emptyList(),
)

internal const val defaultQueueId = "default"
internal data class NamedQueue(val id: String, val name: String)
internal data class SavedQueue(
    val name: String,
    val tracks: List<String>,
    val index: Int,
    val position: Long,
    val shuffle: Boolean,
    val repeat: Int,
    val order: List<Int>,
) {
    fun restore(available: Map<String, Song>): QueueSnapshot? {
        val mapped = tracks.map { available[it]?.let { song -> QueueEntry(song) } }
        val entries = mapped.filterNotNull()
        if (entries.isEmpty()) return null
        val selected = mapped.getOrNull(index)
        val restoredOrder = order.mapNotNull { mapped.getOrNull(it)?.id }.distinct()
        return QueueSnapshot(entries,
            entries.indexOf(selected).coerceAtLeast(0),
            if (selected == null) 0 else position.coerceIn(0, selected.song.durationMs.takeIf { it > 0 } ?: Long.MAX_VALUE),
            shuffle, repeat.coerceIn(0, 2), restoredOrder.takeIf { it.size == entries.size }.orEmpty())
    }

    companion object {
        fun from(name: String, snapshot: QueueSnapshot): SavedQueue {
            val indices = snapshot.entries.mapIndexed { index, entry -> entry.id to index }.toMap()
            return SavedQueue(name, snapshot.entries.map { it.song.key }, snapshot.index, snapshot.position,
                snapshot.shuffle, snapshot.repeat, snapshot.shuffleOrder.mapNotNull(indices::get))
        }
    }
}

internal data class PreparedQueue(val queue: NamedQueue, val state: String, val tracks: String)

/** One-use payloads stay in the app process and only their tokens go through Binder. */
internal object QueueRestoreRequests {
    private val requests = ConcurrentHashMap<String, List<PreparedQueue>>()
    fun stage(queues: List<PreparedQueue>): String = UUID.randomUUID().toString().also { requests[it] = queues }
    fun take(token: String): List<PreparedQueue>? = requests.remove(token)
}

internal data class QueueCatalog(
    val queues: List<NamedQueue> = listOf(NamedQueue(defaultQueueId, "Main queue")),
    val activeId: String = defaultQueueId,
) {
    fun writeTo(bundle: Bundle) {
        bundle.putString("blocks.queue.active", activeId)
        bundle.putStringArrayList("blocks.queue.ids", ArrayList(queues.map(NamedQueue::id)))
        bundle.putStringArrayList("blocks.queue.names", ArrayList(queues.map(NamedQueue::name)))
    }

    companion object {
        fun from(bundle: Bundle): QueueCatalog {
            val ids = bundle.getStringArrayList("blocks.queue.ids").orEmpty()
            val names = bundle.getStringArrayList("blocks.queue.names").orEmpty()
            if (ids.isEmpty() || ids.size != names.size) return QueueCatalog()
            return QueueCatalog(ids.zip(names, ::NamedQueue), bundle.getString("blocks.queue.active", defaultQueueId))
        }
    }
}

internal enum class QueueAction { Create, Duplicate, Switch, Rename, Delete, Play, Move, MoveTo, Remove, RemoveSelected, Clear, UndoRemoval }

internal class QueueRemoval(val queueId: String, val before: QueueSnapshot, val removed: Set<String>) {
    val remaining = before.entries.map(QueueEntry::id).filterNot(removed::contains)

    fun insertions(): List<Pair<Int, List<QueueEntry>>> = buildList {
        var index = 0
        while (index < before.entries.size) {
            if (before.entries[index].id !in removed) {
                index++
                continue
            }
            val start = index
            do {
                index++
            } while (index < before.entries.size && before.entries[index].id in removed)
            add(start to before.entries.subList(start, index))
        }
    }
}

internal class QueueStore(context: Context) {
    private val prefs = context.getSharedPreferences("music", Context.MODE_PRIVATE)

    fun catalog(): QueueCatalog {
        prefs.getString("queue-catalog", null)?.let { encoded ->
            val value = JSONObject(encoded)
            val names = value.getJSONObject("names")
            val queues = names.keys().asSequence().map { NamedQueue(it, names.getString(it)) }.toList()
            return QueueCatalog(queues, value.getString("active"))
        }

        val catalog = QueueCatalog()
        val legacy = JSONObject(prefs.getString("queues", "{}") ?: "{}")
        val active = JSONObject(prefs.getString("active", "{}") ?: "{}")
        prefs.getString("active-tracks", null)?.let { active.put("tracks", JSONArray(it)) }
        val edit = prefs.edit()
        fun migrate(id: String, value: JSONObject) {
            val tracks = value.optJSONArray("tracks") ?: JSONArray()
            val entries = List(tracks.length()) { QueueEntry(SongJson.read(tracks.getJSONObject(it))) }
            val snapshot = QueueSnapshot(entries, value.optInt("index"), value.optLong("position"),
                value.optBoolean("shuffle"), value.optInt("repeat"))
            edit.putString("queue-state-$id", writeState(snapshot).toString())
            edit.putString("queue-tracks-$id", writeTracks(entries).toString())
        }
        migrate(defaultQueueId, active)
        val imported = legacy.keys().asSequence().map { name ->
            val id = UUID.randomUUID().toString()
            migrate(id, legacy.getJSONObject(name))
            NamedQueue(id, name)
        }.toList()
        val migrated = catalog.copy(queues = catalog.queues + imported)
        edit.putString("queue-catalog", writeCatalog(migrated).toString())
            .remove("active").remove("active-tracks").remove("queues").apply()
        return migrated
    }

    fun load(id: String): QueueSnapshot {
        return readSnapshot(prefs.getString("queue-state-$id", "{}"), prefs.getString("queue-tracks-$id", "[]"))
    }

    fun backup(): List<SavedQueue> {
        val snapshot = prefs.all
        val names = (snapshot["queue-catalog"] as? String)?.let { JSONObject(it).getJSONObject("names") } ?: return emptyList()
        return names.keys().asSequence().mapNotNull { id ->
            val captured = readSnapshot(snapshot["queue-state-$id"] as? String, snapshot["queue-tracks-$id"] as? String)
            SavedQueue.from(names.getString(id), captured).takeIf { it.tracks.isNotEmpty() }
        }.toList()
    }

    fun prepare(queues: List<SavedQueue>, available: Map<String, Song>): List<PreparedQueue> =
        queues.mapNotNull { archived ->
            val snapshot = archived.restore(available) ?: return@mapNotNull null
            val identity = JSONArray(listOf(archived.name, JSONArray(snapshot.entries.map { it.song.key }))).toString()
            val id = UUID.nameUUIDFromBytes(identity.toByteArray(Charsets.UTF_8)).toString()
            PreparedQueue(NamedQueue(id, archived.name), writeState(snapshot).toString(), writeTracks(snapshot.entries).toString())
        }

    private fun readSnapshot(stateJson: String?, tracksJson: String?): QueueSnapshot {
        val state = JSONObject(stateJson ?: "{}")
        val tracks = JSONArray(tracksJson ?: "[]")
        val entries = List(tracks.length()) { index ->
            val value = tracks.getJSONObject(index)
            QueueEntry(SongJson.read(value), value.getString("id"))
        }
        val order = state.optJSONArray("order") ?: JSONArray()
        return QueueSnapshot(entries, state.optInt("index"), state.optLong("position"),
            state.optBoolean("shuffle"), state.optInt("repeat"), List(order.length()) { order.getString(it) })
    }

    fun saveImported(catalog: QueueCatalog, imported: List<PreparedQueue>) {
        val edit = prefs.edit().putString("queue-catalog", writeCatalog(catalog).toString())
        for ((queue, state, tracks) in imported) {
            edit.putString("queue-state-${queue.id}", state)
            edit.putString("queue-tracks-${queue.id}", tracks)
        }
        edit.apply()
    }

    fun checkpoint(id: String, snapshot: QueueSnapshot, timelineChanged: Boolean) {
        val edit = prefs.edit().putString("queue-state-$id", writeState(snapshot).toString())
        if (timelineChanged) edit.putString("queue-tracks-$id", writeTracks(snapshot.entries).toString())
        edit.apply()
    }

    fun saveCatalog(catalog: QueueCatalog, added: Pair<String, QueueSnapshot>? = null, removed: String? = null) {
        val edit = prefs.edit().putString("queue-catalog", writeCatalog(catalog).toString())
        added?.let { (id, snapshot) ->
            edit.putString("queue-state-$id", writeState(snapshot).toString())
            edit.putString("queue-tracks-$id", writeTracks(snapshot.entries).toString())
        }
        removed?.let { edit.remove("queue-state-$it").remove("queue-tracks-$it") }
        edit.apply()
    }

    private fun writeCatalog(catalog: QueueCatalog) = JSONObject()
        .put("active", catalog.activeId)
        .put("names", JSONObject().apply { catalog.queues.forEach { put(it.id, it.name) } })

    private fun writeState(snapshot: QueueSnapshot) = JSONObject()
        .put("index", snapshot.index).put("position", snapshot.position).put("shuffle", snapshot.shuffle)
        .put("repeat", snapshot.repeat).put("order", JSONArray(snapshot.shuffleOrder))

    private fun writeTracks(entries: List<QueueEntry>) =
        JSONArray(entries.map { SongJson.write(it.song).put("id", it.id) })
}
