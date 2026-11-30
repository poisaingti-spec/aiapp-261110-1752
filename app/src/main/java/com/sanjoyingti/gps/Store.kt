package com.sanjoyingti.gps

import android.content.Context
import android.net.Uri
import android.util.Xml
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

data class SavedPlace(
    val id: Long,
    val name: String,
    val note: String = "",
    val category: String = "General",
    val lat: Double,
    val lng: Double,
    val alt: Double? = null,
    val acc: Float? = null,
    val time: Long = System.currentTimeMillis(),
    val photo: String? = null,
    val alert: Boolean = false
) {
    val pt get() = Pt(lat, lng)

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id); put("name", name); put("note", note); put("category", category)
        put("lat", lat); put("lng", lng)
        alt?.let { put("alt", it) }; acc?.let { put("acc", it.toDouble()) }
        put("time", time); photo?.let { put("photo", it) }; put("alert", alert)
    }

    companion object {
        fun from(o: JSONObject) = SavedPlace(
            id = o.optLong("id", System.nanoTime()),
            name = o.optString("name", "Place"),
            note = o.optString("note", ""),
            category = o.optString("category", "General"),
            lat = o.getDouble("lat"), lng = o.getDouble("lng"),
            alt = if (o.has("alt")) o.optDouble("alt") else null,
            acc = if (o.has("acc")) o.optDouble("acc").toFloat() else null,
            time = o.optLong("time", System.currentTimeMillis()),
            photo = if (o.has("photo")) o.optString("photo") else null,
            alert = o.optBoolean("alert", false)
        )
    }
}

data class TrackPt(val lat: Double, val lng: Double, val alt: Double?, val time: Long) {
    val pt get() = Pt(lat, lng)
}

data class Track(val id: Long, val name: String, val points: List<TrackPt>) {
    val length get() = Geo.pathLength(points.map { it.pt })
    val duration get() = if (points.size < 2) 0L else (points.last().time - points.first().time) / 1000
    val climb: Double
        get() {
            var up = 0.0
            val alts = points.mapNotNull { it.alt }
            for (i in 1 until alts.size) if (alts[i] > alts[i - 1]) up += alts[i] - alts[i - 1]
            return up
        }
}

data class OfflineArea(
    val name: String, val north: Double, val south: Double, val east: Double, val west: Double,
    val zMin: Int, val zMax: Int, val source: String, val tiles: Int, val time: Long
)

val CATEGORIES = listOf("General", "Home", "Work", "Land / Plot", "Shop", "Temple / Church", "Hospital", "School",
    "Water", "Viewpoint", "Parking", "Friend", "Other")

/** Everything saved on the phone. Plain JSON files: no internet, no account. */
object Store {
    private lateinit var dir: File
    private lateinit var app: Context

    val places = mutableStateListOf<SavedPlace>()
    val tracks = mutableStateListOf<Track>()
    val areas = mutableStateListOf<OfflineArea>()

    // Settings
    val mapTilerKey = mutableStateOf("")
    val mapSource = mutableStateOf("SATELLITE")
    val coordFormat = mutableStateOf(CoordFormat.DECIMAL)
    val sosContacts = mutableStateOf("")
    val geofenceRadius = mutableStateOf(100)
    val cacheMb = mutableStateOf(2048)
    val stampAddress = mutableStateOf(true)
    val searchCache = mutableStateListOf<SavedPlace>()

