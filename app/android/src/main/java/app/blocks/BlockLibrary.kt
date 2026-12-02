package app.blocks

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.DataInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.util.zip.ZipFile

internal enum class BlockChoice(val key: String, val label: String) {
    Theme("theme", "Theme"),
    Home("home", "Home"),
    Player("player", "Now Playing"),
    MiniPlayer("mini-player", "Mini-player"),
    Library("library", "Library"),
    Queue("queue", "Queue"),
    Downloads("downloads", "Downloads"),
    Navigation("navigation", "Navigation"),
}

internal class BlockLibrary(
    private val directory: File,
    private val legacyChoice: (BlockChoice) -> String?,
) {
    data class Installed(
        val id: String,
        val version: String,
        val highestVersion: String,
        val block: BlockPackage?,
        val selected: Set<BlockChoice>,
        val previousVersion: String?,
        val lyricRanks: Map<String, Int>,
    )

    data class LyricsSource(val id: String, val endpoint: String)
    data class LyricsComponent(val bytes: ByteArray, val digest: String, val publisher: String)

    class Staged internal constructor(
        val block: BlockPackage,
        val previousVersion: String?,
        internal val file: File,
        internal val previousDigest: String?,
    )

    private data class Release(val archive: String, val version: String, val digest: String)
    private data class Record(
        val fingerprint: String,
        val active: Release,
        val previous: Release? = null,
        val highest: String = active.version,
    )
    private data class Catalog(
        val records: Map<String, Record>,
        val choices: Map<BlockChoice, String>,
        val lyrics: List<LyricsSource> = emptyList(),
    )

    fun list(): List<Installed> = synchronized(lock) {
        val original = readCatalog()
        var catalog = original
        val verified = original.records.mapValues { (id, record) ->
            val active = verified(id, record, record.active)
            val fallback = if (active == null) record.previous?.let { verified(id, record, it) } else null
            if (fallback != null && record.previous != null) {
                val restored = record.copy(active = record.previous, previous = null)
                catalog = catalog.replace(fallback, restored)
            }
            active ?: fallback
        }
        if (catalog != original) writeCatalog(catalog)
        removeOrphans(catalog, original)
        catalog.records.map { (id, record) ->
            val block = verified[id]
            val ranks = catalog.lyrics.mapIndexedNotNull { index, source ->
                if (source.id == id && source.endpoint in block?.offlineLyricEndpoints.orEmpty()) {
                    source.endpoint to (index + 1)
                } else null
            }.toMap()
            Installed(id, record.active.version, record.highest, block,
                block?.choices.orEmpty().filterTo(mutableSetOf()) { catalog.choices[it] == id },
                record.previous?.version, ranks)
        }.sortedBy { (it.block?.name ?: it.id).lowercase() }
    }

    fun stage(input: InputStream): Staged {
        ensureDirectory()
        val incoming = File.createTempFile("incoming-", ".tmp", directory)
        try {
            FileOutputStream(incoming).use { output ->
                val buffer = ByteArray(32 * 1024)
                var total = 0L
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    total += count
                    require(total <= BlockPackage.archiveLimit) { "Package exceeds 32 MiB." }
                    output.write(buffer, 0, count)
                }
            }
            val block = BlockPackage.verify(incoming)
            return synchronized(lock) {
                val active = checkCandidate(readCatalog(), block)?.active
                Staged(block, active?.version, incoming, active?.digest)
            }
        } catch (error: Exception) {
            incoming.delete()
            throw error
        }
    }

    fun install(staged: Staged) = synchronized(lock) {
        val catalog = readCatalog()
        val block = BlockPackage.verify(staged.file)
        require(block.digest == staged.block.digest) { "The reviewed package changed." }
        val previous = checkCandidate(catalog, block)
        require(previous?.active?.digest == staged.previousDigest) { "Review the package again before updating." }
        val release = Release("${UUID.randomUUID()}.release", block.version, block.digest)
        val archive = File(directory, release.archive)
        FileOutputStream(archive).use { output ->
            staged.file.inputStream().use { it.copyTo(output) }
            output.fd.sync()
        }
        val fallback = previous?.let { record ->
            if (verified(block.id, record, record.active) != null) record.active else record.previous
        }
        val updated = catalog.replace(block, Record(block.fingerprint, release, fallback))
        writeCatalog(updated)
        removeOrphans(updated, catalog)
    }

    fun restorePrevious(id: String) = synchronized(lock) {
        val catalog = readCatalog()
        val record = requireNotNull(catalog.records[id]) { "The add-on is no longer installed." }
        val release = requireNotNull(record.previous) { "No previous release is available." }
        val block = requireNotNull(verified(id, record, release)) { "The previous release couldn’t be verified." }
        val restored = catalog.replace(block, record.copy(active = release, previous = null))
        writeCatalog(restored)
        removeOrphans(restored, catalog)
    }

    fun discard(staged: Staged) {
        staged.file.delete()
    }

    fun select(choice: BlockChoice, id: String?) = synchronized(lock) {
        val catalog = readCatalog()
        val choices = if (id == null || catalog.choices[choice] == id) catalog.choices - choice else {
            val record = requireNotNull(catalog.records[id])
            require(choice in verified(id, record, record.active)?.choices.orEmpty())
            catalog.choices + (choice to id)
        }
        writeCatalog(catalog.copy(choices = choices))
    }

    fun lyricsOrder(): List<LyricsSource> = synchronized(lock) { readCatalog().lyrics }

    fun toggleLyrics(source: LyricsSource) = synchronized(lock) {
        val catalog = readCatalog()
        val sources = if (source in catalog.lyrics) catalog.lyrics - source else {
            val record = requireNotNull(catalog.records[source.id])
            val block = requireNotNull(verified(source.id, record, record.active))
            require(source.endpoint in block.offlineLyricEndpoints)
            require(catalog.lyrics.size < 8) { "Enable up to eight offline lyrics sources." }
            catalog.lyrics + source
        }
        writeCatalog(catalog.copy(lyrics = sources))
    }

    fun moveLyricsEarlier(source: LyricsSource) = synchronized(lock) {
        val catalog = readCatalog()
        val order = catalog.lyrics.toMutableList()
        val position = order.indexOf(source)
        if (position > 0) {
            order.removeAt(position)
            order.add(position - 1, source)
            writeCatalog(catalog.copy(lyrics = order))
        }
    }

    fun lyricsComponent(source: LyricsSource): LyricsComponent? = synchronized(lock) {
        val catalog = readCatalog()
        if (source !in catalog.lyrics) return null
        val record = catalog.records[source.id] ?: return null
        val block = verified(source.id, record, record.active) ?: return null
        val entry = block.codeEntry ?: return null
        if (source.endpoint !in block.offlineLyricEndpoints) return null
        runCatching {
            ZipFile(File(directory, record.active.archive)).use { archive ->
                val component = archive.getEntry(entry) ?: return null
                if (component.size !in 8..BlockPackage.offlineComponentLimit) return null
                val bytes = ByteArray(component.size.toInt())
                DataInputStream(archive.getInputStream(component)).use { stream ->
                    stream.readFully(bytes)
                    if (stream.read() != -1) return null
                }
                LyricsComponent(bytes, block.digest, block.name)
            }
        }.getOrNull()
    }

    fun lyricsStillEnabled(source: LyricsSource, digest: String): Boolean = synchronized(lock) {
        val catalog = readCatalog()
        source in catalog.lyrics && catalog.records[source.id]?.active?.digest == digest
    }

    fun restoreAppearance(modules: List<SavedModule>, order: List<LyricsSource>): Int = synchronized(lock) {
        val catalog = readCatalog()
        val supported = modules.mapNotNull { saved ->
            val record = catalog.records[saved.id] ?: return@mapNotNull null
            if (record.fingerprint != saved.fingerprint) return@mapNotNull null
            val block = verified(saved.id, record, record.active) ?: return@mapNotNull null
            saved.id to saved.choices.intersect(block.choices)
        }.toMap()
        val choices = supported.flatMap { (id, surfaces) -> surfaces.map { it to id } }.toMap()
        val requested = modules.flatMap { it.choices }.toSet()
        val acceptedOrder = order.filter { it.id in supported && it in catalog.lyrics }.distinct()
        val updated = catalog.copy(
            choices = catalog.choices.filterKeys(requested::contains) + choices,
            lyrics = acceptedOrder + catalog.lyrics.filterNot(acceptedOrder::contains),
        )
        if (updated != catalog) writeCatalog(updated)
        modules.count { it.id !in supported }
    }

    fun restoreDefault() = synchronized(lock) {
        writeCatalog(readCatalog().copy(choices = emptyMap()))
    }

    fun remove(id: String) = synchronized(lock) {
        val catalog = readCatalog()
        val updated = Catalog(catalog.records - id, catalog.choices.filterValues { it != id },
            catalog.lyrics.filterNot { it.id == id })
        writeCatalog(updated)
        removeOrphans(updated, catalog)
    }

    private fun checkCandidate(catalog: Catalog, block: BlockPackage): Record? {
        val current = catalog.records[block.id]
        if (current == null) {
            require(catalog.records.size < 32) { "Remove an installed add-on before installing another." }
        } else {
            require(current.fingerprint == block.fingerprint) { "The publisher key changed." }
            require(BlockPackage.isNewer(block.version, current.highest)) {
                "Install a version newer than ${current.highest}."
            }
        }
        return current
    }

    private fun verified(id: String, record: Record, release: Release): BlockPackage? = runCatching {
        require(release.archive == "$id.block" || releaseName.matches(release.archive))
        BlockPackage.verify(File(directory, release.archive)).takeIf {
            it.id == id && it.version == release.version && it.fingerprint == record.fingerprint && it.digest == release.digest
        }
    }.getOrNull()

    private fun Catalog.replace(block: BlockPackage, record: Record): Catalog {
        return Catalog(
            records + (block.id to record),
            choices.filter { (choice, selected) -> selected != block.id || choice in block.choices },
            lyrics.filter { it.id != block.id || it.endpoint in block.offlineLyricEndpoints },
        )
    }

    private fun readCatalog(): Catalog {
        ensureDirectory()
        val file = File(directory, "catalog.json")
        if (!file.exists()) {
            val blocks = directory.listFiles { entry -> entry.extension == "block" }.orEmpty().mapNotNull { legacy ->
                runCatching { BlockPackage.verify(legacy) }.getOrNull()?.takeIf { "${it.id}.block" == legacy.name }
            }.associateBy(BlockPackage::id)
            val records = blocks.mapValues { (id, block) ->
                Record(block.fingerprint, Release("$id.block", block.version, block.digest))
            }
            val choices = BlockChoice.entries.mapNotNull { choice ->
                val id = legacyChoice(choice)
                if (id != null && choice in blocks[id]?.choices.orEmpty()) choice to id else null
            }.toMap()
            return Catalog(records, choices).also(::writeCatalog)
        }

        val json = JSONObject(file.readText())
        require(json.getInt("version") == 1)
        val records = json.getJSONObject("records")
        val choices = json.getJSONObject("choices")
        val lyrics = json.optJSONArray("offlineLyrics") ?: JSONArray()
        fun JSONObject.release() = Release(getString("archive"), getString("version"), getString("digest"))
        return Catalog(
            records.keys().asSequence().associateWith { id ->
                val record = records.getJSONObject(id)
                Record(record.getString("fingerprint"), record.getJSONObject("active").release(),
                    record.optJSONObject("previous")?.release(), record.getString("highest"))
            },
            BlockChoice.entries.mapNotNull { choice ->
                if (choices.has(choice.key)) choice to choices.getString(choice.key) else null
            }.toMap(),
            List(lyrics.length()) { index ->
                val entry = lyrics.getJSONArray(index)
                LyricsSource(entry.getString(0), entry.getString(1))
            }.distinct().take(8),
        )
    }

    private fun writeCatalog(catalog: Catalog) {
        fun Release.json() = JSONObject().put("archive", archive).put("version", version).put("digest", digest)
        val records = JSONObject()
        for ((id, record) in catalog.records) {
            records.put(id, JSONObject().put("fingerprint", record.fingerprint).put("highest", record.highest)
                .put("active", record.active.json()).put("previous", record.previous?.json()))
        }
        val choices = JSONObject()
        for ((choice, id) in catalog.choices) choices.put(choice.key, id)
        val lyrics = JSONArray()
        for (source in catalog.lyrics) lyrics.put(JSONArray().put(source.id).put(source.endpoint))
        val update = File(directory, "catalog.tmp")
        FileOutputStream(update).use {
            it.write(JSONObject().put("version", 1).put("records", records).put("choices", choices)
                .put("offlineLyrics", lyrics).toString().toByteArray())
            it.fd.sync()
        }
        Files.move(update.toPath(), File(directory, "catalog.json").toPath(),
            StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    private fun removeOrphans(catalog: Catalog, previous: Catalog) {
        val retained = catalog.records.values.flatMap { listOfNotNull(it.active.archive, it.previous?.archive) }.toSet()
        directory.listFiles { file -> releaseName.matches(file.name) && file.name !in retained }.orEmpty()
            .forEach { it.delete() }
        for ((id, record) in previous.records) {
            val legacy = "$id.block"
            if (legacy !in retained && (record.active.archive == legacy || record.previous?.archive == legacy)
                && File(legacy).name == legacy
            ) File(directory, legacy).delete()
        }
    }

    private fun ensureDirectory() {
        check(directory.isDirectory || directory.mkdirs() || directory.isDirectory)
    }

    private companion object {
        val lock = Any()
        val releaseName = Regex("[a-f0-9-]{36}\\.release")
    }
}
