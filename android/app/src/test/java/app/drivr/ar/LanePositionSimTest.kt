package app.drivr.ar

import java.io.File
import kotlin.math.abs
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Which lane is the car in, measured on simulated drives: the [MotorwayWorld] is rendered through
 * the phone's camera model at 5 frames a second, and only the pixels go into the pipeline
 * ([LaneDetector] → [RoadLineScanner] → [LanePositionTracker] → [laneMove]), exactly as on the
 * phone. The truth is known, so each condition gets a score. Results are written to
 * build/reports/lane-position.txt.
 *
 * What this does NOT prove: that real paint, real cameras, real rain and real night look like
 * this. It proves the logic does the right thing with pictures that behave like the real thing,
 * and it gives the numbers to compare against once recorded camera frames from a real drive are
 * replayed (see [FrameLogReplayTest]).
 */
class LanePositionSimTest {
  private val world = MotorwayWorld()
  private val drive = MotorwayDrive(world)

  data class Score(
      val name: String,
      val frames: Int,
      /** Fraction of frames where the lanes to the left / right were known (confident). */
      val knownLeft: Double,
      val knownRight: Double,
      /** Of those, the fraction that was right. */
      val rightLeft: Double,
      val rightRight: Double,
      /** Lane changes counted (truth: 3). */
      val changes: Int,
      /** Exit-lane advice: frames with a confident advice, and of those correct. */
      val adviceKnown: Double,
      val adviceRight: Double,
      val msPerFrame: Double,
  )

  private fun run(name: String, c: MotorwayWorld.Conditions, seed: Int = 3): Score {
    val rnd = Random(seed)
    val detector = LaneDetector()
    val scanner = RoadLineScanner()
    val tracker = LanePositionTracker()
    val lock = LaneLock()
    val fps = 5.0
    var frames = 0
    var kl = 0
    var kr = 0
    var okl = 0
    var okr = 0
    var adv = 0
    var advOk = 0
    var advFrames = 0
    var nanos = 0L
    var t = 0.0
    while (t < drive.durationS) {
      val s = drive.at(t)
      // The pose the app has: true, plus a little error (the pose pipeline is tested elsewhere).
      val pose = CameraPose(headingDeg = s.headingDeg + rnd.nextDouble(-0.3, 0.3), pitchDownDeg = 6.0 + rnd.nextDouble(-0.3, 0.3), rollDeg = 0.0, heightM = 1.3)
      val truePose = CameraPose(s.headingDeg, 6.0, 0.0, 1.3)
      val hi = world.render(s.x, s.y, truePose, 480, 640, 68.0, c, world.trucks(t, s.y, s.lane, c), seed = frames)
      val img = downsample(hi, 256)
      val tn = (t * 1e9).toLong()
      val t0 = System.nanoTime()
      val m = detector.detect(img, pose, 68.0, 0.0, null, lock.widthM)
      lock.onMeasurement(m, tn, turning = false)
      val scan = scanner.scan(hi, pose.copy(pitchDownDeg = pose.pitchDownDeg + (m?.pitchErrorDeg ?: 0.0).coerceIn(-3.0, 3.0)), 68.0, 0.0, null)
      tracker.onFrame(scan, lock.widthM, tn)
      nanos += System.nanoTime() - t0
      val pos = tracker.position()
      val truthL = s.lane
      val truthR = world.lanesAt(s.y) - 1 - s.lane
      // Skip the frames while the car is on the line: there "which lane" has no one answer.
      val onLine = drive.changes.any { (t0c, _) -> t in t0c + 1.0..t0c + 3.2 }
      if (!onLine) {
        frames++
        if (pos.lanesLeft != null && pos.leftConfidence >= LANE_MOVE_MIN_CONFIDENCE) {
          kl++
          if (pos.lanesLeft == truthL) okl++
        }
        if (pos.lanesRight != null && pos.rightConfidence >= LANE_MOVE_MIN_CONFIDENCE) {
          kr++
          if (pos.lanesRight == truthR) okr++
        }
        // Advice for the exit: only the exit lane (rightmost of 4) is usable, once it's open.
        if (world.lanesAt(s.y) == 4) {
          advFrames++
          val move = laneMove(listOf(false, false, false, true), pos)
          if (move != null) {
            adv++
            if (move.changes == 3 - s.lane) advOk++
          }
        }
      }
      t += 1.0 / fps
    }
    val n = frames.toDouble()
    return Score(
        name, frames, kl / n, kr / n,
        if (kl > 0) okl.toDouble() / kl else 1.0,
        if (kr > 0) okr.toDouble() / kr else 1.0,
        tracker.position().changesSeen,
        if (advFrames > 0) adv.toDouble() / advFrames else 0.0,
        if (adv > 0) advOk.toDouble() / adv else 1.0,
        nanos / 1e6 / (drive.durationS * fps),
    )
  }

  private fun pct(v: Double) = "%3.0f%%".format(v * 100)

