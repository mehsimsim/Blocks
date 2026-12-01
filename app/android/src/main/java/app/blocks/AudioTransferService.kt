package app.blocks

import android.app.DownloadManager
import android.app.job.JobParameters
import android.app.job.JobService
import android.net.Network
import android.os.Build
import android.os.Handler
import android.os.Looper
import java.io.EOFException
import java.io.IOException
import java.io.RandomAccessFile
import java.net.URI
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.HttpsURLConnection

internal object NativeDownload {
    external fun plan(status: Int, range: ByteArray, length: Long, offset: Long, total: Long): LongArray?
}

internal fun downloadUri(value: String): URI? {
    if (value.length > 4096) return null
    val uri = runCatching { URI(value) }.getOrNull() ?: return null
    return uri.takeIf { it.scheme.equals("https", true) && it.host != null &&
        it.rawUserInfo == null && it.rawFragment == null }
}

private class DownloadFailure(val reason: Int, val transient: Boolean = false) : IOException()
private class TransferStopped : IOException()

class AudioTransferService : JobService() {
    private val executor = Executors.newFixedThreadPool(2)
    private val main = Handler(Looper.getMainLooper())
    private class ActiveJob(val revision: Int, val stopped: AtomicBoolean = AtomicBoolean(false))
    private val active = mutableMapOf<Int, ActiveJob>()
    private val store by lazy { TransferStore(this) }

