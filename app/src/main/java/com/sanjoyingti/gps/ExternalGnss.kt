package com.sanjoyingti.gps

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import android.location.Location
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Base64
import androidx.compose.runtime.mutableStateOf
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.Locale
import java.util.UUID
import kotlin.concurrent.thread
import kotlin.math.sqrt

/**
 * External high-precision GNSS receiver over Bluetooth (NMEA), e.g. RTK receivers
 * (ArduSimple, Emlid Reach, Bad Elf, Garmin GLO…). With RTK corrections (NTRIP)
 * these give ~1–2 cm accuracy, which a phone's own GPS chip cannot reach.
 */
object ExternalGnss {
    private val SPP = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")

    data class S(
        val device: String? = null,
        val connected: Boolean = false,
        val status: String = "Not connected",
        val quality: Int = 0,
        val sats: Int = 0,
        val hdop: Double? = null,
        val ntrip: String = "Off",
        val ntripBytes: Long = 0
    )

    val state = mutableStateOf(S())
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var socket: BluetoothSocket? = null
    @Volatile private var btOut: OutputStream? = null
    @Volatile private var caster: Socket? = null
    @Volatile private var lastGga: String? = null
    @Volatile private var gstAcc: Double? = null
    @Volatile var lastFixElapsed = 0L
        private set

    fun qualityName(q: Int) = when (q) {
        4 -> "RTK FIXED (±2 cm)"
        5 -> "RTK float (±0.2–1 m)"
        2 -> "DGPS / SBAS"
        9 -> "SBAS"
        1 -> "Standalone GPS"
        6 -> "Estimated"
        else -> "No fix"
    }

    fun fresh(): Boolean = state.value.connected && SystemClock.elapsedRealtime() - lastFixElapsed < 3000

    @SuppressLint("MissingPermission")
    fun pairedDevices(): List<BluetoothDevice> = try {
        BluetoothAdapter.getDefaultAdapter()?.bondedDevices?.toList()?.sortedBy { it.name ?: "" } ?: emptyList()
    } catch (_: Exception) { emptyList() }

    @SuppressLint("MissingPermission")
    fun deviceName(d: BluetoothDevice): String = try { d.name ?: d.address } catch (_: Exception) { d.address }

    private fun post(f: (S) -> S) = main.post { state.value = f(state.value) }

    @SuppressLint("MissingPermission")
    fun connect(d: BluetoothDevice) {
        disconnect()
        val name = deviceName(d)
        state.value = S(device = name, status = "Connecting to $name…")
        thread(name = "ext-gnss") {
            var s: BluetoothSocket? = null
            try {
                try { BluetoothAdapter.getDefaultAdapter()?.cancelDiscovery() } catch (_: Exception) {}
                s = try {
                    d.createRfcommSocketToServiceRecord(SPP).also { it.connect() }
                } catch (e: Exception) {
                    // Some receivers need the insecure socket
                    d.createInsecureRfcommSocketToServiceRecord(SPP).also { it.connect() }
                }
                socket = s
                btOut = s!!.outputStream
                post { it.copy(connected = true, status = "Connected — waiting for position") }
                readNmea(s.inputStream)
            } catch (e: Exception) {
                post { it.copy(connected = false, status = "Couldn't connect: ${e.message ?: "error"}") }
            } finally {
                try { s?.close() } catch (_: Exception) {}
                if (socket === s) { socket = null; btOut = null }
                post { if (it.connected) it.copy(connected = false, status = "Disconnected") else it }
            }
        }
    }

    fun disconnect() {
        stopNtrip()
        try { socket?.close() } catch (_: Exception) {}
        socket = null; btOut = null
        state.value = state.value.copy(connected = false, status = "Not connected", quality = 0)
    }

    private fun readNmea(inp: InputStream) {
        val r = inp.bufferedReader(Charsets.US_ASCII)
        while (true) {
            val line = r.readLine() ?: break
            val t = line.trim()
            if (!t.startsWith("$") || t.length < 6) continue
            val body = t.substringBefore('*')
            val type = body.substring(3, minOf(6, body.length))
            val f = body.split(',')
            try {
                when (type) {
                    "GGA" -> onGga(t, f)
                    "GST" -> {
                        val la = f.getOrNull(6)?.toDoubleOrNull()
                        val lo = f.getOrNull(7)?.toDoubleOrNull()
                        if (la != null && lo != null) gstAcc = sqrt(la * la + lo * lo)
                    }
                }
            } catch (_: Exception) {}
        }
    }

    private fun nmeaDeg(v: String, hemi: String): Double? {
        if (v.isBlank()) return null
        val dot = v.indexOf('.').let { if (it < 0) v.length else it }
        val deg = v.substring(0, dot - 2).toDoubleOrNull() ?: return null
        val min = v.substring(dot - 2).toDoubleOrNull() ?: return null
        val d = deg + min / 60.0
        return if (hemi == "S" || hemi == "W") -d else d
    }

