package com.sanjoyingti.gps

import android.content.Intent
import android.os.SystemClock
import android.provider.Settings
import androidx.compose.foundation.background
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import java.util.Locale
import kotlin.math.sqrt

@Composable
fun GpsScreen() {
    val ctx = LocalContext.current
    val st by GpsEngine.state
    val heading by GpsEngine.heading
    val baro by GpsEngine.baroAlt
    val dr by GpsEngine.deadReckon
    var fmt by Store.coordFormat
    var tick by remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) { while (true) { delay(1000); tick = SystemClock.elapsedRealtime() } }
    var averaging by remember { mutableStateOf(false) }
    val online = remember(tick / 5000) { GpsEngine.hasInternet(ctx) }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        BrandHeader()
        Column(Modifier.padding(12.dp)) {
            // Status line
            Row(verticalAlignment = Alignment.CenterVertically) {
                val age = st.ageSec()
                val live = st.fix != null && age in 0..5
                Box(Modifier.size(12.dp).clip(RoundedCornerShape(50)).background(if (live) GoodGreen else if (st.fix != null) Gold else Color.Red))
                Spacer(Modifier.width(8.dp))
                Text(
                    when {
                        !st.gpsEnabled -> "Location is OFF"
                        st.fix == null -> "🔎 Searching satellites… (${st.used}/${st.inView})"
                        live && st.fix?.provider == "gps" -> "Live GPS fix"
                        live -> "Rough network position — waiting for satellites"
                        else -> "Last fix ${Geo.formatTime(age)} ago — move to open sky"
                    }, fontWeight = FontWeight.Medium
                )
                Spacer(Modifier.weight(1f))
                Text(if (online) "🌐 Online" else "✈️ Offline", fontSize = 12.sp, color = if (online) GoodGreen else Navy2)
            }
            if (!st.gpsEnabled) {
                Button({ ctx.startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)) }, Modifier.padding(top = 6.dp)) {
                    Text("Turn on location")
                }
            }
            if (st.fix == null && st.gpsEnabled) {
                Text("Tip: stand outside with a clear view of the sky. The first fix without internet can take 30 s – a few minutes; after that it's quick.",
                    fontSize = 12.sp, color = Color.Gray, modifier = Modifier.padding(top = 4.dp))
            }

            // Big coordinates card
            val f = st.fix
            val ext by ExternalGnss.state
            val bf = GpsEngine.bestFix()
            Card(Modifier.fillMaxWidth().padding(top = 10.dp), colors = CardDefaults.cardColors(containerColor = Navy)) {
                Column(Modifier.padding(16.dp)) {
                    Text("LATITUDE", color = Gold, fontSize = 12.sp, letterSpacing = 2.sp)
                    SelectionContainer {
                        Text(bf?.let { String.format(Locale.US, "%.8f°", it.lat) } ?: "—", color = Color.White,
                            fontSize = 30.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                    }
                    Spacer(Modifier.height(6.dp))
                    Text("LONGITUDE", color = Gold, fontSize = 12.sp, letterSpacing = 2.sp)
                    SelectionContainer {
                        Text(bf?.let { String.format(Locale.US, "%.8f°", it.lng) } ?: "—", color = Color.White,
                            fontSize = 30.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                    }
                    if (bf != null && fmt != CoordFormat.DECIMAL) {
                        Spacer(Modifier.height(8.dp))
                        SelectionContainer {
                            Text(Coords.format(fmt, bf.lat, bf.lng), color = Color(0xFFB3E5FC), fontSize = 18.sp, fontFamily = FontFamily.Monospace)
                        }
                    }
                    if (bf != null) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            (if (bf.samples >= 10) "🎯 PRECISION LOCK  " else "📡 LIVE  ") +
                                (if (bf.acc < 1f) String.format(Locale.US, "±%.0f cm", bf.acc * 100) else String.format(Locale.US, "±%.1f m", bf.acc)),
                            color = if (bf.acc < 1f) Color(0xFF69F0AE) else if (bf.acc < 5f) Gold else Color(0xFFFF8A80),
                            fontWeight = FontWeight.Bold, fontSize = 16.sp
                        )
                        Text(
                            bf.source + if (bf.samples >= 10) " · averaged ${bf.samples} readings — keep the phone still" else
                                " · stand still to lock a more precise point",
                            color = Color(0xFFB0BEC5), fontSize = 12.sp
                        )
                    }
                    if (ext.connected) Text("🛰️ " + ExternalGnss.summary() + " · corrections: " + ext.ntrip, color = Color(0xFFB3E5FC), fontSize = 12.sp)
                    dr?.let {
                        Spacer(Modifier.height(6.dp))
                        Text("👣 Estimated from steps: " + Coords.decimal(it.lat, it.lng), color = Gold, fontSize = 13.sp)
                    }
                }
            }
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(top = 8.dp)) {
                CoordFormat.values().forEach { c -> Pill(c.label, c == fmt) { fmt = c; Store.saveSettings() } }
            }

            // Details grid
            val acc = bf?.acc
            Row(Modifier.fillMaxWidth()) {
                Stat("Accuracy", acc?.let { if (it < 1f) String.format(Locale.US, "±%.0f cm", it * 100) else String.format(Locale.US, "±%.1f m", it) } ?: "—",
                    GpsEngine.accuracyText(acc), Modifier.weight(1f))
                Stat("Altitude (GPS)", f?.takeIf { it.hasAltitude() }?.let { String.format(Locale.US, "%.0f m", it.altitude) } ?: "—",
                    baro?.let { String.format(Locale.US, "Barometer %.0f m", it) } ?: "", Modifier.weight(1f))
            }
            Row(Modifier.fillMaxWidth()) {
                Stat("Speed", f?.takeIf { it.hasSpeed() }?.let { String.format(Locale.US, "%.1f km/h", it.speed * 3.6) } ?: "—", "", Modifier.weight(1f))
                Stat("Facing", heading?.let { String.format(Locale.US, "%.0f° %s", it, Geo.compassName(it)) } ?: "—", "True north", Modifier.weight(1f))
            }
            Row(Modifier.fillMaxWidth()) {
                Stat("Satellites", "${st.used} used / ${st.inView}", if (st.dualFreq) "⚡ Dual-frequency L1+L5" else "", Modifier.weight(1f))
                Stat("Time to first fix", st.firstFixMs?.let { "${it / 1000} s" } ?: "—", "", Modifier.weight(1f))
            }

            // Constellations
            if (st.sats.isNotEmpty()) {
                SectionTitle("🛰️ Satellite systems")
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    st.sats.groupBy { it.system }.toSortedMap().forEach { (sys, list) ->
                        val used = list.count { it.used }
                        Pill("$sys  $used/${list.size}" + if (list.any { it.l5 }) " L5" else "", used > 0, if (sys == "NavIC") Orange else Navy2)
                    }
                }
                SignalBars(st.sats)
            }

            // Actions
            SectionTitle("Actions")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button({ bf?.let { copy(ctx, String.format(Locale.US, "%.8f, %.8f", it.lat, it.lng)) } }, Modifier.weight(1f), enabled = bf != null) { Text("📋 Copy") }
                Button({ bf?.let { shareText(ctx, locationText(null, it.lat, it.lng, it.alt, it.acc)) } },
                    Modifier.weight(1f), enabled = bf != null) { Text("📤 Share") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
                Button({ bf?.let { Nav.saveHere(it.pt, acc = it.acc, alt = it.alt) } },
                    Modifier.weight(1f), enabled = bf != null, colors = ButtonDefaults.buttonColors(containerColor = GoodGreen)) { Text("⭐ Save location") }
                Button({ bf?.let { Nav.showOnMap(it.pt) } }, Modifier.weight(1f), enabled = bf != null) { Text("🗺️ On map") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
                OutlinedButton({ averaging = !averaging }, Modifier.weight(1f)) { Text(if (averaging) "Stop averaging" else "🎯 Precision mode") }
                Button({ Sos.send(ctx) }, Modifier.weight(1f), colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFC62828))) { Text("🆘 SOS") }
            }
            if (averaging) Averaging()

            OutlinedButton({
                if (!online) toast(ctx, "Connect to internet once to refresh satellite data")
                else toast(ctx, if (GpsEngine.refreshAssistData()) "Satellite data refreshed — offline fixes will be faster" else "This phone refreshes it automatically")
            }, Modifier.fillMaxWidth().padding(top = 6.dp)) { Text("⚡ Speed up offline fixes (needs internet once)") }

            PrecisionHelp()
        }
    }
}

