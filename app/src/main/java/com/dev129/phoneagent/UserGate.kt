package com.dev129.phoneagent

import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * The points where the agent waits for you: hand-offs (login/payment), approvals for final
 * actions, and questions. The agent thread blocks here; the UI and notifications answer.
 */
class UserGate(private val notifier: Notifier, private val log: AgentLog) {

    enum class Answer { CONTINUE, SAFE_OVERRIDE, ALLOW, DENY, STOP, TIMEOUT }

    enum class WaitKind { NONE, HANDOFF, CONFIRM, ASK }

    private sealed class Event {
        class Button(val answer: Answer) : Event()
        class Text(val text: String) : Event()
    }

    private val events = LinkedBlockingQueue<Event>()

    @Volatile
    var waiting: WaitKind = WaitKind.NONE
        private set

    @Volatile
    var waitingPrompt: String = ""
        private set

    @Volatile
    var waitingAllowsOverride: Boolean = false
        private set

    /** Blocks until you press Continue / Screen is safe / Stop. */
    fun handoff(reason: String, allowOverride: Boolean): Answer {
        val prompt = "Your turn: $reason. Finish it yourself, then tap Continue."
        begin(WaitKind.HANDOFF, prompt, allowOverride)
        notifier.yourTurn("Your turn", prompt, allowOverride)
        log.add(AgentLog.Kind.SYSTEM, prompt)
        return awaitButton(setOf(Answer.CONTINUE, Answer.SAFE_OVERRIDE, Answer.STOP), TimeUnit.MINUTES.toMillis(30))
    }

    /** Blocks until Allow / Deny / Stop. No answer in 5 minutes counts as Deny. */
    fun confirm(question: String): Answer {
        begin(WaitKind.CONFIRM, question, false)
        notifier.confirm("Allow this?", question)
        log.add(AgentLog.Kind.SYSTEM, "Needs your OK: $question")
        val a = awaitButton(setOf(Answer.ALLOW, Answer.DENY, Answer.STOP), TimeUnit.MINUTES.toMillis(5))
        return if (a == Answer.TIMEOUT) Answer.DENY else a
    }

    /** Blocks until you type a reply in the app. Returns null on Stop or after 15 minutes. */
    fun ask(question: String): String? {
        begin(WaitKind.ASK, question, false)
        notifier.question(question)
        log.add(AgentLog.Kind.AGENT, question)
        val deadline = System.currentTimeMillis() + TimeUnit.MINUTES.toMillis(15)
        try {
            while (true) {
                val left = deadline - System.currentTimeMillis()
                if (left <= 0) return null
                when (val e = events.poll(left, TimeUnit.MILLISECONDS) ?: return null) {
                    is Event.Text -> return e.text
                    is Event.Button -> if (e.answer == Answer.STOP) return null
                }
            }
        } finally {
            end()
        }
    }

    /** From notification buttons or the in-app banner. */
    fun press(answer: Answer) {
        events.offer(Event.Button(answer))
    }

    /** From the chat box. Returns true if the agent was waiting for this reply. */
    fun reply(text: String): Boolean {
        if (waiting != WaitKind.ASK) return false
        events.offer(Event.Text(text))
        return true
    }

    private fun begin(kind: WaitKind, prompt: String, allowOverride: Boolean) {
        events.clear()
        waitingPrompt = prompt
        waitingAllowsOverride = allowOverride
        waiting = kind
        log.status(prompt)
    }

    private fun end() {
        waiting = WaitKind.NONE
        waitingPrompt = ""
        waitingAllowsOverride = false
        notifier.clearTurn()
    }

    private fun awaitButton(accept: Set<Answer>, timeoutMs: Long): Answer {
        val deadline = System.currentTimeMillis() + timeoutMs
        try {
            while (true) {
                val left = deadline - System.currentTimeMillis()
                if (left <= 0) return Answer.TIMEOUT
                val e = events.poll(left, TimeUnit.MILLISECONDS) ?: return Answer.TIMEOUT
                if (e is Event.Button && e.answer in accept) return e.answer
            }
        } finally {
            end()
        }
    }
}
