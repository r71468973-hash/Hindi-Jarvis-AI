package com.agentic91.hindijarvis.logic

import com.agentic91.hindijarvis.AppLanguage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

/** Offline commands: these run on the device with no network call. */
class LocalCommandProcessorTest {

    private val now = ZonedDateTime.of(2026, 12, 6, 20, 5, 0, 0, ZoneId.of("Asia/Kolkata"))

    private fun run(text: String, language: AppLanguage = AppLanguage.HINDI) =
        LocalCommandProcessor.process(text, language, now)

    @Test
    fun timeCommandIsHandledOffline() {
        assertTrue(run("समय बताओ").handled)
        assertTrue(run("what time is it").handled)
    }

    @Test
    fun dateCommandIsHandledOffline() {
        assertTrue(run("आज की तारीख बताओ").handled)
    }

    @Test
    fun opensSupportedAppsWithTheirPackage() {
        assertEquals("com.google.android.youtube", run("YouTube खोलो").openPackage)
        assertEquals("com.whatsapp", run("WhatsApp खोलो").openPackage)
        assertEquals("com.android.chrome", run("Chrome खोलो").openPackage)
        assertEquals("com.google.android.apps.maps", run("Maps खोलो").openPackage)
        assertEquals("com.google.android.gm", run("Gmail खोलो").openPackage)
        assertEquals("com.google.android.calculator", run("Calculator खोलो").openPackage)
    }

    @Test
    fun basicArithmeticIsHandledOffline() {
        val result = run("12 + 8")
        assertTrue(result.handled)
        assertTrue(result.reply, result.reply.contains("20"))
    }

    @Test
    fun unknownTextIsNotALocalCommand() {
        assertFalse(run("भारत की राजधानी क्या है").handled)
    }
}
