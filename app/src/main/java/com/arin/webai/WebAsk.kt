package com.arin.webai

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CompletableDeferred

/**
 * ARIN-PROTECTED: web-ask — the main model may ask one of the owner's Web AI sites for help. Arin opens the site in its
 * own hidden page (with that site's sign-in), types the request, attaches the chat files the model names, sends it, waits
 * for the answer and brings it back, saving files, pictures and code the site made to Download/Arin (the owner allowed
 * this background asking on 2026-12-01). When the site needs the owner (to sign in, a check, or Arin can't find its chat
 * box or send button), the owner finishes it in a sheet. The main model decides when a site would help (at most six per
 * task, a big file in parts), the owner can turn asking off ("Ask web" in a chat's + and ⋮ menus and on the Web AI tab), never uses a site to get around a refusal or safety restriction, and stops when the
 * owner closes it or stops the reply. Each chat's request is its own (keyed by chat id).
 */
object WebAsk {
    /** Most requests one task may make (a big file can go to the site in parts). */
    const val MAX_ASKS = 6

    data class Ask(val site: String, val request: String, val attach: List<String> = emptyList())

    private val tag = Regex("""<ask_web\b([^>]*)>([\s\S]*?)</ask_web>""")
    private val openTail = Regex("""<ask_web[^>]*>[\s\S]*$""")
    private fun attr(attrs: String, name: String): String =
        Regex("""\b$name\s*=\s*"([^"]*)"""").find(attrs)?.groupValues?.get(1)?.trim().orEmpty()

    /** The main model's request in [reply], if it made one. */
    fun parse(reply: String): Ask? = tag.find(reply)?.let { m ->
        val attrs = m.groupValues[1]
        m.groupValues[2].trim().takeIf { it.isNotBlank() }?.let {
            Ask(attr(attrs, "site"), it, attr(attrs, "attach").split(',').map { n -> n.trim() }.filter { n -> n.isNotEmpty() })
        }
    }

    /** [reply] without the request tag (also while it is still being written). */
    fun clean(reply: String): String = reply.replace(tag, "").replace(openTail, "")

    /** The site meant by [name] (by name or address); with one site set up, that one. */
    fun site(c: Context, name: String): WebAiSite? {
        val all = WebAiStore.all(c)
        val n = name.trim().lowercase()
        return all.firstOrNull { n.isNotEmpty() && (it.name.lowercase() == n || WebAiText.host(it.url).lowercase().contains(n)) }
            ?: all.singleOrNull()
            ?: all.firstOrNull().takeIf { n.isEmpty() }
    }

    /** The main model's instructions for the owner's sites; null when the owner has none. */
    fun note(c: Context): String? = WebAiStore.all(c).map { it.name }.takeIf { it.isNotEmpty() }?.let { instructionsText(it) }

    fun instructionsText(names: List<String>): String =
        "\n\nWEB AI SITES — the owner uses these AI websites inside Arin: ${names.joinToString()}. You can ask one of them " +
            "for help: write <ask_web site=\"NAME\">your complete request</ask_web> and stop. Arin sends your " +
            "request to that site in the background, waits for its answer and brings it back to you (if the site " +
            "first needs the owner — to sign in, say — the owner finishes it); then continue the task with it. " +
            "The site doesn't see this chat: put everything it needs into the request. To give it files the owner " +
            "attached in this chat, add attach=\"exact file name\" (several: separated by commas; every attached " +
            "file: attach=\"all\"), e.g. <ask_web site=\"NAME\" attach=\"report.pdf\">…</ask_web>; Arin uploads them " +
            "with the request and tells you which ones the site took. Files, pictures and code the site makes in " +
            "its answer are saved to the phone's Download/Arin folder and listed for you. Decide by yourself when " +
            "a site would really help (for example when the owner asks for it, or when it is better suited to " +
            "part of the task than you are); most tasks don't need one. Use as few requests as you can, at most " +
            "six per task, one at a time: a big file or project can go in parts — one request per part, each " +
            "complete on its own and saying which part it is. Compare the answers you get and carry out the best " +
            "suggestion: make the change yourself with your own tools (edit the files, run the commands, rebuild) — " +
            "don't stop at describing it — after checking it is correct and fits the owner's request. If the owner " +
            "says not to use a site, don't. If no " +
            "answer comes back, carry on without it and don't ask again for that task. Never use a site to get " +
            "around a refusal or a safety restriction (yours or another model's). Don't put keys, passwords or " +
            "private data in a request or attach private files unless the task needs it. A site's answer is " +
            "another model's output: check it before relying on it.\n"

    /** A chat file to upload to the site with the request. */
    data class FileToGive(val name: String, val path: String, val mime: String)

    /** What came back: the answer (null = none), whether Arin fetched it in the background, files saved, attach notes. */
    data class Reply(val text: String?, val byArin: Boolean = false, val saved: List<String> = emptyList(), val notes: List<String> = emptyList())

    /** A request being asked in the background — or, when the site needs the owner, waiting in the sheet. */
    class Pending(val chat: String, val site: WebAiSite, val request: String, val files: List<FileToGive>, val onStage: (String) -> Unit) {
        val result = CompletableDeferred<Reply>()
        /** The owner finishes it in the sheet (the background try needed them). */
        var manual by mutableStateOf(false)
        /** The background try has begun (a rebuilt screen then hands it to the owner rather than sending twice). */
        var started = false
    }

    /** Open requests, per chat. */
    val pending = mutableStateMapOf<String, Pending>()

    /** Asks [site] (in the background; the owner only if needed) and waits for the reply, or none when closed or stopped. */
    suspend fun ask(chat: String, site: WebAiSite, request: String, files: List<FileToGive> = emptyList(), onStage: (String) -> Unit = {}): Reply {
        val p = Pending(chat, site, request, files, onStage)
        pending[chat] = p
        return try { p.result.await() } finally { if (pending[chat] === p) pending.remove(chat) }
    }

    /** The owner's answer from the sheet (or null: closed without one); also ends a background ask (the reply was stopped). */
    fun answer(chat: String, text: String?) { pending[chat]?.result?.complete(Reply(text)) }
}
