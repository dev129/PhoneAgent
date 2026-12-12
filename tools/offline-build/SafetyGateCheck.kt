// Plain-JVM checks of the safety gate's rules (no phone needed).
// Run by tools/offline-build/build.sh after compiling the app classes.
package com.dev129.phoneagent

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import org.json.JSONArray
import org.json.JSONObject

private var failures = 0
private fun check(name: String, ok: Boolean) {
    println((if (ok) "PASS " else "FAIL ") + name)
    if (!ok) failures++
}

// The gate never touches the node, so a null stands in for it (the framework class can't load on a plain JVM).
@Suppress("UNCHECKED_CAST")
private fun <T> fakeNode(): T = null as T

private fun el(id: Int, label: String, editable: Boolean = false, password: Boolean = false, secret: Boolean = false) =
    UiElement(id, if (editable) "Field" else "Button", label, emptyList(), Rect(0, 0, 10, 10), fakeNode<AccessibilityNodeInfo>(),
        editable, !editable, false, password, secret)

private fun screen(pkg: String, raw: String, els: List<UiElement> = emptyList()) =
    Screen(pkg, pkg, els, raw, els.any { it.isPassword }, els.any { it.isSecretField }, els.any { it.editable },
        false, 1080, 2400, false)

fun main() {
    check("mask OTP", !SafetyGate.maskSecrets("Your OTP is 482913").contains("482913"))
    check("mask card", !SafetyGate.maskSecrets("card 4111 1111 1111 1111").contains("1111 1111"))
    check("keep train no", SafetyGate.maskSecrets("Train 12951 departs 16:35").contains("12951"))
    check("password field is secret", SafetyGate.isSecretField(true, true, 0, "Password"))
    check("OTP field is secret", SafetyGate.isSecretField(false, true, 0, "Enter OTP"))
    check("search field not secret", !SafetyGate.isSecretField(false, true, 0, "Search YouTube"))
    check("UPI app is hard", SafetyGate.classify(screen("com.phonepe.app", "Home")).level == SafetyGate.Level.HARD)
    check("bank app is hard", SafetyGate.isHardPackage("com.sbi.lotusintouch"))
    check("YouTube is safe", SafetyGate.classify(screen("com.google.android.youtube", "Search lofi")).level == SafetyGate.Level.SAFE)
    check("checkout page is soft", SafetyGate.classify(screen("com.android.chrome", "Total ₹499 Pay now Card number")).level != SafetyGate.Level.SAFE)
    check("password screen not safe", SafetyGate.classify(screen("in.amazon.mShop.android.shopping", "Sign in",
        listOf(el(1, "[hidden password field]", editable = true, password = true, secret = true)))).level != SafetyGate.Level.SAFE)
    check("no typing into secret field", SafetyGate.checkType(el(2, "[hidden password field]", editable = true, password = true, secret = true)) != null)
    check("typing into search ok", SafetyGate.checkType(el(3, "Search", editable = true)) == null)
    check("Pay needs approval", SafetyGate.confirmationFor("Pay ₹499") != null)
    check("Book now needs approval", SafetyGate.confirmationFor("Book now") != null)
    check("Place order needs approval", SafetyGate.confirmationFor("Place order") != null)
    check("Send needs approval", SafetyGate.confirmationFor("Send") != null)
    check("Search needs no approval", SafetyGate.confirmationFor("Search") == null)
    geminiChecks()
    blockerChecks()
    localChecks()
    liveLocalCheck()
    println(if (failures == 0) "ALL PASS" else "$failures FAILED")
    if (failures > 0) System.exit(1)
}

