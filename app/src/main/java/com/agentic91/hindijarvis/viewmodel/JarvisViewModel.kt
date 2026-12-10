package com.agentic91.hindijarvis.viewmodel

import android.app.Application
import android.content.Intent
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.agentic91.hindijarvis.AppLanguage
import com.agentic91.hindijarvis.data.ChatMessage
import com.agentic91.hindijarvis.data.Role
import com.agentic91.hindijarvis.data.SettingsStore
import com.agentic91.hindijarvis.logic.LocalCommandProcessor
import com.agentic91.hindijarvis.net.JarvisApiClient
import com.agentic91.hindijarvis.net.JarvisApiException
import com.agentic91.hindijarvis.net.isOnline
import com.agentic91.hindijarvis.voice.RemotePlayer
import com.agentic91.hindijarvis.voice.SpeechError
import com.agentic91.hindijarvis.voice.SpeechInput
import com.agentic91.hindijarvis.voice.TtsManager
import java.time.ZonedDateTime
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Result of the last check against the Cloudflare backend (GET /health and GET /api/models). */
enum class BackendState { UNKNOWN, CHECKING, CONNECTED, FAILED }

data class JarvisUiState(
    val language: AppLanguage = AppLanguage.HINDI,
    val listening: Boolean = false,
    val speaking: Boolean = false,
    val thinking: Boolean = false,
    val level: Float = 0f,
    val partial: String = "",
    val online: Boolean = false,
    val speechAvailable: Boolean = false,
    val micGranted: Boolean = false,
    val backendUrl: String = "",
    val model: String = SettingsStore.DEFAULT_MODEL,
    val clientToken: String = "",
    val notice: String? = null,
    val backendState: BackendState = BackendState.UNKNOWN,
    val backendMessage: String = "",
    val availableModels: List<String> = SettingsStore.SUPPORTED_MODELS,
    val voices: List<String> = emptyList(),
    val speechEngine: String = SettingsStore.SPEECH_FISH,
    val voiceId: String = ""
)

class JarvisViewModel(application: Application) : AndroidViewModel(application) {

    private val settings = SettingsStore(application)
    private val api = JarvisApiClient()

    private val _state = MutableStateFlow(
        JarvisUiState(
            language = settings.language,
            online = isOnline(application),
            speechAvailable = SpeechInput.isAvailable(application),
            backendUrl = settings.backendUrl,
            model = settings.model,
            clientToken = settings.clientToken,
            speechEngine = settings.speechEngine,
            voiceId = settings.voiceId
        )
    )
    val state: StateFlow<JarvisUiState> = _state.asStateFlow()

    private val _messages = MutableStateFlow(listOf(welcomeMessage(settings.language)))
    val messages: StateFlow<List<ChatMessage>> = _messages.asStateFlow()

    private var aiJob: Job? = null
    private var speakJob: Job? = null
    /** Set when the server voice cannot work in this session. Device voice is used instead. */
    private var serverVoiceDisabled = false

    // Always-listening: the mic restarts by itself while the app is open, unless Jarvis is speaking or busy.
    /** False only after the user taps the mic button to stop it. */
    private var autoListen = true
    /** True while the app is in the foreground (Android blocks mic use from background apps). */
    private var foreground = false
    private var lastSpeechError: SpeechError? = null

    private val speech = SpeechInput(application, object : SpeechInput.Listener {
        override fun onStarted() {
            // Barge-in: when the user starts a new turn, Jarvis stops speaking at once.
            stopSpeaking()
            lastSpeechError = null
            _state.update { it.copy(listening = true, partial = "", notice = null) }
        }

        override fun onLevel(level: Float) {
            _state.update { it.copy(level = level) }
        }

        override fun onPartial(text: String) {
            _state.update { it.copy(partial = text) }
        }

        override fun onResult(text: String) {
            lastSpeechError = null
            _state.update { it.copy(partial = "") }
            submit(text)
        }

        override fun onError(error: SpeechError) {
            // One banner, replaced on each failure. Speech errors are never added to the chat history.
            lastSpeechError = error
            // "Nothing heard" happens every quiet moment in always-listening mode, so it is not shown.
            val quiet = error == SpeechError.NO_MATCH || error == SpeechError.TIMEOUT
            _state.update { it.copy(partial = "", notice = if (quiet) it.notice else speechErrorText(error)) }
        }

        override fun onStopped() {
            _state.update { it.copy(listening = false, level = 0f) }
            scheduleListenAgain()
        }
    })

    private val tts = TtsManager(
        application,
        onSpeaking = ::onSpeakingChanged,
        onNotice = { notice -> _state.update { it.copy(notice = notice) } }
    )

    private val remote = RemotePlayer(
        application,
        onSpeaking = ::onSpeakingChanged
    )

