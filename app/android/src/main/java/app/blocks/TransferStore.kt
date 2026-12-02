package app.blocks

import android.app.DownloadManager
import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.os.PersistableBundle
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File

internal const val maxDownloadBytes = 8L * 1024 * 1024 * 1024

internal data class Transfer(
    val id: Int, val revision: Int, val title: String, val url: String,
    val status: Int = DownloadManager.STATUS_PENDING,
    val reason: Int = 0,
    val etag: String = "",
    val effectiveUrl: String = "",
    val total: Long = -1,
    val attempts: Int = 0,
) {
    val queued get() = status == DownloadManager.STATUS_PENDING

    fun encode() = JSONObject().put("id", id).put("revision", revision).put("title", title).put("url", url)
        .put("status", status).put("reason", reason).put("etag", etag).put("effective", effectiveUrl)
        .put("total", total).put("attempts", attempts).toString()

    companion object {
        fun decode(value: String): Transfer {
            val json = JSONObject(value)
            return Transfer(json.getInt("id"), json.getInt("revision"), json.getString("title"), json.getString("url"),
                json.getInt("status"), json.optInt("reason"), json.optString("etag"), json.optString("effective"),
                json.optLong("total", -1), json.optInt("attempts"))
        }
    }
}

internal class TransferStore(private val context: Context) {
    private val prefs = context.getSharedPreferences("download-queue", Context.MODE_PRIVATE)
    private val scheduler = context.getSystemService(JobScheduler::class.java)
    private val directory = File(context.filesDir, "audio-downloads")

    private fun key(id: Int) = "transfer-$id"

    fun unmeteredOnly(): Boolean = prefs.getBoolean("unmetered-only", false)

    fun setUnmeteredOnly(value: Boolean) = synchronized(lock) {
        if (unmeteredOnly() == value) return
        val pending = records().filter { it.queued && !completeFile(it).isFile }
            .map { it.copy(revision = it.revision + 1) }
        val edit = prefs.edit().putBoolean("unmetered-only", value)
        for (item in pending) edit.putString(key(item.id), item.encode())
        check(edit.commit())
        for (item in pending) schedule(item)
    }

    private fun load(id: Int): Transfer? = prefs.getString(key(id), null)?.let(Transfer::decode)

    fun exists(id: Int): Boolean = synchronized(lock) { prefs.contains(key(id)) }

    fun lookup(id: Int, revision: Int): Transfer? = synchronized(lock) {
        load(id)?.takeIf { it.revision == revision && it.queued }
    }

    private fun save(item: Transfer) {
        check(prefs.edit().putString(key(item.id), item.encode()).commit()) { "Couldn’t save the download." }
    }

    fun add(title: String, url: String): Long = synchronized(lock) {
        val items = records()
        require(items.size < 1_000) { "Remove an existing download first." }
        require(items.count(Transfer::queued) < 32) { "The download queue already has 32 items." }
        val id = prefs.getInt("sequence", 0) + 1
        check(id > 0)
        val item = Transfer(id, 1, title, url)
        check(prefs.edit().putInt("sequence", id).putString(key(id), item.encode()).commit())
        schedule(item)
        -id.toLong()
    }

    private fun records() = prefs.all.asSequence().filter { it.key.startsWith("transfer-") }
        .mapNotNull { (_, value) -> runCatching { Transfer.decode(value as String) }.getOrNull() }.toList()

    fun downloads(): List<Download> = synchronized(lock) {
        records().sortedByDescending(Transfer::id).map { item ->
            val finished = completeFile(item)
            val recovered = item.queued && finished.isFile
            val status = when {
                recovered -> DownloadManager.STATUS_SUCCESSFUL
                item.status == DownloadManager.STATUS_SUCCESSFUL && !finished.isFile -> DownloadManager.STATUS_FAILED
                item.queued && item.id in running -> DownloadManager.STATUS_RUNNING
                else -> item.status
            }
            val missing = item.status == DownloadManager.STATUS_SUCCESSFUL && !finished.isFile
            val bytes = if (status == DownloadManager.STATUS_SUCCESSFUL) finished.length() else partialFile(item).length()
            Download(-item.id.toLong(), item.title, status, bytes,
                if (status == DownloadManager.STATUS_SUCCESSFUL) bytes else item.total,
                if (missing) DownloadManager.ERROR_FILE_ERROR else item.reason)
        }
    }