/** Gemini adapter: Claude-shaped request in, Gemini request out, and back, without the network. */
private fun geminiChecks() {
    val g = GeminiClient({ "k" }, { "gemini-3.8-flash" }, { "low" })
    val gResp = JSONObject("""{"candidates":[{"finishReason":"STOP","content":{"role":"model","parts":[
        {"text":"Opening YouTube"},
        {"functionCall":{"id":"c1","name":"open_app","args":{"app_name":"YouTube"}},"thoughtSignature":"SIG123"}]}}],
        "usageMetadata":{"promptTokenCount":1000,"candidatesTokenCount":20,"thoughtsTokenCount":30,"cachedContentTokenCount":400}}""")
    val claudeShaped = g.fromGemini(gResp)
    val blocks = claudeShaped.getJSONArray("content")
    check("gemini: call becomes tool_use", claudeShaped.getString("stop_reason") == "tool_use" &&
        blocks.getJSONObject(1).getString("name") == "open_app" && blocks.getJSONObject(1).getString("id") == "c1")
    check("gemini: usage mapped", claudeShaped.getJSONObject("usage").getLong("input_tokens") == 600L &&
        claudeShaped.getJSONObject("usage").getLong("output_tokens") == 50L)

    val body = JSONObject()
        .put("system", JSONArray().put(JSONObject().put("type", "text").put("text", "SYS")))
        .put("tools", Tools.definitions())
        .put("messages", JSONArray()
            .put(JSONObject().put("role", "user").put("content", JSONArray().put(JSONObject().put("type", "text").put("text", "task"))))
            .put(JSONObject().put("role", "assistant").put("content", blocks))
            .put(JSONObject().put("role", "user").put("content", JSONArray().put(JSONObject()
                .put("type", "tool_result").put("tool_use_id", "c1")
                .put("content", JSONArray().put(JSONObject().put("type", "text").put("text", "Opened YouTube")))))))
    val req = g.toGemini(body)
    val reqText = req.toString()
    check("gemini: system instruction", req.getJSONObject("systemInstruction").getJSONArray("parts").getJSONObject(0).getString("text") == "SYS")
    check("gemini: schemas cleaned", !reqText.contains("additionalProperties") && !reqText.contains("\"strict\""))
    val decls = req.getJSONArray("tools").getJSONObject(0).getJSONArray("functionDeclarations")
    val readScreen = (0 until decls.length()).map { decls.getJSONObject(it) }.first { it.getString("name") == "read_screen" }
    check("gemini: no-arg tool has no parameters", !readScreen.has("parameters"))
    val contents = req.getJSONArray("contents")
    check("gemini: roles user/model/user", contents.length() == 3 && contents.getJSONObject(1).getString("role") == "model")
    check("gemini: thought signature sent back", contents.getJSONObject(1).getJSONArray("parts").getJSONObject(1).getString("thoughtSignature") == "SIG123")
    val fr = contents.getJSONObject(2).getJSONArray("parts").getJSONObject(0).getJSONObject("functionResponse")
    check("gemini: tool result as functionResponse", fr.getString("id") == "c1" && fr.getString("name") == "open_app" &&
        fr.getJSONObject("response").getString("result") == "Opened YouTube")
    check("gemini: safety stop is refusal", g.fromGemini(JSONObject("""{"candidates":[{"finishReason":"SAFETY"}]}""")).getString("stop_reason") == "refusal")
}

private fun blockerChecks() {
    check("IRCTC is a known blocker", Blockers.isBlocker("cris.org.in.prs.ima"))
    check("Chrome is not a blocker", !Blockers.isBlocker("com.android.chrome"))
    check("extra list parsed", Blockers.parseExtra("com.a.b, bad pkg,com.c.d\nx") == setOf("com.a.b", "com.c.d"))
    check("extra blocker found", Blockers.isBlocker("com.a.b", setOf("com.a.b")))
    check("refusal points to website", Blockers.openAppRefusal(Blockers.find("cris.org.in.prs.ima")!!).contains("irctc.co.in"))
    check("auto-off when idle", Blockers.shouldAutoOff("cris.org.in.prs.ima", emptySet(), true, false))
    check("no auto-off during a task", !Blockers.shouldAutoOff("cris.org.in.prs.ima", emptySet(), true, true))
    check("no auto-off when setting off", !Blockers.shouldAutoOff("cris.org.in.prs.ima", emptySet(), false, false))
    check("re-enable appends service", Reenable.withService("a/b", "x/y") == "a/b:x/y")
    check("re-enable keeps existing", Reenable.withService("a/b:x/y", "x/y") == "a/b:x/y")
    check("re-enable from empty", Reenable.withService(null, "x/y") == "x/y")
}


