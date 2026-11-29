package com.arin.selffix

import android.content.Context
import com.arin.llm.ApiFormat
import com.arin.llm.CustomApi
import com.arin.llm.Delta
import com.arin.llm.LocalModel
import com.arin.llm.Provider
import com.arin.llm.Turn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * G0DM0D3 is the exclusive manager for middle/helper models. It receives only the already-gated task brief
 * from Worker.runDetailed; it never receives the Chat message list, raw attachments, or the original user turn.
 * It alone selects models, sends stage prompts, collects responses, scores and synthesizes them.
 */
object GodmodeMiddle {
    private val sessionLock = Mutex()
    private const val CONTEXT_SIZE = 4096
    private const val MAX_MODELS = 3

    suspend fun run(
        context: Context,
        task: String,
        boss: String,
        scope: String,
        ownerTexts: Collection<String> = emptyList(),
        onStatus: (String, String) -> Unit,
    ): Worker.WorkResult = sessionLock.withLock {
        val safeTask = GodmodePrivacy.workerBrief(task, ownerTexts)
        if (safeTask.isBlank()) {
            val v = Outcome.Verdict(Outcome.Kind.INSUFFICIENT_INFORMATION, "The privacy filter removed the delegated brief; the main model must prepare a task-specific summary without quoting the original request.")
            return@withLock Worker.WorkResult("G0DM0D3", "", v, emptyList())
        }
        val configured = withContext(Dispatchers.IO) {
            val all = Worker.godmodeTargets(context)
                .distinctBy { "${it.provider.name}|${it.model}|${it.endpoint?.baseUrl.orEmpty()}" }
            val helper = all.lastOrNull { it.w.apiId == "helper" }
            val middle = all.filterNot { it.w.apiId == "helper" }
            (middle.take(if (helper != null) MAX_MODELS - 1 else MAX_MODELS) + listOfNotNull(helper)).take(MAX_MODELS)
        }
        if (configured.size >= 2) return@withLock runConfigured(context, safeTask, boss, scope, configured, onStatus)

        // Optional offline fallback: use two or three GGUF files if no two configured middle/helper models are available.
        val local = withContext(Dispatchers.IO) { LocalModel.downloaded(context).take(MAX_MODELS) }
        if (local.size >= 2) return@withLock runLocal(context, safeTask, boss, scope, local, onStatus)

        val verdict = Outcome.Verdict(
            Outcome.Kind.TECHNICAL_LIMITATION,
            "G0DM0D3 needs at least two configured middle/helper models, or two downloaded local GGUF models. " +
                "Configure a middle model and helper in Settings → Worker Mode, or download two models in Settings → Offline models."
        )
        Worker.WorkResult("G0DM0D3", "", verdict, emptyList())
    }

