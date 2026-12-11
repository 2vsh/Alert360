package com.alert360.app.alert

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import java.util.Locale

/**
 * Speaks alerts like a navigation app does: a short chime, then the phrase,
 * ducking music and routing through the car's Bluetooth/CarPlay-style
 * navigation audio path (USAGE_ASSISTANCE_NAVIGATION_GUIDANCE).
 */
class Announcer(context: Context) : TextToSpeech.OnInitListener {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val attrs = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        .setAudioAttributes(attrs)
        .build()
    private val tts = TextToSpeech(context.applicationContext, this)
    @Volatile private var ready = false
    private val tone = runCatching { ToneGenerator(AudioManager.STREAM_NOTIFICATION, 80) }.getOrNull()

    override fun onInit(status: Int) {
        if (status != TextToSpeech.SUCCESS) {
            Log.e(TAG, "TTS init failed $status")
            return
        }
        tts.language = Locale.US
        tts.setAudioAttributes(attrs)
        tts.setSpeechRate(1.1f)
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) {}
            override fun onDone(id: String?) { if (!tts.isSpeaking) audio.abandonAudioFocusRequest(focus) }
            @Deprecated("deprecated in API") override fun onError(id: String?) { audio.abandonAudioFocusRequest(focus) }
        })
        ready = true
    }

    /** @param urgent interrupts anything currently being said */
    fun say(text: String, urgent: Boolean = true) {
        audio.requestAudioFocus(focus)
        tone?.startTone(ToneGenerator.TONE_PROP_BEEP2, 150)
        if (!ready) {
            Log.w(TAG, "TTS not ready, dropping: $text")
            return
        }
        val params = Bundle()
        tts.speak(text, if (urgent) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD, params, "a${System.nanoTime()}")
    }

    fun shutdown() {
        tts.stop(); tts.shutdown(); tone?.release()
        audio.abandonAudioFocusRequest(focus)
    }

    companion object { private const val TAG = "Announcer" }
}
