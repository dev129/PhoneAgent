package com.dev129.phoneagent

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings as SysSettings
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.TextUtils
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/**
 * The app's two screens, built in code (no layout XML, no AndroidX):
 *  - chat: what you asked, what the agent did (a collapsible step list), and a clear result card
 *  - settings: the AI model, limits and accessibility
 * Colors follow light/dark mode and the content sits in a centered column on wide screens.
 */
class MainActivity : Activity(), AgentLog.Listener, ModelSetup.Listener {

    private val app get() = PhoneAgentApp.instance
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var ui: Ui
    private lateinit var frame: FrameLayout
    private var onSettings = false

    // chat screen
    private lateinit var statusDot: View
    private lateinit var statusText: TextView
    private lateinit var setupCard: LinearLayout
    private lateinit var gateCard: LinearLayout
    private lateinit var crashCard: LinearLayout
    private lateinit var gateText: TextView
    private lateinit var gateButtons: LinearLayout
    private lateinit var emptyState: View
    private lateinit var messages: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var input: EditText
    private lateinit var sendButton: ImageView
    private var steps: StepsGroup? = null
    private var lastGate: UserGate.WaitKind? = null
    private var lastGatePrompt: String? = null
    private var lastSetupKey = ""

    // settings screen (built when opened)
    private var refreshModelCard: (() -> Unit)? = null
    private var settingsSave: (() -> Unit)? = null

