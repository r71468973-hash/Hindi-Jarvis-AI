package com.agentic91.hindijarvis.data

import android.content.Context
import com.agentic91.hindijarvis.AppLanguage

/**
 * Stores user preferences in private SharedPreferences.
 *
 * No provider API key is ever stored here. The app only knows the URL of YOUR backend.
 * The optional client token is a shared secret you choose for your backend; it is
 * entered by the user at runtime and is never bundled into the APK.
 */
class SettingsStore(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var backendUrl: String
        get() = prefs.getString(KEY_BACKEND_URL, "") ?: ""
        set(value) = prefs.edit().putString(KEY_BACKEND_URL, value).apply()

    var model: String
        get() = prefs.getString(KEY_MODEL, DEFAULT_MODEL) ?: DEFAULT_MODEL
        set(value) = prefs.edit().putString(KEY_MODEL, value).apply()

    var clientToken: String
        get() = prefs.getString(KEY_CLIENT_TOKEN, "") ?: ""
        set(value) = prefs.edit().putString(KEY_CLIENT_TOKEN, value).apply()

    var language: AppLanguage
        get() = AppLanguage.fromCode(prefs.getString(KEY_LANGUAGE, AppLanguage.HINDI.code))
        set(value) = prefs.edit().putString(KEY_LANGUAGE, value.code).apply()

    companion object {
        private const val PREFS_NAME = "hindi_jarvis_settings"
        private const val KEY_BACKEND_URL = "backend_url"
        private const val KEY_MODEL = "model"
        private const val KEY_CLIENT_TOKEN = "client_token"
        private const val KEY_LANGUAGE = "language"
        const val DEFAULT_MODEL = "gpt-4o-mini"
    }
}
