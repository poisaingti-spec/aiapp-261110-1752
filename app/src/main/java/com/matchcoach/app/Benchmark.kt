package com.matchcoach.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.random.Random

data class BenchResult(
    val backend: Backend, val ok: Boolean, val error: String?, val loadMs: Long,
    val meanMs: Double, val p50: Double, val p90: Double, val preMs: Double, val input: String, val classes: Int
) {
    fun toJson(): JSONObject = JSONObject().put("b", backend.name).put("ok", ok).put("err", error ?: "")
        .put("load", loadMs).put("mean", meanMs).put("p50", p50).put("p90", p90).put("pre", preMs)
        .put("in", input).put("nc", classes)

    companion object {
        fun from(o: JSONObject) = BenchResult(
            runCatching { Backend.valueOf(o.getString("b")) }.getOrDefault(Backend.CPU), o.getBoolean("ok"),
            o.optString("err").ifEmpty { null }, o.optLong("load"), o.optDouble("mean"), o.optDouble("p50"),
            o.optDouble("p90"), o.optDouble("pre"), o.optString("in"), o.optInt("nc")
        )
    }
}

/** Real on-device measurements: each backend is loaded, warmed up and timed on this phone. */
object Bench {
    fun run(model: File, runs: Int = 15, onStep: (String) -> Unit = {}): List<BenchResult> {
        // Synthetic 1440p frame (S25 Ultra screen-recording size) for the preprocessing cost.
        val frame = Bitmap.createBitmap(2560, 1440, Bitmap.Config.ARGB_8888)
        val c = Canvas(frame)
        val p = Paint()
        val rnd = Random(1)
        for (i in 0 until 300) {
            p.color = Color.rgb(rnd.nextInt(256), rnd.nextInt(256), rnd.nextInt(256))
            val x = rnd.nextInt(2500).toFloat(); val y = rnd.nextInt(1400).toFloat()
            c.drawRect(x, y, x + rnd.nextInt(10, 200), y + rnd.nextInt(10, 200), p)
        }
        val out = Backend.values().map { b ->
            onStep("Benchmarking ${b.label}…")
            try {
                val l0 = System.nanoTime()
                Detector(model, b).use { d ->
                    val load = (System.nanoTime() - l0) / 1_000_000
                    d.benchmark(3) // warm-up
                    val times = d.benchmark(runs).sorted()
                    val f0 = System.nanoTime()
                    d.detect(frame, TileMode.FULL, 0.99f)
                    val full = (System.nanoTime() - f0) / 1e6
                    BenchResult(
                        b, true, null, load, times.average(), times[times.size / 2],
                        times[(times.size * 9 / 10).coerceAtMost(times.size - 1)],
                        (full - d.lastInferMs).coerceAtLeast(0.0), "${d.inW}×${d.inH}", d.names.size
                    )
                }
            } catch (e: Throwable) {
                BenchResult(b, false, (e.message ?: e.toString()).take(140), 0, 0.0, 0.0, 0.0, 0.0, "", 0)
            }
        }
        frame.recycle()
        return out
    }

    fun save(ctx: android.content.Context, model: String, r: List<BenchResult>) {
        val o = JSONObject().put("model", model).put("time", System.currentTimeMillis())
            .put("results", JSONArray(r.map { it.toJson() }))
        Prefs.setBenchJson(ctx, o.toString())
    }

    fun load(ctx: android.content.Context): Pair<String, List<BenchResult>>? {
        val s = Prefs.benchJson(ctx) ?: return null
        return try {
            val o = JSONObject(s)
            val a = o.getJSONArray("results")
            o.getString("model") to (0 until a.length()).map { BenchResult.from(a.getJSONObject(it)) }
        } catch (e: Exception) {
            null
        }
    }

    /** Estimated per-frame cost (ms) for a backend and tile mode, plus ~decode time for 1440p frames. */
    fun frameCostMs(r: BenchResult, mode: TileMode): Double = r.meanMs * mode.passes + r.preMs * mode.passes + 90.0

    fun recommendation(results: List<BenchResult>): String {
        val ok = results.filter { it.ok }
        if (ok.isEmpty()) return "No backend could run this model."
        val best = ok.minBy { it.meanMs }
        val sb = StringBuilder("Fastest on this phone: ${best.backend.label} (${"%.1f".format(best.meanMs)} ms per pass). ")
        for (m in TileMode.values()) {
            val fps = 1000.0 / frameCostMs(best, m)
            sb.append("${m.label}: ≈${"%.1f".format(fps)} analysed frames/s. ")
        }
        val tiled = 1000.0 / frameCostMs(best, TileMode.T2X2)
        sb.append(
            if (tiled >= 4) "Tiled 2×2 is affordable — use it for best long-range accuracy."
            else "Use Full frame for long recordings; Tiled only for short clips."
        )
        return sb.toString()
    }
}
