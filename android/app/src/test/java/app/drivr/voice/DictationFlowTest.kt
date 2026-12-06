package app.drivr.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * "Navigate to …" must give a real listening window: recogniser errors are injected here the way
 * phones produce them (busy microphone, missing language, instant "no match", silence).
 */
class DictationFlowTest {
  /** A clock the tests move by hand; tasks run when their time comes. */
  private class Clock : Scheduler {
    var t = 0L
    private val queue = mutableListOf<Pair<Long, () -> Unit>>()

    override fun after(ms: Long, block: () -> Unit) {
      queue += (t + ms) to block
    }

    fun advance(ms: Long) {
      val end = t + ms
      while (true) {
        val next = queue.filter { it.first <= end }.minByOrNull { it.first } ?: break
        queue.remove(next)
        t = maxOf(t, next.first)
        next.second()
      }
      t = end
    }
  }

  /** An engine that does what the script says on its n-th start. */
  private class Fake(override val name: String, private val script: List<(SpeechSource.Callbacks, Clock) -> Unit>, private val clock: Clock) :
      SpeechSource {
    var starts = 0
    var cancels = 0

    override fun listen(callbacks: SpeechSource.Callbacks) {
      script.getOrElse(starts) { script.last() }(callbacks, clock)
      starts++
    }

    override fun cancel() {
      cancels++
    }
  }

  private class Events : DictationFlow.Listener {
    val log = mutableListOf<String>()
    var outcome: DictationOutcome? = null

    override fun onPreparing(why: DictationFlow.Retry) {
      log += "prepare:$why"
    }

    override fun onListening() {
      log += "listening"
    }

    override fun onPartial(text: String) {
      log += "partial:$text"
    }

    override fun onDone(outcome: DictationOutcome) {
      this.outcome = outcome
      log += "done"
    }
  }

  private fun err(kind: SpeechErrorKind, code: Int? = null) = SpeechError(kind, code)

  // Scripts.
  private fun says(text: String): (SpeechSource.Callbacks, Clock) -> Unit = { cb, _ ->
    cb.onReady()
    cb.onPartial(text.take(3))
    cb.onResult(text)
  }

  private fun fails(e: SpeechError): (SpeechSource.Callbacks, Clock) -> Unit = { cb, _ -> cb.onError(e) }

  /** Listens for [s] seconds, then hears nothing. */
  private fun silence(s: Long): (SpeechSource.Callbacks, Clock) -> Unit = { cb, clock ->
    cb.onReady()
    clock.after(s * 1000) { cb.onError(err(SpeechErrorKind.NO_SPEECH, 6)) }
  }

  private fun run(vararg engines: Fake, clock: Clock): Events {
    val ev = Events()
    DictationFlow(engines.toList(), clock, { clock.t }, ev).start()
    clock.advance(60_000)
    return ev
  }

  @Test
  fun waits_for_the_microphone_before_the_first_start() {
    val clock = Clock()
    val a = Fake("a", listOf(says("Albert Heijn Baarn")), clock)
    val ev = Events()
    DictationFlow(listOf(a), clock, { clock.t }, ev).start()
    clock.advance(DictationFlow.HANDOFF_MS - 1)
    assertEquals("not started yet: the wake-word microphone is still letting go", 0, a.starts)
    clock.advance(1)
    assertEquals(1, a.starts)
    assertEquals(DictationOutcome.Text("Albert Heijn Baarn"), ev.outcome)
    assertEquals(listOf("prepare:NONE", "listening", "partial:Alb", "done"), ev.log)
  }

  /** The reported bug: the first engine fails at once with "language unavailable". Not the end. */
  @Test
  fun missing_language_falls_back_to_the_next_engine() {
    val clock = Clock()
    val onDevice = Fake("android-on-device", listOf(fails(err(SpeechErrorKind.LANGUAGE, 13))), clock)
    val phone = Fake("android", listOf(says("Stationsplein 1")), clock)
    val ev = run(onDevice, phone, clock = clock)
    assertEquals(DictationOutcome.Text("Stationsplein 1"), ev.outcome)
    assertTrue(ev.log.contains("prepare:ENGINE"))
    assertEquals(1, onDevice.starts)
  }

  @Test
  fun busy_microphone_is_retried_once_on_the_same_engine() {
    val clock = Clock()
    val a = Fake("android", listOf(fails(err(SpeechErrorKind.MIC_BUSY, 8)), says("Baarn")), clock)
    val ev = run(a, clock = clock)
    assertEquals(DictationOutcome.Text("Baarn"), ev.outcome)
    assertEquals(2, a.starts)
    assertTrue(ev.log.contains("prepare:MIC"))
  }

