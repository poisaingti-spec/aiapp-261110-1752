package com.arin.webai

import android.annotation.SuppressLint
import android.webkit.WebView
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * web-ask in the background (see [WebAsk]): one hidden page per open request. It sits behind Arin's screens (MainActivity
 * draws the app over it), so the site runs like a normal open page while the owner keeps using Arin. Touches never reach
 * it. When the site needs the owner, the request is handed to the sheet in its chat ([WebAsk.Pending.manual]).
 */
@Composable
fun WebAskBackground() {
    WebAsk.pending.values.filter { !it.manual }.forEach { p -> key(p) { BackgroundAsk(p) } }
}

@SuppressLint("ClickableViewAccessibility")
@Composable
private fun BackgroundAsk(p: WebAsk.Pending) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var web by remember { mutableStateOf<WebView?>(null) }
    var loaded by remember { mutableStateOf(false) }
    val siteSaved = remember { mutableListOf<String>() }
    val hooks = remember {
        SiteHooks(
            progress = { if (it >= 100) loaded = true },
            title = { },
            chooser = { cb, _ -> cb.onReceiveValue(null); true },
            mic = { it.deny() },
            // A download the site starts by itself while answering (its own "download" button) is saved too.
            download = { w, url, ua, disp, mime, cookies -> scope.launch { download(ctx, w, url, ua, disp, mime, cookies)?.let { siteSaved += it } } },
            openWindow = { pw -> runCatching { pw.destroy() } },
            closeWindow = { },
        )
    }
    val name = p.site.name

    fun handOver(why: String) {
        p.onStage("Over to you: $why Finish it on $name, then tap \"Use this answer\".")
        p.manual = true
    }

    LaunchedEffect(p) {
        // Interrupted before (Arin's screen was rebuilt): the owner finishes it rather than Arin sending it twice.
        if (p.started) { handOver("Arin was interrupted while asking."); return@LaunchedEffect }
        p.started = true
        p.onStage("Asking $name in the background: opening it…")
        var waited = 0
        while ((web == null || !loaded) && waited < 45_000) { delay(500); waited += 500 }
        val w = web ?: run { handOver("$name didn't open."); return@LaunchedEffect }

        // 1. The request into the chat box (a few tries: the page may still be building it).
        p.onStage("Asking $name in the background: typing the request…")
        var put = false
        repeat(40) { if (!put) { put = PageJs.insertText(w, p.request) == "ok"; if (!put) delay(500) } }
        if (!put) { handOver("$name's chat box didn't appear (it may want you to sign in)."); return@LaunchedEffect }

        // 2. The chat's files, given to the site's own upload (or dropped into the box Arin just typed in).
        val notes = mutableListOf<String>()
        for (f in p.files) {
            p.onStage("Asking $name in the background: attaching ${f.name}…")
            val bytes = withContext(Dispatchers.IO) { runCatching { File(f.path).takeIf { it.length() <= 30L * 1024 * 1024 }?.readBytes() }.getOrNull() }
            if (bytes == null) { notes += "${f.name}: not attached (missing, or over 30 MB)"; continue }
            val before = PageJs.previewCount(w)
            when (PageJs.giveFile(w, bytes, f.name, f.mime)) {
                "input", "pasted", "dropped" -> {
                    var shown = false
                    repeat(30) { if (!shown) { delay(500); shown = PageJs.fileShown(w, f.name.take(14), before) } }
                    notes += if (shown) "${f.name}: attached" else "${f.name}: handed to the site, but it didn't show it (it may have refused it — too big, or a type it doesn't take)"
                }
                "mismatch" -> notes += "${f.name}: not attached — $name doesn't take this type of file"
                else -> notes += "${f.name}: not attached — $name has no file upload here"
            }
        }
        if (p.files.isNotEmpty()) delay(1_500)   // let uploads finish before sending

        // 3. Send: the site's send button, else Enter in the box. Sent = the request has left the box.
        p.onStage("Asking $name in the background: sending…")
        val flat = p.request.replace(Regex("\\s+"), " ").trim()
        val snippet = flat.takeLast(minOf(50, flat.length))
        val textBefore = PageJs.pageText(w)
        val filesBefore = PageJs.findDownloads(w).map { it.kind + "|" + it.url + "|" + it.label }.toSet()
        var sent = false
        for (way in listOf("button", "enter")) {
            if (sent) break
            PageJs.send(w, way)
            repeat(12) { if (!sent) { delay(500); sent = !PageJs.boxHas(w, snippet.takeLast(30)) } }
        }
        if (!sent) { handOver("Arin couldn't press $name's send button."); return@LaunchedEffect }

        // 4. Wait for the answer: it has started and the page has stopped growing (and shows no "stop" button) for 6 s.
        p.onStage("$name is answering (in the background)…")
        var last = PageJs.textLength(w); var started = false; var still = 0; var t = 0
        while (t < 360) {
            delay(1_000); t++
            val n = PageJs.textLength(w)
            if (n != last) { if (n > last) started = true; still = 0; last = n } else if (!PageJs.generating(w)) still++
            if (started && still >= 6) break
            if (!started && t >= 120) break
        }

        // 5. The answer: what follows the request on the page, else everything new on it.
        var answer = PageJs.answerAfter(w, snippet)
        if (answer.isBlank()) {
            val after = PageJs.pageText(w)
            val same = textBefore.commonPrefixWith(after).length
            answer = after.substring(same).trim()
        }
        // 6. Files, pictures and code the site made in its answer: saved to Download/Arin.
        val saved = siteSaved.toMutableList()
        PageJs.findDownloads(w).filter { (it.kind + "|" + it.url + "|" + it.label) !in filesBefore }.take(10).forEach { f ->
            val got = if (f.kind == "code") {
                val ext = f.lang.lowercase().filter { it.isLetterOrDigit() }.take(6).ifBlank { "txt" }
                val n = "$name-code-${System.currentTimeMillis() / 1000}-${f.index}.$ext"
                n.takeIf { saveBytes(ctx, n, "text/plain", PageJs.codeText(w, f.index).toByteArray()) }
            } else download(ctx, w, f.url, w.settings.userAgentString, null, null, siteCookies(w))
            got?.let { saved += "Download/Arin/$it" }
        }
        p.result.complete(WebAsk.Reply(answer.take(20_000).ifBlank { null }, byArin = true, saved = saved, notes = notes))
    }

    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { c ->
            WebView(c).apply {
                setUpSite(this, p.site, WebAiStore.desktop(c, p.site), hooks)
                // Behind Arin's screens: never touched, never takes the keyboard.
                setOnTouchListener { _, _ -> true }
                isFocusable = false; isFocusableInTouchMode = false
                loadUrl(p.site.url)
                web = this
            }
        },
    )
    DisposableEffect(p) { onDispose { web?.let { runCatching { it.stopLoading(); it.destroy() } }; web = null } }
}