    private fun onGga(raw: String, f: List<String>) {
        val q = f.getOrNull(6)?.toIntOrNull() ?: 0
        val sats = f.getOrNull(7)?.toIntOrNull() ?: 0
        val hdop = f.getOrNull(8)?.toDoubleOrNull()
        if (q == 0) { post { it.copy(quality = 0, sats = sats, hdop = hdop, status = "Receiver has no fix yet") }; return }
        val lat = nmeaDeg(f[2], f[3]) ?: return
        val lng = nmeaDeg(f[4], f[5]) ?: return
        lastGga = raw
        val alt = f.getOrNull(9)?.toDoubleOrNull()
        val geoid = f.getOrNull(11)?.toDoubleOrNull() ?: 0.0
        val acc = gstAcc ?: when (q) {
            4 -> 0.02
            5 -> 0.5
            2, 9 -> (hdop ?: 1.0).coerceAtLeast(0.6)
            else -> ((hdop ?: 1.5) * 3).coerceAtLeast(2.0)
        }
        val loc = Location("external").apply {
            latitude = lat; longitude = lng
            alt?.let { altitude = it + geoid }
            accuracy = acc.toFloat()
            time = System.currentTimeMillis()
            elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
        }
        main.post {
            lastFixElapsed = SystemClock.elapsedRealtime()
            state.value = state.value.copy(quality = q, sats = sats, hdop = hdop, status = qualityName(q))
            GpsEngine.onExternal(loc)
        }
    }

    // ---------------- NTRIP corrections (RTCM from a caster → receiver) ----------------

    data class Ntrip(val host: String, val port: Int, val mount: String, val user: String, val pass: String)

    fun loadNtrip(): Ntrip {
        val p = Store.prefs()
        return Ntrip(p.getString("ntHost", "") ?: "", p.getInt("ntPort", 2101), p.getString("ntMount", "") ?: "",
            p.getString("ntUser", "") ?: "", p.getString("ntPass", "") ?: "")
    }

    fun saveNtrip(n: Ntrip) {
        Store.prefs().edit().putString("ntHost", n.host.trim()).putInt("ntPort", n.port).putString("ntMount", n.mount.trim())
            .putString("ntUser", n.user.trim()).putString("ntPass", n.pass).apply()
    }

    fun startNtrip(n: Ntrip) {
        stopNtrip()
        if (n.host.isBlank() || n.mount.isBlank()) { state.value = state.value.copy(ntrip = "Enter caster and mountpoint"); return }
        state.value = state.value.copy(ntrip = "Connecting to ${n.host}…", ntripBytes = 0)
        thread(name = "ntrip") {
            var sock: Socket? = null
            try {
                sock = Socket().apply { connect(InetSocketAddress(n.host, n.port), 15000); soTimeout = 30000 }
                caster = sock
                val out = sock.getOutputStream()
                val auth = Base64.encodeToString("${n.user}:${n.pass}".toByteArray(), Base64.NO_WRAP)
                val req = "GET /${n.mount} HTTP/1.0\r\nUser-Agent: NTRIP SanjoyIngtiGPS/1.0\r\n" +
                    "Accept: */*\r\nAuthorization: Basic $auth\r\nConnection: close\r\n\r\n"
                out.write(req.toByteArray()); out.flush()
                val inp = sock.getInputStream()
                // Read the reply header
                val head = StringBuilder()
                while (!head.endsWith("\r\n\r\n") && !(head.startsWith("ICY 200 OK") && head.endsWith("\r\n"))) {
                    val b = inp.read(); if (b < 0) break
                    head.append(b.toChar())
                    if (head.length > 4000) break
                }
                if (!head.contains("200")) throw Exception(head.lineSequence().firstOrNull()?.ifBlank { null } ?: "Caster refused")
                post { it.copy(ntrip = "Receiving corrections") }
                // Send our position to the caster every 10 s (needed by network/VRS mountpoints)
                thread(name = "ntrip-gga") {
                    while (caster === sock) {
                        lastGga?.let { g -> try { out.write((g + "\r\n").toByteArray()); out.flush() } catch (_: Exception) {} }
                        try { Thread.sleep(10000) } catch (_: InterruptedException) { break }
                    }
                }
                val buf = ByteArray(4096)
                var total = 0L
                var lastUi = 0L
                while (caster === sock) {
                    val r = inp.read(buf); if (r < 0) break
                    try { btOut?.write(buf, 0, r) } catch (_: Exception) {}
                    total += r
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastUi > 1000) { lastUi = now; val t = total; post { it.copy(ntripBytes = t) } }
                }
                post { it.copy(ntrip = "Corrections stopped") }
            } catch (e: Exception) {
                post { it.copy(ntrip = "NTRIP error: ${e.message ?: "connection"}") }
            } finally {
                try { sock?.close() } catch (_: Exception) {}
                if (caster === sock) caster = null
            }
        }
    }

    fun stopNtrip() {
        val c = caster
        caster = null
        try { c?.close() } catch (_: Exception) {}
        if (state.value.ntrip != "Off") state.value = state.value.copy(ntrip = "Off")
    }

    fun summary(): String {
        val s = state.value
        return String.format(Locale.US, "%s · %d sats%s", qualityName(s.quality), s.sats, s.hdop?.let { " · HDOP %.1f".format(Locale.US, it) } ?: "")
    }
}
