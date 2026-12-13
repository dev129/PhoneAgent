package com.dev129.phoneagent

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * The on-device model (llama.cpp's llama-server on 127.0.0.1) behind the same [LlmClient]
 * interface as Claude and Gemini. Pure JVM, so the conversion and the HTTP call are tested
 * off-device against the same server binary the phone runs.
 *
 * Small models have small memories, so the request is trimmed: the system prompt, the task and the
 * last [keepScreens] screens are sent in full; older screens are replaced by a one-line note.
 * Screenshots are never sent (the local model is text-only). Every call must be a tool call
 * (tool_choice "required"), which llama.cpp enforces with a grammar.
 */
class LocalClient(
    private val endpoint: () -> LocalServer.Endpoint,
    private val keepScreens: Int = 1, // one full screen: older ones become a line, so the cached prompt stays valid
    private val maxOutputTokens: Int = 400,
) : LlmClient {

    @Volatile private var current: HttpURLConnection? = null
    @Volatile private var cancelled = false

    override fun cancel() {
        cancelled = true
        try { current?.disconnect() } catch (_: Exception) {}
    }

    override fun createMessage(body: JSONObject): JSONObject {
        cancelled = false
        val ep = try { endpoint() } catch (e: IOException) {
            throw ApiException(0, "local_engine", e.message ?: "The on-device model could not start.")
        }
        val req = toOpenAi(body)
        var nudged = false
        while (true) {
            if (cancelled) throw IOException("cancelled")
            val (code, text) = post(ep, req)
            if (code !in 200..299) {
                val msg = try { JSONObject(text).optJSONObject("error")?.optString("message") } catch (e: Exception) { null }
                throw ApiException(if (code == 401) 500 else code, "local_http_$code", "On-device model error: " + (msg ?: text.take(300)))
            }
            val out = fromOpenAi(JSONObject(text))
            val hasTool = (0 until out.getJSONArray("content").length()).any {
                out.getJSONArray("content").getJSONObject(it).optString("type") == "tool_use"
            }
            if (!hasTool && !nudged) {
                // Small models sometimes answer in prose. Ask once more for a tool call.
                nudged = true
                req.getJSONArray("messages").put(JSONObject().put("role", "user")
                    .put("content", "Reply with exactly one tool call. If the task is done, call finish."))
                continue
            }
            return out
        }
    }

    /**
     * Reads the system prompt and tool list into the engine's cache ahead of the first task, so the
     * first step only has to read the task and the screen. Returns true if the engine answered.
     */
    fun prefill(system: String, tools: JSONArray): Boolean {
        val ep = endpoint()
        val body = JSONObject().put("system", system).put("tools", tools)
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", "Ready.")))
        val req = toOpenAi(body).put("max_tokens", 1)
        return post(ep, req).first in 200..299
    }

    private fun post(ep: LocalServer.Endpoint, req: JSONObject): Pair<Int, String> {
        val conn = (URL("${ep.baseUrl}/v1/chat/completions").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 5_000
            readTimeout = 600_000 // a phone CPU can take minutes on a long first prompt
            doOutput = true
            setRequestProperty("content-type", "application/json")
            setRequestProperty("authorization", "Bearer ${ep.apiKey}")
        }
        current = conn
        try {
            conn.outputStream.use { it.write(req.toString().toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            return code to (stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty())
        } finally {
            conn.disconnect()
            current = null
        }
    }

    // ------------------------------------------------------------------ Claude shape -> OpenAI chat

    fun toOpenAi(body: JSONObject): JSONObject {
        val msgs = JSONArray()
        val sys = StringBuilder()
        when (val s = body.opt("system")) {
            is String -> sys.append(s)
            is JSONArray -> for (i in 0 until s.length()) sys.append(s.getJSONObject(i).optString("text")).append("\n")
        }
        if (sys.isNotBlank()) msgs.put(JSONObject().put("role", "system").put("content", sys.toString().trim()))

        val src = body.optJSONArray("messages") ?: JSONArray()
        // Which user messages carry a screen (the first one and every tool result); keep only the newest.
        val screenMsgIdx = (0 until src.length()).filter { i ->
            val m = src.getJSONObject(i)
            m.optString("role") == "user" && (i == 0 || hasToolResult(m))
        }
        val keep = screenMsgIdx.takeLast(keepScreens).toSet()

        for (i in 0 until src.length()) {
            val m = src.getJSONObject(i)
            val blocks = m.opt("content")
            val trimmed = i in screenMsgIdx && i !in keep
            if (m.optString("role") == "assistant") {
                val text = StringBuilder()
                val calls = JSONArray()
                if (blocks is JSONArray) for (j in 0 until blocks.length()) {
                    val b = blocks.getJSONObject(j)
                    when (b.optString("type")) {
                        "text" -> text.append(b.optString("text"))
                        "tool_use" -> calls.put(JSONObject().put("id", b.getString("id")).put("type", "function")
                            .put("function", JSONObject().put("name", b.getString("name"))
                                .put("arguments", (b.optJSONObject("input") ?: JSONObject()).toString())))
                    }
                } else if (blocks is String) text.append(blocks)
                val am = JSONObject().put("role", "assistant").put("content", text.toString())
                if (calls.length() > 0) am.put("tool_calls", calls)
                msgs.put(am)
            } else {
                val userText = StringBuilder()
                when (blocks) {
                    is String -> userText.append(blocks)
                    is JSONArray -> for (j in 0 until blocks.length()) {
                        val b = blocks.getJSONObject(j)
                        when (b.optString("type")) {
                            "text" -> userText.append(if (trimmed && i > 0) "" else b.optString("text")).append("\n")
                            "tool_result" -> {
                                val txt = StringBuilder()
                                val c = b.opt("content")
                                if (c is String) txt.append(c)
                                if (c is JSONArray) for (k in 0 until c.length()) {
                                    val cb = c.getJSONObject(k)
                                    if (cb.optString("type") == "text") txt.append(cb.optString("text")).append("\n")
                                }
                                val content = if (trimmed) firstLine(txt.toString()) + "\n(older screen left out to save memory)"
                                              else txt.toString().trim()
                                msgs.put(JSONObject().put("role", "tool")
                                    .put("tool_call_id", b.getString("tool_use_id"))
                                    .put("content", (if (b.optBoolean("is_error")) "ERROR: " else "") + content))
                            }
                        }
                    }
                }
                if (i == 0 && trimmed) {
                    // The first message holds the task; keep the task line, drop its old screen.
                    val t = userText.toString()
                    userText.setLength(0)
                    userText.append(t.substringBefore("Current screen:").trim()).append("\n(first screen left out to save memory)")
                }
                if (userText.isNotBlank()) msgs.put(JSONObject().put("role", "user").put("content", userText.toString().trim()))
            }
        }

        val tools = JSONArray()
        body.optJSONArray("tools")?.let { ts ->
            for (i in 0 until ts.length()) {
                val t = ts.getJSONObject(i)
                val params = JSONObject(t.optJSONObject("input_schema")?.toString() ?: "{\"type\":\"object\",\"properties\":{}}")
                tools.put(JSONObject().put("type", "function").put("function", JSONObject()
                    .put("name", t.getString("name"))
                    .put("description", t.optString("description"))
                    .put("parameters", params)))
            }
        }

        return JSONObject()
            .put("messages", msgs)
            .put("tools", tools)
            .put("tool_choice", "required")
            .put("parallel_tool_calls", false)
            .put("max_tokens", maxOutputTokens)
            .put("temperature", 0.2)
            .put("cache_prompt", true)
            .put("chat_template_kwargs", JSONObject().put("enable_thinking", false))
    }

    // ------------------------------------------------------------------ OpenAI chat -> Claude shape

    fun fromOpenAi(r: JSONObject): JSONObject {
        val choice = r.optJSONArray("choices")?.optJSONObject(0) ?: JSONObject()
        val msg = choice.optJSONObject("message") ?: JSONObject()
        val content = JSONArray()
        val text = msg.optString("content").let { if (msg.isNull("content")) "" else it }.trim()
        if (text.isNotEmpty()) content.put(JSONObject().put("type", "text").put("text", text))
        val calls = msg.optJSONArray("tool_calls") ?: JSONArray()
        for (i in 0 until calls.length()) {
            val c = calls.getJSONObject(i)
            val f = c.optJSONObject("function") ?: continue
            val args = try { JSONObject(f.optString("arguments").ifBlank { "{}" }) } catch (e: Exception) { JSONObject() }
            val id = c.optString("id").ifBlank { "local_$i" }
            content.put(JSONObject().put("type", "tool_use").put("id", id).put("name", f.optString("name")).put("input", args))
        }
        val stop = when {
            calls.length() > 0 -> "tool_use"
            choice.optString("finish_reason") == "length" -> "max_tokens"
            else -> "end_turn"
        }
        val u = r.optJSONObject("usage") ?: JSONObject()
        val cached = u.optJSONObject("prompt_tokens_details")?.optLong("cached_tokens") ?: 0L
        return JSONObject()
            .put("role", "assistant")
            .put("content", content)
            .put("stop_reason", stop)
            .put("usage", JSONObject()
                .put("input_tokens", (u.optLong("prompt_tokens") - cached).coerceAtLeast(0))
                .put("output_tokens", u.optLong("completion_tokens"))
                .put("cache_read_input_tokens", cached))
            .put("_timings", r.optJSONObject("timings") ?: JSONObject())
    }

    private fun hasToolResult(m: JSONObject): Boolean {
        val c = m.opt("content") as? JSONArray ?: return false
        return (0 until c.length()).any { c.getJSONObject(it).optString("type") == "tool_result" }
    }

    private fun firstLine(s: String) = s.trim().lineSequence().firstOrNull().orEmpty().take(160)
}
