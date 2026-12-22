package com.freefall.android

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.TimeUnit

data class AgentAction(
    val type: String, // tap, type, scroll, back, home, recents, wait
    val x: Int? = null,
    val y: Int? = null,
    val direction: String? = null, // up, down, left, right
    val text: String? = null,
    val targetLabel: String? = null,
    val nodeIndex: Int? = null,
    val waitMs: Long? = null
)

data class PlannerResponse(
    val thought: String,
    val done: Boolean,
    val say: String,
    val actions: List<AgentAction>,
    val rawText: String = "",
    val error: String? = null
)

/**
 * Ported core brain of Freefall Desktop:
 * 1. Instant local command grammar (no API call needed)
 * 2. Two-model split: Smart Planner (screen + UI tree -> JSON actions) & Fast Decider (risk/done check)
 * 3. Model-agnostic thin HTTP client (Gemini REST API & OpenRouter Chat Completions)
 */
class FreefallBrain {

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .build()

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    private val plannerSystemPrompt = """
        You are Freefall Android, a fast voice + screen mobile automation agent.
        The user may speak in English, Hindi, or informal Hinglish (e.g., "WhatsApp kholo", "neeche scroll karo", "search mein pizza likho").
        You receive:
        - The user's task
        - The current screen screenshot (when available)
        - A numbered list of visible interactive UI elements with [index], label, editable flag, and center (x, y) pixel coordinates
        - Recent action history

        Respond ONLY with valid JSON matching this exact schema (no markdown, no extra prose):
        {
          "thought": "brief reasoning",
          "done": false,
          "say": "very short Hinglish status update",
          "actions": [
            {"type": "tap", "node_index": 3, "x": 540, "y": 1120, "target_label": "Search"},
            {"type": "type", "node_index": 3, "text": "example", "target_label": "Search box"},
            {"type": "scroll", "direction": "down"},
            {"type": "back"},
            {"type": "home"},
            {"type": "recents"},
            {"type": "wait", "ms": 700}
          ]
        }

        Rules:
        - Emit 1 to 3 minimal concrete actions per step; prefer node_index when available, plus x/y fallback.
        - Never guess payment PINs, OTPs, or passwords.
        - If the user's goal is already complete on screen, return "done": true and "actions": [].
        - Keep "say" short (under 12 words).
    """.trimIndent()

    private val deciderSystemPrompt = """
        You are Freefall's fast decision model. Answer the bounded question strictly with JSON:
        {"answer": true, "reason": "short reason"}
    """.trimIndent()

    /**
     * Freefall-style instant local command grammar: executes trivial voice commands
     * immediately without waiting for any LLM API call.
     */
    fun matchInstantCommand(utterance: String): List<AgentAction>? {
        val text = utterance.trim().lowercase(Locale.ROOT)
        return when {
            text in listOf("back", "go back", "peeche", "peeche jao", "wapas") ->
                listOf(AgentAction(type = "back"))
            text in listOf("home", "go home", "home screen", "home jao") ->
                listOf(AgentAction(type = "home"))
            text in listOf("recents", "recent apps", "apps switcher") ->
                listOf(AgentAction(type = "recents"))
            text in listOf("scroll down", "neeche", "neeche scroll", "neeche karo") ->
                listOf(AgentAction(type = "scroll", direction = "down"))
            text in listOf("scroll up", "upar", "upar scroll", "upar karo") ->
                listOf(AgentAction(type = "scroll", direction = "up"))
            text in listOf("swipe left", "left scroll") ->
                listOf(AgentAction(type = "scroll", direction = "left"))
            text in listOf("swipe right", "right scroll") ->
                listOf(AgentAction(type = "scroll", direction = "right"))
            else -> null
        }
    }

