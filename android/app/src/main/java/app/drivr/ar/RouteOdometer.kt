package app.drivr.ar

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Where the car is along the route, in metres from its start, at any moment: the AR view's
 * position, made for what a phone's GPS really does at motorway speed.
 *
 * What went wrong before: the AR view re-placed the car at every fix and moved it on between fixes
 * with the fix's own speed. On phones that leave the speed out (Location.speed missing, the map
 * shows "–") the carpet stood still for a second and then jumped 30 m at 110 km/h; a delayed or
 * missing fix froze it after 2.5 s; a fix that jumped back or sideways dragged the carpet with it;
 * and the closest point was searched over the whole route, so where the route passes close to
 * itself (an exit loop, an overpass) the carpet could land on the wrong part of it.
 *
 * Here instead:
 * - The car's position is a distance along the route with a speed, filtered over the fixes
 *   (alpha-beta). The speed comes from the fixes themselves when the phone doesn't report one.
 * - A fix is only looked up near where the car should be by now, so the route crossing itself
 *   can't pull it away. Fixes that disagree wildly (multipath jumps) are skipped; only several in
 *   a row that agree with each other move the car there.
 * - Between and without fixes the car carries on at its speed (tunnels, GPS hiccups) for up to
 *   [MAX_COAST_S], and is "lost" only after that.
 * - What is drawn never runs backwards and never jumps: a correction is spread over ~0.7 s.
 *
 * Not thread-safe; used from the main thread only. Times are System.nanoTime().
 */
class RouteOdometer(route: List<LatLng>, private val clockNanos: () -> Long = System::nanoTime) {
  private val lat = DoubleArray(route.size) { route[it].lat }
  private val lng = DoubleArray(route.size) { route[it].lng }
  /** Metres along the route at each vertex. */
  private val cum = DoubleArray(route.size)

  init {
    for (i in 1 until route.size) cum[i] = cum[i - 1] + groundDistance(i - 1, i)
  }

  val lengthM: Double
    get() = if (cum.isEmpty()) 0.0 else cum.last()

  // Filter state, valid at [stateNanos].
  private var s: Double? = null
  private var v = 0.0
  private var stateNanos = 0L
  private var lastAcceptNanos = 0L
  private var lastFixNanos = 0L
  private var hasReportedSpeed = false

  // Rejected fixes, to tell a run of bad fixes from the car really being somewhere else.
  private val rejected = ArrayList<Pair<Double, Long>>()

  // What is drawn: the filter plus a correction that fades out, never backwards.
  private var shownOffset = 0.0
  private var shownNanos = 0L
  private var lastShown: Double? = null

  /** Distance of the last fix from the route line, metres (for "off route" sanity). */
  var lastOffsetM = 0.0
    private set

  /** Last fixes, for diagnostics and tests. */
  var accepted = 0
    private set
  var skipped = 0
    private set

  /** Filtered speed along the route, m/s. */
  fun speedMps(): Double = v

  /** Whether the position is known at all. */
  val started: Boolean
    get() = s != null

  /**
   * Seconds since the last fix that fitted; the car has been carried on blind for that long.
   * Infinite before the first one.
   */
  fun blindForS(nowNanos: Long): Double =
      if (lastAcceptNanos == 0L) Double.POSITIVE_INFINITY else (nowNanos - lastAcceptNanos) / 1e9

  /** Too long without a usable fix to say where the car is. */
  fun lost(nowNanos: Long): Boolean = s == null || blindForS(nowNanos) > MAX_COAST_S

