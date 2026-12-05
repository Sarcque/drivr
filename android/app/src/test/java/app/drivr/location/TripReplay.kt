package app.drivr.location

import java.io.File
import kotlin.math.abs

/**
 * Replays a trip in the trip recorder's format (one JSON object per line, see [TripRecorder]):
 * the `raw` fixes and `imu` samples go through [LocationPipeline] exactly as on the phone, with a
 * tick every second, and [DisplayAnimator] is run at 30 frames a second on what comes out.
 *
 * Works for trips recorded in the car (Settings › Developer › Record trips) as well as for the
 * simulated ones in [SensorFusionDriveTest].
 */
class TripReplay(private val useSensors: Boolean, private val route: List<Pair<Double, Double>>? = null) {
  sealed interface Event { val t: Long }
  data class Raw(override val t: Long, val fix: Fix, val deliveredAt: Long) : Event
  data class Imu(override val t: Long, val yaw: Double, val a1: Double, val a2: Double, val vib: Double) : Event

  /** What the screen showed at [t]. */
  data class Frame(val t: Long, val lat: Double, val lon: Double, val bearingDeg: Double?, val speedMps: Double)

  class Result(val out: List<Fix>, val frames: List<Frame>, val pipeline: LocationPipeline)

  fun run(events: List<Event>, frameEveryMs: Long = 33): Result {
    val p = LocationPipeline(useSensors)
    p.setRoute(route, route)
    val anim = DisplayAnimator().apply { setRoute(route, route) }
    val out = ArrayList<Fix>()
    val frames = ArrayList<Frame>()
    // Deliveries in arrival order (GPS arrives a little after it is measured).
    val queue = events.sortedBy { if (it is Raw) it.deliveredAt else it.t }
    if (queue.isEmpty()) return Result(out, frames, p)
    var nextTick = queue.first().t + 1000
    var nextFrame = queue.first().t
    val end = queue.last().let { if (it is Raw) it.deliveredAt else it.t }

    fun emit(f: Fix, now: Long) {
      out += f
      anim.onFix(f.lat, f.lon, f.speedMps, f.bearingDeg, now, followRoute = route != null)
    }

    fun advanceTo(now: Long) {
      while (true) {
        val next = minOf(nextTick, nextFrame)
        if (next > now) break
        if (next == nextTick) {
          p.tick(nextTick)?.let { emit(it, nextTick) }
          nextTick += 1000
        } else {
          val rate = if (useSensors && p.inertial.active) p.inertial.turnRateDegPerS else null
          anim.frame(nextFrame, rate)?.let { frames += Frame(nextFrame, it.lat, it.lon, it.bearingDeg, it.speedMps) }
          nextFrame += frameEveryMs
        }
      }
    }

    for (e in queue) {
      val at = if (e is Raw) e.deliveredAt else e.t
      advanceTo(at)
      when (e) {
        is Imu -> if (useSensors) p.inertial.onMotion(e.t, e.yaw, e.a1, e.a2, e.vib)
        is Raw -> p.onMeasured(e.fix)?.let { emit(it, at) }
      }
    }
    advanceTo(end)
    return Result(out, frames, p)
  }

  companion object {
    /** Reads a recorded trip. GPS delivery delay isn't recorded; [deliveryDelayMs] is assumed. */
    fun read(file: File, deliveryDelayMs: Long = 0): List<Event> = parse(file.readLines(), deliveryDelayMs)

    fun parse(lines: List<String>, deliveryDelayMs: Long = 0): List<Event> =
        lines.mapNotNull { line ->
          val m = fields(line)
          val t = m["t"]?.toDoubleOrNull()?.toLong() ?: return@mapNotNull null
          when (m["k"]) {
            "raw" ->
                Raw(
                    t,
                    Fix(
                        lat = m["lat"]!!.toDouble(),
                        lon = m["lon"]!!.toDouble(),
                        accuracyM = m["acc"]?.toDoubleOrNull() ?: 50.0,
                        speedMps = m["spd"]?.toDoubleOrNull(),
                        bearingDeg = m["brg"]?.toDoubleOrNull()?.takeIf { (m["spd"]?.toDoubleOrNull() ?: 0.0) > 0.5 },
                        timeMs = t,
                    ),
                    t + deliveryDelayMs,
                )
            "imu" ->
                Imu(t, m["yaw"]!!.toDouble(), m["a1"]!!.toDouble(), m["a2"]!!.toDouble(), m["vib"]?.toDoubleOrNull() ?: Double.NaN)
            else -> null
          }
        }

    /** Flat JSON object → its fields as strings (enough for the recorder's own lines). */
    private fun fields(line: String): Map<String, String> =
        Regex("\"(\\w+)\":(\"[^\"]*\"|[^,}]+)").findAll(line).associate { it.groupValues[1] to it.groupValues[2].trim('"') }

    /** Writes [events] in the recorder's format. */
    fun write(events: List<Event>): String = buildString {
      for (e in events) {
        when (e) {
          is Raw -> {
            val f = e.fix
            append("{\"k\":\"raw\",\"t\":${e.t},\"lat\":${f.lat},\"lon\":${f.lon},\"acc\":${f.accuracyM},\"prov\":\"gps\"")
            f.speedMps?.let { append(",\"spd\":$it") }
            f.bearingDeg?.let { append(",\"brg\":$it") }
            append("}\n")
          }
          is Imu -> append("{\"k\":\"imu\",\"t\":${e.t},\"yaw\":${e.yaw},\"a1\":${e.a1},\"a2\":${e.a2},\"vib\":${e.vib}}\n")
        }
      }
    }

    /** Averages [imu] into 0.1 s samples, as the recorder does. */
    fun decimate(imu: List<Imu>, everyMs: Long = 100): List<Imu> {
      val out = ArrayList<Imu>()
      var start = Long.MIN_VALUE
      var n = 0; var y = 0.0; var a = 0.0; var b = 0.0; var v = 0.0
      for (s in imu) {
        if (start == Long.MIN_VALUE) start = s.t
        n++; y += s.yaw; a += s.a1; b += s.a2; v += s.vib
        if (s.t - start >= everyMs) {
          out += Imu(s.t, y / n, a / n, b / n, v / n)
          start = s.t; n = 0; y = 0.0; a = 0.0; b = 0.0; v = 0.0
        }
      }
      return out
    }

    /** Largest jump between consecutive frames beyond what [maxSpeed] explains, m. */
    fun worstJumpM(frames: List<Frame>, maxSpeed: Double = 45.0): Double {
      var worst = 0.0
      for (i in 1 until frames.size) {
        val a = frames[i - 1]; val b = frames[i]
        val d = distanceM(a.lat, a.lon, b.lat, b.lon) - maxSpeed * (b.t - a.t) / 1000.0
        worst = maxOf(worst, d)
      }
      return worst
    }

    /** Mean absolute heading change between frames, °/s: how much the arrow wobbles. */
    fun headingWobble(frames: List<Frame>): Double {
      var sum = 0.0
      var n = 0
      for (i in 1 until frames.size) {
        val a = frames[i - 1].bearingDeg ?: continue
        val b = frames[i].bearingDeg ?: continue
        sum += abs(angleDelta(a, b)) / ((frames[i].t - frames[i - 1].t) / 1000.0)
        n++
      }
      return if (n == 0) 0.0 else sum / n
    }
  }
}