    init {
        // Check the backend once at launch (only when a URL is saved).
        if (settings.backendUrl.isNotBlank()) testConnection()

        // Refresh online/offline status periodically so the HUD chip stays accurate.
        viewModelScope.launch {
            while (true) {
                _state.update { it.copy(online = isOnline(getApplication())) }
                delay(5_000)
            }
        }
    }

    // ---- Backend connection and model selection ----

    /** Checks GET /health, then GET /api/models with the saved token (which also validates the token). */
    fun testConnection() {
        val url = settings.backendUrl
        val token = settings.clientToken
        if (url.isBlank()) {
            _state.update {
                it.copy(
                    backendState = BackendState.FAILED,
                    backendMessage = tr("बैकएंड URL नहीं डाला गया है।", "No backend URL set.")
                )
            }
            return
        }
        _state.update {
            it.copy(backendState = BackendState.CHECKING, backendMessage = tr("जाँच रहा हूँ...", "Checking..."))
        }
        viewModelScope.launch {
            val health = api.health(url)
            if (health.isFailure) {
                _state.update {
                    it.copy(backendState = BackendState.FAILED, backendMessage = health.exceptionOrNull()?.message.orEmpty())
                }
                return@launch
            }
            api.models(url, token).fold(
                onSuccess = { list ->
                    val ids = list.map { it.id }.ifEmpty { SettingsStore.SUPPORTED_MODELS }
                    viewModelScope.launch {
                        api.voices(url, token).onSuccess { v -> _state.update { it.copy(voices = v) } }
                    }
                    _state.update {
                        it.copy(
                            backendState = BackendState.CONNECTED,
                            availableModels = ids,
                            backendMessage = tr(
                                "सर्वर ऑनलाइन है। टोकन सही है।",
                                "Server online. Access token accepted."
                            )
                        )
                    }
                },
                onFailure = { e ->
                    _state.update {
                        it.copy(backendState = BackendState.FAILED, backendMessage = e.message.orEmpty())
                    }
                }
            )
        }
    }

    /** Selects one of the models the app supports. The choice is saved and used for the next chat. */
    fun setModel(model: String) {
        if (model !in SettingsStore.SUPPORTED_MODELS) return
        settings.model = model
        _state.update { it.copy(model = model) }
    }

    /** Saves the speech engine: "fish" (backend voice) or "device" (phone voice only). */
    fun setSpeechEngine(engine: String) {
        if (engine !in SettingsStore.SPEECH_ENGINES) return
        settings.speechEngine = engine
        if (engine == SettingsStore.SPEECH_DEVICE) stopSpeaking()
        _state.update { it.copy(speechEngine = engine) }
    }

    /** Saves the voice ID. It must be one the server listed in GET /api/models. */
    fun setVoice(voiceId: String) {
        if (voiceId !in _state.value.voices) return
        settings.voiceId = voiceId
        _state.update { it.copy(voiceId = voiceId) }
    }

    // ---- Voice ----

    fun onMicPressed() {
        if (_state.value.listening) {
            autoListen = false
            speech.stop()
        } else {
            startListening()
        }
    }

    fun startListening() {
        autoListen = true
        // One recognizer session at a time: ignore taps while a session is already running.
        if (_state.value.listening) return
        if (!_state.value.speechAvailable) {
            _state.update { it.copy(notice = speechErrorText(SpeechError.UNAVAILABLE)) }
            return
        }
        // Stop speaking first so the microphone does not pick up Jarvis's own voice.
        stopSpeaking()
        speech.start(_state.value.language)
    }

    fun setMicGranted(granted: Boolean) {
        _state.update { it.copy(micGranted = granted) }
        resumeListeningIfIdle()
    }

    /** Called from the activity. Listening pauses in the background and resumes in the foreground. */
    fun setForeground(value: Boolean) {
        foreground = value
        if (value) resumeListeningIfIdle() else speech.stop()
    }

    private fun onSpeakingChanged(speaking: Boolean) {
        _state.update { it.copy(speaking = speaking) }
        // Mic stays off while Jarvis speaks (so it does not hear itself), and restarts after.
        if (!speaking) viewModelScope.launch {
            delay(600)
            resumeListeningIfIdle()
        }
    }

    private fun scheduleListenAgain() {
        val error = lastSpeechError
        // Permission and missing-engine errors will not clear by retrying.
        if (error == SpeechError.PERMISSION || error == SpeechError.UNAVAILABLE) return
        val delayMs = when (error) {
            null -> 500L
            SpeechError.NETWORK -> 5_000L
            else -> 1_500L
        }
        viewModelScope.launch {
            delay(delayMs)
            resumeListeningIfIdle()
        }
    }

