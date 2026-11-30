package com.sanjoyingti.gps

import android.annotation.SuppressLint
import android.content.Context
import android.hardware.GeomagneticField
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.GnssStatus
import android.location.GpsStatus
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.ConnectivityManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.compose.runtime.mutableStateOf
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

data class SatInfo(val system: String, val used: Boolean, val cn0: Float, val l5: Boolean)

/** The most precise position available right now. */
data class PreciseFix(
    val lat: Double, val lng: Double, val acc: Float, val alt: Double?,
    val source: String, val samples: Int
) {
    val pt get() = Pt(lat, lng)
}

data class GpsState(
    val fix: Location? = null,
    val fixElapsed: Long = 0L,          // SystemClock.elapsedRealtime() of the fix
    val sats: List<SatInfo> = emptyList(),
    val gpsEnabled: Boolean = true,
    val firstFixMs: Long? = null
) {
    val inView get() = sats.size
    val used get() = sats.count { it.used }
    val dualFreq get() = sats.any { it.l5 && it.used }
    fun ageSec(): Long = if (fix == null) -1 else (SystemClock.elapsedRealtime() - fixElapsed) / 1000
}

/**
 * Reads the phone's own GPS chip directly (LocationManager), so it works with mobile data and
 * Wi-Fi switched off, on every Android phone — no Google Play Services needed.
 * Also: all satellite systems, dual-frequency detection, compass, barometer and
 * step-based position when the GPS signal drops.
 */
object GpsEngine {
    val state = mutableStateOf(GpsState())
    /** Compass heading, degrees from TRUE north. */
    val heading = mutableStateOf<Float?>(null)
    /** Barometric altitude (calibrated against GPS when possible). */
    val baroAlt = mutableStateOf<Double?>(null)
    /** Estimated position from steps + compass while GPS is lost. */
    val deadReckon = mutableStateOf<Pt?>(null)
    val steps = mutableStateOf(0)
    /** Automatic "precision lock": weighted average while you stand still. */
    val lock = mutableStateOf<PreciseFix?>(null)
    private val lockSamples = ArrayDeque<DoubleArray>()   // lat, lng, weight, alt(NaN if none)

    private var users = 0
    private var lm: LocationManager? = null
    private var sm: SensorManager? = null
    private var appCtx: Context? = null
    private val main = Handler(Looper.getMainLooper())
    private var startTime = 0L
    private var baroOffset: Double? = null
    private var rawBaro: Double? = null
    private val gravity = FloatArray(3)
    private val geomag = FloatArray(3)
    private var haveGrav = false
    private var haveMag = false
    private var smoothHeading: Float? = null

    private val listener = object : LocationListener {
        override fun onLocationChanged(loc: Location) = onLoc(loc)
        @Deprecated("old api")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
        override fun onProviderEnabled(provider: String) { refreshEnabled() }
        override fun onProviderDisabled(provider: String) { refreshEnabled() }
    }

    private var gnssCb: Any? = null
    @Suppress("DEPRECATION")
    private var oldGpsListener: GpsStatus.Listener? = null

    fun hasInternet(ctx: Context): Boolean = try {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        cm.activeNetworkInfo?.isConnected == true
    } catch (_: Exception) { false }