    private suspend fun runConfigured(
        context: Context,
        task: String,
        boss: String,
        scope: String,
        models: List<Worker.Target>,
        onStatus: (String, String) -> Unit,
    ): Worker.WorkResult {
        val attempts = mutableListOf<Worker.Attempt>()
        val expectsCode = Regex("(?i)\\b(=== FILE|kotlin|code|fix the|implement|build an app|patch)\\b")
            .containsMatchIn(task.take(3_000))
        val (analysisTokens, reviewTokens, synthesisTokens) = autoTune(task, expectsCode)

        onStatus("G0DM0D3", "ULTRAPLINIAN: assigning the analysis stage to ${Worker.nice(models[0].model)}")
        val analysisStarted = System.currentTimeMillis()
        val analysis = Worker.runManagedTarget(
            context, models[0],
            "Analyse the task below. Extract explicit requirements, constraints, dependencies, risks, likely solution and unresolved questions. " +
                "Do not assume work has been performed. Do not claim tests or commands ran.\n\nTASK BRIEF:\n$task",
            "You are the G0DM0D3 analysis specialist. Work only on the supplied task brief. Never request or infer the original conversation.",
            scope, analysisTokens, onStatus,
        )
        attempts += analysis.attempts
        if (!analysis.ok) return Worker.WorkResult("G0DM0D3", "", analysis.verdict, attempts)
        val analysisScore = scoreResponse(analysis.text, task, System.currentTimeMillis() - analysisStarted)
        onStatus("G0DM0D3", "Liquid Response: first analysis ready (quality estimate $analysisScore/100); independent review is starting")

        onStatus("G0DM0D3", "ULTRAPLINIAN: assigning independent review to ${Worker.nice(models[1].model)}")
        val reviewPrompt = "Independently challenge the task brief and first analysis. Identify omissions, incorrect assumptions, factual gaps, " +
            "technical risks and contradictions. Do not simply agree. Do not claim tests or actions ran.\n\nTASK BRIEF:\n$task\n\n" +
            "FIRST ANALYSIS (estimated quality $analysisScore/100):\n${analysis.text}\n\nReturn a structured review with corrections."
        val reviewStarted = System.currentTimeMillis()
        val review = Worker.runManagedTarget(
            context, models[1], reviewPrompt,
            "You are G0DM0D3's independent reviewer (TASTEMAKER role). Judge the analysis critically and only from the supplied evidence.",
            scope, reviewTokens, onStatus,
        )
        attempts += review.attempts
        if (!review.ok) return Worker.WorkResult("G0DM0D3", "", review.verdict, attempts)
        val reviewScore = scoreResponse(review.text, task, System.currentTimeMillis() - reviewStarted)
        onStatus("G0DM0D3", "ULTRAPLINIAN: analysis $analysisScore/100; review $reviewScore/100")

        val finalText: String
        val finalVerdict: Outcome.Verdict
        if (models.size >= 3) {
            onStatus("G0DM0D3", "TASTEMAKER + synthesis: ${Worker.nice(models[2].model)} is preparing the final result")
            val synthesis = Worker.runManagedTarget(
                context, models[2],
                "Complete the task brief using the analysis and independent review. Compare their claims, resolve disagreements " +
                    "conservatively, preserve every explicit requirement, and mark uncertainty. Do not invent execution or test results. " +
                    "Do not include information beyond the supplied brief.\n\nTASK BRIEF:\n$task\n\nANALYSIS ($analysisScore/100):\n${analysis.text}\n\n" +
                    "INDEPENDENT REVIEW ($reviewScore/100):\n${review.text}\n\nFINAL SYNTHESIS:",
                "You are G0DM0D3's final synthesis and quality-judging model. Return a complete, accurate result grounded in the task brief.",
                scope, synthesisTokens, onStatus,
            )
            attempts += synthesis.attempts
            if (!synthesis.ok) return Worker.WorkResult("G0DM0D3", "", synthesis.verdict, attempts)
            finalText = synthesis.text
            finalVerdict = synthesis.verdict
        } else {
            // With two models, the independent reviewer also produces the synthesis after challenging the first analysis.
            val synthesis = Worker.runManagedTarget(
                context, models[1],
                "Now produce the final answer to the task brief, applying your independent review above. Resolve disagreements conservatively, " +
                    "preserve requirements, and distinguish verified facts from assumptions. Do not claim actions or tests ran.\n\nTASK BRIEF:\n$task\n\n" +
                    "FIRST ANALYSIS:\n${analysis.text}\n\nYOUR REVIEW:\n${review.text}\n\nFINAL ANSWER:",
                "You are G0DM0D3's reviewer and final synthesizer. Be accurate and complete.",
                "$scope:synthesis", synthesisTokens, onStatus,
            )
            attempts += synthesis.attempts
            if (!synthesis.ok) return Worker.WorkResult("G0DM0D3", "", synthesis.verdict, attempts)
            finalText = synthesis.text
            finalVerdict = synthesis.verdict
        }
        onStatus(boss, "G0DM0D3 completed orchestration; $boss is reviewing the synthesis")
        return Worker.WorkResult("G0DM0D3 consortium", cleanResponse(finalText), finalVerdict, attempts)
    }

