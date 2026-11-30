package com.sanjoyingti.gps

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat

enum class Tab(val icon: String, val label: String) {
    GPS("📡", "GPS"), MAP("🗺️", "Map"), CAMERA("📷", "Camera"), SAVED("⭐", "Saved"), TOOLS("🧰", "Tools")
}

/** Simple app-wide navigation state. */
object Nav {
    val tab = mutableStateOf(Tab.GPS)
    val guide = mutableStateOf<SavedPlace?>(null)
    val mapFocus = mutableStateOf<Pt?>(null)
    val mapTrack = mutableStateOf<Track?>(null)
    val edit = mutableStateOf<SavedPlace?>(null)

    fun showOnMap(p: Pt) { mapFocus.value = p; tab.value = Tab.MAP }
    fun guideTo(p: SavedPlace) { guide.value = p }
    fun saveHere(p: Pt, name: String = "", acc: Float? = null, alt: Double? = null, photo: String? = null) {
        edit.value = SavedPlace(Store.newId(), name.ifBlank { "Place ${Store.places.size + 1}" }, lat = p.lat, lng = p.lng,
            acc = acc, alt = alt, photo = photo)
    }
}

class MainActivity : ComponentActivity() {

    private val granted = mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Store.init(this)
        Tiles.setup(this)
        granted.value = hasLocation()
        setContent {
            MaterialTheme(colorScheme = AppColors) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { Root() }
            }
        }
    }

    private fun hasLocation() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    override fun onStart() {
        super.onStart()
        GpsEngine.start(this)
    }

    override fun onStop() {
        GpsEngine.stop()
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        GpsEngine.refreshEnabled()
        if (!granted.value && hasLocation()) granted.value = true
    }

    @Composable
    private fun Root() {
        val ctx = LocalContext.current
        val perms = remember {
            buildList {
                add(Manifest.permission.ACCESS_FINE_LOCATION)
                add(Manifest.permission.ACCESS_COARSE_LOCATION)
                if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
                if (Build.VERSION.SDK_INT >= 29) add(Manifest.permission.ACTIVITY_RECOGNITION)
            }.toTypedArray()
        }
        val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            granted.value = hasLocation()
        }
        LaunchedEffect(Unit) { if (!hasLocation()) launcher.launch(perms) }
        // Automatic update check (at most every 6 hours, only when online)
        LaunchedEffect(Unit) {
            val last = Store.prefs().getLong("lastUpdateCheck", 0)
            if (System.currentTimeMillis() - last > 6 * 3600_000L) Updater.check(ctx, silent = true)
        }
        // Restart GPS once permission arrives
        var first by remember { mutableStateOf(true) }
        LaunchedEffect(granted.value) {
            if (!first && granted.value) { GpsEngine.stop(); GpsEngine.start(ctx) }
            first = false
        }

        val tab by Nav.tab
        val guide by Nav.guide
        val edit by Nav.edit

        BackHandler(enabled = guide != null || tab != Tab.GPS) {
            if (guide != null) Nav.guide.value = null else Nav.tab.value = Tab.GPS
        }

        Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f)) {
                if (!granted.value) PermissionScreen { launcher.launch(perms) }
                else if (guide != null) GuideScreen(guide!!)
                else when (tab) {
                    Tab.GPS -> GpsScreen()
                    Tab.MAP -> MapScreen()
                    Tab.CAMERA -> CameraScreen()
                    Tab.SAVED -> SavedScreen()
                    Tab.TOOLS -> ToolsScreen()
                }
            }
            BottomBar(tab) { Nav.guide.value = null; Nav.tab.value = it }
        }
        edit?.let { p -> PlaceEditor(p) { Nav.edit.value = null } }
        UpdateDialog()
    }

    @Composable
    private fun BottomBar(sel: Tab, onSel: (Tab) -> Unit) {
        Row(Modifier.fillMaxWidth().background(Navy).padding(vertical = 4.dp)) {
            Tab.values().forEach { t ->
                val on = t == sel
                Column(
                    Modifier.weight(1f).clickable { onSel(t) }.padding(vertical = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(t.icon, fontSize = if (on) 24.sp else 20.sp)
                    Text(t.label, color = if (on) Gold else Color(0xFFB0BEC5), fontSize = 12.sp,
                        fontWeight = if (on) FontWeight.Bold else FontWeight.Normal)
                }
            }
        }
    }

    @Composable
    private fun PermissionScreen(ask: () -> Unit) {
        val ctx = LocalContext.current
        Column(Modifier.fillMaxSize()) {
            BrandHeader()
            Column(Modifier.fillMaxSize().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("📡", fontSize = 64.sp)
                Text("Allow location to read your exact latitude and longitude from the satellites. No internet needed.",
                    textAlign = TextAlign.Center, fontSize = 16.sp, modifier = Modifier.padding(16.dp))
                Button(ask) { Text("Allow location") }
                Button({
                    ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        android.net.Uri.fromParts("package", ctx.packageName, null)))
                }, Modifier.padding(top = 8.dp)) { Text("Open app settings") }
            }
        }
    }
}
