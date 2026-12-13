package com.dev129.phoneagent

import android.content.pm.PackageManager
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo

/** Flattens the accessibility tree into numbered, redacted elements. */
object ScreenReader {

    private const val MAX_ELEMENTS = 150
    private const val MAX_LABEL = 80

    fun read(
        root: AccessibilityNodeInfo,
        pm: PackageManager,
        screenW: Int,
        screenH: Int,
        keyboardVisible: Boolean,
    ): Screen {
        val pkg = root.packageName?.toString() ?: "unknown"
        val appLabel = try {
            pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
        } catch (e: Exception) {
            pkg
        }

        val out = ArrayList<UiElement>()
        val raw = StringBuilder()
        var hasPassword = false
        var hasSecret = false
        var hasEditable = false
        var truncated = false
        var nextId = 1

        fun visit(node: AccessibilityNodeInfo, depth: Int, parentLabel: String) {
            if (depth > 60) return
            if (!node.isVisibleToUser) return

            val text = node.text?.toString().orEmpty()
            val desc = node.contentDescription?.toString().orEmpty()
            val hint = node.hintText?.toString().orEmpty()
            val resId = node.viewIdResourceName?.substringAfter(":id/").orEmpty()
            val editable = node.isEditable
            val checkLabel = "$hint $resId $desc"
            val secret = SafetyGate.isSecretField(node.isPassword, editable, node.inputType, checkLabel)

            if (node.isPassword) hasPassword = true
            if (secret) hasSecret = true
            if (editable) hasEditable = true
            // Unredacted text only for on-device classification; secret field contents are never kept.
            if (!secret) raw.append(text).append(' ').append(desc).append(' ').append(hint).append('\n')

            val actionable = node.isClickable || node.isLongClickable || editable || node.isScrollable || node.isCheckable
            val ownText = (text.ifBlank { desc }).trim()
            // A plain text inside a tappable row whose label already shows it adds nothing but tokens.
            val repeatsParent = !actionable && ownText.length >= 2 && parentLabel.contains(ownText.replace('"', '\''))
            val interesting = !repeatsParent && (actionable || text.isNotBlank() || desc.isNotBlank())
            var labelForChildren = parentLabel

            if (interesting) {
                if (out.size >= MAX_ELEMENTS) {
                    truncated = true
                } else {
                    val bounds = Rect().also { node.getBoundsInScreen(it) }
                    if (bounds.width() > 0 && bounds.height() > 0) {
                        val label = when {
                            node.isPassword -> "[hidden password field]"
                            secret -> "[hidden ${fieldKind(checkLabel)} field]"
                            else -> buildLabel(node, text, desc, hint)
                        }
                        // Short flags: every word here is read by the model on every step.
                        val flags = ArrayList<String>(6)
                        if (node.isClickable && !editable) flags += "tap"
                        if (node.isLongClickable) flags += "hold"
                        if (node.isScrollable) flags += "scroll"
                        if (node.isCheckable) flags += if (node.isChecked) "on" else "off"
                        if (node.isSelected) flags += "selected"
                        if (node.isFocused && editable) flags += "focused"
                        if (!node.isEnabled) flags += "disabled"
                        if ((node.isClickable || node.isLongClickable) && !secret) labelForChildren = label
                        out += UiElement(
                            id = nextId++,
                            role = roleOf(node),
                            label = label,
                            flags = flags,
                            bounds = bounds,
                            node = node,
                            editable = editable,
                            clickable = node.isClickable,
                            scrollable = node.isScrollable,
                            isPassword = node.isPassword,
                            isSecretField = secret,
                        )
                    }
                }
            }
            for (i in 0 until node.childCount) {
                val c = node.getChild(i) ?: continue
                visit(c, depth + 1, labelForChildren)
            }
        }
        visit(root, 0, "")

        return Screen(
            pkg = pkg,
            appLabel = appLabel,
            elements = out,
            rawText = raw.toString(),
            hasPasswordField = hasPassword,
            hasSecretField = hasSecret,
            hasEditable = hasEditable,
            keyboardVisible = keyboardVisible,
            width = screenW,
            height = screenH,
            truncated = truncated,
        )
    }

    private fun buildLabel(node: AccessibilityNodeInfo, text: String, desc: String, hint: String): String {
        val parts = LinkedHashSet<String>()
        if (text.isNotBlank()) parts += text.trim()
        if (desc.isNotBlank()) parts += desc.trim()
        if (node.isEditable && hint.isNotBlank() && hint.trim() != text.trim()) parts += "hint: ${hint.trim()}"
        // Clickable containers often have no text of their own: borrow the first child texts.
        if (parts.isEmpty() && (node.isClickable || node.isLongClickable)) {
            childText(node, parts, 0)
        }
        val joined = parts.joinToString(" | ").replace('\n', ' ').replace('"', '\'')
        val masked = SafetyGate.maskSecrets(joined)
        return if (masked.length > MAX_LABEL) masked.take(MAX_LABEL) + "…" else masked
    }

    private fun childText(node: AccessibilityNodeInfo, acc: MutableSet<String>, depth: Int) {
        if (depth > 3 || acc.size >= 3) return
        for (i in 0 until node.childCount) {
            val c = node.getChild(i) ?: continue
            if (c.isPassword || c.isEditable) continue // field contents are never borrowed as labels
            val t = c.text?.toString()?.trim().orEmpty().ifEmpty { c.contentDescription?.toString()?.trim().orEmpty() }
            if (t.isNotEmpty()) acc += t
            if (acc.size >= 3) return
            childText(c, acc, depth + 1)
        }
    }

    private fun roleOf(node: AccessibilityNodeInfo): String {
        val cls = node.className?.toString()?.substringAfterLast('.') ?: "View"
        return when {
            node.isEditable -> "TextField"
            cls.contains("Button", ignoreCase = true) -> "Button"
            cls.contains("Image", ignoreCase = true) && node.isClickable -> "ImageButton"
            cls.contains("Switch") -> "Switch"
            cls.contains("CheckBox") -> "CheckBox"
            cls.contains("RecyclerView") || cls.contains("ListView") || cls.contains("ScrollView") -> "List"
            cls.contains("Text") -> "Text"
            else -> cls.ifEmpty { "View" }
        }
    }

    private fun fieldKind(label: String): String {
        val l = label.lowercase()
        return when {
            "otp" in l || "code" in l || "one" in l -> "OTP/code"
            "pin" in l -> "PIN"
            "cvv" in l || "cvc" in l || "card" in l || "expiry" in l || "valid" in l -> "card"
            "aadha" in l || "pan" in l || "account" in l || "ifsc" in l -> "ID/bank"
            else -> "password"
        }
    }
}
