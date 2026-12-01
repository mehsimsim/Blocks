package app.blocks

import android.content.Context
import android.os.Bundle
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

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

internal enum class QueueAction { Create, Duplicate, Switch, Rename, Delete, Play, Move, MoveTo, Remove, RemoveSelected, Clear }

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
        val state = JSONObject(prefs.getString("queue-state-$id", "{}") ?: "{}")
        val tracks = JSONArray(prefs.getString("queue-tracks-$id", "[]") ?: "[]")
        val entries = List(tracks.length()) { index ->
            val value = tracks.getJSONObject(index)
            QueueEntry(SongJson.read(value), value.getString("id"))
        }
        val order = state.optJSONArray("order") ?: JSONArray()
        return QueueSnapshot(entries, state.optInt("index"), state.optLong("position"),
            state.optBoolean("shuffle"), state.optInt("repeat"), List(order.length()) { order.getString(it) })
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
