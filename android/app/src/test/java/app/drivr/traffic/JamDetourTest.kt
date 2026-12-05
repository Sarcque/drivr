package app.drivr.traffic

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class JamDetourTest {
  private fun load(name: String) = JSONObject(javaClass.getResourceAsStream(name)!!.bufferedReader().readText())

  private fun events(json: JSONObject) =
      json.getJSONArray("events").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }.map { e ->
        val g = e.getJSONArray("geom")
        TrafficEvent(
            e.getString("id"),
            TrafficKind.valueOf(e.getString("kind")),
            (0 until g.length()).map { LatLon(g.getJSONArray(it).getDouble(0), g.getJSONArray(it).getDouble(1)) },
            bearingDeg = e.optDouble("bearing").takeIf { !it.isNaN() },
            delaySeconds = e.optDouble("delay").takeIf { !it.isNaN() },
            queueLengthM = e.optDouble("queue").takeIf { !it.isNaN() },
        )
      }

  private fun geom(r: JSONObject) =
      r.getJSONArray("geom").let { g -> (0 until g.length()).map { LatLon(g.getJSONArray(it).getDouble(0), g.getJSONArray(it).getDouble(1)) } }

  /**
   * Real data: 's-Hertogenbosch → Utrecht at rush hour (NDW, 17 Nov 2026). The A2 has 78 min of jams.
   * The points cover only those jams, on our carriageway, and Valhalla's answer with them excluded
   * (recorded) leaves the A2: none of its jams are on it any more.
   */
  @Test
  fun real_rush_hour_points_cover_the_a2_jams_and_the_answer_avoids_them() {
    val json = load("/routes/denbosch_utrecht_rush_hour.json")
    val events = events(json)
    val a2 = geom(json.getJSONArray("routes").getJSONObject(0))
    val jams = JamDetour.worthAvoiding(a2, events)
    assertTrue(jams.isNotEmpty())
    val pts = JamDetour.avoidPoints(a2, jams)
    assertTrue(pts.size in 3..JamDetour.MAX_POINTS)
    // Every point lies on the route, inside one of the jams, heading the way we drive.
    for (p in pts) {
      val on = RouteTraffic.ahead(a2, listOf(TrafficEvent("p", TrafficKind.ACCIDENT, listOf(p.at), bearingDeg = p.headingDeg)))
      assertEquals(1, on.size)
      val d = on.single().distanceM
      assertTrue(jams.any { d >= it.distanceM - 1 && d <= (it.endM ?: it.distanceM) + 1 })
    }

    val around = load("/routes/denbosch_utrecht_around_jams.json")
    val aroundGeom = geom(around)
    val (a2Delay, _) = RouteChoice.traffic(a2, events)
    val (aroundDelay, aroundClosures) = RouteChoice.traffic(aroundGeom, events)
    assertEquals(0, aroundClosures)
    assertTrue(aroundDelay < a2Delay)
    // None of the jams we excluded is on the new route.
    val onAround = RouteTraffic.ahead(aroundGeom, events).map { it.event.id }.toSet()
    assertTrue(jams.none { it.event.id in onAround })
    assertTrue(RouteChoice.overlap(aroundGeom, a2) < RouteChoice.SAME_ROUTE_OVERLAP)
  }

  // ---- Synthetic: a straight road north -------------------------------------------------------

  private val road = (0..300).map { LatLon(52.0 + it * 0.0001, 5.0) } // ~3.3 km

  @Test
  fun small_jams_are_not_worth_a_detour_but_closures_are() {
    val small = TrafficEvent("s", TrafficKind.JAM, listOf(LatLon(52.005, 5.0), LatLon(52.010, 5.0)), delaySeconds = 60.0)
    assertTrue(JamDetour.worthAvoiding(road, listOf(small)).isEmpty())
    val big = small.copy(id = "b", delaySeconds = 10 * 60.0)
    assertEquals(1, JamDetour.worthAvoiding(road, listOf(big)).size)
    val closed = TrafficEvent("c", TrafficKind.ROAD_CLOSED, listOf(LatLon(52.012, 5.0), LatLon(52.014, 5.0)))
    assertEquals(1, JamDetour.worthAvoiding(road, listOf(closed)).size)
  }

  @Test
  fun points_span_the_jam_head_north_and_skip_the_car() {
    val jam = TrafficEvent("j", TrafficKind.JAM, listOf(LatLon(52.005, 5.0), LatLon(52.025, 5.0)), delaySeconds = 600.0)
    val pts = JamDetour.avoidPointsFor(road, listOf(jam))
    // ~2.2 km at 400 m: start, end and 4 between.
    assertEquals(6, pts.size)
    assertEquals(52.005, pts.first().at.lat, 1e-4)
    assertEquals(52.025, pts.last().at.lat, 1e-4)
    assertTrue(pts.all { it.headingDeg < 1 || it.headingDeg > 359 })
    // Already inside the jam: nothing within 250 m of the car.
    val inside = TrafficEvent("i", TrafficKind.JAM, listOf(LatLon(51.99, 5.0), LatLon(52.01, 5.0)), delaySeconds = 900.0)
    val p2 = JamDetour.avoidPointsFor(road, listOf(inside))
    assertTrue(p2.isNotEmpty())
    assertTrue(p2.all { it.at.lat >= 52.0 + 0.00224 })
  }

  @Test
  fun valhalla_request_carries_heading_and_tolerance() {
    val j = app.drivr.excludeLocations(listOf(AvoidPoint(LatLon(52.1, 5.1), 359.7))).getJSONObject(0)
    assertEquals(0, j.getInt("heading"))
    assertEquals(45, j.getInt("heading_tolerance"))
    assertEquals(52.1, j.getDouble("lat"), 1e-9)
  }
}
