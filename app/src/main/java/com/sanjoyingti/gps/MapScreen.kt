package com.sanjoyingti.gps

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.drawable.BitmapDrawable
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.osmdroid.events.MapEventsReceiver
import org.osmdroid.tileprovider.MapTileProviderBasic
import org.osmdroid.tileprovider.cachemanager.CacheManager
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.CustomZoomButtonsController
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.MapEventsOverlay
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Overlay
import org.osmdroid.views.overlay.Polygon
import org.osmdroid.views.overlay.Polyline
import org.osmdroid.views.overlay.ScaleBarOverlay
import org.osmdroid.views.overlay.TilesOverlay
import org.osmdroid.views.overlay.gestures.RotationGestureOverlay
import java.util.Locale
import android.graphics.Color as AColor

private fun gp(p: Pt) = GeoPoint(p.lat, p.lng)

/** Map drawables, made in code so they look the same on every phone. */
private object MapIcons {
    private val cache = HashMap<String, BitmapDrawable>()

    fun pin(ctx: Context, color: Int, big: Boolean = false): BitmapDrawable = cache.getOrPut("pin$color$big") {
        val d = ctx.resources.displayMetrics.density
        val w = ((if (big) 34 else 26) * d).toInt()
        val h = (w * 1.35f).toInt()
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val r = w / 2f
        val path = Path().apply {
            moveTo(r, h.toFloat()); lineTo(r * 0.35f, r * 1.6f); lineTo(r * 1.65f, r * 1.6f); close()
        }
        p.color = color; c.drawPath(path, p); c.drawCircle(r, r, r * 0.95f, p)
        p.color = AColor.WHITE; c.drawCircle(r, r, r * 0.42f, p)
        BitmapDrawable(ctx.resources, b)
    }

    fun me(ctx: Context, angle: Int?, estimated: Boolean): BitmapDrawable = cache.getOrPut("me$angle$estimated") {
        val d = ctx.resources.displayMetrics.density
        val s = (44 * d).toInt()
        val b = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val m = s / 2f
        val blue = if (estimated) AColor.rgb(255, 143, 0) else AColor.rgb(21, 101, 192)
        if (angle != null) {
            c.save(); c.rotate(angle.toFloat(), m, m)
            p.color = AColor.argb(110, AColor.red(blue), AColor.green(blue), AColor.blue(blue))
            c.drawPath(Path().apply { moveTo(m, 0f); lineTo(m - s * 0.22f, m - s * 0.08f); lineTo(m + s * 0.22f, m - s * 0.08f); close() }, p)
            c.restore()
        }
        p.color = AColor.WHITE; c.drawCircle(m, m, s * 0.2f, p)
        p.color = blue; c.drawCircle(m, m, s * 0.15f, p)
        BitmapDrawable(ctx.resources, b)
    }

    fun dot(ctx: Context, color: Int): BitmapDrawable = cache.getOrPut("dot$color") {
        val s = (14 * ctx.resources.displayMetrics.density).toInt()
        val b = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
        val c = Canvas(b); val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = AColor.WHITE; c.drawCircle(s / 2f, s / 2f, s / 2f, p)
        p.color = color; c.drawCircle(s / 2f, s / 2f, s / 2.8f, p)
        BitmapDrawable(ctx.resources, b)
    }
}

/** Route shown on the map (kept while the app is open, can be saved as a track for offline use). */
object RouteState {
    val result = mutableStateOf<Online.RouteResult?>(null)
    val target = mutableStateOf<Pt?>(null)
}

private enum class Panel { NONE, POINT, MEASURE, DOWNLOAD, LAYERS }