    private val poll = object : Runnable {
        override fun run() {
            refreshLive()
            handler.postDelayed(this, 500)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = Ui(this)
        frame = FrameLayout(this)
        frame.addView(MaxWidthFrame.wrap(this, ui, buildChat()))
        setContentView(frame)
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        app.log.all().forEach { addEntry(it, scrollDown = false) }
        scrollToEnd()
        if (savedInstanceState?.getBoolean("settings") == true) openSettings()
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        out.putBoolean("settings", onSettings)
    }

    override fun onResume() {
        super.onResume()
        app.log.addListener(this)
        app.modelSetup.addListener(this)
        onStatus(app.log.status)
        onModelState()
        crashCard.visibility = if (app.crashLog.hasNew()) View.VISIBLE else View.GONE
        handler.post(poll)
    }

    private fun shareCrashLog() {
        app.crashLog.markSeen()
        crashCard.visibility = View.GONE
        if (app.crashLog.text().isBlank()) { toast("No crashes logged."); return }
        try { startActivity(app.crashLog.shareIntent()) } catch (e: Exception) { toast("Couldn't open the share menu.") }
    }

    override fun onPause() {
        app.log.removeListener(this)
        app.modelSetup.removeListener(this)
        handler.removeCallbacks(poll)
        settingsSave?.invoke()
        super.onPause()
    }

    @Deprecated("Framework callback")
    override fun onBackPressed() {
        if (onSettings) closeSettings() else @Suppress("DEPRECATION") super.onBackPressed()
    }

    // ================================================================== chat screen

    private fun buildChat(): View {
        val root = ui.column()

        // Top bar: name, live status, settings
        val top = ui.row().apply { setPadding(ui.dp(20), ui.dp(14), ui.dp(8), ui.dp(10)) }
        val titles = ui.column()
        titles.addView(ui.title("PhoneAgent"))
        val st = ui.row()
        statusDot = ui.dot(ui.textMuted)
        st.addView(statusDot)
        statusText = ui.muted("Idle").apply {
            maxLines = 1; ellipsize = TextUtils.TruncateAt.END
            setPadding(ui.dp(8), 0, 0, 0)
        }
        st.addView(statusText, ui.lp(0, WRAP_CONTENT, weight = 1f))
        st.setPadding(0, ui.dp(2), 0, 0)
        titles.addView(st)
        top.addView(titles, ui.lp(0, WRAP_CONTENT, weight = 1f))
        top.addView(ui.iconButton(R.drawable.ic_settings, "Settings", ui.textMuted) { openSettings() })
        root.addView(top)

        // Setup card, then the "your turn" card
        crashCard = ui.card(ui.surface, stroke = ui.error)
        crashCard.addView(ui.text("PhoneAgent closed or froze last time", 15f, ui.error, bold = true))
        crashCard.addView(ui.muted("Sorry about that. The log has only error details and your phone model, nothing you typed. Share it with me so I can fix it."), ui.lp(top = 4))
        val crashActions = ui.row()
        crashActions.addView(ui.button("Share log", Ui.Style.FILLED) { shareCrashLog() })
        crashActions.addView(ui.button("Dismiss", Ui.Style.TEXT) { app.crashLog.markSeen(); crashCard.visibility = View.GONE },
            ui.lp(WRAP_CONTENT, WRAP_CONTENT, start = 8))
        crashCard.addView(crashActions, ui.lp(top = 10))
        crashCard.visibility = View.GONE
        root.addView(crashCard, ui.lp(top = 4, bottom = 8, start = 16, end = 16))
        setupCard = ui.card(ui.surface, stroke = ui.outline)
        root.addView(setupCard, ui.lp(top = 4, bottom = 8, start = 16, end = 16))
        gateCard = ui.card(ui.warnContainer)
        gateText = ui.text("", 15f, ui.text)
        gateCard.addView(ui.text("Your turn", 13f, ui.warn, bold = true), ui.lp(bottom = 4))
        gateCard.addView(gateText)
        gateButtons = ui.row(Gravity.END or Gravity.CENTER_VERTICAL)
        gateCard.addView(gateButtons, ui.lp(top = 12))
        gateCard.visibility = View.GONE
        root.addView(gateCard, ui.lp(top = 4, bottom = 8, start = 16, end = 16))

        // Messages, with a friendly empty state
        val body = FrameLayout(this)
        messages = ui.column(16, 8)
        scroll = ScrollView(this).apply {
            isFillViewport = true
            addView(messages, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        body.addView(scroll, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        emptyState = buildEmptyState()
        body.addView(ScrollView(this).apply { addView(emptyState) },
            FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.CENTER_VERTICAL))
        root.addView(body, ui.lp(h = 0, weight = 1f))

        // Input bar
        val bar = ui.row().apply { setPadding(ui.dp(12), ui.dp(8), ui.dp(12), ui.dp(12)) }
        input = EditText(this).apply {
            hint = HINT_TASK
            textSize = 16f
            setTextColor(ui.text); setHintTextColor(ui.textMuted)
            background = ui.rounded(ui.surfaceHigh, 24)
            setPadding(ui.dp(18), ui.dp(12), ui.dp(18), ui.dp(12))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            maxLines = 5
            imeOptions = EditorInfo.IME_ACTION_SEND
        }
        // Tapping the task box gets the model ready in the background, so the first step is quicker.
        input.setOnFocusChangeListener { _, has -> if (has) try { app.localEngine.warmUp() } catch (_: Throwable) {} }
        input.setOnClickListener { try { app.localEngine.warmUp() } catch (_: Throwable) {} }
        bar.addView(input, ui.lp(0, WRAP_CONTENT, weight = 1f, end = 8))
        sendButton = ui.iconButton(R.drawable.ic_send, "Send", ui.onPrimary, ui.primary, 48) { onSendOrStop() }
        bar.addView(sendButton)
        root.addView(bar)
        return root
    }

    private fun buildEmptyState(): LinearLayout {
        val c = ui.column(24, 24).apply { gravity = Gravity.CENTER_HORIZONTAL }
        c.addView(ui.text("Kya karna hai?", 24f, ui.text, bold = true).apply { gravity = Gravity.CENTER })
        c.addView(ui.muted("Type a task. I'll open the app, read the screen, tap and type. Logins and payments stay with you.", 14f)
            .apply { gravity = Gravity.CENTER }, ui.lp(top = 6, bottom = 18))
        EXAMPLES.forEach { ex ->
            c.addView(ui.chip(ex) { input.setText(ex); input.setSelection(ex.length); input.requestFocus() },
                ui.lp(WRAP_CONTENT, WRAP_CONTENT, bottom = 8))
        }
        return c
    }

    private fun refreshSetupCard() {
        val ms = app.modelSetup
        val modelOk = ms.ready
        val a11yOk = AgentAccessibilityService.instance != null
        val key = "$modelOk|$a11yOk|${ms.downloading}|${ms.failed}|${ms.line}|${ms.fraction}"
        if (key == lastSetupKey) return
        lastSetupKey = key
        setupCard.removeAllViews()
        if (modelOk && a11yOk) { setupCard.visibility = View.GONE; return }
        setupCard.visibility = View.VISIBLE
        setupCard.addView(ui.text("Set up in 2 steps", 17f, ui.text, bold = true), ui.lp(bottom = 12))
        setupCard.addView(setupStep(1, "Download the AI model", "About 1.1 GB, once. Works offline after that.", modelOk) { col ->
            if (ms.downloading) {
                val p = ui.progress()
                if (ms.fraction >= 0) p.progress = (ms.fraction * 1000).toInt() else p.isIndeterminate = true
                col.addView(p, ui.lp(top = 10))
                val r = ui.row()
                r.addView(ui.muted(ms.line), ui.lp(0, WRAP_CONTENT, weight = 1f))
                r.addView(ui.button("Cancel", Ui.Style.TEXT) { ms.cancel() })
                col.addView(r, ui.lp(top = 4))
            } else {
                if (ms.failed || ms.line.startsWith("Download cancelled")) col.addView(ui.text(ms.line, 13f, if (ms.failed) ui.error else ui.textMuted), ui.lp(top = 6))
                col.addView(ui.button("Download", Ui.Style.FILLED) { startDownload() }, ui.lp(WRAP_CONTENT, WRAP_CONTENT, top = 10))
            }
        })
        setupCard.addView(setupStep(2, "Turn on PhoneAgent in Accessibility", "Lets it read the screen and tap for you.", a11yOk) { col ->
            col.addView(ui.button("Open settings", if (modelOk) Ui.Style.FILLED else Ui.Style.TONAL) { openA11ySettings() },
                ui.lp(WRAP_CONTENT, WRAP_CONTENT, top = 10))
        }, ui.lp(top = 14))
    }

    private fun setupStep(n: Int, title: String, sub: String, done: Boolean, extra: (LinearLayout) -> Unit): View {
        val r = ui.row(Gravity.TOP)
        val badge = ui.text(if (done) "✓" else n.toString(), 14f, if (done) ui.onPrimary else ui.onPrimaryContainer, bold = true).apply {
            gravity = Gravity.CENTER
            background = ui.rounded(if (done) ui.success else ui.primaryContainer, 14)
        }
        r.addView(badge, LinearLayout.LayoutParams(ui.dp(28), ui.dp(28)))
        val col = ui.column()
        col.addView(ui.text(title, 15f, if (done) ui.textMuted else ui.text, bold = !done))
        if (!done) { col.addView(ui.muted(sub)); extra(col) }
        r.addView(col, ui.lp(0, WRAP_CONTENT, weight = 1f, start = 12))
        return r
    }

    // ------------------------------------------------------------------ live state

    private fun refreshLive() {
        refreshGate()
        refreshStatusDot()
        refreshSendButton()
        if (onSettings) refreshModelCard?.invoke() else refreshSetupCard()
    }

    private fun refreshStatusDot() {
        val g = app.gate.waiting
        val color = when {
            g != UserGate.WaitKind.NONE -> ui.warn
            app.agent.running -> ui.primary
            AgentAccessibilityService.instance == null || !app.modelSetup.ready -> ui.error
            else -> ui.success
        }
        statusDot.background = ui.rounded(color, 4)
        if (!app.agent.running && g == UserGate.WaitKind.NONE) {
            statusText.text = when {
                !app.modelSetup.ready -> "AI model not downloaded"
                AgentAccessibilityService.instance == null -> "Accessibility is off"
                else -> "Ready · runs on this phone"
            }
        }
    }

    private fun refreshSendButton() {
        val stopMode = app.agent.running && app.gate.waiting != UserGate.WaitKind.ASK && input.text.isBlank()
        sendButton.setImageResource(if (stopMode) R.drawable.ic_stop else R.drawable.ic_send)
        sendButton.contentDescription = if (stopMode) "Stop" else "Send"
        sendButton.background = ui.ripple(ui.rounded(if (stopMode) ui.error else ui.primary, 24), 24)
        sendButton.setColorFilter(if (stopMode && ui.dark) ui.bg else ui.onPrimary)
        input.hint = when {
            app.gate.waiting == UserGate.WaitKind.ASK -> "Reply to the agent"
            app.agent.running -> "Working… tap ■ to stop"
            else -> HINT_TASK
        }
    }

    private fun refreshGate() {
        val g = app.gate
        if (g.waiting == lastGate && g.waitingPrompt == lastGatePrompt) return
        lastGate = g.waiting; lastGatePrompt = g.waitingPrompt
        gateButtons.removeAllViews()
        gateText.text = g.waitingPrompt
        when (g.waiting) {
            UserGate.WaitKind.NONE -> gateCard.visibility = View.GONE
            UserGate.WaitKind.ASK -> {
                gateCard.visibility = View.VISIBLE
                gateButtons.addView(ui.button("Stop task", Ui.Style.DANGER) { app.agent.stop("Stopped by you") })
            }
            UserGate.WaitKind.HANDOFF -> {
                gateCard.visibility = View.VISIBLE
                if (g.waitingAllowsOverride) gateButtons.addView(ui.button("Screen is safe", Ui.Style.TEXT) { answer(UserGate.Answer.SAFE_OVERRIDE) })
                gateButtons.addView(ui.button("Continue", Ui.Style.FILLED) { answer(UserGate.Answer.CONTINUE) }, ui.lp(WRAP_CONTENT, WRAP_CONTENT, start = 8))
            }
            UserGate.WaitKind.CONFIRM -> {
                gateCard.visibility = View.VISIBLE
                gateButtons.addView(ui.button("Deny", Ui.Style.OUTLINED) { answer(UserGate.Answer.DENY) })
                gateButtons.addView(ui.button("Allow", Ui.Style.FILLED) { answer(UserGate.Answer.ALLOW) }, ui.lp(WRAP_CONTENT, WRAP_CONTENT, start = 8))
            }
        }
    }

    // ------------------------------------------------------------------ actions

    private fun onSendOrStop() {
        val text = input.text.toString().trim()
        if (text.isEmpty()) {
            if (app.agent.running) app.agent.stop("Stopped by you")
            return
        }
        if (app.gate.reply(text)) {
            app.log.add(AgentLog.Kind.USER, text)
            input.setText("")
            moveTaskToBack(true) // hand the screen back to the app the agent was using
            return
        }
        when {
            app.agent.running -> toast("Already working on a task. Tap ■ to stop it first.")
            !app.modelSetup.ready -> toast("Download the AI model first (step 1 above).")
            AgentAccessibilityService.instance == null -> { toast("Turn on PhoneAgent in Accessibility first."); openA11ySettings() }
            else -> {
                input.setText("")
                hideKeyboard()
                app.agent.start(text)
            }
        }
    }

    private fun answer(a: UserGate.Answer) {
        app.gate.press(a)
        gateCard.visibility = View.GONE
        if (a == UserGate.Answer.CONTINUE || a == UserGate.Answer.SAFE_OVERRIDE || a == UserGate.Answer.ALLOW) moveTaskToBack(true)
    }

    private fun startDownload() {
        app.modelSetup.start { f, answer ->
            // The screen may have closed while the file was being found; then just don't start.
            if (isFinishing || isDestroyed) { answer(false); return@start }
            AlertDialog.Builder(this)
                .setTitle("Download the AI model?")
                .setMessage("${f.fileName}\n${LocalModels.gb(f.size)} from huggingface.co/${f.repo}.\n\nIt downloads in the background with a notification, so you can leave the app. It stays on this phone, and you can delete it in Settings any time.")
                .setPositiveButton("Download") { _, _ -> answer(true) }
                .setNegativeButton("Not now") { _, _ -> answer(false) }
                .setOnDismissListener { answer(false) } // only the first answer counts
                .show()
        }
    }

    private fun openA11ySettings() = startActivity(Intent(SysSettings.ACTION_ACCESSIBILITY_SETTINGS))

    private fun hideKeyboard() {
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(input.windowToken, 0)
    }

    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_SHORT).show()

    // ------------------------------------------------------------------ messages

    override fun onEntry(entry: AgentLog.Entry) = addEntry(entry, scrollDown = true)

    override fun onStatus(status: String) {
        if (app.agent.running || app.gate.waiting != UserGate.WaitKind.NONE) statusText.text = status
        refreshStatusDot()
    }

    override fun onModelState() {
        if (onSettings) refreshModelCard?.invoke() else refreshSetupCard()
        refreshStatusDot()
    }

    private fun addEntry(e: AgentLog.Entry, scrollDown: Boolean) {
        emptyState.visibility = View.GONE
        (emptyState.parent as? View)?.visibility = View.GONE
        when (e.kind) {
            AgentLog.Kind.USER -> {
                steps = null
                messages.addView(bubble(e.text, mine = true), ui.lp(WRAP_CONTENT, WRAP_CONTENT, top = 14, start = 48).apply { gravity = Gravity.END })
            }
            AgentLog.Kind.AGENT -> {
                steps = null
                messages.addView(bubble(e.text, mine = false), ui.lp(WRAP_CONTENT, WRAP_CONTENT, top = 8, end = 48))
            }
            AgentLog.Kind.ACTION, AgentLog.Kind.SYSTEM, AgentLog.Kind.ERROR -> stepsGroup().add(e)
            AgentLog.Kind.DONE -> { steps = null; messages.addView(doneCard(e.text), ui.lp(top = 10)) }
            AgentLog.Kind.FAILED -> { steps = null; messages.addView(failedCard(e.text), ui.lp(top = 10)) }
        }
        if (scrollDown) scrollToEnd()
    }

    private fun scrollToEnd() = scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }

    private fun bubble(t: String, mine: Boolean) = ui.text(t, 15f, if (mine) ui.onPrimary else ui.text).apply {
        setPadding(ui.dp(14), ui.dp(10), ui.dp(14), ui.dp(10))
        background = ui.rounded(if (mine) ui.primary else ui.surfaceHigh, 18)
        setTextIsSelectable(true)
    }

    private fun doneCard(t: String): View {
        val c = ui.card(ui.successContainer, radius = 18, pad = 14)
        c.addView(ui.text("✓  Done", 14f, ui.success, bold = true), ui.lp(bottom = 6))
        c.addView(ui.text(t, 15f, ui.text).apply { setTextIsSelectable(true) })
        return c
    }

    /** "Couldn't finish" report: the task, then each "Label: text" line with the label in bold. */
    private fun failedCard(t: String): View {
        val c = ui.card(ui.warnContainer, radius = 18, pad = 14)
        c.addView(ui.text("!  Couldn't finish – your turn", 14f, ui.warn, bold = true))
        val lines = t.lines().filter { it.isNotBlank() }
        lines.firstOrNull()?.let { c.addView(ui.text(it.removePrefix("Couldn't finish: "), 15f, ui.text, bold = true), ui.lp(top = 4, bottom = 4)) }
        lines.drop(1).forEach { line ->
            val split = line.indexOf(": ")
            val shown: CharSequence = if (split in 1..20) SpannableStringBuilder(line).apply {
                setSpan(StyleSpan(Typeface.BOLD), 0, split + 1, 0)
            } else line
            c.addView(ui.text(shown, 14f, ui.text).apply { setTextIsSelectable(true) }, ui.lp(top = 4))
        }
        return c
    }

    private fun stepsGroup(): StepsGroup = steps ?: StepsGroup().also { steps = it; messages.addView(it.view, ui.lp(top = 8)) }

    /** The agent's steps for one task: the latest step while it works, the full list on tap. */
    private inner class StepsGroup {
        val view = ui.card(ui.surface, radius = 16, pad = 12)
        private val headerText = ui.text("", 13f, ui.textMuted, bold = true)
        private val toggleText = ui.text("Show all", 13f, ui.primary, bold = true)
        private val last = ui.text("", 14f, ui.text).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END }
        private val list = ui.column().apply { visibility = View.GONE }
        private var count = 0
        private var expanded = false

        init {
            val header = ui.row()
            header.addView(headerText, ui.lp(0, WRAP_CONTENT, weight = 1f))
            header.addView(toggleText)
            view.addView(header)
            view.addView(last, ui.lp(top = 4))
            view.addView(list, ui.lp(top = 2))
            view.background = ui.ripple(ui.rounded(ui.surface, 16, ui.outline), 16)
            view.isClickable = true
            view.setOnClickListener { expanded = !expanded; apply() }
            headerText.text = "Working"
        }

        fun add(e: AgentLog.Entry) {
            if (e.kind == AgentLog.Kind.ACTION) count++
            headerText.text = when (count) { 0 -> "Working"; 1 -> "1 step"; else -> "$count steps" }
            val color = when (e.kind) { AgentLog.Kind.ERROR -> ui.error; AgentLog.Kind.SYSTEM -> ui.textMuted; else -> ui.text }
            val mark = when (e.kind) { AgentLog.Kind.ACTION -> "→ "; AgentLog.Kind.ERROR -> "✕ "; else -> "· " }
            list.addView(ui.text("${e.time}  $mark${e.text}", 13f, color).apply { setTextIsSelectable(true) }, ui.lp(top = 4))
            last.text = mark + e.text; last.setTextColor(color)
        }

        private fun apply() {
            list.visibility = if (expanded) View.VISIBLE else View.GONE
            last.visibility = if (expanded) View.GONE else View.VISIBLE
            toggleText.text = if (expanded) "Hide" else "Show all"
        }
    }

