package com.sanjoyingti.gps

import java.util.Locale
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

data class Pt(val lat: Double, val lng: Double)

/** Distance, bearing, area — all pure maths, works offline. */
object Geo {
    private const val R = 6371008.8

    fun dist(a: Pt, b: Pt): Double {
        val dLat = Math.toRadians(b.lat - a.lat)
        val dLng = Math.toRadians(b.lng - a.lng)
        val h = sin(dLat / 2) * sin(dLat / 2) +
            cos(Math.toRadians(a.lat)) * cos(Math.toRadians(b.lat)) * sin(dLng / 2) * sin(dLng / 2)
        return 2 * R * atan2(sqrt(h), sqrt(1 - h))
    }

    fun bearing(a: Pt, b: Pt): Float {
        val la1 = Math.toRadians(a.lat)
        val la2 = Math.toRadians(b.lat)
        val dLng = Math.toRadians(b.lng - a.lng)
        val y = sin(dLng) * cos(la2)
        val x = cos(la1) * sin(la2) - sin(la1) * cos(la2) * cos(dLng)
        return ((Math.toDegrees(atan2(y, x)) + 360) % 360).toFloat()
    }

    fun pathLength(p: List<Pt>): Double {
        var d = 0.0
        for (i in 1 until p.size) d += dist(p[i - 1], p[i])
        return d
    }

    /** Area of a polygon on the earth in square metres. */
    fun area(p: List<Pt>): Double {
        if (p.size < 3) return 0.0
        var total = 0.0
        for (i in p.indices) {
            val a = p[i]
            val b = p[(i + 1) % p.size]
            total += Math.toRadians(b.lng - a.lng) *
                (2 + sin(Math.toRadians(a.lat)) + sin(Math.toRadians(b.lat)))
        }
        return abs(total * R * R / 2.0)
    }

    fun compassName(deg: Float): String {
        val names = arrayOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")
        return names[(((deg + 22.5f) % 360f) / 45f).toInt().coerceIn(0, 7)]
    }

    fun formatDist(m: Double): String =
        if (m < 1000) String.format(Locale.US, "%.0f m", m) else String.format(Locale.US, "%.2f km", m / 1000)

    fun formatArea(m2: Double): String {
        val sb = StringBuilder()
        sb.append(String.format(Locale.US, "%.1f m²  ·  %.0f sq ft\n", m2, m2 * 10.7639))
        sb.append(String.format(Locale.US, "%.4f acre  ·  %.4f hectare\n", m2 / 4046.8564, m2 / 10000.0))
        // Assam land measure: 1 bigha = 5 katha = 100 lessa = 14,400 sq ft
        val lessaTotal = m2 * 10.7639 / 144.0
        val bigha = floor(lessaTotal / 100).toInt()
        val katha = floor((lessaTotal - bigha * 100) / 20).toInt()
        val lessa = lessaTotal - bigha * 100 - katha * 20
        sb.append(String.format(Locale.US, "%d bigha  %d katha  %.1f lessa", bigha, katha, lessa))
        return sb.toString()
    }

    fun formatTime(sec: Long): String = when {
        sec < 60 -> "$sec s"
        sec < 3600 -> "${sec / 60} min ${sec % 60} s"
        else -> String.format(Locale.US, "%d h %02d min", sec / 3600, (sec % 3600) / 60)
    }
}

enum class CoordFormat(val label: String) {
    DECIMAL("Decimal"), DMS("Deg Min Sec"), DM("Deg Min"), UTM("UTM"), MGRS("MGRS"), PLUS("Plus Code")
}

object Coords {

    fun decimal(lat: Double, lng: Double) = String.format(Locale.US, "%.6f, %.6f", lat, lng)

    fun format(f: CoordFormat, lat: Double, lng: Double): String = when (f) {
        CoordFormat.DECIMAL -> decimal(lat, lng)
        CoordFormat.DMS -> dms(lat, true) + "  " + dms(lng, false)
        CoordFormat.DM -> dm(lat, true) + "  " + dm(lng, false)
        CoordFormat.UTM -> utm(lat, lng)?.let { (z, band, e, n) ->
            String.format(Locale.US, "%d%c  %.0f E  %.0f N", z, band, e, n)
        } ?: "Outside UTM"
        CoordFormat.MGRS -> mgrs(lat, lng) ?: "Outside MGRS"
        CoordFormat.PLUS -> plusCode(lat, lng)
    }

    fun dms(v: Double, isLat: Boolean): String {
        val h = if (isLat) (if (v >= 0) 'N' else 'S') else (if (v >= 0) 'E' else 'W')
        val a = abs(v)
        var d = floor(a).toInt()
        var m = floor((a - d) * 60).toInt()
        var s = ((a - d) * 60 - m) * 60
        if (s >= 59.995) { s = 0.0; m += 1 }
        if (m >= 60) { m = 0; d += 1 }
        return String.format(Locale.US, "%d°%02d'%05.2f\"%c", d, m, s, h)
    }