  /**
   * A fix.
   *
   * @param takenNanos when it was measured (arrival minus its age), System.nanoTime() clock.
   * @param speedMps the receiver's speed, null when the phone doesn't give one.
   * @param courseDeg the receiver's course, null when not given (only used to choose between
   *   parts of the route that pass close to each other, before the car is placed).
   * @param hintS where the navigation engine thinks the car is along the route, if known.
   * @return whether the fix was used.
   */
  fun onFix(
      p: LatLng,
      accuracyM: Double?,
      speedMps: Double?,
      courseDeg: Double?,
      takenNanos: Long,
      hintS: Double? = null,
  ): Boolean {
    if (cum.size < 2) return false
    // Out of order or a repeat of the last one (the UI state changes for other reasons too).
    if (lastFixNanos != 0L && takenNanos <= lastFixNanos) return false
    lastFixNanos = takenNanos
    val acc = (accuracyM ?: 10.0).coerceIn(3.0, 200.0)
    val gpsSpeed = speedMps?.takeIf { it.isFinite() && it in 0.0..90.0 }
    if (gpsSpeed != null) hasReportedSpeed = true

    val cur = s
    if (cur == null) {
      val m = project(p, 0.0, lengthM, courseDeg, hintS) ?: return false
      if (m.second > max(60.0, 3 * acc)) return false
      place(m.first, gpsSpeed ?: 0.0, takenNanos)
      lastOffsetM = m.second
      accepted++
      return true
    }

    val dt = ((takenNanos - stateNanos) / 1e9).coerceIn(0.0, MAX_COAST_S)
    val predicted = (cur + v * dt).coerceAtMost(lengthM)
    // Only near where the car should be: the route crossing or running beside itself further on
    // or further back can't capture it. Wider the longer we've been blind and the faster we go.
    val blind = ((takenNanos - lastAcceptNanos) / 1e9).coerceAtLeast(0.0)
    val reach = 120.0 + 2 * acc + v * (1.0 + 0.3 * blind)
    val m = project(p, predicted - reach, predicted + reach, null, predicted)
    if (m == null) {
      skip(Double.NaN, takenNanos)
      return false
    }
    val (meas, offset) = m
    lastOffsetM = offset
    val innovation = meas - predicted
    // How far a good fix can be from the prediction: GPS error, plus speed uncertainty over the
    // time since the last good one.
    val gate = 20.0 + 2.0 * acc + (if (hasReportedSpeed) 0.15 else 0.4) * v * min(blind, 4.0) + 3.0 * blind
    // The first few fixes: the speed is still being learned (it starts at 0 without a reported
    // speed), so allow for a car already doing 120.
    val learning = if (accepted < 4) 35.0 * min(blind, 2.0) else 0.0
    val tooFarFromRoad = offset > max(45.0, 3.0 * acc)
    if (abs(innovation) > gate + learning || tooFarFromRoad) {
      skip(if (tooFarFromRoad) Double.NaN else meas, takenNanos)
      // A run of fixes that agree with each other (moving like a car would) but not with us: we
      // were wrong, not they. Move there.
      if (rejected.size >= 3 && rejectedAgree()) {
        val (lastMeas, lastT) = rejected.last()
        val (prevMeas, prevT) = rejected[rejected.size - 2]
        val dtR = (lastT - prevT) / 1e9
        val vr = if (dtR > 0.2) ((lastMeas - prevMeas) / dtR).coerceIn(0.0, 70.0) else v
        relocate(lastMeas, gpsSpeed ?: vr, takenNanos)
      }
      return false
    }
    rejected.clear()

    // Alpha-beta update. Gains a bit higher when the fix is precise.
    val dtMeas = ((takenNanos - lastAcceptNanos) / 1e9).coerceIn(0.2, 5.0)
    val alpha = if (acc <= 8) 0.55 else if (acc <= 20) 0.35 else 0.15
    // Speed learned from positions: only from decent fixes, gently.
    val beta = (if (hasReportedSpeed) 0.08 else 0.25) * (alpha / 0.55)
    val newS = predicted + alpha * innovation
    var newV = v + beta * innovation / dtMeas
    if (gpsSpeed != null) {
      // The receiver's Doppler speed is far better than differences of positions.
      newV += 0.6 * (gpsSpeed - newV)
    }
    // A car can't brake or speed up faster than about 0.8 g: one odd fix can't stop it dead
    // (which is what made the carpet fall behind and then jump).
    val dvMax = 8.0 * dtMeas
    newV = newV.coerceIn(v - dvMax, v + dvMax).coerceIn(0.0, 70.0)
    // A near-zero reported speed is a stop: don't creep on.
    if (gpsSpeed != null && gpsSpeed < 0.4) newV = 0.0
    commit(newS, newV, takenNanos, predicted)
    lastAcceptNanos = takenNanos
    accepted++
    return true
  }