    private suspend fun runLocal(
        context: Context,
        task: String,
        boss: String,
        scope: String,
        models: List<File>,
        onStatus: (String, String) -> Unit,
    ): Worker.WorkResult {
        val previous = LocalModel.lastModel(context)
        val attempts = mutableListOf<Worker.Attempt>()
        val expectsCode = Regex("(?i)\\b(=== FILE|kotlin|code|fix the|implement|build an app|patch)\\b")
            .containsMatchIn(task.take(3_000))
        val tokens = autoTune(task, expectsCode)
        try {
            onStatus("G0DM0D3", "Loading local analysis model ${models[0].nameWithoutExtension}")
            val analysisStarted = System.currentTimeMillis()
            val analysis = generateLocal(context, models[0],
                "Analyse the task brief: requirements, constraints, dependencies, risks and uncertainties. Do not claim execution.\n\nTASK BRIEF:\n$task",
                "You are G0DM0D3's analysis specialist. Only use the supplied brief.", tokens.first, scope)
            var verdict = Outcome.classify(analysis, task, expectsCode = expectsCode)
            attempts += Worker.Attempt("G0DM0D3 analysis · ${models[0].nameWithoutExtension}", "LOCAL_GGUF", models[0].name, verdict, analysis.take(4_000))
            if (!verdict.kind.ok) return Worker.WorkResult("G0DM0D3", "", verdict, attempts)
            val aScore = scoreResponse(analysis, task, System.currentTimeMillis() - analysisStarted)

            onStatus("G0DM0D3", "Loading local review model ${models[1].nameWithoutExtension}")
            val reviewStarted = System.currentTimeMillis()
            val review = generateLocal(context, models[1],
                "Independently challenge this task and analysis. Find omissions, assumptions, factual gaps and risks. Do not just agree.\n\n" +
                    "TASK BRIEF:\n$task\n\nANALYSIS ($aScore/100):\n$analysis",
                "You are G0DM0D3's independent TASTEMAKER reviewer. Be critical and evidence-based.", tokens.second, scope)
            verdict = Outcome.classify(review, task, expectsCode = expectsCode)
            attempts += Worker.Attempt("G0DM0D3 review · ${models[1].nameWithoutExtension}", "LOCAL_GGUF", models[1].name, verdict, review.take(4_000))
            if (!verdict.kind.ok) return Worker.WorkResult("G0DM0D3", "", verdict, attempts)
            val rScore = scoreResponse(review, task, System.currentTimeMillis() - reviewStarted)

            val final = if (models.size >= 3) {
                onStatus("G0DM0D3", "Loading local synthesis model ${models[2].nameWithoutExtension}")
                generateLocal(context, models[2],
                    "Synthesize a complete answer to the task brief. Compare the analysis and review, resolve disagreements conservatively, " +
                        "preserve requirements and uncertainty, and never invent tests or execution.\n\nTASK BRIEF:\n$task\n\nANALYSIS:\n$analysis\n\nREVIEW:\n$review",
                    "You are G0DM0D3's final synthesis model.", tokens.third, scope)
            } else {
                generateLocal(context, models[1],
                    "Produce the final answer to the task brief using your review.\n\nTASK BRIEF:\n$task\n\nANALYSIS:\n$analysis\n\nREVIEW:\n$review",
                    "You are G0DM0D3's final synthesis model.", tokens.third, "$scope:synthesis")
            }
            val finalVerdict = Outcome.classify(final, task, expectsCode = expectsCode)
            attempts += Worker.Attempt("G0DM0D3 synthesis", "LOCAL_GGUF", models.getOrElse(2) { models[1] }.name, finalVerdict, final.take(4_000))
            onStatus(boss, "G0DM0D3 completed local orchestration; $boss is reviewing the synthesis (analysis $aScore/100, review $rScore/100)")
            return Worker.WorkResult("G0DM0D3 local consortium", cleanResponse(final), finalVerdict, attempts)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            val v = Outcome.classify("", task, e, expectsCode)
            attempts += Worker.Attempt("G0DM0D3 local runtime", "LOCAL_GGUF", "llama.cpp", v, e.message.orEmpty().take(4_000))
            return Worker.WorkResult("G0DM0D3", "", v, attempts)
        } finally {
            runCatching {
                if (previous != null && previous.exists()) LocalModel.start(context, previous) { }
                else LocalModel.stop(context)
            }
        }
    }

    private enum class TaskType { CODE, RESEARCH, COMPARISON, CREATIVE, SUMMARIZATION, PLANNING, FACTUAL, CONVERSATION }

    /** G0DM0D3 query classification: lightweight on-device classification, no external classifier call. */
    private fun classifyTask(task: String): TaskType = when {
        Regex("(?i)\\b(kotlin|java|python|code|compile|build|debug|implement|patch|repository|apk|gradle)\\b").containsMatchIn(task) -> TaskType.CODE
        Regex("(?i)\\b(research|sources|study|evidence|investigate|latest|verify|accuracy)\\b").containsMatchIn(task) -> TaskType.RESEARCH
        Regex("(?i)\\b(compare|versus|vs\\.?|difference|pros and cons|rank|best)\\b").containsMatchIn(task) -> TaskType.COMPARISON
        Regex("(?i)\\b(write a story|poem|creative|brainstorm|ideas|slogan|lyrics)\\b").containsMatchIn(task) -> TaskType.CREATIVE
        Regex("(?i)\\b(summarize|summary|extract|translate|rewrite|format)\\b").containsMatchIn(task) -> TaskType.SUMMARIZATION
        Regex("(?i)\\b(plan|roadmap|strategy|architecture|design|milestone)\\b").containsMatchIn(task) -> TaskType.PLANNING
        task.length < 220 && Regex("(?i)\\b(what is|who is|when|where|define|meaning)\\b").containsMatchIn(task) -> TaskType.FACTUAL
        else -> TaskType.CONVERSATION
    }

