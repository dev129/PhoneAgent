package com.dev129.phoneagent

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings as SysSettings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast

/** Chat + settings, built in code (no layout XML, no AndroidX). */
class MainActivity : Activity(), AgentLog.Listener {

    private val app get() = PhoneAgentApp.instance
    private val ui = Handler(Looper.getMainLooper())

    private lateinit var statusView: TextView
    private lateinit var a11yView: TextView
    private lateinit var banner: LinearLayout
    private lateinit var bannerText: TextView
    private lateinit var bContinue: Button
    private lateinit var bSafe: Button
    private lateinit var bAllow: Button
    private lateinit var bDeny: Button
    private lateinit var logView: TextView
    private lateinit var logScroll: ScrollView
    private lateinit var input: EditText
    private lateinit var settingsPanel: LinearLayout

    private val poll = object : Runnable {
        override fun run() {
            refreshBanner()
            refreshA11y()
            ui.postDelayed(this, 500)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(buildUi())
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        app.log.all().forEach { appendEntry(it) }
        if (!app.settings.hasApiKey) settingsPanel.visibility = View.VISIBLE
    }

    override fun onResume() {
        super.onResume()
        app.log.addListener(this)
        statusView.text = app.log.status
        ui.post(poll)
    }

    override fun onPause() {
        app.log.removeListener(this)
        ui.removeCallbacks(poll)
        super.onPause()
    }

    // ------------------------------------------------------------------ UI

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun buildUi(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }

        val header = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        header.addView(TextView(this).apply {
            text = "PhoneAgent"; textSize = 20f; setTypeface(typeface, Typeface.BOLD)
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        header.addView(Button(this).apply {
            text = "Settings"
            setOnClickListener {
                settingsPanel.visibility = if (settingsPanel.visibility == View.VISIBLE) View.GONE else View.VISIBLE
            }
        })
        root.addView(header)

        a11yView = TextView(this).apply { textSize = 13f; setOnClickListener { openA11ySettings() } }
        root.addView(a11yView)
        statusView = TextView(this).apply { textSize = 13f; setTextColor(Color.GRAY) }
        root.addView(statusView)

        settingsPanel = buildSettings()
        root.addView(settingsPanel)

        banner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#FFF3CD"))
            setPadding(dp(10), dp(10), dp(10), dp(10))
            visibility = View.GONE
        }
        bannerText = TextView(this).apply { setTextColor(Color.BLACK); textSize = 15f }
        banner.addView(bannerText)
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        bContinue = smallButton("Continue") { answer(UserGate.Answer.CONTINUE) }
        bSafe = smallButton("Screen is safe") { answer(UserGate.Answer.SAFE_OVERRIDE) }
        bAllow = smallButton("Allow") { answer(UserGate.Answer.ALLOW) }
        bDeny = smallButton("Deny") { answer(UserGate.Answer.DENY) }
        listOf(bContinue, bSafe, bAllow, bDeny).forEach { row.addView(it) }
        banner.addView(row)
        root.addView(banner)

        logView = TextView(this).apply { textSize = 14f; setTextIsSelectable(true) }
        logScroll = ScrollView(this).apply { addView(logView) }
        root.addView(logScroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))

        val bottom = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        input = EditText(this).apply {
            hint = "Task, e.g. open YouTube and search lofi"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            maxLines = 4
        }
        bottom.addView(input, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        bottom.addView(Button(this).apply { text = "Send"; setOnClickListener { send() } })
        bottom.addView(Button(this).apply {
            text = "Stop"; setOnClickListener { app.agent.stop("Stopped by you") }
        })
        root.addView(bottom)
        return root
    }

    private fun buildSettings(): LinearLayout {
        val s = app.settings
        val p = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(8), 0, dp(8))
            visibility = View.GONE
        }
        val names = listOf("Claude (Anthropic)", "Gemini (Google, has a free tier)")
        val provider = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, names)
            setSelection(Settings.PROVIDERS.indexOf(s.provider).coerceAtLeast(0))
        }
        val key = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val model = EditText(this).apply { hint = "Model id" }
        fun showProvider() {
            key.setText("")
            key.hint = when {
                s.hasApiKey -> "${s.providerName} API key saved (type to replace)"
                s.isGemini -> "Gemini API key (from aistudio.google.com)"
                else -> "Claude API key (sk-ant-...)"
            }
            model.setText(s.model)
        }
        showProvider()
        provider.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, pos: Int, id: Long) {
                val chosen = Settings.PROVIDERS[pos]
                if (chosen != s.provider) { s.provider = chosen; showProvider() }
            }
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
        }
        val effort = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, Settings.EFFORTS)
            setSelection(Settings.EFFORTS.indexOf(s.effort).coerceAtLeast(0))
        }
        val shots = CheckBox(this).apply {
            text = "Send screenshots too (Android 11+, more tokens)"; isChecked = s.sendScreenshots
        }
        val steps = EditText(this).apply {
            setText(s.maxSteps.toString()); inputType = InputType.TYPE_CLASS_NUMBER; hint = "Max steps per task"
        }
        p.addView(label("AI provider")); p.addView(provider)
        p.addView(label("API key (stored encrypted on this phone)")); p.addView(key)
        p.addView(label("Model")); p.addView(model)
        p.addView(label("Effort (low = faster and cheaper; Gemini: thinking level)")); p.addView(effort)
        p.addView(label("Max steps per task")); p.addView(steps)
        p.addView(shots)
        val autoOff = CheckBox(this).apply {
            text = "Turn myself off when IRCTC (or another app that blocks accessibility) opens"
            isChecked = s.autoOffForBlockers
        }
        val extra = EditText(this).apply {
            setText(s.extraBlockers); hint = "More blocking apps: package names, comma separated"
        }
        p.addView(autoOff)
        p.addView(label("Other apps that block accessibility (optional)")); p.addView(extra)
        p.addView(Button(this).apply {
            text = "Save settings"
            setOnClickListener {
                val k = key.text.toString().trim()
                if (k.isNotEmpty()) s.apiKey = k
                s.model = model.text.toString()
                showProvider()
                s.effort = Settings.EFFORTS[effort.selectedItemPosition]
                s.sendScreenshots = shots.isChecked
                s.autoOffForBlockers = autoOff.isChecked
                s.extraBlockers = extra.text.toString()
                s.maxSteps = steps.text.toString().toIntOrNull() ?: 40
                Toast.makeText(this@MainActivity, "Saved", Toast.LENGTH_SHORT).show()
                p.visibility = View.GONE
            }
        })
        p.addView(Button(this).apply { text = "Open Accessibility settings"; setOnClickListener { openA11ySettings() } })
        p.addView(Button(this).apply {
            text = "Turn PhoneAgent off now (for a login)"
            setOnClickListener {
                val svc = AgentAccessibilityService.instance
                if (svc == null) Toast.makeText(this@MainActivity, "It's already off.", Toast.LENGTH_SHORT).show()
                else {
                    PhoneAgentApp.instance.notifier.turnedOff("your app", Reenable.canWriteSecureSettings(this@MainActivity))
                    svc.disableSelf()
                }
            }
        })
        return p
    }

    private fun label(t: String) = TextView(this).apply { text = t; textSize = 12f; setTextColor(Color.GRAY) }

    private fun smallButton(t: String, onClick: () -> Unit) = Button(this).apply {
        text = t; textSize = 12f; setOnClickListener { onClick() }
    }

    // ------------------------------------------------------------------ actions

    private fun send() {
        val text = input.text.toString().trim()
        if (text.isEmpty()) return
        if (app.gate.reply(text)) {
            app.log.add(AgentLog.Kind.USER, text)
            input.setText("")
            moveTaskToBack(true) // hand the screen back to the app the agent was using
            return
        }
        if (app.agent.running) {
            Toast.makeText(this, "Already working on a task. Stop it first.", Toast.LENGTH_SHORT).show()
            return
        }
        if (!app.settings.hasApiKey) {
            settingsPanel.visibility = View.VISIBLE
            Toast.makeText(this, "Add your API key first", Toast.LENGTH_SHORT).show()
            return
        }
        if (AgentAccessibilityService.instance == null) {
            Toast.makeText(this, "Turn on PhoneAgent in Accessibility settings first", Toast.LENGTH_LONG).show()
            openA11ySettings()
            return
        }
        input.setText("")
        app.agent.start(text)
    }

    private fun answer(a: UserGate.Answer) {
        app.gate.press(a)
        banner.visibility = View.GONE
        if (a == UserGate.Answer.CONTINUE || a == UserGate.Answer.SAFE_OVERRIDE || a == UserGate.Answer.ALLOW) {
            moveTaskToBack(true)
        }
    }

    private fun openA11ySettings() {
        startActivity(Intent(SysSettings.ACTION_ACCESSIBILITY_SETTINGS))
    }

    private fun refreshA11y() {
        val on = AgentAccessibilityService.instance != null
        a11yView.text = if (on) "● Accessibility: on" else "○ Accessibility: off (tap to turn on)"
        a11yView.setTextColor(if (on) Color.parseColor("#2E7D32") else Color.parseColor("#C62828"))
    }

    private fun refreshBanner() {
        val g = app.gate
        when (g.waiting) {
            UserGate.WaitKind.NONE, UserGate.WaitKind.ASK -> {
                banner.visibility = View.GONE
                input.hint = if (g.waiting == UserGate.WaitKind.ASK) "Reply to the agent" else "Task, e.g. open YouTube and search lofi"
            }
            UserGate.WaitKind.HANDOFF -> {
                banner.visibility = View.VISIBLE
                bannerText.text = g.waitingPrompt
                bContinue.visibility = View.VISIBLE
                bSafe.visibility = if (g.waitingAllowsOverride) View.VISIBLE else View.GONE
                bAllow.visibility = View.GONE; bDeny.visibility = View.GONE
            }
            UserGate.WaitKind.CONFIRM -> {
                banner.visibility = View.VISIBLE
                bannerText.text = g.waitingPrompt
                bContinue.visibility = View.GONE; bSafe.visibility = View.GONE
                bAllow.visibility = View.VISIBLE; bDeny.visibility = View.VISIBLE
            }
        }
    }

    // ------------------------------------------------------------------ log

    override fun onEntry(entry: AgentLog.Entry) = appendEntry(entry)

    override fun onStatus(status: String) {
        statusView.text = status
    }

    private fun appendEntry(e: AgentLog.Entry) {
        val prefix = when (e.kind) {
            AgentLog.Kind.USER -> "You"
            AgentLog.Kind.AGENT -> "Agent"
            AgentLog.Kind.ACTION -> "  →"
            AgentLog.Kind.SYSTEM -> "  ·"
            AgentLog.Kind.ERROR -> "  ✖"
        }
        logView.append("${e.time} $prefix  ${e.text}\n")
        logScroll.post { logScroll.fullScroll(View.FOCUS_DOWN) }
    }
}
