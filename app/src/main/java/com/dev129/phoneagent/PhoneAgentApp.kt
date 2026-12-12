package com.dev129.phoneagent

import android.app.Application

/** Process-wide singletons. The AccessibilityService keeps this process alive while it is enabled. */
class PhoneAgentApp : Application() {

    lateinit var settings: Settings
        private set
    lateinit var log: AgentLog
        private set
    lateinit var gate: UserGate
        private set
    lateinit var notifier: Notifier
        private set
    lateinit var agent: AgentLoop
        private set
    lateinit var localEngine: LocalEngine
        private set
    lateinit var modelSetup: ModelSetup
        private set
    lateinit var crashLog: CrashLog
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        crashLog = CrashLog(this).also { it.install() }
        settings = Settings(this)
        log = AgentLog()
        notifier = Notifier(this)
        gate = UserGate(notifier, log)
        localEngine = LocalEngine(this, settings)
        agent = AgentLoop(this, settings, log, gate, notifier, localEngine)
        modelSetup = ModelSetup(this)
    }

    companion object {
        lateinit var instance: PhoneAgentApp
            private set
    }
}
