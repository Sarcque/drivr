package app.drivr.location

import java.io.File
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Sensor fusion (GPS + gyroscope + accelerometer, [InertialNav]) against GPS only, on simulated
 * drives replayed through the app's own location pipeline ([TripReplay] → [LocationPipeline] →
 * [DisplayAnimator]). The simulated phone sits in a holder turned 37° in its level plane, with a
 * gyro bias of 0.3 °/s, an accelerometer bias, sensor noise and the GPS errors of a phone in a car.
 * Its sensors are written in the trip recorder's format (10 samples a second) and read back, so
 * the replay sees exactly what a recorded real drive would give.
 *
 * Each drive starts with a few minutes in town (standing at lights, corners, speeding up and
 * braking): that is where the phone learns its gyro bias, its forward axis and its vibration
 * levels, as it would on a real trip.
 *
 * Measured on what the screen shows (30 fps), against where the simulated car really is.
 * Summary lines go to stdout and build/fusion-sim/summary.txt.
 */
class SensorFusionDriveTest {

  // ---- Simulated car, phone and GPS ------------------------------------------------------------

  private class Truth(val t: Long, val x: Double, val y: Double, val h: Double, val v: Double, val s: Double)

  private class Drive(
      val truth: List<Truth>,
      val imu: List<TripReplay.Imu>,
      val gps: List<TripReplay.Raw>,
      val frame: LocalFrame,
  ) {
    fun at(t: Long): Truth = truth[((t - truth.first().t) / STEP_MS).toInt().coerceIn(0, truth.size - 1)]
    val route: List<Pair<Double, Double>> by lazy {
      truth.filterIndexed { i, _ -> i % 25 == 0 }.map { frame.lat(it.y) to frame.lon(it.x) }
    }
  }

  /**
   * @param curvature compass degrees of turn per metre at distance s (clockwise positive).
   * @param targetSpeed what the driver aims for at time t (s) and distance s (m).
   * @param gpsOk whether GPS sees the sky at time t / distance s.
   * @param glitch extra GPS error (east, north) at time t, m (multipath).
   */
  private fun simulate(
      durationS: Double,
      seed: Int,
      curvature: (Double) -> Double,
      targetSpeed: (Double, Double) -> Double,
      gpsOk: (Double, Double) -> Boolean = { _, _ -> true },
      glitch: (Double) -> Pair<Double, Double> = { 0.0 to 0.0 },
      gpsNoise: Double = 1.0,
  ): Drive {
    val rnd = Random(seed)
    fun gauss() = sqrt(-2 * kotlin.math.ln(rnd.nextDouble().coerceAtLeast(1e-12))) * cos(2 * Math.PI * rnd.nextDouble())
    val mount = Math.toRadians(MOUNT_DEG)
    val gyroBias = 0.3
    val accBias1 = 0.06
    val accBias2 = -0.04
    val frame = LocalFrame(52.20, 5.95)
    val truth = ArrayList<Truth>()
    val imu = ArrayList<TripReplay.Imu>()
    val gps = ArrayList<TripReplay.Raw>()
    var x = 0.0; var y = 0.0; var h = 20.0; var v = 0.0; var s = 0.0
    var ex = 0.0; var ey = 0.0 // slowly wandering GPS error
    val t0 = 1_000_000L
    val steps = (durationS * 1000 / STEP_MS).toInt()
    for (i in 0..steps) {
      val t = t0 + i * STEP_MS
      val ts = i * STEP_MS / 1000.0
      val dt = STEP_MS / 1000.0
      val target = targetSpeed(ts, s)
      val maxA = if (target > v) 2.0 else 3.0
      val vNew = if (abs(target - v) < maxA * dt) target else v + maxA * dt * Math.signum(target - v)
      val aLong = (vNew - v) / dt
      v = vNew
      val yawRate = v * curvature(s) // compass °/s
      h = normDeg(h + yawRate * dt)
      val r = Math.toRadians(h)
      x += v * sin(r) * dt; y += v * cos(r) * dt; s += v * dt
      truth += Truth(t, x, y, h, v, s)

      // Phone: forward·(a_long + i·a_left) in its level basis, plus bias and noise.
      val aLeft = v * -Math.toRadians(yawRate)
      val a1 = aLong * cos(mount) - aLeft * sin(mount) + accBias1 + 0.25 * gauss()
      val a2 = aLong * sin(mount) + aLeft * cos(mount) + accBias2 + 0.25 * gauss()
      val vib = if (v > 0.3) 0.22 + 0.004 * v + 0.03 * gauss() else 0.05 + 0.01 * gauss()
      imu += TripReplay.Imu(t, yawRate + gyroBias + 0.4 * gauss(), a1, a2, vib.coerceAtLeast(0.0))

      // GPS once a second, delivered 250 ms later.
      if (i % (1000 / STEP_MS).toInt() == 0) {
        val k = exp(-1.0 / 25.0)
        ex = ex * k + 2.5 * sqrt(1 - k * k) * gauss()
        ey = ey * k + 2.5 * sqrt(1 - k * k) * gauss()
        if (gpsOk(ts, s)) {
          val (gx, gy) = glitch(ts)
          val px = x + ex + gx + gpsNoise * gauss()
          val py = y + ey + gy + gpsNoise * gauss()
          val spd = (v + 0.15 * gauss()).coerceAtLeast(0.0)
          gps +=
              TripReplay.Raw(
                  t,
                  Fix(frame.lat(py), frame.lon(px), 4.0 + 3 * rnd.nextDouble() + abs(gx) / 4, spd,
                      if (spd > 1.0) normDeg(h + 1.5 * gauss()) else null, t),
                  t + 250,
              )
        }
      }
    }
    return Drive(truth, imu, gps, frame)
  }

