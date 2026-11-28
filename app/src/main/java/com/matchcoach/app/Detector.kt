package com.matchcoach.app

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import java.io.Closeable
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.roundToInt

enum class Backend(val label: String) {
    CPU("CPU"),
    XNNPACK("XNNPACK (optimised CPU)"),
    NNAPI("NNAPI (GPU / NPU)")
}

/**
 * Small-object strategy. Tiled modes run the full frame plus overlapping crops, so distant
 * players get more model pixels. Cost scales with [passes].
 */
enum class TileMode(val label: String, val cols: Int, val rows: Int) {
    FULL("Full frame", 1, 1),
    T2X2("Tiled 2×2 + full", 2, 2),
    T3X2("Tiled 3×2 + full", 3, 2);

    val passes: Int get() = if (this == FULL) 1 else cols * rows + 1
}

/**
 * YOLO detector on ONNX Runtime Mobile. Understands the common export layouts:
 *  - YOLOv8 / YOLO11  : [1, 4+nc, N]
 *  - YOLOv5 / v7      : [1, N, 5+nc]  (objectness)
 *  - end-to-end (v10 / nms=True) : [1, N, 6]  x1,y1,x2,y2,score,class
 * Not thread-safe: use one instance per worker.
 */
class Detector(modelFile: File, val backend: Backend, threads: Int = 4) : Closeable {
    private val env: OrtEnvironment = OrtEnvironment.getEnvironment()
    private val session: OrtSession
    val inputName: String
    val inW: Int
    val inH: Int
    var names: List<String> = emptyList()
        private set
    private val buf: FloatBuffer
    private val canvasBmp: Bitmap
    private val pixels: IntArray
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private var lastRunMs = 0.0

    /** Pure model time of the last [detect] call, summed over all passes. */
    var lastInferMs = 0.0
        private set

    init {
        val opts = OrtSession.SessionOptions()
        opts.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        when (backend) {
            Backend.CPU -> opts.setIntraOpNumThreads(threads)
            Backend.XNNPACK -> {
                opts.setIntraOpNumThreads(1)
                opts.addXnnpack(mapOf("intra_op_num_threads" to threads.toString()))
            }
            Backend.NNAPI -> {
                opts.setIntraOpNumThreads(threads)
                opts.addNnapi()
            }
        }
        session = env.createSession(modelFile.absolutePath, opts)
        inputName = session.inputNames.first()
        val shape = (session.inputInfo[inputName]!!.info as TensorInfo).shape
        inH = shape.getOrNull(2)?.takeIf { it > 0 }?.toInt() ?: 640
        inW = shape.getOrNull(3)?.takeIf { it > 0 }?.toInt() ?: 640
        val sidecar = File(modelFile.parentFile, modelFile.nameWithoutExtension + ".txt")
        val meta = try {
            session.metadata.customMetadata["names"]
        } catch (e: Exception) {
            null
        }
        names = when {
            sidecar.exists() -> sidecar.readLines().map { it.trim() }.filter { it.isNotEmpty() }
            meta != null -> parseNames(meta)
            else -> emptyList()
        }
        buf = ByteBuffer.allocateDirect(4 * 3 * inW * inH).order(ByteOrder.nativeOrder()).asFloatBuffer()
        canvasBmp = Bitmap.createBitmap(inW, inH, Bitmap.Config.ARGB_8888)
        pixels = IntArray(inW * inH)
    }

    fun className(c: Int): String = names.getOrNull(c) ?: "class $c"

    fun detect(frame: Bitmap, mode: TileMode, conf: Float, iouThr: Float = 0.5f): List<Detection> {
        val all = ArrayList<Detection>()
        var total = 0.0
        for (r in regions(frame.width, frame.height, mode)) {
            all += runRegion(frame, r, conf)
            total += lastRunMs
        }
        lastInferMs = total
        val fw = frame.width.toFloat()
        val fh = frame.height.toFloat()
        return nms(all, iouThr).map { it.copy(box = it.box.clamp(fw, fh)) }.filter { it.box.w > 1f && it.box.h > 1f }
    }

    /** Times the model alone on the current input buffer. Returns per-run milliseconds. */
    fun benchmark(runs: Int): DoubleArray {
        val shape = longArrayOf(1, 3, inH.toLong(), inW.toLong())
        val out = DoubleArray(runs)
        for (i in 0 until runs) {
            buf.rewind()
            val t0 = System.nanoTime()
            OnnxTensor.createTensor(env, buf, shape).use { t ->
                session.run(mapOf(inputName to t)).use { }
            }
            out[i] = (System.nanoTime() - t0) / 1e6
        }
        return out
    }

