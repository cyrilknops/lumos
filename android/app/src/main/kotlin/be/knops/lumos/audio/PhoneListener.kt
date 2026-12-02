package be.knops.lumos.audio

import android.content.Context
import android.content.Intent
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Fallback speech path: Android SpeechRecognizer on the phone, with the glasses microphone as input
 * (Bluetooth HFP). Use it when the on-glasses recognizer does not support your language.
 */
class PhoneListener(private val context: Context) {
  /** Why the last listen() gave no text (for the log). */
  @Volatile var lastError: String? = null
    private set

  private val audio = context.getSystemService(AudioManager::class.java)

  suspend fun listen(language: String, timeoutMs: Long): String? =
      withContext(Dispatchers.Main) {
        lastError = null
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
          lastError = "no speech recognizer on this phone"
          return@withContext null
        }
        val bt =
            audio.availableCommunicationDevices.firstOrNull {
              it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || it.type == AudioDeviceInfo.TYPE_BLE_HEADSET
            }
        if (bt != null) audio.setCommunicationDevice(bt) else lastError = "no Bluetooth mic found (phone mic used)"
        val recognizer = SpeechRecognizer.createSpeechRecognizer(context)
        try {
          withTimeoutOrNull(timeoutMs + 2_000) {
            suspendCancellableCoroutine { cont ->
              var partial: String? = null
              recognizer.setRecognitionListener(
                  object : RecognitionListener {
                    override fun onResults(results: Bundle?) {
                      val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                      if (cont.isActive) cont.resume(text ?: partial)
                    }

                    override fun onPartialResults(partialResults: Bundle?) {
                      partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull() ?: partial
                    }

                    override fun onError(error: Int) {
                      lastError = "recognizer error ${errorName(error)}"
                      if (cont.isActive) cont.resume(partial)
                    }

                    override fun onReadyForSpeech(params: Bundle?) = Unit

                    override fun onBeginningOfSpeech() = Unit

                    override fun onRmsChanged(rmsdB: Float) = Unit

                    override fun onBufferReceived(buffer: ByteArray?) = Unit

                    override fun onEndOfSpeech() = Unit

                    override fun onEvent(eventType: Int, params: Bundle?) = Unit
                  },
              )
              val intent =
                  Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                      .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                      .putExtra(RecognizerIntent.EXTRA_LANGUAGE, language)
                      .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                      .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                      .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 700L)
                      .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, timeoutMs)
              recognizer.startListening(intent)
              cont.invokeOnCancellation { recognizer.cancel() }
            }
          }
        } finally {
          recognizer.destroy()
          if (bt != null) audio.clearCommunicationDevice()
        }
      }

  private fun errorName(code: Int): String =
      when (code) {
        SpeechRecognizer.ERROR_AUDIO -> "AUDIO"
        SpeechRecognizer.ERROR_CLIENT -> "CLIENT"
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "INSUFFICIENT_PERMISSIONS"
        SpeechRecognizer.ERROR_NETWORK -> "NETWORK"
        SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "NETWORK_TIMEOUT"
        SpeechRecognizer.ERROR_NO_MATCH -> "NO_MATCH"
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "RECOGNIZER_BUSY"
        SpeechRecognizer.ERROR_SERVER -> "SERVER"
        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "SPEECH_TIMEOUT"
        SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED -> "LANGUAGE_NOT_SUPPORTED"
        SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> "LANGUAGE_UNAVAILABLE"
        else -> code.toString()
      } + " ($code)"
}
