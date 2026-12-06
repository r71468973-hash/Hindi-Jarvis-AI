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
 * Speech-to-text wrapper. Offline first: the on-device recognizer is tried before anything else.
 * The platform (online) recognizer is used only as a fallback, decided by [SpeechPolicy].
 * Listeners are told which mode is running and when a fallback happens.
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
        /** The engine that is running now. Sent before each session starts and after a fallback. */
        fun onMode(mode: SpeechMode)
        /** The offline engine could not run, so the online engine is being used. */
        fun onFallback()
    }

    private var recognizer: SpeechRecognizer? = null
    private val main = Handler(Looper.getMainLooper())
    private var language: AppLanguage = AppLanguage.HINDI
    private var mode: SpeechMode = SpeechMode.ONLINE
    private var fellBack = false

    companion object {
        fun isAvailable(context: Context): Boolean =
            SpeechRecognizer.isRecognitionAvailable(context) || onDeviceAvailable(context)

        /** The mode a new session will start in on this device. */
        fun preferredMode(context: Context): SpeechMode =
            SpeechPolicy.initialMode(onDeviceAvailable(context), onlineAvailable(context)) ?: SpeechMode.ONLINE

        private fun onDeviceAvailable(context: Context): Boolean =
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                SpeechRecognizer.isOnDeviceRecognitionAvailable(context)

        private fun onlineAvailable(context: Context): Boolean =
            SpeechRecognizer.isRecognitionAvailable(context)
    }

    fun start(language: AppLanguage) {
        this.language = language
        fellBack = false
        val initial = SpeechPolicy.initialMode(onDeviceAvailable(context), onlineAvailable(context))
        if (initial == null) {
            listener.onError(SpeechError.UNAVAILABLE)
            listener.onStopped()
            return
        }
        launch(initial)
    }

    /** Creates the recognizer for [newMode], starts a session, and tells the listener. */
    private fun launch(newMode: SpeechMode) {
        mode = newMode
        listener.onMode(newMode)
        recognizer?.destroy()
        val rec = when (newMode) {
            SpeechMode.OFFLINE -> SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
            SpeechMode.ONLINE -> SpeechRecognizer.createSpeechRecognizer(context)
        }
        recognizer = rec
        rec.setRecognitionListener(callbacks)
        rec.startListening(buildIntent(language, preferOffline = newMode == SpeechMode.OFFLINE))
    }

    /** Offline engine failed. Start the online engine once, and tell the user why. */
    private fun fallBackOnline() {
        fellBack = true
        listener.onFallback()
        // Destroy and create on the main thread, outside the callback that reported the error.
        main.post { launch(SpeechMode.ONLINE) }
    }

    fun stop() {
        recognizer?.stopListening()
    }

    fun release() {
        recognizer?.destroy()
        recognizer = null
    }

    private fun buildIntent(language: AppLanguage, preferOffline: Boolean): Intent =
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
            val onlineOk = onlineAvailable(context)
            if (!fellBack && SpeechPolicy.nextAfterError(mode, mapped, onlineOk) == SpeechNext.FALL_BACK_ONLINE) {
                fallBackOnline()
                return
            }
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