    override fun onStartJob(params: JobParameters): Boolean {
        val network = if (Build.VERSION.SDK_INT >= 28) params.network else null
        val job = ActiveJob(params.extras.getInt("revision"))
        active.put(params.jobId, job)?.stopped?.set(true)
        executor.execute {
            val retry = runCatching { runTransfer(params.jobId, job.revision, network, job.stopped) }.getOrDefault(true)
            main.post {
                if (active.remove(params.jobId, job)) jobFinished(params, retry)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        val revision = params.extras.getInt("revision")
        val job = active[params.jobId]
        if (job?.revision == revision) active.remove(params.jobId)?.stopped?.set(true)
        return store.lookup(params.jobId, revision) != null
    }

    override fun onDestroy() {
        active.values.forEach { it.stopped.set(true) }
        active.clear()
        executor.shutdownNow()
        super.onDestroy()
    }

    private fun runTransfer(id: Int, revision: Int, network: Network?, stopped: AtomicBoolean): Boolean {
        if (stopped.get()) return false
        val item = store.begin(id, revision) ?: return store.lookup(id, revision) != null
        try {
            if (store.completeFile(item).isFile) {
                store.finish(item)
                return false
            }
            if (!NativeFlac.available) throw DownloadFailure(DownloadManager.ERROR_UNKNOWN)
            return fetch(item, network, stopped)
        } catch (_: TransferStopped) {
            return false
        } catch (failure: Exception) {
            val classified = failure as? DownloadFailure
            val retry = (classified?.transient ?: (failure is IOException)) && item.attempts < 4
            val reason = classified?.reason ?: DownloadManager.ERROR_UNKNOWN
            return !stopped.get() && store.revise(item) {
                if (retry) it.copy(attempts = it.attempts + 1)
                else it.copy(status = DownloadManager.STATUS_FAILED, reason = reason)
            } && retry
        } finally {
            if (!store.exists(id)) store.partialFile(item).delete()
            store.end(id)
        }
    }

    private fun fetch(item: Transfer, network: Network?, stopped: AtomicBoolean): Boolean {
        val partial = store.partialFile(item)
        val first = downloadUri(item.url) ?: throw DownloadFailure(DownloadManager.ERROR_UNKNOWN)
        var current = first
        fun checkStopped() {
            if (stopped.get() || Thread.currentThread().isInterrupted) {
                throw TransferStopped()
            }
        }
        repeat(5) {
            checkStopped()
            if (store.lookup(item.id, item.revision) == null) throw TransferStopped()
            val effective = current.toASCIIString()
            val previous = partial.length()
            val offset = if (item.etag.isNotEmpty() && effective == item.effectiveUrl) previous else 0
            val target = current.toURL()
            val connection = (network?.openConnection(target) ?: target.openConnection()) as HttpsURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.useCaches = false
                connection.connectTimeout = 12_000
                connection.readTimeout = 12_000
                connection.setRequestProperty("Accept-Encoding", "identity")
                if (offset > 0) {
                    connection.setRequestProperty("Range", "bytes=$offset-")
                    connection.setRequestProperty("If-Range", item.etag)
                }
                val status = connection.responseCode
                if (status in setOf(301, 302, 303, 307, 308)) {
                    val location = connection.getHeaderField("Location").orEmpty()
                    val redirect = runCatching { current.resolve(location).toASCIIString() }.getOrNull()
                    current = redirect?.takeIf { location.isNotEmpty() }?.let(::downloadUri)
                        ?: throw DownloadFailure(DownloadManager.ERROR_UNHANDLED_HTTP_CODE)
                    return@repeat
                }
                if (status == 416 && offset > 0) {
                    discardPartial(item, partial)
                    throw DownloadFailure(DownloadManager.ERROR_CANNOT_RESUME, transient = true)
                }
                if (status != 200 && status != 206) {
                    throw DownloadFailure(status, status == 408 || status == 429 || status in 500..599)
                }
                val mime = connection.contentType.orEmpty().substringBefore(';').trim().lowercase()
                if (mime.startsWith("text/") || mime in setOf("application/json", "application/xml", "application/xhtml+xml")) {
                    throw DownloadFailure(DownloadManager.ERROR_FILE_ERROR)
                }
                val etag = connection.getHeaderField("ETag").orEmpty().takeIf(::strongEtag).orEmpty()
                val encoding = connection.getHeaderField("Content-Encoding").orEmpty()
                val range = connection.getHeaderField("Content-Range").orEmpty()
                val contentLength = connection.contentLengthLong
                val plan = if ((encoding.isEmpty() || encoding.equals("identity", true)) && range.length <= 128 &&
                    (status != 206 || etag.isNotEmpty() && etag == item.etag)) {
                    NativeDownload.plan(status, range.toByteArray(Charsets.US_ASCII), contentLength, offset, item.total)
                } else null
                if (plan == null || plan.size != 3) {
                    discardPartial(item, partial)
                    throw DownloadFailure(DownloadManager.ERROR_CANNOT_RESUME)
                }
                val (start, body, total) = plan
                checkStopped()
                partial.parentFile?.mkdirs()
                val finished = RandomAccessFile(partial, "rw").use { output ->
                    if (!store.revise(item) {
                            if (start == 0L) output.setLength(0)
                            if (output.length() != start) throw DownloadFailure(DownloadManager.ERROR_CANNOT_RESUME)
                            it.copy(etag = etag, effectiveUrl = effective, total = total)
                        }) {
                        throw TransferStopped()
                    }
                    output.seek(start)
                    val buffer = ByteArray(64 * 1024)
                    var bytes = 0L
                    connection.inputStream.use { input ->
                        while (true) {
                            checkStopped()
                            val count = input.read(buffer)
                            if (count < 0) break
                            checkStopped()
                            bytes += count
                            if (start + bytes > maxDownloadBytes || (body >= 0 && bytes > body)) {
                                output.setLength(start)
                                throw DownloadFailure(DownloadManager.ERROR_CANNOT_RESUME)
                            }
                            output.write(buffer, 0, count)
                        }
                    }
                    if (body >= 0 && bytes != body) throw EOFException()
                    if (start + bytes == 0L) throw DownloadFailure(DownloadManager.ERROR_FILE_ERROR)
                    output.fd.sync()
                    total < 0 || start + bytes == total
                }
                checkStopped()
                if (finished) store.finish(item) else store.revise(item) { it.copy(attempts = 0) }
                return !finished
            } finally {
                connection.disconnect()
            }
        }
        throw DownloadFailure(DownloadManager.ERROR_TOO_MANY_REDIRECTS)
    }

    private fun discardPartial(item: Transfer, partial: java.io.File) {
        if (store.revise(item) { it.copy(etag = "", effectiveUrl = "", total = -1) }) partial.delete()
    }
}

private fun strongEtag(value: String): Boolean =
    value.length in 2..512 && value.first() == '"' && value.last() == '"' &&
        value.substring(1, value.lastIndex).all { it != '"' && !it.isISOControl() && it != ' ' }