    private fun resumeListeningIfIdle() {
        val s = _state.value
        if (!foreground || !autoListen || !s.micGranted || !s.speechAvailable) return
        if (s.listening || s.speaking || s.thinking) return
        startListening()
    }

    // ---- Text input and commands ----

    fun submitText(text: String) = submit(text)

    fun clearChat() {
        aiJob?.cancel()
        aiJob = null
        stopSpeaking()
        _messages.value = listOf(welcomeMessage(_state.value.language))
        _state.update { it.copy(thinking = false) }
    }

    fun setLanguage(language: AppLanguage) {
        settings.language = language
        _state.update { it.copy(language = language) }
    }

    fun dismissNotice() {
        _state.update { it.copy(notice = null) }
    }

    /** Returns an error message to show the user, or null when saved. */
    fun saveSettings(url: String, model: String, token: String): String? {
        val trimmedUrl = url.trim()
        if (trimmedUrl.isNotEmpty() && !trimmedUrl.startsWith("https://", ignoreCase = true)) {
            return tr("बैकएंड URL HTTPS से शुरू होना चाहिए।", "Backend URL must start with https://")
        }
        settings.backendUrl = trimmedUrl.trimEnd('/')
        settings.model = model.trim().ifEmpty { SettingsStore.DEFAULT_MODEL }
        settings.clientToken = token.trim()
        _state.update {
            it.copy(
                backendUrl = settings.backendUrl,
                model = settings.model,
                clientToken = settings.clientToken
            )
        }
        testConnection()
        return null
    }

    private fun submit(raw: String) {
        val text = raw.trim()
        if (text.isEmpty()) return
        addMessage(Role.USER, text)

        val language = _state.value.language
        val local = LocalCommandProcessor.process(text, language, ZonedDateTime.now())

        val packageToOpen = local.openPackage
        if (packageToOpen != null) {
            val opened = openApp(packageToOpen)
            respond(
                if (opened) local.reply
                else tr("यह ऐप इस डिवाइस पर इंस्टॉल नहीं है।", "That app is not installed on this device.")
            )
            return
        }
        if (local.handled) {
            respond(local.reply)
            return
        }
        askAi(text)
    }

    private fun openApp(packageName: String): Boolean {
        val app = getApplication<Application>()
        return try {
            val intent = app.packageManager.getLaunchIntentForPackage(packageName) ?: return false
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            app.startActivity(intent)
            true
        } catch (e: Exception) {
            false
        }
    }

    // ---- Online AI ----

    private fun askAi(text: String) {
        if (aiJob?.isActive == true) {
            addMessage(Role.ERROR, tr("पिछला जवाब अभी आ रहा है, कृपया प्रतीक्षा करें।", "Still waiting for the previous reply."))
            return
        }
        if (settings.backendUrl.isBlank()) {
            respond(
                tr(
                    "AI सुविधा के लिए Settings में बैकएंड URL डालें। ऑफलाइन कमांड (समय, तारीख, गणना, ऐप खोलना) अभी भी काम करते हैं।",
                    "To use AI, add your backend URL in Settings. Offline commands (time, date, calculator, open apps) still work."
                )
            )
            return
        }
        if (!isOnline(getApplication())) {
            respond(
                tr(
                    "इंटरनेट नहीं है। ऑफलाइन कमांड उपलब्ध हैं: समय, तारीख, गणना, ऐप खोलना।",
                    "No internet connection. Offline commands are available: time, date, calculator, open apps."
                )
            )
            return
        }

        // Context: the last 12 user/assistant turns. Error bubbles are not sent to the model.
        val history = _messages.value
            .filter { it.role == Role.USER || it.role == Role.ASSISTANT }
            .takeLast(12)
            .map { (if (it.role == Role.USER) "user" else "assistant") to it.text }

        _state.update { it.copy(thinking = true) }
        aiJob = viewModelScope.launch {
            val result = api.chat(settings.backendUrl, settings.clientToken, settings.model, history)
            _state.update { it.copy(thinking = false) }
            result.fold(
                onSuccess = { reply -> respond(reply) },
                onFailure = { error ->
                    addMessage(Role.ERROR, error.message ?: tr("अज्ञात त्रुटि", "Unknown error"))
                }
            )
        }
    }

    // ---- Helpers ----

    private fun respond(text: String) {
        addMessage(Role.ASSISTANT, text)
        // Mark speaking before the audio starts, so the mic does not restart in between.
        _state.update { it.copy(speaking = true) }
        speakReply(text, _state.value.language)
    }

    /** Stops both the backend voice and the device voice. */
    private fun stopSpeaking() {
        speakJob?.cancel()
        speakJob = null
        remote.stop()
        tts.stop()
    }

