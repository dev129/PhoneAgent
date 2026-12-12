package com.dev129.phoneagent

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.speech.RecognizerIntent
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.Button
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setGravity(Gravity.BOTTOM)
        window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE or
            WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        setFinishOnTouchOutside(true)

        val pad = dp(16)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            background = GradientDrawable().apply {
                setColor(Color.WHITE); cornerRadius = dp(20).toFloat()
            }
        }
        root.addView(TextView(this).apply {
            text = "PhoneAgent"; textSize = 13f; setTextColor(Color.GRAY)
        })
        status = TextView(this).apply { textSize = 14f; setTextColor(Color.DKGRAY); visibility = View.GONE }
        root.addView(status)
        actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; visibility = View.GONE }
        root.addView(actions)

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        input = EditText(this).apply {
            hint = "Kya karna hai?"
            textSize = 16f
            imeOptions = EditorInfo.IME_ACTION_SEND
            setSingleLine(false); maxLines = 4
            setOnEditorActionListener { _, id, _ ->
                if (id == EditorInfo.IME_ACTION_SEND) { send(); true } else false
            }
        }
        row.addView(input, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(Button(this).apply { text = "🎤"; setOnClickListener { listen() } })
        row.addView(Button(this).apply { text = "Go"; setOnClickListener { send() } })
        root.addView(row)

        setContentView(root)
        window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        refresh()
    }

    override fun onResume() {
        super.onResume()
        refresh()
        input.requestFocus()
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
                addAction("Continue") { press(UserGate.Answer.CONTINUE) }
                if (g.waitingAllowsOverride) addAction("Screen is safe") { press(UserGate.Answer.SAFE_OVERRIDE) }
                addAction("Stop") { app.agent.stop("Stopped by you"); finish() }
            }
            g.waiting == UserGate.WaitKind.CONFIRM -> {
                status.text = g.waitingPrompt; status.visibility = View.VISIBLE
                addAction("Allow") { press(UserGate.Answer.ALLOW) }
                addAction("Deny") { press(UserGate.Answer.DENY) }
            }
            app.agent.running -> {
                status.text = "Working: ${app.log.status}"; status.visibility = View.VISIBLE
                addAction("Stop") { app.agent.stop("Stopped by you"); finish() }
            }
        }
    }

    private fun addAction(label: String, onClick: () -> Unit) {
        actions.visibility = View.VISIBLE
        actions.addView(Button(this).apply { text = label; textSize = 12f; setOnClickListener { onClick() } })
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
            !app.settings.hasApiKey -> { openMain(); toast("Add your API key in PhoneAgent first") }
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
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    companion object { private const val REQ_VOICE = 7 }
}
