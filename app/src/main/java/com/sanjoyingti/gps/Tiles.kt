package com.sanjoyingti.gps

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.modules.SqlTileWriter
import org.osmdroid.tileprovider.tilesource.ITileSource
import org.osmdroid.tileprovider.tilesource.OnlineTileSourceBase
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.tileprovider.tilesource.TileSourcePolicy
import org.osmdroid.util.MapTileIndex
import java.io.File

/** Tile server with {z} {x} {y} {s} {k} placeholders ({k} = API key). */
class TemplateTileSource(
    name: String,
    maxZoom: Int,
    private val template: String,
    private val servers: List<String> = listOf(""),
    ext: String = ".png",
    copyright: String,
    bulkAllowed: Boolean,
    private val key: String = "",
    tileSize: Int = 256
) : OnlineTileSourceBase(
    name, 0, maxZoom, tileSize, ext, arrayOf(template), copyright,
    TileSourcePolicy(2, if (bulkAllowed) TileSourcePolicy.FLAG_USER_AGENT_MEANINGFUL
    else TileSourcePolicy.FLAG_NO_BULK or TileSourcePolicy.FLAG_USER_AGENT_MEANINGFUL)
) {
    private var n = 0
    override fun getTileURLString(index: Long): String {
        val s = servers[(n++ and 0x7fffffff) % servers.size]
        return template
            .replace("{s}", s)
            .replace("{z}", MapTileIndex.getZoom(index).toString())
            .replace("{x}", MapTileIndex.getX(index).toString())
            .replace("{y}", MapTileIndex.getY(index).toString())
            .replace("{k}", key)
    }
}

private const val ESRI = "https://server.arcgisonline.com/ArcGIS/rest/services"
private const val MT = "https://api.maptiler.com/maps"

/**
 * Map styles. [download] = the provider allows saving whole areas for offline use.
 * Every style is also kept automatically on the phone for the areas you look at.
 */
enum class MapSource(val label: String, val download: Boolean, val needsKey: Boolean = false, val maxDl: Int = 17) {
    SATELLITE("🛰️ Satellite (sharp)", false),
    HYBRID("🌍 Hybrid (satellite + names)", false),
    STREET("🗺️ Street (OpenStreetMap)", false),
    DETAILED("🏙️ Detailed streets", false),
    TERRAIN("⛰️ Terrain", false),
    TOPO("📈 Topo (contour lines)", false),
    SENTINEL("🌐 Free satellite (downloadable)", true, maxDl = 14),
    MT_SATELLITE("🛰️ MapTiler satellite (downloadable)", true, true, 18),
    MT_HYBRID("🌍 MapTiler hybrid (downloadable)", true, true, 18),
    MT_STREETS("🗺️ MapTiler streets (downloadable)", true, true, 18),
    MT_TOPO("📈 MapTiler topo (downloadable)", true, true, 17);

    fun base(): ITileSource {
        val k = Store.mapTilerKey.value.trim()
        return when (this) {
            SATELLITE, HYBRID -> TemplateTileSource("EsriImagery", 19, "$ESRI/World_Imagery/MapServer/tile/{z}/{y}/{x}",
                ext = ".jpg", copyright = "© Esri, Maxar, Earthstar Geographics", bulkAllowed = false)
            STREET -> TileSourceFactory.MAPNIK
            DETAILED -> TemplateTileSource("EsriStreet", 19, "$ESRI/World_Street_Map/MapServer/tile/{z}/{y}/{x}",
                copyright = "© Esri, OpenStreetMap contributors", bulkAllowed = false)
            TERRAIN -> TemplateTileSource("EsriTopo", 19, "$ESRI/World_Topo_Map/MapServer/tile/{z}/{y}/{x}",
                copyright = "© Esri", bulkAllowed = false)
            TOPO -> TemplateTileSource("OpenTopoMap", 17, "https://{s}.tile.opentopomap.org/{z}/{x}/{y}.png",
                servers = listOf("a", "b", "c"), copyright = "© OpenStreetMap, SRTM · OpenTopoMap (CC-BY-SA)", bulkAllowed = false)
            SENTINEL -> TemplateTileSource("S2cloudless2020", 17,
                "https://tiles.maps.eox.at/wmts/1.0.0/s2cloudless-2020_3857/default/g/{z}/{y}/{x}.jpg",
                ext = ".jpg", copyright = "Sentinel-2 cloudless by EOX (Copernicus data)", bulkAllowed = true)
            MT_SATELLITE -> TemplateTileSource("MTsat", 20, "$MT/satellite/256/{z}/{x}/{y}.jpg?key={k}", ext = ".jpg",
                copyright = "© MapTiler © OpenStreetMap", bulkAllowed = true, key = k)
            MT_HYBRID -> TemplateTileSource("MThybrid", 20, "$MT/hybrid/256/{z}/{x}/{y}.jpg?key={k}", ext = ".jpg",
                copyright = "© MapTiler © OpenStreetMap", bulkAllowed = true, key = k)
            MT_STREETS -> TemplateTileSource("MTstreets", 20, "$MT/streets-v2/256/{z}/{x}/{y}.png?key={k}",
                copyright = "© MapTiler © OpenStreetMap", bulkAllowed = true, key = k)
            MT_TOPO -> TemplateTileSource("MTtopo", 20, "$MT/topo-v2/256/{z}/{x}/{y}.png?key={k}",
                copyright = "© MapTiler © OpenStreetMap", bulkAllowed = true, key = k)
        }
    }