    fun dm(v: Double, isLat: Boolean): String {
        val h = if (isLat) (if (v >= 0) 'N' else 'S') else (if (v >= 0) 'E' else 'W')
        val a = abs(v)
        val d = floor(a).toInt()
        val m = (a - d) * 60
        return String.format(Locale.US, "%d°%06.3f'%c", d, m, h)
    }

    // ---------------- UTM / MGRS (WGS84) ----------------

    data class Utm(val zone: Int, val band: Char, val easting: Double, val northing: Double)

    private const val BANDS = "CDEFGHJKLMNPQRSTUVWXX"

    fun utm(lat: Double, lng: Double): Utm? {
        if (lat < -80 || lat > 84) return null
        var zone = floor((lng + 180) / 6).toInt() + 1
        if (zone > 60) zone = 60
        // Norway / Svalbard exceptions
        if (lat >= 56 && lat < 64 && lng >= 3 && lng < 12) zone = 32
        if (lat >= 72 && lat < 84) {
            if (lng >= 0 && lng < 9) zone = 31
            else if (lng >= 9 && lng < 21) zone = 33
            else if (lng >= 21 && lng < 33) zone = 35
            else if (lng >= 33 && lng < 42) zone = 37
        }
        val band = BANDS[((lat + 80) / 8).toInt().coerceIn(0, 20)]
        val a = 6378137.0
        val f = 1 / 298.257223563
        val k0 = 0.9996
        val e2 = f * (2 - f)
        val ep2 = e2 / (1 - e2)
        val lon0 = Math.toRadians((zone - 1) * 6 - 180 + 3.0)
        val phi = Math.toRadians(lat)
        val lam = Math.toRadians(lng)
        val n = a / sqrt(1 - e2 * sin(phi) * sin(phi))
        val t = tan(phi) * tan(phi)
        val c = ep2 * cos(phi) * cos(phi)
        val aa = cos(phi) * (lam - lon0)
        val e4 = e2 * e2
        val e6 = e4 * e2
        val m = a * ((1 - e2 / 4 - 3 * e4 / 64 - 5 * e6 / 256) * phi -
            (3 * e2 / 8 + 3 * e4 / 32 + 45 * e6 / 1024) * sin(2 * phi) +
            (15 * e4 / 256 + 45 * e6 / 1024) * sin(4 * phi) -
            (35 * e6 / 3072) * sin(6 * phi))
        val easting = k0 * n * (aa + (1 - t + c) * aa * aa * aa / 6 +
            (5 - 18 * t + t * t + 72 * c - 58 * ep2) * Math.pow(aa, 5.0) / 120) + 500000.0
        var northing = k0 * (m + n * tan(phi) * (aa * aa / 2 +
            (5 - t + 9 * c + 4 * c * c) * Math.pow(aa, 4.0) / 24 +
            (61 - 58 * t + t * t + 600 * c - 330 * ep2) * Math.pow(aa, 6.0) / 720))
        if (lat < 0) northing += 10000000.0
        return Utm(zone, band, easting, northing)
    }

    fun mgrs(lat: Double, lng: Double): String? {
        val u = utm(lat, lng) ?: return null
        val set = (u.zone - 1) % 3
        val colLetters = arrayOf("ABCDEFGH", "JKLMNPQR", "STUVWXYZ")[set]
        val rowLetters = "ABCDEFGHJKLMNPQRSTUV"
        val col = (floor(u.easting / 100000).toInt() - 1).coerceIn(0, 7)
        var row = floor(u.northing / 100000).toInt() % 20
        if (u.zone % 2 == 0) row = (row + 5) % 20
        val e = floor(u.easting % 100000).toInt()
        val n = floor(u.northing % 100000).toInt()
        return String.format(Locale.US, "%d%c %c%c %05d %05d", u.zone, u.band, colLetters[col], rowLetters[row], e, n)
    }

    // ---------------- Plus Codes (Open Location Code) ----------------

    private const val OLC = "23456789CFGHJMPQRVWX"

    fun plusCode(lat: Double, lng: Double): String {
        var la = lat.coerceIn(-90.0, 90.0)
        if (la >= 90.0) la = 89.9999999
        var lo = ((lng + 180) % 360 + 360) % 360 - 180
        var latL = floor((la + 90) * 8000 * 1000).toLong() / 1000   // units of 1/8000 degree
        var lngL = floor((lo + 180) * 8000 * 1000).toLong() / 1000
        // Extra precision (11th digit) grid 4 x 5
        val latFine = ((la + 90) * 8000 - latL) * 5
        val lngFine = ((lo + 180) * 8000 - lngL) * 4
        val sb = StringBuilder()
        val res = longArrayOf(160000, 8000, 400, 20, 1)
        for (i in 0 until 5) {
            sb.append(OLC[((latL / res[i]) % 20).toInt()])
            sb.append(OLC[((lngL / res[i]) % 20).toInt()])
            if (i == 3) sb.append('+')
        }
        val r = floor(latFine).toInt().coerceIn(0, 4)
        val c = floor(lngFine).toInt().coerceIn(0, 3)
        sb.append(OLC[r * 4 + c])
        return sb.toString()
    }

