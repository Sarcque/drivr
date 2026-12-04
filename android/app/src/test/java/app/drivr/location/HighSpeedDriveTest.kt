package app.drivr.location

import app.drivr.nav.StepWatchdog
import java.io.File
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A simulated 30 km motorway trip at 130 km/h with the kind of GPS a phone on the windscreen gets
 * at speed: wandering error, a sideways bias that comes and goes, multipath jumps under gantries
 * and flyovers, dropped fixes, gaps of a few seconds, late delivery, and accuracy reports between
 * 5 and 50 m. The route has 14 instructions, some 300 m apart (keep right, then take the exit).
 *
 * The navigation core's step logic is modelled on Ferrostar 0.59 (common/ferrostar/src/
 * navigation_controller: DistanceEntryAndExit, DistanceFromStep, StaticThreshold deviation, the
 * reroute cooldown), so the old and new set-ups can be compared on the same drives:
 *
 * - before: raw fixes, entry-and-exit (30 m around the step end, accuracy <= 32 m), deviation at
 *   accuracy <= 15 m, every deviation (also "on a later step") fetches a new route.
 * - after: FixFilter + RouteMatcher, entry-and-exit OR "on a later step" (accuracy <= 40 m),
 *   only "completely off route" fetches a new route (8 s / 150 m apart), plus the StepWatchdog.
 *
 * Measured: how long the instruction on screen is for a junction the car already passed
 * (the "frozen" trip in Joris' screenshots), wrong early skips, and new-route requests.
 */
class HighSpeedDriveTest {


  // ---- The road, in metres east/north. -----------------------------------------------------------
  private val road: List<Pair<Double, Double>> = buildList {
    var x = 0.0
    var y = 0.0
    var h = 80.0
    add(x to y)
    fun straight(len: Double) {
      var d = 0.0
      while (d < len) {
        val s = minOf(10.0, len - d)
        d += s
        x += sin(Math.toRadians(h)) * s; y += cos(Math.toRadians(h)) * s
        add(x to y)
      }
    }
    fun bend(radius: Double, turnDeg: Double) {
      val n = (abs(turnDeg) * radius * Math.PI / 180 / 8).toInt().coerceAtLeast(2)
      val step = abs(turnDeg) * Math.PI / 180 * radius / n
      repeat(n) {
        h += turnDeg / n / 2
        x += sin(Math.toRadians(h)) * step; y += cos(Math.toRadians(h)) * step
        h += turnDeg / n / 2
        add(x to y)
      }
    }
    straight(3_000.0); bend(1_500.0, 25.0); straight(4_000.0)
    bend(250.0, 70.0) // exit ramp onto the next motorway
    straight(2_500.0); bend(2_000.0, -30.0); straight(5_000.0)
    bend(180.0, -95.0) // cloverleaf-ish connector
    straight(3_000.0); bend(1_200.0, 20.0); straight(6_000.0)
    bend(120.0, 80.0) // off the motorway
    straight(1_500.0)
  }
  private val cum = DoubleArray(road.size).also { c -> for (i in 1 until road.size) c[i] = c[i - 1] + dist(road[i - 1], road[i]) }
  private val length = cum.last()
  private val routeKm = length / 1000

  /** Where each instruction's step ends, m along the road. Pairs 300 m apart, like real junctions. */
  private val stepEnds: List<Double> =
      listOf(2_000.0, 2_300.0, 5_500.0, 7_100.0, 7_400.0, 10_200.0, 13_000.0, 15_800.0, 16_100.0,
          19_500.0, 23_000.0, 26_000.0, 26_300.0, length - 300.0, length)

  private fun dist(a: Pair<Double, Double>, b: Pair<Double, Double>) = hypot(a.first - b.first, a.second - b.second)

  private fun at(s: Double): Pair<Double, Double> {
    val p = s.coerceIn(0.0, length)
    var i = cum.indexOfFirst { it >= p }.coerceAtLeast(1)
    val t = (p - cum[i - 1]) / (cum[i] - cum[i - 1]).coerceAtLeast(1e-9)
    return (road[i - 1].first + (road[i].first - road[i - 1].first) * t) to (road[i - 1].second + (road[i].second - road[i - 1].second) * t)
  }

  private fun heading(s: Double): Double {
    val a = at(s - 2); val b = at(s + 2)
    return bearingOf(b.first - a.first, b.second - a.second)
  }

  private fun stepLine(k: Int): List<Pair<Double, Double>> {
    val from = if (k == 0) 0.0 else stepEnds[k - 1]
    val to = stepEnds[k]
    return buildList {
      add(at(from))
      for (i in road.indices) if (cum[i] > from && cum[i] < to) add(road[i])
      add(at(to))
    }
  }
  private val stepLines = stepEnds.indices.map(::stepLine)

  private fun distToLine(p: Pair<Double, Double>, line: List<Pair<Double, Double>>): Double {
    var best = Double.MAX_VALUE
    for (i in 0 until line.size - 1) {
      val (ax, ay) = line[i]; val (bx, by) = line[i + 1]
      val dx = bx - ax; val dy = by - ay
      val l2 = dx * dx + dy * dy
      val t = if (l2 == 0.0) 0.0 else (((p.first - ax) * dx + (p.second - ay) * dy) / l2).coerceIn(0.0, 1.0)
      best = minOf(best, hypot(ax + t * dx - p.first, ay + t * dy - p.second))
    }
    return best
  }

  // ---- The car: 130 km/h, 100 on the connectors, 70 off the motorway. ------------------------------
  private fun targetSpeed(s: Double) = when {
    s in 10_300.0..11_000.0 || s in 18_900.0..19_600.0 -> 26.0
    s > length - 1_900 -> 18.0
    else -> 36.0
  }

  private data class Truth(val tMs: Long, val s: Double, val v: Double)

  private val truth: List<Truth> = buildList {
    var s = 0.0; var v = 30.0; var t = 0L
    while (s < length - 5) {
      val dt = 0.05
      v += (targetSpeed(s + v * 3) - v).coerceIn(-2.0 * dt, 1.5 * dt)
      s += v * dt; t += 50
      add(Truth(t, s, v))
    }
  }
  private fun truthAt(tMs: Long) = truth[((tMs / 50).toInt() - 1).coerceIn(0, truth.lastIndex)]

  // ---- GPS at speed. ------------------------------------------------------------------------------
  private val frame = LocalFrame(52.2, 5.95)
  private fun toFix(x: Double, y: Double, acc: Double, v: Double?, course: Double?, t: Long) =
      Fix(frame.lat(y), frame.lon(x), acc, v, course, t)

  private data class SimFix(val arriveMs: Long, val fix: Fix, val trueS: Double)

  private fun gps(seed: Int, roughReports: Boolean = false): List<SimFix> {
    val rnd = Random(seed)
    fun gauss() = sqrt(-2 * ln(rnd.nextDouble(1e-9, 1.0))) * cos(2 * Math.PI * rnd.nextDouble())
    val out = mutableListOf<SimFix>()
    var nx = 0.0; var ny = 0.0; var bias = 0.0; var gapUntil = 0L
    var t = 1_000L
    while (t < truth.last().tMs) {
      val tr = truthAt(t)
      nx = 0.9 * nx + gauss() * 2.5
      ny = 0.9 * ny + gauss() * 2.5
      // Sideways bias that drifts over tens of seconds (a lane or two off, sometimes more).
      bias = 0.97 * bias + gauss() * 1.6
      if (rnd.nextDouble() < 0.012) gapUntil = t + 2_000 + rnd.nextLong(4_000) // bridge, gantry, truck
      if (t >= gapUntil && rnd.nextDouble() > 0.08) {
        val (x, y) = at(tr.s)
        val h = heading(tr.s)
        // Fix taken now; the left-hand normal of the road shifts it sideways by the bias.
        var ex = nx - cos(Math.toRadians(h)) * bias
        var ey = ny + sin(Math.toRadians(h)) * bias
        val r = rnd.nextDouble()
        var acc = when {
          // Some phones (or the fused provider on "balanced") report 15-35 m all the time at speed.
          roughReports -> if (r < 0.9) 15.0 + rnd.nextDouble() * 20 else 35.0 + rnd.nextDouble() * 15
          r < 0.65 -> 5.0 + rnd.nextDouble() * 10
          r < 0.93 -> 15.0 + rnd.nextDouble() * 15
          else -> 30.0 + rnd.nextDouble() * 20
        }
        // (The phone has had a GPS lock since before the trip: no stray fix among the first few.)
        if (t > 5_000 && rnd.nextDouble() < 0.05) { // multipath: 60–300 m off, claiming to be fine
          val a = rnd.nextDouble() * 2 * Math.PI
          val d = 60 + rnd.nextDouble() * 240
          ex += sin(a) * d; ey += cos(a) * d
          acc = 8.0 + rnd.nextDouble() * 10
        }
        val speed = if (rnd.nextDouble() < 0.1) null else max(0.0, tr.v + gauss() * 0.4)
        val course = if (speed == null) null else normDeg(h + gauss() * 2)
        val lag = 150L + rnd.nextLong(750)
        out += SimFix(t + lag, toFix(x + ex, y + ey, acc, speed, course, t), tr.s)
      }
      t += 1_000
    }
    return out.sortedBy { it.arriveMs }
  }

  // ---- The navigation core's step logic (Ferrostar 0.59), old and new set-ups. ---------------------
  private class Config(
      val advanceAccuracy: Double,
      val deviationAccuracy: Double,
      val orOnLaterStep: Boolean,
      val rerouteOnLaterStep: Boolean,
      val rerouteCooldownMs: Long,
      val rerouteMoveM: Double,
  )

  private val oldConfig = Config(32.0, 15.0, orOnLaterStep = false, rerouteOnLaterStep = true, rerouteCooldownMs = 5_000, rerouteMoveM = 50.0)
  private val newConfig = Config(40.0, 40.0, orOnLaterStep = true, rerouteOnLaterStep = false, rerouteCooldownMs = 8_000, rerouteMoveM = 150.0)

  data class Outcome(
      /** Seconds the instruction on screen was for a junction the car had passed by over 100 m. */
      val staleS: Double,
      /** Longest such stretch, s. */
      val longestStaleS: Double,
      /** Instructions skipped while the car was still 100 m+ before their junction. */
      val earlySkips: Int,
      val reroutes: Int,
      /** Instructions that never showed as "current" while the car drove their step. */
      val missedSteps: Int,
  )

  private fun drive(fixes: List<SimFix>, cfg: Config, matched: Boolean): Outcome {
    val filter = FixFilter()
    val matcher = RouteMatcher().apply {
      setRoute(road.map { frame.lat(it.second) to frame.lon(it.first) }, "route")
    }
    val watchdog = StepWatchdog()
    var k = 0
    var entered = false
    var lastRerouteMs = Long.MIN_VALUE / 2
    var lastReroutePos: Pair<Double, Double>? = null
    var pendingReroute: Long? = null
    var reroutes = 0
    var earlySkips = 0
    val shown = BooleanArray(stepEnds.size).also { it[0] = true }
    var staleMs = 0L; var stretch = 0L; var longest = 0L
    var prevArrive = 0L

    fun advance(trueS: Double) {
      if (k >= stepEnds.size - 1) return
      if (trueS < stepEnds[k] - 100) earlySkips++
      k++; entered = false; shown[k] = true
    }

    // The app's pipeline also bridges GPS gaps: once a second, TunnelBridge may predict a fix.
    val bridge = TunnelBridge().apply { setRoute(road.map { frame.lat(it.second) to frame.lon(it.first) }, "route") }
    val ticks = (1_000L..fixes.last().arriveMs step 1_000L).map { SimFix(it, Fix(0.0, 0.0, 0.0, null, null, it, predicted = true), -1.0) }
    val events = (fixes + ticks).sortedBy { it.arriveMs }

    for (ev in events) {
      val sf =
          if (ev.trueS >= 0) ev
          else if (!matched) {
            // Old app: nothing happens between fixes; only count the time.
            ev.copy(fix = ev.fix.copy(accuracyM = Double.NaN))
          } else {
            val predicted = bridge.predict(ev.arriveMs)
            if (predicted == null) ev.copy(fix = ev.fix.copy(accuracyM = Double.NaN))
            else ev.copy(fix = predicted, trueS = truthAt(ev.arriveMs).s)
          }
      // Time between events: is the instruction on screen stale?
      val tr = truthAt(sf.arriveMs)
      val dt = sf.arriveMs - prevArrive
      prevArrive = sf.arriveMs
      if (k < stepEnds.size - 1 && tr.s > stepEnds[k] + 100) { staleMs += dt; stretch += dt; longest = max(longest, stretch) } else stretch = 0

      // A requested new route arrives 2 s later: the same road from where the car is now.
      pendingReroute?.let { at ->
        if (sf.arriveMs >= at) {
          pendingReroute = null
          k = stepEnds.indexOfFirst { it > tr.s }.coerceAtLeast(0); entered = false; shown[k] = true
        }
      }

      val raw = sf.fix
      if (raw.accuracyM.isNaN()) continue
      val fix: Fix =
          if (!matched) raw
          else {
            val f = (if (raw.predicted) raw else filter.accept(raw)?.also(bridge::onRealFix)) ?: continue
            val m = matcher.match(f)
            if (m.onRoute && k < stepEnds.size - 1 &&
                watchdog.check(k, stepEnds[k], m.progressM, f.timeMs)) advance(sf.trueS)
            m.fix
          }
      val p = frame.x(fix.lon) to frame.y(fix.lat)

      // Several steps per fix, like Ferrostar's loop.
      var guard = 0
      while (guard++ < stepEnds.size && k < stepEnds.size) {
        val dStep = distToLine(p, stepLines[k])
        val onLater = dStep > 50 && (k + 1 until stepEnds.size).any { distToLine(p, stepLines[it]) <= 50 }
        val deviated = fix.accuracyM <= cfg.deviationAccuracy && dStep > 50
        val offRoute = deviated && !onLater
        if (deviated && (offRoute || cfg.rerouteOnLaterStep) && pendingReroute == null &&
            sf.arriveMs - lastRerouteMs > cfg.rerouteCooldownMs &&
            (lastReroutePos?.let { hypot(it.first - p.first, it.second - p.second) > cfg.rerouteMoveM } ?: true)) {
          reroutes++; lastRerouteMs = sf.arriveMs; lastReroutePos = p; pendingReroute = sf.arriveMs + 2_000
        }
        if (k == stepEnds.size - 1) break
        val accOk = fix.accuracyM <= cfg.advanceAccuracy
        var go = false
        if (!entered) entered = accOk && hypot(p.first - at(stepEnds[k]).first, p.second - at(stepEnds[k]).second) <= 30
        else if (accOk && dStep > 5 && !offRoute) go = true
        if (cfg.orOnLaterStep && accOk && !offRoute && dStep > 50) go = true
        if (!go) break
        advance(sf.trueS)
      }
    }
    return Outcome(staleMs / 1000.0, longest / 1000.0, earlySkips, reroutes, shown.count { !it })
  }

  @Test
  fun motorwayTripNeverFreezes() {
    val seeds = 1..8
    val report = StringBuilder()
    val checks = mutableListOf<() -> Unit>()
    for ((label, rough) in listOf("phone reporting 5-50 m accuracy" to false, "phone reporting 15-50 m accuracy" to true)) {
      val before = seeds.map { drive(gps(it, rough), oldConfig, matched = false) }
      val after = seeds.map { drive(gps(it, rough), newConfig, matched = true) }
      fun List<Outcome>.avg(f: (Outcome) -> Double) = "%.1f".format(map(f).average())
      report.appendLine("${"%.1f".format(routeKm)} km motorway trip at up to 130 km/h, ${stepEnds.size} instructions, $label, ${seeds.count()} drives")
      report.appendLine()
      report.appendLine("| | before | after |")
      report.appendLine("|---|---|---|")
      report.appendLine("| instruction stale (car 100 m+ past the junction), s per trip | ${before.avg { it.staleS }} | ${after.avg { it.staleS }} |")
      report.appendLine("| longest stale stretch, s (worst trip) | ${"%.0f".format(before.maxOf { it.longestStaleS })} | ${"%.0f".format(after.maxOf { it.longestStaleS })} |")
      report.appendLine("| instructions never shown, per trip | ${before.avg { it.missedSteps.toDouble() }} | ${after.avg { it.missedSteps.toDouble() }} |")
      report.appendLine("| skipped too early, per trip | ${before.avg { it.earlySkips.toDouble() }} | ${after.avg { it.earlySkips.toDouble() }} |")
      report.appendLine("| new routes requested while on the route, per trip | ${before.avg { it.reroutes.toDouble() }} | ${after.avg { it.reroutes.toDouble() }} |")
      report.appendLine()
      checks += { for (o in after) {
        assertTrue("$label: instruction stale for ${o.longestStaleS} s in one go", o.longestStaleS <= 6.0)
        assertEquals("$label: instructions skipped early", 0, o.earlySkips)
        assertEquals("$label: instructions never shown", 0, o.missedSteps)
        assertEquals("$label: new routes requested while on the route", 0, o.reroutes)
      } }
    }
    println(report)
    File("build/high-speed-drive.md").apply { parentFile?.mkdirs() }.writeText(report.toString())
    checks.forEach { it() }
  }

  @Test
  fun leavingTheRouteStillReroutes() {
    // The exit ramp starts at 7.65 km (a 70° bend); the car misses it and carries straight on.
    val matcher = RouteMatcher().apply { setRoute(road.map { frame.lat(it.second) to frame.lon(it.first) }, "r") }
    val exit = 7_654.0
    val h = heading(exit - 20)
    val (ex, ey) = at(exit)
    var offAtS: Double? = null
    for (i in 0 until 40) {
      val s = 7_000.0 + i * 33.0
      val (x, y) = if (s < exit) at(s) else (ex + sin(Math.toRadians(h)) * (s - exit)) to (ey + cos(Math.toRadians(h)) * (s - exit))
      val r = matcher.match(toFix(x, y, 8.0, 33.0, if (s < exit) heading(s) else h, 1_000L * i))
      if (!r.onRoute && offAtS == null) offAtS = s
      if (s < exit) assertTrue("on the route at $s m but not matched", r.onRoute)
    }
    assertTrue("never let the real position through", offAtS != null)
    // Believed within about 6 s at 33 m/s once the car is clearly away from the route.
    assertTrue("off route only at ${offAtS} m", offAtS!! < exit + 33 * 8)
  }

  @Test
  fun glitchOffTheRoadIsRiddenOut() {
    val matcher = RouteMatcher().apply { setRoute(road.map { frame.lat(it.second) to frame.lon(it.first) }, "r") }
    for (i in 0 until 30) {
      val s = 1_000.0 + i * 36.0
      var (x, y) = at(s)
      // Two fixes 120 m to the side (multipath), the core must not see them.
      if (i == 12 || i == 13) { x -= cos(Math.toRadians(heading(s))) * 120; y += sin(Math.toRadians(heading(s))) * 120 }
      // And one that jumps 150 m ahead along the road.
      if (i == 20) { x += sin(Math.toRadians(heading(s))) * 150; y += cos(Math.toRadians(heading(s))) * 150 }
      val r = matcher.match(toFix(x, y, 10.0, 36.0, heading(s), 1_000L * i))
      assertTrue("fix $i went off the route", r.onRoute)
      val p = r.progressM!!
      assertTrue("fix $i at $p m, car at $s m", abs(p - s) < 60)
    }
  }

  @Test
  fun speedShownEvenWhenThePhoneSendsNone() {
    // Some phones send no speed with their fixes (the speedometer showed "–"). The speed is then
    // worked out from the positions, and it survives matching onto the route.
    val filter = FixFilter()
    val matcher = RouteMatcher().apply { setRoute(road.map { frame.lat(it.second) to frame.lon(it.first) }, "r") }
    var last: Fix? = null
    for (i in 0 until 12) {
      val (x, y) = at(1_000.0 + i * 33.3)
      val f = filter.accept(toFix(x, y, 8.0, null, null, 1_000L * i)) ?: continue
      last = matcher.match(f).fix
    }
    val kmh = last!!.speedMps!! * 3.6
    assertTrue("speed $kmh km/h, car at 120", abs(kmh - 120) < 8)
  }
}
