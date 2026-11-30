package com.sanjoyingti.gps

import android.content.Context
import android.location.Geocoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import kotlin.math.abs

/** Internet features. Each one fails quietly when offline. */
object Online {

    private const val UA = "SanjoyIngtiOfflineGPS/1.0 (Android)"

    fun get(u: String, timeout: Int = 12000): String {
        val conn = URL(u).openConnection() as HttpURLConnection
        conn.setRequestProperty("User-Agent", UA)
        conn.setRequestProperty("Accept-Language", "en")
        conn.connectTimeout = 10000
        conn.readTimeout = timeout
        try {
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    // ---------------- Search ----------------

    /**
     * Offline first: typed coordinates / plus codes, saved places and places found earlier.
     * Online (if available): phone geocoder + Photon + Nominatim; results are kept for offline use.
     */
    suspend fun search(ctx: Context, q: String, near: Pt?): List<SavedPlace> = coroutineScope {
        val out = ArrayList<SavedPlace>()
        Coords.parse(q)?.let { out += SavedPlace(0, "📍 " + Coords.decimal(it.lat, it.lng), lat = it.lat, lng = it.lng, category = "Coordinates") }
        val words = q.lowercase().split(" ").filter { it.isNotBlank() }
        fun match(p: SavedPlace) = words.all { w -> p.name.lowercase().contains(w) || p.note.lowercase().contains(w) }
        out += Store.places.filter(::match).map { it.copy(name = "⭐ " + it.name) }
        val cached = Store.searchCache.filter(::match)
        if (GpsEngine.hasInternet(ctx)) {
            val g = async(Dispatchers.IO) { safe { geocoder(ctx, q) } }
            val ph = async(Dispatchers.IO) { safe { photon(q, near) } }
            val nm = async(Dispatchers.IO) { safe { nominatim(q) } }
            val online = (g.await().orEmpty() + ph.await().orEmpty() + nm.await().orEmpty())
            val uniq = ArrayList<SavedPlace>()
            for (p in online) if (uniq.none { abs(it.lat - p.lat) < 0.001 && abs(it.lng - p.lng) < 0.001 }) uniq += p
            if (uniq.isNotEmpty()) withContext(Dispatchers.IO) { Store.cacheSearchResults(uniq) }
            out += uniq
        }
        for (c in cached) if (out.none { abs(it.lat - c.lat) < 0.001 && abs(it.lng - c.lng) < 0.001 }) out += c
        out.take(40)
    }

    private suspend fun safe(block: () -> List<SavedPlace>): List<SavedPlace>? =
        withTimeoutOrNull(15000) { try { block() } catch (_: Exception) { null } }

    @Suppress("DEPRECATION")
    private fun geocoder(ctx: Context, q: String): List<SavedPlace> {
        if (!Geocoder.isPresent()) return emptyList()
        val list = Geocoder(ctx, Locale.getDefault()).getFromLocationName(q, 8) ?: return emptyList()
        return list.filter { it.hasLatitude() && it.hasLongitude() }.map { a ->
            val name = (0..a.maxAddressLineIndex).mapNotNull { a.getAddressLine(it) }.joinToString(", ")
                .ifBlank { listOfNotNull(a.featureName, a.locality, a.adminArea).joinToString(", ") }
            SavedPlace(Store.newId(), name.ifBlank { Coords.decimal(a.latitude, a.longitude) }, category = "Search", lat = a.latitude, lng = a.longitude)
        }
    }

    private fun photon(q: String, near: Pt?): List<SavedPlace> {
        var url = "https://photon.komoot.io/api/?limit=12&q=" + URLEncoder.encode(q, "UTF-8")
        if (near != null) url += String.format(Locale.US, "&lat=%.4f&lon=%.4f", near.lat, near.lng)
        val feats = JSONObject(get(url)).getJSONArray("features")
        return (0 until feats.length()).mapNotNull { i ->
            val f = feats.optJSONObject(i) ?: return@mapNotNull null
            val c = f.optJSONObject("geometry")?.optJSONArray("coordinates") ?: return@mapNotNull null
            val pr = f.optJSONObject("properties") ?: JSONObject()
            val name = listOf(pr.optString("name"), pr.optString("street"), pr.optString("locality"), pr.optString("district"),
                pr.optString("city"), pr.optString("state"), pr.optString("country"))
                .filter { it.isNotBlank() }.distinct().joinToString(", ")
            SavedPlace(Store.newId(), name.ifBlank { Coords.decimal(c.getDouble(1), c.getDouble(0)) }, category = "Search",
                lat = c.getDouble(1), lng = c.getDouble(0))
        }
    }

    private fun nominatim(q: String): List<SavedPlace> {
        val arr = JSONArray(get("https://nominatim.openstreetmap.org/search?format=json&limit=10&q=" + URLEncoder.encode(q, "UTF-8")))
        return (0 until arr.length()).mapNotNull {
            val o = arr.optJSONObject(it) ?: return@mapNotNull null
            val la = o.optString("lat").toDoubleOrNull() ?: return@mapNotNull null
            val lo = o.optString("lon").toDoubleOrNull() ?: return@mapNotNull null
            SavedPlace(Store.newId(), o.optString("display_name"), category = "Search", lat = la, lng = lo)
        }
    }

    /** Address of a point. Uses the phone geocoder (needs internet on most phones). */
    @Suppress("DEPRECATION")
    fun address(ctx: Context, p: Pt): String? = try {
        if (!Geocoder.isPresent()) null
        else Geocoder(ctx, Locale.getDefault()).getFromLocation(p.lat, p.lng, 1)?.firstOrNull()?.let { a ->
            a.getAddressLine(0) ?: listOfNotNull(a.subLocality, a.locality, a.adminArea, a.countryName).joinToString(", ")
        }
    } catch (_: Exception) { null }

    // ---------------- Routing ----------------

    enum class Mode(val label: String, val server: String) {
        CAR("🚗 Car", "routed-car"), BIKE("🚲 Bike", "routed-bike"), WALK("🚶 Walk", "routed-foot")
    }

    data class RouteResult(val points: List<Pt>, val meters: Double, val seconds: Double, val steps: List<String>)

    fun route(mode: Mode, a: Pt, b: Pt): RouteResult {
        val coords = String.format(Locale.US, "%.6f,%.6f;%.6f,%.6f", a.lng, a.lat, b.lng, b.lat)
        val urls = listOf(
            "https://routing.openstreetmap.de/${mode.server}/route/v1/driving/$coords?overview=full&geometries=geojson&steps=true",
            "https://router.project-osrm.org/route/v1/driving/$coords?overview=full&geometries=geojson&steps=true"
        )
        var last: Exception? = null
        for ((i, u) in urls.withIndex()) {
            if (i == 1 && mode != Mode.CAR) break
            try {
                val root = JSONObject(get(u, 20000))
                if (root.optString("code") != "Ok") throw Exception(root.optString("message", "No route"))
                val r = root.getJSONArray("routes").getJSONObject(0)
                val c = r.getJSONObject("geometry").getJSONArray("coordinates")
                val pts = (0 until c.length()).map { val x = c.getJSONArray(it); Pt(x.getDouble(1), x.getDouble(0)) }
                val steps = ArrayList<String>()
                val legs = r.optJSONArray("legs")
                if (legs != null) for (li in 0 until legs.length()) {
                    val st = legs.getJSONObject(li).optJSONArray("steps") ?: continue
                    for (si in 0 until st.length()) {
                        val s = st.getJSONObject(si)
                        val m = s.optJSONObject("maneuver") ?: continue
                        val type = m.optString("type")
                        val mod = m.optString("modifier")
                        val road = s.optString("name").ifBlank { "road" }
                        val txt = when (type) {
                            "depart" -> "Start on $road"
                            "arrive" -> "Arrive at destination"
                            "roundabout", "rotary" -> "At roundabout take exit ${m.optInt("exit", 1)} onto $road"
                            else -> (if (mod.isNotBlank()) "Turn $mod" else type.replaceFirstChar { it.uppercase() }) + " onto $road"
                        }
                        steps += txt + "  (" + Geo.formatDist(s.optDouble("distance", 0.0)) + ")"
                    }
                }
                return RouteResult(pts, r.optDouble("distance"), r.optDouble("duration"), steps)
            } catch (e: Exception) { last = e }
        }
        throw last ?: Exception("No route")
    }

    // ---------------- Weather & elevation (Open-Meteo, free, no key) ----------------

    fun weather(p: Pt): String {
        val o = JSONObject(get(String.format(Locale.US,
            "https://api.open-meteo.com/v1/forecast?latitude=%.4f&longitude=%.4f&current=temperature_2m,relative_humidity_2m,weather_code,wind_speed_10m,precipitation",
            p.lat, p.lng))).getJSONObject("current")
        val code = o.optInt("weather_code")
        val sky = when (code) {
            0 -> "☀️ Clear"; 1, 2 -> "🌤️ Partly cloudy"; 3 -> "☁️ Cloudy"; 45, 48 -> "🌫️ Fog"
            in 51..57 -> "🌦️ Drizzle"; in 61..67 -> "🌧️ Rain"; in 71..77 -> "❄️ Snow"; in 80..82 -> "🌧️ Showers"
            in 95..99 -> "⛈️ Thunderstorm"; else -> "🌡️"
        }
        return String.format(Locale.US, "%s  %.1f°C · humidity %d%% · wind %.0f km/h · rain %.1f mm",
            sky, o.optDouble("temperature_2m"), o.optInt("relative_humidity_2m"), o.optDouble("wind_speed_10m"), o.optDouble("precipitation"))
    }

    fun elevation(p: Pt): Double? = try {
        JSONObject(get(String.format(Locale.US, "https://api.open-meteo.com/v1/elevation?latitude=%.5f&longitude=%.5f", p.lat, p.lng)))
            .getJSONArray("elevation").getDouble(0)
    } catch (_: Exception) { null }
}