    /** Decodes a full plus code (e.g. 7MQ3MPR8+QF) to its centre. */
    fun decodePlusCode(code: String): Pt? {
        val c = code.trim().uppercase().replace(" ", "")
        if (!Regex("^[23456789CFGHJMPQRVWX]{8}\\+[23456789CFGHJMPQRVWX]{2,3}$").matches(c)) return null
        val digits = c.replace("+", "")
        var lat = -90.0
        var lng = -180.0
        val res = doubleArrayOf(20.0, 1.0, 0.05, 0.0025, 0.000125)
        for (i in 0 until 5) {
            lat += OLC.indexOf(digits[i * 2]) * res[i]
            lng += OLC.indexOf(digits[i * 2 + 1]) * res[i]
        }
        var hLat = 0.000125
        var hLng = 0.000125
        if (digits.length > 10) {
            val d = OLC.indexOf(digits[10])
            hLat = 0.000125 / 5
            hLng = 0.000125 / 4
            lat += (d / 4) * hLat
            lng += (d % 4) * hLng
        }
        return Pt(lat + hLat / 2, lng + hLng / 2)
    }

    // ---------------- Parsing typed coordinates ----------------

    /**
     * Understands: 26.1445, 91.7362 · 26.1445° N 91.7362° E · 26°08'40.2"N 91°44'10.3"E ·
     * map links (…@26.14,91.73…, …q=26.14,91.73…) · Plus codes.
     */
    fun parse(input: String): Pt? {
        val t = input.trim()
            .replace('′', '\'').replace('’', '\'').replace('″', '"').replace('”', '"').replace("''", "\"")
            .replace('º', '°')
        if (t.isEmpty()) return null
        decodePlusCode(t)?.let { return it }

        Regex("""(?:@|[?&](?:q|ll|query|destination|center)=)(-?\d{1,2}(?:\.\d+)?),\s*(-?\d{1,3}(?:\.\d+)?)""")
            .find(t)?.let { m -> return check(m.groupValues[1].toDouble(), m.groupValues[2].toDouble()) }

        val dms = Regex("""(\d{1,3})\s*°\s*(\d{1,2}(?:\.\d+)?)\s*'\s*(?:(\d{1,2}(?:\.\d+)?)\s*"?)?\s*([NSEWnsew])""")
            .findAll(t).toList()
        if (dms.size == 2) {
            var lat: Double? = null
            var lng: Double? = null
            for (m in dms) {
                val v = m.groupValues[1].toDouble() + m.groupValues[2].toDouble() / 60 +
                    (m.groupValues[3].toDoubleOrNull() ?: 0.0) / 3600
                when (m.groupValues[4].uppercase()) {
                    "N" -> lat = v
                    "S" -> lat = -v
                    "E" -> lng = v
                    "W" -> lng = -v
                }
            }
            if (lat != null && lng != null) return check(lat, lng)
        }

        val dec = Regex("""([NSEWnsew])?\s*(-?\d{1,3}(?:\.\d+)?)\s*°?\s*([NSEWnsew](?![a-zA-Z]))?""")
            .findAll(t).filter { it.groupValues[2].isNotEmpty() }.toList()
        if (dec.size != 2) return null
        val leftover = t.replace(Regex("""[\d\s.,;:°\-+NSEWnsew]|lat(itude)?|lo?ng(itude)?|lon""", RegexOption.IGNORE_CASE), "")
        if (leftover.isNotEmpty()) return null
        val hasHint = t.contains('.') || t.contains('°') ||
            dec.any { it.groupValues[1].isNotEmpty() || it.groupValues[3].isNotEmpty() }
        if (!hasHint) return null
        var lat: Double? = null
        var lng: Double? = null
        val plain = ArrayList<Double>()
        for (m in dec) {
            val v = m.groupValues[2].toDouble()
            when ((m.groupValues[1] + m.groupValues[3]).uppercase().firstOrNull()) {
                'N' -> lat = abs(v)
                'S' -> lat = -abs(v)
                'E' -> lng = abs(v)
                'W' -> lng = -abs(v)
                else -> plain += v
            }
        }
        if (lat == null && plain.isNotEmpty()) lat = plain.removeAt(0)
        if (lng == null && plain.isNotEmpty()) lng = plain.removeAt(0)
        return if (lat != null && lng != null) check(lat, lng) else null
    }

    private fun check(lat: Double, lng: Double): Pt? =
        if (lat in -90.0..90.0 && lng in -180.0..180.0) Pt(lat, lng) else null

    fun mapsLink(lat: Double, lng: Double) =
        String.format(Locale.US, "https://maps.google.com/?q=%.6f,%.6f", lat, lng)
}
