package com.sanjoyingti.gps

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Emergency SMS with exact coordinates — needs only mobile signal, no internet. */
object Sos {
    fun message(): String {
        val f = GpsEngine.state.value.fix
        val p = GpsEngine.best()
        return if (p == null) "🆘 SOS! I need help. My GPS has no fix yet — please call me."
        else buildString {
            append("🆘 SOS! I need help.\nMy location: ").append(Coords.decimal(p.lat, p.lng))
            f?.takeIf { it.hasAccuracy() }?.let { append(String.format(Locale.US, " (±%.0f m)", it.accuracy)) }
            append("\nPlus Code: ").append(Coords.plusCode(p.lat, p.lng))
            append("\n").append(Coords.mapsLink(p.lat, p.lng))
            append("\nTime: ").append(SimpleDateFormat("dd MMM yyyy hh:mm a", Locale.US).format(Date()))
        }
    }

    fun send(ctx: Context) {
        val nums = Store.sosContacts.value.split(',', ';', '\n').map { it.trim() }.filter { it.isNotBlank() }
        val i = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + nums.joinToString(";")))
            .putExtra("sms_body", message())
        try { ctx.startActivity(i) } catch (_: Exception) { shareText(ctx, message()) }
        if (nums.isEmpty()) toast(ctx, "Tip: add SOS numbers in Tools")
    }
}

@Composable
fun ToolsScreen() {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        BrandHeader(compact = true)
        Column(Modifier.padding(12.dp)) {
            ReceiverSection()
            TrackSection()
            AlertsSection()
            SosSection()
            OfflineMapsSection()
            SettingsSection()
            BackupSection()
            UpdateSection()
            About()
        }
    }
}

@Composable
private fun ReceiverSection() {
    val ctx = LocalContext.current
    val ext by ExternalGnss.state
    var devices by remember { mutableStateOf<List<android.bluetooth.BluetoothDevice>>(emptyList()) }
    val n0 = remember { ExternalGnss.loadNtrip() }
    var host by remember { mutableStateOf(n0.host) }
    var port by remember { mutableStateOf(n0.port.toString()) }
    var mount by remember { mutableStateOf(n0.mount) }
    var user by remember { mutableStateOf(n0.user) }
    var pass by remember { mutableStateOf(n0.pass) }
    fun btAllowed() = android.os.Build.VERSION.SDK_INT < 31 ||
        androidx.core.content.ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.BLUETOOTH_CONNECT) ==
        android.content.pm.PackageManager.PERMISSION_GRANTED
    val perm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) devices = ExternalGnss.pairedDevices() else toast(ctx, "Bluetooth permission needed")
    }
    SectionTitle("🎯 High-precision receiver (RTK, ±2 cm)")
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Text("A phone's own GPS can't reach centimetres. For survey-grade precision, pair an RTK GPS receiver " +
                "(e.g. ArduSimple, Emlid Reach, Bad Elf) in phone Bluetooth settings, then connect it here.", fontSize = 12.sp, color = Color.Gray)
            Text("Status: " + ext.status + (ext.device?.let { " ($it)" } ?: ""), fontWeight = FontWeight.Medium,
                color = if (ext.quality == 4) GoodGreen else Navy2, modifier = Modifier.padding(top = 4.dp))
            if (ext.connected) {
                Text(ExternalGnss.summary(), fontSize = 13.sp)
                OutlinedButton({ ExternalGnss.disconnect() }) { Text("Disconnect") }
            } else {
                OutlinedButton({
                    if (btAllowed()) {
                        devices = ExternalGnss.pairedDevices()
                        if (devices.isEmpty()) toast(ctx, "No paired devices — pair the receiver in Bluetooth settings first")
                    } else perm.launch(android.Manifest.permission.BLUETOOTH_CONNECT)
                }) { Text("🔵 Choose paired receiver") }
                devices.forEach { d ->
                    TextButton({ ExternalGnss.connect(d); devices = emptyList() }) { Text("Connect: " + ExternalGnss.deviceName(d)) }
                }
            }
            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            Text("RTK corrections (NTRIP)", fontWeight = FontWeight.Medium)
            Text("Needs internet. Free option: rtk2go.com (user = your email, password = none). Or your state's CORS / a paid service.",
                fontSize = 12.sp, color = Color.Gray)
            OutlinedTextField(host, { host = it }, label = { Text("Caster host") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Row {
                OutlinedTextField(port, { port = it }, label = { Text("Port") }, singleLine = true, modifier = Modifier.weight(1f))
                OutlinedTextField(mount, { mount = it }, label = { Text("Mountpoint") }, singleLine = true, modifier = Modifier.weight(2f).padding(start = 6.dp))
            }
            Row {
                OutlinedTextField(user, { user = it }, label = { Text("User") }, singleLine = true, modifier = Modifier.weight(1f))
                OutlinedTextField(pass, { pass = it }, label = { Text("Password") }, singleLine = true, modifier = Modifier.weight(1f).padding(start = 6.dp))
            }
            Text("Corrections: " + ext.ntrip + if (ext.ntripBytes > 0) String.format(Locale.US, " · %.1f KB", ext.ntripBytes / 1024.0) else "",
                fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button({
                    val n = ExternalGnss.Ntrip(host, port.toIntOrNull() ?: 2101, mount, user, pass)
                    ExternalGnss.saveNtrip(n)
                    if (!ext.connected) toast(ctx, "Connect the receiver first")
                    else ExternalGnss.startNtrip(n)
                }) { Text("▶ Start corrections") }
                OutlinedButton({ ExternalGnss.stopNtrip() }) { Text("Stop") }
            }
        }
    }
}

