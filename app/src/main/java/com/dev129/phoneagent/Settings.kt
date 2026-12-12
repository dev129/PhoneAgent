package com.dev129.phoneagent

import android.content.Context

/**
 * User settings (plain prefs). Since 0.5.0 PhoneAgent runs only on the model on this phone:
 * there are no API providers and no API keys.
 */
class Settings(context: Context) {

    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    init { forgetOldApiKeys(context) }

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

    /** True once a model is downloaded and the agent can run. */
    val modelReady: Boolean get() = localModelPath != null

    /** Allow the model download on mobile data (off = Wi-Fi only). */
    var localAllowMobileData: Boolean
        get() = prefs.getBoolean("local_mobile_data", false)
        set(v) = prefs.edit().putBoolean("local_mobile_data", v).apply()

    var maxSteps: Int
        get() = prefs.getInt("max_steps_v5", DEFAULT_MAX_STEPS)
        set(v) = prefs.edit().putInt("max_steps_v5", v.coerceIn(5, 100)).apply()

    /** Turn accessibility off by itself when an app that blocks it (like IRCTC) opens. */
    var autoOffForBlockers: Boolean
        get() = prefs.getBoolean("auto_off_blockers", true)
        set(v) = prefs.edit().putBoolean("auto_off_blockers", v).apply()

    /** Extra package names (comma separated) that block accessibility. */
    var extraBlockers: String
        get() = prefs.getString("extra_blockers", "") ?: ""
        set(v) = prefs.edit().putString("extra_blockers", v.trim()).apply()

    val extraBlockerSet: Set<String> get() = Blockers.parseExtra(extraBlockers)

    /**
     * Versions up to 0.4.0 could store a Claude or Gemini API key. Delete it, its encryption key
     * in Android Keystore and the old provider settings, so nothing of it stays on the phone.
     */
    private fun forgetOldApiKeys(context: Context) {
        if (prefs.getBoolean("api_keys_forgotten", false)) return
        context.getSharedPreferences("secure_store", Context.MODE_PRIVATE).edit().clear().apply()
        try {
            val ks = java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            if (ks.containsAlias(OLD_KEY_ALIAS)) ks.deleteEntry(OLD_KEY_ALIAS)
        } catch (_: Exception) { /* nothing stored, or keystore unavailable */ }
        prefs.edit().remove("provider").remove("model").remove("gemini_model").remove("effort")
            .remove("screenshots").remove("max_steps").putBoolean("api_keys_forgotten", true).apply()
    }

    companion object {
        /** Small models drift on long tasks, so the default limit is lower than the cloud versions had. */
        const val DEFAULT_MAX_STEPS = 25
        private const val OLD_KEY_ALIAS = "phoneagent_master"
    }
}
