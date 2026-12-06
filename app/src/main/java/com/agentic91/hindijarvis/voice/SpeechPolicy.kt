package com.agentic91.hindijarvis.voice

/** Which speech engine is listening. OFFLINE = on-device recognizer; ONLINE = platform service. */
enum class SpeechMode { OFFLINE, ONLINE }

/** What to do after a speech error. */
enum class SpeechNext { FALL_BACK_ONLINE, REPORT_ERROR }

/**
 * Speech mode and fallback rules, with no Android dependencies so they can be unit tested.
 *
 * Rules:
 * - Offline first. If an on-device recognizer exists, it is always tried first.
 * - Online only as a fallback, and only for errors that mean "the offline engine cannot run":
 *   a missing offline language pack, or an unexpected engine failure.
 * - "Nothing heard", timeout, busy, permission and network errors are never a reason to switch
 *   engines. They are reported to the user.
 */
object SpeechPolicy {

    /** The mode to start with, or null when no recognizer exists on this device. */
    fun initialMode(onDeviceAvailable: Boolean, onlineAvailable: Boolean): SpeechMode? = when {
        onDeviceAvailable -> SpeechMode.OFFLINE
        onlineAvailable -> SpeechMode.ONLINE
        else -> null
    }

    /** Decides what to do after [error] raised while running in [mode]. */
    fun nextAfterError(mode: SpeechMode, error: SpeechError, onlineAvailable: Boolean): SpeechNext {
        val offlineEngineFailed = error == SpeechError.LANGUAGE || error == SpeechError.OTHER
        return if (mode == SpeechMode.OFFLINE && offlineEngineFailed && onlineAvailable) {
            SpeechNext.FALL_BACK_ONLINE
        } else {
            SpeechNext.REPORT_ERROR
        }
    }
}
