package app.drivr.voice

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log

/**
 * One free answer ("Albert Heijn Baarn", "Stationsplein 1 Amersfoort") after "Navigate to …".
 * Drivr's own recogniser only knows its fixed phrases, so a place name needs a full dictation
 * engine. [DictationFlow] tries, in this order, whichever the phone has:
 * 1. Android's on-device recogniser (Android 12+): audio stays on the phone.
 * 2. The phone's default recogniser, asked to prefer offline. Depending on the phone this may send
 *    the audio to its speech service (usually Google), only for this one answer.
 * 3. Vosk's own model without the phrase list ([VoiceEngine.dictate]).
 * and handles busy microphones, silence and missing languages (see there).
 *
 * Must be used from the main thread.
 */
class Dictation(private val context: Context, private val engine: VoiceEngine) {
  private var flow: DictationFlow? = null

  /** Names of the engines tried, in order, for the log. */
  var engines: List<String> = emptyList()
    private set

  fun listen(languageTag: String, ui: DictationFlow.Listener) {
    cancel()
    val onDevice =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            runCatching { SpeechRecognizer.isOnDeviceRecognitionAvailable(context) }.getOrDefault(false)
    val anyAndroid = runCatching { SpeechRecognizer.isRecognitionAvailable(context) }.getOrDefault(false)
    val sources = buildList {
      if (onDevice) add(AndroidSource(context, languageTag, onDevice = true))
      if (anyAndroid) add(AndroidSource(context, languageTag, onDevice = false))
      add(VoskSource(engine))
    }
    engines = sources.map { it.name }
    Log.i(TAG, "Dictation engines: $engines")
    val main = Handler(Looper.getMainLooper())
    flow =
        DictationFlow(sources, { ms, block -> main.postDelayed(block, ms) }, SystemClock::elapsedRealtime, ui).also { it.start() }
  }

  fun cancel() {
    flow?.cancel()
    flow = null
  }

  /** Android's `SpeechRecognizer`, on-device or the phone's default. */
  private class AndroidSource(private val context: Context, private val languageTag: String, private val onDevice: Boolean) :
      SpeechSource {
    override val name = if (onDevice) "android-on-device" else "android"
    private var recognizer: SpeechRecognizer? = null

    override fun listen(callbacks: SpeechSource.Callbacks) {
      val r =
          runCatching {
                if (onDevice && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
                else SpeechRecognizer.createSpeechRecognizer(context)
              }
              .getOrElse {
                callbacks.onError(SpeechError(SpeechErrorKind.OTHER, detail = it.message ?: "create"))
                return
              }
      recognizer = r
      r.setRecognitionListener(
          object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) = callbacks.onReady()

            override fun onBeginningOfSpeech() {}

            override fun onRmsChanged(rmsdB: Float) {}

            override fun onBufferReceived(buffer: ByteArray?) {}

            override fun onEndOfSpeech() {}

            override fun onEvent(eventType: Int, params: Bundle?) {}

            override fun onPartialResults(partialResults: Bundle?) {
              best(partialResults)?.let(callbacks::onPartial)
            }

            override fun onResults(results: Bundle?) {
              val text = best(results)
              if (text != null) callbacks.onResult(text) else callbacks.onError(SpeechError(SpeechErrorKind.NO_MATCH, 7))
            }

            override fun onError(error: Int) {
              Log.w(TAG, "$name error $error")
              callbacks.onError(SpeechError.fromAndroid(error))
            }
          })
      val intent =
          Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, languageTag)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            // Don't cut the driver off mid-address: a short breath between words is not the end.
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1_800L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1_500L)
          }
      runCatching { r.startListening(intent) }
          .onFailure { callbacks.onError(SpeechError(SpeechErrorKind.OTHER, detail = it.message ?: "start")) }
    }

    override fun cancel() {
      recognizer?.let {
        runCatching { it.cancel() }
        runCatching { it.destroy() }
      }
      recognizer = null
    }

    private fun best(b: Bundle?): String? =
        b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.takeIf { it.isNotBlank() }
  }

  /** Vosk's model of the app language, with no phrase list. */
  private class VoskSource(private val engine: VoiceEngine) : SpeechSource {
    override val name = "vosk"

    override fun listen(callbacks: SpeechSource.Callbacks) {
      engine.dictate(
          onReady = callbacks::onReady,
          onPartial = callbacks::onPartial,
          onDone = { text ->
            if (text != null) callbacks.onResult(text) else callbacks.onError(SpeechError(SpeechErrorKind.NO_SPEECH))
          },
          onFail = callbacks::onError,
      )
    }

    override fun cancel() = engine.stopDictation()
  }

  companion object {
    private const val TAG = "Dictation"
  }
}
