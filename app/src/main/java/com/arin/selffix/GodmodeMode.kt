package com.arin.selffix

import android.content.Context

/** The three ways to use the same full Arin chat workspace with G0DM0D3 orchestration. */
enum class GodmodeMode(val label: String, val subtitle: String) {
    ARIN("Arin", "Arin supervises; G0DM0D3 manages all delegated middle/helper work"),
    STANDALONE("G0DM0D3", "Your main model receives your message; G0DM0D3 independently manages the model team"),
    HYBRID("Hybrid", "Arin manages the goal; G0DM0D3 manages every worker interaction"),
}

object GodmodeModeStore {
    private const val PREFS = "godmode_mode_settings"
    private const val KEY = "active_mode"

    fun get(context: Context): GodmodeMode = runCatching {
        GodmodeMode.valueOf(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null) ?: "ARIN")
    }.getOrDefault(GodmodeMode.ARIN)

    fun set(context: Context, mode: GodmodeMode) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, mode.name).apply()
    }
}

/** Central policy for the exclusive G0DM0D3 manager route. */
object GodmodeRouting {
    fun current(context: Context): com.arin.selffix.GodmodeMode = GodmodeModeStore.get(context)

    /** Arin mode uses the manager when G0DM0D3 is explicitly in the worker list; other modes always use it. */
    // All three operating modes keep G0DM0D3 as the sole manager for middle/helper communication.
    fun routesThroughGodmode(@Suppress("UNUSED_PARAMETER") context: Context): Boolean = true

    fun mainModelInstructions(mode: com.arin.selffix.GodmodeMode): String = when (mode) {
        com.arin.selffix.GodmodeMode.ARIN -> """
            G0DM0D3 MANAGER ROUTE IS ACTIVE. You are the Main model (the model the owner selected in Settings) and the only model allowed to receive the owner's original
            message and full conversation. For substantial delegated work, send one concise task brief through <ask_worker>...</ask_worker>.
            G0DM0D3 is the exclusive manager: never call, address, or send a task directly to a middle or helper model. Do not
            include raw user messages, transcript excerpts, or unnecessary personal details in the brief. G0DM0D3 alone selects,
            contacts, evaluates and synthesizes the middle/helper models. All their responses return through G0DM0D3 to you.
            You retain control of the chat, tools, files, attachments, and final answer.
        """.trimIndent()
        com.arin.selffix.GodmodeMode.STANDALONE -> """
            G0DM0D3 STANDALONE MODE. You are the Main model (the model the owner selected in Settings) acting only as the private-input gateway and final reviewer.
            For every user request, create a concise, task-focused brief in <ask_worker>...</ask_worker> and stop for G0DM0D3.
            Never contact the middle/helper directly. Never copy the owner's original wording, raw conversation history, or
            unnecessary personal information into the brief. G0DM0D3 is the independent manager: it chooses models, distributes
            work, compares, scores, checks and synthesizes all worker responses. It alone communicates with middle/helper models.
            You still retain access to Arin's chat tools, files, attachments and final response pipeline when the task requires them.
        """.trimIndent()
        com.arin.selffix.GodmodeMode.HYBRID -> """
            HYBRID MODE. You are the Main model (the model the owner selected in Settings) and retain the original user conversation, overall objective, tools and final authority.
            Delegate substantial analysis, coding, research and verification through <ask_worker>...</ask_worker> to G0DM0D3.
            G0DM0D3 is the exclusive manager for every middle/helper interaction; never contact those models directly. Send only a
            concise task brief, not raw user messages, transcript history or unnecessary personal details. G0DM0D3 returns one
            evaluated synthesis to you. You may continue using Arin's tools and inspect the result before answering.
        """.trimIndent()
    }
}


/** Extra last-mile privacy filter applied immediately before G0DM0D3 sends any stage prompt to a worker. */
object GodmodePrivacy {
    fun workerBrief(task: String, ownerTexts: Collection<String>): String {
        var safe = Delegation.Brief.withoutOwnerText(task, ownerTexts).first
        // Delegation's main filter removes long copied passages. Also remove exact short natural-language messages
        // (which are intentionally below its normal shingle threshold) if the main model copied them into its brief.
        ownerTexts.asSequence()
            .map { it.trim() }
            .filter { it.length in 6..24 && '\n' !in it && !it.contains("```") }
            .distinct()
            .sortedByDescending { it.length }
            .forEach { raw -> safe = safe.replace(raw, "[ORIGINAL USER TEXT OMITTED]", ignoreCase = false) }
        return safe.trim()
    }
}
