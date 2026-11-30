package com.sanjoyingti.gps

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.util.Size
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun CameraScreen() {
    val ctx = LocalContext.current
    fun has(p: String) = ContextCompat.checkSelfPermission(ctx, p) == PackageManager.PERMISSION_GRANTED
    val needed = remember {
        buildList {
            add(Manifest.permission.CAMERA)
            if (Build.VERSION.SDK_INT <= 28) add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }.toTypedArray()
    }
    var ok by remember { mutableStateOf(needed.all { has(it) }) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        ok = needed.all { p -> has(p) }
    }
    LaunchedEffect(Unit) { if (!ok) launcher.launch(needed) }
    if (!ok) {
        Column(Modifier.fillMaxSize().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center) {
            Text("📷", fontSize = 64.sp)
            Text("Allow camera (and storage on older phones) to take geotagged photos.", modifier = Modifier.padding(16.dp))
            Button({ launcher.launch(needed) }) { Text("Allow") }
        }
    } else GeoCamera()
}

@OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
@Composable
private fun GeoCamera() {
    val ctx = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val st by GpsEngine.state
    val heading by GpsEngine.heading
    var lens by remember { mutableIntStateOf(CameraSelector.LENS_FACING_BACK) }
    var flash by remember { mutableIntStateOf(ImageCapture.FLASH_MODE_OFF) }
    var busy by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf("") }
    var last by remember { mutableStateOf<Pair<Uri, Bitmap>?>(null) }
    var lastInfo by remember { mutableStateOf<StampInfo?>(null) }
    var address by remember { mutableStateOf<String?>(null) }
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { kotlinx.coroutines.delay(1000); now = System.currentTimeMillis() } }

    val previewView = remember { PreviewView(ctx).apply { scaleType = PreviewView.ScaleType.FIT_CENTER } }
    val capture = remember {
        ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
            .setResolutionSelector(ResolutionSelector.Builder()
                .setResolutionStrategy(ResolutionStrategy(Size(4032, 3024), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER))
                .build())
            .build()
    }
    LaunchedEffect(flash) { capture.flashMode = flash }

    DisposableEffect(lens) {
        val future = ProcessCameraProvider.getInstance(ctx)
        future.addListener({
            try {
                val provider = future.get()
                provider.unbindAll()
                val preview = Preview.Builder().build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
                val sel = CameraSelector.Builder().requireLensFacing(lens).build()
                provider.bindToLifecycle(owner, sel, preview, capture)
            } catch (e: Exception) {
                toast(ctx, "Camera not available: ${e.message}")
            }
        }, ContextCompat.getMainExecutor(ctx))
        onDispose {
            try { if (future.isDone) future.get().unbindAll() } catch (_: Exception) {}
        }
    }

    // Address for the stamp (online only; cached per ~200 m)
    val fix = st.fix
    val key = fix?.let { "%.3f,%.3f".format(Locale.US, it.latitude, it.longitude) }
    LaunchedEffect(key) {
        if (fix != null && Store.stampAddress.value && GpsEngine.hasInternet(ctx)) {
            val a = withContext(Dispatchers.IO) { Online.address(ctx, Pt(fix.latitude, fix.longitude)) }
            if (a != null) address = a
        }
    }

    fun process(src: Bitmap, info: StampInfo) {
        scope.launch {
            try {
                val res = withContext(Dispatchers.Default) {
                    val stamped = Photo.stamp(src, info)
                    val uri = withContext(Dispatchers.IO) { Photo.saveToGallery(ctx, stamped, info) }
                    val ratio = stamped.width.toFloat() / stamped.height
                    val th = Bitmap.createScaledBitmap(stamped, (200 * ratio).toInt().coerceAtLeast(1), 200, true)
                    if (th != stamped) stamped.recycle()
                    uri to th
                }
                last = res; lastInfo = info
                toast(ctx, "📸 Saved to Gallery › Pictures › ${Photo.FOLDER}")
            } catch (e: OutOfMemoryError) {
                toast(ctx, "Photo too large for this phone's memory")
            } catch (e: Exception) {
                toast(ctx, "Couldn't save: ${e.message}")
            }
            busy = false
        }
    }

    val pickGallery = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val info = Photo.infoFrom(GpsEngine.state.value.fix, GpsEngine.bestFix(), GpsEngine.heading.value, address, note)
        if (info == null) { toast(ctx, "Waiting for GPS fix…"); return@rememberLauncherForActivityResult }
        busy = true
        scope.launch {
            val b = withContext(Dispatchers.IO) { try { Photo.loadUpright(ctx, uri) } catch (_: Throwable) { null } }
            if (b == null) { busy = false; toast(ctx, "Can't open that photo") } else process(b, info)
        }
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView({ previewView }, Modifier.fillMaxSize())

        // Header brand strip
        Column(Modifier.align(Alignment.TopCenter).fillMaxWidth().background(Color(0x88000000)).padding(6.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Text("Sanjoy Ingti", style = androidx.compose.ui.text.TextStyle(brush = BrandBrush, fontFamily = FontFamily.Cursive,
                fontWeight = FontWeight.Bold, fontStyle = FontStyle.Italic, fontSize = 22.sp))
            Text("GPS CAMERA • GEOTAG", color = Color.White, fontSize = 10.sp, letterSpacing = 3.sp)
        }

        // Live stamp preview
        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(bottom = 110.dp, start = 8.dp, end = 8.dp)
            .clip(RoundedCornerShape(10.dp)).background(Color(0xA6081429)).padding(10.dp)) {
            if (fix == null) Text("🔎 Waiting for GPS fix… go under open sky", color = Gold)
            else {
                val bf = GpsEngine.bestFix()
                Text(String.format(Locale.US, "Lat %.7f°   Long %.7f°", bf?.lat ?: fix.latitude, bf?.lng ?: fix.longitude), color = Color.White,
                    fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, fontSize = 14.sp)
                Text(listOfNotNull(
                    if (fix.hasAltitude()) String.format(Locale.US, "Alt %.0f m", fix.altitude) else null,
                    bf?.let { if (it.acc < 1f) String.format(Locale.US, "±%.0f cm", it.acc * 100) else String.format(Locale.US, "±%.1f m", it.acc) },
                    bf?.takeIf { it.samples >= 10 }?.let { "🎯 locked" },
                    heading?.let { String.format(Locale.US, "%.0f° %s", it, Geo.compassName(it)) }
                ).joinToString("   "), color = Color.White, fontSize = 12.sp)
                address?.let { Text(it, color = Color(0xFFB3E5FC), fontSize = 11.sp, maxLines = 2) }
                Text(SimpleDateFormat("dd MMM yyyy  hh:mm:ss a", Locale.US).format(Date(now)), color = Gold, fontSize = 12.sp)
            }
            OutlinedTextField(note, { note = it }, Modifier.fillMaxWidth().padding(top = 4.dp), singleLine = true,
                placeholder = { Text("Add a note to the photo (optional)", fontSize = 12.sp) },
                textStyle = androidx.compose.ui.text.TextStyle(color = Color.White, fontSize = 13.sp),
                colors = TextFieldDefaults.colors(focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent))
        }

        // Controls
        Row(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(16.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            // Last photo
            Box(Modifier.size(64.dp).clip(RoundedCornerShape(10.dp)).border(2.dp, Color.White, RoundedCornerShape(10.dp))
                .clickable { last?.let { openUri(ctx, it.first.toString()) } }, contentAlignment = Alignment.Center) {
                last?.let { Image(it.second.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
                    ?: Text("🖼️", fontSize = 24.sp)
            }
            // Shutter
            Box(Modifier.size(78.dp).clip(CircleShape).background(Brush.radialGradient(listOf(Color.White, Gold)))
                .border(4.dp, Color.White, CircleShape)
                .clickable(enabled = !busy) {
                    val info = Photo.infoFrom(GpsEngine.state.value.fix, GpsEngine.bestFix(), GpsEngine.heading.value, address, note)
                    if (info == null) { toast(ctx, "Waiting for GPS fix…"); return@clickable }
                    busy = true
                    capture.takePicture(ContextCompat.getMainExecutor(ctx), object : ImageCapture.OnImageCapturedCallback() {
                        override fun onCaptureSuccess(image: ImageProxy) {
                            val rot = image.imageInfo.rotationDegrees
                            val bmp = try { image.toBitmap() } catch (e: Throwable) { null } finally { image.close() }
                            if (bmp == null) { busy = false; toast(ctx, "Capture failed"); return }
                            scope.launch {
                                val upright = withContext(Dispatchers.Default) {
                                    try { Photo.rotate(bmp, rot) } catch (_: Throwable) { bmp }
                                }
                                process(upright, info)
                            }
                        }
                        override fun onError(exception: ImageCaptureException) {
                            busy = false; toast(ctx, "Capture failed: ${exception.message}")
                        }
                    })
                }, contentAlignment = Alignment.Center) {
                if (busy) CircularProgressIndicator(Modifier.size(36.dp), color = Navy) else Text("📸", fontSize = 30.sp)
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                SmallRound(when (flash) { ImageCapture.FLASH_MODE_ON -> "⚡"; ImageCapture.FLASH_MODE_AUTO -> "🅰️"; else -> "🚫" }) {
                    flash = when (flash) {
                        ImageCapture.FLASH_MODE_OFF -> ImageCapture.FLASH_MODE_AUTO
                        ImageCapture.FLASH_MODE_AUTO -> ImageCapture.FLASH_MODE_ON
                        else -> ImageCapture.FLASH_MODE_OFF
                    }
                }
                Spacer(Modifier.size(6.dp))
                SmallRound("🔄") {
                    lens = if (lens == CameraSelector.LENS_FACING_BACK) CameraSelector.LENS_FACING_FRONT else CameraSelector.LENS_FACING_BACK
                }
            }
        }

        // Side actions
        Column(Modifier.align(Alignment.CenterEnd).padding(end = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SmallRound("🖼️") { pickGallery.launch("image/*") }
            if (last != null && lastInfo != null) SmallRound("⭐") {
                val i = lastInfo!!
                Nav.saveHere(Pt(i.lat, i.lng), i.note.ifBlank { "Photo place" }, i.acc, i.alt, last!!.first.toString())
            }
        }
        Text("🖼️ = geotag a photo from gallery   ⭐ = save last photo's place",
            Modifier.align(Alignment.BottomCenter).padding(bottom = 2.dp), color = Color(0x99FFFFFF), fontSize = 9.sp)
    }
}

@Composable
private fun SmallRound(icon: String, onClick: () -> Unit) {
    Box(Modifier.size(46.dp).clip(CircleShape).background(Color(0x99000000)).border(1.dp, Color.White, CircleShape)
        .clickable(onClick = onClick), contentAlignment = Alignment.Center) { Text(icon, fontSize = 20.sp) }
}
