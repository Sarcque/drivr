package app.drivr.ar

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.util.zip.GZIPOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Replays recorded AR camera frames (Settings › Developer › Record trips + Also record AR camera
 * frames; the phone writes `<trip>.lanecam.gz` next to the trip) through the lane pipeline.
 *
 * Replay a real drive:
 *
 *     DRIVR_LANE_REPLAY=/path/to/2026-12-05_15-12-03.lanecam.gz \
 *       ./gradlew testDebugUnitTest --tests app.drivr.ar.FrameLogReplayTest
 *
 * (a folder works too: every .lanecam.gz in it). The report goes to
 * build/reports/lane-replay.txt: per second, what the pipeline sees now versus what the phone
 * concluded in the car, so a change to the detector can be checked on real roads.
 */
class FrameLogReplayTest {

  /** Replays [frames]; returns the report and the final position. */
  private fun replay(name: String, frames: List<RecordedFrame>): Pair<String, LanePosition> {
    val detector = LaneDetector()
    val scanner = RoadLineScanner()
    val lock = LaneLock()
    val tracker = LanePositionTracker()
    var ownFound = 0
    var known = 0
    var agree = 0
    var compared = 0
    var nanos = 0L
    val sb = StringBuilder()
    sb.appendLine("== $name: ${frames.size} frames")
    var lastPrintMs = Long.MIN_VALUE
    for (f in frames) {
      val tn = f.tMs * 1_000_000L
      val t0 = System.nanoTime()
      val small = downsample(f.img, 256)
      val m = detector.detect(small, f.pose, f.fovDeg, f.routeHeadingDeg, f.route.takeIf { it.size >= 2 }, lock.widthM)
      lock.onMeasurement(m, tn, turning = false)
      val scan = scanner.scan(f.img, f.pose, f.fovDeg, f.routeHeadingDeg, f.route.takeIf { it.size >= 2 })
      tracker.onFrame(scan, lock.widthM, tn)
      nanos += System.nanoTime() - t0
      val p = tracker.position()
      if (m != null && m.confidence >= 0.2f) ownFound++
      if (p.lanesLeft != null || p.lanesRight != null) known++
      if (f.appLanesLeft >= 0 || f.appLanesRight >= 0) {
        compared++
        if ((f.appLanesLeft < 0 || f.appLanesLeft == p.lanesLeft) && (f.appLanesRight < 0 || f.appLanesRight == p.lanesRight)) agree++
      }
      if (f.tMs - lastPrintMs >= 1000) {
        lastPrintMs = f.tMs
        sb.appendLine(
            "%8.1f s  %5.1f km/h  lines: %-48s  now L=%s R=%s  phone L=%s R=%s  %s".format(
                (f.tMs - frames.first().tMs) / 1000.0,
                f.speedMps * 3.6,
                scan?.lines?.joinToString(" ") { "%.1f%s".format(it.xM, it.kind.name[0]) }?.take(48) ?: "-",
                p.lanesLeft ?: "?", p.lanesRight ?: "?",
                f.appLanesLeft.takeIf { it >= 0 } ?: "?", f.appLanesRight.takeIf { it >= 0 } ?: "?",
                if (f.activeLanes.isNotEmpty()) "lanes ${f.activeLanes.joinToString("") { if (it) "1" else "0" }} in %.0f m".format(f.distanceToManeuverM) else ""))
      }
    }
    val n = frames.size.coerceAtLeast(1).toDouble()
    sb.appendLine("own lane found %.0f%%, lane position known %.0f%%, agrees with phone %.0f%% (%d frames), lane changes %d, %.1f ms/frame".format(
        100 * ownFound / n, 100 * known / n, if (compared > 0) 100.0 * agree / compared else 100.0, compared, tracker.position().changesSeen, nanos / 1e6 / n))
    return sb.toString() to tracker.position()
  }

  @Test
  fun recordingRoundTripsAndReplays() {
    // Record 20 s of the simulated motorway exactly as the phone would, then replay the file.
    val world = MotorwayWorld()
    val drive = MotorwayDrive(world)
    val bytes = ByteArrayOutputStream()
    val tracker = LanePositionTracker()
    val scanner = RoadLineScanner()
    DataOutputStream(GZIPOutputStream(bytes)).use { out ->
      FrameLog.writeHeader(out)
      var t = 4.0
      while (t < 24.0) {
        val s = drive.at(t)
        val pose = CameraPose(s.headingDeg, 6.0, 0.0, 1.3)
        val hi = world.render(s.x, s.y, pose, 480, 640, 68.0, MotorwayWorld.Conditions(), emptyList(), seed = (t * 10).toInt())
        val route = listOf(Enu(0.0, 0.0), Enu(0.0, 100.0))
        tracker.onFrame(scanner.scan(hi, pose, 68.0, 0.0, route), 3.5, (t * 1e9).toLong())
        FrameLog.write(out, (t * 1000).toLong(), hi, pose, 68.0, 0.0, route, drive.speed, 3.5, listOf(false, false, true), 1500.0 - t * 27.8, tracker.position())
        t += 0.5
      }
    }
    val raw = bytes.toByteArray()
    val frames = FrameLog.read(ByteArrayInputStream(raw))
    assertEquals(40, frames.size)
    val f0 = frames.first()
    assertEquals(480, f0.img.width)
    assertEquals(640, f0.img.height)
    assertEquals(3, f0.activeLanes.size)
    // Only the road band is stored: well under the full picture per frame.
    val perFrame = raw.size / frames.size
    println("recorded ${raw.size / 1024} kB for ${frames.size} frames (${perFrame / 1024} kB per frame)")
    assertTrue("$perFrame bytes per frame", perFrame < 60_000)
    val (report, pos) = replay("simulated recording", frames)
    println(report)
    // One lane change (left lane -> middle at 12 s) seen in the replay, and the replay agrees
    // with what was "seen live".
    assertEquals(1, pos.changesSeen)
    assertEquals(1, pos.lanesLeft)
  }

  @Test
  fun replayRealRecording() {
    val path = System.getenv("DRIVR_LANE_REPLAY") ?: return
    val f = File(path)
    val files = if (f.isDirectory) f.listFiles { x -> x.name.endsWith(".lanecam.gz") }!!.sorted() else listOf(f)
    val out = StringBuilder()
    for (file in files) out.append(replay(file.name, file.inputStream().use { FrameLog.read(it) }).first).appendLine()
    println(out)
    File("build/reports").mkdirs()
    File("build/reports/lane-replay.txt").writeText(out.toString())
  }
}
