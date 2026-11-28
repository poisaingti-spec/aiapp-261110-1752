package com.matchcoach.app

import kotlin.math.max
import kotlin.math.min

data class Box(val x1: Float, val y1: Float, val x2: Float, val y2: Float) {
    val w: Float get() = x2 - x1
    val h: Float get() = y2 - y1
    val cx: Float get() = (x1 + x2) / 2f
    val cy: Float get() = (y1 + y2) / 2f
    val area: Float get() = max(0f, w) * max(0f, h)
    fun contains(x: Float, y: Float) = x >= x1 && x <= x2 && y >= y1 && y <= y2
    fun shift(dx: Float, dy: Float) = Box(x1 + dx, y1 + dy, x2 + dx, y2 + dy)
    fun clamp(w: Float, h: Float) = Box(x1.coerceIn(0f, w), y1.coerceIn(0f, h), x2.coerceIn(0f, w), y2.coerceIn(0f, h))
}

private fun intersection(a: Box, b: Box): Float {
    val ix = max(0f, min(a.x2, b.x2) - max(a.x1, b.x1))
    val iy = max(0f, min(a.y2, b.y2) - max(a.y1, b.y1))
    return ix * iy
}

fun iou(a: Box, b: Box): Float {
    val inter = intersection(a, b)
    val u = a.area + b.area - inter
    return if (u <= 0f) 0f else inter / u
}

/** Intersection over the smaller box — catches a tile-cut half box sitting inside a full one. */
fun overlapSmall(a: Box, b: Box): Float {
    val s = min(a.area, b.area)
    return if (s <= 0f) 0f else intersection(a, b) / s
}

data class Detection(val box: Box, val cls: Int, val conf: Float)

/** Per-class greedy NMS with containment suppression (needed when merging image tiles). */
fun nms(dets: List<Detection>, iouThr: Float = 0.5f, containThr: Float = 0.85f): List<Detection> {
    val out = ArrayList<Detection>()
    for ((_, group) in dets.groupBy { it.cls }) {
        val sorted = group.sortedByDescending { it.conf }.toMutableList()
        while (sorted.isNotEmpty()) {
            val best = sorted.removeAt(0)
            out.add(best)
            sorted.removeAll { iou(it.box, best.box) > iouThr || overlapSmall(it.box, best.box) > containThr }
        }
    }
    return out
}