@Composable
private fun TrackSection() {
    val ctx = LocalContext.current
    val rec by TrackingService.recording
    val live by TrackingService.live
    var name by remember { mutableStateOf("") }
    var profile by remember { mutableStateOf<Long?>(null) }
    var tick by remember { mutableLongStateOf(0L) }
    LaunchedEffect(rec) { while (rec) { delay(1000); tick++ } }
    val shareGpx = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/gpx+xml")) { uri ->
        val t = Store.tracks.firstOrNull { it.id == profileExport }
        if (uri != null && t != null) {
            try { ctx.contentResolver.openOutputStream(uri)?.use { it.write(Store.toGpx(emptyList(), listOf(t)).toByteArray()) }; toast(ctx, "Exported ✅") }
            catch (_: Exception) { toast(ctx, "Export failed") }
        }
    }
    SectionTitle("🛤️ Track recorder")
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            if (rec) {
                val dur = if (live.isEmpty()) 0L else (System.currentTimeMillis() - live.first().time) / 1000
                Text("🔴 Recording “${TrackingService.trackName}”", fontWeight = FontWeight.Bold, color = Color(0xFFC62828))
                Text("${Geo.formatDist(Geo.pathLength(live.map { it.pt }))} · ${Geo.formatTime(dur + tick * 0)} · ${live.size} points")
                Text("Keeps recording with the screen off. No internet needed.", fontSize = 12.sp, color = Color.Gray)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button({
                        val t = TrackingService.stopRecording(ctx)
                        toast(ctx, if (t != null) "Track saved" else "Too short to save")
                    }, colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFC62828))) { Text("⏹ Stop & save") }
                    OutlinedButton({ Nav.mapTrack.value = null; Nav.tab.value = Tab.MAP }) { Text("🗺️ View") }
                    OutlinedButton({
                        live.firstOrNull()?.let { Nav.guideTo(SavedPlace(0, "Start point", lat = it.lat, lng = it.lng)) }
                    }) { Text("↩ Back to start") }
                }
            } else {
                OutlinedTextField(name, { name = it }, label = { Text("Track name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Button({
                    TrackingService.startRecording(ctx, name.ifBlank {
                        "Track " + SimpleDateFormat("dd MMM hh:mm a", Locale.US).format(Date())
                    })
                    name = ""
                }, Modifier.padding(top = 6.dp)) { Text("⏺ Start recording") }
            }
        }
    }
    Store.tracks.forEach { t ->
        Card(Modifier.fillMaxWidth().padding(top = 6.dp)) {
            Column(Modifier.padding(10.dp)) {
                Text(t.name, fontWeight = FontWeight.Bold)
                Text("${Geo.formatDist(t.length)} · ${Geo.formatTime(t.duration)} · climb ${t.climb.toInt()} m · ${t.points.size} pts",
                    fontSize = 12.sp, color = Color.Gray)
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(top = 4.dp)) {
                    Pill("🗺️ Map", true) { Nav.mapTrack.value = t; Nav.tab.value = Tab.MAP }
                    Pill("↩ Back to start") { t.points.firstOrNull()?.let { Nav.guideTo(SavedPlace(0, "Start of ${t.name}", lat = it.lat, lng = it.lng)) } }
                    Pill("🏁 To end") { t.points.lastOrNull()?.let { Nav.guideTo(SavedPlace(0, "End of ${t.name}", lat = it.lat, lng = it.lng)) } }
                    Pill("⛰️ Profile") { profile = if (profile == t.id) null else t.id }
                    Pill("📤 GPX") { profileExport = t.id; shareGpx.launch(t.name.replace(Regex("[^A-Za-z0-9_-]"), "_") + ".gpx") }
                    Pill("🗑️", color = Color(0xFFC62828)) { Store.deleteTrack(t.id); if (Nav.mapTrack.value?.id == t.id) Nav.mapTrack.value = null }
                }
                if (profile == t.id) ElevationProfile(t)
            }
        }
    }
}