  /**
   * Where to draw the car at [nowNanos], metres along the route. Smooth, never backwards, carried
   * on at the filtered speed while there are no fixes (up to [MAX_COAST_S]). Null before the
   * first fix.
   */
  fun shownAt(nowNanos: Long): Double? {
    val cur = s ?: return null
    val dt = ((nowNanos - stateNanos) / 1e9).coerceIn(0.0, MAX_COAST_S)
    // Blind for long: ease off a little, a car in a tunnel doesn't speed up and an overestimate
    // runs ahead of the real road.
    val filtered = cur + v * min(dt, 6.0) + 0.97 * v * max(0.0, dt - 6.0)
    val fade = if (shownNanos == 0L) 0.0 else ((nowNanos - shownNanos) / 1e9).coerceAtLeast(0.0)
    val offset = shownOffset * exp(-fade / CORRECTION_TAU_S)
    var out = (filtered + offset).coerceIn(0.0, lengthM)
    val prev = lastShown
    if (prev != null && out < prev) out = prev
    lastShown = out
    return out
  }

  /** The filter's own estimate at [nanos], without the smoothing of what is drawn. */
  fun filteredAt(nanos: Long): Double? {
    val cur = s ?: return null
    return (cur + v * ((nanos - stateNanos) / 1e9).coerceIn(0.0, MAX_COAST_S)).coerceIn(0.0, lengthM)
  }

  private fun place(at: Double, speed: Double, t: Long) {
    s = at
    v = speed
    stateNanos = t
    lastAcceptNanos = t
    shownOffset = 0.0
    shownNanos = 0L
    lastShown = null
    rejected.clear()
  }

  /** Car was somewhere else after all: move there at once (a visible jump is right here). */
  private fun relocate(at: Double, speed: Double, t: Long) {
    place(at, speed, t)
    accepted++
  }

  private fun commit(newS: Double, newV: Double, t: Long, predicted: Double) {
    // Keep what is drawn where it was, and let the difference fade.
    val shownBefore = lastShown
    s = newS
    v = newV
    stateNanos = t
    if (shownBefore != null) {
      val now = clockNanos().coerceAtLeast(t)
      val filteredNow = newS + newV * ((now - t) / 1e9)
      val delta = shownBefore - filteredNow
      // A small step backwards is absorbed (the shown position waits); a big one is real.
      shownOffset = delta.coerceIn(-60.0, 60.0)
      shownNanos = now
      if (delta > 60.0) lastShown = filteredNow + 60.0
    }
    if (abs(newS - predicted) > 200) lastShown = null
  }

  private fun skip(meas: Double, t: Long) {
    skipped++
    if (meas.isNaN()) {
      rejected.clear()
      return
    }
    rejected += meas to t
    if (rejected.size > 4) rejected.removeAt(0)
  }

  /** The last three rejected fixes move forward like a car: plausible spacing for their times. */
  private fun rejectedAgree(): Boolean {
    val r = rejected.takeLast(3)
    for (i in 1 until r.size) {
      val dt = (r[i].second - r[i - 1].second) / 1e9
      val ds = r[i].first - r[i - 1].first
      if (dt <= 0 || dt > 6) return false
      if (ds < -15 || ds > 70 * dt + 20) return false
    }
    return true
  }