@Composable
fun MapScreen() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val owner = LocalLifecycleOwner.current
    val srcName by Store.mapSource
    val source = remember(srcName) { MapSource.current() }

    val mapView = remember {
        MapView(ctx).apply {
            setMultiTouchControls(true)
            zoomController.setVisibility(CustomZoomButtonsController.Visibility.NEVER)
            isTilesScaledToDpi = true
            setMinZoomLevel(2.0)
            setMaxZoomLevel(21.0)
            val sp = Store.prefs()
            val start = GpsEngine.current()
                ?: Pt(sp.getFloat("camLat", 26.1445f).toDouble(), sp.getFloat("camLng", 91.7362f).toDouble())
            controller.setZoom(if (GpsEngine.current() != null) 17.0 else sp.getFloat("camZoom", 6f).toDouble())
            controller.setCenter(gp(start))
        }
    }
    val rotation = remember { RotationGestureOverlay(mapView).apply { isEnabled = true } }
    val scaleBar = remember { ScaleBarOverlay(mapView).apply { setAlignBottom(true); setScaleBarOffset(20, 120) } }

    // Tile source + label layers
    val labels = remember(source) {
        source.labels().map { s ->
            TilesOverlay(MapTileProviderBasic(ctx, s), ctx).apply {
                loadingBackgroundColor = AColor.TRANSPARENT
                loadingLineColor = AColor.TRANSPARENT
            }
        }
    }
    LaunchedEffect(source) { mapView.setTileSource(source.base()) }
    DisposableEffect(labels) { onDispose { labels.forEach { it.onDetach(mapView) } } }

    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, e ->
            when (e) {
                Lifecycle.Event.ON_RESUME -> mapView.onResume()
                Lifecycle.Event.ON_PAUSE -> mapView.onPause()
                else -> {}
            }
        }
        owner.lifecycle.addObserver(obs)
        mapView.onResume()
        onDispose {
            owner.lifecycle.removeObserver(obs)
            val c = mapView.mapCenter
            Store.prefs().edit().putFloat("camLat", c.latitude.toFloat()).putFloat("camLng", c.longitude.toFloat())
                .putFloat("camZoom", mapView.zoomLevelDouble.toFloat()).apply()
            mapView.onPause()
            mapView.onDetach()
        }
    }

    val st by GpsEngine.state
    val dr by GpsEngine.deadReckon
    val track by Nav.mapTrack
    val live by TrackingService.live
    val route by RouteState.result
    var follow by remember { mutableStateOf(false) }
    var rotateMode by remember { mutableStateOf(false) }
    var panel by remember { mutableStateOf(Panel.NONE) }
    var selected by remember { mutableStateOf<Pt?>(null) }
    var selPlace by remember { mutableStateOf<SavedPlace?>(null) }
    val measure = remember { mutableStateOf(listOf<Pt>()) }
    var center by remember { mutableStateOf(GpsEngine.current() ?: Pt(0.0, 0.0)) }
    val headQ by remember { androidx.compose.runtime.derivedStateOf { GpsEngine.heading.value?.let { (it / 5f).toInt() * 5 } } }

    // Jump to a requested point
    val focus by Nav.mapFocus
    LaunchedEffect(focus) {
        focus?.let {
            mapView.controller.animateTo(gp(it), 17.5, 800L)
            selected = it; selPlace = Store.places.firstOrNull { p -> p.lat == it.lat && p.lng == it.lng }
            panel = Panel.POINT; follow = false
            Nav.mapFocus.value = null
        }
    }
    // Zoom to a track when shown
    LaunchedEffect(track) {
        track?.let { t ->
            if (t.points.size >= 2) {
                val bb = BoundingBox.fromGeoPoints(t.points.map { GeoPoint(it.lat, it.lng) })
                mapView.post { try { mapView.zoomToBoundingBox(bb.increaseByScale(1.3f), true, 60) } catch (_: Exception) {} }
            }
        }
    }
    // Follow me / heading-up
    LaunchedEffect(st.fixElapsed, follow) {
        if (follow) GpsEngine.best()?.let { mapView.controller.animateTo(gp(it)) }
    }
    LaunchedEffect(headQ, rotateMode) {
        if (rotateMode) mapView.mapOrientation = -(headQ ?: 0).toFloat()
    }

    val events = remember {
        MapEventsOverlay(object : MapEventsReceiver {
            override fun singleTapConfirmedHelper(p: GeoPoint): Boolean {
                if (panel == Panel.MEASURE) {
                    measure.value = measure.value + Pt(p.latitude, p.longitude)
                } else {
                    selected = Pt(p.latitude, p.longitude); selPlace = null; panel = Panel.POINT
                }
                return true
            }
            override fun longPressHelper(p: GeoPoint): Boolean {
                selected = Pt(p.latitude, p.longitude); selPlace = null; panel = Panel.POINT
                Nav.saveHere(Pt(p.latitude, p.longitude))
                return true
            }
        })
    }

    Box(Modifier.fillMaxSize()) {
        AndroidView(factory = {
            mapView.addMapListener(object : org.osmdroid.events.MapListener {
                override fun onScroll(event: org.osmdroid.events.ScrollEvent?): Boolean {
                    val c = mapView.mapCenter; center = Pt(c.latitude, c.longitude); return false
                }
                override fun onZoom(event: org.osmdroid.events.ZoomEvent?): Boolean {
                    val c = mapView.mapCenter; center = Pt(c.latitude, c.longitude); return false
                }
            })
            mapView
        }, modifier = Modifier.fillMaxSize(), update = { mv ->
            // Rebuild overlays from current state.
            val ov = mv.overlays
            ov.clear()
            ov.add(events)
            labels.forEach { ov.add(it) }
            ov.add(rotation)
            ov.add(scaleBar)
            track?.let { t -> ov.add(line(mv, t.points.map { it.pt }, AColor.rgb(255, 109, 0), 7f)) }
            if (live.size >= 2) ov.add(line(mv, live.map { it.pt }, AColor.rgb(229, 57, 53), 8f))
            route?.let { r -> ov.add(line(mv, r.points, AColor.rgb(41, 98, 255), 10f)) }
            val m = measure.value
            if (panel == Panel.MEASURE && m.isNotEmpty()) {
                if (m.size >= 3) ov.add(Polygon(mv).apply {
                    points = m.map { gp(it) } + gp(m.first())
                    fillPaint.color = AColor.argb(60, 0, 191, 165)
                    outlinePaint.color = AColor.rgb(0, 150, 136); outlinePaint.strokeWidth = 5f
                    setOnClickListener { _, _, _ -> false }
                }) else ov.add(line(mv, m, AColor.rgb(0, 150, 136), 6f))
                m.forEach { p -> ov.add(marker(mv, p, MapIcons.dot(ctx, AColor.rgb(0, 150, 136)), center = true)) }
            }
            for (pl in Store.places) {
                ov.add(marker(mv, pl.pt, MapIcons.pin(ctx, if (pl.alert) AColor.rgb(229, 57, 53) else AColor.rgb(255, 160, 0)), title = pl.name) {
                    selected = pl.pt; selPlace = pl; panel = Panel.POINT
                })
            }
            if (panel == Panel.POINT) selected?.let { s -> if (selPlace == null) ov.add(marker(mv, s, MapIcons.pin(ctx, AColor.rgb(21, 70, 160), true))) }
            // Me
            val f = st.fix
            val me = dr ?: f?.let { Pt(it.latitude, it.longitude) }
            if (me != null) {
                val acc = f?.takeIf { it.hasAccuracy() }?.accuracy?.toDouble() ?: 0.0
                if (acc > 3 && dr == null) ov.add(Polygon(mv).apply {
                    points = Polygon.pointsAsCircle(gp(me), acc)
                    fillPaint.color = AColor.argb(40, 21, 101, 192)
                    outlinePaint.color = AColor.argb(120, 21, 101, 192); outlinePaint.strokeWidth = 2f
                    setOnClickListener { _, _, _ -> false }
                })
                val ang = headQ?.let { ((((it + mv.mapOrientation) / 5f).toInt() * 5) % 360 + 360) % 360 }
                ov.add(marker(mv, me, MapIcons.me(ctx, ang, dr != null), center = true))
            }
            mv.invalidate()
        })

        // Crosshair + centre coordinates
        Text("＋", Modifier.align(Alignment.Center), fontSize = 22.sp, color = Color(0xAA000000))

        // Search
        MapSearch(Modifier.align(Alignment.TopCenter).padding(8.dp)) { p ->
            mapView.controller.animateTo(gp(p.pt), 16.5, 800L)
            selected = p.pt; selPlace = Store.places.firstOrNull { it.id == p.id }; panel = Panel.POINT; follow = false
        }

        // Right buttons
        Column(Modifier.align(Alignment.CenterEnd).padding(end = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            MapBtn(if (follow) "📍" else "🎯", follow) {
                val me = GpsEngine.best()
                if (me == null) toast(ctx, "Waiting for GPS…") else {
                    follow = !follow
                    mapView.controller.animateTo(gp(me), mapView.zoomLevelDouble.coerceAtLeast(16.0), 600L)
                }
            }
            MapBtn("🧭", rotateMode) {
                rotateMode = !rotateMode
                if (!rotateMode) mapView.mapOrientation = 0f
            }
            MapBtn("🗂️", panel == Panel.LAYERS) { panel = if (panel == Panel.LAYERS) Panel.NONE else Panel.LAYERS }
            MapBtn("📏", panel == Panel.MEASURE) {
                if (panel == Panel.MEASURE) panel = Panel.NONE else { panel = Panel.MEASURE; measure.value = emptyList() }
            }
            MapBtn("⬇️", panel == Panel.DOWNLOAD) { panel = if (panel == Panel.DOWNLOAD) Panel.NONE else Panel.DOWNLOAD }
            MapBtn("➕", false) { mapView.controller.zoomIn() }
            MapBtn("➖", false) { mapView.controller.zoomOut() }
        }

        // Bottom panels
        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth()) {
            if (panel == Panel.NONE) {
                Text(Coords.format(Store.coordFormat.value, center.lat, center.lng) + "   ·   " + source.attribution,
                    Modifier.background(Color(0xCCFFFFFF)).padding(horizontal = 8.dp, vertical = 3.dp), fontSize = 11.sp)
            }
            track?.let { t ->
                Card(Modifier.fillMaxWidth().padding(6.dp)) {
                    Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("🛤️ ${t.name}", fontWeight = FontWeight.Bold)
                            Text("${Geo.formatDist(t.length)} · ${Geo.formatTime(t.duration)}", fontSize = 12.sp)
                        }
                        TextButton({ t.points.firstOrNull()?.let { Nav.guideTo(SavedPlace(0, "Start of ${t.name}", lat = it.lat, lng = it.lng)) } }) { Text("Back to start") }
                        TextButton({ Nav.mapTrack.value = null }) { Text("✖") }
                    }
                }
            }
            route?.let { r -> RouteCard(r) }
            when (panel) {
                Panel.POINT -> selected?.let { s -> PointCard(s, selPlace, scope) { panel = Panel.NONE; selected = null; selPlace = null } }
                Panel.MEASURE -> MeasureCard(measure.value, onUndo = { measure.value = measure.value.dropLast(1) },
                    onClear = { measure.value = emptyList() }, onSave = {
                        if (measure.value.size >= 2) {
                            val pts = measure.value.map { TrackPt(it.lat, it.lng, null, System.currentTimeMillis()) }
                            Store.saveTrack(Track(Store.newId(), "Measured " + Geo.formatDist(Geo.pathLength(measure.value)),
                                if (measure.value.size >= 3) pts + pts.first() else pts))
                            toast(ctx, "Saved in Tools › Tracks")
                        }
                    }, onClose = { panel = Panel.NONE })
                Panel.DOWNLOAD -> DownloadCard(mapView, source, center) { panel = Panel.NONE }
                Panel.LAYERS -> LayersCard(source) { panel = Panel.NONE }
                Panel.NONE -> {}
            }
        }
    }
}

