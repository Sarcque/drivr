package app.drivr.ar

import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Where the AR view puts the route at motorway speed, with GPS as a phone really delivers it:
 * once a second, late, sometimes not at all for seconds (and 12 s in a tunnel), with multipath
 * jumps of 30-150 m, and on many phones (Joris's included: the speed reads "–") without a speed.
 *
 * The route is 2.6 km of A-road at 120 km/h with a long bend, then an exit whose cloverleaf loop
 * passes 25 m from the route itself, then 70 km/h. Two pipelines get exactly the same fixes:
 * - "before": a scene per fix (closest point anywhere on the route, moved on with the fix's own
 *   speed for at most 2.5 s), as in PR 14;
 * - "now": [ArRouteFollower] (route odometer).
 *
 * Measured every frame (30 fps) against the truth:
 * - turn error: how far the turn arrow/sign is from where the turn really is;
 * - shape error at 15 m / 40 m: where the carpet lies vs. the real road, after lining both up
 *   with the car (what the camera shows), so on a straight road only the shape counts;
 * - jumps: frames where the carpet moves more than 3 m against the road in one frame;
 * - hidden: frames without a carpet.
 */
class ArHighSpeedTest {
  private val origin = LatLng(52.17, 5.93)
  private val dt = 1.0 / 30

  /** World: the route in local metres (1 m steps) and where the exit (maneuver) is. */
  private class World(val route: List<Enu>, val exitS: Double)

  private fun world(): World {
    val pts = ArrayList<Enu>()
    var p = Enu(0.0, 0.0)
    var h = 0.0 // heading, radians from north, clockwise
    fun go(len: Double, curvature: Double = 0.0) {
      var d = 0.0
      while (d < len) {
        pts += p
        h += curvature * 1.0
        p = Enu(p.x + sin(h), p.y + cos(h))
        d += 1.0
      }
    }
    go(900.0)
    go(700.0, 1.0 / 1500) // long motorway bend to the right
    go(1000.0)
    val exitS = pts.size.toDouble() // keep right: the exit starts here
    go(150.0, -1.0 / 900) // slip road bearing off
    go(60.0 * 1.5 * PI, -1.0 / 60) // cloverleaf loop, 270° left
    go(1500.0)
    pts += p
    return World(pts, exitS)
  }

  private fun Enu.toLatLng(): LatLng {
    val lat = origin.lat + Math.toDegrees(y / EARTH_RADIUS_M)
    val lng = origin.lng + Math.toDegrees(x / (EARTH_RADIUS_M * cos(Math.toRadians(origin.lat))))
    return LatLng(lat, lng)
  }

  private fun speedAt(s: Double, exitS: Double): Double =
      when {
        s < exitS - 200 -> 33.3
        s < exitS + 150 -> 33.3 - (33.3 - 20.0) * ((s - (exitS - 200)) / 350.0)
        s < exitS + 150 + 290 -> 15.0
        else -> 19.4
      }

  private class Fix(val deliverT: Double, val takenT: Double, val pos: Enu, val speed: Double?, val course: Double?, val acc: Double, val trueS: Double)

  private fun fixes(w: World, seed: Int, withSpeed: Boolean, states: List<Pair<Double, Double>>): List<Fix> {
    val r = Random(seed)
    val out = ArrayList<Fix>()
    var nx = 0.0
    var ny = 0.0
    var t = 0.0
    val end = states.last().first
    fun stateAt(tq: Double) = states[(tq / dt).toInt().coerceIn(0, states.lastIndex)]
    while (t < end - 2) {
      t += 1.0
      // Dropouts: a 6 s gap, and a 12 s tunnel.
      if (t in 40.0..46.0 || t in 70.0..82.0) continue
      if (r.nextDouble() < 0.05) continue // single missed fix
      val (_, s) = stateAt(t)
      val (pt, dir) = pointAndDirectionAt(w.route, s)!!
      // Slowly wandering error (correlated), 3-5 m.
      nx = 0.85 * nx + 0.5 * gauss(r) * 2.0
      ny = 0.85 * ny + 0.5 * gauss(r) * 2.0
      var pos = Enu(pt.x + nx, pt.y + ny)
      var acc = 5.0 + r.nextDouble() * 4
      // Multipath: a jump of 30-150 m, sometimes with an honest accuracy, sometimes not.
      if (r.nextDouble() < 0.06) {
        val a = r.nextDouble() * 2 * PI
        val d = 30 + r.nextDouble() * 120
        pos = Enu(pos.x + sin(a) * d, pos.y + cos(a) * d)
        if (r.nextBoolean()) acc = 25 + r.nextDouble() * 40
      }
      val latency = 0.25 + r.nextDouble() * 0.6
      val speed = speedAt(s, w.exitS)
      val course = Math.toDegrees(atan2(dir.x, dir.y))
      out += Fix(t + latency, t, pos, if (withSpeed) speed + gauss(r) * 0.3 else null, if (withSpeed) course else null, acc, s)
    }
    return out.sortedBy { it.deliverT }
  }

  /** The old per-fix scene, as ArJunctionView built it before the odometer. */
  private fun oldScene(w: World, fix: Fix, nowNanos: Long, ageNanos: Long): ArScene? {
    val routeLL = w.route.map { it.toLatLng() }
    // Ferrostar snaps the fix to the route (closest point; it may pick the wrong part too).
    val snapped = snapTo(w.route, fix.pos)
    val o = snapped.toLatLng()
    val enu = routeLL.map { it.toEnu(o) }
    val ahead = routeAhead(filletCorners(enu), aheadM = 400.0, stepM = 2.0)
    if (ahead.size < 3) return null
    val toManeuver = (w.exitS - alongOf(w.route, snapped)).takeIf { it > 0 }
    return ArScene(ahead, toManeuver, fix.speed ?: 0.0, bearingDeg(ahead.first(), ahead[5]), nowNanos - ageNanos)
  }

  private class Stats(val name: String) {
    val turnErr = ArrayList<Double>()
    val err15 = ArrayList<Double>()
    val err40 = ArrayList<Double>()
    var jumps = 0
    var hidden = 0
    var frames = 0
    var maxJump = 0.0

    fun rms(l: List<Double>) = sqrt(l.sumOf { it * it } / l.size.coerceAtLeast(1))

    fun p95(l: List<Double>) = l.map { abs(it) }.sorted().let { if (it.isEmpty()) 0.0 else it[(it.size * 0.95).toInt().coerceAtMost(it.lastIndex)] }

    override fun toString() =
        "%-7s turn rms %6.1f m p95 %6.1f m | carpet 15 m rms %5.2f p95 %5.2f | 40 m rms %5.2f p95 %5.2f | jumps>3m %4d (max %5.1f m) | hidden %4.1f%%"
            .format(name, rms(turnErr), p95(turnErr), rms(err15), p95(err15), rms(err40), p95(err40), jumps, maxJump, 100.0 * hidden / frames.coerceAtLeast(1))
  }

  /** [line] (car at its start) as seen by a camera lined up with the line's first metres. */
  private fun aligned(line: List<Enu>, at: Double): Enu? {
    val p = pointAndDirectionAt(line, at)?.first ?: return null
    val d = pointAndDirectionAt(line, 4.0)?.first ?: return null
    val a = atan2(d.x - line[0].x, d.y - line[0].y)
    val x = p.x - line[0].x
    val y = p.y - line[0].y
    return Enu(x * cos(a) - y * sin(a), x * sin(a) + y * cos(a))
  }

  private fun run(seed: Int, withSpeed: Boolean): Pair<Stats, Stats> {
    val w = world()
    val routeLL = w.route.map { it.toLatLng() }
    // Car: speed profile along the route.
    val states = ArrayList<Pair<Double, Double>>()
    var s = 0.0
    var t = 0.0
    val total = lengthM(w.route) - 500
    while (s < total) {
      states += t to s
      s += speedAt(s, w.exitS) * dt
      t += dt
    }
    val fixes = fixes(w, seed, withSpeed, states)
    var simNanos = 0L
    val follower = ArRouteFollower(routeLL) { simNanos }
    var scene: ArScene? = null
    val before = Stats("before")
    val now = Stats("now")
    var fi = 0
    var prevErrB: Double? = null
    var prevErrN: Double? = null
    for ((tt, trueS) in states) {
      simNanos = (tt * 1e9).toLong()
      while (fi < fixes.size && fixes[fi].deliverT <= tt) {
        val f = fixes[fi++]
        val age = ((f.deliverT - f.takenT) * 1e9).toLong()
        scene = oldScene(w, f, simNanos, age)
        val ll = f.pos.toLatLng()
        // Ferrostar's own progress (from its snapped position) comes along with the fix.
        val snappedS = alongOf(w.route, snapTo(w.route, f.pos))
        follower.onFix(ll, f.acc, f.speed, f.course, simNanos - age, (f.takenT * 1000).toLong(), (w.exitS - snappedS).takeIf { it > 0 }, lengthM(w.route) - snappedS)
      }
      if (tt < 3.0) continue // both need a first fix
      val truth = reOrigin(sliceAlong(w.route, trueS, trueS + 400))
      val trueTurn = w.exitS - trueS
      fun measure(st: Stats, line: List<Enu>?, man: Double?, prev: Double?): Double? {
        st.frames++
        if (line == null || line.size < 3) {
          st.hidden++
          return null
        }
        val e15 = aligned(line, 15.0)
        val t15 = aligned(truth, 15.0)
        val e40 = aligned(line, 40.0)
        val t40 = aligned(truth, 40.0)
        if (e15 != null && t15 != null) st.err15 += abs(e15.x - t15.x)
        if (e40 != null && t40 != null) st.err40 += abs(e40.x - t40.x)
        if (trueTurn in 10.0..400.0) {
          val err = (man ?: Double.NaN) - trueTurn
          if (!err.isNaN()) {
            st.turnErr += err
            if (prev != null) {
              val j = abs(err - prev)
              if (j > 3.0) st.jumps++
              if (j > st.maxJump) st.maxJump = j
            }
            return err
          }
        }
        return null
      }
      val sc = scene
      val (bLine, bMan) = sc?.at(simNanos) ?: (null to null)
      prevErrB = measure(before, bLine, bMan, prevErrB)
      val fr = if (follower.odometer.lost(simNanos)) null else follower.frame(simNanos)
      prevErrN = measure(now, fr?.ahead, fr?.maneuverAtM, prevErrN)
    }
    return before to now
  }

  @Test
  fun motorwaySpeedWithRealisticGps() {
    val report = StringBuilder()
    for ((label, withSpeed) in listOf("phone without speed (like Joris's)" to false, "phone with speed" to true)) {
      val agg = (1..5).map { run(it, withSpeed) }
      report.appendLine("== $label, 5 drives")
      for (i in 0..1) {
        val st = Stats(agg[0].toList()[i].name)
        agg.forEach { p ->
          val x = p.toList()[i]
          st.turnErr += x.turnErr
          st.err15 += x.err15
          st.err40 += x.err40
          st.jumps += x.jumps
          st.hidden += x.hidden
          st.frames += x.frames
          st.maxJump = maxOf(st.maxJump, x.maxJump)
        }
        report.appendLine(st.toString())
        if (i == 1) {
          assertTrue("turn error $st", st.rms(st.turnErr) < 15.0)
          assertTrue("jumps $st", st.maxJump < 5.0)
          assertTrue("carpet at 40 m $st", st.p95(st.err40) < 3.0)
          assertTrue("hidden $st", st.hidden < st.frames * 0.02)
        }
      }
    }
    println(report)
    File("build/ar-high-speed.txt").apply { parentFile.mkdirs() }.writeText(report.toString())
  }

  @Test
  fun routeComingBackNearItselfDoesNotCaptureTheCar() {
    // The car is on the slip road; a fix lands on the part of the route the loop leads to, a few
    // hundred metres further on but close by. The old closest-point search jumped there.
    val w = world()
    var simNanos = 0L
    val f = ArRouteFollower(w.route.map { it.toLatLng() }) { simNanos }
    val carS = w.exitS + 120
    var i = 0
    var s = carS - 20 * 15.0
    // Frames in between, as the app draws them (corrections are worked off over time).
    fun framesUntil(nanos: Long) {
      while (simNanos < nanos) {
        simNanos += 33_000_000L
        f.frame(simNanos)
      }
      simNanos = nanos
    }
    while (s < carS) {
      framesUntil((i * 1e9).toLong())
      f.onFix(pointAndDirectionAt(w.route, s)!!.first.toLatLng(), 5.0, null, null, simNanos, i * 1000L, null, null)
      i++
      s += 15.0
    }
    // The other part of the route nearest the car, at least 250 m further on.
    val car = pointAndDirectionAt(w.route, carS)!!.first
    var otherS = carS + 250
    var best = Double.MAX_VALUE
    var q = carS + 250
    while (q < lengthM(w.route) - 1) {
      val d = pointAndDirectionAt(w.route, q)!!.first.let { hypot(it.x - car.x, it.y - car.y) }
      if (d < best) {
        best = d
        otherS = q
      }
      q += 1.0
    }
    framesUntil((i * 1e9).toLong())
    // Two fixes over there in a row (a jumpy receiver), honest-looking accuracy.
    val other = pointAndDirectionAt(w.route, otherS)!!.first.toLatLng()
    f.onFix(other, 6.0, null, null, simNanos, i * 1000L, null, null)
    framesUntil(simNanos + 1_000_000_000L)
    f.onFix(other, 6.0, null, null, simNanos, (i + 1) * 1000L, null, null)
    val shown = f.frame(simNanos)!!.s
    assertTrue("other part ${"%.0f".format(best)} m away at $otherS; car shown at $shown, truly ~${carS + 15}", abs(shown - (carS + 15)) < 25)
  }

  private fun gauss(r: Random): Double {
    var u = 0.0
    repeat(6) { u += r.nextDouble() }
    return (u - 3.0) * sqrt(2.0)
  }
}
