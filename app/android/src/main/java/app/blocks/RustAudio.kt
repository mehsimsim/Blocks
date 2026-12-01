package app.blocks

import android.content.ContentResolver
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioRouting
import android.media.AudioTrack
import android.net.Uri
import android.os.Looper
import android.os.Handler
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.decoder.CryptoConfig
import androidx.media3.decoder.DecoderException
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.decoder.SimpleDecoder
import androidx.media3.decoder.SimpleDecoderOutputBuffer
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DecoderAudioRenderer
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.extractor.FlacStreamMetadata
import java.nio.ByteBuffer

internal object NativeFlac {
    val available = try {
        System.loadLibrary("blocks_kernel")
        true
    } catch (_: UnsatisfiedLinkError) {
        false
    }

    private external fun inspect(fd: Int): Array<String?>?

    data class Source(
        val codec: String, val rate: Int?, val bits: Int?, val channels: Int?, val lyrics: String?,
        val trackGainDb: Float?, val albumGainDb: Float?,
        val cueBoundaries: List<Long>,
    )

    fun source(resolver: ContentResolver, uri: Uri): Source? {
        if (!available || uri.scheme != "content") return null
        return runCatching {
            resolver.openFileDescriptor(uri, "r")?.use { descriptor ->
                inspect(descriptor.fd)?.takeIf { it.size >= 5 }?.let {
                    Source(it[0].orEmpty(), it[1]?.toIntOrNull(), it[2]?.toIntOrNull(), it[3]?.toIntOrNull(), it[4],
                        it.getOrNull(5)?.toFloatOrNull(), it.getOrNull(6)?.toFloatOrNull(),
                        it.getOrNull(7)?.split(',')?.mapNotNull(String::toLongOrNull).orEmpty())
                }
            }
        }.getOrNull()
    }

    external fun verifyPackage(publicKey: ByteArray, records: ByteArray, signature: ByteArray): Boolean

    external fun open(configuration: ByteArray, appleLossless: Boolean): Long
    external fun decodeFrame(handle: Long, input: ByteBuffer, offset: Int, length: Int, output: ByteBuffer, reset: Boolean): Int
    external fun close(handle: Long)
}

@UnstableApi
internal class BlocksRenderers(
    context: Context,
    private val onRouteChanged: (AudioDeviceInfo?) -> Unit,
    private val onTrackCreated: (Int) -> Unit,
) : DefaultRenderersFactory(context) {
    private val main = Handler(Looper.getMainLooper())
    private var observedTrack: AudioTrack? = null
    private var observerReleased = false
    private val routeListener = AudioRouting.OnRoutingChangedListener { routing ->
        if (routing === observedTrack) onRouteChanged(routing.routedDevice)
    }

    init {
        setEnableAudioFloatOutput(true)
        setEnableAudioTrackPlaybackParams(true)
    }

    override fun buildAudioSink(
        context: Context,
        enableFloatOutput: Boolean,
        enableAudioTrackPlaybackParams: Boolean,
    ): AudioSink = DefaultAudioSink.Builder(context)
        .setEnableFloatOutput(enableFloatOutput)
        .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
        .setAudioTrackProvider { configuration, attributes, session ->
            DefaultAudioSink.AudioTrackProvider.DEFAULT.getAudioTrack(configuration, attributes, session).also { track ->
                main.post {
                    if (observerReleased) return@post
                    observedTrack?.removeOnRoutingChangedListener(routeListener)
                    observedTrack = track
                    track.addOnRoutingChangedListener(routeListener, main)
                    onTrackCreated(track.audioSessionId)
                    onRouteChanged(track.routedDevice)
                }
            }
        }.build()

    fun releaseObserver() {
        observerReleased = true
        observedTrack?.removeOnRoutingChangedListener(routeListener)
        observedTrack = null
    }

    override fun buildAudioRenderers(
        context: Context,
        extensionRendererMode: Int,
        mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean,
        audioSink: AudioSink,
        eventHandler: Handler,
        eventListener: AudioRendererEventListener,
        out: ArrayList<Renderer>,
    ) {
        if (NativeFlac.available) out.add(RustLosslessRenderer(eventHandler, eventListener, audioSink))
        super.buildAudioRenderers(context, extensionRendererMode, mediaCodecSelector, enableDecoderFallback,
            audioSink, eventHandler, eventListener, out)
    }
}

