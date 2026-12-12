package com.dev129.phoneagent

import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Minimal Claude Messages API client over HttpURLConnection + org.json (both built into Android),
 * so the app needs no third-party libraries. Talks only to api.anthropic.com.
 */
class ClaudeClient(private val apiKeyProvider: () -> String?) : LlmClient {

    @Volatile
    private var current: HttpURLConnection? = null

    @Volatile
    private var cancelled = false

    /** Aborts an in-flight request (used by Stop). */
    override fun cancel() {
        cancelled = true
        try {
            current?.disconnect()
        } catch (_: Exception) {
        }
    }

    override fun createMessage(body: JSONObject): JSONObject {
        val key = apiKeyProvider() ?: throw ApiException(0, "no_api_key", "Add your Claude API key in Settings first.")
        cancelled = false
        var attempt = 0
        while (true) {
            if (cancelled) throw IOException("cancelled")
            attempt++
            val conn = (URL(ENDPOINT).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 20_000
                readTimeout = 180_000
                doOutput = true
                setRequestProperty("content-type", "application/json")
                setRequestProperty("x-api-key", key)
                setRequestProperty("anthropic-version", API_VERSION)
                setRequestProperty("anthropic-beta", BETAS)
            }
            current = conn
            try {
                conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
                val code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                if (code in 200..299) return JSONObject(text)

                val err = try {
                    JSONObject(text).optJSONObject("error")
                } catch (e: Exception) {
                    null
                }
                val type = err?.optString("type").orEmpty().ifEmpty { "http_$code" }
                val msg = err?.optString("message").orEmpty().ifEmpty { text.take(300) }
                val retryable = code == 429 || code == 529 || code >= 500
                if (retryable && attempt < MAX_ATTEMPTS) {
                    val ra = conn.getHeaderField("retry-after")?.toDoubleOrNull()
                    Thread.sleep(((ra ?: (2.0 * attempt)) * 1000).toLong().coerceAtMost(30_000))
                    continue
                }
                throw ApiException(code, type, msg)
            } catch (e: IOException) {
                if (e is ApiException) throw e
                if (attempt < MAX_ATTEMPTS && !cancelled) {
                    Thread.sleep(1500L * attempt)
                    continue
                }
                throw e
            } finally {
                conn.disconnect()
                current = null
            }
        }
    }

    companion object {
        const val ENDPOINT = "https://api.anthropic.com/v1/messages"
        const val API_VERSION = "2026-10-21"
        /** Server-side refusal fallback (fallbacks: "default"). */
        const val BETAS = "server-side-fallback-2026-07-01"
        private const val MAX_ATTEMPTS = 3
    }
}