  /**
   * Closest point of the route to [p] between [fromS] and [toS]: (metres along, metres off). When
   * [courseDeg] is given, parts running the other way count as further away; with [nearS], of
   * two about equally close parts the one nearer [nearS] wins.
   */
  internal fun project(p: LatLng, fromS: Double, toS: Double, courseDeg: Double?, nearS: Double?): Pair<Double, Double>? {
    if (cum.size < 2) return null
    val i0 = max(0, segmentAt(max(0.0, fromS)))
    val i1 = min(cum.size - 2, segmentAt(min(lengthM, toS)))
    var bestScore = Double.MAX_VALUE
    var best: Pair<Double, Double>? = null
    val cosLat = cos(Math.toRadians(p.lat))
    for (i in i0..i1) {
      // Segment in metres around p.
      val ax = Math.toRadians(lng[i] - p.lng) * EARTH_RADIUS_M * cosLat
      val ay = Math.toRadians(lat[i] - p.lat) * EARTH_RADIUS_M
      val bx = Math.toRadians(lng[i + 1] - p.lng) * EARTH_RADIUS_M * cosLat
      val by = Math.toRadians(lat[i + 1] - p.lat) * EARTH_RADIUS_M
      val abx = bx - ax
      val aby = by - ay
      val len2 = abx * abx + aby * aby
      val t = if (len2 < 1e-9) 0.0 else ((-ax * abx - ay * aby) / len2).coerceIn(0.0, 1.0)
      val d = hypot(ax + abx * t, ay + aby * t)
      val along = cum[i] + (cum[i + 1] - cum[i]) * t
      var score = d
      if (courseDeg != null && len2 > 1.0) {
        val segBearing = Math.toDegrees(kotlin.math.atan2(abx, aby))
        if (abs(angleDiffDeg(segBearing, courseDeg)) > 100) score += 60.0
      }
      if (nearS != null) score += abs(along - nearS) * 0.02
      if (score < bestScore) {
        bestScore = score
        best = along to d
      }
    }
    return best
  }

  /**
   * The route from [fromS] to [toS] in local metres, with the point at [originS] as the origin.
   * Corners are kept as the route has them; the caller rounds them.
   */
  fun window(originS: Double, fromS: Double, toS: Double): List<Enu> {
    if (cum.size < 2) return emptyList()
    val origin = pointAt(originS)
    val out = ArrayList<Enu>()
    out += pointAt(max(0.0, fromS)).toEnu(origin)
    var i = segmentAt(max(0.0, fromS)) + 1
    while (i < cum.size && cum[i] < toS) {
      if (cum[i] > fromS) out += LatLng(lat[i], lng[i]).toEnu(origin)
      i++
    }
    if (toS < lengthM) out += pointAt(toS).toEnu(origin) else out += LatLng(lat.last(), lng.last()).toEnu(origin)
    return out
  }

  /** The route's point [atS] metres from its start. */
  fun pointAt(atS: Double): LatLng {
    val i = segmentAt(atS.coerceIn(0.0, lengthM))
    if (i >= cum.size - 1) return LatLng(lat.last(), lng.last())
    val len = cum[i + 1] - cum[i]
    val t = if (len < 1e-9) 0.0 else ((atS - cum[i]) / len).coerceIn(0.0, 1.0)
    return LatLng(lat[i] + (lat[i + 1] - lat[i]) * t, lng[i] + (lng[i + 1] - lng[i]) * t)
  }

  /** Index of the segment containing [atS] (binary search). */
  private fun segmentAt(atS: Double): Int {
    if (cum.size < 2) return 0
    var lo = 0
    var hi = cum.size - 1
    while (hi - lo > 1) {
      val mid = (lo + hi) ushr 1
      if (cum[mid] <= atS) lo = mid else hi = mid
    }
    return lo
  }

  private fun groundDistance(i: Int, j: Int): Double {
    val cosLat = cos(Math.toRadians((lat[i] + lat[j]) / 2))
    val dx = Math.toRadians(lng[j] - lng[i]) * EARTH_RADIUS_M * cosLat
    val dy = Math.toRadians(lat[j] - lat[i]) * EARTH_RADIUS_M
    return hypot(dx, dy)
  }

  companion object {
    /** Carry on without fixes this long (a long tunnel), then say the position is lost. */
    const val MAX_COAST_S = 45.0

    /** How quickly a correction is worked off in what is drawn. */
    const val CORRECTION_TAU_S = 0.7
  }
}
