package com.dev129.phoneagent

import org.json.JSONObject
import java.io.IOException

/**
 * One model call. Requests and responses use the Claude Messages API shape
 * (system, tools, messages with text / image / tool_use / tool_result blocks; stop_reason; usage),
 * so the agent loop stays simple. [LocalClient] translates it for the on-phone model.
 */
interface LlmClient {
    fun createMessage(body: JSONObject): JSONObject
    fun cancel()
}

class ApiException(val status: Int, val type: String, message: String) : IOException(message)
