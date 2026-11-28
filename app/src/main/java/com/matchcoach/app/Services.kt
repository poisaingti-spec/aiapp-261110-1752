package com.matchcoach.app

import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlin.concurrent.thread

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH_JOBS, "Analysis", NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel(CH_MONITOR, "Floating monitor", NotificationManager.IMPORTANCE_MIN))
        thread(name = "install-models") { try { Models.installBundled(this) } catch (_: Exception) { } }
    }

    companion object {
        const val CH_JOBS = "jobs"
        const val CH_MONITOR = "monitor"

        fun openAppIntent(ctx: Context): PendingIntent = PendingIntent.getActivity(
            ctx, 0, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
    }
}

/** Foreground service that only keeps the process alive while [Jobs] runs; shows progress. */
class AnalysisService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var lastPct = -1

    override fun onBind(intent: Intent?): IBinder? = null

    private fun build(info: JobInfo): Notification {
        val pct = (info.progress * 100).toInt()
        return Notification.Builder(this, App.CH_JOBS)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Analysing: ${info.title}")
            .setContentText("$pct % · ${"%.1f".format(info.procFps)} frames/s")
            .setProgress(100, pct, false)
            .setOngoing(true)
            .setContentIntent(App.openAppIntent(this))
            .build()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val n = build(Jobs.state.value)
        if (Build.VERSION.SDK_INT >= 29) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else startForeground(1, n)
        scope.launch {
            Jobs.state.collect { info ->
                if (!info.running) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                } else {
                    val pct = (info.progress * 100).toInt()
                    if (pct != lastPct) {
                        lastPct = pct
                        getSystemService(NotificationManager::class.java).notify(1, build(info))
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}

/**
 * Movable floating panel: battery, temperature, thermal state, refresh rate, memory and the
 * progress of any running post-match analysis. It never reads or shows game content.
 */
class MonitorService : Service() {
    private var wm: WindowManager? = null
    private var root: LinearLayout? = null
    private lateinit var body: TextView
    private lateinit var lp: WindowManager.LayoutParams
    private val handler = Handler(Looper.getMainLooper())
    private var minimized = false
    private val tick = object : Runnable {
        override fun run() {
            refresh()
            handler.postDelayed(this, 1000)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        val stopPi = PendingIntent.getService(
            this, 1, Intent(this, MonitorService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE
        )
        val n = Notification.Builder(this, App.CH_MONITOR)
            .setSmallIcon(android.R.drawable.ic_menu_info_details)
            .setContentTitle("Match Coach monitor running")
            .setContentIntent(App.openAppIntent(this))
            .addAction(Notification.Action.Builder(null, "Stop", stopPi).build())
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 34) startForeground(2, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(2, n)
        if (root == null) {
            if (!Settings.canDrawOverlays(this)) {
                stopSelf()
                return START_NOT_STICKY
            }
            addOverlay()
        }
        running = true
        return START_NOT_STICKY
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun button(text: String, onClick: () -> Unit) = TextView(this).apply {
        this.text = text
        setTextColor(Color.WHITE)
        textSize = 15f
        setPadding(dp(10), dp(2), dp(10), dp(2))
        setOnClickListener { onClick() }
    }

    private fun addOverlay() {
        val w = getSystemService(WINDOW_SERVICE) as WindowManager
        wm = w
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply { setColor(Color.argb(205, 14, 26, 43)); cornerRadius = dp(12).toFloat() }
            setPadding(dp(10), dp(6), dp(10), dp(8))
        }
        val header = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val title = TextView(this).apply {
            text = "⠿ Coach"
            setTextColor(Color.rgb(255, 179, 0))
            textSize = 13f
            setPadding(0, dp(4), dp(8), dp(4))
        }
        body = TextView(this).apply { setTextColor(Color.WHITE); textSize = 11f; typeface = android.graphics.Typeface.MONOSPACE }
        val stopJob = button("■") { Jobs.cancel() }
        val min = button("–") {
            minimized = !minimized
            body.visibility = if (minimized) View.GONE else View.VISIBLE
        }
        val close = button("✕") { stopSelf() }
        header.addView(title); header.addView(stopJob); header.addView(min); header.addView(close)
        panel.addView(header); panel.addView(body)

        lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.START; x = dp(12); y = dp(80) }

        var sx = 0; var sy = 0; var tx = 0f; var ty = 0f
        title.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> { sx = lp.x; sy = lp.y; tx = e.rawX; ty = e.rawY; true }
                MotionEvent.ACTION_MOVE -> {
                    lp.x = sx + (e.rawX - tx).toInt(); lp.y = sy + (e.rawY - ty).toInt()
                    root?.let { w.updateViewLayout(it, lp) }; true
                }
                else -> true
            }
        }
        w.addView(panel, lp)
        root = panel
        handler.post(tick)
    }

    private fun refresh() {
        val d = DeviceInfo.read(this)
        val j = Jobs.state.value
        val sb = StringBuilder()
        sb.append("Battery ${d.batteryPct}%${if (d.charging) " ⚡" else ""}  ${"%.1f".format(d.batteryTempC)}°C\n")
        sb.append("Thermal ${d.thermal}")
        d.headroom?.let { sb.append("  headroom ${"%.2f".format(it)}") }
        sb.append("\nDisplay ${"%.0f".format(d.refreshHz)} Hz  RAM free ${d.availMemMb} MB")
        if (j.running) {
            sb.append("\n— Analysis (${j.kind}) ${(j.progress * 100).toInt()}%")
            sb.append("\n${"%.1f".format(j.procFps)} fr/s  ${"%.0f".format(j.inferMs)} ms/frame")
            if (j.kind == "match") sb.append("\nplayers ${j.players}  conf ${(j.avgConf * 100).toInt()}%")
        } else if (j.message.isNotEmpty()) {
            sb.append("\n— Last job: ${j.message}")
        }
        body.text = sb.toString()
    }

    override fun onDestroy() {
        handler.removeCallbacks(tick)
        root?.let { try { wm?.removeView(it) } catch (_: Exception) { } }
        root = null
        running = false
        super.onDestroy()
    }

    companion object {
        const val ACTION_STOP = "com.matchcoach.app.STOP_MONITOR"
        @Volatile var running = false
    }
}
