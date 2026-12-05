package app.drivr.location

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Dead reckoning from the phone's motion sensors, between and without GPS fixes, the way car
 * navigators keep the car moving in tunnels and urban canyons:
 *
 * - **Gyroscope** → how much the car turned. Accurate to well under a degree over a minute once
 *   its bias is known (learned while standing still and from the GPS course on straight roads).
 * - **Accelerometer** → how much the car sped up or slowed down. The phone sits in a holder at
 *   any angle, so first the car's forward axis is learned from the drive itself: the GPS speed
 *   change says how hard the car accelerated, the gyro and speed say how hard it was pushed
 *   sideways in a curve; together they fix which horizontal direction in the phone is "forward".
 * - **Vibration** → whether the car is standing. A car stopped in a tunnel queue barely shakes the
 *   phone; a moving one does. The two levels are learned from GPS (stopped / moving) per drive.
 *
 * GPS stays the boss: every real fix resets the dead-reckoned state. In between, this provides
 * (1) the turn and speed change between two fixes, so [FixFilter] predicts along the curve instead
 * of in a straight line, (2) distance and speed travelled since the last fix, so [TunnelBridge]
 * slows down and stops with the car, and (3) a position of its own when there is no route.
 *
 * Plain Kotlin, no Android: the sensor callbacks hand it numbers (see [onSensors] / [onMotion]),
 * so recorded and simulated drives can be replayed in unit tests.
 */
