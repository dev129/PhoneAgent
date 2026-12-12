package com.dev129.phoneagent

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Google Gemini (generateContent REST API) behind the same [LlmClient] interface as Claude.
 *
 * The agent loop builds Claude-shaped requests; this class converts them to Gemini's format and
 * converts the answer back. Every Gemini part the model returns is kept verbatim under "_gpart"
 * on the block made from it and sent back unchanged on the next call, so Gemini's thought
 * signatures (required for function calling on Gemini 3) survive. Screen text reaches this class
 * only after the SafetyGate, exactly as for Claude.
 */
class GeminiClient(
    private val apiKeyProvider: () -> String?,
    private val modelProvider: () -> String,
    private val effortProvider: () -> String,
) : LlmClient {

    @Volatile private var current: HttpURLConnection? = null
    @Volatile private var cancelled = false
    /** Set after a model rejects thinkingConfig, so later calls leave it out. */
    @Volatile private var skipThinkingConfig = false
    private var syntheticIds = 0

    override fun cancel() {
        cancelled = true
        try { current?.disconnect() } catch (_: Exception) {}
    }

    override fun createMessage(body: JSONObject): JSONObject {
        val key = apiKeyProvider() ?: throw ApiException(0, "no_api_key", "Add your Gemini API key in Settings first.")
        cancelled = false
        val model = modelProvider()
        var malformedRetries = 0
        var attempt = 0
        while (true) {
            if (cancelled) throw IOException("cancelled")
            attempt++
            val req = toGemini(body)
            val (code, text, headers) = post(model, key, req)
            if (code in 200..299) {
                val g = JSONObject(text)
                val finish = g.optJSONArray("candidates")?.optJSONObject(0)?.optString("finishReason").orEmpty()
                if (finish == "MALFORMED_FUNCTION_CALL" && malformedRetries < 1) {
                    malformedRetries++
                    continue
                }
                return fromGemini(g)
            }
            val err = try { JSONObject(text).optJSONObject("error") } catch (e: Exception) { null }
            val status = err?.optString("status").orEmpty().ifEmpty { "http_$code" }
            val msg = err?.optString("message").orEmpty().ifEmpty { text.take(300) }
            if (code == 400 && !skipThinkingConfig && msg.contains("thinking", ignoreCase = true)) {
                skipThinkingConfig = true // this model has no thinking levels; retry without them
                continue
            }
            val retryable = code == 429 || code >= 500
            if (retryable && attempt < MAX_ATTEMPTS) {
                val wait = retryDelaySeconds(err) ?: headers?.toDoubleOrNull() ?: (3.0 * attempt)
                Thread.sleep((wait * 1000).toLong().coerceIn(1_000, 40_000))
                continue
            }
            throw ApiException(code, status, if (code == 429) "Gemini rate limit or free quota used up: $msg" else msg)
        }
    }

    private data class Http(val code: Int, val text: String, val retryAfter: String?)

    private fun post(model: String, key: String, req: JSONObject): Http {
        var ioAttempt = 0
        while (true) {
            ioAttempt++
            val url = URL("$BASE/${URLEncoder.encode(model, "UTF-8")}:generateContent")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 20_000
                readTimeout = 180_000
                doOutput = true
                setRequestProperty("content-type", "application/json")
                setRequestProperty("x-goog-api-key", key)
            }
            current = conn
            try {
                conn.outputStream.use { it.write(req.toString().toByteArray(Charsets.UTF_8)) }
                val code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                return Http(code, text, conn.getHeaderField("retry-after"))
            } catch (e: IOException) {
                if (ioAttempt < MAX_ATTEMPTS && !cancelled) { Thread.sleep(1500L * ioAttempt); continue }
                throw e
            } finally {
                conn.disconnect()
                current = null
            }
        }
    }

    private fun retryDelaySeconds(err: JSONObject?): Double? {
        val details = err?.optJSONArray("details") ?: return null
        for (i in 0 until details.length()) {
            val d = details.optJSONObject(i) ?: continue
            val v = d.optString("retryDelay") // e.g. "31s"
            if (v.endsWith("s")) return v.dropLast(1).toDoubleOrNull()
        }
        return null
    }

    // ------------------------------------------------------------------ Claude shape -> Gemini

    fun toGemini(body: JSONObject): JSONObject {
        val out = JSONObject()

        val sys = StringBuilder()
        when (val s = body.opt("system")) {
            is String -> sys.append(s)
            is JSONArray -> for (i in 0 until s.length()) sys.append(s.getJSONObject(i).optString("text")).append("\n")
        }
        if (sys.isNotBlank()) {
            out.put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", sys.toString().trim()))))
        }

        body.optJSONArray("tools")?.let { tools ->
            val decls = JSONArray()
            for (i in 0 until tools.length()) {
                val t = tools.getJSONObject(i)
                val d = JSONObject().put("name", t.getString("name")).put("description", t.optString("description"))
                val schema = t.optJSONObject("input_schema")
                val props = schema?.optJSONObject("properties")
                if (schema != null && props != null && props.length() > 0) d.put("parameters", cleanSchema(schema))
                decls.put(d)
            }
            out.put("tools", JSONArray().put(JSONObject().put("functionDeclarations", decls)))
            out.put("toolConfig", JSONObject().put("functionCallingConfig", JSONObject().put("mode", "AUTO")))
        }

        val gen = JSONObject().put("maxOutputTokens", 8192)
        if (!skipThinkingConfig) {
            val level = when (effortProvider()) { "low" -> "low"; "medium" -> "medium"; else -> "high" }
            gen.put("thinkingConfig", JSONObject().put("thinkingLevel", level))
        }
        out.put("generationConfig", gen)

        // Remember each tool call's name and whether Gemini gave it an id, for the tool results.
        val calls = HashMap<String, Pair<String, Boolean>>()
        val contents = JSONArray()
        val msgs = body.optJSONArray("messages") ?: JSONArray()
        for (i in 0 until msgs.length()) {
            val m = msgs.getJSONObject(i)
            val blocks = m.opt("content")
            val parts = JSONArray()
            if (m.optString("role") == "assistant") {
                if (blocks is JSONArray) for (j in 0 until blocks.length()) {
                    val b = blocks.getJSONObject(j)
                    if (b.optString("type") == "tool_use") {
                        calls[b.getString("id")] = b.getString("name") to b.optBoolean("_gemini_id", false)
                    }
                    val raw = b.optJSONObject("_gpart")
                    when {
                        raw != null -> parts.put(raw)
                        b.optString("type") == "text" -> parts.put(JSONObject().put("text", b.optString("text")))
                        b.optString("type") == "tool_use" -> parts.put(JSONObject()
                            .put("functionCall", JSONObject().put("name", b.getString("name")).put("args", b.optJSONObject("input") ?: JSONObject()))
                            .put("thoughtSignature", DUMMY_SIGNATURE))
                    }
                }
                if (parts.length() > 0) contents.put(JSONObject().put("role", "model").put("parts", parts))
            } else {
                val images = JSONArray()
                when (blocks) {
                    is String -> parts.put(JSONObject().put("text", blocks))
                    is JSONArray -> for (j in 0 until blocks.length()) {
                        val b = blocks.getJSONObject(j)
                        when (b.optString("type")) {
                            "text" -> parts.put(JSONObject().put("text", b.optString("text")))
                            "image" -> images.put(inline(b))
                            "tool_result" -> {
                                val id = b.getString("tool_use_id")
                                val (name, hadId) = calls[id] ?: ("unknown" to false)
                                val txt = StringBuilder()
                                val c = b.opt("content")
                                if (c is String) txt.append(c)
                                if (c is JSONArray) for (k in 0 until c.length()) {
                                    val cb = c.getJSONObject(k)
                                    if (cb.optString("type") == "text") txt.append(cb.optString("text")).append("\n")
                                    if (cb.optString("type") == "image") images.put(inline(cb))
                                }
                                val resp = JSONObject().put(if (b.optBoolean("is_error")) "error" else "result", txt.toString().trim())
                                val fr = JSONObject().put("name", name).put("response", resp)
                                if (hadId) fr.put("id", id)
                                parts.put(JSONObject().put("functionResponse", fr))
                            }
                        }
                    }
                }
                for (k in 0 until images.length()) parts.put(images.get(k))
                if (parts.length() > 0) contents.put(JSONObject().put("role", "user").put("parts", parts))
            }
        }
        out.put("contents", contents)
        return out
    }

    private fun inline(imageBlock: JSONObject): JSONObject {
        val src = imageBlock.getJSONObject("source")
        return JSONObject().put("inlineData", JSONObject()
            .put("mimeType", src.optString("media_type", "image/jpeg")).put("data", src.getString("data")))
    }

    /** Gemini's `parameters` takes an OpenAPI subset: drop keywords it doesn't know. */
    private fun cleanSchema(s: JSONObject): JSONObject {
        val out = JSONObject()
        for (k in s.keys()) {
            when (k) {
                "additionalProperties", "strict", "\$schema" -> {}
                "properties" -> {
                    val p = s.getJSONObject(k); val np = JSONObject()
                    for (pk in p.keys()) np.put(pk, cleanSchema(p.getJSONObject(pk)))
                    out.put(k, np)
                }
                "items" -> out.put(k, cleanSchema(s.getJSONObject(k)))
                else -> out.put(k, s.get(k))
            }
        }
        return out
    }

    // ------------------------------------------------------------------ Gemini -> Claude shape

    fun fromGemini(g: JSONObject): JSONObject {
        val content = JSONArray()
        val cand = g.optJSONArray("candidates")?.optJSONObject(0)
        var sawCall = false
        cand?.optJSONObject("content")?.optJSONArray("parts")?.let { parts ->
            for (i in 0 until parts.length()) {
                val p = parts.getJSONObject(i)
                val fc = p.optJSONObject("functionCall")
                when {
                    fc != null -> {
                        sawCall = true
                        val hasId = fc.optString("id").isNotEmpty()
                        val id = if (hasId) fc.getString("id") else "gcall_${++syntheticIds}"
                        content.put(JSONObject().put("type", "tool_use").put("id", id).put("name", fc.optString("name"))
                            .put("input", fc.optJSONObject("args") ?: JSONObject())
                            .put("_gemini_id", hasId).put("_gpart", p))
                    }
                    p.has("text") && !p.optBoolean("thought") ->
                        content.put(JSONObject().put("type", "text").put("text", p.optString("text")).put("_gpart", p))
                    else -> content.put(JSONObject().put("type", "gemini_part").put("_gpart", p)) // e.g. a bare signature
                }
            }
        }
        val finish = cand?.optString("finishReason").orEmpty()
        val blocked = cand == null && g.optJSONObject("promptFeedback")?.has("blockReason") == true
        val stop = when {
            blocked -> "refusal"
            finish in REFUSAL_REASONS -> "refusal"
            finish == "MAX_TOKENS" -> "max_tokens"
            sawCall -> "tool_use"
            else -> "end_turn"
        }
        val usage = JSONObject()
        g.optJSONObject("usageMetadata")?.let { u ->
            val cached = u.optLong("cachedContentTokenCount")
            usage.put("input_tokens", (u.optLong("promptTokenCount") - cached).coerceAtLeast(0))
            usage.put("cache_read_input_tokens", cached)
            usage.put("output_tokens", u.optLong("candidatesTokenCount") + u.optLong("thoughtsTokenCount"))
        }
        return JSONObject().put("content", content).put("stop_reason", stop).put("usage", usage)
    }

    companion object {
        const val BASE = "https://generativelanguage.googleapis.com/v1beta/models"
        private const val MAX_ATTEMPTS = 3
        /** Google's documented placeholder for function calls Gemini didn't generate itself. */
        private const val DUMMY_SIGNATURE = "context_engineering_is_the_way to_go"
        private val REFUSAL_REASONS = setOf("SAFETY", "RECITATION", "PROHIBITED_CONTENT", "BLOCKLIST", "SPII", "IMAGE_SAFETY")
    }
}