    /**
     * Smart Planner call: takes task + screenshot (optional JPEG base64) + numbered UI tree + history.
     */
    suspend fun planNextStep(
        settings: AgentSettings,
        userTask: String,
        uiSummary: String,
        history: List<String>,
        screenshotBase64: String?
    ): PlannerResponse = withContext(Dispatchers.IO) {
        val apiKey = settings.activeApiKey()
        if (apiKey.isBlank()) {
            return@withContext PlannerResponse(
                thought = "",
                done = true,
                say = "API key missing",
                actions = emptyList(),
                error = "Please add your ${settings.provider} API key in Freefall Settings."
            )
        }

        val userPrompt = buildString {
            appendLine("USER TASK: $userTask")
            if (history.isNotEmpty()) {
                appendLine("RECENT ACTIONS:")
                history.takeLast(6).forEach { appendLine("- $it") }
            }
            appendLine("VISIBLE UI ELEMENTS:")
            appendLine(uiSummary.ifBlank { "(No accessibility nodes available; rely on screenshot coordinates.)" })
            appendLine("Return the next JSON step.")
        }

        try {
            val raw = if (settings.provider == "openrouter") {
                callOpenRouter(
                    apiKey = apiKey,
                    model = settings.smartModel,
                    systemPrompt = plannerSystemPrompt,
                    userPrompt = userPrompt,
                    imageBase64 = screenshotBase64
                )
            } else {
                callGemini(
                    apiKey = apiKey,
                    model = settings.smartModel,
                    systemPrompt = plannerSystemPrompt,
                    userPrompt = userPrompt,
                    imageBase64 = screenshotBase64
                )
            }
            parsePlannerResponse(raw)
        } catch (e: Exception) {
            PlannerResponse(
                thought = "",
                done = true,
                say = "API error",
                actions = emptyList(),
                error = e.message ?: "Network or API error"
            )
        }
    }

    /**
     * Fast Decider call: optional LLM risk check on top of local SafetyGate.
     * Falls back cleanly to non-blocking if disabled or timed out.
     */
    suspend fun fastRiskCheck(
        settings: AgentSettings,
        userTask: String,
        action: AgentAction,
        nodeLabel: String?
    ): RiskVerdict = withContext(Dispatchers.IO) {
        // 1. Always run deterministic local gate first
        val localVerdict = SafetyGate.evaluate(action, nodeLabel)
        if (localVerdict.isRisky) return@withContext localVerdict

        // 2. Optionally ask fast decider model for semantic risk (e.g. subtle confirmation buttons)
        if (!settings.useFastDecider) return@withContext RiskVerdict(false, "")
        val apiKey = settings.activeApiKey()
        if (apiKey.isBlank()) return@withContext RiskVerdict(false, "")

        val prompt = """
            Task: "$userTask"
            Proposed action: type=${action.type}, target="${nodeLabel ?: action.targetLabel ?: ""}", text="${action.text ?: ""}"
            Question: Would executing this action immediately send a message/email, make a payment, delete data, or submit sensitive credentials?
        """.trimIndent()

        return@withContext try {
            val raw = if (settings.provider == "openrouter") {
                callOpenRouter(apiKey, settings.fastModel, deciderSystemPrompt, prompt, null)
            } else {
                callGemini(apiKey, settings.fastModel, deciderSystemPrompt, prompt, null)
            }
            val cleaned = stripCodeFence(raw)
            val json = JSONObject(cleaned)
            RiskVerdict(
                isRisky = json.optBoolean("answer", false),
                reason = json.optString("reason", "Flagged by fast decider")
            )
        } catch (_: Exception) {
            // Do not crash on decider timeout; local SafetyGate already checked hard rules
            RiskVerdict(false, "")
        }
    }

