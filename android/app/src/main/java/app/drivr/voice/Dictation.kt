package app.drivr.voice

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log

/**
 * One free answer ("Albert Heijn Baarn", "Stationsplein 1 Amersfoort") after "Navigate to …".
 * Drivr's own recogniser only knows its fixed phrases, so a place name needs a full dictation
 * engine:
 * 1. Android's on-device recogniser (Android 12+, when the phone has one): audio stays on the phone.
 * 2. Otherwise the phone's default recogniser, asked to prefer offline. Depending on the phone this
 *    may send the audio to its speech service (usually Google), only for this one answer.
 * 3. No recogniser on the phone: Vosk's own model without the phrase list ([VoiceEngine.dictate]).
 *
 * Must be used from the main thread.
 */
class Dictation(private val context: Context, private val engine: VoiceEngine) {
  private var recognizer: SpeechRecognizer? = null

  /** Which engine answered last (for the log and the tests on a phone). */
  var lastSource: String = ""
    private set

  fun listen(languageTag: String, onPartial: (String) -> Unit, onDone: (String?) -> Unit) {
    cancel()
    val onDevice =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            runCatching { SpeechRecognizer.isOnDeviceRecognitionAvailable(context) }.getOrDefault(false)
    val anyAndroid = runCatching { SpeechRecognizer.isRecognitionAvailable(context) }.getOrDefault(false)
    if (!onDevice && !anyAndroid) {
      lastSource = "vosk"
      engine.dictate(onPartial, onDone)
      return
    }
    lastSource = if (onDevice) "android-on-device" else "android"
    val r =
        if (onDevice && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
        else SpeechRecognizer.createSpeechRecognizer(context)
    recognizer = r
    var finished = false
    fun finish(text: String?) {
      if (finished) return
      finished = true
      cancel()
      onDone(text?.trim()?.takeIf { it.isNotEmpty() })
    }
    r.setRecognitionListener(
        object : RecognitionListener {
          override fun onReadyForSpeech(params: Bundle?) {}
          override fun onBeginningOfSpeech() {}
          override fun onRmsChanged(rmsdB: Float) {}
          override fun onBufferReceived(buffer: ByteArray?) {}
          override fun onEndOfSpeech() {}
          override fun onEvent(eventType: Int, params: Bundle?) {}

          override fun onPartialResults(partialResults: Bundle?) {
            best(partialResults)?.let(onPartial)
          }

          override fun onResults(results: Bundle?) = finish(best(results))

          override fun onError(error: Int) {
            Log.w(TAG, "Dictation error $error ($lastSource)")
            finish(null)
          }
        })
    val intent =
        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
          putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
          putExtra(RecognizerIntent.EXTRA_LANGUAGE, languageTag)
          putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
          putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
          putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        }
    runCatching { r.startListening(intent) }
        .onFailure {
          Log.w(TAG, "Could not start dictation", it)
          finish(null)
        }
  }

  fun cancel() {
    recognizer?.let {
      runCatching { it.cancel() }
      runCatching { it.destroy() }
    }
    recognizer = null
    engine.stopDictation()
  }

  private fun best(b: Bundle?): String? =
      b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.takeIf { it.isNotBlank() }

  companion object {
    private const val TAG = "Dictation"
  }
}
