package app.drivr.location

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Map-matching for the navigation core: puts each fix *on* the route line while the car is
 * driving it, the way a car navigator does, and only lets the real position through once the car
 * has clearly left the route.
 *
 * Why: Ferrostar decides "this turn is done, next instruction" from the raw fix, and only when a
 * fix lands within 30 m of the exact end point of the step. At motorway speed (33 m/s, one fix a
 * second) with a few metres of GPS offset, that window is easily jumped over, and then the trip
 * freezes: same instruction, same distance, same arrival time, the car stuck on the old step. A
 * fix on the route line moves through every step end in order, so the window can't be missed.
 *
 * Also rides out GPS glitches at speed: a fix that jumps off the road (multipath under a gantry,
 * a sideways stray of 80 m) is not believed straight away; meanwhile the car carries on along the
 * route at its speed. Only after [offRouteAfterMs] of fixes away from the route (or driving
 * against it) does the real position go through, so the core can reroute.
 *
 * The horizontal accuracy is passed through unchanged (the AR view uses it to hide itself when GPS
 * is weak).
 */
class RouteMatcher(
    private val offRouteAfterMs: Long = 3_000,
    /** Fixes in a row needed (as well as the time) before believing the car left the route. */
    private val offRouteAfterFixes: Int = 3,
) {
  /** What the matcher made of one fix. */
  data class Result(
      /** The fix to hand to the navigation core. */
      val fix: Fix,
      /** True when [fix] was put on the route. */
      val onRoute: Boolean,
      /** Metres along the route (only when [onRoute]). */
      val progressM: Double?,
      /** Distance of the measured fix from the route, m (null without a route). */
      val offsetM: Double?,
  )

  private var track: RouteTrack? = null
  private var trackKey: Any? = null
  private var progress: Double? = null
  private var progressAtMs = 0L
  private var speed = 0.0
  private var awaySinceMs: Long? = null
  private var awayFixes = 0
  private var lastAwayMs: Long? = null
  private var lastAwayD: Double? = null
  private var off = false

  /** Total length of the current route, m (0 without one). */
  val routeLengthM: Double get() = track?.lengthM ?: 0.0

  /** The route being driven, or null when not navigating (then fixes pass through unchanged). */
  fun setRoute(points: List<Pair<Double, Double>>?, key: Any? = points) {
    if (key == trackKey) return
    trackKey = key
    track = points?.takeIf { it.size >= 2 }?.let(::RouteTrack)
    progress = null
    awaySinceMs = null
    awayFixes = 0
    lastAwayMs = null
    lastAwayD = null
    off = false
  }

  /** Metres along the current route of the point nearest (lat, lon), searched around [nearM]. */
  fun progressOf(lat: Double, lon: Double, nearM: Double?): Double? =
      track?.project(lat, lon, near = nearM, back = 3_000.0, ahead = 3_000.0)?.progressM

  fun match(fix: Fix): Result {
    val t = track ?: return Result(fix, onRoute = false, progressM = null, offsetM = null)
    val last = progress
    val dt = if (last == null) 0.0 else ((fix.timeMs - progressAtMs) / 1000.0).coerceIn(0.0, 10.0)
    val v = fix.speedMps?.takeIf { it.isFinite() && it >= 0 } ?: speed
    // Look around where the car should be now: a little behind, and well ahead at speed.
    val expected = last?.let { it + v * dt }
    val ahead = max(400.0, v * dt * 3 + 250.0)
    val p = t.project(fix.lat, fix.lon, near = expected, back = 150.0, ahead = ahead)

    // How far from the line still counts as "on it": GPS noise, wider roads at speed.
    val limit = (max(30.0, min(2.0 * fix.accuracyM, 60.0)))
    val roadBearing = t.bearingAt(p.progressM)
    val course = fix.bearingDeg
    val against =
        !fix.predicted && course != null && (fix.speedMps ?: 0.0) >= 3.0 && abs(angleDelta(roadBearing, course)) > 120.0
    // A jump along the route far beyond what the car can have driven (the line passing nearby
    // again further on, a stray fix) is not believed straight away either.
    // Allowance: the speed reading is off a little, the car brakes or speeds up meanwhile.
    val leap = expected != null && !off && abs(p.progressM - expected) > max(100.0, 60.0 + 0.3 * v * dt + dt * dt)
    val fits = p.distanceM <= limit && !against && !leap

    if (fits || fix.predicted) {
      lastAwayMs = null
      lastAwayD = null
      awaySinceMs = null
      awayFixes = 0
      off = false
      // Never slide back for GPS noise; a real reversal shows up as "against" above.
      val along = if (last != null && p.progressM < last && last - p.progressM < 25.0) last else p.progressM
      return onRoute(t, fix, along, v, p.distanceM)
    }

    // Away from the route (or against it). Believe it after a few seconds and a few fixes in a
    // row: a gap in the fixes starts the count again, and so does a position that is coming back
    // towards the route (the filter recovering from a stray fix, not a car driving off).
    val prevAt = lastAwayMs
    val prevD = lastAwayD
    lastAwayMs = fix.timeMs
    lastAwayD = p.distanceM
    if (prevAt == null || fix.timeMs - prevAt > 2_000) {
      awaySinceMs = fix.timeMs
      awayFixes = 0
    }
    val since = awaySinceMs ?: fix.timeMs.also { awaySinceMs = it }
    if (prevD == null || against || p.distanceM >= prevD - 5.0) awayFixes++
    if (off || (fix.timeMs - since >= offRouteAfterMs && awayFixes >= offRouteAfterFixes)) {
      off = true
      progress = null
      speed = v
      return Result(fix, onRoute = false, progressM = null, offsetM = p.distanceM)
    }
    // Not sure yet: carry on along the route at the car's speed (dead reckoning).
    val carried = (last ?: p.progressM) + v * dt
    return onRoute(t, fix, carried, v, p.distanceM)
  }

  private fun onRoute(t: RouteTrack, fix: Fix, along: Double, v: Double, offset: Double): Result {
    val at = along.coerceIn(0.0, t.lengthM)
    progress = at
    progressAtMs = fix.timeMs
    speed = v
    val (lat, lon) = t.positionAt(at)
    val out = fix.copy(lat = lat, lon = lon, bearingDeg = t.bearingAt(at), speedMps = fix.speedMps ?: v)
    return Result(out, onRoute = true, progressM = at, offsetM = offset)
  }
}
