package com.agentic91.hindijarvis

/** UI and voice language. Hindi is the default. */
enum class AppLanguage(val code: String) {
    HINDI("hi"),
    ENGLISH("en");

    /** Picks the Hindi or English text depending on the active language. */
    fun t(hi: String, en: String): String = if (this == HINDI) hi else en

    companion object {
        fun fromCode(code: String?): AppLanguage = entries.firstOrNull { it.code == code } ?: HINDI
    }
}
