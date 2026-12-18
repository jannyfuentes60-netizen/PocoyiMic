package djfaraon.pocoyimic

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import io.flutter.embedding.android.FlutterActivity
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.MethodChannel
import rikka.shizuku.Shizuku
import kotlin.concurrent.thread

class MainActivity : FlutterActivity() {

    companion object {
        private const val CHANNEL = "pocoyimic/engine"
        private const val PICK_AUDIO = 4242
    }

    private var channel: MethodChannel? = null
    private var pendingPick: MethodChannel.Result? = null

    private val engineListener: () -> Unit = {
        runOnUiThread { channel?.invokeMethod("stateChanged", stateMap()) }
    }

    private val shizukuPermissionListener =
        Shizuku.OnRequestPermissionResultListener { _, _ ->
            runOnUiThread { channel?.invokeMethod("stateChanged", stateMap()) }
        }

    private val shizukuBinderListener = Shizuku.OnBinderReceivedListener {
        runOnUiThread { channel?.invokeMethod("stateChanged", stateMap()) }
    }

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)
        channel = MethodChannel(flutterEngine.dartExecutor.binaryMessenger, CHANNEL)
        channel?.setMethodCallHandler { call, result ->
            when (call.method) {
                "state" -> result.success(stateMap())
                "requestShizukuPermission" -> {
                    Engine.requestShizukuPermission()
                    result.success(null)
                }
                "openShizuku" -> {
                    openShizuku()
                    result.success(null)
                }
                "installShizuku" -> {
                    startActivity(
                        Intent(
                            Intent.ACTION_VIEW,
                            Uri.parse("market://details?id=moe.shizuku.privileged.api")
                        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                    result.success(null)
                }
                "start" -> {
                    ensureMicPermission()
                    val pkg = call.argument<String>("package") ?: "com.roblox.client"
                    val name = call.argument<String>("name") ?: "Roblox"
                    val error = Engine.start(this, pkg, name)
                    result.success(error)
                    channel?.invokeMethod("stateChanged", stateMap())
                }
                "stop" -> {
                    Engine.stop()
                    result.success(null)
                }
                "setGains" -> {
                    val voice = call.argument<Double>("voice")?.toFloat() ?: 1f
                    val music = call.argument<Double>("music")?.toFloat() ?: 1f
                    Engine.setGains(voice, music)
                    result.success(null)
                }
                "setLoop" -> {
                    Engine.loop = call.argument<Boolean>("value") ?: false
                    result.success(null)
                }
                "setMonitor" -> {
                    Engine.monitor = call.argument<Boolean>("value") ?: false
                    result.success(null)
                }
                "listSounds" -> result.success(soundsList())
                "importSounds" -> {
                    pendingPick = result
                    val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = "audio/*"
                        putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                    }
                    startActivityForResult(intent, PICK_AUDIO)
                }
                "play" -> {
                    val id = call.argument<String>("id")
                    val sound = Library.list(this).firstOrNull { it.id == id }
                    if (sound != null) Engine.play(sound)
                    result.success(null)
                }
                "stopPlayback" -> {
                    Engine.stopPlayback()
                    result.success(null)
                }
                "deleteSound" -> {
                    val id = call.argument<String>("id")
                    Library.list(this).firstOrNull { it.id == id }?.let {
                        if (Engine.playing?.id == id) Engine.stopPlayback()
                        Library.delete(this, it)
                    }
                    result.success(soundsList())
                }
                "listApps" -> result.success(appsList())
                "bubble" -> {
                    val enable = call.argument<Boolean>("enable") ?: false
                    result.success(setBubble(enable))
                }
                "hasOverlayPermission" -> result.success(Settings.canDrawOverlays(this))
                else -> result.notImplemented()
            }
        }
        Engine.addListener(engineListener)
        Shizuku.addRequestPermissionResultListener(shizukuPermissionListener)
        Shizuku.addBinderReceivedListenerSticky(shizukuBinderListener)
    }

    override fun onDestroy() {
        Engine.removeListener(engineListener)
        Shizuku.removeRequestPermissionResultListener(shizukuPermissionListener)
        Shizuku.removeBinderReceivedListener(shizukuBinderListener)
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        channel?.invokeMethod("stateChanged", stateMap())
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != PICK_AUDIO) return
        val result = pendingPick
        pendingPick = null
        if (resultCode != Activity.RESULT_OK || data == null) {
            result?.success(soundsList())
            return
        }
        val uris = mutableListOf<Uri>()
        data.clipData?.let { clip ->
            for (i in 0 until clip.itemCount) uris.add(clip.getItemAt(i).uri)
        }
        if (uris.isEmpty()) data.data?.let { uris.add(it) }
        thread(name = "pocoyimic-import") {
            var lastError: String? = null
            for (uri in uris) {
                try {
                    Library.import(applicationContext, uri)
                } catch (e: Exception) {
                    lastError = e.message
                }
            }
            runOnUiThread {
                result?.success(
                    mapOf(
                        "sounds" to soundsList(),
                        "error" to lastError
                    )
                )
            }
        }
    }

    private fun stateMap(): Map<String, Any?> = mapOf(
        "shizuku" to Engine.shizukuState(this).name,
        "live" to Engine.live,
        "liveTarget" to Engine.liveTargetName,
        "playingId" to Engine.playing?.id,
        "playingName" to Engine.playing?.name,
        "progressMs" to Engine.playProgressMs,
        "loop" to Engine.loop,
        "monitor" to Engine.monitor,
        "voiceGain" to Engine.voiceGain.toDouble(),
        "musicGain" to Engine.musicGain.toDouble(),
        "bubble" to BubbleService.isRunning
    )

    private fun soundsList(): List<Map<String, Any?>> =
        Library.list(this).map {
            mapOf(
                "id" to it.id,
                "name" to it.name,
                "durationMs" to it.durationMs
            )
        }

    private fun appsList(): List<Map<String, Any?>> {
        val pm = packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return pm.queryIntentActivities(intent, 0)
            .map { it.activityInfo }
            .distinctBy { it.packageName }
            .map {
                mapOf(
                    "name" to it.loadLabel(pm).toString(),
                    "package" to it.packageName
                )
            }
            .sortedBy { (it["name"] as String).lowercase() }
    }

    private fun openShizuku() {
        val launch = packageManager.getLaunchIntentForPackage("moe.shizuku.privileged.api")
        if (launch != null) {
            startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    private fun ensureMicPermission() {
        val needed = mutableListOf<String>()
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(Manifest.permission.RECORD_AUDIO)
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (needed.isNotEmpty()) requestPermissions(needed.toTypedArray(), 777)
    }

    /** Returns null on success or an error message. */
    private fun setBubble(enable: Boolean): String? {
        if (!enable) {
            stopService(Intent(this, BubbleService::class.java))
            return null
        }
        if (!Settings.canDrawOverlays(this)) {
            startActivity(
                Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            return "Dale permiso de mostrar encima de otras apps y vuelve a picarle"
        }
        ensureMicPermission()
        val intent = Intent(this, BubbleService::class.java)
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(intent)
        else startService(intent)
        return null
    }
}
