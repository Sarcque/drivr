package app.drivr.voice

/** Why a speech engine stopped without a result, in terms Drivr can act on. */
enum class SpeechErrorKind {
  /** No microphone permission: retrying is pointless. */
  PERMISSION,
  /** The microphone is still held by someone else (often the wake-word recogniser a moment ago). */
  MIC_BUSY,
  /** The engine has no model for this language (or it isn't downloaded). */
  LANGUAGE,
  NETWORK,
  /** It listened and heard nothing (or only silence). */
  NO_SPEECH,
  /** It heard speech but couldn't make words of it. */
  NO_MATCH,
  OTHER,
}

/** An engine error: the kind, the engine's own [code] (Android's ERROR_*), and any [detail]. */
data class SpeechError(val kind: SpeechErrorKind, val code: Int? = null, val detail: String? = null) {
  companion object {
    /** Android's `SpeechRecognizer.ERROR_*` codes. */
    fun fromAndroid(code: Int): SpeechError =
        SpeechError(
            when (code) {
              9 -> SpeechErrorKind.PERMISSION
              3, 5, 8 -> SpeechErrorKind.MIC_BUSY // AUDIO, CLIENT, RECOGNIZER_BUSY
              12, 13 -> SpeechErrorKind.LANGUAGE // LANGUAGE_NOT_SUPPORTED, LANGUAGE_UNAVAILABLE
              1, 2, 4, 10, 11 -> SpeechErrorKind.NETWORK // network timeout, network, server, too many, disconnected
              6 -> SpeechErrorKind.NO_SPEECH // SPEECH_TIMEOUT
              7 -> SpeechErrorKind.NO_MATCH
              else -> SpeechErrorKind.OTHER
            },
            code)
  }
}

/** One engine that can take one spoken answer. Callbacks arrive on the main thread. */
interface SpeechSource {
  /** For the log and the error text: "android-on-device", "android", "vosk". */
  val name: String

  fun listen(callbacks: Callbacks)

  fun cancel()

  interface Callbacks {
    /** The engine is really listening now (Android's onReadyForSpeech). */
    fun onReady()

    fun onPartial(text: String)

    fun onResult(text: String)

    fun onError(error: SpeechError)
  }
}

/** Runs [block] after [ms] on the main thread (a fake clock in tests). */
fun interface Scheduler {
  fun after(ms: Long, block: () -> Unit)
}

sealed interface DictationOutcome {
  data class Text(val text: String) : DictationOutcome

  /** Gave up: [error] is the last engine error, from [source]. */
  data class Failed(val error: SpeechError, val source: String) : DictationOutcome
}

/**
 * One free answer ("Albert Heijn Baarn") with real chances to succeed. Engines fail in boring ways
 * right after the wake-word recogniser let go of the microphone, and a phone's on-device
 * recogniser often has no model for the language. So:
 *
 * 1. A short pause before the first start, so the microphone is free.
 * 2. "Microphone busy" (or an audio/client error): wait a little longer and try the same engine once more.
 * 3. "Heard nothing / no match" after really listening: tell the driver and listen once more. When
 *    it comes back within a second, the engine never listened at all: next engine instead.
 * 4. Missing language, network or unknown errors: next engine. Permission: stop at once.
 * 5. Out of engines: [DictationOutcome.Failed] with the last engine's error, so the card can say why.
 *
 * No Android in here, so the sequences (including injected errors) are unit tested.
 */
