package com.dev129.phoneagent

import android.content.Context

/** User settings. API keys go through SecureStore; everything else is plain prefs. */
class Settings(context: Context) {

    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val secure = SecureStore(context)

    /** "claude", "gemini" or "local" (model running on this phone). */
    var provider: String
        get() = prefs.getString("provider", PROVIDER_GEMINI) ?: PROVIDER_GEMINI
        set(v) = prefs.edit().putString("provider", if (v in PROVIDERS) v else PROVIDER_CLAUDE).apply()

    val isGemini: Boolean get() = provider == PROVIDER_GEMINI
    val isLocal: Boolean get() = provider == PROVIDER_LOCAL
    val isClaude: Boolean get() = provider == PROVIDER_CLAUDE
    val providerName: String get() = when (provider) { PROVIDER_GEMINI -> "Gemini"; PROVIDER_LOCAL -> "on-device model"; else -> "Claude" }

    /** Which on-device model (LocalModels id, or "custom"). */
    var localModelId: String
        get() = prefs.getString("local_model_id", LocalModels.DEFAULT_ID) ?: LocalModels.DEFAULT_ID
        set(v) = prefs.edit().putString("local_model_id", v).apply()

    /** Hugging Face repo for a custom model, e.g. "Qwen/Qwen3-4B-GGUF". */
    var localCustomRepo: String
        get() = prefs.getString("local_custom_repo", "") ?: ""
        set(v) = prefs.edit().putString("local_custom_repo", v.trim()).apply()

    /** Downloaded model file, or null. */
    var localModelPath: String?
        get() = prefs.getString("local_model_path", null)?.takeIf { java.io.File(it).isFile }
        set(v) = prefs.edit().putString("local_model_path", v).apply()

    /** Allow the model download on mobile data (off = Wi-Fi only). */
    var localAllowMobileData: Boolean
        get() = prefs.getBoolean("local_mobile_data", false)
        set(v) = prefs.edit().putBoolean("local_mobile_data", v).apply()

    /** Key for the selected provider. Each provider keeps its own key. */
    var apiKey: String?
        get() = secure.get(keyName())
        set(v) = secure.put(keyName(), v?.trim())

    /** For the on-device model: true once a model is downloaded (no key needed). */
    val hasApiKey: Boolean get() = if (isLocal) localModelPath != null else secure.has(keyName())

    /** Model for the selected provider. */
    var model: String
        get() = prefs.getString(modelPref(), defaultModel()) ?: defaultModel()
        set(v) = prefs.edit().putString(modelPref(), v.trim().ifEmpty { defaultModel() }).apply()

    /** low | medium | high | xhigh | max (Gemini maps these to its thinking levels). */
    var effort: String
        get() = prefs.getString("effort", "low") ?: "low"
        set(v) = prefs.edit().putString("effort", v).apply()

    var sendScreenshots: Boolean
        get() = prefs.getBoolean("screenshots", false)
        set(v) = prefs.edit().putBoolean("screenshots", v).apply()

    var maxSteps: Int
        get() = prefs.getInt("max_steps", 40)
        set(v) = prefs.edit().putInt("max_steps", v.coerceIn(5, 150)).apply()

    /** Turn accessibility off by itself when an app that blocks it (like IRCTC) opens. */
    var autoOffForBlockers: Boolean
        get() = prefs.getBoolean("auto_off_blockers", true)
        set(v) = prefs.edit().putBoolean("auto_off_blockers", v).apply()

    /** Extra package names (comma separated) that block accessibility. */
    var extraBlockers: String
        get() = prefs.getString("extra_blockers", "") ?: ""
        set(v) = prefs.edit().putString("extra_blockers", v.trim()).apply()

    val extraBlockerSet: Set<String> get() = Blockers.parseExtra(extraBlockers)

    private fun keyName() = if (isGemini) KEY_GEMINI else KEY_CLAUDE
    private fun modelPref() = if (isGemini) "gemini_model" else "model"
    fun defaultModel() = if (isGemini) DEFAULT_GEMINI_MODEL else DEFAULT_MODEL

    companion object {
        const val PROVIDER_CLAUDE = "claude"
        const val PROVIDER_GEMINI = "gemini"
        const val PROVIDER_LOCAL = "local"
        val PROVIDERS = listOf(PROVIDER_CLAUDE, PROVIDER_GEMINI, PROVIDER_LOCAL)
        const val DEFAULT_MODEL = "claude-opus-5-5"
        /** On the Gemini API free tier (checked on Google's pricing page, Dec 2026). */
        const val DEFAULT_GEMINI_MODEL = "gemini-3.8-flash"
        val EFFORTS = listOf("low", "medium", "high", "xhigh", "max")
        private const val KEY_CLAUDE = "anthropic_api_key"
        private const val KEY_GEMINI = "gemini_api_key"
    }
}
