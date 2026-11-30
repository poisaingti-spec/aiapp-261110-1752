package com.sanjoyingti.gps

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

/**
 * In-app updates from the GitHub releases of this app (tags "gpsoffline-v<N>").
 * Every GitHub build publishes a release; the app compares N with its own version code.
 */
object Updater {
    private const val API = "https://api.github.com/repos/poisaingti-spec/aiapp-261110-1752/releases?per_page=50"
    private const val TAG = "gpsoffline-v"

    data class Release(val number: Int, val name: String, val notes: String, val apkUrl: String, val size: Long)

    sealed class S {
        object Idle : S()
        object Checking : S()
        object UpToDate : S()
        data class Available(val r: Release) : S()
        data class Downloading(val r: Release, val done: Long, val total: Long) : S()
        data class Ready(val r: Release, val file: File) : S()
        data class Error(val msg: String) : S()
    }

    val state = mutableStateOf<S>(S.Idle)
    /** Show the update dialog. */
    val showDialog = mutableStateOf(false)

    fun currentVersion(ctx: Context): Int = try {
        val pi = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode.toInt() else oldCode(pi)
    } catch (_: Exception) { 0 }

    @Suppress("DEPRECATION")
    private fun oldCode(pi: android.content.pm.PackageInfo): Int = pi.versionCode

    fun versionName(ctx: Context): String = try {
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "?"
    } catch (_: Exception) { "?" }

    private fun http(u: String): HttpURLConnection = (URL(u).openConnection() as HttpURLConnection).apply {
        setRequestProperty("User-Agent", "SanjoyIngtiOfflineGPS-Updater")
        setRequestProperty("Accept", "application/vnd.github+json")
        connectTimeout = 15000
        readTimeout = 30000
        instanceFollowRedirects = true
    }

    /** Looks for a newer release. [silent] = automatic check at start (no "up to date" message). */
    suspend fun check(ctx: Context, silent: Boolean) {
        if (state.value is S.Downloading) return
        if (!GpsEngine.hasInternet(ctx)) {
            if (!silent) { state.value = S.Error("No internet connection"); showDialog.value = true }
            return
        }
        if (!silent) { state.value = S.Checking; showDialog.value = true }
        try {
            val rel = withContext(Dispatchers.IO) { latest() }
            val cur = currentVersion(ctx)
            Store.prefs().edit().putLong("lastUpdateCheck", System.currentTimeMillis()).apply()
            if (rel != null && rel.number > cur) {
                // Already downloaded earlier?
                val f = apkFile(ctx, rel.number)
                state.value = if (f.exists() && rel.size > 0 && f.length() == rel.size) S.Ready(rel, f) else S.Available(rel)
                val skipped = Store.prefs().getInt("skipVersion", 0)
                if (!silent || skipped != rel.number) showDialog.value = true
            } else {
                state.value = S.UpToDate
            }
        } catch (e: Exception) {
            state.value = S.Error("Couldn't check for updates (${e.message ?: "network"})")
            if (silent) state.value = S.Idle
        }
    }

    private fun latest(): Release? {
        val c = http(API)
        val text = try { c.inputStream.bufferedReader().use { it.readText() } } finally { c.disconnect() }
        val arr = JSONArray(text)
        var best: Release? = null
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            if (o.optBoolean("draft") || o.optBoolean("prerelease")) continue
            val tag = o.optString("tag_name")
            if (!tag.startsWith(TAG)) continue
            val n = tag.removePrefix(TAG).toIntOrNull() ?: continue
            val assets = o.optJSONArray("assets") ?: continue
            var url = ""; var size = 0L
            for (j in 0 until assets.length()) {
                val a = assets.getJSONObject(j)
                if (a.optString("name").endsWith(".apk")) { url = a.optString("browser_download_url"); size = a.optLong("size"); break }
            }
            if (url.isBlank()) continue
            if (best == null || n > best.number)
                best = Release(n, o.optString("name").ifBlank { "v$n" }, o.optString("body").trim(), url, size)
        }
        return best
    }

    private fun apkFile(ctx: Context, n: Int) = File(File(ctx.cacheDir, "updates").apply { mkdirs() }, "update-$n.apk")

    suspend fun download(ctx: Context, r: Release) {
        if (state.value is S.Downloading) return
        state.value = S.Downloading(r, 0, r.size)
        try {
            val f = withContext(Dispatchers.IO) {
                File(ctx.cacheDir, "updates").listFiles()?.forEach { it.delete() }
                val out = apkFile(ctx, r.number)
                val part = File(out.path + ".part")
                val c = http(r.apkUrl)
                c.setRequestProperty("Accept", "application/octet-stream")
                try {
                    if (c.responseCode !in 200..299) throw Exception("HTTP ${c.responseCode}")
                    val total = c.contentLengthLong.takeIf { it > 0 } ?: r.size
                    var done = 0L
                    var lastUi = 0L
                    c.inputStream.use { inp ->
                        part.outputStream().use { o ->
                            val buf = ByteArray(64 * 1024)
                            while (true) {
                                val n = inp.read(buf)
                                if (n < 0) break
                                o.write(buf, 0, n)
                                done += n
                                val now = System.currentTimeMillis()
                                if (now - lastUi > 150) {
                                    lastUi = now
                                    withContext(Dispatchers.Main) { state.value = S.Downloading(r, done, total) }
                                }
                            }
                        }
                    }
                    if (total > 0 && done != total) throw Exception("Download incomplete")
                } finally { c.disconnect() }
                part.renameTo(out)
                out
            }
            state.value = S.Ready(r, f)
            install(ctx, f)
        } catch (e: Exception) {
            state.value = S.Error("Download failed: ${e.message ?: "network"}. Tap retry.")
        }
    }

    fun canInstall(ctx: Context): Boolean =
        Build.VERSION.SDK_INT < 26 || ctx.packageManager.canRequestPackageInstalls()

    fun install(ctx: Context, f: File) {
        if (!canInstall(ctx)) {
            toast(ctx, "Allow “Install unknown apps” for this app, then tap Install")
            try {
                ctx.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + ctx.packageName))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (_: Exception) {}
            return
        }
        try {
            val uri = if (Build.VERSION.SDK_INT >= 24)
                FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f)
            else Uri.fromFile(f)
            @Suppress("DEPRECATION")
            val i = Intent(Intent.ACTION_INSTALL_PACKAGE)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra(Intent.EXTRA_NOT_UNKNOWN_SOURCE, true)
                .putExtra(Intent.EXTRA_RETURN_RESULT, false)
            ctx.startActivity(i)
        } catch (e: Exception) {
            state.value = S.Error("Can't open installer: ${e.message}")
        }
    }

    fun mb(b: Long) = String.format(Locale.US, "%.1f MB", b / 1048576.0)
}

