package com.matchcoach.app

import android.graphics.Bitmap
import android.graphics.Paint
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.max

private class FrameView(val tMs: Long, val dets: List<FrameDet>, val target: Int, val onHead: Boolean)

private fun parseFrames(a: JSONArray): List<FrameView> = (0 until a.length()).map { i ->
    val o = a.getJSONObject(i)
    val d = o.getJSONArray("d")
    FrameView(
        o.getLong("t"), (0 until d.length()).map { FrameDet.from(d.getJSONObject(it)) },
        o.optInt("tg", -1), o.optBoolean("oh", false)
    )
}

@Composable
fun SessionDetail(id: String, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val meta = remember(id) { Store.meta(ctx, id) }
    Page(meta?.name ?: "Session") {
        TextButton(onClick = onBack) { Text("← Back") }
        when {
            meta == null -> Text("Session not found.")
            meta.type == "recoil" -> RecoilResult(meta.json)
            else -> MatchResult(id, meta.json)
        }
    }
}

@Composable
private fun MatchResult(id: String, m: JSONObject) {
    val ctx = LocalContext.current
    val s = m.getJSONObject("stats")
    val set = m.getJSONObject("settings")
    val classes = m.optJSONArray("classes")
    fun cname(c: Int) = classes?.optString(c)?.ifEmpty { null } ?: "class $c"
    val frames by produceState<List<FrameView>?>(null, id) {
        value = withContext(Dispatchers.IO) { Store.frames(ctx, id)?.let { parseFrames(it) } ?: emptyList() }
    }

    Section("Summary") {
        Stat("Frames analysed", "${s.optInt("frames")}")
        Stat("Frames with visible players", "${s.optInt("framesWithPlayers")}")
        Stat("Distinct players tracked", "${s.optInt("uniquePlayers")}")
        Stat("Most players in one frame", "${s.optInt("maxPlayers")}")
        Stat("Average confidence", "${(s.optDouble("avgConf") * 100).toInt()} %")
        Stat("Long-range detections", "${s.optInt("farDetections")}")
        Stat("Enemy health", "Unknown (not readable from footage)")
    }
    Section("Crosshair placement") {
        Stat("Frames near a target", "${s.optInt("engaged")}")
        Stat("On head", "${fmt1(s.optDouble("onHeadPct"))} %")
        Stat("On body", "${fmt1(s.optDouble("onBodyPct"))} %")
        val dy = s.optDouble("meanDy")
        Stat("Avg vertical offset", "${fmt1(abs(dy) * 100)} % of body ${if (dy >= 0) "below" else "above"} head")
        Stat("Avg horizontal offset", "${fmt1(s.optDouble("meanAbsDx") * 100)} % of body height")
        Stat("Head boxes from model", "${fmt1(s.optDouble("modelHeadPct"))} % (rest estimated)")
    }
    Section("Recommendations") {
        val r = m.optJSONArray("recs")
        if (r != null) for (i in 0 until r.length()) Text("• " + r.getString(i))
    }
    Section("Performance") {
        Stat("Model / backend", "${set.optString("model")} · ${set.optString("backend")}")
        Stat("Mode / sample rate", "${set.optString("mode")} · ${set.optInt("fps")} fps")
        Stat("Avg inference", "${fmt1(s.optDouble("avgInferMs"))} ms / frame")
        Stat("Avg frame decode", "${fmt1(s.optDouble("avgDecodeMs"))} ms")
        Stat("Processing speed", "${fmt1(s.optDouble("procFps"))} frames/s")
        Stat("Total time", "${s.optDouble("elapsedSec").toInt()} s")
        m.optString("note").takeIf { it.isNotEmpty() }?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    }

    val fl = frames
    if (fl == null) Text("Loading frames…")
    else if (fl.isNotEmpty()) FrameViewer(Uri.parse(m.getString("uri")), m.optInt("w", 1), m.optInt("h", 1), fl, ::cname)

    Section("Detection history (tracked players)") {
        val t = m.optJSONArray("tracks") ?: JSONArray()
        val n = minOf(t.length(), 150)
        for (i in 0 until n) {
            val o = t.getJSONObject(i)
            if (o.getInt("frames") < 2) continue
            Text(
                "#${o.getInt("id")} ${o.optString("cls")} · ${fmt1(o.getLong("first") / 1000.0)}–${fmt1(o.optLong("last") / 1000.0)} s · " +
                    "${o.getInt("frames")} frames · ${(o.optDouble("avgConf") * 100).toInt()} % · min ${o.optInt("minH")} px tall",
                style = MaterialTheme.typography.bodySmall
            )
        }
        if (t.length() > n) Text("…and ${t.length() - n} more", style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun FrameViewer(uri: Uri, w: Int, h: Int, frames: List<FrameView>, cname: (Int) -> String) {
    val ctx = LocalContext.current
    val mmr = remember(uri) { MediaMetadataRetriever().apply { try { setDataSource(ctx, uri) } catch (_: Exception) { } } }
    val lock = remember { Mutex() }
    DisposableEffect(uri) { onDispose { try { mmr.release() } catch (_: Exception) { } } }
    // Default to the first frame that has players in it.
    var pos by remember { mutableFloatStateOf(max(0, frames.indexOfFirst { it.dets.isNotEmpty() }).toFloat()) }
    val idx = pos.toInt().coerceIn(0, frames.size - 1)
    val f = frames[idx]
    val bmp by produceState<Bitmap?>(null, idx) {
        delay(120)
        value = withContext(Dispatchers.IO) {
            lock.withLock { try { RecoilAnalyzer.frameScaled(mmr, f.tMs * 1000, 1280) } catch (e: Exception) { null } }
        }
    }
    val label = remember { Paint().apply { textSize = 26f; isAntiAlias = true } }

    Section("Frame viewer") {
        Text("${fmt1(f.tMs / 1000.0)} s · ${f.dets.size} players", style = MaterialTheme.typography.bodySmall)
        Box(Modifier.fillMaxWidth().aspectRatio(w.toFloat() / max(h, 1))) {
            bmp?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds) }
            Canvas(Modifier.fillMaxSize()) {
                val sx = size.width / w
                val sy = size.height / h
                for (d in f.dets) {
                    val col = if (d.trackId == f.target) Color(0xFFFFB300) else Color(0xFFFF5252)
                    drawRect(col, Offset(d.box.x1 * sx, d.box.y1 * sy), Size(d.box.w * sx, d.box.h * sy), style = Stroke(3f))
                    drawRect(
                        Color(0xFF4FC3F7), Offset(d.head.x1 * sx, d.head.y1 * sy), Size(d.head.w * sx, d.head.h * sy),
                        style = Stroke(2f, pathEffect = if (d.headEstimated) PathEffect.dashPathEffect(floatArrayOf(8f, 6f)) else null)
                    )
                    label.color = col.toArgb()
                    drawContext.canvas.nativeCanvas.drawText(
                        "#${d.trackId} ${(d.conf * 100).toInt()}% ${d.dir}", d.box.x1 * sx, d.box.y1 * sy - 6f, label
                    )
                }
                val c = Offset(size.width / 2, size.height / 2)
                val cc = if (f.onHead) Color(0xFF69F0AE) else Color.White
                drawLine(cc, c - Offset(14f, 0f), c + Offset(14f, 0f), 2f)
                drawLine(cc, c - Offset(0f, 14f), c + Offset(0f, 14f), 2f)
            }
        }
        Slider(value = pos, onValueChange = { pos = it }, valueRange = 0f..max(1, frames.size - 1).toFloat())
        Text("Red = player, amber = target nearest your crosshair, blue = head (dashed = estimated).",
            style = MaterialTheme.typography.bodySmall)
        f.dets.forEach { d ->
            Text(
                "#${d.trackId} ${cname(d.cls)} · ${(d.conf * 100).toInt()} % · centre (${d.box.cx.toInt()}, ${d.box.cy.toInt()}) · " +
                    "${d.box.w.toInt()}×${d.box.h.toInt()} px · ${d.dir} · health: Unknown",
                style = MaterialTheme.typography.bodySmall
            )
        }
    }
}

@Composable
private fun RecoilResult(m: JSONObject) {
    val met = m.getJSONObject("metrics")
    val pts = m.getJSONArray("points")
    Section("${m.optString("weapon")} spray") {
        Stat("Control score", "${met.optDouble("score").toInt()} / 100")
        Stat("Vertical climb", "${fmt1(met.optDouble("vertical"))} % of screen")
        Stat("Horizontal drift", "${fmt1(met.optDouble("horizontal"))} % (+ = right)")
        Stat("Max sideways deviation", "${fmt1(met.optDouble("maxHoriz"))} %")
        Stat("Shake (per-frame)", "%.2f".format(met.optDouble("jitter")))
        Stat("Spray length", "${fmt1(met.optLong("durationMs") / 1000.0)} s · ${met.optInt("frames")} frames")
        if (met.optInt("dropped") > 0) Stat("Unmeasurable frames", "${met.optInt("dropped")}")
    }
    Section("Spray path (your crosshair)") {
        val xs = (0 until pts.length()).map { pts.getJSONArray(it).getDouble(0).toFloat() }
        val ys = (0 until pts.length()).map { pts.getJSONArray(it).getDouble(1).toFloat() }
        val range = max(2f, max(xs.maxOfOrNull { abs(it) } ?: 0f, ys.maxOfOrNull { abs(it) } ?: 0f)) * 1.2f
        Canvas(Modifier.fillMaxWidth().height(260.dp)) {
            val cx = size.width / 2
            val cy = size.height / 2
            val k = minOf(size.width, size.height) / 2 / range
            drawLine(Color(0x55FFFFFF), Offset(cx, 0f), Offset(cx, size.height), 1f)
            drawLine(Color(0x55FFFFFF), Offset(0f, cy), Offset(size.width, cy), 1f)
            for (i in 1 until xs.size) {
                val t = i.toFloat() / xs.size
                drawLine(
                    Color(1f, 1f - t * 0.8f, 0.2f),
                    Offset(cx + xs[i - 1] * k, cy - ys[i - 1] * k), Offset(cx + xs[i] * k, cy - ys[i] * k), 4f
                )
            }
            drawCircle(Color(0xFF69F0AE), 6f, Offset(cx, cy))
        }
        Text("Green dot = start. Path goes up when your aim climbed. Scale ±${fmt1(range.toDouble())} % of screen height.",
            style = MaterialTheme.typography.bodySmall)
    }
    Section("Practice recommendations") {
        val r = m.optJSONArray("recs")
        if (r != null) for (i in 0 until r.length()) Text("• " + r.getString(i))
    }
}
