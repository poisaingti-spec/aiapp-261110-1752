package com.matchcoach.app

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import kotlin.math.abs
import kotlin.math.hypot

data class AnalysisSettings(
    val fps: Int,
    val mode: TileMode,
    val conf: Float,
    val ignoreSelf: Boolean,
    val backend: Backend
)

/** One player seen in one analysed frame. Head box is from the model when it has a head class, else estimated. */
data class FrameDet(
    val trackId: Int, val cls: Int, val conf: Float, val box: Box,
    val head: Box, val headEstimated: Boolean, val dir: String
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("i", trackId); put("c", cls); put("p", (conf * 100).toInt())
        put("b", JSONArray(listOf(box.x1.toInt(), box.y1.toInt(), box.x2.toInt(), box.y2.toInt())))
        put("h", JSONArray(listOf(head.x1.toInt(), head.y1.toInt(), head.x2.toInt(), head.y2.toInt())))
        put("e", headEstimated); put("m", dir)
    }

    companion object {
        private fun box(a: JSONArray) = Box(a.getInt(0).toFloat(), a.getInt(1).toFloat(), a.getInt(2).toFloat(), a.getInt(3).toFloat())
        fun from(o: JSONObject) = FrameDet(
            o.getInt("i"), o.getInt("c"), o.getInt("p") / 100f, box(o.getJSONArray("b")),
            box(o.getJSONArray("h")), o.optBoolean("e", true), o.optString("m", "")
        )
    }
}

object MatchAnalyzer {

    /** Estimated head region from a standing/crouching body box: top-centre ~16 % of the box. */
    fun estimateHead(b: Box): Box {
        val hw = b.w * 0.38f
        val hh = b.h * 0.16f
        return Box(b.cx - hw / 2, b.y1, b.cx + hw / 2, b.y1 + hh)
    }