/** The update dialog with progress bar. */
@Composable
fun UpdateDialog() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val show by Updater.showDialog
    val s by Updater.state
    if (!show) return
    val close = { Updater.showDialog.value = false }
    AlertDialog(
        onDismissRequest = { if (s !is Updater.S.Downloading) close() },
        title = {
            Text(when (s) {
                is Updater.S.Checking -> "🔄 Checking for updates…"
                is Updater.S.UpToDate -> "✅ You have the latest version"
                is Updater.S.Available -> "🎉 Update available"
                is Updater.S.Downloading -> "⬇️ Downloading update"
                is Updater.S.Ready -> "📦 Update ready"
                is Updater.S.Error -> "⚠️ Update"
                else -> "Update"
            })
        },
        text = {
            Column(Modifier.fillMaxWidth()) {
                Text("Installed: v" + Updater.versionName(ctx), fontSize = 13.sp, color = Color.Gray)
                when (val st = s) {
                    is Updater.S.Checking -> LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 10.dp))
                    is Updater.S.Available -> {
                        Text("New: ${st.r.name}" + if (st.r.size > 0) "  (${Updater.mb(st.r.size)})" else "", fontWeight = FontWeight.Bold)
                        if (st.r.notes.isNotBlank()) Column(Modifier.heightIn(max = 220.dp).verticalScroll(rememberScrollState()).padding(top = 6.dp)) {
                            Text("What's new:", fontWeight = FontWeight.Medium); Text(st.r.notes, fontSize = 13.sp)
                        }
                    }
                    is Updater.S.Downloading -> {
                        val p = if (st.total > 0) st.done.toFloat() / st.total else 0f
                        LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp))
                        Text(String.format(Locale.US, "%d%%   ·   %s / %s", (p * 100).toInt(), Updater.mb(st.done),
                            if (st.total > 0) Updater.mb(st.total) else "?"))
                        Text("You can keep using the app.", fontSize = 12.sp, color = Color.Gray)
                    }
                    is Updater.S.Ready -> Text("${st.r.name} is downloaded. Tap Install. Your saved places, tracks and maps stay.")
                    is Updater.S.Error -> Text(st.msg)
                    else -> {}
                }
            }
        },
        confirmButton = {
            when (val st = s) {
                is Updater.S.Available -> TextButton({ scope.launch { Updater.download(ctx.applicationContext, st.r) } }) { Text("Download") }
                is Updater.S.Ready -> TextButton({ Updater.install(ctx, st.file) }) { Text("Install") }
                is Updater.S.Error -> TextButton({ scope.launch { Updater.check(ctx, false) } }) { Text("Retry") }
                is Updater.S.Downloading -> TextButton(close) { Text("Hide") }
                else -> TextButton(close) { Text("OK") }
            }
        },
        dismissButton = {
            when (val st = s) {
                is Updater.S.Available -> TextButton({
                    Store.prefs().edit().putInt("skipVersion", st.r.number).apply(); close()
                }) { Text("Later") }
                is Updater.S.Ready, is Updater.S.Error -> TextButton(close) { Text("Close") }
                else -> {}
            }
        }
    )
}
