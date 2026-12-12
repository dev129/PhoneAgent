package com.dev129.phoneagent

import org.json.JSONObject
import java.io.IOException

/**
 * One model call. Requests and responses use the Claude Messages API shape
 * (system, tools, messages with text / image / tool_use / tool_result blocks; stop_reason; usage),
 * so the agent loop and the safety gate are the same for every provider.
 * [GeminiClient] translates that shape to and from Gemini's generateContent.
 */
interface LlmClient {
    fun createMessage(body: JSONObject): JSONObject
    fun cancel()
}

class ApiException(val status: Int, val type: String, message: String) : IOException(message)
