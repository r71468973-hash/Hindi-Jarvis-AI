package com.agentic91.hindijarvis.logic

import com.agentic91.hindijarvis.AppLanguage
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs

/**
 * Result of offline command processing.
 * handled=false means "not a local command": the caller may forward it to the AI backend.
 */
data class LocalResult(
    val handled: Boolean,
    val reply: String,
    val openPackage: String? = null
)

/**
 * Offline command handling. Everything here works without internet:
 * time, date, calculator, opening supported apps, and basic greetings (Hindi and English).
 */
object LocalCommandProcessor {

    private data class SupportedApp(
        val aliases: List<String>,
        val packageName: String,
        val nameEn: String
    )

    // Only these apps can be opened. Other installed apps are not accessed.
    private val supportedApps = listOf(
        SupportedApp(listOf("youtube", "यूट्यूब"), "com.google.android.youtube", "YouTube"),
        SupportedApp(listOf("whatsapp", "व्हाट्सएप", "व्हाट्सऐप"), "com.whatsapp", "WhatsApp"),
        SupportedApp(listOf("chrome", "क्रोम"), "com.android.chrome", "Chrome"),
        SupportedApp(listOf("maps", "google maps", "मैप्स", "नक्शा"), "com.google.android.apps.maps", "Google Maps"),
        SupportedApp(listOf("gmail", "जीमेल"), "com.google.android.gm", "Gmail"),
        SupportedApp(listOf("calculator", "कैलकुलेटर"), "com.google.android.calculator", "Calculator"),
        SupportedApp(listOf("settings", "सेटिंग", "सेटिंग्स"), "com.android.settings", "Settings")
    )

    private val openWords = setOf(
        "open", "launch", "start", "खोलो", "खोल", "खोलिए", "खोल दो", "चलाओ"
    )
    private val timeWords = setOf("time", "samay", "समय", "टाइम", "बजे", "baje")
    private val timePhrases = listOf("kitne baje", "कितने बजे", "time kya hai", "समय क्या है")
    private val dateWords = setOf("date", "tareekh", "tarikh", "तारीख", "दिनांक", "today")
    private val datePhrases = listOf("aaj kya", "आज क्या", "aaj ki tareekh", "आज की तारीख", "aaj kaun")
    private val greetWords = setOf("hello", "hi", "hey", "namaste", "नमस्ते", "नमस्कार", "हैलो", "हेलो")
    private val helpWords = setOf("help", "madad", "मदद")
    private val thanksWords = setOf("thanks", "thank", "shukriya", "धन्यवाद", "शुक्रिया")
    private val operatorHints = Regex("[+\\-*/^×÷]|\\bplus\\b|\\bminus\\b|\\binto\\b|\\bdivided\\b|\\btimes\\b|गुणा|बटा|जोड़|घटा|\\d\\s*x\\s*\\d")

    fun process(input: String, language: AppLanguage, now: ZonedDateTime): LocalResult {
        val text = input.lowercase().trim()
        if (text.isEmpty()) return LocalResult(false, "")
        val tokens = text.split(Regex("[\\s,?!.।]+")).filter { it.isNotEmpty() }.toSet()

        if (matches(text, tokens, dateWords, datePhrases)) {
            return LocalResult(true, dateReply(language, now))
        }
        if (matches(text, tokens, timeWords, timePhrases)) {
            return LocalResult(true, timeReply(language, now))
        }
        if (matches(text, tokens, openWords, emptyList())) {
            val app = supportedApps.firstOrNull { app -> app.aliases.any { text.contains(it) } }
            return if (app != null) {
                LocalResult(true, language.t("${app.nameEn} खोल रहा हूँ।", "Opening ${app.nameEn}."), app.packageName)
            } else {
                LocalResult(
                    true,
                    language.t(
                        "यह ऐप सपोर्टेड नहीं है। सपोर्टेड ऐप: ${supportedNames()}",
                        "That app is not supported. Supported apps: ${supportedNames()}"
                    )
                )
            }
        }
        if (matches(text, tokens, greetWords, emptyList())) {
            return LocalResult(true, language.t("नमस्ते! मैं आपकी कैसे मदद करूँ?", "Hello! How can I help you?"))
        }
        if (matches(text, tokens, helpWords, emptyList())) {
            return LocalResult(
                true,
                language.t(
                    "आप पूछ सकते हैं: समय, तारीख, गणना (जैसे 12 + 8), या ऐप खोलें (जैसे 'YouTube खोलो')। इंटरनेट होने पर मैं AI से भी बात कर सकता हूँ।",
                    "You can ask: time, date, calculations (like 12 + 8), or open an app (like 'open YouTube'). With internet I can also chat using AI."
                )
            )
        }
        if (matches(text, tokens, thanksWords, emptyList())) {
            return LocalResult(true, language.t("आपका स्वागत है!", "You're welcome!"))
        }
        if (operatorHints.containsMatchIn(text)) {
            val result = Calculator.evaluate(text)
            if (result != null) {
                return LocalResult(true, language.t("नतीजा: ${format(result)}", "Result: ${format(result)}"))
            }
        }
        return LocalResult(false, "")
    }

    private fun matches(text: String, tokens: Set<String>, words: Set<String>, phrases: List<String>): Boolean =
        words.any { tokens.contains(it) || (it.contains(' ') && text.contains(it)) } ||
            phrases.any { text.contains(it) }

    private fun supportedNames(): String = supportedApps.joinToString { it.nameEn }

    private fun dateReply(language: AppLanguage, now: ZonedDateTime): String {
        return if (language == AppLanguage.HINDI) {
            "आज ${now.format(DateTimeFormatter.ofPattern("EEEE, d MMMM yyyy", Locale("hi", "IN")))} है।"
        } else {
            "Today is ${now.format(DateTimeFormatter.ofPattern("EEEE, d MMMM yyyy", Locale.ENGLISH))}."
        }
    }

    private fun timeReply(language: AppLanguage, now: ZonedDateTime): String {
        val hour12 = if (now.hour % 12 == 0) 12 else now.hour % 12
        val minute = "%02d".format(now.minute)
        return if (language == AppLanguage.HINDI) {
            val part = when (now.hour) {
                in 5..11 -> "सुबह"
                in 12..16 -> "दोपहर"
                in 17..19 -> "शाम"
                else -> "रात"
            }
            "अभी $hour12:$minute बजे ($part) हैं।"
        } else {
            val ampm = if (now.hour < 12) "AM" else "PM"
            "It is $hour12:$minute $ampm."
        }
    }

    private fun format(value: Double): String {
        if (value % 1.0 == 0.0 && abs(value) < 1e15) return value.toLong().toString()
        return String.format(Locale.US, "%.6f", value).trimEnd('0').trimEnd('.')
    }
}
