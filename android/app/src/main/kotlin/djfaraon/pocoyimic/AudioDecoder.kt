package djfaraon.pocoyimic

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import kotlin.math.min
import kotlin.math.roundToInt

/** Decodes any audio file Android can play into raw 48 kHz mono PCM16. */
object AudioDecoder {

    const val TARGET_RATE = 48000

    /** Returns duration in milliseconds. Throws on unsupported files. */
    fun decodeToPcm(context: Context, uri: Uri, outFile: File): Long {
        val extractor = MediaExtractor()
        context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
            extractor.setDataSource(pfd.fileDescriptor)
        } ?: throw IllegalStateException("No se pudo abrir el archivo")

        var trackIndex = -1
        var format: MediaFormat? = null
        for (i in 0 until extractor.trackCount) {
            val f = extractor.getTrackFormat(i)
            val mime = f.getString(MediaFormat.KEY_MIME) ?: continue
            if (mime.startsWith("audio/")) {
                trackIndex = i
                format = f
                break
            }
        }
        val trackFormat = format ?: throw IllegalStateException("El archivo no trae audio")
        extractor.selectTrack(trackIndex)
        val mime = trackFormat.getString(MediaFormat.KEY_MIME)!!
        val sampleRate = trackFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        val channels = trackFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        val durationUs = if (trackFormat.containsKey(MediaFormat.KEY_DURATION)) {
            trackFormat.getLong(MediaFormat.KEY_DURATION)
        } else 0L

        val out = BufferedOutputStream(FileOutputStream(outFile), 64 * 1024)
        val resampler = Resampler(sampleRate, TARGET_RATE)
        var totalOutSamples = 0L

        fun emit(mono: ShortArray, count: Int) {
            val resampled = resampler.process(mono, count)
            val bytes = ByteArray(resampled.size * 2)
            for (i in resampled.indices) {
                val v = resampled[i].toInt()
                bytes[i * 2] = (v and 0xFF).toByte()
                bytes[i * 2 + 1] = ((v shr 8) and 0xFF).toByte()
            }
            out.write(bytes)
            totalOutSamples += resampled.size
        }

        try {
            if (mime == "audio/raw") {
                // Uncompressed PCM (WAV). Assume PCM16 unless told otherwise.
                val encoding = if (trackFormat.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                    trackFormat.getInteger(MediaFormat.KEY_PCM_ENCODING)
                } else 2 // ENCODING_PCM_16BIT
                if (encoding != 2) throw IllegalStateException("WAV no soportado (encoding $encoding)")
                val buffer = java.nio.ByteBuffer.allocate(64 * 1024)
                while (true) {
                    buffer.clear()
                    val size = extractor.readSampleData(buffer, 0)
                    if (size < 0) break
                    buffer.position(0)
                    buffer.limit(size)
                    val frames = size / (2 * channels)
                    val mono = ShortArray(frames)
                    for (f in 0 until frames) {
                        var sum = 0
                        for (c in 0 until channels) {
                            sum += buffer.short.toInt()
                        }
                        mono[f] = (sum / channels).toShort()
                    }
                    emit(mono, frames)
                    extractor.advance()
                }
            } else {
                val codec = MediaCodec.createDecoderByType(mime)
                codec.configure(trackFormat, null, null, 0)
                codec.start()
                val info = MediaCodec.BufferInfo()
                var inputDone = false
                var outputDone = false
                var outChannels = channels
                while (!outputDone) {
                    if (!inputDone) {
                        val inIndex = codec.dequeueInputBuffer(10_000)
                        if (inIndex >= 0) {
                            val inBuffer = codec.getInputBuffer(inIndex)!!
                            val size = extractor.readSampleData(inBuffer, 0)
                            if (size < 0) {
                                codec.queueInputBuffer(
                                    inIndex, 0, 0, 0,
                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM
                                )
                                inputDone = true
                            } else {
                                codec.queueInputBuffer(
                                    inIndex, 0, size, extractor.sampleTime, 0
                                )
                                extractor.advance()
                            }
                        }
                    }
                    val outIndex = codec.dequeueOutputBuffer(info, 10_000)
                    when {
                        outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val of = codec.outputFormat
                            if (of.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                                outChannels = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                            }
                        }
                        outIndex >= 0 -> {
                            val outBuffer = codec.getOutputBuffer(outIndex)!!
                            outBuffer.position(info.offset)
                            outBuffer.limit(info.offset + info.size)
                            val frames = info.size / (2 * outChannels)
                            val mono = ShortArray(frames)
                            for (f in 0 until frames) {
                                var sum = 0
                                for (c in 0 until outChannels) {
                                    sum += outBuffer.short.toInt()
                                }
                                mono[f] = (sum / outChannels).toShort()
                            }
                            if (frames > 0) emit(mono, frames)
                            codec.releaseOutputBuffer(outIndex, false)
                            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                                outputDone = true
                            }
                        }
                    }
                }
                codec.stop()
                codec.release()
            }
            val tail = resampler.flush()
            if (tail.isNotEmpty()) {
                val bytes = ByteArray(tail.size * 2)
                for (i in tail.indices) {
                    val v = tail[i].toInt()
                    bytes[i * 2] = (v and 0xFF).toByte()
                    bytes[i * 2 + 1] = ((v shr 8) and 0xFF).toByte()
                }
                out.write(bytes)
                totalOutSamples += tail.size
            }
        } finally {
            out.close()
            extractor.release()
        }

        if (totalOutSamples == 0L) throw IllegalStateException("No salió audio del archivo")
        val fromSamples = totalOutSamples * 1000 / TARGET_RATE
        return if (durationUs > 0) durationUs / 1000 else fromSamples
    }

    /** Streaming linear-interpolation resampler, mono. */
    private class Resampler(private val inRate: Int, private val outRate: Int) {
        private var carry: Short = 0
        private var hasCarry = false
        private var pos = 0.0 // position inside [carry] + input, in input samples

        fun process(input: ShortArray, count: Int): ShortArray {
            if (inRate == outRate) return input.copyOf(count)
            val step = inRate.toDouble() / outRate
            val total = count + if (hasCarry) 1 else 0
            val outCount = ((total - 1 - pos) / step).toInt().coerceAtLeast(0)
            val out = ShortArray(outCount)
            fun sampleAt(index: Int): Int = when {
                hasCarry && index == 0 -> carry.toInt()
                hasCarry -> input[index - 1].toInt()
                else -> input[index].toInt()
            }
            var p = pos
            for (i in 0 until outCount) {
                val idx = p.toInt()
                val frac = p - idx
                val a = sampleAt(idx)
                val b = sampleAt(min(idx + 1, total - 1))
                out[i] = (a + (b - a) * frac).roundToInt()
                    .coerceIn(-32768, 32767).toShort()
                p += step
            }
            // Keep the last input sample as carry for the next chunk.
            val consumed = p.toInt()
            pos = p - consumed
            if (count > 0) {
                carry = input[count - 1]
                hasCarry = true
                // consumed counts from the virtual [carry]+input array; the
                // next chunk's virtual array starts with the new carry, which
                // is (total-1) positions later, so shift pos back accordingly.
                pos -= (total - 1 - consumed)
                if (pos < 0) pos = 0.0
            }
            return out
        }

        fun flush(): ShortArray = ShortArray(0)
    }
}