  /** Town warm-up for the first [WARMUP_S] seconds: lights, corners, speeding up and braking. */
  private fun warmupCurvature(s: Double): Double? {
    if (s > WARMUP_M) return null
    // A 90° corner (radius 15 m) every 250 m, alternating left and right, and a gentle bend between.
    val inBlock = s % 250.0
    val corner = (s / 250.0).toInt()
    return when {
      inBlock < 23.6 -> (if (corner % 2 == 0) 90.0 else -90.0) / 23.6
      inBlock in 120.0..170.0 -> 0.2
      else -> 0.0
    }
  }

  private fun warmupSpeed(t: Double): Double? =
      when {
        t < 20 -> 0.0 // engine running, parked: gyro bias, standing vibration
        t < 60 -> if ((t.toInt() / 12) % 2 == 0) 13.0 else 7.0
        t < 70 -> 0.0 // traffic lights
        t < WARMUP_S -> if ((t.toInt() / 15) % 2 == 0) 14.0 else 8.0
        else -> null
      }

  private fun recorded(d: Drive): List<TripReplay.Event> {
    // Through the recorder's format and back: 10 imu samples a second, as on the phone.
    val decimated = TripReplay.decimate(d.imu)
    val text = TripReplay.write((decimated + d.gps).sortedBy { it.t })
    return TripReplay.parse(text.lines(), deliveryDelayMs = 250)
  }

  private class Stats(val mean: Double, val p95: Double, val max: Double, val n: Int) {
    override fun toString() = "gem %.1f m, p95 %.1f m, max %.1f m".format(mean, p95, max)
  }

  private fun errors(d: Drive, frames: List<TripReplay.Frame>, window: (Truth) -> Boolean): Stats {
    val e = frames.mapNotNull { f ->
      val tr = d.at(f.t)
      if (!window(tr)) null
      else {
        val fx = d.frame.x(f.lon); val fy = d.frame.y(f.lat)
        sqrt((fx - tr.x) * (fx - tr.x) + (fy - tr.y) * (fy - tr.y))
      }
    }.sorted()
    if (e.isEmpty()) return Stats(0.0, 0.0, 0.0, 0)
    return Stats(e.average(), e[(e.size * 0.95).toInt().coerceAtMost(e.size - 1)], e.last(), e.size)
  }