private var profileExport = 0L

@Composable
private fun ElevationProfile(t: Track) {
    val pts = t.points.filter { it.alt != null }
    if (pts.size < 2) { Text("No altitude data in this track", fontSize = 12.sp, color = Color.Gray); return }
    val dists = ArrayList<Double>(); var acc = 0.0
    for (i in pts.indices) { if (i > 0) acc += Geo.dist(pts[i - 1].pt, pts[i].pt); dists += acc }
    val alts = pts.map { it.alt!! }
    val lo = alts.min(); val hi = alts.max()
    Text(String.format(Locale.US, "Altitude %.0f – %.0f m over %s", lo, hi, Geo.formatDist(acc)), fontSize = 12.sp)
    Canvas(Modifier.fillMaxWidth().height(120.dp).background(Color(0xFFF1F8E9))) {
        val span = (hi - lo).coerceAtLeast(1.0)
        val total = acc.coerceAtLeast(1.0)
        val path = Path()
        pts.indices.forEach { i ->
            val x = (dists[i] / total * size.width).toFloat()
            val y = (size.height - (alts[i] - lo) / span * size.height * 0.9 - size.height * 0.05).toFloat()
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(path, GoodGreen, style = Stroke(width = 4f))
        drawLine(Color.Gray, Offset(0f, size.height - 1), Offset(size.width, size.height - 1))
    }
}

@Composable
private fun AlertsSection() {
    val ctx = LocalContext.current
    val on by TrackingService.geofencing
    var radius by Store.geofenceRadius
    SectionTitle("🔔 Place alerts (geofence)")
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Notify when I reach or leave places marked 🔔", Modifier.weight(1f))
                Switch(on, { v -> TrackingService.geofencing.value = v; TrackingService.update(ctx) })
            }
            Text("Places with alert: ${Store.places.count { it.alert }} (turn on per place in Saved)", fontSize = 12.sp, color = Color.Gray)
            Text("Radius: $radius m")
            Slider(radius.toFloat(), { radius = it.toInt() }, valueRange = 20f..1000f, onValueChangeFinished = { Store.saveSettings() })
        }
    }
}

