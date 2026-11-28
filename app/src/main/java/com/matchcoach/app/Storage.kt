package com.matchcoach.app

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

object Prefs {
    private fun sp(c: Context) = c.getSharedPreferences("matchcoach", Context.MODE_PRIVATE)

    fun activeModel(c: Context): String? = sp(c).getString("model", null)
    fun setActiveModel(c: Context, n: String) = sp(c).edit().putString("model", n).apply()

    fun backend(c: Context): Backend =
        runCatching { Backend.valueOf(sp(c).getString("backend", Backend.XNNPACK.name)!!) }.getOrDefault(Backend.XNNPACK)
    fun setBackend(c: Context, b: Backend) = sp(c).edit().putString("backend", b.name).apply()

    fun tileMode(c: Context): TileMode =
        runCatching { TileMode.valueOf(sp(c).getString("tile", TileMode.T2X2.name)!!) }.getOrDefault(TileMode.T2X2)
    fun setTileMode(c: Context, m: TileMode) = sp(c).edit().putString("tile", m.name).apply()

    fun analysisFps(c: Context): Int = sp(c).getInt("fps", 10)
    fun setAnalysisFps(c: Context, v: Int) = sp(c).edit().putInt("fps", v).apply()

    fun conf(c: Context): Float = sp(c).getFloat("conf", 0.30f)
    fun setConf(c: Context, v: Float) = sp(c).edit().putFloat("conf", v).apply()

    fun ignoreSelf(c: Context): Boolean = sp(c).getBoolean("self", true)
    fun setIgnoreSelf(c: Context, v: Boolean) = sp(c).edit().putBoolean("self", v).apply()

    fun benchJson(c: Context): String? = sp(c).getString("bench", null)
    fun setBenchJson(c: Context, s: String) = sp(c).edit().putString("bench", s).apply()
}

object Models {
    fun dir(ctx: Context) = File(ctx.filesDir, "models").apply { mkdirs() }

    fun list(ctx: Context): List<File> =
        dir(ctx).listFiles()?.filter { it.extension.equals("onnx", true) }?.sortedBy { it.name } ?: emptyList()

    fun active(ctx: Context): File? {
        val l = list(ctx)
        val n = Prefs.activeModel(ctx)
        return l.firstOrNull { it.name == n } ?: l.firstOrNull()
    }

    /** Copies models shipped in assets/models into app storage on first launch. */
    fun installBundled(ctx: Context) {
        val names = try { ctx.assets.list("models") } catch (e: Exception) { null } ?: return
        for (n in names) {
            if (!n.endsWith(".onnx") && !n.endsWith(".txt")) continue
            val f = File(dir(ctx), n)
            if (f.exists()) continue
            val tmp = File(dir(ctx), "$n.part")
            ctx.assets.open("models/$n").use { i -> tmp.outputStream().use { i.copyTo(it) } }
            tmp.renameTo(f)
        }
    }

    fun import(ctx: Context, uri: Uri): File {
        var name = displayName(ctx, uri).replace(Regex("[^A-Za-z0-9._-]"), "_")
        if (!name.endsWith(".onnx", true)) name += ".onnx"
        val f = File(dir(ctx), name)
        val tmp = File(dir(ctx), "$name.part")
        ctx.contentResolver.openInputStream(uri)!!.use { i -> tmp.outputStream().use { i.copyTo(it) } }
        tmp.renameTo(f)
        return f
    }

    /** Optional labels file: one class name per line, saved next to the model as <model>.txt */
    fun importLabels(ctx: Context, model: File, uri: Uri) {
        val text = ctx.contentResolver.openInputStream(uri)!!.use { it.readBytes().toString(Charsets.UTF_8) }
        File(model.parentFile, model.nameWithoutExtension + ".txt").writeText(text)
    }

    fun delete(model: File) {
        model.delete()
        File(model.parentFile, model.nameWithoutExtension + ".txt").delete()
    }

    fun displayName(ctx: Context, uri: Uri): String {
        try {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0)?.let { return it }
            }
        } catch (_: Exception) { }
        return uri.lastPathSegment ?: "file"
    }
}

class SessionMeta(val json: JSONObject) {
    val id: String get() = json.getString("id")
    val type: String get() = json.optString("type", "match")
    val name: String get() = json.optString("name", "Session")
    val created: Long get() = json.optLong("created")
}

/** Sessions are stored locally only: <id>.meta.json (summary) + <id>.frames.json (per-frame data). */
object Store {
    fun dir(ctx: Context) = File(ctx.filesDir, "sessions").apply { mkdirs() }

    fun save(ctx: Context, meta: JSONObject, frames: JSONArray?) {
        val id = meta.getString("id")
        if (frames != null) File(dir(ctx), "$id.frames.json").writeText(frames.toString())
        File(dir(ctx), "$id.meta.json").writeText(meta.toString())
    }

    fun list(ctx: Context): List<SessionMeta> =
        dir(ctx).listFiles()?.filter { it.name.endsWith(".meta.json") }?.mapNotNull {
            try { SessionMeta(JSONObject(it.readText())) } catch (e: Exception) { null }
        }?.sortedByDescending { it.created } ?: emptyList()

    fun meta(ctx: Context, id: String): SessionMeta? {
        val f = File(dir(ctx), "$id.meta.json")
        return if (f.exists()) try { SessionMeta(JSONObject(f.readText())) } catch (e: Exception) { null } else null
    }

    fun frames(ctx: Context, id: String): JSONArray? {
        val f = File(dir(ctx), "$id.frames.json")
        return if (f.exists()) try { JSONArray(f.readText()) } catch (e: Exception) { null } else null
    }

    fun delete(ctx: Context, id: String) {
        File(dir(ctx), "$id.meta.json").delete()
        File(dir(ctx), "$id.frames.json").delete()
    }
}