  private fun headingError(d: Drive, frames: List<TripReplay.Frame>, window: (Truth) -> Boolean): Double {
    val e = frames.mapNotNull { f ->
      val tr = d.at(f.t)
      if (!window(tr) || tr.v < 3.0) null else f.bearingDeg?.let { abs(angleDelta(it, tr.h)) }
    }
    return if (e.isEmpty()) 0.0 else e.average()
  }

  private val summary = StringBuilder()

  private fun report(line: String) {
    println(line)
    summary.appendLine(line)
    val dir = File("build/fusion-sim").apply { mkdirs() }
    File(dir, "summary-${javaClass.simpleName}.txt").appendText(line + "\n")
  }

  // ---- Scenarios -------------------------------------------------------------------------------

  /**
   * On a route, motorway at 110 km/h into a 2.5 km tunnel. 700 m in, a queue: the car brakes to a
   * standstill, stands for 45 s, crawls, then drives out. No GPS in the tunnel.
   *
   * GPS only: the tunnel bridge carries on at 110 km/h and is soon kilometres ahead of the car.
   * Fused: the accelerometer and the vibration say the car slowed down and stopped.
   */
  @Test
  fun tunnelQueue() {
    val tunnelStart = WARMUP_M + 1_500.0
    val tunnelEnd = tunnelStart + 2_500.0
    val jamAt = tunnelStart + 700.0
    var jamT = -1.0
    val d =
        simulate(
            durationS = WARMUP_S + 300,
            seed = 11,
            curvature = { s -> warmupCurvature(s) ?: if (s in tunnelStart + 1_000..tunnelStart + 1_400) 0.06 else 0.0 },
            targetSpeed = { t, s ->
              warmupSpeed(t)
                  ?: run {
                    if (s >= jamAt && jamT < 0) jamT = t
                    when {
                      jamT < 0 -> 30.5
                      t < jamT + 10 + 45 -> 0.0
                      t < jamT + 10 + 45 + 40 -> 4.0
                      else -> 25.0
                    }
                  }
            },
            gpsOk = { _, s -> s !in tunnelStart..tunnelEnd },
        )
    val inTunnel: (Truth) -> Boolean = { it.s in tunnelStart..tunnelEnd }
    val before = TripReplay(useSensors = false, route = d.route).run(recorded(d))
    val after = TripReplay(useSensors = true, route = d.route).run(recorded(d))
    val eb = errors(d, before.frames, inTunnel)
    val ea = errors(d, after.frames, inTunnel)
    report("Tunnel met file (route, 2,5 km, 45 s stilstand): alleen GPS: $eb | met sensoren: $ea")
    assertTrue("the sensors learned the phone's forward axis", after.pipeline.inertial.mountKnown)
    assertTrue("GPS only runs far ahead in the queue: $eb", eb.max > 500)
    assertTrue("fused stays with the car: $ea", ea.max < 120 && ea.mean < 50)
    assertTrue(ea.mean < eb.mean / 5)
  }

