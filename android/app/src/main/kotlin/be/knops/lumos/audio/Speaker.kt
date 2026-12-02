package be.knops.lumos.audio

import android.content.Context
import android.media.AudioManager
import android.media.ToneGenerator
import android.speech.tts.TextToSpeech
import be.knops.lumos.core.Lang
import java.util.Locale

/** Short tone and spoken feedback. Audio goes to the glasses when they are the Bluetooth output. */
class Speaker(context: Context) {
  @Volatile private var ready = false
  private val tts = TextToSpeech(context.applicationContext) { status -> ready = status == TextToSpeech.SUCCESS }
  private val tone = ToneGenerator(AudioManager.STREAM_MUSIC, 70)

  fun beep() {
    runCatching { tone.startTone(ToneGenerator.TONE_PROP_BEEP, 120) }
  }

  fun errorBeep() {
    runCatching { tone.startTone(ToneGenerator.TONE_PROP_NACK, 250) }
  }

  fun say(text: String, lang: Lang) {
    if (!ready) return
    tts.language = if (lang == Lang.NL) Locale.forLanguageTag("nl-BE") else Locale.US
    tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "lumos")
  }
}