private fun line(mv: MapView, pts: List<Pt>, color: Int, width: Float): Overlay = Polyline(mv).apply {
    setPoints(pts.map { gp(it) })
    outlinePaint.color = color
    outlinePaint.strokeWidth = width * mv.context.resources.displayMetrics.density / 2f
    outlinePaint.strokeCap = Paint.Cap.ROUND
    setOnClickListener { _, _, _ -> false }
}

private fun marker(mv: MapView, p: Pt, icon: BitmapDrawable, center: Boolean = false, title: String? = null, onClick: (() -> Unit)? = null): Marker =
    Marker(mv).apply {
        position = gp(p)
        this.icon = icon
        if (center) setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER) else setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
        this.title = title
        setInfoWindow(null as org.osmdroid.views.overlay.infowindow.MarkerInfoWindow?)
        setOnMarkerClickListener { _, _ -> onClick?.invoke(); onClick != null }
    }

@Composable
private fun MapBtn(icon: String, on: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.size(46.dp).clip(RoundedCornerShape(50)).background(if (on) Gold else Color.White).clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) { Text(icon, fontSize = 20.sp) }
}

@Composable
private fun MapSearch(modifier: Modifier, onPick: (SavedPlace) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var q by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<List<SavedPlace>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }
    fun go() {
        if (q.isBlank()) return
        busy = true
        scope.launch {
            results = try { Online.search(ctx, q, GpsEngine.current()) } catch (_: Exception) { emptyList() }
            busy = false
            if (results.isEmpty()) toast(ctx, if (GpsEngine.hasInternet(ctx)) "Nothing found" else "Offline: search finds saved places, earlier searches and coordinates")
        }
    }
    Column(modifier.fillMaxWidth().padding(end = 56.dp)) {
        OutlinedTextField(
            q, { q = it }, Modifier.fillMaxWidth(), singleLine = true,
            placeholder = { Text("Search place, lat,long or plus code") },
            trailingIcon = {
                Row {
                    if (q.isNotEmpty()) TextButton({ q = ""; results = emptyList() }) { Text("✖") }
                    TextButton({ go() }) { Text(if (busy) "…" else "🔍") }
                }
            },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { go() }),
            shape = RoundedCornerShape(28.dp),
            colors = TextFieldDefaults.colors(focusedContainerColor = Color.White, unfocusedContainerColor = Color.White)
        )
        if (results.isNotEmpty()) {
            Card(Modifier.fillMaxWidth().padding(top = 4.dp)) {
                LazyColumn(Modifier.heightIn(max = 300.dp)) {
                    items(results) { r ->
                        val me = GpsEngine.current()
                        Column(Modifier.fillMaxWidth().clickable { onPick(r); results = emptyList() }.padding(12.dp)) {
                            Text(r.name, maxLines = 2, fontSize = 14.sp)
                            Text(Coords.decimal(r.lat, r.lng) + (me?.let { "  ·  " + Geo.formatDist(Geo.dist(it, r.pt)) } ?: ""),
                                fontSize = 11.sp, color = Color.Gray)
                        }
                        HorizontalDivider()
                    }
                }
            }
        }
    }
}

