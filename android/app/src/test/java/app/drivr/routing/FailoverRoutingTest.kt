package app.drivr.routing

import java.io.IOException
import java.io.InterruptedIOException
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Real time, scaled down 10x: 250 ms here stands for the app's 2.5 s. */
class FailoverRoutingTest {
  private var t0 = 0L
  private val elapsed get() = System.currentTimeMillis() - t0

  private fun runTest(block: suspend () -> Unit) = runBlocking { t0 = System.currentTimeMillis(); block() }

  private fun assertAbout(expectedMs: Long) =
      assertTrue("took $elapsed ms, expected ~$expectedMs", elapsed in expectedMs - 5..expectedMs + 150)

  private fun answer(afterMs: Long, value: String): suspend () -> String = { delay(afterMs); value }

  private fun fail(afterMs: Long, e: Throwable): suspend () -> String = { delay(afterMs); throw e }

  @Test
  fun quick_first_server_wins_and_no_other_is_asked() = runTest {
    val asked = mutableListOf<Int>()
    val r = hedged(listOf(answer(80, "own"), answer(10, "fossgis")), hedgeAfterMs = 250, attemptTimeoutMs = 1_000) { i, _ -> asked += i }
    assertEquals("own", r)
    assertEquals(listOf(0), asked)
    assertAbout(80)
  }

  @Test
  fun hanging_server_is_overtaken_after_the_hedge_delay() = runTest {
    // The old setup waited the whole 20 s call timeout here, then failed the reroute.
    val r = hedged(listOf(answer(6_000, "own"), answer(70, "fossgis")), hedgeAfterMs = 250, attemptTimeoutMs = 1_000)
    assertEquals("fossgis", r)
    assertAbout(320)
  }

  @Test
  fun failing_server_hands_over_at_once() = runTest {
    val r = hedged(listOf(fail(30, IOException("reset")), answer(70, "fossgis")), hedgeAfterMs = 250, attemptTimeoutMs = 1_000)
    assertEquals("fossgis", r)
    assertAbout(100)
  }

  @Test
  fun slow_first_answer_still_counts_if_it_comes_first() = runTest {
    val r = hedged(listOf(answer(300, "own"), answer(500, "fossgis")), hedgeAfterMs = 250, attemptTimeoutMs = 1_000)
    assertEquals("own", r)
    assertAbout(300)
  }

  @Test
  fun all_failing_reports_the_servers_own_refusal_over_network_errors() = runTest {
    val e =
        runCatching {
              hedged(
                  listOf(fail(10, RoutingHttpException(400, "No path could be found for input")), fail(10, IOException("timeout"))),
                  hedgeAfterMs = 2_500,
                  attemptTimeoutMs = 10_000)
            }
            .exceptionOrNull()
    assertTrue(e is RoutingHttpException)
    assertEquals("No path could be found for input", e!!.message)
  }

  @Test
  fun timeouts_surface_as_io_timeouts_for_the_error_message() = runTest {
    val e = runCatching { hedged(listOf(answer(6_000, "x")), hedgeAfterMs = 250, attemptTimeoutMs = 1_000) }.exceptionOrNull()
    assertTrue(e is InterruptedIOException) // DrivrViewModel shows "the routing server took too long"
    assertAbout(1000)
  }

  @Test
  fun sick_server_goes_to_the_back_for_a_minute() {
    var now = 0L
    val health = EndpointHealth(3, penaltyMs = 60_000) { now }
    assertEquals(listOf(0, 1, 2), health.order())
    health.failed(0)
    assertEquals(listOf(1, 2, 0), health.order())
    now = 30_000
    health.failed(1)
    assertEquals(listOf(2, 0, 1), health.order())
    now = 61_000 // own server gets its turn again
    assertEquals(listOf(0, 2, 1), health.order())
    health.succeeded(1)
    assertEquals(listOf(0, 1, 2), health.order())
  }

  @Test
  fun config_keeps_order_and_always_ends_with_fossgis() {
    val e = RoutingConfig.parse(" https://route.drivr.app/route, https://api.stadiamaps.com/route/v1?api_key=abc ")
    assertEquals(
        listOf("https://route.drivr.app/route", "https://api.stadiamaps.com/route/v1?api_key=abc", RoutingConfig.FOSSGIS),
        e.map { it.url })
    assertEquals("api.stadiamaps.com", e[1].label) // never log the key
    assertEquals(listOf(RoutingConfig.FOSSGIS), RoutingConfig.parse("").map { it.url })
    assertEquals(listOf(RoutingConfig.FOSSGIS), RoutingConfig.parse(RoutingConfig.FOSSGIS).map { it.url })
  }

  @Test
  fun real_clock_smoke() = runBlocking {
    assertEquals("b", hedged(listOf(fail(10, IOException()), answer(10, "b")), hedgeAfterMs = 1_000, attemptTimeoutMs = 2_000))
  }
}
