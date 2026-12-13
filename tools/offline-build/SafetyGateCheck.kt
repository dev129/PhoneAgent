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
    giveUpChecks()
    downloadChecks()
    blockerChecks()
    localChecks()
    liveLocalCheck()
    println(if (failures == 0) "ALL PASS" else "$failures FAILED")
    if (failures > 0) System.exit(1)
}

/** 0.5.1: model download fixes that don't need a phone. */
private fun downloadChecks() {
    check("space: fresh 1.1 GB needs 1.4 GB", ModelDownloader.spaceNeeded(1_100_000_000L, 0L) == 1_400_000_000L)
    check("space: resume counts what's already there", ModelDownloader.spaceNeeded(1_100_000_000L, 1_000_000_000L) == 400_000_000L)
    check("space: never negative", ModelDownloader.spaceNeeded(100L, 500L) == 300_000_000L)
    val entry = CrashLog.format("2026-12-12 21:30:00 +0530", "PhoneAgent 0.5.1 · samsung SM-G781B", "Crash", CrashLog.stack(IllegalStateException("boom")))
    check("crash log has title and stack", entry.contains("Crash\n") && entry.contains("IllegalStateException: boom") && entry.contains("at "))
    check("crash log ends with a blank line", entry.endsWith("\n\n"))
    check("UI updates at most ~4 a second", ModelSetup.MIN_UI_GAP_MS >= 200)
    check("exit record: native crash is logged", CrashLog.exitKind(android.app.ApplicationExitInfo.REASON_CRASH_NATIVE) != null)
    check("exit record: not responding is logged", CrashLog.exitKind(android.app.ApplicationExitInfo.REASON_ANR) != null)
    check("exit record: normal exit is not", CrashLog.exitKind(android.app.ApplicationExitInfo.REASON_EXIT_SELF) == null &&
        CrashLog.exitKind(android.app.ApplicationExitInfo.REASON_USER_REQUESTED) == null)
    check("chat: Hi gets a chat answer", SmallTalk.reply("Hi") != null && SmallTalk.reply("hello bhai!") != null && SmallTalk.reply("thanks") != null)
    check("chat: a task is not small talk", SmallTalk.reply("Hi, open YouTube") == null && SmallTalk.reply("open chrome") == null && SmallTalk.reply("ok google maps kholo") == null)
    check("tools: reply tool exists", (0 until Tools.definitions().length()).any { Tools.definitions().getJSONObject(it).getString("name") == "reply" })
    check("engine args: no deprecated flag", !LocalServer.args(LocalServer.Config("m", 512, 2), 1, java.io.File("k")).contains("--no-webui"))
    check("health: nothing listening is not 'blocked'", LocalServer.check("http://127.0.0.1:1").let { it.code == -1 && !it.blocked })
}

/** "Couldn't do it" rules: the agent stops cleanly instead of looping, and says why and where. */
private fun giveUpChecks() {
    val g = GiveUp()
    check("giveup: one failure is fine", g.onAction("Tapped \"Search\"", "s1", true) == null)
    check("giveup: two failures are fine", g.onAction("Tapped \"Go\"", "s2", true) == null)
    check("giveup: 3 failures in a row stop", g.onAction("Tapped \"OK\"", "s3", true) != null)
    g.reset()
    g.onAction("a", "x1", true); g.onAction("b", "x2", true)
    check("giveup: a success resets the count", g.onAction("c", "x3", false) == null && g.onAction("d", "x4", true) == null)
    g.reset()
    check("giveup: same action twice is fine", g.onAction("Tapped \"Next\"", "same", false) == null && g.onAction("Tapped \"Next\"", "same", false) == null)
    val rep = g.onAction("Tapped \"Next\"", "same", false)
    check("giveup: same action 3 times stops", rep != null && rep.contains("Next"))
    g.reset()
    check("giveup: one turn without action is fine", g.onNoAction() == null)
    check("giveup: two turns without action stop", g.onNoAction() != null)
    g.reset()
    g.onNoAction(); g.onAction("x", "y", false)
    check("giveup: an action resets idle turns", g.onNoAction() == null)
    g.reset()
    (1..6).forEach { g.onAction("step $it", "z$it", false) }
    check("giveup: keeps the last 4 steps", g.recent == listOf("step 3", "step 4", "step 5", "step 6"))
    val r = GiveUp.report("open IRCTC and book Jaipur to Delhi", "my last 3 actions all failed", "Chrome – \"IRCTC\"",
        listOf("Opened Chrome", "Tapped \"Book\" (failed)"), "Couldn't find the date picker")
    check("giveup: report names the task", r.startsWith("Couldn't finish: open IRCTC and book Jaipur to Delhi"))
    check("giveup: report says why", r.contains("Why: my last 3 actions all failed."))
    check("giveup: report says where", r.contains("Stopped at: Chrome"))
    check("giveup: report lists last steps", r.contains("Last steps: Opened Chrome → Tapped \"Book\" (failed)."))
    check("giveup: report has model note", r.contains("Model's note: Couldn't find the date picker"))
    check("giveup: report hands over", r.trimEnd().endsWith("You can take it from here."))
    val bare = GiveUp.report("x", "it used all 25 steps", null, emptyList(), null)
    check("giveup: short report leaves out empty parts", !bare.contains("Stopped at") && !bare.contains("Last steps") && !bare.contains("Model's note"))
    val typed = GiveUp.describe("type_text", org.json.JSONObject().put("text", "a".repeat(60)).put("element_id", 3), "Search")
    check("giveup: typed text shortened", !typed.contains("a".repeat(30)) && typed.contains("Search"))
    check("giveup: open_app described", GiveUp.describe("open_app", org.json.JSONObject().put("app_name", "YouTube"), null).contains("YouTube"))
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
    check("local: only the newest screen in full", !toolMsgs[2].optString("content").contains("line two"))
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
        // Warm-up + saved prompt cache survives an engine restart.
        check("live: prefill", client.prefill(Tools.SYSTEM_PROMPT, Tools.definitions()))
        check("live: prompt cache saved", LocalServer.slotAction(ep, "save", "prefix-test.bin") && java.io.File(server.slotDir, "prefix-test.bin").length() > 0)
        server.stop()
        val ep2 = server.ensure(LocalServer.Config(model, 2048, 4), timeoutMs = 300_000)
        check("live: fresh start seen once", server.takeFreshStart() && !server.takeFreshStart())
        check("live: prompt cache restored", LocalServer.slotAction(ep2, "restore", "prefix-test.bin"))
        val r3 = LocalClient({ ep2 }, maxOutputTokens = 24).createMessage(body)
        val cached3 = r3.optJSONObject("usage")?.optLong("cache_read_input_tokens") ?: 0
        println("     after restart: ${cached3} tokens from the saved cache")
        check("live: restored cache used after restart", cached3 > 500)
    } catch (e: Exception) {
        check("live: engine run (" + e.message + ")\n" + server.lastLog(), false)
    } finally {
        server.stop()
        check("live: engine stopped", !server.isRunning)
        work.deleteRecursively()
    }
}