@Composable
private fun PointCard(p: Pt, place: SavedPlace?, scope: kotlinx.coroutines.CoroutineScope, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val me = GpsEngine.current()
    var info by remember(p) { mutableStateOf("") }
    var routeMode by remember { mutableStateOf<Online.Mode?>(null) }
    Card(Modifier.fillMaxWidth().padding(6.dp)) {
        Column(Modifier.padding(12.dp).heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(place?.let { "⭐ " + it.name } ?: "📍 Selected point", fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                TextButton(onClose) { Text("✖") }
            }
            Text(Coords.decimal(p.lat, p.lng), fontFamily = FontFamily.Monospace, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            Text(Coords.dms(p.lat, true) + "  " + Coords.dms(p.lng, false), fontSize = 12.sp)
            Text("UTM " + Coords.format(CoordFormat.UTM, p.lat, p.lng) + "  ·  " + Coords.plusCode(p.lat, p.lng), fontSize = 12.sp)
            if (me != null) Text("📏 " + Geo.formatDist(Geo.dist(me, p)) + " away, direction " +
                String.format(Locale.US, "%.0f° %s", Geo.bearing(me, p), Geo.compassName(Geo.bearing(me, p))), fontSize = 13.sp, color = Navy2)
            place?.note?.takeIf { it.isNotBlank() }?.let { Text("📝 $it", fontSize = 13.sp) }
            if (info.isNotBlank()) Text(info, fontSize = 13.sp, color = GoodGreen, modifier = Modifier.padding(top = 4.dp))
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(top = 6.dp)) {
                if (place == null) Pill("⭐ Save", true) { Nav.saveHere(p) }
                else Pill("✏️ Edit", true) { Nav.edit.value = place }
                Pill("🧭 Guide me") { Nav.guideTo(place ?: SavedPlace(0, "Selected point", lat = p.lat, lng = p.lng)) }
                Pill("🚗 Route") { routeMode = Online.Mode.CAR }
                Pill("📤 Share") { shareText(ctx, locationText(place?.name, p.lat, p.lng, place?.alt, place?.acc)) }
                Pill("📋 Copy") { copy(ctx, Coords.decimal(p.lat, p.lng)) }
                Pill("⛰️ Elevation") {
                    info = "Loading…"
                    scope.launch {
                        val e = withContext(Dispatchers.IO) { Online.elevation(p) }
                        info = e?.let { String.format(Locale.US, "⛰️ Ground elevation: %.0f m", it) } ?: "Needs internet"
                    }
                }
                Pill("🌦️ Weather") {
                    info = "Loading…"
                    scope.launch {
                        info = try { withContext(Dispatchers.IO) { Online.weather(p) } } catch (_: Exception) { "Needs internet" }
                    }
                }
                Pill("🏠 Address") {
                    info = "Loading…"
                    scope.launch { info = withContext(Dispatchers.IO) { Online.address(ctx, p) } ?: "Address needs internet" }
                }
                if (place != null) Pill("🗑️ Delete", color = Color(0xFFC62828)) { Store.deletePlace(place.id); onClose() }
            }
        }
    }
    routeMode?.let { _ ->
        RouteDialog(p, onDismiss = { routeMode = null })
    }
}

