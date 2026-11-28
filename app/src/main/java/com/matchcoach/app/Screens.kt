package com.matchcoach.app

import android.content.Intent
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private fun videoDurationMs(ctx: android.content.Context, uri: Uri): Long {
    val m = MediaMetadataRetriever()
    return try {
        m.setDataSource(ctx, uri)
        m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
    } catch (e: Exception) {
        0L
    } finally {
        try { m.release() } catch (_: Exception) { }
    }
}

private fun takeRead(ctx: android.content.Context, u: Uri) {
    try { ctx.contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) { }
}

@Composable
fun JobCard(kind: String, onOpen: (String) -> Unit) {
    val job by Jobs.state.collectAsState()
    if (job.kind != kind && !(job.running)) return
    if (job.kind.isEmpty()) return
    Section(if (job.running) "Running: ${job.title}" else "Last job: ${job.title}") {
        if (job.running) {
            LinearProgressIndicator(progress = { job.progress }, modifier = Modifier.fillMaxWidth())
            Stat("Progress", "${(job.progress * 100).toInt()} %")
            Stat("Processing speed", "${fmt1(job.procFps.toDouble())} frames/s")
            if (job.kind == "match") {
                Stat("Inference latency", "${job.inferMs.toInt()} ms / frame")
                Stat("Players in frame", "${job.players}")
                Stat("Detection confidence", "${(job.avgConf * 100).toInt()} %")
            }
            Text(job.message, style = MaterialTheme.typography.bodySmall)
            OutlinedButton(onClick = { Jobs.cancel() }) { Text("Cancel") }
        } else {
            Text(job.message + (job.error?.let { ": $it" } ?: ""))
            val id = job.lastSessionId
            if (id != null && job.kind == kind) Button(onClick = { onOpen(id) }) { Text("Open result") }
        }
    }
}

// ---------------------------------------------------------------- Analyze

@Composable
fun AnalyzeScreen(onOpen: (String) -> Unit) {
    val ctx = LocalContext.current
    val job by Jobs.state.collectAsState()
    var uri by remember { mutableStateOf<Uri?>(null) }
    var uriName by remember { mutableStateOf("") }
    var durMs by remember { mutableStateOf(0L) }
    var fps by remember { mutableIntStateOf(Prefs.analysisFps(ctx)) }
    var mode by remember { mutableStateOf(Prefs.tileMode(ctx)) }
    var conf by remember { mutableFloatStateOf(Prefs.conf(ctx)) }
    var ignoreSelf by remember { mutableStateOf(Prefs.ignoreSelf(ctx)) }
    var model by remember { mutableStateOf(Models.active(ctx)) }
    LaunchedEffect(Unit) {
        // Bundled model is copied on first launch in the background.
        repeat(10) { if (model == null) { delay(800); model = Models.active(ctx) } }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u ->
        if (u != null) { takeRead(ctx, u); uri = u; uriName = Models.displayName(ctx, u) }
    }
    LaunchedEffect(uri) {
        val u = uri ?: return@LaunchedEffect
        durMs = withContext(Dispatchers.IO) { videoDurationMs(ctx, u) }
    }
    val bench = remember { Bench.load(ctx) }

    Page("Post-match analysis") {
        Text(
            "Load a screen recording of a finished match. Every sampled frame is run through the detector; " +
                "players are tracked and your crosshair placement is measured.",
            style = MaterialTheme.typography.bodyMedium
        )
        Section("Model") {
            val m = model
            if (m == null) Text("No model installed — open the Models tab to import one.", color = Color(0xFFFF8A65))
            else {
                Stat("Active model", m.name)
                Stat("Backend", Prefs.backend(ctx).label)
            }
        }
        Section("Recording") {
            Button(onClick = { picker.launch(arrayOf("video/*")) }) { Text(if (uri == null) "Choose match recording" else "Change recording") }
            if (uri != null) {
                Stat("File", uriName)
                Stat("Length", "${durMs / 60000}:${"%02d".format((durMs / 1000) % 60)}")
            }
        }
        Section("Settings") {
            Text("Analysis FPS (frames sampled per second of video)")
            ChipRow(listOf(2, 5, 10, 15, 30, 60), fps, { "$it" }) { fps = it; Prefs.setAnalysisFps(ctx, it) }
            Text("Long-range detection")
            ChipRow(TileMode.values().toList(), mode, { it.label }) { mode = it; Prefs.setTileMode(ctx, it) }
            Text("Confidence threshold: ${(conf * 100).toInt()} %")
            Slider(value = conf, onValueChange = { conf = it }, onValueChangeFinished = { Prefs.setConf(ctx, conf) }, valueRange = 0.1f..0.8f)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Switch(checked = ignoreSelf, onCheckedChange = { ignoreSelf = it; Prefs.setIgnoreSelf(ctx, it) })
                Text("  Ignore my own character (TPP)")
            }
            val best = bench?.second?.filter { it.ok && it.backend == Prefs.backend(ctx) }?.firstOrNull()
            if (best != null && durMs > 0) {
                val frames = durMs / 1000.0 * fps
                val sec = frames * Bench.frameCostMs(best, mode) / 1000.0
                Text("Estimated time: ~${(sec / 60).toInt()} min ${(sec % 60).toInt()} s for ${frames.toInt()} frames (from your benchmark)",
                    style = MaterialTheme.typography.bodySmall)
            } else Text("Run a benchmark in Models to get time estimates.", style = MaterialTheme.typography.bodySmall)
        }
        Button(
            enabled = uri != null && model != null && !job.running,
            onClick = {
                val u = uri ?: return@Button
                Jobs.startMatch(
                    ctx, u, uriName.ifEmpty { "Match" },
                    AnalysisSettings(fps, mode, conf, ignoreSelf, Prefs.backend(ctx))
                )
            },
            modifier = Modifier.fillMaxWidth()
        ) { Text("Start analysis") }
        JobCard("match", onOpen)
    }
}