  /**
   * No route (just driving), 13 m/s through town, and GPS gone for 25 s (a long underpass, a
   * covered street) during which the car takes a right-hand corner and a bend.
   *
   * GPS only: the arrow stops 2 s after the last fix and waits. Fused: gyro + speed keep it going
   * round the corner.
   */
  @Test
  fun cityGapWithoutRoute() {
    val gapStart = WARMUP_S + 40.0
    val gapEnd = gapStart + 25.0
    var gapS0 = -1.0
    val d =
        simulate(
            durationS = WARMUP_S + 100,
            seed = 23,
            curvature = { s ->
              warmupCurvature(s)
                  ?: run {
                    val rel = if (gapS0 < 0) -1.0 else s - gapS0
                    when {
                      rel in 90.0..121.4 -> 90.0 / 31.4 // right-hand corner, radius 20 m
                      rel in 200.0..280.0 -> -0.4
                      else -> 0.0
                    }
                  }
            },
            targetSpeed = { t, _ -> warmupSpeed(t) ?: if (t in gapStart + 5..gapStart + 9) 8.0 else 13.0 },
            gpsOk = { t, _ -> t !in gapStart..gapEnd },
        ).let { it }
    // The corner is placed by distance from where the gap starts; find that distance afterwards.
    gapS0 = d.truth.first { it.t >= d.truth.first().t + (gapStart * 1000).toLong() }.s
    val d2 =
        simulate(
            durationS = WARMUP_S + 100,
            seed = 23,
            curvature = { s ->
              warmupCurvature(s)
                  ?: run {
                    val rel = s - gapS0
                    when {
                      rel in 90.0..121.4 -> 90.0 / 31.4
                      rel in 200.0..280.0 -> -0.4
                      else -> 0.0
                    }
                  }
            },
            targetSpeed = { t, _ -> warmupSpeed(t) ?: if (t in gapStart + 5..gapStart + 9) 8.0 else 13.0 },
            gpsOk = { t, _ -> t !in gapStart..gapEnd },
        )
    val t0 = d2.truth.first().t
    val inGap: (Truth) -> Boolean = { (it.t - t0) / 1000.0 in gapStart..gapEnd }
    val before = TripReplay(useSensors = false).run(recorded(d2))
    val after = TripReplay(useSensors = true).run(recorded(d2))
    val eb = errors(d2, before.frames, inGap)
    val ea = errors(d2, after.frames, inGap)
    report("Stad zonder route, 25 s geen GPS met bocht: alleen GPS: $eb | met sensoren: $ea")
    assertTrue("GPS only waits where the signal was lost: $eb", eb.max > 150)
    assertTrue("fused follows the car round the corner: $ea", ea.p95 < 35)
    // And after the gap: no big jump back.
    val jump = TripReplay.worstJumpM(after.frames)
    report("  grootste sprong na terugkeer GPS (met sensoren): %.1f m".format(jump))
    assertTrue(jump < 15)
  }

  /**
   * No route, 25 m/s on a winding road with poor GPS: more noise and a multipath jump (30–50 m
   * sideways, a few fixes long) every 40 s. What matters here is how steady and accurate the
   * arrow is, all the time.
   */
  @Test
  fun windingRoadWithMultipath() {
    val d =
        simulate(
            durationS = WARMUP_S + 400,
            seed = 37,
            curvature = { s -> warmupCurvature(s) ?: (0.25 * sin((s - WARMUP_M) / 400.0 * 2 * Math.PI)) },
            targetSpeed = { t, _ -> warmupSpeed(t) ?: 25.0 },
            glitch = { t ->
              val k = ((t - WARMUP_S) / 40.0)
              if (t > WARMUP_S && k % 1.0 < 0.08) (if (k.toInt() % 2 == 0) 40.0 else -35.0) to 15.0 else 0.0 to 0.0
            },
            gpsNoise = 3.0,
        )
    val t0 = d.truth.first().t
    val driving: (Truth) -> Boolean = { (it.t - t0) / 1000.0 > WARMUP_S + 20 }
    val before = TripReplay(useSensors = false).run(recorded(d))
    val after = TripReplay(useSensors = true).run(recorded(d))
    val eb = errors(d, before.frames, driving)
    val ea = errors(d, after.frames, driving)
    val hb = headingError(d, before.frames, driving)
    val ha = headingError(d, after.frames, driving)
    val wb = TripReplay.headingWobble(before.frames.filter { driving(d.at(it.t)) })
    val wa = TripReplay.headingWobble(after.frames.filter { driving(d.at(it.t)) })
    report("Bochtige weg, slechte GPS + multipath: alleen GPS: $eb, koers ±%.1f°, draaien %.1f°/s | met sensoren: $ea, koers ±%.1f°, draaien %.1f°/s".format(hb, wb, ha, wa))
    assertTrue("not less accurate: $ea vs $eb", ea.mean <= eb.mean * 1.05)
    assertTrue("heading at least as good", ha <= hb * 1.05)
  }

