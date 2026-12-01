package app.blocks

import android.os.SystemClock
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.FilterInputStream
import java.io.IOException
import java.net.URI
import javax.net.ssl.HttpsURLConnection

private fun httpsLink(value: String): URI {
    val uri = runCatching { URI(value) }.getOrNull()
    require(uri != null && uri.scheme.equals("https", ignoreCase = true) && uri.host != null &&
        uri.rawUserInfo == null && uri.rawFragment == null && value.length <= 4096) {
        "Enter a direct HTTPS link to a signed add-on."
    }
    return uri
}

internal suspend fun BlockLibrary.stageFromLink(link: String): BlockLibrary.Staged {
    var uri = httpsLink(link.trim())
    val context = currentCoroutineContext()
    val deadline = SystemClock.elapsedRealtime() + 60_000L
    fun checkDownload() {
        context.ensureActive()
        if (SystemClock.elapsedRealtime() >= deadline) throw IOException("Add-on download timed out.")
    }
    repeat(5) {
        checkDownload()
        val connection = uri.toURL().openConnection() as HttpsURLConnection
        try {
            connection.connectTimeout = 12_000
            connection.readTimeout = 12_000
            connection.useCaches = false
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("Accept", "application/octet-stream, application/zip")
            connection.setRequestProperty("Accept-Encoding", "identity")
            val status = connection.responseCode
            if (status in setOf(301, 302, 303, 307, 308)) {
                val next = connection.getHeaderField("Location")
                    ?: throw IOException("Missing redirect location.")
                val resolved = runCatching { uri.resolve(next) }.getOrNull()
                    ?: throw IOException("Invalid add-on redirect.")
                uri = httpsLink(resolved.toString())
            } else {
                require(status == 200) { "The add-on host returned HTTP $status." }
                require(connection.contentLengthLong <= BlockPackage.archiveLimit) { "Package exceeds 32 MiB." }
                return object : FilterInputStream(connection.inputStream) {
                    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                        checkDownload()
                        return super.read(buffer, offset, length)
                    }
                }.use(::stage)
            }
        } finally {
            connection.disconnect()
        }
    }
    throw IllegalArgumentException("The add-on link redirected too many times.")
}
