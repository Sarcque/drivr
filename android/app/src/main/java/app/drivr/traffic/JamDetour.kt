package app.drivr.traffic

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot

/** A point on a road that the routing engine must not use, in the direction we drive it. */
data class AvoidPoint(val at: LatLon, val headingDeg: Double)

/**
 * Valhalla routes without live traffic, and its alternatives are picked without it too: when all
 * of them share the jammed motorway, there is nothing to choose from. This asks for a way around
 * on purpose. The jammed (or closed) stretches of the quickest route are turned into points the
 * routing engine must skip (Valhalla `exclude_locations`, with the heading so only our
 * carriageway is excluded, not the free-flowing other side). The route that comes back is then
 * scored with live traffic like any other, so it is only offered when it is really quicker.
 */
object JamDetour {
  /** A jam is worth routing around from this delay on; a closure always is. */
  const val MIN_DELAY_S = 2 * 60.0

  /** One point every this many metres along a jam, so a detour can't drop back in halfway. */
  const val SPACING_M = 400.0

  /** Valhalla's default limit is 50 exclude locations. */
  const val MAX_POINTS = 40

  /** Points this close to the car are left out: excluding the road we are on gives no route. */
  const val NEAR_CAR_M = 250.0

  /** Only jams that start within this distance; further ones will have changed by then. */
  const val LOOK_AHEAD_M = 120_000.0

  /** The jams and closures on [route] worth going around. */
  fun worthAvoiding(route: List<LatLon>, events: List<TrafficEvent>): List<TrafficAhead> =
      RouteChoice.costly(route, events).filter { a ->
        a.distanceM < LOOK_AHEAD_M &&
            (a.event.kind == TrafficKind.ROAD_CLOSED || RouteChoice.delayOf(a) >= MIN_DELAY_S)
      }

  /**
   * Points along [route] (from the car on) that cover [stretches]: start, end, and every
   * [SPACING_M] (or wider, for long jams) between. The biggest delays first when there are more than [MAX_POINTS].
   */
  fun avoidPoints(route: List<LatLon>, stretches: List<TrafficAhead>): List<AvoidPoint> {
    if (route.size < 2 || stretches.isEmpty()) return emptyList()
    val line = Line(route)
    val out = ArrayList<AvoidPoint>()
    val byCost = stretches.sortedByDescending { if (it.event.kind == TrafficKind.ROAD_CLOSED) Double.MAX_VALUE else RouteChoice.delayOf(it) }
    // Long jams get wider spacing so all of them fit in the limit (two ends each, plus the middle).
    val total = byCost.sumOf { (minOf(it.endM ?: 0.0, line.length) - maxOf(it.distanceM, NEAR_CAR_M)).coerceAtLeast(0.0) }
    val spacing = maxOf(SPACING_M, total / (MAX_POINTS - 2 * byCost.size).coerceAtLeast(1))
    for (a in byCost) {
      val from = maxOf(a.distanceM, NEAR_CAR_M)
      val to = minOf(a.endM ?: a.distanceM, line.length)
      if (to < from) {
        // A point event (accident) or a jam we're already almost through.
        if (a.endM == null && a.distanceM >= NEAR_CAR_M) line.at(a.distanceM)?.let(out::add)
        continue
      }
      val n = maxOf(1, ((to - from) / spacing).toInt())
      for (k in 0..n) line.at(from + (to - from) * k / n)?.let(out::add)
      if (out.size >= MAX_POINTS) break
    }
    return out.take(MAX_POINTS)
  }

  /** Points around the costly traffic on [route], or empty when there is nothing worth avoiding. */
  fun avoidPointsFor(route: List<LatLon>, events: List<TrafficEvent>): List<AvoidPoint> =
      avoidPoints(route, worthAvoiding(route, events))

  /** A polyline in local metres, to find the point (and heading) at a distance along it. */
  private class Line(route: List<LatLon>) {
    private val pts = route
    private val o = route.first()
    private val xy = route.map { xy(it, o) }
    private val cum = DoubleArray(route.size).also { c -> for (i in 1 until xy.size) c[i] = c[i - 1] + hypot(xy[i][0] - xy[i - 1][0], xy[i][1] - xy[i - 1][1]) }
    val length = cum.last()

    fun at(d: Double): AvoidPoint? {
      if (d < 0 || d > length) return null
      var i = cum.indexOfFirst { it >= d }.coerceAtLeast(1)
      // Skip zero-length segments so the heading is defined.
      while (i < cum.size - 1 && cum[i] == cum[i - 1]) i++
      val seg = cum[i] - cum[i - 1]
      if (seg <= 0) return null
      val t = ((d - cum[i - 1]) / seg).coerceIn(0.0, 1.0)
      val a = pts[i - 1]
      val b = pts[i]
      val heading = (Math.toDegrees(atan2(xy[i][0] - xy[i - 1][0], xy[i][1] - xy[i - 1][1])) + 360) % 360
      return AvoidPoint(LatLon(a.lat + (b.lat - a.lat) * t, a.lon + (b.lon - a.lon) * t), heading)
    }
  }

  private fun xy(p: LatLon, o: LatLon): DoubleArray {
    val r = 6_371_008.8
    return doubleArrayOf(
        Math.toRadians(p.lon - o.lon) * r * cos(Math.toRadians(o.lat)),
        Math.toRadians(p.lat - o.lat) * r,
    )
  }
}
