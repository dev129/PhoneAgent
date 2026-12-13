package com.dev129.phoneagent

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.speech.RecognizerIntent
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.FrameLayout
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

/**
 * The small box that opens when you long-press home (or swipe up from a bottom corner)
 * once PhoneAgent is your "Digital assistant app".
 *
 * It is an ordinary activity that handles android.intent.action.ASSIST, so it needs no
 * extra permission. It never reads the screen itself: you type or speak a task, the box
 * closes, and the agent works on the app that was open behind it.
 */
class AssistActivity : Activity() {

    private val app get() = PhoneAgentApp.instance
    private lateinit var input: EditText
    private lateinit var status: TextView
    private lateinit var actions: LinearLayout

    private lateinit var ui: Ui

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = Ui(this)
        window.setGravity(Gravity.BOTTOM)
        window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE or
            WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        setFinishOnTouchOutside(true)

        val root = ui.card(ui.surface, radius = 28, pad = 16)
        val head = ui.row()
        head.addView(ui.dot(ui.primary))
        head.addView(ui.text("PhoneAgent", 13f, ui.textMuted, bold = true), ui.lp(WRAP_CONTENT, WRAP_CONTENT, start = 8))
        root.addView(head)
        status = ui.text("", 15f, ui.text).apply { visibility = View.GONE }
        root.addView(status, ui.lp(top = 10))
        actions = ui.row(Gravity.END or Gravity.CENTER_VERTICAL).apply { visibility = View.GONE }
        root.addView(actions, ui.lp(top = 8))

        val row = ui.row()
        input = EditText(this).apply {
            hint = "Kya karna hai?"
            textSize = 16f
            setTextColor(ui.text); setHintTextColor(ui.textMuted)
            background = ui.rounded(ui.surfaceHigh, 24)
            setPadding(ui.dp(18), ui.dp(12), ui.dp(18), ui.dp(12))
            imeOptions = EditorInfo.IME_ACTION_SEND
            setSingleLine(false); maxLines = 4
            setOnEditorActionListener { _, id, _ ->
                if (id == EditorInfo.IME_ACTION_SEND) { send(); true } else false
            }
        }
        row.addView(input, ui.lp(0, WRAP_CONTENT, weight = 1f, end = 6))
        row.addView(ui.iconButton(R.drawable.ic_mic, "Speak", ui.text, ui.surfaceHigh, 48) { listen() }, ui.lp(ui.dp(48), ui.dp(48), end = 6))
        row.addView(ui.iconButton(R.drawable.ic_send, "Send", ui.onPrimary, ui.primary, 48) { send() })
        root.addView(row, ui.lp(top = 12))

        val outer = FrameLayout(this).apply { setPadding(ui.dp(8), 0, ui.dp(8), ui.dp(8)) }
        outer.addView(root, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        setContentView(outer)
        val maxW = ui.dp(640)
        val screenW = resources.displayMetrics.widthPixels
        window.setLayout(if (screenW > maxW + ui.dp(16)) maxW + ui.dp(16) else ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        refresh()
    }

    override fun onResume() {
        super.onResume()
        refresh()
        input.requestFocus()
        // You're about to type a task: get the model ready in the background.
        try { app.localEngine.warmUp() } catch (_: Throwable) {}
    }

    /** Shows what the agent is doing, or what it is waiting on you for. */
    private fun refresh() {
        val g = app.gate
        actions.removeAllViews()
        actions.visibility = View.GONE
        status.visibility = View.GONE
        input.hint = "Kya karna hai?"
        when {
            g.waiting == UserGate.WaitKind.ASK -> {
                status.text = g.waitingPrompt; status.visibility = View.VISIBLE
                input.hint = "Reply to the agent"
            }
            g.waiting == UserGate.WaitKind.HANDOFF -> {
                status.text = g.waitingPrompt; status.visibility = View.VISIBLE
                addAction("Continue", { press(UserGate.Answer.CONTINUE) }, Ui.Style.FILLED)
                if (g.waitingAllowsOverride) addAction("Screen is safe", { press(UserGate.Answer.SAFE_OVERRIDE) }, Ui.Style.TEXT)
                addAction("Stop", { app.agent.stop("Stopped by you"); finish() }, Ui.Style.DANGER)
            }
            g.waiting == UserGate.WaitKind.CONFIRM -> {
                status.text = g.waitingPrompt; status.visibility = View.VISIBLE
                addAction("Allow", { press(UserGate.Answer.ALLOW) }, Ui.Style.FILLED)
                addAction("Deny", { press(UserGate.Answer.DENY) }, Ui.Style.OUTLINED)
            }
            app.agent.running -> {
                status.text = "Working: ${app.log.status}"; status.visibility = View.VISIBLE
                addAction("Stop", { app.agent.stop("Stopped by you"); finish() }, Ui.Style.DANGER)
            }
        }
    }

    private fun addAction(label: String, onClick: () -> Unit, style: Ui.Style = Ui.Style.TONAL) {
        actions.visibility = View.VISIBLE
        actions.addView(ui.button(label, style) { onClick() }, ui.lp(WRAP_CONTENT, WRAP_CONTENT, start = 8))
    }

    private fun press(a: UserGate.Answer) {
        app.gate.press(a)
        finish()
    }

    private fun send() {
        val text = input.text.toString().trim()
        if (text.isEmpty()) return
        if (app.gate.reply(text)) {
            app.log.add(AgentLog.Kind.USER, text)
            finish()
            return
        }
        when {
            app.agent.running -> toast("Already working on a task. Stop it first.")
            !app.settings.modelReady -> { openMain(); toast("Download the AI model in PhoneAgent first") }
            AgentAccessibilityService.instance == null -> {
                startActivity(Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS))
                toast("Turn on PhoneAgent in Accessibility first")
                finish()
            }
            else -> {
                app.agent.start(text, fromCurrentScreen = true)
                finish() // the app you were in comes back and the agent works there
            }
        }
    }

    private fun listen() {
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_PROMPT, "Bolo, kya karna hai")
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(i, REQ_VOICE)
        } catch (e: ActivityNotFoundException) {
            toast("No voice typing app on this phone. Type it instead.")
        }
    }

    @Deprecated("Framework callback")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_VOICE || resultCode != RESULT_OK) return
        val heard = data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull() ?: return
        input.setText(heard)
        input.setSelection(heard.length)
    }

    private fun openMain() {
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        finish()
    }

    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_SHORT).show()

    companion object { private const val REQ_VOICE = 7 }
}