@Composable
private fun SosSection() {
    val ctx = LocalContext.current
    var nums by Store.sosContacts
    SectionTitle("🆘 Emergency")
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            OutlinedTextField(nums, { nums = it; Store.saveSettings() }, label = { Text("SOS phone numbers (comma separated)") },
                modifier = Modifier.fillMaxWidth())
            Text("Sends an SMS with your exact coordinates — works with no internet, only mobile signal.", fontSize = 12.sp, color = Color.Gray)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
                Button({ Sos.send(ctx) }, colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFC62828))) { Text("🆘 Send SOS SMS") }
                OutlinedButton({
                    try { ctx.startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:112"))) } catch (_: Exception) {}
                }) { Text("📞 112") }
                OutlinedButton({ shareText(ctx, Sos.message()) }) { Text("📤 Share") }
            }
        }
    }
}

@Composable
private fun OfflineMapsSection() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var size by remember { mutableLongStateOf(-1L) }
    var files by remember { mutableStateOf(Tiles.importedFiles()) }
    LaunchedEffect(Unit) { size = withContext(Dispatchers.IO) { Tiles.cacheBytes() } }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        toast(ctx, "Importing… (large files take a while)")
        scope.launch {
            val r = withContext(Dispatchers.IO) { try { "✅ Added " + Tiles.importFile(ctx, uri) } catch (e: Exception) { e.message ?: "Failed" } }
            toast(ctx, r); files = Tiles.importedFiles()
        }
    }
    SectionTitle("🗺️ Offline maps")
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Text("Stored on phone: " + if (size < 0) "…" else String.format(Locale.US, "%.1f MB", size / 1048576.0))
            if (Store.areas.isEmpty()) Text("No downloaded areas yet. Open Map › ⬇️ to download the area on screen.", fontSize = 12.sp, color = Color.Gray)
            Store.areas.forEach { a ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(a.name, fontWeight = FontWeight.Medium)
                        Text("zoom ${a.zMin}–${a.zMax} · ${a.tiles} tiles · ${runCatching { MapSource.valueOf(a.source).label }.getOrDefault(a.source)}",
                            fontSize = 11.sp, color = Color.Gray)
                    }
                    TextButton({
                        Store.mapSource.value = a.source; Store.saveSettings()
                        Nav.showOnMap(Pt((a.north + a.south) / 2, (a.east + a.west) / 2))
                    }) { Text("Open") }
                    TextButton({ Store.removeArea(a) }) { Text("✖") }
                }
                HorizontalDivider()
            }
            Text("Map files (.mbtiles recommended): ${files.size}", Modifier.padding(top = 8.dp), fontWeight = FontWeight.Medium)
            files.forEach { f ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(f.name + String.format(Locale.US, "  (%.0f MB)", f.length() / 1048576.0), Modifier.weight(1f), fontSize = 13.sp)
                    TextButton({ f.delete(); files = Tiles.importedFiles() }) { Text("Delete") }
                }
            }
            Text("Map files you make with tools like MOBAC or download as MBTiles show automatically on the map, fully offline.",
                fontSize = 12.sp, color = Color.Gray)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
                OutlinedButton({ pick.launch(arrayOf("*/*")) }) { Text("📥 Import map file") }
                OutlinedButton({
                    scope.launch {
                        val ok = withContext(Dispatchers.IO) { Tiles.clearCache() }
                        if (ok) Store.clearAreas()
                        size = withContext(Dispatchers.IO) { Tiles.cacheBytes() }
                        toast(ctx, if (ok) "Offline map cache cleared" else "Couldn't clear")
                    }
                }) { Text("🧹 Clear cache") }
            }
        }
    }
}