// ---------------------------------------------------------------- Sessions

@Composable
fun SessionsScreen(onOpen: (String) -> Unit) {
    val ctx = LocalContext.current
    val job by Jobs.state.collectAsState()
    var refresh by remember { mutableIntStateOf(0) }
    val list = remember(job.running, refresh) { Store.list(ctx) }
    val df = remember { SimpleDateFormat("d MMM, HH:mm", Locale.getDefault()) }
    Page("Sessions") {
        if (list.isEmpty()) Text("No sessions yet. Analyse a match or a recoil clip.")
        list.forEach { s ->
            Card(Modifier.fillMaxWidth().clickable { onOpen(s.id) }) {
                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(if (s.type == "recoil") "Recoil · ${s.json.optString("weapon")}" else "Match", color = MaterialTheme.colorScheme.primary)
                        Text(s.name, style = MaterialTheme.typography.bodyMedium)
                        Text(df.format(Date(s.created)), style = MaterialTheme.typography.bodySmall)
                    }
                    TextButton(onClick = { Store.delete(ctx, s.id); refresh++ }) { Text("Delete") }
                }
            }
        }
    }
}

// ---------------------------------------------------------------- Recoil

@Composable
fun RecoilScreen(onOpen: (String) -> Unit) {
    val ctx = LocalContext.current
    val job by Jobs.state.collectAsState()
    var uri by remember { mutableStateOf<Uri?>(null) }
    var uriName by remember { mutableStateOf("") }
    var durMs by remember { mutableStateOf(0L) }
    var weapon by remember { mutableStateOf(WEAPONS.first()) }
    var menu by remember { mutableStateOf(false) }
    var startS by remember { mutableStateOf("0") }
    var endS by remember { mutableStateOf("") }
    var fps by remember { mutableIntStateOf(30) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u ->
        if (u != null) { takeRead(ctx, u); uri = u; uriName = Models.displayName(ctx, u) }
    }
    LaunchedEffect(uri) {
        val u = uri ?: return@LaunchedEffect
        durMs = withContext(Dispatchers.IO) { videoDurationMs(ctx, u) }
        if (endS.isEmpty()) endS = fmt1(durMs / 1000.0)
    }
    val sessions = remember(job.running) { Store.list(ctx).filter { it.type == "recoil" } }

    Page("Recoil & spray analysis") {
        Text(
            "Record a full spray in the training ground (aim at a textured wall), then choose the clip. " +
                "The app measures how your view moved — recoil minus your compensation.",
            style = MaterialTheme.typography.bodyMedium
        )
        Section("Clip") {
            Button(onClick = { picker.launch(arrayOf("video/*")) }) { Text(if (uri == null) "Choose spray clip" else "Change clip") }
            if (uri != null) Stat("File", "$uriName (${fmt1(durMs / 1000.0)} s)")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(startS, { startS = it }, label = { Text("Spray start (s)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.weight(1f))
                OutlinedTextField(endS, { endS = it }, label = { Text("Spray end (s)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.weight(1f))
            }
            Text("Sample rate (match your recording FPS)")
            ChipRow(listOf(30, 60), fps, { "$it fps" }) { fps = it }
        }
        Section("Weapon") {
            Text("Weapon identification is manual — pick the gun used in this clip.", style = MaterialTheme.typography.bodySmall)
            Column {
                OutlinedButton(onClick = { menu = true }) { Text(weapon) }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    WEAPONS.forEach { w -> DropdownMenuItem(text = { Text(w) }, onClick = { weapon = w; menu = false }) }
                }
            }
        }
        Button(
            enabled = uri != null && !job.running,
            modifier = Modifier.fillMaxWidth(),
            onClick = {
                val u = uri ?: return@Button
                val s = ((startS.toDoubleOrNull() ?: 0.0) * 1000).toLong()
                val e = ((endS.toDoubleOrNull() ?: 0.0) * 1000).toLong()
                Jobs.startRecoil(ctx, u, uriName.ifEmpty { "Spray" }, weapon, s, e, fps)
            }
        ) { Text("Analyse spray") }
        JobCard("recoil", onOpen)
        Section("Weapon comparison") {
            if (sessions.isEmpty()) Text("Analyse sprays with different weapons to compare them here.")
            else {
                Row(Modifier.fillMaxWidth()) {
                    listOf("Weapon", "n", "Climb %", "Drift %", "Score").forEachIndexed { i, h ->
                        Text(h, Modifier.weight(if (i == 0) 2f else 1f), style = MaterialTheme.typography.labelMedium)
                    }
                }
                sessions.groupBy { it.json.optString("weapon") }.forEach { (w, list) ->
                    val ms = list.map { it.json.getJSONObject("metrics") }
                    val cells = listOf(
                        w, "${list.size}", fmt1(ms.map { it.optDouble("vertical") }.average()),
                        fmt1(ms.map { it.optDouble("horizontal") }.average()), "${ms.map { it.optDouble("score") }.average().toInt()}"
                    )
                    Row(Modifier.fillMaxWidth()) {
                        cells.forEachIndexed { i, c -> Text(c, Modifier.weight(if (i == 0) 2f else 1f), style = MaterialTheme.typography.bodySmall) }
                    }
                }
                Text("Climb = net upward movement, Drift = net sideways movement (+ right), as % of screen height. Lower is better control.",
                    style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

// ---------------------------------------------------------------- Models

@Composable
fun ModelsScreen() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var refresh by remember { mutableIntStateOf(0) }
    val models = remember(refresh) { Models.list(ctx) }
    var active by remember(refresh) { mutableStateOf(Models.active(ctx)?.name) }
    var backend by remember { mutableStateOf(Prefs.backend(ctx)) }
    var bench by remember { mutableStateOf(Bench.load(ctx)) }
    var busy by remember { mutableStateOf<String?>(null) }
    var err by remember { mutableStateOf<String?>(null) }
    val importModel = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u ->
        if (u != null) scope.launch {
            busy = "Importing…"
            try {
                val f = withContext(Dispatchers.IO) { Models.import(ctx, u) }
                Prefs.setActiveModel(ctx, f.name); refresh++
            } catch (e: Exception) { err = e.message }
            busy = null
        }
    }
    val importLabels = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u ->
        val m = Models.active(ctx)
        if (u != null && m != null) {
            try { Models.importLabels(ctx, m, u); refresh++ } catch (e: Exception) { err = e.message }
        }
    }
    LaunchedEffect(Unit) { repeat(10) { if (models.isEmpty()) { delay(800); refresh++ } } }

    Page("Models & performance") {
        Section("Installed models") {
            if (models.isEmpty()) Text("No models yet.")
            models.forEach { f ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = f.name == active, onClick = { Prefs.setActiveModel(ctx, f.name); active = f.name })
                    Column(Modifier.weight(1f)) {
                        Text(f.name)
                        Text("${fmt1(f.length() / 1048576.0)} MB" +
                            if (java.io.File(f.parentFile, f.nameWithoutExtension + ".txt").exists()) " · labels file" else "",
                            style = MaterialTheme.typography.bodySmall)
                    }
                    TextButton(onClick = { Models.delete(f); refresh++ }) { Text("Delete") }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { importModel.launch(arrayOf("*/*")) }) { Text("Import .onnx") }
                OutlinedButton(onClick = { importLabels.launch(arrayOf("text/*")) }) { Text("Labels .txt") }
            }
            Text(
                "Use YOLOv8 / YOLO11 / YOLOv5 ONNX exports. A model trained on your own gameplay screenshots with classes " +
                    "like \"enemy\" and \"head\" is far more accurate than the generic starter model (see training/ in the source).",
                style = MaterialTheme.typography.bodySmall
            )
        }
        Section("Inference backend") {
            ChipRow(Backend.values().toList(), backend, { it.label }) { backend = it; Prefs.setBackend(ctx, it) }
            Text("If a backend fails for a model, analysis falls back to CPU automatically.", style = MaterialTheme.typography.bodySmall)
        }
        Section("Benchmark (measured on this phone)") {
            Button(enabled = busy == null && active != null, onClick = {
                val m = Models.active(ctx) ?: return@Button
                scope.launch {
                    busy = "Starting…"
                    val r = withContext(Dispatchers.Default) { Bench.run(m) { s -> busy = s } }
                    Bench.save(ctx, m.name, r)
                    bench = m.name to r
                    busy = null
                }
            }) { Text("Run benchmark") }
            busy?.let { Text(it) }
            err?.let { Text(it, color = Color(0xFFFF8A65)) }
            bench?.let { (name, results) ->
                Text("Model: $name", style = MaterialTheme.typography.bodySmall)
                results.forEach { r ->
                    if (r.ok) {
                        Stat(r.backend.label, "${fmt1(r.meanMs)} ms (p90 ${fmt1(r.p90)})")
                        Text("   load ${r.loadMs} ms · preprocess ${fmt1(r.preMs)} ms · input ${r.input} · ${r.classes} classes",
                            style = MaterialTheme.typography.bodySmall)
                    } else Stat(r.backend.label, "failed: ${r.error}")
                }
                Text(Bench.recommendation(results), style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

// ---------------------------------------------------------------- Monitor

@Composable
fun MonitorScreen() {
    val ctx = LocalContext.current
    var snap by remember { mutableStateOf(DeviceInfo.read(ctx)) }
    var canOverlay by remember { mutableStateOf(Settings.canDrawOverlays(ctx)) }
    var running by remember { mutableStateOf(MonitorService.running) }
    LaunchedEffect(Unit) {
        while (true) {
            snap = DeviceInfo.read(ctx)
            canOverlay = Settings.canDrawOverlays(ctx)
            running = MonitorService.running
            delay(1000)
        }
    }
    Page("Floating monitor") {
        Text(
            "A small movable panel with battery, temperature, thermal state and analysis progress. " +
                "It shows device information only — nothing from the game.",
            style = MaterialTheme.typography.bodyMedium
        )
        Section("Panel") {
            if (!canOverlay) {
                Text("Needs the \"Display over other apps\" permission.")
                Button(onClick = {
                    ctx.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${ctx.packageName}"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }) { Text("Grant permission") }
            } else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(enabled = !running, onClick = {
                    androidx.core.content.ContextCompat.startForegroundService(ctx, Intent(ctx, MonitorService::class.java))
                }) { Text("Start panel") }
                OutlinedButton(enabled = running, onClick = {
                    ctx.startService(Intent(ctx, MonitorService::class.java).setAction(MonitorService.ACTION_STOP))
                }) { Text("Stop panel") }
            }
        }
        Section("Device now") {
            Stat("Battery", "${snap.batteryPct} %${if (snap.charging) " (charging)" else ""}")
            Stat("Battery temperature", "${fmt1(snap.batteryTempC.toDouble())} °C")
            Stat("Thermal status", snap.thermal)
            snap.headroom?.let { Stat("Thermal headroom (10 s)", "%.2f".format(it)) }
            Stat("Display refresh rate", "${snap.refreshHz.toInt()} Hz")
            Stat("Free memory", "${snap.availMemMb} MB")
            if (snap.thermalLevel >= 2) Text("Phone is warm — analysis automatically slows down to protect performance.", color = Color(0xFFFFB300))
        }
    }
}
