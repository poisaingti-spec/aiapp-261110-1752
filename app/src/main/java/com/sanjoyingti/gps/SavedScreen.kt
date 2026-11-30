package com.sanjoyingti.gps

import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class Sort(val label: String) { NEW("🕒 Newest"), NEAR("📍 Nearest"), NAME("🔤 A–Z") }

@Composable
fun SavedScreen() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var q by remember { mutableStateOf("") }
    var sort by remember { mutableStateOf(Sort.NEW) }
    var cat by remember { mutableStateOf("All") }
    var confirmDel by remember { mutableStateOf<SavedPlace?>(null) }
    var pendingExport by remember { mutableStateOf("gpx") }
    val st by GpsEngine.state
    val me = st.fix?.let { Pt(it.latitude, it.longitude) }

    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                try {
                    val text = when (pendingExport) {
                        "kml" -> Store.toKml(Store.places.toList(), Store.tracks.toList())
                        "csv" -> Store.toCsv(Store.places.toList())
                        "json" -> Store.backupJson()
                        else -> Store.toGpx(Store.places.toList(), Store.tracks.toList())
                    }
                    ctx.contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray()) }; true
                } catch (_: Exception) { false }
            }
            toast(ctx, if (ok) "Exported ✅" else "Export failed")
        }
    }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val n = try { withContext(Dispatchers.IO) { Store.importFrom(ctx, uri) } } catch (_: Exception) { -1 }
            toast(ctx, if (n >= 0) "Imported $n items" else "Couldn't read that file")
        }
    }

    Column(Modifier.fillMaxSize()) {
        BrandHeader(compact = true)
        Column(Modifier.padding(horizontal = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("⭐ Saved places (${Store.places.size})", fontWeight = FontWeight.Bold, fontSize = 18.sp, modifier = Modifier.weight(1f).padding(top = 8.dp))
                TextButton({
                    val f = st.fix
                    if (f == null) toast(ctx, "Waiting for GPS…")
                    else Nav.saveHere(Pt(f.latitude, f.longitude), acc = if (f.hasAccuracy()) f.accuracy else null,
                        alt = if (f.hasAltitude()) f.altitude else null)
                }) { Text("➕ Here") }
                TextButton({ Nav.saveHere(me ?: Pt(0.0, 0.0), "Typed location") }) { Text("➕ Coords") }
            }
            OutlinedTextField(q, { q = it }, Modifier.fillMaxWidth(), singleLine = true, placeholder = { Text("Search saved places") })
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(top = 6.dp)) {
                Sort.values().forEach { s -> Pill(s.label, s == sort) { sort = s } }
                val cats = listOf("All") + Store.places.map { it.category }.distinct().sorted()
                cats.forEach { c -> Pill(c, c == cat, Teal) { cat = c } }
            }
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                Pill("📤 GPX") { pendingExport = "gpx"; export.launch("my-places.gpx") }
                Pill("📤 KML") { pendingExport = "kml"; export.launch("my-places.kml") }
                Pill("📤 CSV") { pendingExport = "csv"; export.launch("my-places.csv") }
                Pill("📥 Import") { importer.launch(arrayOf("*/*")) }
            }
        }
        val list = Store.places.filter { p ->
            (cat == "All" || p.category == cat) &&
                (q.isBlank() || p.name.contains(q, true) || p.note.contains(q, true) || p.category.contains(q, true))
        }.let { l ->
            when (sort) {
                Sort.NEW -> l.sortedByDescending { it.time }
                Sort.NAME -> l.sortedBy { it.name.lowercase() }
                Sort.NEAR -> if (me == null) l else l.sortedBy { Geo.dist(me, it.pt) }
            }
        }
        if (list.isEmpty()) {
            Text(if (Store.places.isEmpty()) "No saved places yet.\nTap ⭐ Save location on the GPS tab, long-press the map, or ➕ Here."
            else "Nothing matches.", Modifier.padding(24.dp), color = Color.Gray)
        }
        LazyColumn(Modifier.fillMaxSize().padding(horizontal = 8.dp)) {
            items(list, key = { it.id }) { p -> PlaceRow(p, me) { confirmDel = p } }
            item { Spacer(Modifier.height(20.dp)) }
        }
    }
    confirmDel?.let { p ->
        AlertDialog(onDismissRequest = { confirmDel = null }, title = { Text("Delete “${p.name}”?") },
            confirmButton = { TextButton({ Store.deletePlace(p.id); confirmDel = null }) { Text("Delete", color = Color(0xFFC62828)) } },
            dismissButton = { TextButton({ confirmDel = null }) { Text("Cancel") } })
    }
}

