package com.agentic91.hindijarvis.voice

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import com.agentic91.hindijarvis.AppLanguage

enum class SpeechError {
    UNAVAILABLE, NO_MATCH, TIMEOUT, NETWORK, PERMISSION, LANGUAGE, BUSY, OTHER
}

/**
 * Speech-to-text wrapper. Uses the platform's online recognizer first (Hindi and English),
 * which needs no offline language pack. The on-device recognizer is used only when the
 * platform recognizer is not available, and that case needs the offline pack.
 *
 * Must be used from the main thread: SpeechRecognizer requires it.
 */
class SpeechInput(private val context: Context, private val listener: Listener) {

    interface Listener {
        fun onStarted()
        fun onLevel(level: Float)
        fun onPartial(text: String)
        fun onResult(text: String)
        fun onError(error: SpeechError)
        fun onStopped()
    }

    private var recognizer: SpeechRecognizer? = null
    private val main = Handler(Looper.getMainLooper())
    private var language: AppLanguage = AppLanguage.HINDI
    // Online recognition first. Offline language packs are optional and used only as a fallback.
    private var preferOffline = false
    private var retriedOnline = false

    companion object {
        fun isAvailable(context: Context): Boolean =
            SpeechRecognizer.isRecognitionAvailable(context) || onDeviceAvailable(context)

        private fun onDeviceAvailable(context: Context): Boolean =
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
    }

    fun start(language: AppLanguage) {
        this.language = language
        preferOffline = false
        retriedOnline = false
        val rec = recognizer ?: createRecognizer()?.also { recognizer = it } ?: run {
            listener.onError(SpeechError.UNAVAILABLE)
            listener.onStopped()
            return
        }
        rec.setRecognitionListener(callbacks)
        rec.startListening(buildIntent(language))
    }

    /**
     * The on-device pack for this language is missing. Try once with the platform (online)
     * recognizer. Returns false if that recognizer is not available on this device.
     */
    private fun retryOnline(): Boolean {
        if (!SpeechRecognizer.isRecognitionAvailable(context)) return false
        preferOffline = false
        retriedOnline = true
        main.post {
            recognizer?.destroy()
            val online = SpeechRecognizer.createSpeechRecognizer(context)
            recognizer = online
            online.setRecognitionListener(callbacks)
            online.startListening(buildIntent(language))
        }
        return true
    }

    fun stop() {
        recognizer?.stopListening()
    }

    fun release() {
        recognizer?.destroy()
        recognizer = null
    }

    private fun createRecognizer(): SpeechRecognizer? {
        return when {
            SpeechRecognizer.isRecognitionAvailable(context) -> SpeechRecognizer.createSpeechRecognizer(context)
            onDeviceAvailable(context) -> {
                preferOffline = true
                SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
            }
            else -> null
        }
    }

    private fun buildIntent(language: AppLanguage): Intent =
        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, if (language == AppLanguage.HINDI) "hi-IN" else "en-IN")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, preferOffline)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
        }

    private val callbacks = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) = listener.onStarted()

        override fun onBeginningOfSpeech() = Unit

        override fun onRmsChanged(rmsdB: Float) {
            // Typical range is about -2 dB (silence) to 10 dB (loud speech).
            listener.onLevel(((rmsdB + 2f) / 12f).coerceIn(0f, 1f))
        }

        override fun onBufferReceived(buffer: ByteArray?) = Unit

        override fun onEndOfSpeech() = Unit

        override fun onError(error: Int) {
            val mapped = mapError(error)
            // Missing offline language pack: retry once online instead of showing an error.
            if (mapped == SpeechError.LANGUAGE && preferOffline && !retriedOnline && retryOnline()) return
            listener.onError(mapped)
            listener.onStopped()
        }

        override fun onResults(results: Bundle?) {
            val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
            if (text.isNullOrBlank()) {
                listener.onError(SpeechError.NO_MATCH)
            } else {
                listener.onResult(text)
            }
            listener.onStopped()
        }

        override fun onPartialResults(partialResults: Bundle?) {
            val text = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
            if (!text.isNullOrBlank()) listener.onPartial(text)
        }

        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }

    private fun mapError(code: Int): SpeechError = when (code) {
        SpeechRecognizer.ERROR_NO_MATCH -> SpeechError.NO_MATCH
        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> SpeechError.TIMEOUT
        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> SpeechError.NETWORK
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> SpeechError.PERMISSION
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> SpeechError.BUSY
        // 12 = ERROR_LANGUAGE_NOT_SUPPORTED, 13 = ERROR_LANGUAGE_UNAVAILABLE (API 33+ constants).
        12, 13 -> SpeechError.LANGUAGE
        else -> SpeechError.OTHER
    }
}
