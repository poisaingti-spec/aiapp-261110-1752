package com.arin.selffix

import android.content.Context

/**
 * The model team switch (Settings → Worker Mode → "Model team"). On (the default): G0DM0D3 manages the middle models
 * and helpers as before. Off: strictly only the main model works — no G0DM0D3, no middle models, no helpers.
 * Only the owner changes it, by tapping the switch.
 */
object Team {
    private const val PREFS = "model_team"
    private const val KEY = "on"

    /** The Settings switch itself. */
    fun setting(c: Context?): Boolean = c == null || c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY, true)

    fun set(c: Context, on: Boolean) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY, on).apply()

    /** Arin mode's "Only the selected model" switch: no G0DM0D3, no middle worker, no helper. */
    fun arinSolo(c: Context?): Boolean = c != null && c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("arin_solo", false)

    fun setArinSolo(c: Context, on: Boolean) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("arin_solo", on).apply()

    /** True when the team may work: the Settings switch is on, and Arin mode is not set to "Only the selected model". */
    fun on(c: Context?): Boolean = setting(c) && !(arinSolo(c) && c != null && GodmodeModeStore.get(c) == GodmodeMode.ARIN)

    /** G0DM0D3 manages the work only while the team is on (G0DM0D3's own routing is unchanged). */
    fun godmode(c: Context): Boolean = on(c) && GodmodeRouting.routesThroughGodmode(c)
}

/**
 * The phone runs one offline model at a time. Runs [block] (a helper or G0DM0D3 may load another offline model) and then
 * loads back the offline model that was running before, so the main model keeps talking to its own model.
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
