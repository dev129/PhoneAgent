package com.dev129.phoneagent

import android.text.InputType

/**
 * The safety layer. Everything the model sees goes through [maskSecrets] and [classify];
 * every action the model asks for goes through [checkType] / [confirmationFor].
 * None of this depends on the model following instructions.
 */
object SafetyGate {

    enum class Level { SAFE, SOFT, HARD }

    /** SOFT = wording looks like payment/login; you may override. HARD = never sent, no override. */
    data class Verdict(val level: Level, val category: String, val reason: String) {
        val sensitive: Boolean get() = level != Level.SAFE
    }

    // ---- 1. Apps that are always hand-off (banking, UPI, wallets, brokers, password managers) ----

    private val HARD_PACKAGES = setOf(
        // UPI / wallets / cards
        "com.phonepe.app", "net.one97.paytm", "com.google.android.apps.nbu.paisa.user",
        "in.org.npci.upiapp", "com.mobikwik_new", "com.freecharge.android",
        "com.dreamplug.androidapp", "money.super.payments", "com.google.android.apps.walletnfcrel",
        "com.enstage.wibmo.hdfc",
        // banks
        "com.sbi.lotusintouch", "com.sbi.SBIFreedomPlus", "com.sbi.upi", "com.csam.icici.bank.imobile",
        "com.snapwork.hdfc", "com.axis.mobile", "com.msf.kbank.mobile", "com.bankofbaroda.mconnect",
        "com.canarabank.mobility", "com.infrasofttech.indianbank", "com.idbibank.abhay_card",
        "com.fedmobile", "com.rblbank.mobank", "com.kotak811mobilebankingapp",
        // investing
        "com.zerodha.kite3", "com.nextbillion.groww", "com.upstox.pro", "com.angelbroking.angelwealth",
        // password managers / authenticators
        "com.x8bit.bitwarden", "com.onepassword.android", "com.lastpass.lpandroid",
        "com.google.android.apps.authenticator2", "com.azure.authenticator", "com.authy.authy",
        // this app itself (its settings hold the API key)
        "com.dev129.phoneagent",
    )

    private val HARD_PACKAGE_WORDS = listOf("bank", "upi", "wallet", "pay", "broking", "trading")

    fun isHardPackage(pkg: String): Boolean {
        if (pkg in HARD_PACKAGES) return true
        return pkg.lowercase().split('.').any { seg -> HARD_PACKAGE_WORDS.any { seg.contains(it) } }
    }

    // ---- 2. Secret input fields (by hint / id / label / input type) ----

    private val SECRET_FIELD = Regex(
        "(otp|one.?time|\\bpin\\b|mpin|m-pin|upi.?pin|passcode|password|passwd|pass.?word|" +
            "cvv|cvc|card.?(number|no)|expiry|valid.?(thru|till)|aadha+r|\\bpan\\b|" +
            "account.?(number|no)|ifsc|security.?code|verification.?code|secret|" +
            "ओटीपी|पिन|पासवर्ड)",
        RegexOption.IGNORE_CASE
    )

    fun isSecretField(isPassword: Boolean, editable: Boolean, inputType: Int, labelForCheck: String): Boolean {
        if (isPassword) return true
        if (!editable) return false
        val variation = inputType and InputType.TYPE_MASK_VARIATION
        val cls = inputType and InputType.TYPE_MASK_CLASS
        if (cls == InputType.TYPE_CLASS_TEXT && (
                variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                    variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
                    variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD)
        ) return true
        if (cls == InputType.TYPE_CLASS_NUMBER && variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD) return true
        return SECRET_FIELD.containsMatchIn(labelForCheck)
    }

    // ---- 3. Masking secret-looking text anywhere on screen ----

