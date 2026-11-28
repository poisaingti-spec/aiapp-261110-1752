package com.matchcoach.app

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import kotlin.math.abs
import kotlin.math.sqrt

val WEAPONS = listOf(
    "M416", "AKM", "Beryl M762", "SCAR-L", "AUG", "Groza", "M16A4", "ACE32", "QBZ",
    "UMP45", "Vector", "Tommy Gun", "Uzi", "PP-19 Bizon", "DP-28", "M249", "Mini14", "SKS", "Other"
)

/**
 * Measures how the view moves during a spray in a recorded clip. Global camera motion between
 * consecutive frames is found with block matching on several textured patches away from the
 * centre (muzzle flash, crosshair) and the HUD. Result = net crosshair path, i.e. weapon recoil
 * minus your own compensation. Lower numbers = better spray control.
 */
object RecoilAnalyzer {
    private const val GW = 480

    fun frameScaled(mmr: MediaMetadataRetriever, us: Long, maxW: Int): Bitmap? {
        val b = if (Build.VERSION.SDK_INT >= 27)
            mmr.getScaledFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST, maxW, maxW)
        else mmr.getFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST)
        return b
    }

    private fun gray(bmp: Bitmap, gw: Int, gh: Int): IntArray {
        val s = Bitmap.createScaledBitmap(bmp, gw, gh, true)
        val px = IntArray(gw * gh)
        s.getPixels(px, 0, gw, 0, 0, gw, gh)
        if (s !== bmp) s.recycle()
        for (i in px.indices) {
            val p = px[i]
            px[i] = (((p shr 16) and 0xFF) * 77 + ((p shr 8) and 0xFF) * 150 + (p and 0xFF) * 29) shr 8
        }
        return px
    }

    /** Scene shift (dx, dy) in pixels from frame a to frame b, or null when there is too little texture. */
    fun shift(a: IntArray, b: IntArray, w: Int, h: Int, r: Int = 20, p: Int = 12): Pair<Float, Float>? {
        val centres = listOf(
            0.22f to 0.30f, 0.78f to 0.30f, 0.15f to 0.55f, 0.85f to 0.55f,
            0.35f to 0.18f, 0.65f to 0.18f, 0.50f to 0.14f
        )
        val dxs = ArrayList<Int>()
        val dys = ArrayList<Int>()
        for ((fx, fy) in centres) {
            val cx = (fx * w).toInt()
            val cy = (fy * h).toInt()
            if (cx - p - r < 0 || cx + p + r >= w || cy - p - r < 0 || cy + p + r >= h) continue
            // Texture check: flat sky / walls give unreliable matches.
            var sum = 0L; var sq = 0L
            for (y in -p until p) for (x in -p until p) {
                val v = a[(cy + y) * w + cx + x]; sum += v; sq += v.toLong() * v
            }
            val n = 4L * p * p
            val variance = sq / n - (sum / n) * (sum / n)
            if (variance < 60) continue
            var best = Long.MAX_VALUE
            var bdx = 0; var bdy = 0
            for (dy in -r..r) for (dx in -r..r) {
                var sad = 0L
                for (y in -p until p) {
                    val ra = (cy + y) * w + cx
                    val rb = (cy + y + dy) * w + cx + dx
                    for (x in -p until p) sad += abs(a[ra + x] - b[rb + x])
                    if (sad >= best) break
                }
                if (sad < best) { best = sad; bdx = dx; bdy = dy }
            }
            if (best / n > 28) continue
            dxs += bdx; dys += bdy
        }
        if (dxs.size < 2) return null
        dxs.sort(); dys.sort()
        return dxs[dxs.size / 2].toFloat() to dys[dys.size / 2].toFloat()
    }

    suspend fun run(
        ctx: Context, uri: Uri, name: String, weapon: String, startMs: Long, endMs: Long, fps: Int,
        report: (JobInfo) -> Unit
    ): String = withContext(Dispatchers.Default) {
        val mmr = MediaMetadataRetriever()
        try {
            mmr.setDataSource(ctx, uri)
            val durMs = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val end = if (endMs <= 0 || endMs > durMs) durMs else endMs
            val start = startMs.coerceIn(0, maxOf(0, end - 100))
            val step = 1000.0 / fps
            val total = ((end - start) / step).toInt().coerceAtLeast(1)
            var prev: IntArray? = null
            var gh = 0
            var aimX = 0f; var aimY = 0f
            val pts = JSONArray().put(JSONArray(listOf(0.0, 0.0)))
            val stepsX = ArrayList<Float>()
            var dropped = 0
            var maxHoriz = 0f
            val t0 = System.nanoTime()
            for (i in 0..total) {
                ensureActive()
                val tMs = start + i * step
                val bmp = frameScaled(mmr, (tMs * 1000).toLong(), 960)
                if (bmp == null) { dropped++; continue }
                if (gh == 0) gh = (GW * bmp.height / bmp.width.toFloat()).toInt()
                val g = gray(bmp, GW, gh)
                bmp.recycle()
                val pv = prev
                if (pv != null) {
                    val sft = shift(pv, g, GW, gh)
                    if (sft == null) dropped++ else {
                        // Scene moving down = aim moved up. Units: % of frame height.
                        val sx = -sft.first / gh * 100f
                        val sy = sft.second / gh * 100f
                        aimX += sx; aimY += sy
                        stepsX += sx
                        maxHoriz = maxOf(maxHoriz, abs(aimX))
                        pts.put(JSONArray(listOf((aimX * 100).toInt() / 100.0, (aimY * 100).toInt() / 100.0)))
                    }
                }
                prev = g
                val el = (System.nanoTime() - t0) / 1e9
                report(
                    JobInfo(
                        running = true, kind = "recoil", title = "$weapon spray", progress = i.toFloat() / total,
                        procFps = (i / maxOf(el, 0.001)).toFloat(), message = "frame $i / $total"
                    )
                )
            }
            val mean = if (stepsX.isEmpty()) 0f else stepsX.average().toFloat()
            val jitter = if (stepsX.size < 2) 0f else sqrt(stepsX.map { (it - mean) * (it - mean) }.average()).toFloat()
            val score = (100f - (abs(aimY) * 4f + abs(aimX) * 6f + maxHoriz * 3f + jitter * 40f)).coerceIn(0f, 100f)
            val metrics = JSONObject().apply {
                put("vertical", aimY.toDouble()); put("horizontal", aimX.toDouble())
                put("maxHoriz", maxHoriz.toDouble()); put("jitter", jitter.toDouble())
                put("score", score.toDouble()); put("frames", total + 1); put("dropped", dropped)
                put("durationMs", end - start)
            }
            val id = UUID.randomUUID().toString().take(12)
            val meta = JSONObject().apply {
                put("id", id); put("type", "recoil"); put("name", name); put("weapon", weapon)
                put("created", System.currentTimeMillis()); put("uri", uri.toString())
                put("startMs", start); put("endMs", end); put("fps", fps)
                put("points", pts); put("metrics", metrics); put("recs", JSONArray(recommendations(metrics)))
            }
            Store.save(ctx, meta, null)
            id
        } finally {
            try { mmr.release() } catch (_: Exception) { }
        }
    }

    fun recommendations(m: JSONObject): List<String> {
        val r = mutableListOf<String>()
        val v = m.optDouble("vertical")
        val hz = m.optDouble("horizontal")
        val j = m.optDouble("jitter")
        val dropped = m.optInt("dropped"); val frames = m.optInt("frames")
        if (frames > 0 && dropped > frames / 3)
            r += "Many frames had too little texture to measure. Spray at a detailed wall or the training-ground target board."
        when {
            v > 4 -> r += "Crosshair climbed ${"%.1f".format(v)} % of screen height — pull down more, or raise vertical/gyro sensitivity for this scope."
            v > 1.5 -> r += "Slight upward climb (${"%.1f".format(v)} %). Small extra pull-down will tighten the spray."
            v < -1.5 -> r += "You pulled down too far (${"%.1f".format(-v)} %) — ease off the pull-down."
            else -> r += "Vertical control is good for this spray."
        }
        if (abs(hz) > 1.5) r += "Spray drifted to the ${if (hz > 0) "right" else "left"} by ${"%.1f".format(abs(hz))} % — counter-pull the other way, or try a grip/compensator that reduces horizontal recoil."
        if (j > 0.35) r += "Side-to-side shake is high. Try a steadier grip (thumb position, gyro smoothing) and an angled/half grip."
        return r
    }
}
