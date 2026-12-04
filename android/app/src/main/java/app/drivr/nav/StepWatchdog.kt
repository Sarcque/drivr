package app.drivr.nav

/**
 * Last line of defence against a frozen trip: the instruction on screen is for a turn the car
 * has already driven past. That happened on the motorway (same "700 m, take the exit", same 30 km
 * and arrival time for minutes) when the navigation core missed the end of a step at speed.
 *
 * Fed with where the map-matched car is along the route and where the current step ends; when the
 * car has been well past that end for a moment, it says "advance now". Pure logic, no Android.
 */
class StepWatchdog(
    /** How far past the end of the step the car must be, m. */
    private val pastM: Double = 60.0,
    /** For how long, ms (so one odd fix can't skip an instruction). */
    private val forMs: Long = 2_000,
) {
  private var stepKey: Any? = null
  private var pastSinceMs: Long? = null

  /**
   * @param stepKey identifies the current step (changes when the core advances by itself).
   * @param stepEndM metres along the route where the current step ends.
   * @param carM metres along the route of the car, or null when it isn't on the route.
   * @return true when the current step should be skipped now.
   */
  fun check(stepKey: Any?, stepEndM: Double?, carM: Double?, nowMs: Long): Boolean {
    if (stepKey != this.stepKey) {
      this.stepKey = stepKey
      pastSinceMs = null
    }
    if (stepEndM == null || carM == null || carM < stepEndM + pastM) {
      pastSinceMs = null
      return false
    }
    val since = pastSinceMs ?: nowMs.also { pastSinceMs = it }
    if (nowMs - since < forMs) return false
    pastSinceMs = null
    return true
  }
}
