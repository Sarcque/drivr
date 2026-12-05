package app.drivr.location

/**
 * Everything between the phone's measurements and the position the app uses, in one place and
 * without Android, so the live provider and replays of recorded or simulated drives run exactly
 * the same code:
 *
 * GPS fix → [FixFilter] (helped by the gyro/accelerometer turn and speed change, [InertialNav])
 * → out. Once a second, when GPS has gone quiet: [TunnelBridge] along the route (as far as the
 * sensors say the car went), or without a route [InertialNav]'s own dead reckoning.
 *
 * [useSensors] false gives the GPS-only behaviour (phones without a gyroscope, and comparisons).
 */
class LocationPipeline(private val useSensors: Boolean = true) {
  val filter = FixFilter()
  val bridge = TunnelBridge()
  val inertial = InertialNav()

  /** Last accepted, cleaned-up real fix. */
  val last: Fix?
    get() = filter.last

  fun reset() {
    filter.reset()
    inertial.reset()
  }

  fun setRoute(points: List<Pair<Double, Double>>?, key: Any?) = bridge.setRoute(points, key)

  /** A measured fix: the cleaned-up one to pass on, or null when it is dropped. */
  fun onMeasured(raw: Fix): Fix? {
    val motion = if (useSensors) inertial.motionBetween(filter.lastFixTimeMs, raw.timeMs) else null
    val out = filter.accept(raw, motion) ?: return null
    bridge.onRealFix(out)
    if (useSensors) inertial.onFix(out)
    return out
  }

  /** Called about once a second: a predicted fix when GPS has been quiet for a while, else null. */
  fun tick(nowMs: Long): Fix? {
    if (!useSensors) return bridge.predict(nowMs)
    val travel = bridge.anchorTimeMs?.let(inertial::travelSince)
    return bridge.predict(nowMs, travel) ?: inertial.predict(nowMs)
  }
}
