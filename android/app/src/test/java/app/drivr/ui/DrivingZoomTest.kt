package app.drivr.ui

import kotlin.math.abs
import kotlin.math.pow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The driving camera's zoom through a trip: town, on-ramp, motorway at 130 km/h, an exit, town
 * again. "Road ahead" is how much road the tilted camera shows above the car: ~150 m at zoom 17.6,
 * doubling with every zoom step out.
 */
class DrivingZoomTest {

  private fun roadAheadM(zoom: Double) = 150.0 * 2.0.pow(17.6 - zoom)

  @Test
  fun cruiseZoomFollowsSpeed() {
    assertEquals(17.6, DrivingZoom.targetZoom(30.0, null), 1e-9)
    assertEquals(15.5, DrivingZoom.targetZoom(130.0, null), 1e-9)
    // At every speed the map shows at least ~10 s of road ahead.
    for (kmh in listOf(50.0, 80.0, 100.0, 120.0, 130.0)) {
      val seconds = roadAheadM(DrivingZoom.targetZoom(kmh, null)) / (kmh / 3.6)
      assertTrue("$kmh km/h shows only ${"%.1f".format(seconds)} s ahead", seconds >= 9.5)
    }
  }

  @Test
  fun zoomsInForTheNextTurn() {
    val cruise = DrivingZoom.targetZoom(120.0, null)
    val far = DrivingZoom.targetZoom(120.0, 3000.0)
    val near = DrivingZoom.targetZoom(120.0, 100.0)
    assertEquals(cruise, far, 1e-9)
    assertTrue("closer to the exit should zoom in: $near vs $cruise", near > cruise + 0.6)
    // Never more than one zoom step in at speed: the junction stays in view, not just the bonnet.
    assertTrue(near < 17.0)
  }

  @Test
  fun aTripHasNoJumpsAndReactsInTime() {
    val z = DrivingZoom()
    // (seconds, km/h, metres to the next maneuver) keyframes; linear in between.
    val plan =
        listOf(
            Triple(0.0, 0.0, 400.0),
            Triple(20.0, 50.0, 120.0), // town, approaching the on-ramp turn
            Triple(30.0, 50.0, 2000.0), // turned onto the ramp; next maneuver far away
            Triple(50.0, 120.0, 1600.0),
            Triple(400.0, 130.0, 900.0), // motorway, exit coming up
            Triple(425.0, 120.0, 20.0),
            Triple(430.0, 70.0, 600.0), // took the exit
            Triple(460.0, 40.0, 50.0),
        )
    fun at(t: Double): Pair<Double, Double> {
      val i = plan.indexOfLast { it.first <= t }.coerceAtMost(plan.size - 2)
      val (t0, v0, d0) = plan[i]
      val (t1, v1, d1) = plan[i + 1]
      val f = ((t - t0) / (t1 - t0)).coerceIn(0.0, 1.0)
      return (v0 + (v1 - v0) * f) to (d0 + (d1 - d0) * f)
    }

    var lat = 52.2
    val lon = 5.9
    var prevZoom = z.zoom
    var maxStep = 0.0
    var nextFix = 0.0
    val dt = 1000.0 / 60
    var t = 0.0
    var zoomAt380 = 0.0
    var zoomAt424 = 0.0
    while (t < 460.0) {
      val (kmh, toTurn) = at(t)
      lat += kmh / 3.6 * dt / 1000 / 111_320.0
      // A fix once a second, without a speed (like phones that leave it out).
      if (t >= nextFix) {
        z.onFix(lat, lon, null, (t * 1000).toLong())
        nextFix += 1.0
      }
      val zoom = z.frame(dt, toTurn)
      maxStep = maxOf(maxStep, abs(zoom - prevZoom))
      prevZoom = zoom
      if (abs(t - 380.0) < dt / 2000) zoomAt380 = zoom
      if (abs(t - 424.0) < dt / 2000) zoomAt424 = zoom
      t += dt / 1000
    }
    // Smooth: at most 0.5 zoom per second, so under 0.01 per frame.
    assertTrue("jump of $maxStep in one frame", maxStep < 0.01)
    // Speed came from positions alone and still drove the zoom out on the motorway.
    assertTrue("motorway zoom $zoomAt380", zoomAt380 < 15.8)
    // Right before the exit it has zoomed in to show the junction.
    assertTrue("exit zoom $zoomAt424", zoomAt424 > zoomAt380 + 0.6)
  }
}
