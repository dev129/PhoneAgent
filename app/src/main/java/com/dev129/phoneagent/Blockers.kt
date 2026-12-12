package com.dev129.phoneagent

/**
 * Apps that refuse to work (often refuse login) while any accessibility service is on.
 * Pure logic, no Android calls, so the offline checks can test it.
 *
 * What PhoneAgent does about them:
 *  - open_app refuses them and tells the model to use the website instead (if one is known).
 *  - If one comes to the front while no task is running and "auto turn off" is on, the
 *    service turns itself off (disableSelf) and posts a "Turn back on" notification.
 */
object Blockers {

    data class Blocker(val pkg: String, val label: String, val website: String?)

    /** Known so far. You can add more package names in the app's settings. */
    val KNOWN: List<Blocker> = listOf(
        Blocker("cris.org.in.prs.ima", "IRCTC Rail Connect", "https://www.irctc.co.in"),
    )

    /** Parses the user's comma / space / newline separated list of package names. */
    fun parseExtra(raw: String?): Set<String> =
        raw.orEmpty().split(',', ' ', '\n', ';')
            .map { it.trim() }
            .filter { it.matches(Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+")) }
            .toSet()

    fun find(pkg: String?, extra: Set<String> = emptySet()): Blocker? {
        if (pkg.isNullOrBlank()) return null
        KNOWN.firstOrNull { it.pkg == pkg }?.let { return it }
        return if (pkg in extra) Blocker(pkg, pkg, null) else null
    }

    fun isBlocker(pkg: String?, extra: Set<String> = emptySet()) = find(pkg, extra) != null

    /** Text the model gets when it tries to open a blocker app. */
    fun openAppRefusal(b: Blocker): String =
        if (b.website != null)
            "Refused: ${b.label} blocks login while PhoneAgent's accessibility service is on. " +
                "Do the task on its website instead: open Chrome and go to ${b.website}. " +
                "The user logs in there themselves (use handoff_to_user at the login page)."
        else
            "Refused: ${b.label} is on the user's list of apps that block accessibility services. " +
                "Use the service's website in Chrome if it has one, otherwise ask_user."

    /** Note added to an observation when a blocker app is on screen during a task. */
    fun onScreenNote(b: Blocker): String =
        "(Note: ${b.label} is known to block login while accessibility is on. " +
            (if (b.website != null) "Prefer ${b.website} in Chrome. " else "") + ")\n"

    /** Should the service turn itself off for this foreground package? */
    fun shouldAutoOff(pkg: String?, extra: Set<String>, autoOffOn: Boolean, taskRunning: Boolean): Boolean =
        autoOffOn && !taskRunning && isBlocker(pkg, extra)
}
