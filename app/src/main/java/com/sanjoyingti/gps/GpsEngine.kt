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

data class SatInfo(val system: String, val used: Boolean, val cn0: Float, val l5: Boolean)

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

    private fun onLoc(loc: Location, initial: Boolean = false) {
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

    fun current(): Pt? = state.value.fix?.let { Pt(it.latitude, it.longitude) }

    /** Best guess right now: GPS fix, or the step estimate if GPS is lost. */
    fun best(): Pt? = deadReckon.value ?: current()

    fun accuracyText(acc: Float?): String = when {
        acc == null -> "—"
        acc < 3 -> "Excellent"
        acc < 8 -> "Very good"
        acc < 20 -> "Good"
        acc < 50 -> "Fair"
        else -> "Weak"
    }

    @Suppress("unused")
    private fun near(a: Double, b: Double) = abs(a - b) < 1e-9
}
