package djfaraon.pocoyimic

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.IBinder
import android.util.Log
import rikka.shizuku.Shizuku
import java.io.FileInputStream
import kotlin.concurrent.thread

/** App-side controller: Shizuku binding, live state and music playback. */
object Engine {

    private const val TAG = "PocoyiMicEngine"
    private const val PERMISSION_REQUEST = 1001

    enum class ShizukuState { NOT_INSTALLED, NOT_RUNNING, NEED_PERMISSION, READY }

    @Volatile var live = false
        private set
    @Volatile var liveTargetName: String? = null
        private set
    @Volatile var playing: Sound? = null
        private set
    @Volatile var playProgressMs = 0L
        private set
    @Volatile var loop = false
    @Volatile var monitor = false
    @Volatile var voiceGain = 1.0f
        private set
    @Volatile var musicGain = 1.0f
        private set

    private var injector: IInjector? = null
    private var bound = false
    private var appContext: Context? = null
    private var pendingStart: Pair<Int, String>? = null

    private val listeners = mutableSetOf<() -> Unit>()

    fun addListener(listener: () -> Unit) {
        synchronized(listeners) { listeners.add(listener) }
    }

    fun removeListener(listener: () -> Unit) {
        synchronized(listeners) { listeners.remove(listener) }
    }

    private fun notifyListeners() {
        val copy = synchronized(listeners) { listeners.toList() }
        copy.forEach { runCatching { it() } }
    }

    fun shizukuState(context: Context): ShizukuState {
        val installed = try {
            context.packageManager.getPackageInfo("moe.shizuku.privileged.api", 0)
            true
        } catch (e: PackageManager.NameNotFoundException) {
            false
        }
        if (!installed) return ShizukuState.NOT_INSTALLED
        if (!Shizuku.pingBinder()) return ShizukuState.NOT_RUNNING
        if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
            return ShizukuState.NEED_PERMISSION
        }
        return ShizukuState.READY
    }

    fun requestShizukuPermission() {
        if (Shizuku.pingBinder()) {
            Shizuku.requestPermission(PERMISSION_REQUEST)
        }
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            Log.i(TAG, "Injector connected")
            injector = IInjector.Stub.asInterface(service)
            bound = true
            injector?.setGains(voiceGain, musicGain)
            pendingStart?.let { (uid, targetName) ->
                pendingStart = null
                startNow(uid, targetName)
            }
            notifyListeners()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            Log.w(TAG, "Injector disconnected")
            injector = null
            bound = false
            live = false
            liveTargetName = null
            stopPlayback()
            notifyListeners()
        }
    }

    private fun ensureBound(context: Context) {
        appContext = context.applicationContext
        if (bound || injector != null) return
        val args = Shizuku.UserServiceArgs(
            ComponentName(context.packageName, ShellService::class.java.name)
        )
            .daemon(false)
            .processNameSuffix("injector")
            .debuggable(true)
            .version(1)
        Shizuku.bindUserService(args, connection)
    }

    /** Starts the virtual mic into [packageName]. Returns an error or null. */
    fun start(context: Context, packageName: String, targetName: String): String? {
        val uid = try {
            context.packageManager.getApplicationInfo(packageName, 0).uid
        } catch (e: PackageManager.NameNotFoundException) {
            return "No encontré $targetName en tu celular"
        }
        if (injector == null) {
            pendingStart = uid to targetName
            ensureBound(context)
            return null // will start on connect; UI shows "conectando"
        }
        return startNow(uid, targetName)
    }

    private fun startNow(uid: Int, targetName: String): String? {
        val service = injector ?: return "Shizuku todavía no conecta"
        return try {
            val result = service.start(uid)
            if (result == "En vivo") {
                live = true
                liveTargetName = targetName
                notifyListeners()
                null
            } else {
                result
            }
        } catch (e: Exception) {
            Log.e(TAG, "start failed", e)
            "Error al iniciar: ${e.message}"
        }
    }

    fun stop() {
        stopPlayback()
        runCatching { injector?.stop() }
        live = false
        liveTargetName = null
        notifyListeners()
    }

    fun setGains(voice: Float, music: Float) {
        voiceGain = voice
        musicGain = music
        runCatching { injector?.setGains(voice, music) }
    }

    // ---- Music playback into the virtual mic ----

    @Volatile private var playGeneration = 0

    fun play(sound: Sound) {
        stopPlayback()
        val generation = ++playGeneration
        playing = sound
        playProgressMs = 0
        notifyListeners()
        thread(name = "pocoyimic-player", isDaemon = true) {
            playLoop(sound, generation)
        }
    }

    fun stopPlayback() {
        playGeneration++
        if (playing != null) {
            playing = null
            playProgressMs = 0
            runCatching { injector?.clearMusic() }
            notifyListeners()
        }
    }

    private fun playLoop(sound: Sound, generation: Int) {
        val chunkBytes = 48000 * 2 / 50 // 20 ms
        var monitorTrack: AudioTrack? = null
        try {
            do {
                val input = FileInputStream(sound.pcmFile)
                val buffer = ByteArray(chunkBytes)
                var sentSamples = 0L
                val startNs = System.nanoTime()
                while (generation == playGeneration) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    val chunk = if (read == buffer.size) buffer.copyOf() else buffer.copyOf(read)
                    runCatching { injector?.writeMusic(chunk) }
                    if (monitor) {
                        if (monitorTrack == null) monitorTrack = createMonitorTrack()
                        monitorTrack?.write(chunk, 0, chunk.size, AudioTrack.WRITE_NON_BLOCKING)
                    }
                    sentSamples += read / 2
                    playProgressMs = sentSamples * 1000 / 48000
                    // Pace delivery to real time, ~150 ms ahead of the mixer.
                    val targetNs = startNs + sentSamples * 1_000_000_000L / 48000 - 150_000_000L
                    val sleepMs = (targetNs - System.nanoTime()) / 1_000_000
                    if (sleepMs > 1) Thread.sleep(sleepMs)
                }
                input.close()
            } while (loop && generation == playGeneration)
        } catch (e: Exception) {
            Log.e(TAG, "playback failed", e)
        } finally {
            runCatching { monitorTrack?.release() }
            if (generation == playGeneration) {
                playing = null
                playProgressMs = 0
                notifyListeners()
            }
        }
    }

    private fun createMonitorTrack(): AudioTrack? = try {
        AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(48000)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(48000)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
            .apply {
                setVolume(0.35f)
                play()
            }
    } catch (e: Exception) {
        null
    }
}
