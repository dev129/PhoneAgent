package com.dev129.phoneagent

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * L3: the agent loop. One API call per step:
 *   observe (through SafetyGate) -> Claude picks one tool -> SafetyGate checks it -> act -> observe ...
 * History is append-only: the model's content blocks (thinking included) are sent back unchanged.
 */
class AgentLoop(
    private val ctx: Context,
    private val settings: Settings,
    private val log: AgentLog,
    private val gate: UserGate,
    private val notifier: Notifier,
    private val engine: LocalEngine,
) {
    private class Stopped(msg: String) : Exception(msg)

    private class Observation(val text: String, val imageB64: String?)

    private val executor = Executors.newSingleThreadExecutor()
    private val claude = ClaudeClient { settings.apiKey }
    private val gemini = GeminiClient({ settings.apiKey }, { settings.model }, { settings.effort })
    private val local = LocalClient({ engine.endpoint { stopReason != null } })
    /** Picked when a task starts, from the provider chosen in Settings. */
    @Volatile private var client: LlmClient = claude

    @Volatile
    var running = false
        private set

    @Volatile
    private var stopReason: String? = null

    // per-task state (only touched on the agent thread)
    private var task = ""
    private var lastScreen: Screen? = null
    private var softOverride: Pair<String, String>? = null // (package, category) you marked safe
    private var pendingNote = ""
    private var lastSignature = ""
    private var repeatCount = 0
    private var inTokens = 0L
    private var outTokens = 0L
    private var cacheReadTokens = 0L
    private var cacheWriteTokens = 0L

    /**
     * @param fromCurrentScreen true when started from the assistant box (long-press home):
     * the agent works on the app you were in instead of going to the home screen first.
     */
    fun start(taskText: String, fromCurrentScreen: Boolean = false): Boolean {
        if (running) return false
        running = true
        stopReason = null
        log.add(AgentLog.Kind.USER, taskText)
        executor.execute { runTask(taskText, fromCurrentScreen) }
        return true
    }

    fun stop(reason: String) {
        if (!running) return
        stopReason = reason
        gate.press(UserGate.Answer.STOP)
        client.cancel()
    }

    private fun checkStop() {
        stopReason?.let { throw Stopped(it) }
    }

    // ------------------------------------------------------------------ main loop

    private fun runTask(taskText: String, fromCurrentScreen: Boolean) {
        task = taskText
        lastScreen = null
        softOverride = null
        pendingNote = ""
        lastSignature = ""
        repeatCount = 0
        inTokens = 0; outTokens = 0; cacheReadTokens = 0; cacheWriteTokens = 0
        try {
            client = when {
                settings.isLocal -> local
                settings.isGemini -> gemini
                else -> claude
            }
            if (!settings.hasApiKey) throw Stopped(
                if (settings.isLocal) "Download the on-device model first: Settings > On this phone."
                else "Add your ${settings.providerName} API key in Settings first.")
            if (AgentAccessibilityService.instance == null) {
                throw Stopped("Turn on PhoneAgent in Settings > Accessibility first.")
            }
            notifier.working(task, "Starting")
            if (fromCurrentScreen) {
                // The assistant box closes itself; observe() waits until the app you were in is back.
                Thread.sleep(400)
            } else {
                // Leave our own app so the agent sees the phone, not this chat.
                AgentAccessibilityService.instance?.home()
                Thread.sleep(600)
            }

            val messages = JSONArray()
            val now = SimpleDateFormat("EEE d MMM yyyy, HH:mm", Locale.US).format(Date())
            val first = observe()
            messages.put(userMessage(JSONArray()
                .put(textBlock("Task from the user: $task\n" +
                    (if (fromCurrentScreen) "(Asked from the assistant shortcut while this screen was open; \"this\" or \"here\" means this screen.)\n" else "") +
                    "Phone time: $now\n\nCurrent screen:\n${first.text}"))
                .also { arr -> first.imageB64?.let { arr.put(imageBlock(it)) } }))

            val maxSteps = settings.maxSteps
            for (step in 1..maxSteps) {
                checkStop()
                status(if (settings.isLocal && step == 1) "Loading the on-device model · step 1/$maxSteps"
                       else "Thinking · step $step/$maxSteps")
                val t0 = System.currentTimeMillis()
                val resp = client.createMessage(requestBody(messages))
                checkStop()
                trackUsage(resp)
                if (settings.isLocal) logLocalSpeed(resp, System.currentTimeMillis() - t0)

                val content = sanitizeForReplay(resp.optJSONArray("content") ?: JSONArray())
                messages.put(JSONObject().put("role", "assistant").put("content", content))

                for (i in 0 until content.length()) {
                    val b = content.getJSONObject(i)
                    if (b.optString("type") == "text" && b.optString("text").isNotBlank()) {
                        log.add(AgentLog.Kind.AGENT, b.optString("text").trim())
                    }
                }

                when (resp.optString("stop_reason")) {
                    "refusal" -> {
                        finishTask("The model declined this task, so I stopped.", false)
                        return
                    }
                    "end_turn" -> {
                        if (settings.isLocal && content.let { c -> (0 until c.length()).none { c.getJSONObject(it).optString("type") == "tool_use" } }) {
                            // Small models sometimes just stop talking; don't report that as success.
                            finishTask(lastText(content).ifEmpty { "The on-device model stopped without finishing the task." }, false)
                        } else {
                            finishTask(lastText(content).ifEmpty { "Done." }, true)
                        }
                        return
                    }
                    "max_tokens" -> {
                        finishTask("The model's reply was cut off, so I stopped. Try a shorter task.", false)
                        return
                    }
                }

                val toolUses = (0 until content.length()).map { content.getJSONObject(it) }
                    .filter { it.optString("type") == "tool_use" }
                if (toolUses.isEmpty()) {
                    finishTask(lastText(content).ifEmpty { "Done." }, true)
                    return
                }

                val results = JSONArray()
                var finished = false
                toolUses.forEachIndexed { idx, tu ->
                    val id = tu.getString("id")
                    if (finished || idx > 0) {
                        results.put(toolResult(id, "Skipped: only one phone action per turn. Re-plan from the latest screen.", null, true))
                        return@forEachIndexed
                    }
                    val name = tu.getString("name")
                    val input = tu.optJSONObject("input") ?: JSONObject()
                    if (name == "finish") {
                        finished = true
                        finishTask(input.optString("summary", "Done."), input.optBoolean("success", true))
                        return@forEachIndexed
                    }
                    val r = execute(name, input, step)
                    results.put(toolResult(id, r.text, r.imageB64, r.isError))
                }
                if (finished) return
                messages.put(userMessage(results))
            }
            finishTask("I hit the step limit (${settings.maxSteps}) before finishing. You can raise it in Settings.", false)
        } catch (s: Stopped) {
            log.add(AgentLog.Kind.SYSTEM, s.message ?: "Stopped")
            notifier.done(s.message ?: "Stopped")
        } catch (e: ApiException) {
            val badKey = !settings.isLocal && e.status == 401 || e.status == 403 ||
                (e.status == 400 && (e.message ?: "").contains("API key", ignoreCase = true))
            val msg = when {
                badKey -> "The ${settings.providerName} API key was rejected (${e.status}). Check it in Settings."
                settings.isLocal && e.status == 0 -> "On-device model: ${e.message ?: "engine error"}"
                settings.isLocal -> "On-device model error ${e.status}: ${e.message}"
                e.status == 0 -> e.message ?: "API error"
                else -> "${settings.providerName} API error ${e.status} (${e.type}): ${e.message}"
            }
            log.add(AgentLog.Kind.ERROR, msg)
            notifier.done(msg)
        } catch (e: Exception) {
            val msg = if (stopReason != null) stopReason!! else "Error: ${e.javaClass.simpleName}: ${e.message}"
            log.add(if (stopReason != null) AgentLog.Kind.SYSTEM else AgentLog.Kind.ERROR, msg)
            notifier.done(msg)
        } finally {
            logUsage()
            if (settings.isLocal) engine.scheduleIdleStop()
            running = false
            log.status("Idle")
        }
    }

    private fun requestBody(messages: JSONArray): JSONObject = JSONObject()
        .put("model", settings.model)
        .put("max_tokens", 16000)
        // Static system prompt with its own cache breakpoint, plus automatic caching for the growing history.
        .put("system", JSONArray().put(textBlock(Tools.SYSTEM_PROMPT)
            .put("cache_control", JSONObject().put("type", "ephemeral"))))
        .put("cache_control", JSONObject().put("type", "ephemeral"))
        .put("tools", Tools.definitions())
        .put("tool_choice", JSONObject().put("type", "auto").put("disable_parallel_tool_use", true))
        .put("output_config", JSONObject().put("effort", settings.effort))
        .put("fallbacks", "default")
        .put("messages", messages)

    // ------------------------------------------------------------------ observing

    /**
     * Reads the screen and runs it through SafetyGate. If the screen is sensitive, nothing about it
     * is returned: the loop waits for you (hand-off) and reads again after you tap Continue.
     */
    private fun observe(): Observation {
        while (true) {
            checkStop()
            val svc = AgentAccessibilityService.instance ?: throw Stopped("Accessibility service is off.")
            svc.waitForIdle()
            var screen = svc.snapshot()
            // If this app is in front (you were answering here), wait for you to leave it, then step back.
            var waited = 0
            while (screen != null && screen.pkg == ctx.packageName && waited < 40) {
                if (waited == 0) status("Waiting for you to leave PhoneAgent")
                Thread.sleep(500); waited++
                checkStop()
                screen = svc.snapshot()
            }
            if (screen != null && screen.pkg == ctx.packageName) {
                svc.back(); svc.waitForIdle(); screen = svc.snapshot()
            }
            if (screen == null) {
                lastScreen = null
                return Observation(takeNote() + "(Could not read the screen. Try wait, then read_screen.)", null)
            }
            if (softOverride != null && softOverride!!.first != screen.pkg) softOverride = null

            var verdict = SafetyGate.classify(screen)
            if (verdict.level == SafetyGate.Level.SOFT && softOverride?.second == verdict.category) {
                verdict = SafetyGate.Verdict(SafetyGate.Level.SAFE, "", "")
            }

            var image: String? = null
            if (!verdict.sensitive && settings.sendScreenshots && !settings.isLocal && !svc.systemWindowsShowCodes()) {
                when (val shot = svc.screenshot()) {
                    is AgentAccessibilityService.Shot.Ok -> image = shot.base64Jpeg
                    is AgentAccessibilityService.Shot.Secure -> {
                        screen.secureWindow = true
                        verdict = SafetyGate.classify(screen)
                    }
                    is AgentAccessibilityService.Shot.Failed -> Unit
                }
            }

            if (!verdict.sensitive) {
                lastScreen = screen
                status("Working · ${screen.appLabel}")
                val blockNote = Blockers.find(screen.pkg, settings.extraBlockerSet)?.let { Blockers.onScreenNote(it) } ?: ""
                return Observation(takeNote() + blockNote + screen.toPromptText(), image)
            }

            // Sensitive: hand off. Nothing from this screen goes to the model.
            lastScreen = null
            status("Your turn · ${verdict.reason}")
            when (gate.handoff(verdict.reason, verdict.level == SafetyGate.Level.SOFT)) {
                UserGate.Answer.CONTINUE -> {
                    pendingNote = "(The user handled a sensitive step themselves: ${verdict.category}. Continue from the new screen.)\n"
                }
                UserGate.Answer.SAFE_OVERRIDE -> {
                    softOverride = screen.pkg to verdict.category
                    log.add(AgentLog.Kind.SYSTEM, "You marked this ${verdict.category} screen as safe. Secret fields stay hidden.")
                }
                UserGate.Answer.STOP -> throw Stopped(stopReason ?: "Stopped by you")
                else -> throw Stopped("No answer for 30 minutes, so I stopped.")
            }
            notifier.working(task, "Continuing")
        }
    }

    private fun takeNote(): String = pendingNote.also { pendingNote = "" }

    // ------------------------------------------------------------------ acting

    private class Result(val text: String, val imageB64: String? = null, val isError: Boolean = false)

    private fun execute(name: String, input: JSONObject, step: Int): Result {
        val svc = AgentAccessibilityService.instance ?: throw Stopped("Accessibility service is off.")
        val screen = lastScreen

        // Repetition guard: same action on an unchanged screen.
        val sig = name + input.toString() + (screen?.toPromptText()?.hashCode() ?: 0)
        repeatCount = if (sig == lastSignature) repeatCount + 1 else 0
        lastSignature = sig
        val repeatNote = if (repeatCount >= 2) "\nNote: you repeated the same action on an unchanged screen ${repeatCount + 1} times. Try something different, ask_user, or finish." else ""

        fun after(prefix: String, settleMs: Long = 0): Result {
            if (settleMs > 0) Thread.sleep(settleMs)
            val o = observe()
            return Result(prefix + repeatNote + "\n" + o.text, o.imageB64)
        }

        fun element(key: String = "element_id"): UiElement? {
            val id = input.optInt(key, 0)
            return screen?.element(id)
        }

        fun badId(): Result = Result(
            "Unknown element_id ${input.optInt("element_id")}. Use an id from the latest screen.\n" +
                (screen?.toPromptText() ?: ""), isError = true
        )

        fun approve(what: String): Boolean {
            val answer = gate.confirm("$what\nTask: $task")
            notifier.working(task, "Continuing")
            return when (answer) {
                UserGate.Answer.ALLOW -> true
                UserGate.Answer.STOP -> throw Stopped(stopReason ?: "Stopped by you")
                else -> false
            }
        }

        val denied = "The user did not approve this action. Do not retry it. Use ask_user or finish."

        when (name) {
            "open_app" -> {
                val q = input.optString("app_name")
                val app = svc.findApp(q) ?: return Result("No installed app matches '$q'. Check the name or ask_user.", isError = true)
                Blockers.find(app.pkg, settings.extraBlockerSet)?.let {
                    return Result(Blockers.openAppRefusal(it), isError = true)
                }
                if (SafetyGate.isHardPackage(app.pkg)) {
                    return Result("Refused: ${app.label} is a banking/payment/password app, which the user operates themselves. Use handoff_to_user if the task needs it.", isError = true)
                }
                act("Open ${app.label}")
                if (!svc.launch(app.pkg)) return Result("Could not launch ${app.label}.", isError = true)
                return after("Opened ${app.label}.", 1200)
            }
            "tap", "long_press" -> {
                val el = element() ?: return badId()
                SafetyGate.confirmationFor(el.label)?.let {
                    if (!approve("Tap \"${el.label}\" in ${screen?.appLabel}?")) return Result(denied, isError = true)
                }
                act((if (name == "tap") "Tap " else "Long-press ") + "[${el.id}] ${el.label}")
                val ok = if (name == "tap") svc.click(el) else svc.longPress(el)
                return after(if (ok) "Done: $name [${el.id}]." else "The $name on [${el.id}] may have failed.", 300)
            }
            "tap_xy" -> {
                val x = input.optInt("x"); val y = input.optInt("y")
                val labels = screen?.elementsAt(x, y)?.map { it.label }.orEmpty()
                val hit = labels.firstNotNullOfOrNull { SafetyGate.confirmationFor(it) }
                if (hit != null) {
                    if (!approve("Tap \"${labels.first()}\" at ($x,$y) in ${screen?.appLabel}?")) return Result(denied, isError = true)
                }
                act("Tap at ($x,$y)")
                val ok = svc.tapXY(x, y)
                return after(if (ok) "Tapped ($x,$y)." else "Tap at ($x,$y) failed.", 300)
            }
            "type_text" -> {
                val el = element() ?: return badId()
                SafetyGate.checkType(el)?.let { return Result(it, isError = true) }
                val text = input.optString("text")
                val enter = input.optBoolean("press_enter", false)
                if (enter && MESSAGE_FIELD.containsMatchIn(el.label)) {
                    if (!approve("Send \"${text.take(200)}\" in ${screen?.appLabel}?")) return Result(denied, isError = true)
                }
                act("Type into [${el.id}]: ${SafetyGate.maskSecrets(text).take(80)}")
                if (!svc.setText(el, text)) return after("Could not set text in [${el.id}]. Try tapping it first.", 200)
                var note = "Typed into [${el.id}]."
                if (enter) {
                    Thread.sleep(250)
                    note += if (svc.imeEnter(el)) " Pressed Enter." else " Enter is not available here: tap the search/submit button instead."
                }
                return after(note, 500)
            }
            "scroll" -> {
                val dir = input.optString("direction", "down")
                val el = element()
                act("Scroll $dir")
                svc.scroll(el, dir, screen?.width ?: 1080, screen?.height ?: 2400)
                return after("Scrolled $dir.", 300)
            }
            "press_key" -> {
                val key = input.optString("key")
                act("Press $key")
                when (key) {
                    "back" -> svc.back()
                    "home" -> svc.home()
                    "recents" -> svc.recents()
                    else -> return Result("Unknown key '$key'.", isError = true)
                }
                return after("Pressed $key.", 400)
            }
            "wait" -> {
                val s = input.optInt("seconds", 2).coerceIn(1, 5)
                Thread.sleep(s * 1000L)
                return after("Waited ${s}s.")
            }
            "read_screen" -> return after("Current screen:")
            "ask_user" -> {
                val q = input.optString("question")
                status("Waiting for your reply")
                val answer = gate.ask(q) ?: throw Stopped(stopReason ?: "No reply, so I stopped.")
                notifier.working(task, "Continuing")
                return after("The user replied: $answer\nCurrent screen:")
            }
            "handoff_to_user" -> {
                val reason = input.optString("reason", "a step only you can do")
                when (gate.handoff(reason, false)) {
                    UserGate.Answer.CONTINUE -> Unit
                    UserGate.Answer.STOP -> throw Stopped(stopReason ?: "Stopped by you")
                    else -> throw Stopped("No answer for 30 minutes, so I stopped.")
                }
                notifier.working(task, "Continuing")
                return after("The user finished: $reason. Current screen:")
            }
            else -> return Result("Unknown tool $name.", isError = true)
        }
    }

    private fun act(what: String) {
        log.add(AgentLog.Kind.ACTION, what)
    }

    private fun status(s: String) {
        log.status(s)
        notifier.working(task, s)
    }

    private fun finishTask(summary: String, success: Boolean) {
        log.add(AgentLog.Kind.AGENT, (if (success) "✅ " else "⚠️ ") + summary)
        notifier.done(summary)
    }

    // ------------------------------------------------------------------ message helpers

    private fun textBlock(t: String) = JSONObject().put("type", "text").put("text", t)

    private fun imageBlock(b64: String) = JSONObject().put("type", "image").put(
        "source", JSONObject().put("type", "base64").put("media_type", "image/jpeg").put("data", b64)
    )

    private fun userMessage(content: JSONArray) = JSONObject().put("role", "user").put("content", content)

    private fun toolResult(id: String, text: String, imageB64: String?, isError: Boolean): JSONObject {
        val c = JSONArray().put(textBlock(text))
        imageB64?.let { c.put(imageBlock(it)) }
        return JSONObject().put("type", "tool_result").put("tool_use_id", id).put("content", c)
            .also { if (isError) it.put("is_error", true) }
    }

    private fun lastText(content: JSONArray): String {
        for (i in content.length() - 1 downTo 0) {
            val b = content.getJSONObject(i)
            if (b.optString("type") == "text") return b.optString("text").trim()
        }
        return ""
    }

    /**
     * Echo rule for server-side fallbacks: if the response contains a `fallback` block, drop the
     * thinking / tool_use (and unknown) blocks that come before the last one, keep it in place.
     * Without a fallback block the content is replayed exactly as received.
     */
    private fun sanitizeForReplay(content: JSONArray): JSONArray {
        var lastFallback = -1
        for (i in 0 until content.length()) {
            if (content.getJSONObject(i).optString("type") == "fallback") lastFallback = i
        }
        if (lastFallback < 0) return content
        val out = JSONArray()
        for (i in 0 until content.length()) {
            val b = content.getJSONObject(i)
            val t = b.optString("type")
            if (i < lastFallback && t != "text" && t != "fallback") continue
            out.put(b)
        }
        return out
    }

    private fun trackUsage(resp: JSONObject) {
        val u = resp.optJSONObject("usage") ?: return
        inTokens += u.optLong("input_tokens")
        outTokens += u.optLong("output_tokens")
        cacheReadTokens += u.optLong("cache_read_input_tokens")
        cacheWriteTokens += u.optLong("cache_creation_input_tokens")
    }

    private fun logLocalSpeed(resp: JSONObject, ms: Long) {
        val t = resp.optJSONObject("_timings") ?: return
        val pp = t.optDouble("prompt_per_second", Double.NaN)
        val tg = t.optDouble("predicted_per_second", Double.NaN)
        log.add(AgentLog.Kind.SYSTEM, String.format(Locale.US,
            "On-device step took %.0f s (reading %.0f tokens/s, writing %.1f tokens/s).", ms / 1000.0, pp, tg))
    }

    private fun logUsage() {
        if (inTokens + outTokens + cacheReadTokens + cacheWriteTokens == 0L) return
        var line = "Tokens: $inTokens in, $cacheReadTokens cached, $cacheWriteTokens cache-write, $outTokens out."
        if (settings.isClaude && settings.model == Settings.DEFAULT_MODEL) {
            // Claude Opus 5.5 list prices per million tokens: $4 in, $20 out, $0.20 cache read, 1.25x input for 5-min cache writes.
            val usd = (inTokens * 4.0 + outTokens * 20.0 + cacheReadTokens * 0.20 + cacheWriteTokens * 5.0) / 1_000_000
            line += " About $" + String.format(Locale.US, "%.3f", usd) + "."
        }
        log.add(AgentLog.Kind.SYSTEM, line)
    }

    private companion object {
        val MESSAGE_FIELD = Regex("(message|reply|comment|post|tweet|chat|caption|सन्देश|संदेश)", RegexOption.IGNORE_CASE)
    }
}
