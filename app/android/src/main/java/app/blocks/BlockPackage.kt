package app.blocks

import android.util.Base64
import android.util.JsonReader
import android.util.JsonToken
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.io.StringReader
import java.net.URI
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

internal class BlockPackage private constructor(
    val id: String,
    val name: String,
    val author: String,
    val version: String,
    val fingerprint: String,
    val digest: String,
    val parts: Set<String>,
    val endpoints: List<Endpoint>,
    val codeEntry: String?,
    val home: LookNode?,
    val player: LookNode?,
    val miniPlayer: MiniPlayerLook?,
    val theme: BlockTheme?,
) {
    val choices: Set<BlockChoice> = buildSet {
        if (theme != null) add(BlockChoice.Theme)
        if (home != null) add(BlockChoice.Home)
        if (player != null) add(BlockChoice.Player)
        if (miniPlayer != null) add(BlockChoice.MiniPlayer)
    }

    val offlineLyricEndpoints = if (codeEntry == null) emptySet()
        else endpoints.filter { it.offlineLyrics }.map { it.id }.toSet()

    data class Endpoint(
        val id: String,
        val label: String,
        val jobs: Set<String>,
        val origins: Set<String>,
        val signIn: Boolean,
        val downloads: Boolean,
        val javascript: Boolean,
    ) {
        internal val offlineLyrics: Boolean get() = "lyrics" in jobs && origins.isEmpty() && !signIn && !downloads && !javascript
    }

    companion object {
        const val archiveLimit = 32L * 1024 * 1024
        const val offlineComponentLimit = 2L * 1024 * 1024
        private const val entryLimit = 32L * 1024 * 1024
        private const val expandedLimit = 128L * 1024 * 1024
        private const val fileLimit = 512
        private val segment = Regex("[a-z0-9_.-]+")
        private val slug = Regex("[a-z0-9]+(?:-[a-z0-9]+)*")
        private val blockId = Regex("[a-z0-9]+(?:[.-][a-z0-9]+)+")
        private val version = Regex("(0|[1-9][0-9]{0,8})\\.(0|[1-9][0-9]{0,8})\\.(0|[1-9][0-9]{0,8})")
        private val jobs = setOf("catalog", "account", "library", "sound", "info", "lyrics", "tracker", "download", "sync", "ui-extras")

        fun isNewer(candidate: String, installed: String): Boolean {
            val next = candidate.split('.').map(String::toInt)
            val previous = installed.split('.').map(String::toInt)
            return next.zip(previous).firstOrNull { (a, b) -> a != b }?.let { (a, b) -> a > b } ?: false
        }

        fun verify(file: File): BlockPackage {
            require(file.length() in 22..archiveLimit)
            val expectedCount = inspectDirectory(file)
            return ZipFile(file).use { archive ->
                val entries = archive.entries().toList()
                require(entries.size == expectedCount)
                val unique = entries.associateBy(ZipEntry::getName)
                require(unique.size == entries.size)
                var expanded = 0L
                val content = HashMap<String, ByteArray>()
                val hashes = HashMap<String, ByteArray>()
                for (entry in entries) {
                    val path = entry.name
                    require(path.length <= 240 && path.split('/').all {
                        it.length in 1..80 && it != "." && it != ".." && segment.matches(it)
                    })
                    require(!entry.isDirectory && entry.size in 0..entryLimit)
                    val limit = when {
                        path == "signature" -> 64
                        path == "manifest.json" || path.endsWith(".json") -> 256 * 1024
                        else -> 0
                    }
                    require(limit == 0 || entry.size <= limit)
                    expanded += entry.size
                    require(expanded <= expandedLimit)
                    val digest = MessageDigest.getInstance("SHA-256")
                    val bytes = if (path == "signature" || path == "manifest.json") ByteArray(entry.size.toInt()) else null
                    archive.getInputStream(entry).use { input ->
                        val buffer = ByteArray(16 * 1024)
                        var offset = 0
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            require(offset + count <= entry.size)
                            digest.update(buffer, 0, count)
                            bytes?.let { buffer.copyInto(it, offset, 0, count) }
                            offset += count
                        }
                        require(offset.toLong() == entry.size)
                    }
                    if (bytes != null) content[path] = bytes
                    hashes[path] = digest.digest()
                }
                val manifest = strictObject(content.getValue("manifest.json"))
                val publicKey = Base64.decode(manifest.getString("signingKey"), Base64.NO_WRAP)
                val signature = content.getValue("signature")
                require(publicKey.size == 32 && signature.size == 64)
                val canonical = ByteArrayOutputStream()
                DataOutputStream(canonical).use { records ->
                    records.write("blocks-package-v1\u0000".toByteArray())
                    records.writeInt(entries.size - 1)
                    for (entry in entries.sortedBy(ZipEntry::getName)) {
                        if (entry.name == "signature") continue
                        val path = entry.name.toByteArray(Charsets.UTF_8)
                        records.writeShort(path.size)
                        records.write(path)
                        records.writeLong(entry.size)
                        records.write(hashes.getValue(entry.name))
                    }
                }
                val records = canonical.toByteArray()
                val valid = if (NativeFlac.available) {
                    NativeFlac.verifyPackage(publicKey, records, signature)
                } else {
                    verifyOnPlatform(publicKey, records, signature)
                }
                require(valid) { "Signature does not match this package." }
                readManifest(manifest, unique, archive, sha256(publicKey), sha256(records))
            }
        }

        private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }

        private fun verifyOnPlatform(publicKey: ByteArray, records: ByteArray, signature: ByteArray): Boolean {
            val prefix = byteArrayOf(0x30, 0x2a, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x70, 0x03, 0x21, 0x00)
            val key = KeyFactory.getInstance("Ed25519").generatePublic(X509EncodedKeySpec(prefix + publicKey))
            return Signature.getInstance("Ed25519").run {
                initVerify(key)
                update(records)
                verify(signature)
            }
        }

        private fun readManifest(
            manifest: JSONObject,
            entries: Map<String, ZipEntry>,
            archive: ZipFile,
            fingerprint: String,
            digest: String,
        ): BlockPackage {
            require(manifest.get("format") == 1 && manifest.getString("contract") == "0.1.0")
            fun reference(path: String, suffix: String? = null): ZipEntry {
                require(path != "manifest.json" && path != "signature" && (suffix == null || path.endsWith(suffix)))
                return entries.getValue(path)
            }
            fun json(path: String): JSONObject = archive.getInputStream(reference(path, ".json")).use {
                strictObject(it.readBytes())
            }

            val id = manifest.getString("id")
            val name = manifest.getString("name")
            val author = manifest.getString("author")
            val release = manifest.getString("version")
            require(id.length <= 120 && '.' in id && blockId.matches(id) && version.matches(release))
            require(name.isNotBlank() && name.length <= 100 && author.isNotBlank() && author.length <= 120)
            val parts = manifest.getJSONObject("parts")
            val kinds = parts.keys().asSequence().toSet()
            require(kinds.isNotEmpty() && setOf("look", "theme", "code", "audio").containsAll(kinds))
            // Only the currently implemented activation surfaces are installable.
            require("audio" !in kinds && !manifest.has("settings")) { "Audio presets and module settings require a later host." }
            if (manifest.has("assets")) manifest.getJSONArray("assets").strings().forEach { reference(it) }
            val look = parts.optJSONObject("look")?.getJSONObject("pages")
            require(!parts.has("look") || look != null)
            require(look == null || look.length() in 1..3 &&
                look.keys().asSequence().all { it in setOf("home", "player", "mini-player") }) {
                "This add-on includes an unsupported look surface."
            }
            val theme = parts.optJSONObject("theme")?.let { BlockTheme.read(json(it.getString("entry"))) }
            require(!parts.has("theme") || theme != null)
            val code = parts.optJSONObject("code")
            require(!parts.has("code") || code != null)
            val codeFile = code?.let { reference(it.getString("entry"), ".wasm") }
            val endpoints = if (code == null) emptyList() else {
                archive.getInputStream(requireNotNull(codeFile)).use { input ->
                    val header = ByteArray(8)
                    DataInputStream(input).readFully(header)
                    require(header.contentEquals(byteArrayOf(0, 97, 115, 109, 13, 0, 1, 0)))
                }
                val values = code.getJSONArray("endpoints")
                require(values.length() in 1..32)
                List(values.length()) { index ->
                    val endpoint = values.getJSONObject(index)
                    val key = endpoint.getString("id")
                    val label = endpoint.getString("label")
                    require(key.length <= 60 && slug.matches(key) && label.isNotBlank() && label.length <= 100)
                    val declared = endpoint.getJSONArray("jobs").strings().toSet()
                    require(declared.isNotEmpty() && jobs.containsAll(declared))
                    val permissions = endpoint.getJSONObject("permissions")
                    val origins = permissions.getJSONArray("networkOrigins").strings().toSet()
                    require(origins.size <= 32)
                    for (origin in origins) {
                        val uri = URI(origin)
                        require(uri.scheme == "https" && uri.userInfo == null && uri.host != null &&
                            uri.rawPath.isEmpty() && uri.rawQuery == null && uri.rawFragment == null &&
                            (uri.port == -1 || uri.port in 1..65535))
                    }
                    val signIn = permissions.getBoolean("signIn")
                    val downloads = permissions.getBoolean("downloads")
                    require(("account" !in declared || signIn) && ("download" !in declared || downloads))
                    Endpoint(key, label, declared, origins, signIn, downloads, permissions.getBoolean("javascript"))
                }.also { list -> require(list.distinctBy(Endpoint::id).size == list.size) }
            }
            fun page(name: String) = look?.takeIf { it.has(name) }?.let { json(it.get(name) as String) }

            return BlockPackage(
                id, name, author, release, fingerprint, digest, kinds, endpoints,
                codeFile?.takeIf { it.size in 8..offlineComponentLimit }?.name,
                page("home")?.let { LookNode.read(it, "home") },
                page("player")?.let { LookNode.read(it, "player") },
                page("mini-player")?.let(MiniPlayerLook::read),
                theme,
            )
        }

        private fun JSONArray.strings() = List(length()) { get(it) as String }

        private fun strictObject(bytes: ByteArray): JSONObject {
            val text = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
            JsonReader(StringReader(text)).use { reader ->
                fun value(depth: Int) {
                    require(depth <= 48)
                    when (reader.peek()) {
                        JsonToken.BEGIN_OBJECT -> {
                            val keys = HashSet<String>()
                            reader.beginObject()
                            while (reader.hasNext()) {
                                require(keys.add(reader.nextName())) { "Duplicate JSON key." }
                                value(depth + 1)
                            }
                            reader.endObject()
                        }
                        JsonToken.BEGIN_ARRAY -> {
                            reader.beginArray()
                            while (reader.hasNext()) value(depth + 1)
                            reader.endArray()
                        }
                        JsonToken.STRING, JsonToken.NUMBER -> reader.nextString()
                        JsonToken.BOOLEAN -> reader.nextBoolean()
                        JsonToken.NULL -> reader.nextNull()
                        else -> error("Invalid JSON.")
                    }
                }
                value(0)
                require(reader.peek() == JsonToken.END_DOCUMENT)
            }
            return JSONObject(text)
        }

        private fun inspectDirectory(file: File): Int = RandomAccessFile(file, "r").use { input ->
            fun u16(): Int = input.readUnsignedByte() or (input.readUnsignedByte() shl 8)
            fun u32(): Long = u16().toLong() or (u16().toLong() shl 16)
            // The v1 envelope uses a single ordinary ZIP volume and omits archive comments.
            val end = input.length() - 22
            input.seek(end)
            require(u32() == 0x06054b50L && u16() == 0 && u16() == 0)
            val diskCount = u16()
            val count = u16()
            val size = u32()
            val start = u32()
            require(u16() == 0 && diskCount == count && count in 2..fileLimit && start + size == end)
            input.seek(start)
            repeat(count) {
                require(input.filePointer + 46 <= end && u32() == 0x02014b50L)
                val platform = u16() ushr 8
                u16()
                val flags = u16()
                val method = u16()
                require(flags and 0x2041 == 0 && method in setOf(ZipEntry.STORED, ZipEntry.DEFLATED))
                input.skipBytes(16)
                val name = u16()
                val extra = u16()
                val comment = u16()
                require(u16() == 0)
                u16()
                val attributes = u32()
                val local = u32()
                val fileType = (attributes ushr 28).toInt()
                require(attributes and 0x10L == 0L && (platform != 3 && platform != 19 || fileType == 0 || fileType == 8))
                require(local < start && input.filePointer + name + extra + comment <= end)
                input.skipBytes(name + extra + comment)
            }
            require(input.filePointer == end)
            count
        }
    }
}
