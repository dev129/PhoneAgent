package com.dev129.phoneagent

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo

/** One numbered element the model can act on. [label] is already redacted. */
class UiElement(
    val id: Int,
    val role: String,
    val label: String,
    val flags: List<String>,
    val bounds: Rect,
    val node: AccessibilityNodeInfo,
    val editable: Boolean,
    val clickable: Boolean,
    val scrollable: Boolean,
    val isPassword: Boolean,
    val isSecretField: Boolean,
) {
    fun describe(): String {
        val f = if (flags.isEmpty()) "" else " " + flags.joinToString(" ")
        val l = if (label.isEmpty()) "" else " \"$label\""
        // No pixel positions: tap acts on the id, and coordinates cost many tokens per element.
        return "[$id] $role$l$f"
    }
}

/**
 * A snapshot of the active window.
 * [rawText] is unredacted and stays on the device: it is used only for classification.
 */
class Screen(
    val pkg: String,
    val appLabel: String,
    val elements: List<UiElement>,
    val rawText: String,
    val hasPasswordField: Boolean,
    val hasSecretField: Boolean,
    val hasEditable: Boolean,
    val keyboardVisible: Boolean,
    val width: Int,
    val height: Int,
    val truncated: Boolean,
    var secureWindow: Boolean = false,
) {
    fun element(id: Int): UiElement? = elements.firstOrNull { it.id == id }

    /** A short name for where the agent is: the first readable text near the top. */
    fun title(): String? = elements
        .filter { it.role == "Text" && it.label.isNotBlank() && it.bounds.top < height / 4 && !it.isSecretField }
        .minByOrNull { it.bounds.top }?.label?.take(40)

    /** Elements whose bounds contain the point, smallest first. */
    fun elementsAt(x: Int, y: Int): List<UiElement> =
        elements.filter { it.bounds.contains(x, y) }.sortedBy { it.bounds.width() * it.bounds.height() }

    /** The redacted text the model sees. */
    fun toPromptText(): String = buildString {
        append("<screen app=\"").append(appLabel)
            .append("\" size=\"").append(width).append('x').append(height).append("\"")
        if (keyboardVisible) append(" keyboard=\"open\"")
        append(">\n")
        if (elements.isEmpty()) append("(no readable elements; try read_screen again, scroll, or tap_xy)\n")
        elements.forEach { append(it.describe()).append('\n') }
        if (truncated) append("(more elements not shown; scroll to see more)\n")
        append("</screen>")
    }
}