    @SuppressLint("MissingPermission")
    fun start(ctx: Context) {
        users++
        if (users > 1) return
        appCtx = ctx.applicationContext
        startTime = SystemClock.elapsedRealtime()
        val l = ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        lm = l
        refreshEnabled()
        try {
            if (l.allProviders.contains(LocationManager.GPS_PROVIDER))
                l.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, listener, Looper.getMainLooper())
            // Network position (only when online) gives a rough first fix while satellites lock.
            if (l.allProviders.contains(LocationManager.NETWORK_PROVIDER))
                l.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 5000L, 0f, listener, Looper.getMainLooper())
            l.getLastKnownLocation(LocationManager.GPS_PROVIDER)?.let { if (state.value.fix == null) onLoc(it, initial = true) }
        } catch (_: SecurityException) {
        } catch (_: Exception) {
        }
        registerSatellites(l)
        startSensors(ctx)
        if (hasInternet(ctx)) refreshAssistData()
    }

    fun stop() {
        users = (users - 1).coerceAtLeast(0)
        if (users > 0) return
        try { lm?.removeUpdates(listener) } catch (_: Exception) {}
        unregisterSatellites()
        sm?.unregisterListener(sensorListener)
    }

    fun refreshEnabled() {
        val l = lm ?: return
        val on = try { l.isProviderEnabled(LocationManager.GPS_PROVIDER) } catch (_: Exception) { false }
        state.value = state.value.copy(gpsEnabled = on)
    }

    /**
     * Downloads satellite orbit "assist" data (XTRA/PSDS) while online, so later
     * offline fixes lock in seconds instead of minutes.
     */
    fun refreshAssistData(): Boolean {
        val l = lm ?: return false
        var ok = false
        for (cmd in listOf("force_xtra_injection", "force_psds_injection", "force_time_injection")) {
            try { if (l.sendExtraCommand(LocationManager.GPS_PROVIDER, cmd, Bundle())) ok = true } catch (_: Exception) {}
        }
        return ok
    }

    /** Position from an external Bluetooth receiver (RTK etc.). */
    fun onExternal(loc: Location) {
        state.value = state.value.copy(fix = loc, fixElapsed = SystemClock.elapsedRealtime(),
            firstFixMs = state.value.firstFixMs ?: (SystemClock.elapsedRealtime() - startTime))
        deadReckon.value = null
        addLockSample(loc)
    }

    private fun onLoc(loc: Location, initial: Boolean = false) {
        // An external RTK receiver is far more precise: ignore the phone chip while it is live.
        if (ExternalGnss.fresh()) return
        val cur = state.value.fix
        val isGps = loc.provider == LocationManager.GPS_PROVIDER
        val curIsGpsFresh = cur != null && cur.provider == LocationManager.GPS_PROVIDER && state.value.ageSec() in 0..10
        // Prefer real GPS fixes; use network ones only when GPS has nothing fresh.
        if (!isGps && curIsGpsFresh) return
        val elapsed = if (initial) SystemClock.elapsedRealtime() - (System.currentTimeMillis() - loc.time).coerceAtLeast(0)
        else SystemClock.elapsedRealtime()
        val first = state.value.firstFixMs ?: if (isGps && !initial) SystemClock.elapsedRealtime() - startTime else null
        state.value = state.value.copy(fix = loc, fixElapsed = elapsed, firstFixMs = first)
        if (isGps && !initial) {
            deadReckon.value = null
            addLockSample(loc)
            // Calibrate barometer with GPS altitude.
            val rb = rawBaro
            if (rb != null && loc.hasAltitude() && loc.hasAccuracy() && loc.accuracy < 15f) {
                val off = loc.altitude - rb
                baroOffset = baroOffset?.let { it * 0.9 + off * 0.1 } ?: off
            }
        }
    }

    // ---------------- Satellites ----------------

    @SuppressLint("MissingPermission")
    private fun registerSatellites(l: LocationManager) {
        try {
            if (Build.VERSION.SDK_INT >= 24) {
                val cb = object : GnssStatus.Callback() {
                    override fun onSatelliteStatusChanged(status: GnssStatus) {
                        val list = ArrayList<SatInfo>(status.satelliteCount)
                        for (i in 0 until status.satelliteCount) {
                            val l5 = if (Build.VERSION.SDK_INT >= 26 && status.hasCarrierFrequencyHz(i))
                                status.getCarrierFrequencyHz(i) < 1.3e9f else false
                            list += SatInfo(systemName(status.getConstellationType(i)), status.usedInFix(i), status.getCn0DbHz(i), l5)
                        }
                        state.value = state.value.copy(sats = list)
                    }
                    override fun onStopped() { state.value = state.value.copy(sats = emptyList()) }
                }
                l.registerGnssStatusCallback(cb, main)
                gnssCb = cb
            } else {
                @Suppress("DEPRECATION")
                val gl = GpsStatus.Listener { ev ->
                    if (ev == GpsStatus.GPS_EVENT_SATELLITE_STATUS) {
                        try {
                            val st = l.getGpsStatus(null)
                            val list = st?.satellites?.map { s ->
                                SatInfo(oldSystem(s.prn), s.usedInFix(), s.snr, false)
                            } ?: emptyList()
                            state.value = state.value.copy(sats = list)
                        } catch (_: Exception) {}
                    }
                }
                l.addGpsStatusListener(gl)
                oldGpsListener = gl
            }
        } catch (_: Exception) {}
    }

    private fun unregisterSatellites() {
        val l = lm ?: return
        try {
            if (Build.VERSION.SDK_INT >= 24) (gnssCb as? GnssStatus.Callback)?.let { l.unregisterGnssStatusCallback(it) }
            else removeOld(l)
        } catch (_: Exception) {}
    }

    @Suppress("DEPRECATION")
    private fun removeOld(l: LocationManager) {
        oldGpsListener?.let { l.removeGpsStatusListener(it) }
    }

    private fun systemName(t: Int): String = when (t) {
        1 -> "GPS"          // CONSTELLATION_GPS
        2 -> "SBAS"
        3 -> "GLONASS"
        4 -> "QZSS"
        5 -> "BeiDou"
        6 -> "Galileo"
        7 -> "NavIC"        // CONSTELLATION_IRNSS (India)
        else -> "Other"
    }

    private fun oldSystem(prn: Int): String = when (prn) {
        in 1..32 -> "GPS"
        in 33..64 -> "SBAS"
        in 65..96 -> "GLONASS"
        in 193..200 -> "QZSS"
        in 201..235 -> "BeiDou"
        in 301..336 -> "Galileo"
        else -> "Other"
    }

    // ---------------- Sensors ----------------

    private fun startSensors(ctx: Context) {
        val s = ctx.getSystemService(Context.SENSOR_SERVICE) as? SensorManager ?: return
        sm = s
        val rot = s.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
        if (rot != null) s.registerListener(sensorListener, rot, SensorManager.SENSOR_DELAY_UI)
        else {
            s.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let { s.registerListener(sensorListener, it, SensorManager.SENSOR_DELAY_UI) }
            s.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD)?.let { s.registerListener(sensorListener, it, SensorManager.SENSOR_DELAY_UI) }
        }
        s.getDefaultSensor(Sensor.TYPE_PRESSURE)?.let { s.registerListener(sensorListener, it, SensorManager.SENSOR_DELAY_NORMAL) }
        if (Build.VERSION.SDK_INT >= 19) {
            try {
                s.getDefaultSensor(Sensor.TYPE_STEP_DETECTOR)?.let { s.registerListener(sensorListener, it, SensorManager.SENSOR_DELAY_NORMAL) }
            } catch (_: Exception) {}
        }
    }

    private val sensorListener = object : SensorEventListener {
        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
        override fun onSensorChanged(e: SensorEvent) {
            when (e.sensor.type) {
                Sensor.TYPE_ROTATION_VECTOR -> {
                    val r = FloatArray(9)
                    val v = if (e.values.size > 4) e.values.copyOf(4) else e.values
                    try { SensorManager.getRotationMatrixFromVector(r, v) } catch (_: Exception) { return }
                    pushHeading(r)
                }
                Sensor.TYPE_ACCELEROMETER -> {
                    for (i in 0..2) gravity[i] = gravity[i] * 0.8f + e.values[i] * 0.2f
                    haveGrav = true; magHeading()
                }
                Sensor.TYPE_MAGNETIC_FIELD -> {
                    for (i in 0..2) geomag[i] = geomag[i] * 0.6f + e.values[i] * 0.4f
                    haveMag = true; magHeading()
                }
                Sensor.TYPE_PRESSURE -> {
                    val a = SensorManager.getAltitude(SensorManager.PRESSURE_STANDARD_ATMOSPHERE, e.values[0]).toDouble()
                    rawBaro = rawBaro?.let { it * 0.8 + a * 0.2 } ?: a
                    baroAlt.value = rawBaro!! + (baroOffset ?: 0.0)
                }
                Sensor.TYPE_STEP_DETECTOR -> onStep()
            }
        }
    }

    private fun magHeading() {
        if (!haveGrav || !haveMag) return
        val r = FloatArray(9)
        if (SensorManager.getRotationMatrix(r, null, gravity, geomag)) pushHeading(r)
    }

    private fun pushHeading(r: FloatArray) {
        val o = FloatArray(3)
        SensorManager.getOrientation(r, o)
        var az = Math.toDegrees(o[0].toDouble()).toFloat()
        // Magnetic north -> true north
        state.value.fix?.let { f ->
            az += GeomagneticField(f.latitude.toFloat(), f.longitude.toFloat(), f.altitude.toFloat(), System.currentTimeMillis()).declination
        }
        az = (az + 360f) % 360f
        val prev = smoothHeading
        smoothHeading = if (prev == null) az else {
            var d = az - prev
            if (d > 180) d -= 360f
            if (d < -180) d += 360f
            (prev + d * 0.2f + 360f) % 360f
        }
        heading.value = smoothHeading
    }

    /** Each step moves the estimated position ~0.75 m along the compass heading while GPS is lost. */
    private fun onStep() {
        steps.value = steps.value + 1
        val st = state.value
        val f = st.fix ?: return
        if (st.ageSec() in 0..6) return
        val h = heading.value ?: return
        val base = deadReckon.value ?: Pt(f.latitude, f.longitude)
        val d = 0.75
        val dLat = d * cos(Math.toRadians(h.toDouble())) / 111320.0
        val dLng = d * sin(Math.toRadians(h.toDouble())) / (111320.0 * cos(Math.toRadians(base.lat)).coerceAtLeast(0.01))
        deadReckon.value = Pt(base.lat + dLat, base.lng + dLng)
    }

    /**
     * Averages fixes while the phone is still. Errors of single GPS readings jump around by a few
     * metres; averaging minutes of readings cancels most of it. Moving resets the lock.
     */
    private fun addLockSample(loc: Location) {
        if (!loc.hasAccuracy()) return
        val acc = loc.accuracy.toDouble().coerceAtLeast(0.01)
        val moving = loc.hasSpeed() && loc.speed > 0.7f
        val cur = lock.value
        val jump = cur != null && Geo.dist(cur.pt, Pt(loc.latitude, loc.longitude)) > maxOf(4.0, acc * 2.5, cur.acc * 3.0)
        if (moving || jump) { lockSamples.clear(); lock.value = null }
        // Skip readings far worse than the best we have
        if (cur != null && acc > cur.acc * 6 && acc > 15) return
        lockSamples.addLast(doubleArrayOf(loc.latitude, loc.longitude, 1.0 / (acc * acc),
            if (loc.hasAltitude()) loc.altitude else Double.NaN))
        while (lockSamples.size > 900) lockSamples.removeFirst()
        if (moving || lockSamples.size < 5) return
        var w = 0.0; var la = 0.0; var lo = 0.0; var aw = 0.0; var al = 0.0
        for (s in lockSamples) {
            w += s[2]; la += s[0] * s[2]; lo += s[1] * s[2]
            if (!s[3].isNaN()) { aw += s[2]; al += s[3] * s[2] }
        }
        la /= w; lo /= w
        var sq = 0.0
        for (s in lockSamples) { val d = Geo.dist(Pt(s[0], s[1]), Pt(la, lo)); sq += d * d }
        val spread = sqrt(sq / lockSamples.size)
        // GPS errors are correlated for ~10 s, so count roughly one independent reading per 10 s.
        val nEff = (lockSamples.size / 10.0).coerceAtLeast(1.0)
        val single = sqrt(1.0 / (w / lockSamples.size))         // typical accuracy of one reading
        var est = maxOf(spread, single * 0.5) / sqrt(nEff)
        val floor = if (loc.provider == "external") 0.01 else 0.3
        est = est.coerceAtLeast(floor)
        val src = if (loc.provider == "external") "External receiver" else "Phone GPS"
        lock.value = PreciseFix(la, lo, est.toFloat(), if (aw > 0) al / aw else null, src, lockSamples.size)
    }

    fun resetLock() { lockSamples.clear(); lock.value = null }

    /** Best position: precision lock if it beats the live reading, else the live fix. */
    fun bestFix(): PreciseFix? {
        val f = state.value.fix
        val dr = deadReckon.value
        if (dr != null && f != null) return PreciseFix(dr.lat, dr.lng, 15f, null, "Step estimate", 0)
        val l = lock.value
        val liveAcc = f?.takeIf { it.hasAccuracy() }?.accuracy ?: Float.MAX_VALUE
        if (l != null && l.samples >= 10 && l.acc < liveAcc && state.value.ageSec() in 0..10) return l
        if (f == null) return null
        val src = when (f.provider) { "external" -> "External receiver"; LocationManager.GPS_PROVIDER -> "Phone GPS"; else -> "Network (rough)" }
        return PreciseFix(f.latitude, f.longitude, if (f.hasAccuracy()) f.accuracy else 50f,
            if (f.hasAltitude()) f.altitude else null, src, 1)
    }

    fun current(): Pt? = state.value.fix?.let { Pt(it.latitude, it.longitude) }

    /** Best guess right now: GPS fix, or the step estimate if GPS is lost. */
    fun best(): Pt? = bestFix()?.pt

    fun accuracyText(acc: Float?): String = when {
        acc == null -> "—"
        acc < 0.1 -> "Centimetre (RTK)"
        acc < 1 -> "Sub-metre"
        acc < 3 -> "Excellent"
        acc < 8 -> "Very good"
        acc < 20 -> "Good"
        acc < 50 -> "Fair"
        else -> "Weak"
    }

    @Suppress("unused")
    private fun near(a: Double, b: Double) = abs(a - b) < 1e-9
}