class InertialNav(
    /** Gap before [predict] starts producing positions, ms. */
    private val startAfterMs: Long = 2_500,
    /** Longest the car is dead-reckoned off route, ms (heading and speed errors grow). */
    private val maxOffRouteMs: Long = 60_000,
) {
  /** Turn and speed change over an interval. [dSpeedMps] is null until the forward axis is known. */
  data class Motion(val turnDeg: Double, val dSpeedMps: Double?)

  /** Distance and speed since the last real fix, for bridging along a route. */
  data class Travel(val distanceM: Double, val speedMps: Double, val standing: Boolean)

  // ---- Samples (yaw rate + horizontal acceleration in the gravity frame), ~50 Hz ring buffer. ----
  private val cap = 8192
  private val ts = LongArray(cap)
  private val yaw = DoubleArray(cap) // compass °/s, clockwise positive, raw (bias not removed)
  private val a1 = DoubleArray(cap) // horizontal acceleration, m/s², in the phone's level basis
  private val a2 = DoubleArray(cap)
  private val still = BooleanArray(cap)
  private var head = 0 // next write
  private var count = 0

  /** True once gyro samples are coming in; without a gyro everything here stays silent. */
  var active = false
    private set

  /** Sees every motion sample as [onMotion] gets it (the trip recorder). */
  var sampleListener: ((tMs: Long, yawRateDegPerS: Double, acc1: Double, acc2: Double, vibration: Double) -> Unit)? = null

  /** Latest bias-corrected turn rate, °/s, for drawing the arrow between fixes. */
  var turnRateDegPerS = 0.0
    private set

  // ---- Learned per drive. ----
  /** Gyro bias, °/s. */
  var gyroBiasDegPerS = 0.0
    private set
  private var biasSamples = 0

  private var mountRe = 0.0
  private var mountIm = 0.0
  private var mountWeight = 0.0
  private var mountN = 0
  private var mountCos = 1.0
  private var mountSin = 0.0

  /** The phone's forward axis is known (angle in its level basis), so acceleration is usable. */
  var mountKnown = false
    private set

  /** The learned forward axis, degrees counter-clockwise from the level basis' first axis. */
  val mountAngleDeg: Double
    get() = Math.toDegrees(atan2(mountSin, mountCos))

  /** Forward-acceleration bias after projecting, m/s². */
  private var accelBias = 0.0

  private var vibStill = Double.NaN
  private var vibMoving = Double.NaN
  private var vibNow = Double.NaN

  // ---- Dead-reckoned state since the last real fix. ----
  private var anchor: Fix? = null
  private var frame: LocalFrame? = null
  private var drT = 0L
  private var drX = 0.0
  private var drY = 0.0
  private var drH: Double? = null
  private var drV = 0.0
  private var drDist = 0.0
  private var drStanding = false
  private var vCap = 0.0

  private var prevFix: Fix? = null
  private var heading: Double? = null

  fun reset() {
    count = 0
    head = 0
    anchor = null
    prevFix = null
    heading = null
    mountRe = 0.0; mountIm = 0.0; mountWeight = 0.0; mountN = 0; mountKnown = false
    accelBias = 0.0
    vibStill = Double.NaN; vibMoving = Double.NaN
  }

  // ---------------------------------------------------------------------------------------------
  // Sensor input

  private var basisUx = 0.0
  private var basisUy = 0.0
  private var basisUz = 0.0
  private var e1x = 0.0; private var e1y = 0.0; private var e1z = 0.0
  private var e2x = 0.0; private var e2y = 0.0; private var e2z = 0.0
  private var hasBasis = false
  private var vibMean = 0.0
  private var vibVar = 0.0
  private var lastSensorMs = Long.MIN_VALUE

  /**
   * Raw sensor values in the phone's axes: [gravity] pointing up (Android's TYPE_GRAVITY),
   * [gyro] rad/s, [linAccel] m/s² without gravity (accelerometer minus gravity), at [tMs] on the
   * elapsedRealtime clock.
   */
  fun onSensors(tMs: Long, gravity: FloatArray, gyro: FloatArray, linAccel: FloatArray?) {
    val gx = gravity[0].toDouble(); val gy = gravity[1].toDouble(); val gz = gravity[2].toDouble()
    val gn = sqrt(gx * gx + gy * gy + gz * gz)
    if (gn < 1.0) return
    val ux = gx / gn; val uy = gy / gn; val uz = gz / gn
    // Phone taken out of the holder or turned in it: new level basis, forward axis unknown again.
    if (!hasBasis || ux * basisUx + uy * basisUy + uz * basisUz < cos(Math.toRadians(25.0))) {
      setBasis(ux, uy, uz)
    }
    val wx = gyro[0].toDouble(); val wy = gyro[1].toDouble(); val wz = gyro[2].toDouble()
    // Rotation about "up" is counter-clockwise seen from above; compass heading runs clockwise.
    val rate = -Math.toDegrees(wx * ux + wy * uy + wz * uz)
    var h1 = 0.0
    var h2 = 0.0
    if (linAccel != null) {
      val lx = linAccel[0].toDouble(); val ly = linAccel[1].toDouble(); val lz = linAccel[2].toDouble()
      h1 = lx * e1x + ly * e1y + lz * e1z
      h2 = lx * e2x + ly * e2y + lz * e2z
      // Vibration: spread of the acceleration's size over about half a second.
      val m = sqrt(lx * lx + ly * ly + lz * lz)
      val dt = if (lastSensorMs == Long.MIN_VALUE) 0.02 else ((tMs - lastSensorMs) / 1000.0).coerceIn(0.0, 0.2)
      val k = 1 - exp(-dt / 0.5)
      vibMean += k * (m - vibMean)
      vibVar += k * ((m - vibMean) * (m - vibMean) - vibVar)
    }
    lastSensorMs = tMs
    onMotion(tMs, rate, h1, h2, if (linAccel != null) sqrt(vibVar.coerceAtLeast(0.0)) else Double.NaN)
  }

  private fun setBasis(ux: Double, uy: Double, uz: Double) {
    basisUx = ux; basisUy = uy; basisUz = uz
    // e1: the phone axis least like "up", made level. e2 = up × e1 (right-handed: e1→e2 is
    // counter-clockwise seen from above).
    val (rx, ry, rz) = when {
      abs(ux) <= abs(uy) && abs(ux) <= abs(uz) -> Triple(1.0, 0.0, 0.0)
      abs(uy) <= abs(uz) -> Triple(0.0, 1.0, 0.0)
      else -> Triple(0.0, 0.0, 1.0)
    }
    val d = rx * ux + ry * uy + rz * uz
    var x1 = rx - d * ux; var y1 = ry - d * uy; var z1 = rz - d * uz
    val n1 = sqrt(x1 * x1 + y1 * y1 + z1 * z1)
    x1 /= n1; y1 /= n1; z1 /= n1
    e1x = x1; e1y = y1; e1z = z1
    e2x = uy * z1 - uz * y1
    e2y = uz * x1 - ux * z1
    e2z = ux * y1 - uy * x1
    hasBasis = true
    mountRe = 0.0; mountIm = 0.0; mountWeight = 0.0; mountN = 0; mountKnown = false
    accelBias = 0.0
  }

  /**
   * One motion sample, already in the level frame: compass turn rate (°/s, clockwise positive,
   * raw), horizontal acceleration in the phone's level basis (m/s²), and the vibration level
   * (m/s², NaN when unknown). This is also what the trip recorder stores, for replays.
   */
  fun onMotion(tMs: Long, yawRateDegPerS: Double, acc1: Double, acc2: Double, vibration: Double) {
    if (count > 0 && tMs <= ts[(head - 1 + cap) % cap]) return
    active = true
    if (vibration.isFinite()) vibNow = vibration
    sampleListener?.invoke(tMs, yawRateDegPerS, acc1, acc2, vibration)
    val isStill = standingByVibration()
    ts[head] = tMs; yaw[head] = yawRateDegPerS; a1[head] = acc1; a2[head] = acc2; still[head] = isStill
    head = (head + 1) % cap
    if (count < cap) count++
    turnRateDegPerS += 0.3 * ((yawRateDegPerS - gyroBiasDegPerS) - turnRateDegPerS)
    if (anchor != null) propagateTo(tMs, yawRateDegPerS, acc1, acc2, isStill)
  }

  /** Standing still, judged from vibration alone, once both levels have been learned this drive. */
  private fun standingByVibration(): Boolean {
    val s = vibStill
    val m = vibMoving
    val v = vibNow
    if (!s.isFinite() || !m.isFinite() || !v.isFinite() || m < 1.8 * s) return false
    return v < sqrt(s * m)
  }

  // ---------------------------------------------------------------------------------------------
  // GPS input

  /** A real (measured, filtered) fix. Learns the sensor calibration and restarts dead reckoning. */
  fun onFix(fix: Fix) {
    if (fix.predicted) return
    val prev = prevFix
    val speed = fix.speedMps
    if (prev != null && speed != null && prev.speedMps != null) learn(prev, fix)
    if (speed != null && vibNow.isFinite()) {
      if (speed < 0.3) vibStill = ema(vibStill, vibNow, 0.1)
      else if (speed > 8.0) vibMoving = ema(vibMoving, vibNow, 0.05)
    }
    prevFix = fix

    val course = fix.bearingDeg
    heading =
        when {
          course != null && (speed ?: 0.0) >= 5.0 -> course
          heading == null -> course
          else -> heading?.let { h -> drH ?: h }
        }
    anchor = fix
    frame = LocalFrame(fix.lat, fix.lon)
    drT = fix.timeMs
    drX = 0.0
    drY = 0.0
    drH = heading
    drV = speed ?: 0.0
    drDist = 0.0
    drStanding = false
    vCap = drV * 1.3 + 3.0
    // The fix was taken a moment ago: catch up with the samples since.
    forEachSample(fix.timeMs, Long.MAX_VALUE) { t, w, x1, x2, st -> propagateTo(t, w, x1, x2, st) }
  }

  private fun learn(prev: Fix, fix: Fix) {
    val dt = (fix.timeMs - prev.timeMs) / 1000.0
    if (dt < 0.4 || dt > 2.5) return
    val s = summarise(prev.timeMs, fix.timeMs) ?: return
    val v0 = prev.speedMps!!
    val v1 = fix.speedMps!!
    val vMean = (v0 + v1) / 2

    // Gyro bias: standing still, the true turn rate is zero.
    if (v0 < 0.3 && v1 < 0.3 && s.coverage > 0.8) {
      biasSamples++
      gyroBiasDegPerS = ema(gyroBiasDegPerS, s.meanYaw, if (biasSamples < 5) 0.3 else 0.08)
    } else if (vMean > 8.0 && prev.bearingDeg != null && fix.bearingDeg != null && s.coverage > 0.8) {
      // Driving: the GPS course change is the true turn. Each one is a couple of degrees off, so
      // only a very slow average over many straight-ish seconds (the standing-still one is better).
      val gpsTurn = angleDelta(prev.bearingDeg, fix.bearingDeg)
      if (abs(gpsTurn) < 6.0) {
        val residual = (s.meanYaw - gpsTurn / dt)
        if (abs(residual - gyroBiasDegPerS) < 4.0) gyroBiasDegPerS = ema(gyroBiasDegPerS, residual, if (biasSamples >= 5) 0.003 else 0.01)
      }
    }

    // Forward axis: horizontal acceleration = forward·(a_long + i·a_left), as complex numbers in
    // the level basis; a_long from the GPS speed change, a_left = v·(left turn rate).
    if (vMean < 3.0 || s.coverage < 0.8) return
    val aLong = (v1 - v0) / dt
    val leftRate = -Math.toRadians(s.meanYaw - gyroBiasDegPerS)
    val aLeft = vMean * leftRate
    val refMag = hypot(aLong, aLeft)
    if (refMag > 0.4) {
      // a · conj(ref)
      mountRe += s.meanA1 * aLong + s.meanA2 * aLeft
      mountIm += s.meanA2 * aLong - s.meanA1 * aLeft
      mountWeight += hypot(s.meanA1, s.meanA2) * refMag
      mountN++
      val zn = hypot(mountRe, mountIm)
      if (mountN >= MOUNT_SAMPLES && zn > 0.7 * mountWeight) {
        mountCos = mountRe / zn
        mountSin = mountIm / zn
        mountKnown = true
      }
    }
    if (mountKnown) {
      val imuLong = s.meanA1 * mountCos + s.meanA2 * mountSin
      val e = imuLong - aLong
      if (abs(e) < 2.0) accelBias = ema(accelBias, e, 0.05)
    }
  }

  // ---------------------------------------------------------------------------------------------
  // Output

  /** Turn and speed change between two fix times, or null when there are no sensor samples for it. */
  fun motionBetween(fromMs: Long, toMs: Long): Motion? {
    if (!active || fromMs == Long.MIN_VALUE || toMs <= fromMs || toMs - fromMs > 60_000) return null
    val s = summarise(fromMs, toMs) ?: return null
    if (s.coverage < 0.7) return null
    val dt = (toMs - fromMs) / 1000.0
    val turn = (s.meanYaw - gyroBiasDegPerS) * dt
    val dv = if (mountKnown) (s.meanA1 * mountCos + s.meanA2 * mountSin - accelBias) * dt else null
    return Motion(turn, dv)
  }

  /** Distance and speed since the real fix taken at [anchorMs], or null when that isn't the last one. */
  fun travelSince(anchorMs: Long): Travel? {
    val a = anchor ?: return null
    if (!active || a.timeMs != anchorMs) return null
    return Travel(drDist, drV, drStanding)
  }

  /**
   * A dead-reckoned position for [nowMs] when GPS has been quiet for a while (no route needed),
   * or null. Accuracy grows with the time since the last fix.
   */
  fun predict(nowMs: Long): Fix? {
    val a = anchor ?: return null
    val f = frame ?: return null
    val h = drH ?: return null
    if (!active || lastSampleMs() < nowMs - 1_500) return null
    val gap = nowMs - a.timeMs
    if (gap < startAfterMs || gap > maxOffRouteMs) return null
    if ((a.speedMps ?: 0.0) < 3.0) return null
    // Carry the last bit from the latest sample to now.
    val extra = ((nowMs - drT) / 1000.0).coerceIn(0.0, 1.0)
    val r = Math.toRadians(h)
    val x = drX + drV * extra * sin(r)
    val y = drY + drV * extra * cos(r)
    val gapS = gap / 1000.0
    return Fix(
        lat = f.lat(y),
        lon = f.lon(x),
        accuracyM = (a.accuracyM.coerceAtMost(15.0) + 0.6 * gapS + 0.01 * gapS * gapS).coerceAtMost(60.0),
        speedMps = drV,
        bearingDeg = normDeg(h),
        timeMs = nowMs,
        predicted = true,
    )
  }

  private fun lastSampleMs(): Long = if (count == 0) Long.MIN_VALUE else ts[(head - 1 + cap) % cap]

  private fun propagateTo(t: Long, rate: Double, x1: Double, x2: Double, isStill: Boolean) {
    if (t <= drT) return
    val dt = ((t - drT) / 1000.0).coerceAtMost(0.25)
    drT = t
    val h = drH
    if (h != null) drH = normDeg(h + (rate - gyroBiasDegPerS) * dt)
    if (isStill) {
      drV *= exp(-dt / 0.6)
      if (drV < 0.3) drV = 0.0
    } else if (mountKnown) {
      drV = (drV + (x1 * mountCos + x2 * mountSin - accelBias) * dt).coerceIn(0.0, vCap)
    }
    drStanding = isStill
    val step = drV * dt
    drDist += step
    val hh = drH ?: return
    val r = Math.toRadians(hh)
    drX += step * sin(r)
    drY += step * cos(r)
  }

  private class Summary(val meanYaw: Double, val meanA1: Double, val meanA2: Double, val coverage: Double)

  /** Time-weighted means over [fromMs, toMs], and what fraction of it the samples cover. */
  private fun summarise(fromMs: Long, toMs: Long): Summary? {
    var w = 0.0
    var sy = 0.0
    var s1 = 0.0
    var s2 = 0.0
    var prevT = fromMs
    forEachSample(fromMs, toMs) { t, r, x1, x2, _ ->
      val d = ((t - prevT).coerceAtMost(250L)).toDouble()
      prevT = t
      w += d; sy += r * d; s1 += x1 * d; s2 += x2 * d
    }
    if (w <= 0.0) return null
    return Summary(sy / w, s1 / w, s2 / w, w / (toMs - fromMs).toDouble())
  }

  private inline fun forEachSample(fromMs: Long, toMs: Long, f: (Long, Double, Double, Double, Boolean) -> Unit) {
    if (count == 0) return
    // Binary search for the first sample after fromMs (samples are in time order).
    val start = (head - count + cap) % cap
    var lo = 0
    var hi = count
    while (lo < hi) {
      val mid = (lo + hi) / 2
      if (ts[(start + mid) % cap] <= fromMs) lo = mid + 1 else hi = mid
    }
    for (k in lo until count) {
      val i = (start + k) % cap
      if (ts[i] > toMs) break
      f(ts[i], yaw[i], a1[i], a2[i], still[i])
    }
  }

  private fun ema(old: Double, new: Double, k: Double) = if (old.isFinite()) old + k * (new - old) else new

  companion object {
    const val MOUNT_SAMPLES = 12

    /** Turning (compass, clockwise) by [deg] rotates an east/north velocity like this. */
    internal fun rotate(vx: Double, vy: Double, deg: Double): Pair<Double, Double> {
      val r = Math.toRadians(deg)
      val c = cos(r)
      val s = sin(r)
      return (vx * c + vy * s) to (-vx * s + vy * c)
    }

    internal fun headingOf(vx: Double, vy: Double) = (Math.toDegrees(atan2(vx, vy)) + 360.0) % 360.0
  }
}