    suspend fun run(
        ctx: Context, uri: Uri, name: String, s: AnalysisSettings, report: (JobInfo) -> Unit
    ): String = withContext(Dispatchers.Default) {
        val model: File = Models.active(ctx) ?: error("No detection model installed. Import one in the Models tab.")
        var note = ""
        val det = try {
            Detector(model, s.backend)
        } catch (e: Throwable) {
            note = "${s.backend.label} unavailable for this model (${e.message?.take(60)}), used CPU. "
            Detector(model, Backend.CPU)
        }
        val mmr = MediaMetadataRetriever()
        try {
            mmr.setDataSource(ctx, uri)
            val durMs = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            if (durMs <= 0) error("Could not read the video duration.")
            val step = (1000L / s.fps).coerceAtLeast(1L)
            val total = (durMs / step + 1).toInt()
            val tracker = Tracker(maxMissSec = maxOf(1.0, 2.5 / s.fps))
            val frames = JSONArray()
            val trackSummary = HashMap<Int, JSONObject>()

            var w = 0; var h = 0
            var analysed = 0; var withPlayers = 0; var maxPlayers = 0
            var confSum = 0.0; var confN = 0
            var engaged = 0; var onHead = 0; var onBody = 0
            var dySum = 0.0; var adxSum = 0.0
            var farCount = 0; var modelHeads = 0
            var inferSum = 0.0; var decodeSum = 0.0
            var extraDelay = 0L
            val t0 = System.nanoTime()

            var idx = 0
            while (idx < total) {
                ensureActive()
                val tMs = idx * step
                idx++
                val d0 = System.nanoTime()
                val raw = mmr.getFrameAtTime(tMs * 1000, MediaMetadataRetriever.OPTION_CLOSEST) ?: continue
                val bmp = if (raw.config == Bitmap.Config.ARGB_8888) raw else raw.copy(Bitmap.Config.ARGB_8888, false).also { raw.recycle() }
                decodeSum += (System.nanoTime() - d0) / 1e6
                w = bmp.width; h = bmp.height

                val all = det.detect(bmp, s.mode, s.conf)
                bmp.recycle()
                inferSum += det.lastInferMs
                analysed++

                val players = Detector.playerClasses(det.names)
                val headsCls = Detector.headClasses(det.names)
                val heads = all.filter { it.cls in headsCls }
                var bodies = all.filter { it.cls in players }
                if (s.ignoreSelf) {
                    // Third-person view: your own character sits large at the bottom centre.
                    bodies = bodies.filterNot { b ->
                        b.box.cx > w * 0.35f && b.box.cx < w * 0.65f && b.box.cy > h * 0.5f && b.box.h > h * 0.2f
                    }
                }
                val seen = tracker.update(bodies, tMs / 1000.0).filter { it.confirmed }

                val fd = seen.map { tr ->
                    val hb = heads.filter { hd ->
                        tr.box.contains(hd.box.cx, hd.box.cy) && hd.box.cy < tr.box.y1 + tr.box.h * 0.5f
                    }.maxByOrNull { it.conf }
                    if (hb != null) modelHeads++
                    FrameDet(tr.id, tr.cls, tr.conf, tr.box, hb?.box ?: estimateHead(tr.box), hb == null, tr.direction())
                }

                // Crosshair = screen centre (BGMI default). Pick the target closest to it.
                val cx = w / 2f; val cy = h / 2f
                var target: FrameDet? = null
                var bestD = Float.MAX_VALUE
                for (f in fd) {
                    val d = hypot(cx - f.head.cx, cy - f.head.cy) / maxOf(f.box.h, 1f)
                    if (d < bestD) { bestD = d; target = f }
                }
                val fo = JSONObject().put("t", tMs)
                val arr = JSONArray()
                fd.forEach { arr.put(it.toJson()) }
                fo.put("d", arr)
                val tg = target
                if (tg != null && bestD < 3f) {
                    engaged++
                    val oh = tg.head.contains(cx, cy)
                    val ob = tg.box.contains(cx, cy)
                    if (oh) onHead++
                    if (ob) onBody++
                    val dy = (cy - tg.head.cy) / maxOf(tg.box.h, 1f)
                    val dx = (cx - tg.head.cx) / maxOf(tg.box.h, 1f)
                    dySum += dy; adxSum += abs(dx)
                    fo.put("tg", tg.trackId).put("oh", oh).put("ob", ob)
                        .put("dy", (dy * 1000).toInt() / 1000.0).put("dx", (dx * 1000).toInt() / 1000.0)
                }
                frames.put(fo)

                if (fd.isNotEmpty()) withPlayers++
                maxPlayers = maxOf(maxPlayers, fd.size)
                for (f in fd) {
                    confSum += f.conf; confN++
                    if (f.box.h < h * 0.06f) farCount++
                    val ts = trackSummary.getOrPut(f.trackId) {
                        JSONObject().put("id", f.trackId).put("first", tMs).put("frames", 0).put("confSum", 0.0)
                            .put("cls", det.className(f.cls)).put("minH", f.box.h.toInt())
                    }
                    ts.put("last", tMs).put("frames", ts.getInt("frames") + 1)
                        .put("confSum", ts.getDouble("confSum") + f.conf)
                        .put("minH", minOf(ts.getInt("minH"), f.box.h.toInt()))
                }

                // Adaptive scheduling: back off when the phone heats up.
                if (analysed % 20 == 0) {
                    val tl = DeviceInfo.thermalLevel(ctx)
                    extraDelay = when {
                        tl >= 3 -> 250L
                        tl == 2 -> 60L
                        else -> 0L
                    }
                }
                if (extraDelay > 0) delay(extraDelay)

                val elapsed = (System.nanoTime() - t0) / 1e9
                report(
                    JobInfo(
                        running = true, kind = "match", title = name,
                        progress = idx.toFloat() / total,
                        procFps = (analysed / elapsed).toFloat(),
                        inferMs = det.lastInferMs.toFloat(),
                        players = fd.size,
                        avgConf = if (fd.isEmpty()) 0f else fd.map { it.conf }.average().toFloat(),
                        message = note + (if (extraDelay > 0) "Thermal throttle on · " else "") +
                            "frame $idx / $total"
                    )
                )
            }

            val elapsed = (System.nanoTime() - t0) / 1e9
            val stats = JSONObject().apply {
                put("frames", analysed); put("framesWithPlayers", withPlayers); put("maxPlayers", maxPlayers)
                put("uniquePlayers", trackSummary.values.count { it.getInt("frames") >= 2 })
                put("avgConf", if (confN > 0) confSum / confN else 0.0)
                put("engaged", engaged)
                put("onHeadPct", if (engaged > 0) onHead * 100.0 / engaged else 0.0)
                put("onBodyPct", if (engaged > 0) onBody * 100.0 / engaged else 0.0)
                put("meanDy", if (engaged > 0) dySum / engaged else 0.0)
                put("meanAbsDx", if (engaged > 0) adxSum / engaged else 0.0)
                put("farDetections", farCount)
                put("modelHeadPct", if (confN > 0) modelHeads * 100.0 / confN else 0.0)
                put("avgInferMs", if (analysed > 0) inferSum / analysed else 0.0)
                put("avgDecodeMs", if (analysed > 0) decodeSum / analysed else 0.0)
                put("procFps", analysed / elapsed)
                put("elapsedSec", elapsed)
            }
            val id = UUID.randomUUID().toString().take(12)
            val tracks = JSONArray()
            trackSummary.values.sortedBy { it.getLong("first") }.forEach { t ->
                t.put("avgConf", t.getDouble("confSum") / t.getInt("frames")); t.remove("confSum"); tracks.put(t)
            }
            val meta = JSONObject().apply {
                put("id", id); put("type", "match"); put("name", name); put("created", System.currentTimeMillis())
                put("uri", uri.toString()); put("durMs", durMs); put("w", w); put("h", h)
                put("settings", JSONObject().put("fps", s.fps).put("mode", s.mode.label).put("conf", s.conf.toDouble())
                    .put("backend", det.backend.label).put("model", model.name).put("ignoreSelf", s.ignoreSelf))
                put("classes", JSONArray(det.names))
                put("stats", stats)
                put("recs", JSONArray(recommendations(stats)))
                put("tracks", tracks)
                put("note", note)
            }
            Store.save(ctx, meta, frames)
            id
        } finally {
            try { mmr.release() } catch (_: Exception) { }
            det.close()
        }
    }