  /** The calibration the drive itself teaches: gyro bias and the phone's forward axis. */
  @Test
  fun learnsCalibrationDuringWarmup() {
    val d = simulate(durationS = WARMUP_S + 5, seed = 5, curvature = { warmupCurvature(it) ?: 0.0 }, targetSpeed = { t, _ -> warmupSpeed(t) ?: 10.0 })
    val r = TripReplay(useSensors = true).run(recorded(d))
    val nav = r.pipeline.inertial
    report("Kalibratie na %d s: gyro-afwijking %.2f °/s (echt 0,30), voorwaartse as %.1f° (echt %.1f°)".format(
        WARMUP_S.toInt(), nav.gyroBiasDegPerS, nav.mountAngleDeg, MOUNT_DEG))
    assertTrue(nav.mountKnown)
    assertEquals(MOUNT_DEG, nav.mountAngleDeg, 10.0)
    assertEquals(0.3, nav.gyroBiasDegPerS, 0.15)
  }

  /** The 3-D step: a phone tilted in its holder still gives the right turn rate and level acceleration. */
  @Test
  fun tiltedPhoneGivesLevelMotion() {
    val nav = InertialNav()
    var got: DoubleArray? = null
    nav.sampleListener = { _, yaw, a1, a2, _ -> got = doubleArrayOf(yaw, a1, a2) }
    // Phone tipped back 60° and turned: "up" in phone axes.
    val tilt = Math.toRadians(60.0)
    val up = doubleArrayOf(0.0, sin(tilt), cos(tilt))
    val g = FloatArray(3) { (up[it] * 9.81).toFloat() }
    // Car turning right at 10 °/s: rotation about "down", i.e. -10 °/s about up.
    val w = FloatArray(3) { (-Math.toRadians(10.0) * up[it]).toFloat() }
    // 2 m/s² level acceleration along the phone's x axis (which is level here).
    nav.onSensors(1000, g, w, floatArrayOf(2f, 0f, 0f))
    val (yaw, a1, a2) = got!!.toList()
    assertEquals(10.0, yaw, 1e-3)
    assertEquals(2.0, sqrt(a1 * a1 + a2 * a2), 1e-3)
  }

  /** Replays a trip recorded in the car: -Ddrivr.trip=/path/to/trip.jsonl (skipped otherwise). */
  @Test
  fun replayRecordedTrip() {
    val path = System.getProperty("drivr.trip") ?: System.getenv("DRIVR_TRIP")
    assumeTrue("no recorded trip given", path != null)
    val events = TripReplay.read(File(path!!), deliveryDelayMs = 300)
    val hasImu = events.any { it is TripReplay.Imu }
    for (sensors in listOf(false, true)) {
      val r = TripReplay(useSensors = sensors).run(events)
      val predicted = r.out.count { it.predicted }
      report(
          "%s: %d posities (%d voorspeld), grootste sprong %.1f m, draaien %.1f°/s%s".format(
              if (sensors) "met sensoren" else "alleen GPS", r.out.size, predicted, TripReplay.worstJumpM(r.frames),
              TripReplay.headingWobble(r.frames),
              if (sensors) ", voorwaartse as ${if (r.pipeline.inertial.mountKnown) "geleerd" else "nog onbekend"}${if (hasImu) "" else " (rit zonder sensordata)"}" else ""))
    }
  }

  companion object {
    const val STEP_MS = 20L
    const val MOUNT_DEG = 37.0
    const val WARMUP_S = 150.0
    const val WARMUP_M = 1_400.0
  }
}
