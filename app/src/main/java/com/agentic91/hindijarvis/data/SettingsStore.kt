package com.agentic91.hindijarvis.data

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKeys
import com.agentic91.hindijarvis.AppLanguage

/**
 * Settings are stored in EncryptedSharedPreferences (AES-256 keys held in the Android Keystore).
 * The backend access token is a secret, so it lives only in this encrypted store.
 *
 * No AI provider API key is ever stored on the device. The app only knows the URL of YOUR
 * backend and the access token that backend checks.
 */
class SettingsStore(context: Context) {

    private val prefs: SharedPreferences = openSecurePrefs(context)

    var backendUrl: String
        get() = prefs.getString(KEY_BACKEND_URL, DEFAULT_BACKEND_URL) ?: DEFAULT_BACKEND_URL
        set(value) = prefs.edit().putString(KEY_BACKEND_URL, value).apply()

    var model: String
        get() = prefs.getString(KEY_MODEL, DEFAULT_MODEL)?.takeIf { it in SUPPORTED_MODELS } ?: DEFAULT_MODEL
        set(value) = prefs.edit().putString(KEY_MODEL, value).apply()

    var clientToken: String
        get() = prefs.getString(KEY_CLIENT_TOKEN, "") ?: ""
        set(value) = prefs.edit().putString(KEY_CLIENT_TOKEN, value).apply()

    var language: AppLanguage
        get() = AppLanguage.fromCode(prefs.getString(KEY_LANGUAGE, AppLanguage.HINDI.code))
        set(value) = prefs.edit().putString(KEY_LANGUAGE, value.code).apply()

    /** Fish Audio voice ID chosen by the user. Empty means "server default". Not a secret. */
    var voiceId: String
        get() = prefs.getString(KEY_VOICE_ID, "") ?: ""
        set(value) = prefs.edit().putString(KEY_VOICE_ID, value).apply()

    /** "fish" = backend Fish Audio voice (default). "device" = phone's built-in TTS only. */
    var speechEngine: String
        get() = prefs.getString(KEY_SPEECH_ENGINE, SPEECH_FISH)?.takeIf { it in SPEECH_ENGINES } ?: SPEECH_FISH
        set(value) = prefs.edit().putString(KEY_SPEECH_ENGINE, value).apply()

    companion object {
        /** Public URL of the deployed Cloudflare Worker. Not a secret. */
        const val DEFAULT_BACKEND_URL = "https://hindi-jarvis-ai.r71468973.workers.dev"
        /** "auto" = the server tries Groq, then OpenAI, then Gemini. */
        const val DEFAULT_MODEL = "auto"
        val SUPPORTED_MODELS = listOf("auto", "llama-3.3-70b-versatile", "gpt-4o-mini", "gemini-2.5-flash")

        const val SPEECH_FISH = "fish"
        const val SPEECH_DEVICE = "device"
        val SPEECH_ENGINES = listOf(SPEECH_FISH, SPEECH_DEVICE)

        private const val SECURE_PREFS = "hindi_jarvis_secure"
        private const val LEGACY_PREFS = "hindi_jarvis_settings"
        private const val KEY_BACKEND_URL = "backend_url"
        private const val KEY_MODEL = "model"
        private const val KEY_CLIENT_TOKEN = "client_token"
        private const val KEY_LANGUAGE = "language"
        private const val KEY_VOICE_ID = "voice_id"
        private const val KEY_SPEECH_ENGINE = "speech_engine"

        private fun createSecure(context: Context): SharedPreferences {
            // security-crypto 1.0.0 API: the master key is referenced by alias (kept in the Android Keystore).
            val masterKeyAlias = MasterKeys.getOrCreate(MasterKeys.AES256_GCM_SPEC)
            return EncryptedSharedPreferences.create(
                SECURE_PREFS,
                masterKeyAlias,
                context,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
        }

        private fun openSecurePrefs(context: Context): SharedPreferences {
            val secure = try {
                createSecure(context)
            } catch (e: Exception) {
                // The Keystore entry can become unusable (for example after a restore).
                // Reset the encrypted file and create it again. The user re-enters the token.
                context.deleteSharedPreferences(SECURE_PREFS)
                createSecure(context)
            }
            migrateLegacy(context, secure)
            return secure
        }

        /** Moves values from the old plain-text store into the encrypted store, then deletes the old file. */
        private fun migrateLegacy(context: Context, secure: SharedPreferences) {
            val legacy = context.getSharedPreferences(LEGACY_PREFS, Context.MODE_PRIVATE)
            if (legacy.all.isEmpty()) return
            val editor = secure.edit()
            for (key in listOf(KEY_BACKEND_URL, KEY_MODEL, KEY_CLIENT_TOKEN, KEY_LANGUAGE)) {
                val value = legacy.getString(key, null)
                if (value != null && !secure.contains(key)) editor.putString(key, value)
            }
            editor.apply()
            context.deleteSharedPreferences(LEGACY_PREFS)
        }
    }
}