@Composable
private fun SettingsSection() {
    val ctx = LocalContext.current
    var key by Store.mapTilerKey
    var cache by Store.cacheMb
    var addr by Store.stampAddress
    SectionTitle("⚙️ Settings")
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            OutlinedTextField(key, { key = it.trim(); Store.saveSettings() }, label = { Text("MapTiler API key (optional)") },
                singleLine = true, modifier = Modifier.fillMaxWidth())
            Text("Free key from maptiler.com (sign up → Account → API keys). Gives sharp satellite, hybrid, streets and topo maps you can download for offline.",
                fontSize = 12.sp, color = Color.Gray)
            TextButton({
                try { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://cloud.maptiler.com/account/keys/"))) } catch (_: Exception) {}
            }) { Text("Open maptiler.com") }
            HorizontalDivider()
            Text("Offline map storage limit: " + if (cache >= 1024) String.format(Locale.US, "%.1f GB", cache / 1024f) else "$cache MB",
                Modifier.padding(top = 8.dp))
            Slider(cache.toFloat(), { cache = (it / 256).toInt() * 256 }, valueRange = 512f..16384f,
                onValueChangeFinished = { Store.saveSettings(); Tiles.applyCacheSize() })
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Add address to geotag photos (when online)", Modifier.weight(1f))
                Switch(addr, { addr = it; Store.saveSettings() })
            }
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                CoordFormat.values().forEach { c -> Pill(c.label, c == Store.coordFormat.value) { Store.coordFormat.value = c; Store.saveSettings() } }
            }
            OutlinedButton({
                if (!GpsEngine.hasInternet(ctx)) toast(ctx, "Needs internet once")
                else { GpsEngine.refreshAssistData(); toast(ctx, "Satellite assist data refreshed") }
            }) { Text("⚡ Refresh satellite assist data") }
        }
    }
}

@Composable
private fun BackupSection() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                try { ctx.contentResolver.openOutputStream(uri)?.use { it.write(Store.backupJson().toByteArray()) }; true } catch (_: Exception) { false }
            }
            toast(ctx, if (ok) "Backup saved ✅" else "Backup failed")
        }
    }
    val restore = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val n = try { withContext(Dispatchers.IO) { Store.importFrom(ctx, uri) } } catch (_: Exception) { -1 }
            toast(ctx, if (n >= 0) "Restored $n items" else "Couldn't read backup")
        }
    }
    SectionTitle("💾 Backup & live sharing")
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Text("Save all places and tracks to one file. Choose Google Drive in the save screen for a cloud backup.", fontSize = 12.sp, color = Color.Gray)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button({ save.launch("sanjoy-ingti-gps-backup.json") }) { Text("☁️ Backup") }
                OutlinedButton({ restore.launch(arrayOf("*/*")) }) { Text("Restore") }
            }
            OutlinedButton({
                val p = GpsEngine.best()
                if (p == null) toast(ctx, "Waiting for GPS…")
                else shareText(ctx, "📍 I'm here now:\n" + locationText(null, p.lat, p.lng))
            }, Modifier.padding(top = 6.dp)) { Text("📡 Share my current location") }
        }
    }
}

@Composable
private fun UpdateSection() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val st by Updater.state
    SectionTitle("🔄 App updates")
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Text("Installed version: v" + Updater.versionName(ctx), fontWeight = FontWeight.Medium)
            when (val s = st) {
                is Updater.S.Downloading -> {
                    val p = if (s.total > 0) s.done.toFloat() / s.total else 0f
                    androidx.compose.material3.LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp))
                    Text(String.format(Locale.US, "Downloading %s … %d%%", s.r.name, (p * 100).toInt()), fontSize = 12.sp)
                }
                is Updater.S.Available -> Text("New version available: ${s.r.name}", color = GoodGreen, fontSize = 13.sp)
                is Updater.S.Ready -> Text("${s.r.name} downloaded — ready to install", color = GoodGreen, fontSize = 13.sp)
                is Updater.S.UpToDate -> Text("✅ Up to date", fontSize = 13.sp, color = Color.Gray)
                else -> Text("The app also checks automatically when you're online.", fontSize = 12.sp, color = Color.Gray)
            }
            Button({ scope.launch { Updater.check(ctx, silent = false) } }, Modifier.padding(top = 6.dp)) { Text("🔄 Check for updates") }
        }
    }
}

@Composable
private fun About() {
    SectionTitle("ℹ️ About")
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            BrandHeader(compact = true)
            Text("Exact GPS without internet · offline maps · geotag camera · saved places · tracks · SOS",
                fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
            Text("Map data © OpenStreetMap contributors, © Esri, © MapTiler, Sentinel-2 cloudless by EOX. Weather & elevation: Open-Meteo.",
                fontSize = 10.sp, color = Color.Gray, modifier = Modifier.padding(top = 4.dp))
        }
    }
}
