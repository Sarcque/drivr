package app.drivr.ui

import app.drivr.location.RouteTrack
import app.drivr.location.cornerRadiusM
import java.time.Instant
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import uniffi.ferrostar.GeographicCoordinate

/** The turn arrow on the map, the rounded corners the car drives on the map, and day/night. */
class MapAnimationTest {
  // An L-shaped route in Utrecht: 200 m east, then 150 m north (a right-angle left turn).
  private val lat0 = 52.09
  private val lon0 = 5.12
  private val kx = 111_320.0 * cos(Math.toRadians(lat0))
  private fun at(eastM: Double, northM: Double) = GeographicCoordinate(lat0 + northM / 110_540.0, lon0 + eastM / kx)
  private val route = listOf(at(0.0, 0.0), at(100.0, 0.0), at(200.0, 0.0), at(200.0, 150.0))
  private fun east(p: GeographicCoordinate) = (p.lng - lon0) * kx
  private fun north(p: GeographicCoordinate) = (p.lat - lat0) * 110_540.0

  @Test
  fun arrowFollowsTheRoadThroughTheJunction() {
    val atM = alongRouteM(route, at(200.0, 0.0))
    assertNotNull(atM)
    assertEquals(200.0, atM!!, 0.5)
    val arrow = maneuverArrowLine(route, atM, before = 32.0, after = 24.0)
    // Starts on the road in, bends at the corner, ends on the road out.
    assertEquals(168.0, east(arrow.first()), 0.5)
    assertEquals(0.0, north(arrow.first()), 0.5)
    assertTrue(arrow.any { abs(east(it) - 200.0) < 0.5 && abs(north(it)) < 0.5 })
    assertEquals(200.0, east(arrow.last()), 0.5)
    assertEquals(24.0, north(arrow.last()), 0.5)
    assertEquals(56.0, lineLengthM(arrow), 0.5)
    // The head points the way the new road goes (north).
    assertEquals(0.0, endBearingDeg(arrow).let { if (it > 180) it - 360 else it }, 1.0)
  }

  @Test
  fun arrowDrawsInFromItsTail() {
    val arrow = maneuverArrowLine(route, 200.0, before = 32.0, after = 24.0)
    val half = partialLine(arrow, 0.5)
    assertEquals(28.0, lineLengthM(half), 0.5)
    assertEquals(arrow.first().lat, half.first().lat, 1e-9)
    // Halfway the head is still on the road in, pointing east.
    assertEquals(196.0, east(half.last()), 0.5)
    assertEquals(90.0, endBearingDeg(half), 1.0)
    // The light stays inside the arrow and behind its head.
    val sweep = sweepSegment(arrow, 1.0, 12.0)
    assertTrue(lineLengthM(sweep) in 11.0..12.5)
    assertTrue(north(sweep.last()) < 24.0 - 3.0)
  }

  @Test
  fun junctionPassedTwicePicksTheComingPass() {
    // Out and back along the same street: the turn point lies on both legs.
    val loop = listOf(at(0.0, 0.0), at(300.0, 0.0), at(300.0, 20.0), at(0.0, 20.0))
    val car = at(250.0, 20.0) // on the way back
    val m = alongRouteM(loop, at(100.0, 10.0), near = car)
    assertNotNull(m)
    assertTrue("picked the pass ahead of the car, got $m", m!! > 320.0)
  }

  @Test
  fun carDrivesAnArcThroughTheCornerNotAPivot() {
    val track = RouteTrack(route.map { it.lat to it.lng })
    val r = cornerRadiusM(14.0) // 50 km/h
    // On the straight, exactly on the line.
    val (la, lo) = track.roundedPositionAt(100.0, r)
    assertEquals(100.0, east(GeographicCoordinate(la, lo)), 0.05)
    assertEquals(0.0, north(GeographicCoordinate(la, lo)), 0.05)
    // At the corner: cut in by about a third of the radius, still on the road (within ~3 m).
    val (lc, oc) = track.roundedPositionAt(200.0, r)
    val c = GeographicCoordinate(lc, oc)
    val cut = hypot(200.0 - east(c), north(c))
    assertTrue("cut $cut m", cut in 1.0..3.5)
    // Smooth: no step bigger than the distance driven.
    var prev = track.roundedPositionAt(180.0, r)
    var s = 180.5
    while (s < 220.0) {
      val p = track.roundedPositionAt(s, r)
      val step = hypot((p.second - prev.second) * kx, (p.first - prev.first) * 110_540.0)
      assertTrue("step $step at $s", step <= 0.55)
      prev = p
      s += 0.5
    }
  }

  @Test
  fun nightMapAfterSunsetInUtrecht() {
    // 5 December: sunset in Utrecht ~16:30, sunrise ~08:30 local (UTC+1).
    assertFalse(isNightAt(52.09, 5.12, Instant.parse("2026-12-05T12:00:00Z"), wasNight = false))
    assertFalse(isNightAt(52.09, 5.12, Instant.parse("2026-12-05T15:20:00Z"), wasNight = false))
    assertTrue(isNightAt(52.09, 5.12, Instant.parse("2026-12-05T16:15:00Z"), wasNight = false))
    assertTrue(isNightAt(52.09, 5.12, Instant.parse("2026-12-05T23:00:00Z"), wasNight = false))
    assertTrue(isNightAt(52.09, 5.12, Instant.parse("2026-12-06T07:00:00Z"), wasNight = true))
    assertFalse(isNightAt(52.09, 5.12, Instant.parse("2026-12-06T08:30:00Z"), wasNight = true))
    // Midsummer: still light at 21:30 local (19:30 UTC).
    assertFalse(isNightAt(52.09, 5.12, Instant.parse("2026-06-21T19:30:00Z"), wasNight = false))
    // Noon sun height in Utrecht on 21 June is ~61°.
    assertEquals(61.0, sunElevationDeg(52.09, 5.12, Instant.parse("2026-06-21T11:40:00Z")), 1.5)
  }
}