@Composable
private fun RouteDialog(to: Pt, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Route from my location") },
        text = {
            Column {
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                Text("Needs internet to plan the route. Save it as a track to use it offline later.", fontSize = 12.sp, color = Color.Gray)
                Online.Mode.values().forEach { m ->
                    Button({
                        val from = GpsEngine.best()
                        if (from == null) { toast(ctx, "Waiting for GPS…"); return@Button }
                        busy = true
                        scope.launch {
                            try {
                                RouteState.result.value = withContext(Dispatchers.IO) { Online.route(m, from, to) }
                                RouteState.target.value = to
                                onDismiss()
                            } catch (e: Exception) {
                                toast(ctx, if (GpsEngine.hasInternet(ctx)) "No route found" else "Route needs internet. Use 🧭 Guide me offline.")
                            }
                            busy = false
                        }
                    }, Modifier.fillMaxWidth().padding(top = 6.dp), enabled = !busy) { Text(m.label) }
                }
            }
        }, confirmButton = { TextButton(onDismiss) { Text("Close") } })
}

@Composable
private fun RouteCard(r: Online.RouteResult) {
    val ctx = LocalContext.current
    var showSteps by remember { mutableStateOf(false) }
    Card(Modifier.fillMaxWidth().padding(6.dp)) {
        Column(Modifier.padding(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("🛣️ " + Geo.formatDist(r.meters) + " · " + Geo.formatTime(r.seconds.toLong()), fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                TextButton({ showSteps = !showSteps }) { Text(if (showSteps) "Hide" else "Steps") }
                TextButton({
                    Store.saveTrack(Track(Store.newId(), "Route " + Geo.formatDist(r.meters),
                        r.points.map { TrackPt(it.lat, it.lng, null, System.currentTimeMillis()) }))
                    toast(ctx, "Saved for offline use (Tools › Tracks)")
                }) { Text("💾") }
                TextButton({ RouteState.result.value = null }) { Text("✖") }
            }
            if (showSteps) Column(Modifier.heightIn(max = 220.dp).verticalScroll(rememberScrollState())) {
                r.steps.forEachIndexed { i, s -> Text("${i + 1}. $s", fontSize = 13.sp, modifier = Modifier.padding(vertical = 2.dp)) }
            }
        }
    }
}

@Composable
private fun MeasureCard(pts: List<Pt>, onUndo: () -> Unit, onClear: () -> Unit, onSave: () -> Unit, onClose: () -> Unit) {
    Card(Modifier.fillMaxWidth().padding(6.dp)) {
        Column(Modifier.padding(12.dp)) {
            Text("📏 Measure — tap the map to add points", fontWeight = FontWeight.Bold)
            Text("Points: ${pts.size}   ·   Distance: ${Geo.formatDist(Geo.pathLength(pts))}")
            if (pts.size >= 3) {
                Text("Perimeter: " + Geo.formatDist(Geo.pathLength(pts + pts.first())))
                Text("Area:\n" + Geo.formatArea(Geo.area(pts)), fontWeight = FontWeight.Medium, color = Navy2)
            }
            Row {
                TextButton(onUndo) { Text("↩ Undo") }
                TextButton(onClear) { Text("Clear") }
                TextButton(onSave) { Text("💾 Save") }
                Spacer(Modifier.weight(1f))
                TextButton(onClose) { Text("Done") }
            }
        }
    }
}

@Composable
private fun LayersCard(cur: MapSource, onClose: () -> Unit) {
    val ctx = LocalContext.current
    Card(Modifier.fillMaxWidth().padding(6.dp)) {
        Column(Modifier.padding(12.dp).heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Map style", fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                TextButton(onClose) { Text("✖") }
            }
            MapSource.values().forEach { s ->
                Row(Modifier.fillMaxWidth().clickable {
                    if (s.needsKey && Store.mapTilerKey.value.isBlank()) {
                        toast(ctx, "Add your free MapTiler key in Tools › Settings first")
                    } else {
                        Store.mapSource.value = s.name; Store.saveSettings(); onClose()
                    }
                }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(if (s == cur) "◉" else "○", color = AppColors.primary, modifier = Modifier.width(24.dp))
                    Text(s.label, fontWeight = if (s == cur) FontWeight.Bold else FontWeight.Normal)
                }
            }
            Text("Every style is kept on your phone for the places you look at, so they open again offline. " +
                "Styles marked “downloadable” can save whole areas with ⬇️.", fontSize = 12.sp, color = Color.Gray)
        }
    }
}