    fun recommendations(s: JSONObject): List<String> {
        val r = mutableListOf<String>()
        val engaged = s.optInt("engaged")
        if (s.optInt("framesWithPlayers") == 0) {
            r += "No players were detected. Check the model (a gameplay-trained model works far better than the generic starter model) or lower the confidence threshold."
            return r
        }
        if (engaged < 10) {
            r += "Few frames where your crosshair was near a player — record fights, or raise the analysis FPS, to get aim statistics."
        } else {
            val dy = s.optDouble("meanDy")
            val adx = s.optDouble("meanAbsDx")
            val head = s.optDouble("onHeadPct")
            when {
                dy > 0.12 -> r += "Your crosshair sits below head level on average (about ${(dy * 100).toInt()} % of body height). Keep it at head height while moving and pre-aim corners at head level."
                dy < -0.06 -> r += "Your crosshair tends to sit above the head. Lower your resting crosshair slightly."
                else -> r += "Vertical crosshair placement is good — close to head level."
            }
            if (adx > 0.35) r += "Horizontal tracking is loose (average ${(adx * 100).toInt()} % of body height off). Practise strafing-target tracking in the training ground."
            if (head < 10) r += "Crosshair was on the head in only ${head.toInt()} % of engaged frames — try close-range head-level drills."
            else r += "Crosshair was on the head in ${head.toInt()} % of engaged frames."
        }
        if (s.optInt("farDetections") > s.optInt("frames") / 2)
            r += "Many players appeared small on screen (long range). Review whether you could have used a higher scope or closer cover."
        if (s.optDouble("avgInferMs") > 400)
            r += "Analysis was slow — try Full frame mode or a lower analysis FPS, or benchmark another backend in Models."
        return r
    }
}