@UnstableApi
private class RustLosslessRenderer(handler: Handler, listener: AudioRendererEventListener, sink: AudioSink) :
    DecoderAudioRenderer<RustLosslessDecoder>(handler, listener, sink) {

    private data class Stream(
        val configuration: ByteArray,
        val maxFrames: Int,
        val channels: Int,
        val rate: Int,
        val bits: Int,
        val alac: Boolean,
    ) {
        val format get() = Util.getPcmFormat(
            if (bits <= 16) C.ENCODING_PCM_16BIT else C.ENCODING_PCM_32BIT, channels, rate,
        )
    }

    override fun getName() = "Blocks Rust lossless"

    override fun supportsFormatInternal(format: Format): Int {
        if (format.sampleMimeType != MimeTypes.AUDIO_FLAC && format.sampleMimeType != MimeTypes.AUDIO_ALAC) {
            return C.FORMAT_UNSUPPORTED_TYPE
        }
        if (format.cryptoType != C.CRYPTO_TYPE_NONE) return C.FORMAT_UNSUPPORTED_DRM
        val stream = stream(format) ?: return C.FORMAT_UNSUPPORTED_SUBTYPE
        return if (sinkSupportsFormat(stream.format)) C.FORMAT_HANDLED else C.FORMAT_UNSUPPORTED_SUBTYPE
    }

    override fun createDecoder(format: Format, cryptoConfig: CryptoConfig?): RustLosslessDecoder {
        val stream = stream(format) ?: throw DecoderException("Missing lossless stream information")
        val handle = NativeFlac.open(stream.configuration, stream.alac)
        if (handle == 0L) throw DecoderException("Invalid lossless stream information")
        val capacity = stream.maxFrames * stream.channels * if (stream.bits <= 16) 2 else 4
        return RustLosslessDecoder(handle, stream.format, capacity, if (stream.alac) "ALAC" else "FLAC")
    }

    override fun getOutputFormat(decoder: RustLosslessDecoder) = decoder.format

    private fun stream(format: Format): Stream? {
        val header = format.initializationData.firstOrNull() ?: return null
        return when (format.sampleMimeType) {
            MimeTypes.AUDIO_ALAC -> {
                // Media3's MP4 extractor passes the payload after the box header and version.
                if (header.size != 24 && header.size != 48) return null
                val buffer = ByteBuffer.wrap(header)
                val frames = buffer.getInt(0)
                val bits = header[5].toInt() and 0xff
                val channels = header[9].toInt() and 0xff
                val rate = buffer.getInt(20)
                if (frames !in 1..65_536 || header[4] != 0.toByte() || bits !in setOf(16, 20, 24, 32) ||
                    channels !in 1..8 || rate !in 1..768_000) return null
                Stream(header, frames, channels, rate, bits, alac = true)
            }
            MimeTypes.AUDIO_FLAC -> {
                if (header.size < 42 || header[0] != 0x66.toByte() || header[1] != 0x4c.toByte() ||
                    header[2] != 0x61.toByte() || header[3] != 0x43.toByte() ||
                    (header[4].toInt() and 0x7f) != 0 || header[5] != 0.toByte() ||
                    header[6] != 0.toByte() || header[7] != 34.toByte()) return null
                val info = header.copyOfRange(8, 42)
                val metadata = FlacStreamMetadata(info, 0)
                if (metadata.sampleRate !in 1..655350 || metadata.bitsPerSample !in 4..32 ||
                    metadata.maxBlockSizeSamples < 16) return null
                Stream(info, metadata.maxBlockSizeSamples, metadata.channels, metadata.sampleRate,
                    metadata.bitsPerSample, alac = false)
            }
            else -> null
        }
    }
}

@UnstableApi
@Suppress("UNCHECKED_CAST") // Media3 populates both preallocated arrays before reading their elements.
private class RustLosslessDecoder(
    private var handle: Long,
    val format: Format,
    private val capacity: Int,
    private val codec: String,
) :
    SimpleDecoder<DecoderInputBuffer, SimpleDecoderOutputBuffer, DecoderException>(
        arrayOfNulls<DecoderInputBuffer>(8) as Array<DecoderInputBuffer>,
        arrayOfNulls<SimpleDecoderOutputBuffer>(8) as Array<SimpleDecoderOutputBuffer>,
    ) {
    override fun getName() = "Symphonia $codec"
    override fun createInputBuffer() = DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_DIRECT)
    override fun createOutputBuffer() = SimpleDecoderOutputBuffer(::releaseOutputBuffer)
    override fun createUnexpectedDecodeException(error: Throwable) = DecoderException(error)

    override fun decode(input: DecoderInputBuffer, output: SimpleDecoderOutputBuffer, reset: Boolean): DecoderException? {
        val data = input.data ?: return DecoderException("Missing $codec frame")
        val pcm = output.init(input.timeUs, capacity)
        val written = NativeFlac.decodeFrame(handle, data, data.position(), data.remaining(), pcm, reset)
        if (written <= 0 || written > capacity) return DecoderException("Could not decode $codec frame")
        pcm.limit(written)
        return null
    }

    override fun release() {
        super.release()
        NativeFlac.close(handle)
        handle = 0
    }
}