    fun init(ctx: Context) {
        if (::app.isInitialized) return
        app = ctx.applicationContext
        dir = File(app.filesDir, "data").apply { mkdirs() }
        val sp = prefs()
        mapTilerKey.value = sp.getString("maptiler", "") ?: ""
        mapSource.value = sp.getString("source", "SATELLITE") ?: "SATELLITE"
        coordFormat.value = runCatching { CoordFormat.valueOf(sp.getString("fmt", "DECIMAL")!!) }.getOrDefault(CoordFormat.DECIMAL)
        sosContacts.value = sp.getString("sos", "") ?: ""
        geofenceRadius.value = sp.getInt("gfr", 100)
        cacheMb.value = sp.getInt("cacheMb", 2048)
        stampAddress.value = sp.getBoolean("stampAddr", true)
        places.clear(); places.addAll(readList("places.json").map { SavedPlace.from(it) })
        searchCache.clear(); searchCache.addAll(readList("search_cache.json").map { SavedPlace.from(it) })
        areas.clear()
        readList("areas.json").forEach { o ->
            areas += OfflineArea(o.optString("name"), o.optDouble("n"), o.optDouble("s"), o.optDouble("e"), o.optDouble("w"),
                o.optInt("zmin"), o.optInt("zmax"), o.optString("src"), o.optInt("tiles"), o.optLong("time"))
        }
        loadTracks()
    }

    fun prefs() = app.getSharedPreferences("settings", Context.MODE_PRIVATE)

    fun saveSettings() {
        prefs().edit()
            .putString("maptiler", mapTilerKey.value.trim())
            .putString("source", mapSource.value)
            .putString("fmt", coordFormat.value.name)
            .putString("sos", sosContacts.value)
            .putInt("gfr", geofenceRadius.value)
            .putInt("cacheMb", cacheMb.value)
            .putBoolean("stampAddr", stampAddress.value)
            .apply()
    }

    private fun readList(name: String): List<JSONObject> = try {
        val f = File(dir, name)
        if (!f.exists()) emptyList() else {
            val a = JSONArray(f.readText())
            (0 until a.length()).mapNotNull { a.optJSONObject(it) }
        }
    } catch (_: Exception) { emptyList() }

    private fun writeList(name: String, items: List<JSONObject>) {
        val a = JSONArray(); items.forEach { a.put(it) }
        val tmp = File(dir, "$name.tmp")
        tmp.writeText(a.toString())
        tmp.renameTo(File(dir, name))
    }

    // ---------- Places ----------

    fun addPlace(p: SavedPlace) { places.add(0, p); savePlaces() }

    fun updatePlace(p: SavedPlace) {
        val i = places.indexOfFirst { it.id == p.id }
        if (i >= 0) places[i] = p else places.add(0, p)
        savePlaces()
    }

    fun deletePlace(id: Long) { places.removeAll { it.id == id }; savePlaces() }

    private fun savePlaces() = writeList("places.json", places.map { it.toJson() })

    fun newId() = System.currentTimeMillis() * 1000 + (Math.random() * 999).toLong()

    fun cacheSearchResults(list: List<SavedPlace>) {
        for (p in list) {
            if (searchCache.none { kotlin.math.abs(it.lat - p.lat) < 1e-4 && kotlin.math.abs(it.lng - p.lng) < 1e-4 }) searchCache.add(0, p)
        }
        while (searchCache.size > 3000) searchCache.removeAt(searchCache.size - 1)
        writeList("search_cache.json", searchCache.map { it.toJson() })
    }

    // ---------- Offline areas ----------

    fun addArea(a: OfflineArea) {
        areas.add(0, a); saveAreas()
    }

    fun removeArea(a: OfflineArea) { areas.remove(a); saveAreas() }

    fun clearAreas() { areas.clear(); saveAreas() }

    private fun saveAreas() = writeList("areas.json", areas.map { a ->
        JSONObject().put("name", a.name).put("n", a.north).put("s", a.south).put("e", a.east).put("w", a.west)
            .put("zmin", a.zMin).put("zmax", a.zMax).put("src", a.source).put("tiles", a.tiles).put("time", a.time)
    })

    // ---------- Tracks ----------

    private fun trackDir() = File(dir, "tracks").apply { mkdirs() }

    private fun loadTracks() {
        tracks.clear()
        trackDir().listFiles()?.sortedByDescending { it.name }?.forEach { f ->
            runCatching { tracks += readTrack(f) }
        }
    }