  @Test
  fun busy_twice_goes_to_the_next_engine_and_then_reports_why() {
    val clock = Clock()
    val busy = fails(err(SpeechErrorKind.MIC_BUSY, 8))
    val a = Fake("android", listOf(busy), clock)
    val b = Fake("vosk", listOf(busy), clock)
    val ev = run(a, b, clock = clock)
    assertEquals(2, a.starts)
    assertEquals(2, b.starts)
    val failed = ev.outcome as DictationOutcome.Failed
    assertEquals(SpeechErrorKind.MIC_BUSY, failed.error.kind)
    assertEquals("vosk", failed.source)
  }

  /** "Niet verstaan" at once, without the engine ever listening: that is the engine's fault, not the driver's. */
  @Test
  fun instant_no_match_is_not_blamed_on_the_driver() {
    val clock = Clock()
    val a = Fake("android-on-device", listOf(fails(err(SpeechErrorKind.NO_MATCH, 7))), clock)
    val b = Fake("android", listOf(says("Utrecht Centraal")), clock)
    val ev = run(a, b, clock = clock)
    assertEquals(DictationOutcome.Text("Utrecht Centraal"), ev.outcome)
    assertEquals("moved on instead of asking the driver to repeat", 1, a.starts)
  }

  /** Real silence: Drivr says so and listens once more; a second silence ends with "heard nothing". */
  @Test
  fun real_silence_gets_one_more_try() {
    val clock = Clock()
    val a = Fake("android", listOf(silence(5), says("Baarn")), clock)
    val ev = run(a, clock = clock)
    assertEquals(DictationOutcome.Text("Baarn"), ev.outcome)
    assertEquals(2, a.starts)
    assertTrue(ev.log.contains("prepare:SILENCE"))
  }

  @Test
  fun silence_twice_reports_that_nothing_was_heard() {
    val clock = Clock()
    val a = Fake("android", listOf(silence(5)), clock)
    val ev = run(a, clock = clock)
    assertEquals(2, a.starts)
    val failed = ev.outcome as DictationOutcome.Failed
    assertEquals(SpeechErrorKind.NO_SPEECH, failed.error.kind)
    assertEquals(6, failed.error.code)
  }

  @Test
  fun permission_stops_at_once() {
    val clock = Clock()
    val a = Fake("android", listOf(fails(err(SpeechErrorKind.PERMISSION, 9))), clock)
    val b = Fake("vosk", listOf(says("x")), clock)
    val ev = run(a, b, clock = clock)
    assertEquals(0, b.starts)
    assertEquals(SpeechErrorKind.PERMISSION, (ev.outcome as DictationOutcome.Failed).error.kind)
  }

  /** Speaking slowly with pauses: partial text arrives, then silence-error after real listening → retry, not skip. */
  @Test
  fun heard_something_then_no_match_counts_as_listened() {
    val clock = Clock()
    val partialThenNoMatch: (SpeechSource.Callbacks, Clock) -> Unit = { cb, _ ->
      cb.onReady()
      cb.onPartial("alb")
      cb.onError(err(SpeechErrorKind.NO_MATCH, 7))
    }
    val a = Fake("android", listOf(partialThenNoMatch, says("Albert Heijn Baarn")), clock)
    val b = Fake("vosk", listOf(says("never")), clock)
    val ev = run(a, b, clock = clock)
    assertEquals(DictationOutcome.Text("Albert Heijn Baarn"), ev.outcome)
    assertEquals(0, b.starts)
  }

  @Test
  fun an_engine_that_never_answers_is_given_up_on() {
    val clock = Clock()
    val hang: (SpeechSource.Callbacks, Clock) -> Unit = { _, _ -> }
    val a = Fake("android", listOf(hang), clock)
    val ev = run(a, clock = clock)
    assertTrue("finished instead of listening for ever", ev.outcome is DictationOutcome.Failed)
  }

  @Test
  fun cancel_stops_everything_and_ignores_late_callbacks() {
    val clock = Clock()
    var late: SpeechSource.Callbacks? = null
    val a = Fake("android", listOf({ cb, _ -> late = cb }), clock)
    val ev = Events()
    val flow = DictationFlow(listOf(a), clock, { clock.t }, ev)
    flow.start()
    clock.advance(DictationFlow.HANDOFF_MS)
    flow.cancel()
    late!!.onResult("too late")
    clock.advance(60_000)
    assertEquals(null, ev.outcome)
    assertTrue(a.cancels > 0)
  }

  @Test
  fun android_codes_map_to_kinds() {
    val expected =
        mapOf(
            9 to SpeechErrorKind.PERMISSION, 8 to SpeechErrorKind.MIC_BUSY, 3 to SpeechErrorKind.MIC_BUSY, 5 to SpeechErrorKind.MIC_BUSY,
            12 to SpeechErrorKind.LANGUAGE, 13 to SpeechErrorKind.LANGUAGE, 2 to SpeechErrorKind.NETWORK, 4 to SpeechErrorKind.NETWORK,
            6 to SpeechErrorKind.NO_SPEECH, 7 to SpeechErrorKind.NO_MATCH, 99 to SpeechErrorKind.OTHER)
    for ((code, kind) in expected) assertEquals("code $code", kind, SpeechError.fromAndroid(code).kind)
  }
}