    /**
     * Speaks a reply. With the Fish Audio engine the backend makes the audio. If that fails,
     * the device voice is used and the user is told why. Nothing is hidden.
     */
    private fun speakReply(text: String, language: AppLanguage) {
        val useServer = settings.speechEngine == SettingsStore.SPEECH_FISH &&
            !serverVoiceDisabled &&
            settings.backendUrl.isNotBlank() &&
            isOnline(getApplication())
        if (!useServer) {
            tts.speak(text, language)
            return
        }
        speakJob?.cancel()
        speakJob = viewModelScope.launch {
            val result = api.speech(settings.backendUrl, settings.clientToken, text, settings.voiceId)
            result.fold(
                onSuccess = { bytes ->
                    try {
                        remote.play(bytes)
                    } catch (e: Exception) {
                        speakFallback(text, language, tr("ऑडियो चलाया नहीं जा सका।", "Could not play the audio."))
                    }
                },
                onFailure = { e ->
                    speakFallback(text, language, e.message.orEmpty(), (e as? JarvisApiException)?.code)
                }
            )
        }
    }

    private fun speakFallback(text: String, language: AppLanguage, reason: String, code: String? = null) {
        // Errors that will not fix themselves in this session (missing route, missing voice config)
        // switch the server voice off. The user is told once, not on every reply.
        val permanent = code != null && code in PERMANENT_TTS_ERRORS
        if (permanent && !serverVoiceDisabled) {
            serverVoiceDisabled = true
            _state.update {
                it.copy(
                    notice = tr(
                        "सर्वर आवाज़ अभी उपलब्ध नहीं है। जब तक सर्वर अपडेट नहीं होता, डिवाइस आवाज़ इस्तेमाल होगी।",
                        "Server voice is not available yet. Device voice will be used until the server is updated."
                    )
                )
            }
        } else if (!permanent) {
            _state.update {
                it.copy(
                    notice = tr(
                        "सर्वर आवाज़ नहीं चला पाया, डिवाइस आवाज़ में बोल रहा हूँ। $reason",
                        "Server voice unavailable, using device voice. $reason"
                    )
                )
            }
        }
        tts.speak(text, language)
    }

    companion object {
        /** Server voice error codes that will not clear by retrying in this session. */
        private val PERMANENT_TTS_ERRORS = setOf("tts_route_missing", "tts_not_configured", "voice_not_allowed", "not_found")
    }

    private fun addMessage(role: Role, text: String) {
        _messages.update { it + ChatMessage(role = role, text = text) }
    }

    private fun tr(hi: String, en: String): String = _state.value.language.t(hi, en)

    private fun speechErrorText(error: SpeechError): String = when (error) {
        SpeechError.UNAVAILABLE -> tr(
            "इस डिवाइस पर वॉइस पहचान उपलब्ध नहीं है। नीचे टेक्स्ट से कमांड दें।",
            "Speech recognition is not available on this device. Type your command below."
        )
        SpeechError.NO_MATCH, SpeechError.TIMEOUT -> tr(
            "कुछ सुनाई नहीं दिया। फिर से बोलें।",
            "I didn't catch that. Please try again."
        )
        SpeechError.NETWORK -> tr(
            "स्पीच सेवा से कनेक्शन नहीं हो पाया। इंटरनेट जाँचें और फिर बोलें, या टेक्स्ट से लिखें।",
            "Could not reach the speech service. Check your internet and try again, or type your command."
        )
        SpeechError.PERMISSION -> tr(
            "माइक्रोफ़ोन की अनुमति नहीं है। अनुमति दें और फिर प्रयास करें।",
            "Microphone permission is missing. Grant it and try again."
        )
        SpeechError.LANGUAGE -> tr(
            "हिंदी ऑफलाइन पहचान पैक नहीं है। इंस्टॉल करें: Google ऐप > प्रोफ़ाइल > Settings > Voice > Offline speech recognition > Hindi। या टेक्स्ट से लिखें।",
            "The Hindi offline speech pack is missing. Install it: Google app > profile > Settings > Voice > Offline speech recognition > Hindi. Or type your command."
        )
        SpeechError.BUSY -> tr(
            "वॉइस इंजन व्यस्त है। थोड़ी देर बाद प्रयास करें।",
            "The voice recognizer is busy. Try again shortly."
        )
        SpeechError.OTHER -> tr("वॉइस त्रुटि। फिर से प्रयास करें।", "Voice error. Please try again.")
    }

    private fun welcomeMessage(language: AppLanguage) = ChatMessage(
        role = Role.ASSISTANT,
        text = language.t(
            "नमस्ते! मैं Jarvis हूँ। माइक दबाकर बोलें या नीचे लिखें।",
            "Hello! I am Jarvis. Press the mic to speak or type below."
        )
    )

    override fun onCleared() {
        aiJob?.cancel()
        speech.release()
        speakJob?.cancel()
        remote.release()
        tts.shutdown()
        super.onCleared()
    }
}