    fun recover() = synchronized(lock) {
        for (item in records()) {
            if (item.queued && item.id !in running && !completeFile(item).isFile && scheduler.getPendingJob(item.id) == null) {
                schedule(item)
            }
        }
    }

    fun begin(id: Int, revision: Int): Transfer? = synchronized(lock) {
        val item = lookup(id, revision) ?: return null
        if (running.size >= 2 || !running.add(id)) return null
        item
    }

    fun end(id: Int) = synchronized(lock) { running.remove(id) }

    fun revise(item: Transfer, change: (Transfer) -> Transfer): Boolean = synchronized(lock) {
        val current = lookup(item.id, item.revision) ?: return false
        save(change(current))
        true
    }

    fun pause(id: Int) = synchronized(lock) {
        val item = load(id) ?: return
        if (!item.queued || completeFile(item).isFile) return
        save(item.copy(status = DownloadManager.STATUS_PAUSED, revision = item.revision + 1))
        scheduler.cancel(id)
    }

    fun resume(id: Int) = synchronized(lock) {
        val item = load(id) ?: return
        if (item.queued || completeFile(item).isFile) return
        require(records().count(Transfer::queued) < 32) { "The download queue already has 32 items." }
        val next = item.copy(status = DownloadManager.STATUS_PENDING, reason = 0, attempts = 0, revision = item.revision + 1)
        save(next)
        schedule(next)
    }

    fun remove(id: Int): Unit = synchronized(lock) {
        val item = load(id) ?: return
        check(prefs.edit().remove(key(id)).commit())
        scheduler.cancel(id)
        partialFile(item).delete()
        completeFile(item).delete()
    }

    fun uri(id: Int): Uri? = synchronized(lock) {
        val item = load(id) ?: return null
        val file = completeFile(item).takeIf(File::isFile) ?: return null
        FileProvider.getUriForFile(context, "${context.packageName}.downloads", file)
    }

    fun partialFile(item: Transfer) = File(directory, "partial/${item.id}.part")
    fun completeFile(item: Transfer) = File(directory, "complete/${item.id}.${item.title.substringAfterLast('.')}")

    fun finish(item: Transfer) = synchronized(lock) {
        val current = lookup(item.id, item.revision) ?: return
        val file = completeFile(item)
        if (!file.isFile) {
            file.parentFile?.mkdirs()
            check(partialFile(item).renameTo(file)) { "Couldn’t finalize the audio file." }
        }
        save(current.copy(status = DownloadManager.STATUS_SUCCESSFUL, etag = "", effectiveUrl = "", total = file.length()))
    }

    private fun schedule(item: Transfer) {
        val job = JobInfo.Builder(item.id, ComponentName(context, AudioTransferService::class.java))
            .setExtras(PersistableBundle().apply { putInt("revision", item.revision) })
            .setRequiredNetworkType(if (unmeteredOnly()) JobInfo.NETWORK_TYPE_UNMETERED else JobInfo.NETWORK_TYPE_ANY)
            .setBackoffCriteria(15_000, JobInfo.BACKOFF_POLICY_EXPONENTIAL)
            .setPersisted(true)
            .build()
        if (scheduler.schedule(job) != JobScheduler.RESULT_SUCCESS) {
            save(item.copy(status = DownloadManager.STATUS_FAILED, reason = DownloadManager.ERROR_UNKNOWN))
        }
    }

    companion object {
        private val lock = Any()
        private val running = hashSetOf<Int>()
    }
}
