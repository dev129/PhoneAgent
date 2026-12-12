package com.dev129.phoneagent

/**
 * Decides when the on-phone model is stuck and writes the "I couldn't do it" report.
 * Pure logic (no Android), so it is checked on the build machine.
 *
 * The agent stops instead of looping when:
 *  - [MAX_ERRORS_IN_A_ROW] actions in a row fail (wrong element, app not found, refused...),
 *  - the same action is repeated [MAX_REPEATS] times on a screen that doesn't change,
 *  - the model answers without any action twice in a row (it lost the thread),
 *  - the step limit is reached, the reply is cut off, or the engine fails.
 */
class GiveUp {

    private val actions = ArrayList<String>()
    private var errorsInRow = 0
    private var lastSig = ""
    private var repeats = 0
    private var idleTurns = 0

    /** Last few things the agent did, oldest first, for the report. */
    val recent: List<String> get() = actions.takeLast(4)

    fun reset() { actions.clear(); errorsInRow = 0; lastSig = ""; repeats = 0; idleTurns = 0 }

    /**
     * Record one executed action. [signature] identifies action + screen, so the same tap on an
     * unchanged screen counts as a repeat. Returns a reason to stop, or null to carry on.
     */
    fun onAction(description: String, signature: String, failed: Boolean): String? {
        idleTurns = 0
        actions.add(description.take(80) + if (failed) " (failed)" else "")
        errorsInRow = if (failed) errorsInRow + 1 else 0
        repeats = if (signature == lastSig) repeats + 1 else 0
        lastSig = signature
        return when {
            errorsInRow >= MAX_ERRORS_IN_A_ROW -> "my last $errorsInRow actions all failed"
            repeats + 1 >= MAX_REPEATS -> "I kept doing the same thing (${actions.last().removeSuffix(" (failed)")}) and the screen didn't change"
            else -> null
        }
    }

    /** The model replied without calling any tool. Returns a reason to stop, or null. */
    fun onNoAction(): String? {
        idleTurns++
        return if (idleTurns >= 2) "the model stopped choosing actions" else null
    }

    companion object {
        const val MAX_ERRORS_IN_A_ROW = 3
        const val MAX_REPEATS = 3

        /** The message the user sees in the app log and the notification. */
        fun report(task: String, why: String, stoppedAt: String?, recent: List<String>, modelNote: String? = null): String = buildString {
            append("Couldn't finish: ").append(task.trim().take(120)).append('\n')
            append("Why: ").append(why.trim().removeSuffix(".")).append(".\n")
            if (!stoppedAt.isNullOrBlank()) append("Stopped at: ").append(stoppedAt.trim()).append(".\n")
            if (recent.isNotEmpty()) append("Last steps: ").append(recent.joinToString(" → ")).append(".\n")
            if (!modelNote.isNullOrBlank()) append("Model's note: ").append(modelNote.trim().take(300)).append('\n')
            append("Nothing else was tapped after this. You can take it from here.")
        }

        /** Short, safe description of a tool call for the report (typed text is shortened). */
        fun describe(name: String, input: org.json.JSONObject, elementLabel: String?): String = when (name) {
            "open_app" -> "opened ${input.optString("app_name")}"
            "tap" -> "tapped \"${(elementLabel ?: "#" + input.optInt("element_id")).take(40)}\""
            "long_press" -> "long-pressed \"${(elementLabel ?: "#" + input.optInt("element_id")).take(40)}\""
            "tap_xy" -> "tapped at (${input.optInt("x")},${input.optInt("y")})"
            "type_text" -> "typed \"${input.optString("text").take(25)}${if (input.optString("text").length > 25) "…" else ""}\"" +
                (elementLabel?.takeIf { it.isNotBlank() }?.let { " into \"${it.take(30)}\"" } ?: "")
            "scroll" -> "scrolled ${input.optString("direction")}"
            "press_key" -> "pressed ${input.optString("key")}"
            else -> name.replace('_', ' ')
        }
    }
}
