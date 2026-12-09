package com.claudejarvis.app

import android.content.Context

/** All user settings, stored only on this phone. */
class Prefs(context: Context) {
    private val sp = context.applicationContext.getSharedPreferences("jarvis", Context.MODE_PRIVATE)

    var anthropicKey: String
        get() = sp.getString("anthropic_key", "") ?: ""
        set(v) = sp.edit().putString("anthropic_key", v.trim()).apply()

    var picovoiceKey: String
        get() = sp.getString("picovoice_key", "") ?: ""
        set(v) = sp.edit().putString("picovoice_key", v.trim()).apply()

    var wakeWord: String
        get() = sp.getString("wake_word", "JARVIS") ?: "JARVIS"
        set(v) = sp.edit().putString("wake_word", v).apply()

    var language: String
        get() = sp.getString("language", "en-IN") ?: "en-IN"
        set(v) = sp.edit().putString("language", v).apply()

    var model: String
        get() = sp.getString("model", MODELS[0].second) ?: MODELS[0].second
        set(v) = sp.edit().putString("model", v).apply()

    var sensitivity: Float
        get() = sp.getFloat("sensitivity", 0.6f)
        set(v) = sp.edit().putFloat("sensitivity", v).apply()

    var webSearch: Boolean
        get() = sp.getBoolean("web_search", true)
        set(v) = sp.edit().putBoolean("web_search", v).apply()

    var followUp: Boolean
        get() = sp.getBoolean("follow_up", true)
        set(v) = sp.edit().putBoolean("follow_up", v).apply()

    var speechRate: Float
        get() = sp.getFloat("speech_rate", 1.05f)
        set(v) = sp.edit().putFloat("speech_rate", v).apply()

    companion object {
        /** Label to BCP-47 tag. Used for speech recognition, the voice, and Claude's reply language. */
        val LANGUAGES = listOf(
            "English (India) / Hinglish" to "en-IN",
            "English (US)" to "en-US",
            "English (UK)" to "en-GB",
            "हिन्दी Hindi" to "hi-IN",
            "বাংলা Bengali" to "bn-IN",
            "मराठी Marathi" to "mr-IN",
            "தமிழ் Tamil" to "ta-IN",
            "తెలుగు Telugu" to "te-IN",
            "ગુજરાતી Gujarati" to "gu-IN",
            "ಕನ್ನಡ Kannada" to "kn-IN",
            "മലയാളം Malayalam" to "ml-IN",
            "ਪੰਜਾਬੀ Punjabi" to "pa-IN",
            "اردو Urdu" to "ur-IN",
            "Español" to "es-ES",
            "Français" to "fr-FR",
            "Deutsch" to "de-DE",
            "Português (Brasil)" to "pt-BR",
            "Italiano" to "it-IT",
            "العربية Arabic" to "ar-SA",
            "Русский" to "ru-RU",
            "日本語 Japanese" to "ja-JP",
            "한국어 Korean" to "ko-KR",
            "中文 Chinese" to "zh-CN",
            "Bahasa Indonesia" to "id-ID",
        )

        val MODELS = listOf(
            "Claude Haiku 5.5 (fastest)" to "claude-haiku-5-5",
            "Claude Sonnet 5.5 (smarter)" to "claude-sonnet-5-5",
            "Claude Opus 5.5 (smartest, slower)" to "claude-opus-5-5",
        )

        /** Built-in Porcupine wake words (no training needed). */
        val WAKE_WORDS = listOf(
            "Jarvis" to "JARVIS",
            "Computer" to "COMPUTER",
            "Bumblebee" to "BUMBLEBEE",
            "Terminator" to "TERMINATOR",
            "Picovoice" to "PICOVOICE",
        )

        val SENSITIVITIES = listOf(
            "Normal" to 0.6f,
            "High (hears you from farther, more false wakes)" to 0.8f,
            "Low (fewer false wakes)" to 0.4f,
        )

        fun languageLabel(tag: String): String =
            LANGUAGES.firstOrNull { it.second == tag }?.first ?: tag
    }
}
