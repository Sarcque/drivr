package app.drivr.traffic

import java.time.Instant
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Real data, Saturday 6 December 2026, 15:37 UTC: west of Utrecht (Woerden station) to Apeldoorn,
 * with Valhalla's (FOSSGIS) answers and NDW's live feed of that moment. The A12 east at Utrecht is
 * closed for the weekend, on its main and on its parallel carriageway, and NDW reports it six
 * times over (Rijkswaterstaat's records and the national ones, per carriageway, plus the lane
 * closures leading up to it). Google Maps drove around it via the A2 and the A27 in 1 h 18.
 *
 * Drivr used to give 2 h 10 for every route, all "road closed": each report on or beside the route
 * counted as its own closure (+20 min each), and the way around only excluded our own carriageway,
 * so Valhalla just moved over to the parallel one (closed just the same).
 */
class RoadClosureTest {

  @Test
  fun every_valhalla_route_drives_the_closed_a12_and_counts_it_once() {
    val f = ClosureFixture()
    for (label in f.valhalla) {
      val g = f.geom(label)
      val reports = RouteTraffic.ahead(g, f.events).count { it.event.kind == TrafficKind.ROAD_CLOSED && it.endM != null }
      // The old count: every report within 35 m, both carriageways. That was the 2 h 10.
      assertTrue("$label: $reports reports", reports >= 3)
      assertEquals("$label: one closed stretch", 1, f.score(label).closures)
    }
  }

  @Test
  fun the_parallel_carriageway_is_not_our_road() {
    val f = ClosureFixture()
    val main = f.geom("valhalla 0")
    val parallel = f.events.first { it.id == "NLRWS_0005584992_1" } // parallel carriageway, ~18 m beside
    val ours = f.events.first { it.id == "RWS01_M1186366_SHUTDOWN_D2_WWA" } // main carriageway
    assertFalse(RouteTraffic.liesOn(main, parallel.geometry))
    assertTrue(RouteTraffic.liesOn(main, ours.geometry))
    // The warnings while driving go by the same rule.
    val warned = RouteTraffic.aheadOnOurRoad(main, f.events).filter { it.event.kind == TrafficKind.ROAD_CLOSED }.map { it.event.id }
    assertTrue(ours.id in warned)
    assertFalse(parallel.id in warned)
  }

  @Test
  fun the_lane_closures_before_it_dont_cancel_the_closure() {
    // NDW reports the lanes narrowing down before the closed stretch, overlapping its start. Only
    // moving traffic (a jam through it) means a "closure" isn't one; lane closures don't.
    val f = ClosureFixture()
    val costly = RouteChoice.costly(f.geom("valhalla 0"), f.events)
    assertTrue(costly.any { it.event.id == "RWS01_M1186366_SHUTDOWN_D2_WWA" })
  }

  @Test
  fun the_old_way_around_only_switched_carriageway() {
    val f = ClosureFixture()
    // Points on our carriageway only: Valhalla's answer was the same A12, on the parallel lanes.
    assertEquals(1, f.score(f.oldAround).closures)
    // That is what the second try is for: it adds the closures on that answer.
    val first = JamDetour.avoidPoints(f.geom("valhalla 0"), JamDetour.worthAvoiding(f.geom("valhalla 0"), f.events))
    val more = JamDetour.secondTry(first, f.geom(f.oldAround), f.events)!!
    assertTrue(more.size > first.size && more.size <= JamDetour.SERVER_LIMIT)
  }

  @Test
  fun points_cover_both_carriageways_and_the_recorded_answer_is_open() {
    val f = ClosureFixture()
    val route = f.geom("valhalla 0")
    val pts = JamDetour.avoidPointsFor(route, f.events)
    assertTrue(pts.size in 4..JamDetour.MAX_POINTS)
    // All heading east-south-east, like the closed A12 carriageway.
    assertTrue(pts.all { it.headingDeg in 60.0..150.0 })
    // Some on the parallel carriageway's line (not on our route), some on ours.
    val parallel = f.events.first { it.id == "NLRWS_0005584992_1" }.geometry
    fun on(line: List<LatLon>, p: AvoidPoint, m: Double) = RouteTraffic.liesOn(line, listOf(p.at, p.at), m)
    assertTrue(pts.any { on(parallel, it, 5.0) && !on(route, it, 10.0) })
    assertTrue(pts.any { on(route, it, 3.0) })

    // Valhalla's answer to exactly these points (recorded): A2 south, Nieuwegein, A27 north.
    val around = f.score(f.around)
    assertEquals(0, around.closures)
    assertNull(JamDetour.secondTry(pts, f.geom(f.around), f.events))
    // 78 minutes, the same as Google Maps (1 h 18) for this trip at this moment.
    assertEquals(78.0, around.driveSeconds / 60, 2.0)
  }

