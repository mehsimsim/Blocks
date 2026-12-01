package app.blocks

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import org.json.JSONObject

internal class CollectionStore(context: Context) : SQLiteOpenHelper(context, "collection.db", null, 2) {
    data class Playlist(val id: Long, val name: String, val entries: List<QueueEntry>)
    data class SavedPlaylist(val name: String, val uris: List<String>)
    data class Listen(val uri: String, val playedAt: Long, val count: Int)
    data class Backup(val playlists: List<SavedPlaylist>, val favorites: Set<String>, val history: List<Listen>)

    data class Snapshot(
        val favorites: Set<String> = emptySet(),
        val recent: List<Song> = emptyList(),
        val mostPlayed: List<Song> = emptyList(),
        val playlists: List<Playlist> = emptyList(),
    )

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE favorite (uri TEXT PRIMARY KEY NOT NULL)")
        db.execSQL("""
            CREATE TABLE listen (
                uri TEXT PRIMARY KEY NOT NULL,
                song TEXT NOT NULL,
                played_at INTEGER NOT NULL,
                count INTEGER NOT NULL
            )
        """.trimIndent())
        createPlaylists(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) createPlaylists(db)
    }

    private fun createPlaylists(db: SQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE playlist (
                id INTEGER PRIMARY KEY,
                name TEXT NOT NULL COLLATE NOCASE UNIQUE,
                tracks TEXT NOT NULL
            )
        """.trimIndent())
    }

    fun snapshot(): Snapshot {
        val db = readableDatabase
        val favorites = db.rawQuery("SELECT uri FROM favorite", null).use { cursor ->
            buildSet { while (cursor.moveToNext()) add(cursor.getString(0)) }
        }
        fun plays(order: String) = db.query("listen", arrayOf("song"), null, null, null, null, order, "100").use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(SongJson.read(JSONObject(cursor.getString(0))))
            }
        }
        val playlists = db.rawQuery("SELECT id, name, tracks FROM playlist ORDER BY name", null).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    add(Playlist(cursor.getLong(0), cursor.getString(1), readEntries(cursor.getString(2))))
                }
            }
        }
        return Snapshot(favorites, plays("played_at DESC"), plays("count DESC, played_at DESC"), playlists)
    }

    fun backup(): Backup {
        val db = readableDatabase
        db.beginTransactionNonExclusive()
        try {
            val playlists = db.rawQuery("SELECT name, tracks FROM playlist ORDER BY id", null).use { cursor ->
                buildList {
                    while (cursor.moveToNext()) {
                        add(SavedPlaylist(cursor.getString(0), readEntries(cursor.getString(1)).map { it.song.key }))
                    }
                }
            }
            val favorites = db.rawQuery("SELECT uri FROM favorite", null).use { cursor ->
                buildSet { while (cursor.moveToNext()) add(cursor.getString(0)) }
            }
            val history = db.rawQuery("SELECT uri, played_at, count FROM listen", null).use { cursor ->
                buildList {
                    while (cursor.moveToNext()) add(Listen(cursor.getString(0), cursor.getLong(1), cursor.getInt(2)))
                }
            }
            db.setTransactionSuccessful()
            return Backup(playlists, favorites, history)
        } finally {
            db.endTransaction()
        }
    }

    fun restore(backup: Backup, tracks: Map<String, Song>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val knownLists = db.rawQuery("SELECT name, tracks FROM playlist", null).use { cursor ->
                buildMap {
                    while (cursor.moveToNext()) {
                        put(cursor.getString(0).lowercase(java.util.Locale.ROOT), readEntries(cursor.getString(1)).map { it.song.key })
                    }
                }.toMutableMap()
            }
            for (playlist in backup.playlists) {
                val songs = playlist.uris.mapNotNull(tracks::get)
                if (songs.isEmpty()) continue
                val uris = songs.map(Song::key)
                var name = playlist.name
                var version = 2
                while (true) {
                    val key = name.lowercase(java.util.Locale.ROOT)
                    val existing = knownLists[key]
                    if (existing == uris) break
                    if (existing == null) {
                        savePlaylist(name, songs)
                        knownLists[key] = uris
                        break
                    }
                    val suffix = " ($version)"
                    name = playlist.name.take(60 - suffix.length) + suffix
                    version++
                }
            }
            for (uri in backup.favorites) tracks[uri]?.let { setFavorite(it.key, true) }
            for (listen in backup.history) {
                val song = tracks[listen.uri] ?: continue
                val serialized = SongJson.write(song).toString()
                db.insertWithOnConflict("listen", null, ContentValues().apply {
                    put("uri", song.key)
                    put("song", serialized)
                    put("played_at", listen.playedAt)
                    put("count", listen.count)
                }, SQLiteDatabase.CONFLICT_IGNORE)
                db.execSQL("UPDATE listen SET song = CASE WHEN played_at < ? THEN ? ELSE song END, " +
                    "played_at = max(played_at, ?), count = max(count, ?) WHERE uri = ?",
                    arrayOf(listen.playedAt, serialized, listen.playedAt, listen.count, song.key))
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun setFavorite(uri: String, favorite: Boolean) {
        if (favorite) {
            writableDatabase.insertWithOnConflict("favorite", null, ContentValues().apply { put("uri", uri) },
                SQLiteDatabase.CONFLICT_IGNORE)
        } else {
            writableDatabase.delete("favorite", "uri = ?", arrayOf(uri))
        }
    }

    fun savePlaylist(name: String, tracks: List<Song>) {
        require(name.isNotBlank() && name.length <= 60)
        writableDatabase.insertOrThrow("playlist", null, ContentValues().apply {
            put("name", name)
            put("tracks", writeEntries(tracks.map { QueueEntry(it) }))
        })
    }

    fun renamePlaylist(id: Long, name: String) {
        require(name.isNotBlank() && name.length <= 60)
        writableDatabase.update("playlist", ContentValues().apply { put("name", name) }, "id = ?", arrayOf(id.toString()))
    }

    fun editPlaylist(id: Long, entryId: String, offset: Int) {
        require(offset in -1..1)
        val db = writableDatabase
        db.beginTransaction()
        try {
            val args = arrayOf(id.toString())
            val tracks = db.query("playlist", arrayOf("tracks"), "id = ?", args, null, null, null).use {
                if (it.moveToFirst()) readEntries(it.getString(0)).toMutableList() else return
            }
            val index = tracks.indexOfFirst { it.id == entryId }
            if (index < 0 || index + offset !in tracks.indices) return
            val entry = tracks.removeAt(index)
            if (offset != 0) tracks.add(index + offset, entry)
            db.update("playlist", ContentValues().apply { put("tracks", writeEntries(tracks)) }, "id = ?", args)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    private fun readEntries(json: String): List<QueueEntry> {
        val values = JSONArray(json)
        return List(values.length()) {
            val value = values.getJSONObject(it)
            QueueEntry(SongJson.read(value), value.getString("id"))
        }
    }

    private fun writeEntries(entries: List<QueueEntry>): String =
        JSONArray(entries.map { SongJson.write(it.song).put("id", it.id) }).toString()

    fun removePlaylist(id: Long) {
        writableDatabase.delete("playlist", "id = ?", arrayOf(id.toString()))
    }

    fun record(song: Song, playedAt: Long) {
        val db = writableDatabase
        val serialized = SongJson.write(song).toString()
        db.beginTransaction()
        try {
            db.insertWithOnConflict("listen", null, ContentValues().apply {
                put("uri", song.key)
                put("song", serialized)
                put("played_at", playedAt)
                put("count", 0)
            }, SQLiteDatabase.CONFLICT_IGNORE)
            db.execSQL("UPDATE listen SET song = ?, played_at = ?, count = count + 1 WHERE uri = ?",
                arrayOf(serialized, playedAt, song.key))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }
}