@Composable
private fun Stat(label: String, value: String, sub: String, modifier: Modifier) {
    Card(modifier.padding(top = 8.dp, end = 6.dp)) {
        Column(Modifier.padding(10.dp)) {
            Text(label, fontSize = 12.sp, color = Color.Gray)
            Text(value, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            if (sub.isNotBlank()) Text(sub, fontSize = 11.sp, color = Navy2)
        }
    }
}

@Composable
private fun SignalBars(sats: List<SatInfo>) {
    Row(Modifier.fillMaxWidth().height(60.dp).padding(top = 4.dp), verticalAlignment = Alignment.Bottom) {
        sats.sortedByDescending { it.cn0 }.take(40).forEach { s ->
            val h = (s.cn0 / 50f).coerceIn(0.05f, 1f)
            Box(Modifier.weight(1f).padding(horizontal = 1.dp).fillMaxWidth().height((56 * h).dp)
                .background(if (s.used) (if (s.cn0 > 30) GoodGreen else Gold) else Color.LightGray))
        }
    }
    Text("Signal strength of each satellite (green = used for your position)", fontSize = 11.sp, color = Color.Gray)
}

/** Stand still and average many GPS readings into one very precise point. */
@Composable
private fun Averaging() {
    val st by GpsEngine.state
    val samples = remember { mutableStateListOf<Triple<Double, Double, Float>>() }
    val start = remember { System.currentTimeMillis() }
    LaunchedEffect(st.fixElapsed) {
        val f = st.fix
        if (f != null && f.provider == "gps" && st.ageSec() in 0..2) {
            samples += Triple(f.latitude, f.longitude, if (f.hasAccuracy()) f.accuracy.coerceAtLeast(0.5f) else 20f)
        }
    }
    Card(Modifier.fillMaxWidth().padding(top = 8.dp), colors = CardDefaults.cardColors(containerColor = Color(0xFFFFF8E1))) {
        Column(Modifier.padding(12.dp)) {
            Text("🎯 Precision averaging — keep the phone still", fontWeight = FontWeight.Bold)
            val ctx = LocalContext.current
            if (samples.isEmpty()) Text("Waiting for GPS readings…") else AvgResult(samples, start, ctx)
        }
    }
}

@Composable
private fun AvgResult(samples: MutableList<Triple<Double, Double, Float>>, start: Long, ctx: android.content.Context) {
    Column {
            var wSum = 0.0; var la = 0.0; var lo = 0.0
            for ((a, b, acc) in samples) { val w = 1.0 / (acc * acc); wSum += w; la += a * w; lo += b * w }
            la /= wSum; lo /= wSum
            val spread = sqrt(samples.map { val d = Geo.dist(Pt(it.first, it.second), Pt(la, lo)); d * d }.average())
            val precision = spread / sqrt(samples.size.toDouble()) + 0.3
            val secs = (System.currentTimeMillis() - start) / 1000
            LinearProgressIndicator(progress = { (samples.size / 120f).coerceAtMost(1f) }, modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp))
            Text("${samples.size} readings · ${Geo.formatTime(secs)} (best after 2–5 min)")
            SelectionContainer { Text(Coords.decimal(la, lo), fontSize = 20.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace) }
            Text(String.format(Locale.US, "Estimated precision ≈ ±%.1f m", precision))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button({ Nav.saveHere(Pt(la, lo), "Precise point", precision.toFloat()) }) { Text("⭐ Save") }
                OutlinedButton({ copy(ctx, Coords.decimal(la, lo)) }) { Text("Copy") }
                OutlinedButton({ samples.clear() }) { Text("Restart") }
            }
        }
    }

@Composable
private fun PrecisionHelp() {
    Card(Modifier.fillMaxWidth().padding(vertical = 10.dp), colors = CardDefaults.cardColors(containerColor = Color(0xFFE8F5E9))) {
        Column(Modifier.padding(12.dp)) {
            Text("🎯 How to get the most precise position", fontWeight = FontWeight.Bold)
            Text("1. Stand under open sky, away from buildings and trees.\n" +
                "2. Hold still — the Precision lock averages readings and gets tighter every minute (best after 3–5 min).\n" +
                "3. Tap ⚡ once while online so offline fixes start fast.\n" +
                "4. For centimetre accuracy (land survey), connect an RTK GPS receiver in Tools › High-precision receiver.",
                fontSize = 13.sp)
            Text("Works with mobile data and Wi-Fi OFF. Phone GPS alone: about 1–5 m live, often under 1 m after locking. " +
                "RTK receiver: about 2 cm.", fontSize = 12.sp, color = Color.Gray, modifier = Modifier.padding(top = 4.dp))
        }
    }
}