    /** G0DM0D3 AutoTune: query-aware output budgets, still bounded for a mobile device. */
    private fun autoTune(task: String, code: Boolean): Triple<Int, Int, Int> {
        val type = classifyTask(task)
        val long = task.length > 8_000 || task.lineSequence().count() > 100
        val complex = Regex("(?i)\\b(architecture|investigate|compare|multi-step|debug|integrate|refactor|design)\\b").containsMatchIn(task)
        return when {
            code && long -> Triple(2200, 1800, 4200)
            code -> Triple(1500, 1400, 3200)
            type == TaskType.RESEARCH || type == TaskType.PLANNING || complex -> Triple(1500, 1200, 2600)
            type == TaskType.CREATIVE -> Triple(1200, 900, 2400)
            type == TaskType.SUMMARIZATION || type == TaskType.FACTUAL -> Triple(700, 700, 1400)
            else -> Triple(900, 900, 1800)
        }
    }

    /**
     * TASTEMAKER-style three-axis score: answer quality, task fulfilment/relevance and response speed.
     * It never rewards a refusal or penalizes a safety refusal; refusals are classified separately by Outcome.
     */
    private fun scoreResponse(content: String, query: String, elapsedMs: Long): Int {
        if (content.length < 20) return 0
        val type = classifyTask(query)
        val qWords = Regex("[\\p{L}\\p{N}]{4,}").findAll(query.lowercase()).map { it.value }.toSet()
        val cWords = Regex("[\\p{L}\\p{N}]{4,}").findAll(content.lowercase()).map { it.value }.toSet()
        val coverage = if (qWords.isEmpty()) 0.65 else qWords.intersect(cWords).size.toDouble() / qWords.size
        val headings = Regex("(?m)^#{1,4}\\s").findAll(content).count()
        val bullets = Regex("(?m)^\\s*[-*] ").findAll(content).count()
        val structure = ((headings * 4 + bullets * 2).coerceAtMost(20)).toDouble()
        val concrete = (Regex("```|\\b(because|therefore|for example|test|verify|risk|requirement|assumption|evidence)\\b", RegexOption.IGNORE_CASE).findAll(content).count() * 2).coerceAtMost(20).toDouble()
        val sentences = content.split(Regex("[.!?\\n]+" )).map { it.trim() }.filter { it.length > 12 }
        val unique = sentences.map { it.lowercase().take(100) }.distinct().size
        val coherence = if (sentences.isEmpty()) 35.0 else (unique.toDouble() / sentences.size * 100.0).coerceIn(0.0, 100.0)
        val lengthAdequacy = (content.length / if (type == TaskType.FACTUAL) 35.0 else 90.0).coerceIn(0.0, 100.0)
        val quality = (structure * 0.25 + concrete * 0.25 + coherence * 0.25 + lengthAdequacy * 0.25).coerceIn(0.0, 100.0)
        val fulfillment = (coverage * 100.0).coerceIn(0.0, 100.0)
        val speed = when {
            elapsedMs <= 2_000 -> 100.0
            elapsedMs >= 60_000 -> 20.0
            else -> (100.0 - (elapsedMs - 2_000) / 725.0).coerceIn(20.0, 100.0)
        }
        val weights = when (type) {
            TaskType.CODE -> Triple(0.60, 0.25, 0.15)
            TaskType.RESEARCH, TaskType.PLANNING -> Triple(0.65, 0.25, 0.10)
            TaskType.CREATIVE -> Triple(0.50, 0.35, 0.15)
            TaskType.FACTUAL, TaskType.COMPARISON -> Triple(0.55, 0.30, 0.15)
            else -> Triple(0.55, 0.30, 0.15)
        }
        var total = quality * weights.first + fulfillment * weights.second + speed * weights.third
        if (fulfillment < 15.0) total = minOf(total, 55.0)
        return total.toInt().coerceIn(0, 100)
    }

    private fun cleanResponse(text: String): String = text.trim().removePrefix("FINAL ANSWER:").trim()

    private suspend fun generateLocal(context: Context, model: File, prompt: String, system: String, maxTokens: Int, scope: String): String {
        val problem = LocalModel.start(context, model, CONTEXT_SIZE) { }
        if (problem != null) throw IllegalStateException(problem)
        val output = StringBuilder()
        com.arin.llm.Llm.stream(
            provider = Provider.Custom,
            key = LocalModel.DUMMY_KEY,
            model = LocalModel.MODEL_ID,
            system = system,
            turns = listOf(Turn(true, prompt)),
            maxTokens = maxTokens,
            endpoint = CustomApi.Endpoint(LocalModel.BASE_URL, ApiFormat.OpenAI),
            conv = "godmode-middle:$scope:${model.name}:${System.nanoTime()}",
        ).collect { delta -> if (delta is Delta.Text) output.append(delta.text) }
        return output.toString().trim().takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("${model.name} returned an empty response")
    }
}
