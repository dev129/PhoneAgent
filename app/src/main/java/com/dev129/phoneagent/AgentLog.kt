package com.dev129.phoneagent

import android.os.Handler
import android.os.Looper
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

/** In-memory chat/log shown in the app. Never written to disk. Entries are already redacted. */
class AgentLog {

    enum class Kind { USER, AGENT, ACTION, SYSTEM, ERROR, DONE, FAILED }

    data class Entry(val time: String, val kind: Kind, val text: String)

    interface Listener {
        fun onEntry(entry: Entry)
        fun onStatus(status: String)
    }

    private val entries = CopyOnWriteArrayList<Entry>()
    private val listeners = CopyOnWriteArrayList<Listener>()
    private val main = Handler(Looper.getMainLooper())
    private val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)

    @Volatile
    var status: String = "Idle"
        private set

    fun all(): List<Entry> = entries.toList()

    fun add(kind: Kind, text: String) {
        val e = Entry(fmt.format(Date()), kind, text)
        entries.add(e)
        while (entries.size > 500) entries.removeAt(0)
        main.post { listeners.forEach { l -> safely { l.onEntry(e) } } }
    }

    fun status(s: String) {
        status = s
        main.post { listeners.forEach { l -> safely { l.onStatus(s) } } }
    }

    /** A screen that fails to show one message logs the error instead of closing the app. */
    private inline fun safely(block: () -> Unit) {
        try { block() } catch (e: Throwable) { PhoneAgentApp.instance.crashLog.caught("showing a message", e) }
    }

    fun addListener(l: Listener) = listeners.add(l)
    fun removeListener(l: Listener) = listeners.remove(l)
}
