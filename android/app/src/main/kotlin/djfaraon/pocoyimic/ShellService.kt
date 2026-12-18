package djfaraon.pocoyimic

import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Process
import android.util.Log
import com.indidevs.virtumic.core.AudioMission
import com.indidevs.virtumic.core.VMicEngine
import com.indidevs.virtumic.core.VMicHandle
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.concurrent.thread
import kotlin.math.max
import kotlin.math.min
import kotlin.system.exitProcess

/**
 * Runs as the shell user through Shizuku. The shell user holds
 * MODIFY_AUDIO_ROUTING, so it can register the loopback AudioPolicy that
 * replaces what the target app records as its microphone.
 */
class ShellService(private val context: Context) : IInjector.Stub() {

    companion object {
        private const val TAG = "PocoyiMicShell"
        const val SAMPLE_RATE = 48000
        private const val FRAME_SAMPLES = 480 // 10 ms
        private const val MAX_QUEUED_BYTES = SAMPLE_RATE * 2 * 3 // 3 s of music
    }

    @Volatile private var handle: VMicHandle? = null
    @Volatile private var track: AudioTrack? = null
    @Volatile private var record: AudioRecord? = null
    @Volatile private var running = false
    @Volatile private var statusText = "Detenido"
    @Volatile private var voiceGain = 1.0f
    @Volatile private var musicGain = 1.0f

    private val musicQueue = ConcurrentLinkedQueue<ByteArray>()
    @Volatile private var queuedBytes = 0
    private var currentChunk: ByteArray? = null
    private var currentOffset = 0

    @Synchronized
    override fun start(targetUid: Int): String {
        if (running) return statusText
        return try {
            val mission = AudioMission(
                format = AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build(),
                targetUids = setOf(targetUid),
                excludedUids = setOf(Process.myUid())
            )
            val micHandle = VMicEngine(context).deployMic(mission)
            val injectionTrack = micHandle.createManualTrack()
                ?: throw IllegalStateException("No se pudo crear la pista de inyección")
            injectionTrack.play()

            val minBuffer = AudioRecord.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            val micRecord = AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                max(minBuffer, SAMPLE_RATE) // ~0.5 s
            )
            if (micRecord.state != AudioRecord.STATE_INITIALIZED) {
                micRecord.release()
                injectionTrack.release()
                micHandle.close()
                throw IllegalStateException("No se pudo abrir tu micrófono real")
            }
            if (AcousticEchoCanceler.isAvailable()) {
                runCatching { AcousticEchoCanceler.create(micRecord.audioSessionId)?.enabled = true }
            }
            if (NoiseSuppressor.isAvailable()) {
                runCatching { NoiseSuppressor.create(micRecord.audioSessionId)?.enabled = true }
            }
            micRecord.startRecording()

            handle = micHandle
            track = injectionTrack
            record = micRecord
            running = true
            statusText = "En vivo"
            thread(name = "pocoyimic-mixer", isDaemon = true) { mixLoop(micRecord, injectionTrack) }
            Log.i(TAG, "Started for uid=$targetUid")
            statusText
        } catch (e: Exception) {
            Log.e(TAG, "start failed", e)
            stopInternal()
            statusText = "Error: ${e.message}"
            statusText
        }
    }

    private fun mixLoop(micRecord: AudioRecord, injectionTrack: AudioTrack) {
        val voice = ShortArray(FRAME_SAMPLES)
        val out = ByteArray(FRAME_SAMPLES * 2)
        while (running) {
            val read = micRecord.read(voice, 0, FRAME_SAMPLES)
            if (read <= 0) {
                if (!running) break
                Thread.sleep(5)
                continue
            }
            for (i in 0 until read) {
                val music = nextMusicSample()
                val mixed = voice[i] * voiceGain + music * musicGain
                val clamped = min(32767f, max(-32768f, mixed)).toInt()
                out[i * 2] = (clamped and 0xFF).toByte()
                out[i * 2 + 1] = ((clamped shr 8) and 0xFF).toByte()
            }
            var written = 0
            val total = read * 2
            while (written < total && running) {
                val result = injectionTrack.write(
                    out, written, total - written, AudioTrack.WRITE_NON_BLOCKING
                )
                if (result > 0) {
                    written += result
                } else {
                    // Target app has not opened its mic yet; drop this frame
                    // instead of blocking the voice path.
                    break
                }
            }
        }
        Log.i(TAG, "Mixer loop ended")
    }

    private fun nextMusicSample(): Int {
        var chunk = currentChunk
        while (chunk == null || currentOffset + 1 >= chunk.size) {
            chunk = musicQueue.poll() ?: run {
                currentChunk = null
                currentOffset = 0
                return 0
            }
            queuedBytes -= chunk.size
            currentChunk = chunk
            currentOffset = 0
        }
        val lo = chunk[currentOffset].toInt() and 0xFF
        val hi = chunk[currentOffset + 1].toInt()
        currentOffset += 2
        return (hi shl 8) or lo
    }

    override fun writeMusic(data: ByteArray?) {
        if (data == null || data.isEmpty() || !running) return
        if (queuedBytes > MAX_QUEUED_BYTES) return
        musicQueue.add(data)
        queuedBytes += data.size
    }

    override fun clearMusic() {
        musicQueue.clear()
        queuedBytes = 0
        currentChunk = null
        currentOffset = 0
    }

    override fun setGains(voiceGain: Float, musicGain: Float) {
        this.voiceGain = voiceGain
        this.musicGain = musicGain
    }

    @Synchronized
    override fun stop() {
        stopInternal()
        statusText = "Detenido"
    }

    private fun stopInternal() {
        running = false
        clearMusic()
        runCatching { record?.stop() }
        runCatching { record?.release() }
        record = null
        runCatching { track?.pause() }
        runCatching { track?.flush() }
        runCatching { track?.release() }
        track = null
        runCatching { handle?.close() }
        handle = null
    }

    override fun isLive(): Boolean = running

    override fun status(): String = statusText

    override fun destroy() {
        stop()
        exitProcess(0)
    }
}
