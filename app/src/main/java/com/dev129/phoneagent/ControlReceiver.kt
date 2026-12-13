package com.dev129.phoneagent

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Receives notification button presses (not exported: only this app's own notifications reach it). */
class ControlReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = PhoneAgentApp.instance
        try { handle(context, intent, app) } catch (e: Throwable) { app.crashLog.caught("notification button", e) }
    }

    private fun handle(context: Context, intent: Intent, app: PhoneAgentApp) {
        when (intent.action) {
            CONTINUE -> app.gate.press(UserGate.Answer.CONTINUE)
            SAFE_OVERRIDE -> app.gate.press(UserGate.Answer.SAFE_OVERRIDE)
            ALLOW -> app.gate.press(UserGate.Answer.ALLOW)
            DENY -> app.gate.press(UserGate.Answer.DENY)
            STOP -> app.agent.stop("Stopped by you")
            REENABLE -> if (Reenable.turnOn(context)) app.notifier.clearOff()
        }
    }

    companion object {
        const val CONTINUE = "com.dev129.phoneagent.CONTINUE"
        const val SAFE_OVERRIDE = "com.dev129.phoneagent.SAFE_OVERRIDE"
        const val ALLOW = "com.dev129.phoneagent.ALLOW"
        const val DENY = "com.dev129.phoneagent.DENY"
        const val STOP = "com.dev129.phoneagent.STOP"
        const val REENABLE = "com.dev129.phoneagent.REENABLE"
    }
}