  @Test
  fun the_open_way_around_comes_first_and_closed_routes_are_not_given_made_up_times() {
    val f = ClosureFixture()
    val all = (f.valhalla + f.around).map { it to f.score(it) }
    val ranked = all.sortedWith(compareBy(RouteChoice.QUICKEST_OPEN_FIRST) { it.second })
    assertEquals(f.around, ranked.first().first)
    // The closed ones keep their own driving time (65-82 min), not +20 min per report...
    for ((label, s) in all.filter { it.second.closures > 0 }) {
      assertTrue("$label: ${s.driveSeconds / 60}", s.driveSeconds / 60 < 90)
    }
    // ...and the quickest closed one, though "65 min", still comes after the open one.
    val quickestClosed = all.filter { it.second.closures > 0 }.minOf { it.second.driveSeconds }
    assertTrue(quickestClosed < ranked.first().second.driveSeconds)
  }

  @Test
  fun never_offered_a_switch_onto_a_closed_road() {
    val f = ClosureFixture()
    val open = f.score(f.around)
    val closed = f.score("valhalla 0")
    // Driving the open way around: the A12 looks 13 min quicker on paper, but it is closed.
    assertNull(RouteChoice.betterThan(open, f.geom(f.around), listOf(0 to closed)) { f.geom("valhalla 0") })
  }

  /** Metres between two points (points within a few km). */
  private fun metres(a: LatLon, b: LatLon): Double {
    val r = 6_371_008.8
    val x = Math.toRadians(b.lon - a.lon) * r * kotlin.math.cos(Math.toRadians(a.lat))
    val y = Math.toRadians(b.lat - a.lat) * r
    return kotlin.math.hypot(x, y)
  }

  @Test
  fun closures_reported_twice_count_once() {
    val road = (0..300).map { LatLon(52.0 + it * 0.0001, 5.0) }
    val a = TrafficEvent("a", TrafficKind.ROAD_CLOSED, listOf(LatLon(52.010, 5.0), LatLon(52.015, 5.0)))
    val b = TrafficEvent("b", TrafficKind.ROAD_CLOSED, listOf(LatLon(52.012, 5.0), LatLon(52.018, 5.0)))
    val far = TrafficEvent("c", TrafficKind.ROAD_CLOSED, listOf(LatLon(52.0275, 5.0), LatLon(52.0295, 5.0)))
    assertEquals(1, RouteChoice.traffic(road, listOf(a, b)).second)
    assertEquals(2, RouteChoice.traffic(road, listOf(a, b, far)).second)
    // A jam reported twice over the same stretch: the bigger delay, once.
    val j1 = TrafficEvent("j1", TrafficKind.JAM, listOf(LatLon(52.002, 5.0), LatLon(52.008, 5.0)), delaySeconds = 300.0)
    val j2 = TrafficEvent("j2", TrafficKind.JAM, listOf(LatLon(52.003, 5.0), LatLon(52.008, 5.0)), delaySeconds = 240.0)
    assertEquals(300.0, RouteChoice.traffic(road, listOf(j1, j2)).first, 1e-6)
  }

  @Test
  fun a_closure_only_counts_in_its_valid_periods() {
    // Closed at night only, for a week: not at four in the afternoon.
    val night = Instant.parse("2026-12-06T22:00:00Z")..Instant.parse("2026-12-07T05:00:00Z")
    val e =
        TrafficEvent(
            "n", TrafficKind.ROAD_CLOSED, listOf(LatLon(52.0, 5.0), LatLon(52.01, 5.0)),
            start = Instant.parse("2026-12-01T22:00:00Z"), end = Instant.parse("2026-12-08T05:00:00Z"), periods = listOf(night))
    assertFalse(e.isActive(Instant.parse("2026-12-06T15:37:00Z")))
    assertTrue(e.isActive(Instant.parse("2026-12-06T23:00:00Z")))
    val except = e.copy(periods = emptyList(), exceptions = listOf(Instant.parse("2026-12-06T06:00:00Z")..Instant.parse("2026-12-06T21:00:00Z")))
    assertFalse(except.isActive(Instant.parse("2026-12-06T15:37:00Z")))
    assertTrue(except.isActive(Instant.parse("2026-12-06T22:00:00Z")))
  }

