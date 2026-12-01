package app.blocks

import android.app.DownloadManager
import android.content.Context
import android.net.Uri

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
    val managed get() = id < 0
    val paused get() = managed && status == DownloadManager.STATUS_PAUSED
}

internal class Downloads(private val context: Context) {
    private val manager = context.getSystemService(DownloadManager::class.java)
    private val transfers = TransferStore(context)
    private val audioExtensions = setOf("flac", "mp3", "m4a", "aac", "wav", "ogg", "opus", "aiff", "aif")

    fun enqueue(link: String): Long {
        val url = requireNotNull(downloadUri(link.trim())) { "Enter a direct HTTPS audio link." }
        val uri = Uri.parse(url.toASCIIString()).normalizeScheme()
        val title = uri.lastPathSegment.orEmpty().replace(Regex("[\\\\/\\p{Cntrl}]"), "_").takeLast(140)
        val extension = title.substringAfterLast('.', "").lowercase()
        require(extension in audioExtensions) { "The link must point to a supported audio file, such as FLAC or MP3." }

        return transfers.add(title, url.toASCIIString())
    }

    fun list(): List<Download> = transfers.downloads() + legacy()

    private fun legacy(): List<Download> = manager.query(DownloadManager.Query()).use { cursor ->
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
        require(download.failed || download.paused)
        if (download.managed) {
            transfers.resume((-download.id).toInt())
            return
        }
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
        val source = requireNotNull(uri(id))
        val resolver = context.contentResolver
        requireNotNull(resolver.openInputStream(source)).use { input ->
            requireNotNull(resolver.openOutputStream(target, "wt")).use { output -> input.copyTo(output) }
        }
    }

    fun remove(download: Download) {
        if (download.managed) transfers.remove((-download.id).toInt()) else manager.remove(download.id)
    }

    fun pause(download: Download) {
        if (download.managed) transfers.pause((-download.id).toInt())
    }

    private fun uri(id: Long): Uri? =
        if (id < 0) transfers.uri((-id).toInt()) else manager.getUriForDownloadedFile(id)

    fun song(download: Download): Song? = uri(download.id)?.let { uri ->
        LocalMusic(context).readSong(uri, download.title)
    }
}
