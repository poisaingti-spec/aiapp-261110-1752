package com.sanjoyingti.gps

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

val Navy = Color(0xFF0A1931)
val Navy2 = Color(0xFF16325C)
val Gold = Color(0xFFFFC107)
val Orange = Color(0xFFFF6D00)
val Pink = Color(0xFFFF4081)
val Teal = Color(0xFF00BFA5)
val GoodGreen = Color(0xFF2E7D32)

val AppColors = lightColorScheme(
    primary = Color(0xFF1546A0), onPrimary = Color.White,
    secondary = Teal, tertiary = Orange,
    background = Color(0xFFF4F7FC), surface = Color.White,
    surfaceVariant = Color(0xFFE8EEF8)
)

val BrandBrush = Brush.linearGradient(listOf(Gold, Orange, Pink))

/** The stylish app name. */
@OptIn(ExperimentalTextApi::class)
@Composable
fun BrandHeader(compact: Boolean = false) {
    Column(
        Modifier.fillMaxWidth()
            .background(Brush.verticalGradient(listOf(Navy, Navy2)))
            .padding(horizontal = 16.dp, vertical = if (compact) 6.dp else 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            "Sanjoy Ingti",
            style = TextStyle(
                brush = BrandBrush,
                fontFamily = FontFamily.Cursive,
                fontWeight = FontWeight.Bold,
                fontStyle = FontStyle.Italic,
                fontSize = if (compact) 26.sp else 36.sp,
                shadow = Shadow(Color(0x99000000), blurRadius = 8f)
            )
        )
        Text(
            "✦  OFFLINE GPS  •  GEOTAG  ✦",
            style = TextStyle(
                brush = Brush.horizontalGradient(listOf(Color(0xFFB3E5FC), Color.White, Color(0xFFB3E5FC))),
                fontFamily = FontFamily.Serif,
                fontWeight = FontWeight.Bold,
                fontSize = if (compact) 11.sp else 13.sp,
                letterSpacing = 3.sp
            ),
            textAlign = TextAlign.Center
        )
    }
}

@Composable
fun Pill(text: String, selected: Boolean = false, color: Color = MaterialTheme.colorScheme.primary, onClick: () -> Unit = {}) {
    Text(
        text,
        Modifier.padding(end = 6.dp, bottom = 6.dp).clip(RoundedCornerShape(50))
            .background(if (selected) color else Color.Transparent)
            .border(1.dp, color, RoundedCornerShape(50))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        color = if (selected) Color.White else color,
        fontSize = 13.sp, fontWeight = FontWeight.Medium
    )
}

@Composable
fun SectionTitle(t: String) {
    Text(t, Modifier.padding(top = 14.dp, bottom = 6.dp), fontWeight = FontWeight.Bold, fontSize = 16.sp, color = Navy2)
}

fun toast(ctx: Context, s: String) = Toast.makeText(ctx, s, Toast.LENGTH_SHORT).show()

fun copy(ctx: Context, s: String) {
    (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("location", s))
    toast(ctx, "Copied")
}

fun shareText(ctx: Context, s: String) {
    val i = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, s)
    ctx.startActivity(Intent.createChooser(i, "Share location"))
}

fun locationText(name: String?, lat: Double, lng: Double, alt: Double? = null, acc: Float? = null): String = buildString {
    if (!name.isNullOrBlank()) append("📍 $name\n")
    append("Lat, Long: ${Coords.decimal(lat, lng)}\n")
    append(Coords.dms(lat, true) + " " + Coords.dms(lng, false) + "\n")
    append("Plus Code: ${Coords.plusCode(lat, lng)}\n")
    alt?.let { append(String.format(java.util.Locale.US, "Altitude: %.0f m\n", it)) }
    acc?.let { append(String.format(java.util.Locale.US, "Accuracy: ±%.0f m\n", it)) }
    append(Coords.mapsLink(lat, lng))
    append("\n— Sanjoy Ingti Offline GPS/Geotag")
}

fun openUri(ctx: Context, uri: String) {
    try {
        ctx.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(uri), "image/*")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
    } catch (_: Exception) { toast(ctx, "No app to open this") }
}

/** Add / edit a saved place. */
@Composable
fun PlaceEditor(place: SavedPlace, onDone: () -> Unit) {
    val ctx = LocalContext.current
    var name by remember { mutableStateOf(place.name) }
    var note by remember { mutableStateOf(place.note) }
    var cat by remember { mutableStateOf(place.category) }
    var alert by remember { mutableStateOf(place.alert) }
    var photo by remember { mutableStateOf(place.photo) }
    var latTxt by remember { mutableStateOf(String.format(java.util.Locale.US, "%.7f", place.lat)) }
    var lngTxt by remember { mutableStateOf(String.format(java.util.Locale.US, "%.7f", place.lng)) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            try { ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) {}
            photo = uri.toString()
        }
    }
    val isNew = Store.places.none { it.id == place.id }
    AlertDialog(
        onDismissRequest = onDone,
        title = { Text(if (isNew) "⭐ Save location" else "✏️ Edit place") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(6.dp))
                Row {
                    OutlinedTextField(latTxt, { latTxt = it }, label = { Text("Latitude") }, singleLine = true, modifier = Modifier.weight(1f))
                    Spacer(Modifier.width(6.dp))
                    OutlinedTextField(lngTxt, { lngTxt = it }, label = { Text("Longitude") }, singleLine = true, modifier = Modifier.weight(1f))
                }
                Spacer(Modifier.height(6.dp))
                OutlinedTextField(note, { note = it }, label = { Text("Note") }, modifier = Modifier.fillMaxWidth(), minLines = 2)
                Text("Category", Modifier.padding(top = 8.dp, bottom = 4.dp), fontWeight = FontWeight.Medium)
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    CATEGORIES.forEach { c -> Pill(c, c == cat) { cat = c } }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp)) {
                    Text("🔔 Alert when I reach / leave", Modifier.weight(1f))
                    Switch(alert, { alert = it })
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton({ pick.launch(arrayOf("image/*")) }) { Text(if (photo == null) "🖼️ Attach photo" else "🖼️ Change photo") }
                    if (photo != null) {
                        TextButton({ openUri(ctx, photo!!) }) { Text("View") }
                        TextButton({ photo = null }) { Text("Remove") }
                    }
                }
                place.acc?.let { Text(String.format(java.util.Locale.US, "Accuracy when saved: ±%.1f m", it), fontSize = 12.sp, color = Color.Gray) }
            }
        },
        confirmButton = {
            TextButton({
                val la = latTxt.trim().toDoubleOrNull()
                val lo = lngTxt.trim().toDoubleOrNull()
                if (la == null || lo == null || la !in -90.0..90.0 || lo !in -180.0..180.0) {
                    toast(ctx, "Check latitude / longitude"); return@TextButton
                }
                val moved = kotlin.math.abs(la - place.lat) > 1e-7 || kotlin.math.abs(lo - place.lng) > 1e-7
                Store.updatePlace(place.copy(name = name.ifBlank { "My place" }, note = note, category = cat, alert = alert,
                    photo = photo, lat = la, lng = lo, acc = if (moved) null else place.acc))
                if (alert && !TrackingService.geofencing.value) {
                    toast(ctx, "Turn on Place alerts in Tools to get notified")
                }
                toast(ctx, "Saved ⭐")
                onDone()
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onDone) { Text("Cancel") } }
    )
}