    // ================================================================== settings screen

    private fun openSettings() {
        if (onSettings) return
        onSettings = true
        hideKeyboard()
        frame.addView(MaxWidthFrame.wrap(this, ui, buildSettings()).apply {
            setBackgroundColor(ui.bg); isClickable = true // keeps taps off the chat underneath
        })
    }

    private fun closeSettings() {
        settingsSave?.invoke(); settingsSave = null
        refreshModelCard = null
        frame.removeViewAt(frame.childCount - 1)
        onSettings = false
        lastSetupKey = ""
        refreshSetupCard()
    }

    private fun buildSettings(): View {
        val s = app.settings
        val root = ui.column()
        val top = ui.row().apply { setPadding(ui.dp(8), ui.dp(10), ui.dp(16), ui.dp(6)) }
        top.addView(ui.iconButton(R.drawable.ic_back, "Back", ui.text) { closeSettings() })
        top.addView(ui.title("Settings"), ui.lp(WRAP_CONTENT, WRAP_CONTENT, start = 4))
        root.addView(top)

        val c = ui.column().apply { setPadding(ui.dp(16), 0, ui.dp(16), ui.dp(32)) }
        root.addView(ScrollView(this).apply { addView(c) }, ui.lp(h = 0, weight = 1f))

        // ---------------- AI model
        c.addView(ui.sectionLabel("AI MODEL"))
        val model = ui.card()
        c.addView(model)
        val ramGb = app.localEngine.totalRamGb
        if (ramGb > 0) model.addView(ui.muted(String.format(java.util.Locale.US, "This phone has %.1f GB RAM.", ramGb)), ui.lp(bottom = 10))
        val options = LocalModels.CATALOG.map { Triple(it.id, it.label, "About ${it.approxGb} GB download · needs ${it.minRamGb} GB RAM") } +
            Triple(LocalModels.CUSTOM_ID, "Custom", "Any GGUF model repo on Hugging Face")
        val optionViews = ArrayList<Pair<String, LinearLayout>>()
        val repoField = ui.field("owner/repo, e.g. Qwen/Qwen3-4B-GGUF", s.localCustomRepo).apply { setSingleLine(true) }
        val statusLine = ui.text("", 14f)
        val bar = ui.progress()
        val actions = ui.row()

        fun paintOptions() {
            optionViews.forEach { (id, v) ->
                val on = id == s.localModelId
                v.background = ui.ripple(ui.rounded(if (on) ui.primaryContainer else ui.surface, 14, if (on) ui.primary else ui.outline), 14)
            }
            repoField.visibility = if (s.localModelId == LocalModels.CUSTOM_ID) View.VISIBLE else View.GONE
        }
        options.forEach { (id, label, sub) ->
            val o = ui.column(14, 12)
            val m = LocalModels.byId(id)
            o.addView(ui.text(label, 15f, ui.text, bold = true))
            o.addView(ui.muted(sub))
            if (m != null && ramGb > 0.5 && ramGb < m.minRamGb - 0.5) {
                o.addView(ui.text("May be too big for this phone.", 13f, ui.warn), ui.lp(top = 2))
            }
            o.isClickable = true
            o.setOnClickListener {
                if (app.modelSetup.downloading) toast("Wait for the download to finish, or cancel it.")
                else { s.localModelId = id; paintOptions() }
            }
            optionViews += id to o
            model.addView(o, ui.lp(bottom = 8))
        }
        model.addView(repoField, ui.lp(bottom = 8))
        model.addView(ui.divider())
        model.addView(statusLine)
        model.addView(bar, ui.lp(top = 10))
        model.addView(actions, ui.lp(top = 10))
        model.addView(ui.switchRow("Download on mobile data", "When off, it waits for Wi-Fi", s.localAllowMobileData) { s.localAllowMobileData = it }, ui.lp(top = 6))
        paintOptions()

        fun download() { s.localCustomRepo = repoField.text.toString().trim(); startDownload() }
        var lastKey = ""
        refreshModelCard = refresh@{
            val ms = app.modelSetup
            val f = ms.readyFile
            val key = "${ms.downloading}|${ms.failed}|${ms.line}|${ms.fraction}|${f?.path}"
            if (key == lastKey) return@refresh
            lastKey = key
            actions.removeAllViews()
            when {
                ms.downloading -> {
                    statusLine.text = ms.line; statusLine.setTextColor(ui.text)
                    bar.visibility = View.VISIBLE
                    if (ms.fraction >= 0) { bar.isIndeterminate = false; bar.progress = (ms.fraction * 1000).toInt() } else bar.isIndeterminate = true
                    actions.addView(ui.button("Cancel download", Ui.Style.OUTLINED) { ms.cancel() })
                }
                f != null -> {
                    statusLine.text = "✓ Ready: ${f.name} (${LocalModels.gb(f.length())})"
                    statusLine.setTextColor(ui.success)
                    bar.visibility = View.GONE
                    actions.addView(ui.button("Download selected", Ui.Style.TONAL) { download() })
                    actions.addView(ui.button("Delete", Ui.Style.DANGER) { confirmDelete() }, ui.lp(WRAP_CONTENT, WRAP_CONTENT, start = 8))
                }
                else -> {
                    statusLine.text = ms.line.ifEmpty { "No model on this phone yet." }
                    statusLine.setTextColor(if (ms.failed) ui.error else ui.textMuted)
                    bar.visibility = View.GONE
                    actions.addView(ui.button("Download", Ui.Style.FILLED) { download() })
                }
            }
        }
        refreshModelCard?.invoke()
        c.addView(ui.muted("Runs fully offline after the download. A step takes 10 to 60 seconds and the phone gets warm. If the model gets stuck, it stops and tells you what's left."),
            ui.lp(top = 8, start = 4, end = 4))

        // ---------------- agent
        c.addView(ui.sectionLabel("AGENT"))
        val agent = ui.card()
        c.addView(agent)
        val stepsRow = ui.row()
        val stepsTexts = ui.column()
        stepsTexts.addView(ui.text("Max steps per task", 15f))
        stepsTexts.addView(ui.muted("If it runs out, it stops and tells you"))
        stepsRow.addView(stepsTexts, ui.lp(0, WRAP_CONTENT, weight = 1f))
        val stepsValue = ui.text(s.maxSteps.toString(), 17f, ui.text, bold = true).apply { gravity = Gravity.CENTER; minWidth = ui.dp(44) }
        stepsRow.addView(roundGlyph("−", "Fewer steps") { s.maxSteps = s.maxSteps - 5; stepsValue.text = s.maxSteps.toString() })
        stepsRow.addView(stepsValue)
        stepsRow.addView(roundGlyph("+", "More steps") { s.maxSteps = s.maxSteps + 5; stepsValue.text = s.maxSteps.toString() })
        agent.addView(stepsRow)

        // ---------------- blocking apps
        c.addView(ui.sectionLabel("APPS THAT BLOCK ACCESSIBILITY"))
        val blk = ui.card()
        c.addView(blk)
        blk.addView(ui.switchRow("Turn myself off for these apps", "IRCTC and similar apps refuse logins while I'm on", s.autoOffForBlockers) { s.autoOffForBlockers = it })
        val extra = ui.field("More apps: package names, comma separated", s.extraBlockers)
        blk.addView(extra, ui.lp(top = 8))
        settingsSave = {
            s.extraBlockers = extra.text.toString()
            s.localCustomRepo = repoField.text.toString().trim()
        }

        // ---------------- accessibility
        c.addView(ui.sectionLabel("ACCESSIBILITY"))
        val acc = ui.card()
        c.addView(acc)
        val on = AgentAccessibilityService.instance != null
        acc.addView(ui.text(if (on) "● PhoneAgent is on" else "○ PhoneAgent is off", 15f, if (on) ui.success else ui.error, bold = true))
        acc.addView(ui.button("Open Accessibility settings", Ui.Style.TONAL) { openA11ySettings() }, ui.lp(WRAP_CONTENT, WRAP_CONTENT, top = 10))
        acc.addView(ui.button("Turn off now (for a login)", Ui.Style.TEXT) {
            val svc = AgentAccessibilityService.instance
            if (svc == null) toast("It's already off.")
            else { app.notifier.turnedOff("your app", Reenable.canWriteSecureSettings(this)); svc.disableSelf() }
        }, ui.lp(WRAP_CONTENT, WRAP_CONTENT, top = 4))

        // ---------------- about
        c.addView(ui.sectionLabel("ABOUT"))
        val about = ui.card()
        c.addView(about)
        val version = try { packageManager.getPackageInfo(packageName, 0).versionName } catch (e: Exception) { "?" }
        about.addView(ui.text("PhoneAgent $version", 15f, ui.text, bold = true))
        about.addView(ui.muted("Everything runs on this phone. The only internet use is downloading the model from huggingface.co. Passwords, OTPs and card numbers are hidden from the model, and payment and bank screens are handed to you."),
            ui.lp(top = 4))
        about.addView(ui.button("Share crash log", Ui.Style.OUTLINED) { shareCrashLog() }, ui.lp(WRAP_CONTENT, WRAP_CONTENT, top = 12))
        return root
    }

    private fun roundGlyph(glyph: String, desc: String, onClick: () -> Unit): View =
        ui.text(glyph, 20f, ui.text, bold = true).apply {
            gravity = Gravity.CENTER
            contentDescription = desc
            background = ui.ripple(ui.rounded(ui.surfaceHigh, 18), 18)
            isClickable = true; isFocusable = true
            setOnClickListener { onClick() }
            layoutParams = LinearLayout.LayoutParams(ui.dp(36), ui.dp(36))
        }

    private fun confirmDelete() {
        AlertDialog.Builder(this)
            .setTitle("Delete the AI model?")
            .setMessage("It frees the space. You'll need to download it again to run tasks.")
            .setPositiveButton("Delete") { _, _ -> app.modelSetup.delete() }
            .setNegativeButton("Keep", null)
            .show()
    }

    companion object {
        private const val HINT_TASK = "Type a task…"
        private val EXAMPLES = listOf(
            "YouTube kholo aur lofi search karo",
            "Open Chrome and search the weather in Jaipur",
            "WhatsApp kholo aur Mom ki chat open karo",
        )
    }
}
