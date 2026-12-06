package com.agentic91.hindijarvis.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SpeechPolicyTest {

    @Test
    fun offlineIsPreferredWhenOnDeviceRecognizerExists() {
        assertEquals(SpeechMode.OFFLINE, SpeechPolicy.initialMode(onDeviceAvailable = true, onlineAvailable = true))
        assertEquals(SpeechMode.OFFLINE, SpeechPolicy.initialMode(onDeviceAvailable = true, onlineAvailable = false))
    }

    @Test
    fun onlineIsUsedOnlyWhenOfflineIsMissing() {
        assertEquals(SpeechMode.ONLINE, SpeechPolicy.initialMode(onDeviceAvailable = false, onlineAvailable = true))
    }

    @Test
    fun noRecognizerMeansNoMode() {
        assertNull(SpeechPolicy.initialMode(onDeviceAvailable = false, onlineAvailable = false))
    }

    @Test
    fun missingOfflinePackFallsBackOnlineWhenOnlineExists() {
        assertEquals(
            SpeechNext.FALL_BACK_ONLINE,
            SpeechPolicy.nextAfterError(SpeechMode.OFFLINE, SpeechError.LANGUAGE, onlineAvailable = true)
        )
    }

    @Test
    fun offlineEngineFailureFallsBackOnline() {
        assertEquals(
            SpeechNext.FALL_BACK_ONLINE,
            SpeechPolicy.nextAfterError(SpeechMode.OFFLINE, SpeechError.OTHER, onlineAvailable = true)
        )
    }

    @Test
    fun missingPackWithoutOnlineIsReported() {
        assertEquals(
            SpeechNext.REPORT_ERROR,
            SpeechPolicy.nextAfterError(SpeechMode.OFFLINE, SpeechError.LANGUAGE, onlineAvailable = false)
        )
    }

    @Test
    fun silenceTimeoutAndPermissionNeverSwitchEngines() {
        val noSwitch = listOf(
            SpeechError.NO_MATCH, SpeechError.TIMEOUT, SpeechError.PERMISSION,
            SpeechError.BUSY, SpeechError.NETWORK, SpeechError.UNAVAILABLE
        )
        for (error in noSwitch) {
            assertEquals(
                "error $error must be reported, not switched",
                SpeechNext.REPORT_ERROR,
                SpeechPolicy.nextAfterError(SpeechMode.OFFLINE, error, onlineAvailable = true)
            )
        }
    }

    @Test
    fun onlineModeNeverFallsBackAgain() {
        assertEquals(
            SpeechNext.REPORT_ERROR,
            SpeechPolicy.nextAfterError(SpeechMode.ONLINE, SpeechError.LANGUAGE, onlineAvailable = true)
        )
    }
}