@Composable
private fun DownloadCard(mv: MapView, source: MapSource, center: Pt, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val dl by Downloader.state
    Card(Modifier.fillMaxWidth().padding(6.dp)) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("⬇️ Download this area for offline", fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                TextButton(onClose) { Text("✖") }
            }
            if (dl.running) {
                LinearProgressIndicator(progress = { if (dl.total > 0) dl.done.toFloat() / dl.total else 0f }, modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp))
                Text("${dl.done} / ${dl.total} tiles · zoom ${dl.zoom}")
                OutlinedButton({ Downloader.cancel() }) { Text("Cancel") }
            } else {
                if (dl.message.isNotBlank()) Text(dl.message, color = GoodGreen, fontSize = 13.sp)
                if (source.download) DownloadForm(mv, source, center) else NotDownloadable(source)
            }
        }
    }
}

@Composable
private fun NotDownloadable(source: MapSource) {
    val ctx = LocalContext.current
    Column {
            run {
                Text("“${source.label}” can't be downloaded in bulk (provider rules), but every part you view is kept offline automatically.\n" +
                    "To download a whole area choose a downloadable style:", fontSize = 13.sp)
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(top = 6.dp)) {
                    Pill("🌐 Free satellite", true) { Store.mapSource.value = MapSource.SENTINEL.name; Store.saveSettings() }
                    Pill("🛰️ MapTiler satellite") {
                        if (Store.mapTilerKey.value.isBlank()) toast(ctx, "Add your free MapTiler key in Tools › Settings")
                        else { Store.mapSource.value = MapSource.MT_SATELLITE.name; Store.saveSettings() }
                    }
                    Pill("🗺️ MapTiler streets") {
                        if (Store.mapTilerKey.value.isBlank()) toast(ctx, "Add your free MapTiler key in Tools › Settings")
                        else { Store.mapSource.value = MapSource.MT_STREETS.name; Store.saveSettings() }
                    }
                }
            }
    }
}

