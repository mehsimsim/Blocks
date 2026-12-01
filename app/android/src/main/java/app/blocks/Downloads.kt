package app.blocks

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.Environment
import java.net.URI
import java.util.UUID

internal data class Download(
    val id: Long,
    val title: String,
    val status: Int,
    val received: Long,
    val total: Long,
    val reason: Int,
) {
    val complete get() = status == DownloadManager.STATUS_SUCCESSFUL
    val failed get() = status == DownloadManager.STATUS_FAILED
}

internal class Downloads(private val context: Context) {
    private val manager = context.getSystemService(DownloadManager::class.java)
    private val audioExtensions = setOf("flac", "mp3", "m4a", "aac", "wav", "ogg", "opus", "aiff", "aif")

    fun enqueue(link: String): Long {
        val url = runCatching { URI(link.trim()) }.getOrNull()
        require(url != null && url.scheme.equals("https", true) && url.host != null &&
            url.userInfo == null && url.fragment == null) { "Enter a direct HTTPS audio link." }
        val uri = Uri.parse(url.toASCIIString()).normalizeScheme()
        val title = uri.lastPathSegment.orEmpty().replace(Regex("[\\\\/\\p{Cntrl}]"), "_").takeLast(140)
        val extension = title.substringAfterLast('.', "").lowercase()
        require(extension in audioExtensions) { "The link must point to a supported audio file, such as FLAC or MP3." }

        val fileName = "${UUID.randomUUID()}.$extension"
        val request = DownloadManager.Request(uri)
            .setTitle(title)
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setDestinationInExternalFilesDir(context, Environment.DIRECTORY_MUSIC, fileName)
        return manager.enqueue(request)
    }

    fun list(): List<Download> = manager.query(DownloadManager.Query()).use { cursor ->
        val id = cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_ID)
        val title = cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_TITLE)
        val status = cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)
        val received = cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)
        val total = cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)
        val reason = cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON)
        buildList {
            while (cursor.moveToNext()) {
                add(Download(cursor.getLong(id), cursor.getString(title).orEmpty(), cursor.getInt(status),
                    cursor.getLong(received), cursor.getLong(total), cursor.getInt(reason)))
            }
        }
    }

    fun retry(download: Download) {
        require(download.failed)
        val link = manager.query(DownloadManager.Query().setFilterById(download.id)).use { cursor ->
            require(cursor.moveToFirst() && cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)) ==
                DownloadManager.STATUS_FAILED)
            cursor.getString(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_URI))
        }
        enqueue(link)
        manager.remove(download.id)
    }

    fun export(id: Long, target: Uri) {
        require(target.scheme == "content")
        val source = requireNotNull(manager.getUriForDownloadedFile(id))
        val resolver = context.contentResolver
        requireNotNull(resolver.openInputStream(source)).use { input ->
            requireNotNull(resolver.openOutputStream(target, "wt")).use { output -> input.copyTo(output) }
        }
    }

    fun remove(download: Download) {
        manager.remove(download.id)
    }

    fun song(download: Download): Song? = manager.getUriForDownloadedFile(download.id)?.let { uri ->
        LocalMusic(context).readSong(uri, download.title)
    }
}
