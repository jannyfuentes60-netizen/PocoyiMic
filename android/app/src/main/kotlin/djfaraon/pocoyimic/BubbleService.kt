package djfaraon.pocoyimic

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.abs

/**
 * Floating bubble over the game: tap it to open the sound list,
 * tap a sound to play it into the mic, hold the bubble to stop all.
 */
class BubbleService : Service() {

    companion object {
        @Volatile var isRunning = false
            private set
        private const val CHANNEL_ID = "pocoyimic_live"
    }

    private lateinit var windowManager: WindowManager
    private var bubble: TextView? = null
    private var panel: View? = null
    private var bubbleParams: WindowManager.LayoutParams? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        startForeground(1, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        showBubble()
        isRunning = true
    }

    override fun onDestroy() {
        isRunning = false
        hidePanel()
        bubble?.let { runCatching { windowManager.removeView(it) } }
        bubble = null
        super.onDestroy()
    }

    private fun buildNotification(): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID, "PocoyiMic en vivo", NotificationManager.IMPORTANCE_LOW
            )
        )
        val openIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("PocoyiMic")
            .setContentText(
                if (Engine.live) "Micrófono virtual en ${Engine.liveTargetName}"
                else "Burbuja activa"
            )
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .build()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun glassBackground(radius: Float, alpha: Int = 200): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radius
            setColor(Color.argb(alpha, 18, 32, 40))
            setStroke(dp(1), Color.argb(120, 255, 255, 255))
        }

    private fun showBubble() {
        val view = TextView(this).apply {
            text = "🎤"
            textSize = 24f
            gravity = Gravity.CENTER
            background = glassBackground(dp(28).toFloat(), 215)
            setPadding(dp(14), dp(10), dp(14), dp(10))
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(16)
            y = dp(180)
        }
        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var downTime = 0L
        var moved = false
        view.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    startX = params.x
                    startY = params.y
                    downTime = System.currentTimeMillis()
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - downX).toInt()
                    val dy = (event.rawY - downY).toInt()
                    if (abs(dx) > dp(8) || abs(dy) > dp(8)) moved = true
                    if (moved) {
                        params.x = startX + dx
                        params.y = startY + dy
                        runCatching { windowManager.updateViewLayout(view, params) }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        val held = System.currentTimeMillis() - downTime
                        if (held > 550) {
                            Engine.stopPlayback()
                            hidePanel()
                        } else {
                            togglePanel()
                        }
                    }
                    true
                }
                else -> false
            }
        }
        bubble = view
        bubbleParams = params
        windowManager.addView(view, params)
    }

    private fun togglePanel() {
        if (panel != null) hidePanel() else showPanel()
    }

    private fun hidePanel() {
        panel?.let { runCatching { windowManager.removeView(it) } }
        panel = null
    }

    private fun showPanel() {
        val sounds = Library.list(this)
        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(10), dp(10), dp(10))
        }
        val header = TextView(this).apply {
            text = if (Engine.live) {
                "🎤 En vivo en ${Engine.liveTargetName}"
            } else {
                "⚠️ Primero inicia PocoyiMic en la app"
            }
            setTextColor(Color.WHITE)
            textSize = 15f
            setPadding(dp(8), dp(4), dp(8), dp(10))
        }
        list.addView(header)

        if (sounds.isEmpty()) {
            list.addView(TextView(this).apply {
                text = "No tienes sonidos. Impórtalos en PocoyiMic."
                setTextColor(Color.argb(200, 255, 255, 255))
                textSize = 14f
                setPadding(dp(8), dp(4), dp(8), dp(8))
            })
        }
        for (sound in sounds) {
            val playing = Engine.playing?.id == sound.id
            val row = TextView(this).apply {
                text = (if (playing) "⏹ " else "▶ ") + sound.name
                setTextColor(Color.WHITE)
                textSize = 16f
                background = glassBackground(dp(16).toFloat(), 90)
                setPadding(dp(14), dp(12), dp(14), dp(12))
                setOnClickListener {
                    if (Engine.playing?.id == sound.id) {
                        Engine.stopPlayback()
                    } else {
                        Engine.play(sound)
                    }
                    hidePanel()
                }
            }
            val rowParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) }
            list.addView(row, rowParams)
        }

        val scroll = ScrollView(this).apply {
            background = glassBackground(dp(26).toFloat(), 225)
            addView(list)
        }
        val bubbleY = bubbleParams?.y ?: dp(180)
        val params = WindowManager.LayoutParams(
            dp(300),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(12)
            y = bubbleY + dp(64)
        }
        // Cap panel height so it never covers the whole game.
        scroll.post {
            val maxHeight = (resources.displayMetrics.heightPixels * 0.55).toInt()
            if (scroll.height > maxHeight) {
                params.height = maxHeight
                runCatching { windowManager.updateViewLayout(scroll, params) }
            }
        }
        panel = scroll
        windowManager.addView(scroll, params)
    }
}