  @Test
  fun scoresPerCondition() {
    val scores = listOf(
        run("day, fresh paint", MotorwayWorld.Conditions()),
        run("day, worn paint", MotorwayWorld.Conditions(paint = 0.35)),
        run("day, trucks alongside", MotorwayWorld.Conditions(traffic = true)),
        run("rain on the windscreen", MotorwayWorld.Conditions(rain = true)),
        run("night, headlights", MotorwayWorld.Conditions(light = MotorwayWorld.Light.NIGHT)),
        run("night + rain", MotorwayWorld.Conditions(light = MotorwayWorld.Light.NIGHT, rain = true)),
        run("no markings", MotorwayWorld.Conditions(noMarkings = true)),
    )
    val report = buildString {
      appendLine("Which lane, simulated motorway drive (3 lanes + exit lane, 3 lane changes, 58 s at 100 km/h, 5 fps)")
      appendLine("known = share of frames with a confident answer; right = share of those answers that were correct")
      appendLine()
      appendLine("%-24s %8s %8s %8s %8s %8s %10s %10s %8s".format("condition", "L known", "L right", "R known", "R right", "changes", "exit adv.", "adv right", "ms/frame"))
      for (s in scores) {
        appendLine("%-24s %8s %8s %8s %8s %8s %10s %10s %8.1f".format(
            s.name, pct(s.knownLeft), pct(s.rightLeft), pct(s.knownRight), pct(s.rightRight), "${s.changes}/3",
            pct(s.adviceKnown), pct(s.adviceRight), s.msPerFrame))
      }
    }
    println(report)
    File("build/reports").mkdirs()
    File("build/reports/lane-position.txt").writeText(report)

    val day = scores[0]
    assertEquals(3, day.changes)
    assertTrue("day: left known ${day.knownLeft}", day.knownLeft > 0.6)
    assertTrue("day: right known ${day.knownRight}", day.knownRight > 0.6)
    assertTrue("day: left right ${day.rightLeft}", day.rightLeft > 0.95)
    assertTrue("day: right right ${day.rightRight}", day.rightRight > 0.95)
    assertTrue("day: exit advice ${day.adviceRight}", day.adviceRight > 0.95)
    // Every condition: a confident answer is a right answer (it may say "don't know" instead).
    for (s in scores) {
      assertTrue("${s.name}: left ${s.rightLeft}", s.rightLeft >= 0.9)
      assertTrue("${s.name}: right ${s.rightRight}", s.rightRight >= 0.9)
      assertTrue("${s.name}: advice ${s.adviceRight}", s.adviceRight >= 0.9)
    }
    // Nothing to see: never pretends to know.
    val none = scores.last()
    assertEquals(0.0, none.knownLeft, 1e-9)
    assertEquals(0.0, none.knownRight, 1e-9)
    assertEquals(0.0, none.adviceKnown, 1e-9)
  }

  @Test
  fun laneMoveCountsFromTheRightEdgeForAnExit() {
    // Car sure to be in the rightmost through lane, exit lane open: one lane right.
    val pos = LanePosition(2, 1, 0.9f, 0.9f, left = doubleArrayOf(0.02, 0.03, 0.9, 0.03, 0.01, 0.01), right = doubleArrayOf(0.03, 0.9, 0.03, 0.02, 0.01, 0.01))
    val m = laneMove(listOf(false, false, false, true), pos)!!
    assertEquals(1, m.changes)
    assertEquals(2, m.carIndex)
    // Already in it.
    val inIt = LanePosition(3, 0, 0.9f, 0.9f, left = doubleArrayOf(0.02, 0.02, 0.03, 0.9, 0.02, 0.01), right = doubleArrayOf(0.9, 0.04, 0.03, 0.01, 0.01, 0.01))
    assertEquals(0, laneMove(listOf(false, false, false, true), inIt)!!.changes)
    // Not sure: no advice from the camera (the strip falls back to the worst case).
    val unsure = LanePosition(null, null, 0.3f, 0.3f, left = DoubleArray(6) { 1.0 / 6 }, right = DoubleArray(6) { 1.0 / 6 })
    assertEquals(null, laneMove(listOf(false, false, false, true), unsure))
  }

  @Test
  fun carpetStepsOneLaneAtATimeOnlyWhenItIsTime() {
    val move = LaneMove(2, 0, 0.9f)
    assertEquals(0, carpetLaneStep(move, 3000.0, 1700.0))
    assertEquals(1, carpetLaneStep(move, 1200.0, 1700.0))
    assertEquals(-1, carpetLaneStep(LaneMove(-1, 2, 0.9f), 600.0, 900.0))
    assertEquals(0, carpetLaneStep(null, 600.0, 900.0))
    assertEquals(0, carpetLaneStep(LaneMove(0, 1, 0.9f), 600.0, 900.0))
  }

  @Test
  fun shiftRampLeavesTheStartAndMovesTheEnd() {
    val line = listOf(Enu(0.0, 0.0), Enu(0.0, 200.0))
    val out = shiftRamp(line, 3.5, 20.0, 70.0)
    assertEquals(0.0, out.first().x, 1e-9)
    assertEquals(3.5, out.last().x, 1e-9)
    val mid = out.minByOrNull { abs(it.y - 45.0) }!!
    assertTrue(mid.x in 1.0..2.5)
    assertTrue(out.filter { it.y < 20.0 }.all { abs(it.x) < 1e-9 })
  }

  @Test
  fun budgetBacksOffWhenHot() {
    assertEquals(180L, CameraBudget.of(0, false, true, true).intervalMs)
    assertTrue(CameraBudget.of(0, false, true, true).laneScan)
    assertEquals(360L, CameraBudget.of(2, false, true, true).intervalMs)
    assertEquals(false, CameraBudget.of(3, false, true, true).laneLines)
    assertEquals(false, CameraBudget.of(0, false, false, true).laneScan)
  }
}
