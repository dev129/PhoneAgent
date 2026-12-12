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