    private val CARD_LIKE = Regex("\\b(?:\\d[ -]?){12,18}\\d\\b")          // 13-19 digits
    private val AADHAAR_LIKE = Regex("\\b\\d{4}[ -]?\\d{4}[ -]?\\d{4}\\b")   // 12 digits
    private val CODE_CONTEXT = Regex("(otp|code|pin|verification|passcode|ओटीपी)", RegexOption.IGNORE_CASE)
    private val SHORT_CODE = Regex("\\b\\d{4,8}\\b")

    /** Text that mentions a code AND contains a 4-8 digit number (an OTP notification, for example). */
    fun looksLikeCodeText(text: String): Boolean =
        CODE_CONTEXT.containsMatchIn(text) && SHORT_CODE.containsMatchIn(text)

    fun maskSecrets(text: String): String {
        var t = CARD_LIKE.replace(text, "[number hidden]")
        t = AADHAAR_LIKE.replace(t, "[number hidden]")
        if (CODE_CONTEXT.containsMatchIn(t)) t = SHORT_CODE.replace(t, "••••")
        return t
    }

    // ---- 4. Screen classification ----

    private val PAYMENT_WORDS = Regex(
        "(enter (your )?(upi )?pin|upi pin|\\bcvv\\b|card number|saved cards|net ?banking|" +
            "choose (a )?payment|select (a )?payment|payment (method|option)s?|pay ₹|pay rs|pay inr|" +
            "proceed to pay|pay now|pay securely|complete payment|make payment|" +
            "भुगतान|पेमेंट)",
        RegexOption.IGNORE_CASE
    )
    private val LOGIN_WORDS = Regex(
        "(sign in|log ?in|enter (the )?otp|verify otp|enter (the )?code|verification code|" +
            "forgot password|mobile number to continue|लॉग ?इन)",
        RegexOption.IGNORE_CASE
    )

    fun classify(screen: Screen): Verdict {
        if (isHardPackage(screen.pkg)) {
            return Verdict(Level.HARD, "money/secure app", "${screen.appLabel} is a banking/payment/password app")
        }
        if (screen.secureWindow) {
            return Verdict(Level.HARD, "secure screen", "${screen.appLabel} blocks screen capture on this screen")
        }
        if (screen.hasPasswordField) {
            return Verdict(Level.HARD, "login", "password field on screen")
        }
        if (screen.hasSecretField) {
            return Verdict(Level.HARD, "secret field", "OTP / PIN / card field on screen")
        }
        if (PAYMENT_WORDS.containsMatchIn(screen.rawText)) {
            return Verdict(Level.SOFT, "payment", "payment screen in ${screen.appLabel}")
        }
        if (screen.hasEditable && LOGIN_WORDS.containsMatchIn(screen.rawText)) {
            return Verdict(Level.SOFT, "login", "login screen in ${screen.appLabel}")
        }
        return Verdict(Level.SAFE, "", "")
    }

    // ---- 5. Action checks ----

    /** Returns an error message if the agent must not type into this element, else null. */
    fun checkType(el: UiElement): String? = when {
        el.isPassword || el.isSecretField ->
            "Refused: element ${el.id} is a password/OTP/PIN/card field. The user types these themselves. Use handoff_to_user."
        !el.editable -> "Element ${el.id} is not a text field."
        else -> null
    }

    private val FINAL_ACTION = Regex(
        "(\\bpay\\b|place order|order now|buy now|\\bbuy\\b|\\bbook\\b|book now|confirm|\\bsend\\b|" +
            "\\bsubmit\\b|\\bdelete\\b|\\bremove\\b|\\bpost\\b|transfer|checkout|check out|subscribe|" +
            "purchase|\\bcall\\b|\\baccept\\b|\\bagree\\b|publish|uninstall|sign out|log ?out|cancel (order|booking|ride|subscription)|" +
            "भेजें|भुगतान करें|बुक करें)",
        RegexOption.IGNORE_CASE
    )

    /** If tapping [label] is a final action (pay/send/book/delete...), returns the matched words; else null. */
    fun confirmationFor(label: String): String? =
        FINAL_ACTION.find(label)?.value?.trim()
}