    private fun runRegion(src: Bitmap, r: Rect, conf: Float): List<Detection> {
        val scale = minOf(inW.toFloat() / r.width(), inH.toFloat() / r.height())
        val nw = r.width() * scale
        val nh = r.height() * scale
        val padX = (inW - nw) / 2f
        val padY = (inH - nh) / 2f
        val c = Canvas(canvasBmp)
        c.drawColor(Color.rgb(114, 114, 114))
        c.drawBitmap(src, r, RectF(padX, padY, padX + nw, padY + nh), paint)
        canvasBmp.getPixels(pixels, 0, inW, 0, 0, inW, inH)
        val area = inW * inH
        for (i in 0 until area) {
            val p = pixels[i]
            buf.put(i, ((p shr 16) and 0xFF) / 255f)
            buf.put(area + i, ((p shr 8) and 0xFF) / 255f)
            buf.put(2 * area + i, (p and 0xFF) / 255f)
        }
        buf.rewind()
        val t0 = System.nanoTime()
        val raw: List<Detection> = OnnxTensor.createTensor(env, buf, longArrayOf(1, 3, inH.toLong(), inW.toLong())).use { tsr ->
            session.run(mapOf(inputName to tsr)).use { res ->
                lastRunMs = (System.nanoTime() - t0) / 1e6
                val out = res.get(0) as OnnxTensor
                val shape = out.info.shape
                val fb = out.floatBuffer
                val arr = FloatArray(fb.remaining())
                fb.get(arr)
                decode(arr, shape, conf)
            }
        }
        return raw.map { d ->
            Detection(
                Box(
                    (d.box.x1 - padX) / scale + r.left, (d.box.y1 - padY) / scale + r.top,
                    (d.box.x2 - padX) / scale + r.left, (d.box.y2 - padY) / scale + r.top
                ), d.cls, d.conf
            )
        }
    }

    private fun decode(a: FloatArray, shape: LongArray, conf: Float): List<Detection> {
        val out = ArrayList<Detection>()
        if (shape.size < 3) return out
        val d1 = shape[1].toInt()
        val d2 = shape[2].toInt()
        if (d2 == 6 && d1 <= 1000) {
            for (i in 0 until d1) {
                val o = i * 6
                val s = a[o + 4]
                if (s >= conf) out += Detection(Box(a[o], a[o + 1], a[o + 2], a[o + 3]), a[o + 5].roundToInt(), s)
            }
            return out
        }
        if (d1 < d2) {
            val n = d2
            val nc = d1 - 4
            ensureNames(nc)
            for (j in 0 until n) {
                var best = -1
                var bs = 0f
                for (k in 0 until nc) {
                    val v = a[(4 + k) * n + j]
                    if (v > bs) { bs = v; best = k }
                }
                if (best >= 0 && bs >= conf) {
                    val cx = a[j]; val cy = a[n + j]; val w = a[2 * n + j]; val h = a[3 * n + j]
                    out += Detection(Box(cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2), best, bs)
                }
            }
            return out
        }
        val n = d1
        val c = d2
        val v5 = if (names.isNotEmpty()) c == names.size + 5 else c == 85
        val off = if (v5) 5 else 4
        val nc = c - off
        ensureNames(nc)
        for (j in 0 until n) {
            val o = j * c
            val obj = if (v5) a[o + 4] else 1f
            if (obj < conf) continue
            var best = -1
            var bs = 0f
            for (k in 0 until nc) {
                val v = a[o + off + k] * obj
                if (v > bs) { bs = v; best = k }
            }
            if (best >= 0 && bs >= conf) {
                val cx = a[o]; val cy = a[o + 1]; val w = a[o + 2]; val h = a[o + 3]
                out += Detection(Box(cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2), best, bs)
            }
        }
        return out
    }

    private fun ensureNames(nc: Int) {
        if (nc > 0 && names.size != nc) names = List(nc) { names.getOrNull(it) ?: "class $it" }
    }

    override fun close() {
        try { session.close() } catch (_: Exception) { }
    }

    companion object {
        fun parseNames(s: String): List<String> {
            val m = Regex("""(\d+)\s*:\s*['"]([^'"]*)['"]""").findAll(s)
                .map { it.groupValues[1].toInt() to it.groupValues[2] }.toList()
            if (m.isEmpty()) return emptyList()
            val arr = Array(m.maxOf { it.first } + 1) { "class $it" }
            m.forEach { arr[it.first] = it.second }
            return arr.toList()
        }

        fun regions(w: Int, h: Int, mode: TileMode): List<Rect> {
            val list = mutableListOf(Rect(0, 0, w, h))
            if (mode == TileMode.FULL) return list
            val ov = 0.2f
            val tw = w / (mode.cols - (mode.cols - 1) * ov)
            val th = h / (mode.rows - (mode.rows - 1) * ov)
            for (ry in 0 until mode.rows) for (cx in 0 until mode.cols) {
                val l = (cx * tw * (1 - ov)).roundToInt()
                val t = (ry * th * (1 - ov)).roundToInt()
                list += Rect(l, t, minOf(w, (l + tw).roundToInt()), minOf(h, (t + th).roundToInt()))
            }
            return list
        }

        /** Classes treated as players: names matching common labels, else everything except heads. */
        fun playerClasses(names: List<String>): Set<Int> {
            val kw = listOf("person", "enemy", "player", "character", "human", "body")
            val heads = headClasses(names)
            val m = names.indices.filter { i -> kw.any { names[i].contains(it, true) } }.toSet() - heads
            return if (m.isNotEmpty()) m else names.indices.toSet() - heads
        }

        fun headClasses(names: List<String>): Set<Int> =
            names.indices.filter { names[it].contains("head", true) }.toSet()
    }
}
