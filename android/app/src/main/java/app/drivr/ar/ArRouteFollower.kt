package app.drivr.ar

/**
 * The route ahead of the car for each AR frame, from a [RouteOdometer]: a 2 m-step polyline in
 * local metres starting at the car, and how far ahead the next maneuver is.
 *
 * The route around the car is converted to local metres and its corners rounded only every
 * [REBUILD_M] or so; each frame just slices that, which keeps the per-frame cost tiny at any speed.
 */
class ArRouteFollower(route: List<LatLng>, clockNanos: () -> Long = System::nanoTime) {
  val odometer = RouteOdometer(route, clockNanos)

  /** Absolute position (m along the route) of the next maneuver. */
  private var maneuverS: Double? = null
  private var pendingManeuverS: Double? = null
  private var lastFixMs: Long? = null

  // Cached piece of route: [cache] starts at [cacheS] (its origin), 2 m steps.
  private var cache: List<Enu> = emptyList()
  private var cacheS = Double.NaN

  class Frame(
      /** Route ahead from the car, 2 m steps, car at the origin. */
      val ahead: List<Enu>,
      /** Metres along [ahead] to the next maneuver, null when unknown. */
      val maneuverAtM: Double?,
      /** Where the car is along the route, m. */
      val s: Double,
  )

  /**
   * A fix from the navigation state. [fixTimeMs] is the fix's own timestamp (to skip repeats);
   * [takenNanos] the moment it was measured on the System.nanoTime() clock.
   */
  fun onFix(
      p: LatLng,
      accuracyM: Double?,
      speedMps: Double?,
      courseDeg: Double?,
      takenNanos: Long,
      fixTimeMs: Long?,
      distanceToManeuverM: Double?,
      distanceRemainingM: Double?,
  ): Boolean {
    if (fixTimeMs != null && fixTimeMs == lastFixMs) return false
    lastFixMs = fixTimeMs
    val hint = distanceRemainingM?.let { (odometer.lengthM - it).coerceIn(0.0, odometer.lengthM) }
    val used = odometer.onFix(p, accuracyM, speedMps, courseDeg, takenNanos, hint)
    val sAtFix = odometer.filteredAt(takenNanos)
    // The engine's distance to the maneuver comes from its own snapped position, which follows
    // a GPS jump; only a fix we trusted says where the maneuver is.
    if (distanceToManeuverM != null && sAtFix != null && (used || maneuverS == null)) {
      val m = sAtFix + distanceToManeuverM
      val old = maneuverS
      // Same maneuver: steady it (the engine's distance jitters with its own snapping). A new one
      // (the step moved on): take it as it is.
      val pending = pendingManeuverS
      when {
        old == null -> maneuverS = m
        kotlin.math.abs(m - old) < 25.0 -> {
          maneuverS = old + 0.3 * (m - old)
          pendingManeuverS = null
        }
        // A different place: the step moved on, or the engine snapped to a GPS jump. Only when
        // the next fix says the same.
        pending != null && kotlin.math.abs(m - pending) < 25.0 -> {
          maneuverS = m
          pendingManeuverS = null
        }
        else -> pendingManeuverS = m
      }
    } else if (distanceToManeuverM == null) {
      maneuverS = null
      pendingManeuverS = null
    }
    return used
  }

  /** Where the route is for a frame drawn for the moment [nowNanos], or null without a position. */
  fun frame(nowNanos: Long, aheadM: Double = 400.0): Frame? {
    val s = odometer.shownAt(nowNanos) ?: return null
    if (cacheS.isNaN() || s < cacheS || s - cacheS > REBUILD_M || cache.size < 3) rebuild(s, aheadM)
    if (cache.size < 2) return null
    val ahead = reOrigin(sliceAlong(cache, s - cacheS, s - cacheS + aheadM))
    if (ahead.size < 2) return null
    // The maneuver can't be behind the car: once passed, it sits at the car until the next.
    val man = maneuverS?.let { (it - s).coerceAtLeast(0.0) }
    return Frame(ahead, man, s)
  }

  private fun rebuild(s: Double, aheadM: Double) {
    // From a little behind, so a corner the car is in keeps the same rounding as before.
    val raw = odometer.window(originS = s, fromS = s - 40.0, toS = s + aheadM + REBUILD_M + 20.0)
    val rounded = filletCorners(raw)
    // Start at the car's point: on the rounded line it's the closest point to the origin, looked
    // for only in the first stretch (a loop further on can't be mistaken for it).
    val dense = resample(rounded, 2.0)
    var best = 0
    var bestD = Double.MAX_VALUE
    for (i in 0 until minOf(dense.size, 40)) {
      val d = kotlin.math.hypot(dense[i].x, dense[i].y)
      if (d < bestD) {
        bestD = d
        best = i
      }
    }
    // Exactly where the origin falls on the segments either side of that point.
    var along = 0.0
    var walked = 0.0
    var bestProj = Double.MAX_VALUE
    for (i in 0 until minOf(dense.size - 1, best + 1)) {
      val a = dense[i]
      val b = dense[i + 1]
      val abx = b.x - a.x
      val aby = b.y - a.y
      val len2 = abx * abx + aby * aby
      val len = kotlin.math.sqrt(len2)
      if (i >= best - 1 && len2 > 1e-9) {
        val t = ((-a.x * abx - a.y * aby) / len2).coerceIn(0.0, 1.0)
        val d = kotlin.math.hypot(a.x + abx * t, a.y + aby * t)
        if (d < bestProj) {
          bestProj = d
          along = walked + t * len
        }
      }
      walked += len
    }
    cache = reOrigin(sliceAlong(dense, along))
    cacheS = s
  }

  companion object {
    /** Re-make the local route this often, m. */
    const val REBUILD_M = 40.0
  }
}

/** [line] as points every [stepM] along it (plus its last point). */
fun resample(line: List<Enu>, stepM: Double): List<Enu> {
  if (line.size < 2) return line
  val out = ArrayList<Enu>()
  out += line[0]
  var carry = 0.0
  for (i in 0 until line.size - 1) {
    val a = line[i]
    val b = line[i + 1]
    val len = kotlin.math.hypot(b.x - a.x, b.y - a.y)
    if (len < 1e-9) continue
    var d = stepM - carry
    while (d <= len) {
      out += a + (b - a) * (d / len)
      d += stepM
    }
    carry = len - (d - stepM)
  }
  if (carry > 0.05) out += line.last()
  return out
}
