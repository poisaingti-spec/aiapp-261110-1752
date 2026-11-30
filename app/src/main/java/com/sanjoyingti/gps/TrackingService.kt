package com.sanjoyingti.gps

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.Looper
import androidx.compose.runtime.mutableStateOf
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat

/**
 * Runs in the background (screen off too): records your track and alerts you
 * when you reach / leave saved places. Uses only the GPS chip — no internet.
 */
class TrackingService : Service() {

    companion object {
        const val CH = "tracking"
        const val CH_ALERT = "geofence"
        val recording = mutableStateOf(false)
        val geofencing = mutableStateOf(false)
        /** Live points of the track being recorded. */
        val live = mutableStateOf<List<TrackPt>>(emptyList())
        var trackId = 0L
        var trackName = ""

        fun update(ctx: Context) {
            val i = Intent(ctx, TrackingService::class.java)
            if (recording.value || geofencing.value) ContextCompat.startForegroundService(ctx, i)
            else ctx.stopService(i)
        }

        fun startRecording(ctx: Context, name: String) {
            trackId = Store.newId(); trackName = name
            live.value = emptyList()
            recording.value = true
            update(ctx)
        }

        fun stopRecording(ctx: Context): Track? {
            recording.value = false
            val pts = live.value
            val t = if (pts.size >= 2) Track(trackId, trackName, pts).also { Store.saveTrack(it) } else null
            live.value = emptyList()
            update(ctx)
            return t
        }
    }

    private var lm: LocationManager? = null
    private val inside = HashMap<Long, Boolean>()
    private var lastSave = 0L

    private val listener = object : LocationListener {
        override fun onLocationChanged(loc: Location) = onLoc(loc)
        @Deprecated("old api")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
        override fun onProviderEnabled(provider: String) {}
        override fun onProviderDisabled(provider: String) {}
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        Store.init(this)
        channels()
    }

    @SuppressLint("MissingPermission")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!recording.value && !geofencing.value) { stopSelf(); return START_NOT_STICKY }
        val n = notification()
        try {
            ServiceCompat.startForeground(this, 7, n,
                if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else 0)
        } catch (_: Exception) { stopSelf(); return START_NOT_STICKY }
        if (lm == null) {
            val l = getSystemService(Context.LOCATION_SERVICE) as LocationManager
            lm = l
            try { l.requestLocationUpdates(LocationManager.GPS_PROVIDER, 2000L, 2f, listener, Looper.getMainLooper()) } catch (_: Exception) {}
        }
        return START_STICKY
    }

    override fun onDestroy() {
        try { lm?.removeUpdates(listener) } catch (_: Exception) {}
        lm = null
        if (recording.value) {
            val pts = live.value
            if (pts.size >= 2) Store.saveTrack(Track(trackId, trackName, pts))
        }
        super.onDestroy()
    }

    private fun onLoc(loc: Location) {
        if (recording.value && (!loc.hasAccuracy() || loc.accuracy < 40f)) {
            val p = TrackPt(loc.latitude, loc.longitude, if (loc.hasAltitude()) loc.altitude else null, System.currentTimeMillis())
            val cur = live.value
            if (cur.isEmpty() || Geo.dist(cur.last().pt, p.pt) >= 3) {
                live.value = cur + p
                if (System.currentTimeMillis() - lastSave > 30000 && live.value.size >= 2) {
                    lastSave = System.currentTimeMillis()
                    try { Store.saveTrack(Track(trackId, trackName, live.value)) } catch (_: Exception) {}
                }
                (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).notify(7, notification())
            }
        }
        if (geofencing.value) {
            val me = Pt(loc.latitude, loc.longitude)
            val r = Store.geofenceRadius.value
            for (pl in Store.places.filter { it.alert }) {
                val inNow = Geo.dist(me, pl.pt) <= r
                val was = inside[pl.id]
                if (was != null && was != inNow) alert(pl, inNow)
                inside[pl.id] = inNow
            }
        }
    }

    private fun channels() {
        if (Build.VERSION.SDK_INT >= 26) {
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CH, "Tracking", NotificationManager.IMPORTANCE_LOW))
            nm.createNotificationChannel(NotificationChannel(CH_ALERT, "Place alerts", NotificationManager.IMPORTANCE_HIGH))
        }
    }

    private fun openApp(): PendingIntent = PendingIntent.getActivity(this, 0,
        Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0))

    private fun notification(): Notification {
        val parts = ArrayList<String>()
        if (recording.value) {
            val pts = live.value
            parts += "Recording track · " + Geo.formatDist(Geo.pathLength(pts.map { it.pt })) + " · ${pts.size} points"
        }
        if (geofencing.value) parts += "Place alerts on (${Store.places.count { it.alert }} places)"
        return NotificationCompat.Builder(this, CH)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("Sanjoy Ingti · Offline GPS")
            .setContentText(parts.joinToString("  ·  "))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openApp())
            .build()
    }

    private fun alert(p: SavedPlace, entered: Boolean) {
        val n = NotificationCompat.Builder(this, CH_ALERT)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(if (entered) "📍 Reached ${p.name}" else "👋 Left ${p.name}")
            .setContentText(if (entered) "You are within ${Store.geofenceRadius.value} m" else "You moved away")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(openApp())
            .build()
        try { (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).notify((p.id % 100000).toInt() + 100, n) } catch (_: Exception) {}
    }
}
