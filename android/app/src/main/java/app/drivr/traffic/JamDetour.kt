package app.drivr.traffic

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot

/** A point on a road that the routing engine must not use, in the direction we drive it. */
data class AvoidPoint(val at: LatLon, val headingDeg: Double)

/**
 * What one request for a way around asks the routing engine to skip: [points] (Valhalla
 * `exclude_locations`, one carriageway each) and [boxes] (small squares for `exclude_polygons`,
 * whatever road runs through them, for when points alone don't do it).
 */
data class Avoid(val points: List<AvoidPoint>, val boxes: List<LatLon> = emptyList())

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

  /** Valhalla's own limit; only the second try (around a closure) uses the last ten. */
  const val SERVER_LIMIT = 50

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

  /**
   * Points around the costly traffic on [route], or empty when there is nothing worth avoiding.
   *
   * A closure is excluded along its own lines, and along every closure that runs beside it the
   * same way: NDW reports a closed motorway per carriageway (A12 at Utrecht: main and parallel
   * carriageway apart), and points on only the one we drive just move the route over to the
   * other, closed just the same. Those go first, then the jams.
   */
  fun avoidPointsFor(route: List<LatLon>, events: List<TrafficEvent>): List<AvoidPoint> {
    val stretches = worthAvoiding(route, events)
    if (route.size < 2 || stretches.isEmpty()) return emptyList()
    val closed = RouteChoice.closedStretches(stretches)
    val closures =
        (stretches.filter { it.event.kind == TrafficKind.ROAD_CLOSED } + RouteChoice.closuresAlongside(route, events, closed))
            .filter { it.distanceM < LOOK_AHEAD_M }
            .distinctBy { it.event.id }
    val car = route.first()
    val out = ArrayList<AvoidPoint>()
    for (c in closures) {
      for (p in alongLine(c.event.geometry, SPACING_M)) {
        if (metres(p.at, car) >= NEAR_CAR_M && out.none { metres(it.at, p.at) < 50 && angle(it.headingDeg, p.headingDeg) < 30 }) out += p
      }
    }
    val jams = stretches.filter { it.event.kind != TrafficKind.ROAD_CLOSED }
    return (out.take(MAX_POINTS) + avoidPoints(route, jams)).take(MAX_POINTS)
  }

  /**
   * When the way around ([aroundRoute], asked for with [previous]) still runs into a closure, the
   * points for a second try: the first ones plus those for the closures on the new route. Null
   * when it is open (or there's no room for more points).
   */
  fun secondTry(previous: List<AvoidPoint>, aroundRoute: List<LatLon>, events: List<TrafficEvent>): List<AvoidPoint>? {
    val (_, closures) = RouteChoice.traffic(aroundRoute, events)
    if (closures == 0) return null
    val more =
        avoidPointsFor(aroundRoute, events.filter { it.kind == TrafficKind.ROAD_CLOSED }).filter { p ->
          previous.none { metres(it.at, p.at) < 50 && angle(it.headingDeg, p.headingDeg) < 30 }
        }
    if (more.isEmpty()) return null
    val room = SERVER_LIMIT - previous.size
    if (room <= 0) return null
    return previous + more.take(room)
  }

  /** Requests for a way around, at most: points, more points, then boxes. */
  const val MAX_TRIES = 4

  /** Half the side of a box on a closed road: 25 m covers the carriageway and the one beside it. */
  const val BOX_HALF_M = 25.0

  /** Valhalla's default outline limit for all exclude polygons together is 10 km. */
  const val MAX_BOXES = 30

  /**
   * Asks [ask] for ways around the costly traffic on [quickest] until one has no closure on it, and
   * returns it; if none is open after [MAX_TRIES], the one with the fewest closures (null when no
   * answer came at all, or there was nothing to avoid).
   *
   * 1. Points on the closed carriageways and the jams ([avoidPointsFor]).
   * 2. When the answer still hits a closure, those closures' points too ([secondTry]), again.
   * 3. When points don't get us off the closed road (the server ignores or mis-snaps them, or
   *    there is no room for more), small boxes on every closed line seen so far, so no road
   *    through them can be used at all.
   *
   * A closed road is never something to drive over: this keeps trying before giving up.
   */
  suspend fun <R> findOpenWay(
      quickest: List<LatLon>,
      events: List<TrafficEvent>,
      geometryOf: (R) -> List<LatLon>,
      log: (String) -> Unit = {},
      /** False once there's no time for another try: the best answer so far is returned. */
      moreTime: () -> Boolean = { true },
      ask: suspend (Avoid) -> R?,
  ): R? {
    var points = avoidPointsFor(quickest, events)
    if (points.isEmpty()) return null
    val closedLines = LinkedHashMap<String, List<LatLon>>()
    fun remember(route: List<LatLon>) {
      val costly = RouteChoice.costly(route, events)
      val stretches = RouteChoice.closedStretches(costly)
      (costly.filter { it.event.kind == TrafficKind.ROAD_CLOSED } + RouteChoice.closuresAlongside(route, events, stretches))
          .forEach { closedLines[it.event.id] = it.event.geometry }
    }
    remember(quickest)
    var best: R? = null
    var bestClosures = Int.MAX_VALUE
    var boxes = emptyList<LatLon>()
    for (attempt in 1..MAX_TRIES) {
      if (attempt > 1 && !moreTime()) break
      val avoid = Avoid(points, boxes)
      val answer = ask(avoid)
      if (answer == null) {
        log("Way around, try $attempt (${points.size} points, ${boxes.size} boxes): no answer")
        // A server that refuses the points may still take boxes (without the points).
        if (boxes.isNotEmpty() || closedLines.isEmpty()) break
        boxes = boxesOn(closedLines.values)
        points = emptyList()
        continue
      }
      val route = geometryOf(answer)
      val (_, closures) = RouteChoice.traffic(route, events)
      log("Way around, try $attempt (${points.size} points, ${boxes.size} boxes): $closures closed stretch(es)")
      if (closures < bestClosures) {
        best = answer
        bestClosures = closures
      }
      if (closures == 0) return answer
      remember(route)
      val more = if (boxes.isEmpty()) secondTry(points, route, events) else null
      if (more != null && more.size > points.size) {
        points = more
      } else {
        val next = boxesOn(closedLines.values)
        if (next == boxes || next.isEmpty()) break
        boxes = next
      }
    }
    return best
  }

  /**
   * Box centres on [lines] (closed carriageways): a quarter, half and three quarters along each,
   * so no route can use the closed road, but the junctions at its ends stay open.
   */
  fun boxesOn(lines: Collection<List<LatLon>>): List<LatLon> {
    val out = ArrayList<LatLon>()
    for (l in lines) {
      if (l.size < 2) continue
      val line = Line(l)
      val fractions = if (line.length < 600) listOf(0.5) else listOf(0.25, 0.5, 0.75)
      for (f in fractions) {
        val p = line.at(line.length * f)?.at ?: continue
        if (out.none { metres(it, p) < 2 * BOX_HALF_M }) out += p
      }
    }
    return out.take(MAX_BOXES)
  }

  /**
   * Points every [spacing] metres along [line] (an event's own geometry), heading the way it runs.
   * Wider spacing for long lines, so one closure can't use up all [MAX_POINTS].
   */
  internal fun alongLine(line: List<LatLon>, spacing: Double): List<AvoidPoint> {
    if (line.size < 2) return emptyList()
    val l = Line(line)
    if (l.length <= 0) return emptyList()
    val step = maxOf(spacing, l.length / (MAX_POINTS / 2))
    val n = maxOf(1, (l.length / step).toInt())
    return (0..n).mapNotNull { l.at(l.length * it / n) }
  }

  private fun metres(a: LatLon, b: LatLon): Double {
    val p = xy(b, a)
    return hypot(p[0], p[1])
  }

  private fun angle(a: Double, b: Double): Double {
    val d = kotlin.math.abs(a - b) % 360
    return if (d > 180) 360 - d else d
  }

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
