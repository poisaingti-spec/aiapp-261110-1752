package com.matchcoach.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

data class JobInfo(
    val running: Boolean = false,
    val kind: String = "",
    val title: String = "",
    val progress: Float = 0f,
    val procFps: Float = 0f,
    val inferMs: Float = 0f,
    val players: Int = 0,
    val avgConf: Float = 0f,
    val message: String = "",
    val lastSessionId: String? = null,
    val error: String? = null
)

/** One background analysis at a time; state is observed by the UI, the notification and the floating panel. */
object Jobs {
    val state = MutableStateFlow(JobInfo())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null

    private fun launch(ctx: Context, kind: String, title: String, block: suspend (Context) -> String) {
        if (state.value.running) return
        val app = ctx.applicationContext
        state.value = JobInfo(running = true, kind = kind, title = title, message = "Starting…")
        try {
            ContextCompat.startForegroundService(app, Intent(app, AnalysisService::class.java))
        } catch (_: Exception) { }
        job = scope.launch {
            try {
                val id = block(app)
                state.value = state.value.copy(running = false, progress = 1f, message = "Done", lastSessionId = id)
            } catch (e: CancellationException) {
                state.value = state.value.copy(running = false, message = "Cancelled")
            } catch (e: Throwable) {
                state.value = state.value.copy(running = false, message = "Failed", error = e.message ?: e.toString())
            }
        }
    }

    fun startMatch(ctx: Context, uri: Uri, name: String, s: AnalysisSettings) =
        launch(ctx, "match", name) { app -> MatchAnalyzer.run(app, uri, name, s) { state.value = it } }

    fun startRecoil(ctx: Context, uri: Uri, name: String, weapon: String, startMs: Long, endMs: Long, fps: Int) =
        launch(ctx, "recoil", "$weapon spray") { app ->
            RecoilAnalyzer.run(app, uri, name, weapon, startMs, endMs, fps) { state.value = it }
        }

    fun cancel() {
        job?.cancel()
    }
}