    private fun readTrack(f: File): Track {
        val o = JSONObject(f.readText())
        val a = o.getJSONArray("pts")
        val pts = (0 until a.length()).map {
            val p = a.getJSONArray(it)
            TrackPt(p.getDouble(0), p.getDouble(1), if (p.isNull(2)) null else p.getDouble(2), p.getLong(3))
        }
        return Track(o.getLong("id"), o.optString("name", "Track"), pts)
    }

    fun saveTrack(t: Track) {
        val a = JSONArray()
        t.points.forEach { p ->
            a.put(JSONArray().put(p.lat).put(p.lng).put(p.alt ?: JSONObject.NULL).put(p.time))
        }
        File(trackDir(), "${t.id}.json").writeText(JSONObject().put("id", t.id).put("name", t.name).put("pts", a).toString())
        val i = tracks.indexOfFirst { it.id == t.id }
        if (i >= 0) tracks[i] = t else tracks.add(0, t)
    }

    fun deleteTrack(id: Long) {
        File(trackDir(), "$id.json").delete()
        tracks.removeAll { it.id == id }
    }

    /** Reloads tracks written by the background recorder. */
    fun refreshTracks() = loadTracks()

    // ---------- Export / import ----------

    private fun iso(t: Long): String = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
        .apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(t))

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    fun toGpx(ps: List<SavedPlace>, ts: List<Track>): String = buildString {
        append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        append("<gpx version=\"1.1\" creator=\"Sanjoy Ingti Offline GPS/Geotag\" xmlns=\"http://www.topografix.com/GPX/1/1\">\n")
        for (p in ps) {
            append(String.format(Locale.US, "  <wpt lat=\"%.7f\" lon=\"%.7f\">", p.lat, p.lng))
            p.alt?.let { append(String.format(Locale.US, "<ele>%.1f</ele>", it)) }
            append("<time>${iso(p.time)}</time><name>${esc(p.name)}</name>")
            if (p.note.isNotBlank()) append("<desc>${esc(p.note)}</desc>")
            append("<type>${esc(p.category)}</type></wpt>\n")
        }
        for (t in ts) {
            append("  <trk><name>${esc(t.name)}</name><trkseg>\n")
            for (p in t.points) {
                append(String.format(Locale.US, "    <trkpt lat=\"%.7f\" lon=\"%.7f\">", p.lat, p.lng))
                p.alt?.let { append(String.format(Locale.US, "<ele>%.1f</ele>", it)) }
                append("<time>${iso(p.time)}</time></trkpt>\n")
            }
            append("  </trkseg></trk>\n")
        }
        append("</gpx>\n")
    }

    fun toKml(ps: List<SavedPlace>, ts: List<Track>): String = buildString {
        append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<kml xmlns=\"http://www.opengis.net/kml/2.2\"><Document>\n")
        append("<name>Sanjoy Ingti Offline GPS</name>\n")
        for (p in ps) {
            append("<Placemark><name>${esc(p.name)}</name><description>${esc(p.category + if (p.note.isBlank()) "" else " — " + p.note)}</description>")
            append(String.format(Locale.US, "<Point><coordinates>%.7f,%.7f,%.1f</coordinates></Point></Placemark>\n", p.lng, p.lat, p.alt ?: 0.0))
        }
        for (t in ts) {
            append("<Placemark><name>${esc(t.name)}</name><LineString><coordinates>")
            t.points.forEach { append(String.format(Locale.US, "%.7f,%.7f,%.1f ", it.lng, it.lat, it.alt ?: 0.0)) }
            append("</coordinates></LineString></Placemark>\n")
        }
        append("</Document></kml>\n")
    }

    fun toCsv(ps: List<SavedPlace>): String = buildString {
        append("name,latitude,longitude,altitude,accuracy,category,note,time\n")
        fun q(s: String) = "\"" + s.replace("\"", "\"\"") + "\""
        for (p in ps) {
            append(listOf(q(p.name), String.format(Locale.US, "%.7f", p.lat), String.format(Locale.US, "%.7f", p.lng),
                p.alt?.let { String.format(Locale.US, "%.1f", it) } ?: "", p.acc?.toString() ?: "",
                q(p.category), q(p.note), iso(p.time)).joinToString(","))
            append("\n")
        }
    }

    /** Full backup of places + tracks + offline area list. */
    fun backupJson(): String = JSONObject()
        .put("app", "SanjoyIngtiGPS").put("version", 1)
        .put("places", JSONArray().apply { places.forEach { put(it.toJson()) } })
        .put("tracks", JSONArray().apply {
            tracks.forEach { t -> put(JSONObject(File(trackDir(), "${t.id}.json").takeIf { it.exists() }?.readText() ?: "{}")) }
        })
        .toString()

    /** Imports GPX, KML, CSV or a backup file. Returns how many places/tracks were added. */
    fun importFrom(ctx: Context, uri: Uri): Int {
        val text = ctx.contentResolver.openInputStream(uri)?.use { it.bufferedReader().readText() } ?: return 0
        val t = text.trimStart()
        var n = 0
        when {
            t.startsWith("{") -> {
                val o = JSONObject(t)
                o.optJSONArray("places")?.let { a ->
                    for (i in 0 until a.length()) {
                        val p = SavedPlace.from(a.getJSONObject(i))
                        if (places.none { it.id == p.id }) { places.add(p); n++ }
                    }
                }
                o.optJSONArray("tracks")?.let { a ->
                    for (i in 0 until a.length()) {
                        val to = a.optJSONObject(i) ?: continue
                        if (!to.has("id")) continue
                        File(trackDir(), "${to.getLong("id")}.json").writeText(to.toString()); n++
                    }
                    loadTracks()
                }
            }
            t.contains("<gpx", true) || t.contains("<kml", true) -> n += importXml(text)
            else -> n += importCsv(text)
        }
        places.sortByDescending { it.time }
        savePlaces()
        return n
    }

    private fun importXml(text: String): Int {
        val p = Xml.newPullParser()
        p.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        p.setInput(text.reader())
        var n = 0
        var inWpt = false; var inPlacemark = false; var inTrk = false
        var lat = 0.0; var lng = 0.0; var name = ""; var desc = ""; var ele: Double? = null; var type = "General"
        var coords = ""
        val trkPts = ArrayList<TrackPt>()
        var tag = ""
        var ev = p.eventType
        while (ev != XmlPullParser.END_DOCUMENT) {
            when (ev) {
                XmlPullParser.START_TAG -> {
                    tag = p.name.substringAfter(':').lowercase()
                    when (tag) {
                        "wpt" -> {
                            inWpt = true; name = ""; desc = ""; ele = null; type = "General"
                            lat = p.getAttributeValue(null, "lat")?.toDoubleOrNull() ?: 0.0
                            lng = p.getAttributeValue(null, "lon")?.toDoubleOrNull() ?: 0.0
                        }
                        "trk" -> { inTrk = true; name = ""; trkPts.clear() }
                        "trkpt" -> {
                            val la = p.getAttributeValue(null, "lat")?.toDoubleOrNull()
                            val lo = p.getAttributeValue(null, "lon")?.toDoubleOrNull()
                            if (la != null && lo != null) trkPts += TrackPt(la, lo, null, System.currentTimeMillis())
                        }
                        "placemark" -> { inPlacemark = true; name = ""; desc = ""; coords = "" }
                    }
                }
                XmlPullParser.TEXT -> {
                    val s = p.text ?: ""
                    if (s.isNotBlank()) when (tag) {
                        "name" -> if (name.isEmpty()) name = s.trim()
                        "desc", "description" -> desc = s.trim()
                        "type" -> type = s.trim()
                        "ele" -> {
                            val e = s.trim().toDoubleOrNull()
                            if (inWpt) ele = e
                            else if (inTrk && trkPts.isNotEmpty()) trkPts[trkPts.size - 1] = trkPts.last().copy(alt = e)
                        }
                        "coordinates" -> coords += " " + s
                    }
                }
                XmlPullParser.END_TAG -> {
                    when (p.name.substringAfter(':').lowercase()) {
                        "wpt" -> {
                            inWpt = false
                            places.add(SavedPlace(newId(), name.ifBlank { "Imported place" }, desc, type, lat, lng, ele)); n++
                        }
                        "trk" -> {
                            inTrk = false
                            if (trkPts.size > 1) { saveTrack(Track(newId(), name.ifBlank { "Imported track" }, trkPts.toList())); n++ }
                        }
                        "placemark" -> {
                            inPlacemark = false
                            val pts = coords.trim().split(Regex("\\s+")).mapNotNull {
                                val c = it.split(",")
                                val lo = c.getOrNull(0)?.toDoubleOrNull(); val la = c.getOrNull(1)?.toDoubleOrNull()
                                if (la != null && lo != null) TrackPt(la, lo, c.getOrNull(2)?.toDoubleOrNull(), System.currentTimeMillis()) else null
                            }
                            if (pts.size == 1) {
                                places.add(SavedPlace(newId(), name.ifBlank { "Imported place" }, desc, "General", pts[0].lat, pts[0].lng, pts[0].alt)); n++
                            } else if (pts.size > 1) {
                                saveTrack(Track(newId(), name.ifBlank { "Imported track" }, pts)); n++
                            }
                        }
                    }
                    tag = ""
                }
            }
            ev = p.next()
        }
        return n
    }

    private fun importCsv(text: String): Int {
        val lines = text.lines().filter { it.isNotBlank() }
        if (lines.isEmpty()) return 0
        fun split(l: String): List<String> {
            val out = ArrayList<String>(); val sb = StringBuilder(); var q = false; var i = 0
            while (i < l.length) {
                val c = l[i]
                when {
                    c == '"' && q && i + 1 < l.length && l[i + 1] == '"' -> { sb.append('"'); i++ }
                    c == '"' -> q = !q
                    c == ',' && !q -> { out += sb.toString(); sb.clear() }
                    else -> sb.append(c)
                }
                i++
            }
            out += sb.toString(); return out
        }
        val head = split(lines[0]).map { it.trim().lowercase() }
        val hasHead = head.any { it.startsWith("lat") }
        val iName = if (hasHead) head.indexOfFirst { it == "name" || it == "title" } else 0
        val iLat = if (hasHead) head.indexOfFirst { it.startsWith("lat") } else 1
        val iLng = if (hasHead) head.indexOfFirst { it.startsWith("lon") || it.startsWith("lng") } else 2
        val iAlt = if (hasHead) head.indexOfFirst { it.startsWith("alt") || it.startsWith("ele") } else -1
        val iCat = if (hasHead) head.indexOf("category") else -1
        val iNote = if (hasHead) head.indexOfFirst { it == "note" || it == "description" } else -1
        var n = 0
        for (l in lines.drop(if (hasHead) 1 else 0)) {
            val c = split(l)
            val la = c.getOrNull(iLat)?.trim()?.toDoubleOrNull() ?: continue
            val lo = c.getOrNull(iLng)?.trim()?.toDoubleOrNull() ?: continue
            places.add(SavedPlace(newId(), c.getOrNull(iName)?.ifBlank { null } ?: "Imported place",
                c.getOrNull(iNote) ?: "", c.getOrNull(iCat)?.ifBlank { null } ?: "General", la, lo,
                c.getOrNull(iAlt)?.toDoubleOrNull()))
            n++
        }
        return n
    }
}
