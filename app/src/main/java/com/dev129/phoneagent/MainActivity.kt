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
        val names = listOf("Claude (Anthropic)", "Gemini (Google, has a free tier)", "On this phone (offline, free, slower)")
        val provider = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, names)
            setSelection(Settings.PROVIDERS.indexOf(s.provider).coerceAtLeast(0))
        }
        val key = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val model = EditText(this).apply { hint = "Model id" }
        val keyLabel = label("API key (stored encrypted on this phone)")
        val modelLabel = label("Model")
        val localPanel = buildLocalPanel()
        fun showProvider() {
            val cloud = if (s.isLocal) View.GONE else View.VISIBLE
            listOf<View>(key, keyLabel, model, modelLabel).forEach { it.visibility = cloud }
            localPanel.visibility = if (s.isLocal) View.VISIBLE else View.GONE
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
        p.addView(keyLabel); p.addView(key)
        p.addView(modelLabel); p.addView(model)
        p.addView(localPanel)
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
                if (!s.isLocal) {
                    val k = key.text.toString().trim()
                    if (k.isNotEmpty()) s.apiKey = k
                    s.model = model.text.toString()
                }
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

    // ------------------------------------------------------------------ on-device model

    private val downloader by lazy { ModelDownloader(this) }
    @Volatile private var downloading = false

    private fun buildLocalPanel(): LinearLayout {
        val s = app.settings
        val engine = app.localEngine
        val p = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val info = TextView(this).apply { textSize = 13f }
        val choices = LocalModels.CATALOG.map { it.label } + "Custom (a Hugging Face GGUF repo)"
        val ids = LocalModels.CATALOG.map { it.id } + LocalModels.CUSTOM_ID
        val pick = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, choices)
            setSelection(ids.indexOf(s.localModelId).coerceAtLeast(0))
        }
        val repo = EditText(this).apply { hint = "owner/repo, e.g. Qwen/Qwen3-4B-GGUF"; setText(s.localCustomRepo) }
        val mobile = CheckBox(this).apply { text = "Allow download on mobile data"; isChecked = s.localAllowMobileData }
        val progress = TextView(this).apply { textSize = 13f }
        val download = Button(this).apply { text = "Download model" }
        val delete = Button(this).apply { text = "Delete downloaded model" }

        fun refresh() {
            val ram = engine.totalRamGb
            val model = s.localModelPath?.let { java.io.File(it) }
            info.text = buildString {
                if (!engine.supported) append("This phone can't run the on-device engine (needs 64-bit ARM).\n")
                append(String.format(java.util.Locale.US, "Phone RAM: %.1f GB. ", ram))
                append(if (model != null) "Model ready: ${model.name} (${LocalModels.gb(model.length())})." else "No model downloaded yet.")
                append("\nRuns fully offline after the download. Expect 10 to 60 seconds per step, a warm phone, and more mistakes than Gemini or Claude on long tasks.")
            }
            repo.visibility = if (ids[pick.selectedItemPosition] == LocalModels.CUSTOM_ID) View.VISIBLE else View.GONE
            delete.visibility = if (model != null) View.VISIBLE else View.GONE
            download.text = if (downloading) "Cancel download" else "Download model"
        }
        pick.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, pos: Int, id: Long) {
                s.localModelId = ids[pos]; refresh()
            }
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
        }
        mobile.setOnCheckedChangeListener { _, on -> s.localAllowMobileData = on }
        delete.setOnClickListener {
            app.localEngine.stopNow()
            s.localModelPath?.let { java.io.File(it).delete() }
            downloader.modelsDir.listFiles()?.forEach { it.delete() }
            s.localModelPath = null
            refresh()
        }
        download.setOnClickListener {
            if (downloading) { downloader.cancel(); return@setOnClickListener }
            val id = ids[pick.selectedItemPosition]
            s.localModelId = id
            val repos = if (id == LocalModels.CUSTOM_ID) {
                val r = repo.text.toString().trim()
                if (!LocalModels.isValidRepo(r)) { toast("Type the repo as owner/name."); return@setOnClickListener }
                s.localCustomRepo = r; listOf(r)
            } else LocalModels.byId(id)!!.repos
            if (!s.localAllowMobileData && !downloader.onUnmeteredNetwork()) {
                toast("Connect to Wi-Fi first, or tick \"Allow download on mobile data\"."); return@setOnClickListener
            }
            downloading = true; refresh()
            progress.text = "Finding the model file…"
            Thread {
                try {
                    val f = downloader.resolve(repos)
                    val ok = java.util.concurrent.CountDownLatch(1)
                    var yes = false
                    ui.post {
                        android.app.AlertDialog.Builder(this)
                            .setTitle("Download ${f.fileName}?")
                            .setMessage("Size: ${LocalModels.gb(f.size)} from huggingface.co/${f.repo}. It stays on this phone; you can delete it here any time.")
                            .setPositiveButton("Download") { _, _ -> yes = true; ok.countDown() }
                            .setNegativeButton("Not now") { _, _ -> ok.countDown() }
                            .setOnCancelListener { ok.countDown() }
                            .show()
                    }
                    ok.await()
                    if (!yes) throw java.io.IOException("Download not started.")
                    val file = downloader.download(f, object : ModelDownloader.Listener {
                        override fun onStatus(text: String) { ui.post { progress.text = text } }
                        override fun onProgress(done: Long, total: Long) {
                            ui.post { progress.text = "${LocalModels.gb(done)} of ${LocalModels.gb(total)} (${done * 100 / maxOf(total, 1)}%)" }
                        }
                    })
                    s.localModelPath = file.absolutePath
                    ui.post { progress.text = "Model ready. Pick \"On this phone\" and send a task." }
                } catch (e: Exception) {
                    ui.post { progress.text = e.message ?: e.javaClass.simpleName }
                } finally {
                    downloading = false
                    ui.post { refresh() }
                }
            }.start()
        }
        p.addView(label("On-device model")); p.addView(info)
        p.addView(pick); p.addView(repo); p.addView(mobile)
        p.addView(download); p.addView(progress); p.addView(delete)
        refresh()
        return p
    }

    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_SHORT).show()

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