@Composable
private fun PlaceRow(p: SavedPlace, me: Pt?, onDelete: () -> Unit) {
    val ctx = LocalContext.current
    val thumb by produceState<Bitmap?>(null, p.photo) {
        value = p.photo?.let { withContext(Dispatchers.IO) { Photo.thumb(ctx, it) } }
    }
    Card(Modifier.fillMaxWidth().padding(vertical = 4.dp).clickable { Nav.showOnMap(p.pt) }) {
        Column(Modifier.padding(10.dp)) {
            Row {
                thumb?.let {
                    Image(it.asImageBitmap(), null, Modifier.size(64.dp).clip(RoundedCornerShape(8.dp)).clickable { openUri(ctx, p.photo!!) },
                        contentScale = ContentScale.Crop)
                    Spacer(Modifier.width(10.dp))
                }
                Column(Modifier.weight(1f)) {
                    Text((if (p.alert) "🔔 " else "") + p.name, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                    Text(p.category + "  ·  " + SimpleDateFormat("dd MMM yyyy, hh:mm a", Locale.US).format(Date(p.time)),
                        fontSize = 11.sp, color = Color.Gray)
                    SelectionContainer { Text(Coords.format(Store.coordFormat.value, p.lat, p.lng), fontFamily = FontFamily.Monospace, fontSize = 13.sp) }
                    if (me != null) {
                        val b = Geo.bearing(me, p.pt)
                        Text("📏 ${Geo.formatDist(Geo.dist(me, p.pt))}  ${String.format(Locale.US, "%.0f°", b)} ${Geo.compassName(b)}",
                            fontSize = 12.sp, color = Navy2)
                    }
                    if (p.note.isNotBlank()) Text("📝 " + p.note, fontSize = 12.sp, maxLines = 3)
                }
            }
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(top = 6.dp)) {
                Pill("🧭 Guide", true) { Nav.guideTo(p) }
                Pill("🗺️ Map") { Nav.showOnMap(p.pt) }
                Pill("📤 Share") { shareText(ctx, locationText(p.name, p.lat, p.lng, p.alt, p.acc) + if (p.note.isBlank()) "" else "\n📝 ${p.note}") }
                Pill("📋") { copy(ctx, Coords.decimal(p.lat, p.lng)) }
                Pill("✏️ Edit") { Nav.edit.value = p }
                Pill(if (p.alert) "🔕 Alert off" else "🔔 Alert on") { Store.updatePlace(p.copy(alert = !p.alert)) }
                Pill("🗑️", color = Color(0xFFC62828)) { onDelete() }
            }
        }
    }
}

/** Compass guide to a place — works fully offline. */
@Composable
fun GuideScreen(target: SavedPlace) {
    val ctx = LocalContext.current
    val st by GpsEngine.state
    val heading by GpsEngine.heading
    val dr by GpsEngine.deadReckon
    val me = dr ?: st.fix?.let { Pt(it.latitude, it.longitude) }
    val acc = st.fix?.takeIf { it.hasAccuracy() }?.accuracy ?: 0f
    Column(Modifier.fillMaxSize().background(Navy).verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally) {
        BrandHeader(compact = true)
        Text("🧭 Guiding to", color = Color(0xFFB0BEC5), modifier = Modifier.padding(top = 10.dp))
        Text(target.name, color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 16.dp))
        Text(Coords.decimal(target.lat, target.lng), color = Gold, fontFamily = FontFamily.Monospace)
        if (me == null) {
            Text("Waiting for GPS…", color = Color.White, modifier = Modifier.padding(40.dp))
        } else {
            val d = Geo.dist(me, target.pt)
            val b = Geo.bearing(me, target.pt)
            val arrived = d <= maxOf(8.0, acc.toDouble())
            val rel = b - (heading ?: 0f)
            Box(Modifier.size(260.dp).padding(16.dp), contentAlignment = Alignment.Center) {
                Canvas(Modifier.fillMaxSize()) {
                    val c = Offset(size.width / 2, size.height / 2)
                    val r = size.minDimension / 2
                    drawCircle(Color(0x33FFFFFF), r, c, style = Stroke(width = 6f))
                    rotate(-(heading ?: 0f), c) {
                        // North marker on the ring
                        drawCircle(Color(0xFFE53935), 10f, Offset(c.x, c.y - r))
                    }
                    rotate(rel, c) {
                        val path = Path().apply {
                            moveTo(c.x, c.y - r * 0.85f)
                            lineTo(c.x - r * 0.32f, c.y + r * 0.35f)
                            lineTo(c.x, c.y + r * 0.15f)
                            lineTo(c.x + r * 0.32f, c.y + r * 0.35f)
                            close()
                        }
                        drawPath(path, if (arrived) GoodGreen else Gold)
                    }
                }
            }
            Text(if (arrived) "🎉 You have arrived!" else Geo.formatDist(d), color = if (arrived) Color(0xFF69F0AE) else Color.White,
                fontSize = 40.sp, fontWeight = FontWeight.Bold)
            Text(String.format(Locale.US, "Direction %.0f° %s", b, Geo.compassName(b)), color = Color(0xFFB3E5FC), fontSize = 16.sp)
            if (!arrived) Text("🚶 about " + Geo.formatTime((d / 1.3).toLong()) + " walking (straight line)", color = Color(0xFFB0BEC5), fontSize = 13.sp)
            if (heading == null) Text("No compass on this phone — use the direction in degrees", color = Gold, fontSize = 12.sp)
            Text(String.format(Locale.US, "Your GPS accuracy ±%.0f m", acc) + if (dr != null) " · 👣 step estimate" else "",
                color = Color(0xFFB0BEC5), fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
            Text("Tip: hold the phone flat. Move the phone in a figure-8 if the arrow seems wrong.",
                color = Color(0x99FFFFFF), fontSize = 11.sp, modifier = Modifier.padding(8.dp))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(12.dp)) {
            Button({ Nav.guide.value = null; Nav.showOnMap(target.pt) }) { Text("🗺️ Map") }
            OutlinedButton({ shareText(ctx, locationText(target.name, target.lat, target.lng)) }) { Text("📤 Share", color = Color.White) }
            Button({ Nav.guide.value = null }, colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFC62828))) { Text("Stop") }
        }
    }
}