/** On-device model: file picking, sizing, and the Claude <-> OpenAI-chat conversion, without a phone. */
private fun localChecks() {
    fun f(path: String, size: Long, oid: String = "a".repeat(64)) = JSONObject().put("type", "file").put("path", path)
        .put("size", size).put("lfs", JSONObject().put("oid", oid).put("size", size))
    val tree = JSONArray()
        .put(JSONObject().put("type", "file").put("path", "README.md").put("size", 3000))
        .put(f("Qwen3-1.7B-Q8_0.gguf", 1_830_000_000))
        .put(f("Qwen3-1.7B-Q4_0_4_4.gguf", 1_050_000_000))
        .put(f("Qwen3-1.7B-Q4_K_M.gguf", 1_110_000_000, "b".repeat(64)))
        .put(f("mmproj-Qwen3-Q4_K_M.gguf", 300_000_000))
        .put(f("Qwen3-1.7B-Q4_K_M-00001-of-00002.gguf", 600_000_000))
    val pick = LocalModels.pickFile("ggml-org/Qwen3-1.7B-GGUF", tree)
    check("local: picks Q4_K_M", pick?.path == "Qwen3-1.7B-Q4_K_M.gguf")
    check("local: keeps sha256 from lfs", pick?.sha256 == "b".repeat(64))
    check("local: download url", pick?.url == "https://huggingface.co/ggml-org/Qwen3-1.7B-GGUF/resolve/main/Qwen3-1.7B-Q4_K_M.gguf")
    val noKm = JSONArray().put(f("m-Q4_0_4_4.gguf", 1)).put(f("m-Q4_0.gguf", 2)).put(f("m-Q8_0.gguf", 3))
    check("local: Q4_0_4_4 is not taken for Q4_0", LocalModels.pickFile("a/b", noKm)?.path == "m-Q4_0.gguf")
    check("local: size cap respected", LocalModels.pickFile("a/b", tree, maxBytes = 1_000_000_000) == null)
    check("local: no gguf -> null", LocalModels.pickFile("a/b", JSONArray().put(JSONObject().put("type", "file").put("path", "x.bin").put("size", 5))) == null)
    check("local: repo name valid", LocalModels.isValidRepo("Qwen/Qwen3-4B-GGUF"))
    check("local: repo with path rejected", !LocalModels.isValidRepo("Qwen/../etc") && !LocalModels.isValidRepo("https://x.y/a"))
    check("local: 8 cores -> 4 threads", LocalModels.threadsFor(8) == 4)
    check("local: context trimmed on 6 GB", LocalModels.contextFor(LocalModels.byId("qwen3-1.7b"), 5.5) <= 6144)
    check("local: default model is 1.7B", LocalModels.byId(LocalModels.DEFAULT_ID)?.approxGb ?: 99.0 < 1.5)

    // Conversion
    val c = LocalClient({ throw java.io.IOException("not used") })
    fun screenMsg(n: Int) = JSONObject().put("role", "user").put("content", JSONArray()
        .put(JSONObject().put("type", "tool_result").put("tool_use_id", "t$n")
            .put("content", JSONArray().put(JSONObject().put("type", "text").put("text", "Tapped.\nCurrent screen:\nScreen $n line two")))))
    fun toolUse(n: Int) = JSONObject().put("role", "assistant").put("content", JSONArray()
        .put(JSONObject().put("type", "tool_use").put("id", "t$n").put("name", "tap").put("input", JSONObject().put("element", n))))
    val msgs = JSONArray().put(JSONObject().put("role", "user").put("content", JSONArray()
        .put(JSONObject().put("type", "text").put("text", "Task from the user: open YouTube\n\nCurrent screen:\nHome screen"))
        .put(JSONObject().put("type", "image").put("source", JSONObject().put("data", "xxx")))))
    for (n in 1..4) { msgs.put(toolUse(n)); msgs.put(screenMsg(n)) }
    val body = JSONObject().put("system", JSONArray().put(JSONObject().put("type", "text").put("text", "SYS")))
        .put("tools", JSONArray().put(JSONObject().put("name", "tap").put("description", "Tap")
            .put("input_schema", JSONObject().put("type", "object"))))
        .put("messages", msgs)
    val o = c.toOpenAi(body)
    val om = o.getJSONArray("messages")
    check("local: system first", om.getJSONObject(0).optString("role") == "system" && om.getJSONObject(0).optString("content") == "SYS")
    check("local: no images sent", !o.toString().contains("xxx"))
    val toolMsgs = (0 until om.length()).map { om.getJSONObject(it) }.filter { it.optString("role") == "tool" }
    check("local: tool results become tool messages", toolMsgs.size == 4 && toolMsgs[0].optString("tool_call_id") == "t1")
    check("local: old screens trimmed", !toolMsgs[0].optString("content").contains("line two") && toolMsgs[3].optString("content").contains("Screen 4 line two"))
    check("local: first task screen trimmed once old", om.getJSONObject(1).optString("content").contains("open YouTube") && !om.getJSONObject(1).optString("content").contains("Home screen"))
    val tc = om.getJSONObject(2).optJSONArray("tool_calls")?.optJSONObject(0)
    check("local: tool_use -> tool_calls", tc?.optJSONObject("function")?.optString("name") == "tap" &&
        JSONObject(tc.getJSONObject("function").getString("arguments")).optInt("element") == 1)
    check("local: tools as functions", o.getJSONArray("tools").getJSONObject(0).getJSONObject("function").has("parameters"))
    check("local: thinking off", o.optJSONObject("chat_template_kwargs")?.optBoolean("enable_thinking", true) == false)

    val reply = JSONObject().put("choices", JSONArray().put(JSONObject().put("finish_reason", "tool_calls")
        .put("message", JSONObject().put("role", "assistant").put("content", "")
            .put("tool_calls", JSONArray().put(JSONObject().put("id", "call_1").put("type", "function")
                .put("function", JSONObject().put("name", "open_app").put("arguments", "{\"app_name\":\"Chrome\"}")))))))
        .put("usage", JSONObject().put("prompt_tokens", 900).put("completion_tokens", 20)
            .put("prompt_tokens_details", JSONObject().put("cached_tokens", 800)))
    val back = c.fromOpenAi(reply)
    val tu = back.getJSONArray("content").getJSONObject(0)
    check("local: reply -> tool_use", tu.optString("type") == "tool_use" && tu.optString("name") == "open_app" &&
        tu.getJSONObject("input").optString("app_name") == "Chrome" && back.optString("stop_reason") == "tool_use")
    check("local: cached tokens mapped", back.getJSONObject("usage").optLong("cache_read_input_tokens") == 800L)
    val cut = c.fromOpenAi(JSONObject().put("choices", JSONArray().put(JSONObject().put("finish_reason", "length")
        .put("message", JSONObject().put("content", "blah")))))
    check("local: length -> max_tokens", cut.optString("stop_reason") == "max_tokens")

    // Download helpers
    val tmp = java.io.File.createTempFile("gguf", ".bin")
    tmp.writeBytes("GGUF".toByteArray() + ByteArray(100))
    check("local: gguf magic", ModelDownloader.isGguf(tmp))
    tmp.writeText("abc")
    check("local: sha256", ModelDownloader.sha256(tmp) == "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad")
    check("local: not gguf", !ModelDownloader.isGguf(tmp))
    tmp.delete()
}

