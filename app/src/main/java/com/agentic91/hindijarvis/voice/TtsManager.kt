package com.agentic91.hindijarvis.voice

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.agentic91.hindijarvis.AppLanguage
import java.util.Locale

/**
 * Text-to-speech using the device's installed voices.
 * Hindi is used when a Hindi voice is installed. Otherwise it falls back to English and
 * shows a notice telling the user how to install a Hindi voice.
 */
class TtsManager(
    context: Context,
    private val onSpeaking: (Boolean) -> Unit,
    private val onNotice: (String) -> Unit
) {
    private val main = Handler(Looper.getMainLooper())
    private var ready = false
    private var failed = false
    private var pending: Pair<String, AppLanguage>? = null

    private val engine: TextToSpeech = TextToSpeech(context.applicationContext) { status ->
        main.post { onInit(status) }
    }

    init {
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {
                main.post { onSpeaking(true) }
            }

            override fun onDone(utteranceId: String?) {
                main.post { onSpeaking(false) }
            }

            @Suppress("OVERRIDE_DEPRECATION")
            override fun onError(utteranceId: String?) {
                main.post { onSpeaking(false) }
            }
        })
    }

    fun speak(text: String, language: AppLanguage) {
        if (failed) {
            onNotice("TTS इंजन उपलब्ध नहीं है। Google Text-to-Speech इंस्टॉल करें। / Text-to-speech engine unavailable.")
            return
        }
        if (!ready) {
            pending = text to language
            return
        }
        speakNow(text, language)
    }

    fun stop() {
        engine.stop()
        onSpeaking(false)
    }

    fun shutdown() {
        engine.stop()
        engine.shutdown()
    }

    private fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            ready = true
            pending?.let { (text, language) -> speakNow(text, language) }
            pending = null
        } else {
            failed = true
            onNotice("TTS इंजन शुरू नहीं हुआ। / Text-to-speech engine failed to start.")
        }
    }

    private fun speakNow(text: String, language: AppLanguage) {
        var result = engine.setLanguage(if (language == AppLanguage.HINDI) Locale("hi", "IN") else Locale.US)
        if (result < TextToSpeech.LANG_AVAILABLE) {
            if (language == AppLanguage.HINDI) {
                onNotice(
                    "इस डिवाइस पर हिंदी आवाज़ नहीं है। Settings > Text-to-speech से Hindi voice डाउनलोड करें। " +
                        "फ़िलहाल अंग्रेज़ी आवाज़ में बोल रहा हूँ। / Hindi voice not installed; using English voice."
                )
                result = engine.setLanguage(Locale.US)
            }
            if (result < TextToSpeech.LANG_AVAILABLE) {
                onNotice("कोई आवाज़ उपलब्ध नहीं है। / No voice available on this device.")
                return
            }
        }
        engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, "jarvis-${System.nanoTime()}")
    }
}