    /** Road and place-name layers drawn over the satellite for hybrid. */
    fun labels(): List<ITileSource> = if (this == HYBRID) listOf(
        TemplateTileSource("EsriTransport", 19, "$ESRI/Reference/World_Transportation/MapServer/tile/{z}/{y}/{x}",
            copyright = "© Esri", bulkAllowed = false),
        TemplateTileSource("EsriPlaces", 19, "$ESRI/Reference/World_Boundaries_and_Places/MapServer/tile/{z}/{y}/{x}",
            copyright = "© Esri", bulkAllowed = false)
    ) else emptyList()

    val attribution: String get() = (base() as? OnlineTileSourceBase)?.copyrightNotice ?: "© OpenStreetMap contributors"

    companion object {
        fun current(): MapSource = runCatching { valueOf(Store.mapSource.value) }.getOrDefault(SATELLITE)
    }
}

/** Where map tiles live on the phone. No storage permission needed. */
object Tiles {
    fun setup(ctx: Context) {
        val c = Configuration.getInstance()
        c.load(ctx, ctx.getSharedPreferences("osmdroid", Context.MODE_PRIVATE))
        c.userAgentValue = "SanjoyIngtiOfflineGPS/1.0 (${ctx.packageName})"
        val base = File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "osmdroid").apply { mkdirs() }
        c.osmdroidBasePath = base
        c.osmdroidTileCache = File(base, "tiles").apply { mkdirs() }
        applyCacheSize()
        c.tileDownloadThreads = 4.toShort()
        c.tileFileSystemThreads = 4.toShort()
        c.expirationExtendedDuration = 365L * 24 * 3600 * 1000   // keep tiles for a year
    }

    fun applyCacheSize() {
        val c = Configuration.getInstance()
        val max = Store.cacheMb.value.toLong() * 1024 * 1024
        c.tileFileSystemCacheMaxBytes = max
        c.tileFileSystemCacheTrimBytes = (max * 0.9).toLong()
    }

    fun cacheBytes(): Long {
        val dir = Configuration.getInstance().osmdroidTileCache ?: return 0
        return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    fun clearCache(): Boolean = try {
        val w = SqlTileWriter()
        val ok = w.purgeCache()
        w.onDetach()
        ok
    } catch (_: Exception) { false }

    // ---------- Imported offline map files (.mbtiles .sqlite .zip .gemf) ----------

    val importExts = listOf("mbtiles", "sqlite", "zip", "gemf")

    fun importedFiles(): List<File> =
        Configuration.getInstance().osmdroidBasePath?.listFiles()
            ?.filter { f -> f.isFile && importExts.any { f.name.endsWith(".$it", true) } }
            ?.sortedBy { it.name } ?: emptyList()

    /** Copies a map file into the app. Returns the file name or throws. */
    fun importFile(ctx: Context, uri: Uri): String {
        var name = "map_${System.currentTimeMillis()}.mbtiles"
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0)?.let { name = it }
        }
        if (importExts.none { name.endsWith(".$it", true) }) throw Exception("Choose a .mbtiles, .sqlite, .zip or .gemf map file")
        val out = File(Configuration.getInstance().osmdroidBasePath, name.replace(Regex("[^A-Za-z0-9._-]"), "_"))
        ctx.contentResolver.openInputStream(uri)?.use { input -> out.outputStream().use { input.copyTo(it, 1 shl 16) } }
            ?: throw Exception("Can't read file")
        return out.name
    }
}