class DictationFlow(
    private val sources: List<SpeechSource>,
    private val scheduler: Scheduler,
    private val now: () -> Long,
    private val ui: Listener,
) {
  /** What the card shows between attempts. */
  enum class Retry { NONE, SILENCE, MIC, ENGINE }

  interface Listener {
    /** Waiting for the microphone / an engine to start; [why] is what changed since the last attempt. */
    fun onPreparing(why: Retry)

    /** Really listening: beep and show "Speak now". */
    fun onListening()

    fun onPartial(text: String)

    fun onDone(outcome: DictationOutcome)
  }

  private var gen = 0
  private var idx = 0
  private var micRetried = false
  private var silenceRetried = false
  private var startedAt = 0L
  private var heard = false
  private var finished = true

  /** Every engine error so far, for the log. */
  val errors = mutableListOf<Pair<String, SpeechError>>()

  fun start() {
    finished = false
    idx = 0
    micRetried = false
    silenceRetried = false
    errors.clear()
    begin(HANDOFF_MS, Retry.NONE)
  }

  fun cancel() {
    finished = true
    gen++
    sources.forEach { runCatching { it.cancel() } }
  }

  private fun begin(delayMs: Long, why: Retry) {
    val g = ++gen
    ui.onPreparing(why)
    scheduler.after(delayMs) {
      if (g != gen || finished) return@after
      val source = sources[idx]
      startedAt = now()
      heard = false
      scheduler.after(WATCHDOG_MS) {
        // An engine that never calls back must not leave the card listening for ever.
        if (g == gen && !finished) fail(SpeechError(SpeechErrorKind.NO_SPEECH, detail = "timeout"))
      }
      source.listen(
          object : SpeechSource.Callbacks {
            override fun onReady() {
              if (g == gen && !finished) ui.onListening()
            }

            override fun onPartial(text: String) {
              if (g != gen || finished) return
              heard = true
              ui.onPartial(text)
            }

            override fun onResult(text: String) {
              if (g == gen && !finished) finish(DictationOutcome.Text(text))
            }

            override fun onError(error: SpeechError) {
              if (g == gen && !finished) fail(error)
            }
          })
    }
  }

  private fun fail(e: SpeechError) {
    val source = sources[idx]
    errors += source.name to e
    runCatching { source.cancel() }
    val listenedMs = now() - startedAt
    when (e.kind) {
      SpeechErrorKind.PERMISSION -> finish(DictationOutcome.Failed(e, source.name))
      SpeechErrorKind.NO_SPEECH,
      SpeechErrorKind.NO_MATCH ->
          when {
            // Came back at once: the engine wasn't really listening.
            listenedMs < REAL_LISTEN_MS && !heard -> nextEngine(e)
            !silenceRetried -> {
              silenceRetried = true
              begin(RETRY_GAP_MS, Retry.SILENCE)
            }
            else -> finish(DictationOutcome.Failed(e, source.name))
          }
      SpeechErrorKind.MIC_BUSY ->
          if (!micRetried) {
            micRetried = true
            begin(MIC_RETRY_MS, Retry.MIC)
          } else nextEngine(e)
      SpeechErrorKind.LANGUAGE,
      SpeechErrorKind.NETWORK,
      SpeechErrorKind.OTHER -> nextEngine(e)
    }
  }

  private fun nextEngine(e: SpeechError) {
    if (idx + 1 < sources.size) {
      idx++
      micRetried = false
      begin(ENGINE_GAP_MS, Retry.ENGINE)
    } else finish(DictationOutcome.Failed(e, sources[idx].name))
  }

  private fun finish(outcome: DictationOutcome) {
    if (finished) return
    finished = true
    gen++
    sources.forEach { runCatching { it.cancel() } }
    ui.onDone(outcome)
  }

  companion object {
    /** The wake-word recogniser gets this long to let go of the microphone before the first start. */
    const val HANDOFF_MS = 350L
    const val MIC_RETRY_MS = 800L
    const val RETRY_GAP_MS = 300L
    const val ENGINE_GAP_MS = 300L

    /** Heard-nothing errors sooner than this after the start don't count as "really listened". */
    const val REAL_LISTEN_MS = 1_500L

    /** Longest one attempt may take: engines stop themselves after ~5–8 s of silence. */
    const val WATCHDOG_MS = 15_000L
  }
}