@Composable
private fun DownloadForm(mv: MapView, source: MapSource, center: Pt) {
    val ctx = LocalContext.current
    Column {
            val bb = remember(center) { mv.boundingBox }
            val z0 = mv.zoomLevelDouble.toInt().coerceIn(1, source.maxDl)
            var range by remember { mutableStateOf(z0.toFloat()..source.maxDl.toFloat()) }
            var name by remember { mutableStateOf("Area ${Store.areas.size + 1}") }
            val zMin = range.start.toInt(); val zMax = range.endInclusive.toInt()
            val tiles = remember(zMin, zMax, bb) { Downloader.count(bb, zMin, zMax) }
            Text("The area now on screen. Zoom ${zMin}–${zMax} (higher = more detail).", fontSize = 13.sp)
            RangeSlider(range, { range = it }, valueRange = 1f..source.maxDl.toFloat(), steps = source.maxDl - 2)
            Text(String.format(Locale.US, "≈ %,d tiles  ·  ≈ %.0f MB", tiles, tiles * (if (source == MapSource.MT_STREETS || source == MapSource.MT_TOPO) 0.02 else 0.03)),
                fontWeight = FontWeight.Medium, color = if (tiles > 150_000) Color(0xFFC62828) else Navy2)
            if (tiles > 150_000) Text("Too big — zoom in on the map or lower the max zoom.", color = Color(0xFFC62828), fontSize = 12.sp)
            OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Button({
                if (!GpsEngine.hasInternet(ctx)) { toast(ctx, "Connect to internet to download"); return@Button }
                Downloader.start(ctx, mv, source, bb, zMin, zMax, name)
            }, Modifier.fillMaxWidth().padding(top = 6.dp), enabled = tiles in 1..150_000) { Text("Download") }
    }
}

