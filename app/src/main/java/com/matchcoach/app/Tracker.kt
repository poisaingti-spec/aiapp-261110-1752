package com.matchcoach.app

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max

class Track(val id: Int, var box: Box, var cls: Int, var conf: Float, var lastT: Double) {
    var vx = 0f          // px / s
    var vy = 0f
    var vh = 0f          // box-height change px / s (approach / retreat)
    var hits = 1
    val confirmed: Boolean get() = hits >= 2 || conf >= 0.6f

    /** Plain-language movement direction derived from the velocity estimate. */
    fun direction(): String {
        val h = max(box.h, 1f)
        val horiz = vx / h
        val depth = vh / h
        val parts = mutableListOf<String>()
        if (abs(horiz) > 0.35f) parts += if (horiz > 0) "right" else "left"
        if (abs(depth) > 0.12f) parts += if (depth > 0) "approaching" else "moving away"
        return if (parts.isEmpty()) "still" else parts.joinToString(" + ")
    }
}

/**
 * Lightweight multi-object tracker: constant-velocity prediction, greedy IoU association with a
 * centre-distance fallback for small/fast targets, and a short memory for brief occlusions.
 */
class Tracker(private val iouThr: Float = 0.15f, private val maxMissSec: Double = 1.0) {
    val tracks = mutableListOf<Track>()
    private var nextId = 1

    fun update(dets: List<Detection>, t: Double): List<Track> {
        val preds = tracks.map { tr ->
            val dt = (t - tr.lastT).toFloat()
            tr.box.shift(tr.vx * dt, tr.vy * dt)
        }
        data class Pair3(val ti: Int, val di: Int, val score: Float)
        val pairs = ArrayList<Pair3>()
        for (ti in tracks.indices) for (di in dets.indices) {
            val p = preds[ti]
            val d = dets[di].box
            var s = iou(p, d)
            if (s < iouThr) {
                val dist = hypot(p.cx - d.cx, p.cy - d.cy) / max(max(p.h, d.h), 1f)
                s = if (dist < 1.0f) 0.1f * (1f - dist) else 0f
            }
            if (s > 0f) pairs += Pair3(ti, di, s)
        }
        pairs.sortByDescending { it.score }
        val usedT = HashSet<Int>()
        val usedD = HashSet<Int>()
        for (p in pairs) {
            if (p.ti in usedT || p.di in usedD) continue
            usedT += p.ti; usedD += p.di
            val tr = tracks[p.ti]
            val d = dets[p.di]
            val dt = (t - tr.lastT).toFloat()
            if (dt > 0f) {
                val a = 0.6f
                tr.vx = a * (d.box.cx - tr.box.cx) / dt + (1 - a) * tr.vx
                tr.vy = a * (d.box.cy - tr.box.cy) / dt + (1 - a) * tr.vy
                tr.vh = a * (d.box.h - tr.box.h) / dt + (1 - a) * tr.vh
            }
            tr.box = d.box; tr.cls = d.cls; tr.conf = d.conf; tr.lastT = t; tr.hits++
        }
        tracks.removeAll { it.lastT < t && t - it.lastT > maxMissSec }
        for (di in dets.indices) if (di !in usedD) {
            val d = dets[di]
            tracks += Track(nextId++, d.box, d.cls, d.conf, t)
        }
        return tracks.filter { it.lastT == t }
    }
}