  @Test
  fun ndw_valid_and_exception_periods_are_read() {
    val xml =
        """<d2:payload xmlns:d2="x"><sit:situation><sit:situationRecord xsi:type="sit:RoadOrCarriagewayOrLaneManagement" id="w1">
          <sit:validity><com:validityTimeSpecification>
            <com:overallStartTime>2026-12-01T22:00:00Z</com:overallStartTime><com:overallEndTime>2026-12-08T05:00:00Z</com:overallEndTime>
            <com:validPeriod><com:startOfPeriod>2026-12-06T22:00:00Z</com:startOfPeriod><com:endOfPeriod>2026-12-07T05:00:00Z</com:endOfPeriod></com:validPeriod>
            <com:exceptionPeriod><com:startOfPeriod>2026-12-07T01:00:00Z</com:startOfPeriod><com:endOfPeriod>2026-12-07T02:00:00Z</com:endOfPeriod></com:exceptionPeriod>
          </com:validityTimeSpecification></sit:validity>
          <sit:locationReference><loc:gmlLineString><loc:posList>52.0 5.0 52.01 5.0</loc:posList></loc:gmlLineString></sit:locationReference>
          <sit:roadOrCarriagewayOrLaneManagementType>carriagewayClosures</sit:roadOrCarriagewayOrLaneManagementType>
        </sit:situationRecord></sit:situation></d2:payload>"""
    val parser = org.kxml2.io.KXmlParser()
    parser.setFeature(org.xmlpull.v1.XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
    parser.setInput(java.io.StringReader(xml))
    val e = NdwParser.parse(parser).single()
    assertEquals(TrafficKind.ROAD_CLOSED, e.kind)
    assertEquals(1, e.periods.size)
    assertEquals(1, e.exceptions.size)
    assertFalse(e.isActive(Instant.parse("2026-12-06T15:37:00Z")))
    assertTrue(e.isActive(Instant.parse("2026-12-06T23:00:00Z")))
    assertFalse(e.isActive(Instant.parse("2026-12-07T01:30:00Z")))
  }
}

/** The recorded trip of [RoadClosureTest], also used by the route-choice screenshot. */
internal class ClosureFixture {
  val json = JSONObject(javaClass.getResourceAsStream("/routes/woerden_apeldoorn_a12_closed.json")!!.bufferedReader().readText())
  val now: Instant = Instant.parse(json.getString("now"))
  val events =
      json.getJSONArray("events").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }.map { e ->
        val g = e.getJSONArray("geom")
        TrafficEvent(
            e.getString("id"),
            TrafficKind.valueOf(e.getString("kind")),
            (0 until g.length()).map { LatLon(g.getJSONArray(it).getDouble(0), g.getJSONArray(it).getDouble(1)) },
            bearingDeg = e.optDouble("bearing").takeIf { !it.isNaN() },
            delaySeconds = e.optDouble("delay").takeIf { !it.isNaN() },
            queueLengthM = e.optDouble("queue").takeIf { !it.isNaN() },
            start = e.optString("start").takeIf { it.isNotEmpty() }?.let(Instant::parse),
            end = e.optString("end").takeIf { it.isNotEmpty() }?.let(Instant::parse),
        )
      }.filter { it.isActive(now) }
  val routes = json.getJSONArray("routes").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }

  fun geom(label: String): List<LatLon> {
    val g = routes.first { it.getString("label") == label }.getJSONArray("geom")
    return (0 until g.length()).map { LatLon(g.getJSONArray(it).getDouble(0), g.getJSONArray(it).getDouble(1)) }
  }

  fun score(label: String): ScoredRoute {
    val r = routes.first { it.getString("label") == label }
    val (delay, closures) = RouteChoice.traffic(geom(label), events)
    return ScoredRoute(r.getDouble("duration"), r.getDouble("distance"), delay, closures)
  }

  val valhalla = listOf("valhalla 0", "valhalla 1", "valhalla 2")
  val oldAround = "old around (points on our carriageway only)"
  val around = "around (points on both carriageways)"

  /** "via A2" etc., as the route-choice card labels them. */
  fun via(labels: List<String>): List<String?> =
      RouteChoice.viaLabels(
          labels.map { l ->
            val st = routes.first { it.getString("label") == l }.getJSONArray("steps")
            (0 until st.length()).map { st.getJSONObject(it) }.map { RouteChoice.stepRoad(it.optString("name"), it.optString("instruction"), it.getDouble("distance")) }
          })
}
