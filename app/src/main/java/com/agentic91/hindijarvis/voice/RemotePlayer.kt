package com.agentic91.hindijarvis.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import java.io.File

/**
 * Plays MP3 speech returned by the backend (Fish Audio via /api/tts).
 *
 * The audio arrives as one complete clip, so it is written to the app cache and played with
 * MediaPlayer. Only one clip plays at a time. Must be used from the main thread.
 */
class RemotePlayer(
    private val context: Context,
    private val onSpeaking: (Boolean) -> Unit
) {
    private var player: MediaPlayer? = null

    /** Plays [bytes]. Throws if the clip cannot be decoded, so the caller can fall back. */
    fun play(bytes: ByteArray) {
        stop()
        val file = File(context.cacheDir, "jarvis-speech.mp3")
        file.writeBytes(bytes)

        val mp = MediaPlayer()
        try {
            mp.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            mp.setDataSource(file.absolutePath)
            mp.setOnCompletionListener { finished(it) }
            mp.setOnErrorListener { failed, _, _ ->
                finished(failed)
                true
            }
            mp.prepare()
            player = mp
            onSpeaking(true)
            mp.start()
        } catch (e: Exception) {
            finished(mp)
            throw e
        }
    }

    /** Stops the current clip, if any. Safe to call when nothing is playing. */
    fun stop() {
        player?.let { finished(it) }
        player = null
    }

    fun release() {
        stop()
    }

    private fun finished(mp: MediaPlayer) {
        try {
            if (mp.isPlaying) mp.stop()
        } catch (e: IllegalStateException) {
            // Already stopped or never started. Nothing to do.
        }
        mp.release()
        if (player === mp) {
            player = null
            onSpeaking(false)
        }
    }
}
