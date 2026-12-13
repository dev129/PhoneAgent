package com.dev129.phoneagent

/** Greetings and thanks are chat, not phone tasks: they get an instant answer without the model or the phone. */
object SmallTalk {
    private val GREETING = Regex(
        "^(hi+|hello+|hey+|hii+|helo|namaste|namaskar|yo|sup|good (morning|afternoon|evening|night)|gm|gn)" +
            "( (there|bro|bhai|buddy|phoneagent|agent))?[\\s!.?]*$", RegexOption.IGNORE_CASE)
    private val THANKS = Regex(
        "^(thanks?( you)?|thank u|thx|ty|shukriya|dhanyavaad|ok+|okay|cool|nice|great|done|accha|achha|theek hai|thik hai)" +
            "( (bro|bhai|buddy))?[\\s!.]*$", RegexOption.IGNORE_CASE)

    /** A canned answer for pure greetings and thanks, or null when the message may be a real task. */
    fun reply(text: String): String? {
        val t = text.trim().replace(Regex("\\s+"), " ")
        return when {
            GREETING.matches(t) -> "Hi! Bolo kya karna hai. Jaise: \"YouTube kholo aur lofi chalao\" ya \"WhatsApp pe Mom ko msg karo ki late hoga\"."
            THANKS.matches(t) -> "Theek hai. Aur kuch karna ho to bolo."
            else -> null
        }
    }
}