/** Saves map areas into the offline tile store. */
object Downloader {
    data class S(val running: Boolean = false, val done: Int = 0, val total: Int = 0, val zoom: Int = 0, val message: String = "")
    val state = mutableStateOf(S())
    private var task: android.os.AsyncTask<*, *, *>? = null

    private fun tileX(lng: Double, z: Int) = Math.floor((lng + 180) / 360 * (1 shl z)).toLong().coerceIn(0, (1L shl z) - 1)
    private fun tileY(lat: Double, z: Int): Long {
        val r = Math.toRadians(lat.coerceIn(-85.0511, 85.0511))
        return Math.floor((1 - Math.log(Math.tan(r) + 1 / Math.cos(r)) / Math.PI) / 2 * (1 shl z)).toLong().coerceIn(0, (1L shl z) - 1)
    }

    fun count(bb: BoundingBox, zMin: Int, zMax: Int): Int {
        var n = 0L
        for (z in zMin..zMax) {
            val xs = if (bb.lonWest <= bb.lonEast) tileX(bb.lonEast, z) - tileX(bb.lonWest, z) + 1
            else (1L shl z) - tileX(bb.lonWest, z) + tileX(bb.lonEast, z) + 1
            val ys = tileY(bb.latSouth, z) - tileY(bb.latNorth, z) + 1
            n += xs * ys
        }
        return n.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }

    fun start(ctx: Context, mv: MapView, src: MapSource, bb: BoundingBox, zMin: Int, zMax: Int, name: String) {
        try {
            val cm = CacheManager(mv)
            state.value = S(running = true)
            task = cm.downloadAreaAsyncNoUI(ctx, bb, zMin, zMax, object : CacheManager.CacheManagerCallback {
                override fun onTaskComplete() {
                    Store.addArea(OfflineArea(name, bb.latNorth, bb.latSouth, bb.lonEast, bb.lonWest, zMin, zMax, src.name,
                        state.value.total, System.currentTimeMillis()))
                    state.value = S(message = "✅ “$name” saved for offline use")
                }
                override fun updateProgress(progress: Int, currentZoomLevel: Int, zoomMin: Int, zoomMax: Int) {
                    state.value = state.value.copy(done = progress, zoom = currentZoomLevel)
                }
                override fun downloadStarted() {}
                override fun setPossibleTilesInArea(total: Int) { state.value = state.value.copy(total = total) }
                override fun onTaskFailed(errors: Int) {
                    Store.addArea(OfflineArea(name, bb.latNorth, bb.latSouth, bb.lonEast, bb.lonWest, zMin, zMax, src.name,
                        state.value.total - errors, System.currentTimeMillis()))
                    state.value = S(message = "Saved with $errors tiles missing — run again to fill the gaps")
                }
            })
        } catch (e: Exception) {
            state.value = S(message = "Can't download: ${e.message ?: "this map style"}")
        }
    }

    fun cancel() {
        try { task?.cancel(true) } catch (_: Exception) {}
        state.value = S(message = "Cancelled — tiles already saved stay offline")
    }
}
