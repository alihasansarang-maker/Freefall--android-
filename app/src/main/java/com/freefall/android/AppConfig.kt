package com.freefall.android

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

data class AgentSettings(
    val provider: String, // "gemini" or "openrouter"
    val geminiApiKey: String,
    val openRouterApiKey: String,
    val smartModel: String,
    val fastModel: String,
    val voiceLanguage: String,
    val useFastDecider: Boolean,
    val dryRun: Boolean
) {
    fun activeApiKey(): String =
        if (provider == "openrouter") openRouterApiKey.trim() else geminiApiKey.trim()
}

object AppConfig {
    private const val PREFS_NAME = "freefall_secure_prefs"
    private const val FALLBACK_PREFS = "freefall_prefs_fallback"

    const val DEFAULT_GEMINI_SMART = "gemini-2.5-flash"
    const val DEFAULT_GEMINI_FAST = "gemini-2.0-flash-lite"
    const val DEFAULT_OR_SMART = "google/gemini-2.5-flash"
    const val DEFAULT_OR_FAST = "google/gemini-2.0-flash-lite-001"
    const val DEFAULT_VOICE_LANG = "en-IN"

    private fun prefs(context: Context): SharedPreferences {
        return try {
            val masterKey = MasterKey.Builder(context)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
            EncryptedSharedPreferences.create(
                context,
                PREFS_NAME,
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
        } catch (_: Throwable) {
            context.getSharedPreferences(FALLBACK_PREFS, Context.MODE_PRIVATE)
        }
    }

    fun load(context: Context): AgentSettings {
        val p = prefs(context)
        val provider = p.getString("provider", "gemini") ?: "gemini"
        val defaultSmart = if (provider == "openrouter") DEFAULT_OR_SMART else DEFAULT_GEMINI_SMART
        val defaultFast = if (provider == "openrouter") DEFAULT_OR_FAST else DEFAULT_GEMINI_FAST

        return AgentSettings(
            provider = provider,
            geminiApiKey = p.getString("gemini_key", "") ?: "",
            openRouterApiKey = p.getString("openrouter_key", "") ?: "",
            smartModel = p.getString("smart_model", defaultSmart)?.ifBlank { defaultSmart } ?: defaultSmart,
            fastModel = p.getString("fast_model", defaultFast)?.ifBlank { defaultFast } ?: defaultFast,
            voiceLanguage = p.getString("voice_lang", DEFAULT_VOICE_LANG)?.ifBlank { DEFAULT_VOICE_LANG } ?: DEFAULT_VOICE_LANG,
            useFastDecider = p.getBoolean("use_fast_decider", true),
            dryRun = p.getBoolean("dry_run", false)
        )
    }

    fun save(context: Context, settings: AgentSettings) {
        prefs(context).edit()
            .putString("provider", settings.provider)
            .putString("gemini_key", settings.geminiApiKey.trim())
            .putString("openrouter_key", settings.openRouterApiKey.trim())
            .putString("smart_model", settings.smartModel.trim())
            .putString("fast_model", settings.fastModel.trim())
            .putString("voice_lang", settings.voiceLanguage.trim().ifBlank { DEFAULT_VOICE_LANG })
            .putBoolean("use_fast_decider", settings.useFastDecider)
            .putBoolean("dry_run", settings.dryRun)
            .apply()
    }
}