    private fun callGemini(
        apiKey: String,
        model: String,
        systemPrompt: String,
        userPrompt: String,
        imageBase64: String?
    ): String {
        val url = "https://generativelanguage.googleapis.com/v1beta/models/${model.trim()}:generateContent?key=$apiKey"
        val parts = JSONArray().apply {
            put(JSONObject().put("text", userPrompt))
            if (!imageBase64.isNullOrBlank()) {
                put(
                    JSONObject().put(
                        "inline_data",
                        JSONObject()
                            .put("mime_type", "image/jpeg")
                            .put("data", imageBase64)
                    )
                )
            }
        }

        val payload = JSONObject()
            .put("system_instruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemPrompt))))
            .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", parts)))
            .put(
                "generationConfig",
                JSONObject()
                    .put("temperature", 0.1)
                    .put("responseMimeType", "application/json")
            )

        val request = Request.Builder()
            .url(url)
            .post(payload.toString().toRequestBody(jsonMediaType))
            .build()

        client.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IllegalStateException("Gemini HTTP ${response.code}: ${body.take(220)}")
            }
            val root = JSONObject(body)
            return root
                .getJSONArray("candidates")
                .getJSONObject(0)
                .getJSONObject("content")
                .getJSONArray("parts")
                .getJSONObject(0)
                .getString("text")
        }
    }

    private fun callOpenRouter(
        apiKey: String,
        model: String,
        systemPrompt: String,
        userPrompt: String,
        imageBase64: String?
    ): String {
        val url = "https://openrouter.ai/api/v1/chat/completions"
        val contentArray = JSONArray().apply {
            put(JSONObject().put("type", "text").put("text", userPrompt))
            if (!imageBase64.isNullOrBlank()) {
                put(
                    JSONObject()
                        .put("type", "image_url")
                        .put("image_url", JSONObject().put("url", "data:image/jpeg;base64,$imageBase64"))
                )
            }
        }

        val messages = JSONArray()
            .put(JSONObject().put("role", "system").put("content", systemPrompt))
            .put(JSONObject().put("role", "user").put("content", contentArray))

        val payload = JSONObject()
            .put("model", model.trim())
            .put("temperature", 0.1)
            .put("messages", messages)

        val request = Request.Builder()
            .url(url)
            .addHeader("Authorization", "Bearer $apiKey")
            .addHeader("HTTP-Referer", "https://github.com/walidboulanouar/freefall")
            .addHeader("X-Title", "Freefall Android")
            .post(payload.toString().toRequestBody(jsonMediaType))
            .build()

        client.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IllegalStateException("OpenRouter HTTP ${response.code}: ${body.take(220)}")
            }
            val root = JSONObject(body)
            return root
                .getJSONArray("choices")
                .getJSONObject(0)
                .getJSONObject("message")
                .getString("content")
        }
    }

    private fun parsePlannerResponse(raw: String): PlannerResponse {
        val cleaned = stripCodeFence(raw)
        return try {
            val json = JSONObject(cleaned)
            val arr = json.optJSONArray("actions") ?: JSONArray()
            val actions = mutableListOf<AgentAction>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                actions.add(
                    AgentAction(
                        type = obj.optString("type", "").lowercase(Locale.ROOT),
                        x = if (obj.has("x") && !obj.isNull("x")) obj.optInt("x") else null,
                        y = if (obj.has("y") && !obj.isNull("y")) obj.optInt("y") else null,
                        direction = obj.optString("direction").takeIf { it.isNotBlank() },
                        text = obj.optString("text").takeIf { it.isNotBlank() },
                        targetLabel = obj.optString("target_label").takeIf { it.isNotBlank() },
                        nodeIndex = if (obj.has("node_index") && !obj.isNull("node_index")) obj.optInt("node_index") else null,
                        waitMs = if (obj.has("ms") && !obj.isNull("ms")) obj.optLong("ms") else null
                    )
                )
            }
            PlannerResponse(
                thought = json.optString("thought", ""),
                done = json.optBoolean("done", false),
                say = json.optString("say", ""),
                actions = actions,
                rawText = raw
            )
        } catch (e: Exception) {
            PlannerResponse(
                thought = "",
                done = true,
                say = "Invalid JSON reply",
                actions = emptyList(),
                rawText = raw,
                error = "Could not parse model JSON: ${e.message}"
            )
        }
    }

    private fun stripCodeFence(input: String): String {
        val trimmed = input.trim()
        if (!trimmed.startsWith("```")) return trimmed
        val firstNewline = trimmed.indexOf('\n')
        val lastFence = trimmed.lastIndexOf("```")
        return if (firstNewline != -1 && lastFence > firstNewline) {
            trimmed.substring(firstNewline + 1, lastFence).trim()
        } else {
            trimmed.replace("```json", "").replace("```", "").trim()
        }
    }
}