/**
 * Runs the real arm64 engine binary under qemu with a tiny test model and drives it through
 * LocalServer + LocalClient. Skipped unless PHONEAGENT_LIVE_ENGINE points at the binary.
 */
private fun liveLocalCheck() {
    val bin = System.getenv("PHONEAGENT_LIVE_ENGINE") ?: return println("SKIP live engine check (set PHONEAGENT_LIVE_ENGINE)")
    val model = System.getenv("PHONEAGENT_LIVE_MODEL") ?: return println("SKIP live engine check (set PHONEAGENT_LIVE_MODEL)")
    val work = java.nio.file.Files.createTempDirectory("engine").toFile()
    val server = LocalServer(java.io.File(bin), work, listOfNotNull(System.getenv("PHONEAGENT_LIVE_LAUNCHER")))
    try {
        val ep = server.ensure(LocalServer.Config(model, 2048, 4), timeoutMs = 300_000)
        check("live: engine started on loopback", ep.baseUrl.startsWith("http://127.0.0.1:"))
        val noKey = (java.net.URL("${ep.baseUrl}/v1/models").openConnection() as java.net.HttpURLConnection).responseCode
        check("live: request without key refused", noKey == 401)
        val client = LocalClient({ ep }, maxOutputTokens = 24)
        val body = JSONObject().put("system", JSONArray().put(JSONObject().put("type", "text").put("text", Tools.SYSTEM_PROMPT)))
            .put("tools", Tools.definitions())
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", JSONArray()
                .put(JSONObject().put("type", "text").put("text", "Task from the user: open Chrome\n\nCurrent screen:\n[1] Button \"Chrome\"")))))
        val t0 = System.currentTimeMillis()
        val r = client.createMessage(body)
        println("     live reply in ${System.currentTimeMillis() - t0} ms, stop=${r.optString("stop_reason")}, usage=${r.optJSONObject("usage")}")
        check("live: Claude-shaped reply", r.has("content") && r.optString("stop_reason").isNotEmpty())
        check("live: usage counted", r.optJSONObject("usage")?.let { it.optLong("input_tokens") + it.optLong("cache_read_input_tokens") } ?: 0 > 500)
        val r2 = client.createMessage(body)
        check("live: prompt cache reused", (r2.optJSONObject("usage")?.optLong("cache_read_input_tokens") ?: 0) > 500)
    } catch (e: Exception) {
        check("live: engine run (" + e.message + ")\n" + server.lastLog(), false)
    } finally {
        server.stop()
        check("live: engine stopped", !server.isRunning)
        work.deleteRecursively()
    }
}
