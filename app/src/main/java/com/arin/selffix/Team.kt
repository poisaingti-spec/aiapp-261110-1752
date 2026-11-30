package com.arin.selffix

import android.content.Context

/**
 * Every tab uses only the one model the person picked in Settings, directly — no middle model, no helper, no
 * G0DM0D3 manager. [on] and [godmode] stay here (rather than being deleted everywhere they're called) so the rest
 * of the app keeps working unchanged; they are permanently off.
 */
object Team {
    fun on(c: Context?): Boolean = false

    fun godmode(c: Context): Boolean = false
}

/**
 * The phone runs one offline model at a time. Runs [block] and then loads back the offline model that was running
 * before, so the main model keeps talking to its own model.
 */
suspend fun <T> keepOfflineModel(c: Context, block: suspend () -> T): T {
    val before = runCatching { if (com.arin.llm.LocalModel.isUp()) com.arin.llm.LocalModel.lastModel(c) else null }.getOrNull()
    try {
        return block()
    } finally {
        if (before != null && before.exists()) runCatching {
            if (com.arin.llm.LocalModel.lastModel(c)?.name != before.name || !com.arin.llm.LocalModel.isUp())
                com.arin.llm.LocalModel.start(c, before) { }
        }
    }
}
