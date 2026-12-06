package app.drivr.ar

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.tan

// Which lane the car is in, from the camera.
//
// [LaneDetector] finds the two lines of the car's own lane. This file looks wider: every lane line
// across the road (up to about 10 m either side), whether each is solid or dashed, and from that
// how many lanes there are to the left and to the right of the car. A solid line is the edge of
// the road (or of the hard shoulder), a dashed one has another lane behind it. Lane changes are
// seen as the car crossing a line. All of it is plain Kotlin on the small grey frame the AR view
// already analyses: no model, no cloud, a few milliseconds per frame.

/** What a lane line looks like along the road. */
enum class LineKind { SOLID, DASHED, UNKNOWN }

/**
 * One lane line, [xM] metres to the right of the camera (negative: left) at the near end of the
 * grid, running at the lane's angle.
 */
data class RoadLine(val xM: Double, val kind: LineKind, val coverage: Float, val seenM: Double)

/** All lines found across the road, and how far to each side the road could be seen at all. */
data class RoadScan(val lines: List<RoadLine>, val visibleLeftM: Double, val visibleRightM: Double)

/**
 * Finds every lane line across the road in a camera frame, with the same bird's-eye grid as
 * [LaneDetector] but wider (±[halfSpanM]) and further (to [farM]).
 *
 * Solid or dashed is read from how the line is covered along the grid: a line that runs unbroken
 * for 7 m or more is solid; one with a gap between two stretches of paint is dashed. A car ahead
 * only hides the far end of a line (a gap at the end, not between two dashes), so it doesn't make
 * a solid line look dashed; a line that can't be told is [LineKind.UNKNOWN] and only counts as
 * "a line is there".
 */
class RoadLineScanner(
    private val nearM: Double = 8.0,
    private val farM: Double = 32.0,
    private val rowStepM: Double = 0.5,
    private val halfSpanM: Double = 10.5,
    private val colStepM: Double = 0.08,
) {
  private val rows = ((farM - nearM) / rowStepM).toInt() + 1
  private val cols = (2 * halfSpanM / colStepM).roundToInt() + 1
  // Reused between frames: the camera thread calls this 2-5 times a second.
  private val hit = BooleanArray(rows * cols)
  private val ok = BooleanArray(rows * cols)
  private val line = FloatArray(cols)

  /**
   * [angleDeg]: the lane's angle off the grid, from [LaneDetector] (lines are searched along it).
   * Returns null when too little of the road was visible.
   */
  fun scan(
      img: LumaImage,
      pose: CameraPose,
      fovDeg: Double,
      headingDeg: Double,
      route: List<Enu>? = null,
      angleDeg: Double = 0.0,
  ): RoadScan? {
    val p = ArProjector(pose, img.width.toFloat(), img.height.toFloat(), fovDeg)
    val yaw = Math.toRadians(headingDeg)
    var usedRows = 0
    for (k in 0 until rows) {
      val d = nearM + k * rowStepM
      val pd = route?.let { pointAndDirectionAt(it, d) }
      val bx: Double
      val by: Double
      val rx: Double
      val ry: Double
      if (pd != null) {
        bx = pd.first.x - route[0].x
        by = pd.first.y - route[0].y
        rx = pd.second.y
        ry = -pd.second.x
      } else {
        bx = kotlin.math.sin(yaw) * d
        by = kotlin.math.cos(yaw) * d
        rx = kotlin.math.cos(yaw)
        ry = -kotlin.math.sin(yaw)
      }
      var valid = 0
      val base = k * cols
      for (j in 0 until cols) {
        hit[base + j] = false
        val x = -halfSpanM + j * colStepM
        val s = p.project(Enu(bx + rx * x, by + ry * x), 1.0)
        if (s == null || s.x < 0f || s.y < 0f || s.x > img.width - 1.001f || s.y > img.height - 1.001f) {
          ok[base + j] = false
          continue
        }
        val v = sampleBilinear(img, s.x, s.y)
        line[j] = v
        ok[base + j] = v < 250f
        if (ok[base + j]) valid++
      }
      if (valid < 40) {
        for (j in 0 until cols) ok[base + j] = false
        continue
      }
      usedRows++
      var mean = 0.0
      var n = 0
      for (j in 0 until cols) if (ok[base + j]) { mean += line[j]; n++ }
      mean /= n
      var dev = 0.0
      for (j in 0 until cols) if (ok[base + j]) dev += abs(line[j] - mean)
      dev /= n
      val minRise = max(10.0, 1.2 * dev).toFloat()
      for (j in 6 until cols - 6) {
        if (!ok[base + j] || !ok[base + j - 6] || !ok[base + j + 6] || !ok[base + j - 3] || !ok[base + j + 3]) continue
        val left = (line[j - 3] + line[j - 4] + line[j - 5] + line[j - 6]) / 4f
        val right = (line[j + 3] + line[j + 4] + line[j + 5] + line[j + 6]) / 4f
        if (line[j] - max(left, right) < minRise) continue
        if (line[j] < line[j - 1] || line[j] < line[j + 1]) continue
        hit[base + j] = true
      }
    }
    if (usedRows < 8) return null

    // Votes and visibility per lateral position, along the lane's angle (a slanted line still
    // lands in one bin).
    val slope = tan(Math.toRadians(angleDeg.coerceIn(-8.0, 8.0)))
    val votes = FloatArray(cols)
    val seen = IntArray(cols)
    for (k in 0 until rows) {
      val dd = k * rowStepM
      val shift = slope * dd / colStepM
      val base = k * cols
      for (j in 0 until cols) {
        if (!ok[base + j]) continue
        val b = (j - shift).roundToInt()
        if (b !in 0 until cols) continue
        seen[b]++
        if (hit[base + j]) {
          votes[b] += 1f
          if (b > 0) votes[b - 1] += 0.5f
          if (b < cols - 1) votes[b + 1] += 0.5f
        }
      }
    }
    val minSeen = (5.0 / rowStepM).toInt()
    val cov = FloatArray(cols) { b -> if (seen[b] >= minSeen) votes[b] / seen[b] else 0f }
    var visL = 0.0
    var visR = 0.0
    for (b in 0 until cols) if (seen[b] >= minSeen) {
      val x = -halfSpanM + b * colStepM
      visL = min(visL, x)
      visR = max(visR, x)
    }

    // Rows where one pixel of the image covers less than 0.8 m of road: only there can a 9 m gap
    // between dashes be seen at all (further away, dashes blur into a solid line).
    val focal = (max(img.width, img.height) / 2.0) / tan(Math.toRadians(fovDeg) / 2.0)
    val resolvable = BooleanArray(rows) { k ->
      val d = nearM + k * rowStepM
      (d * d + pose.heightM * pose.heightM) / (pose.heightM * focal) <= 0.8
    }

    // Peaks: a line every 0.8 m at most (double lines count once; they mean the same).
    val sup = (0.8 / colStepM).toInt()
    val found = ArrayList<RoadLine>()
    for (b in 0 until cols) {
      val c = cov[b]
      if (c < 0.12f || votes[b] < 4f) continue
      var isMax = true
      for (o in max(0, b - sup)..min(cols - 1, b + sup)) {
        if (o != b && (cov[o] > c || (cov[o] == c && o < b))) { isMax = false; break }
      }
      if (!isMax) continue
      // Sub-bin position.
      var s = 0.0
      var w = 0.0
      for (o in max(0, b - 2)..min(cols - 1, b + 2)) {
        s += o * cov[o].toDouble()
        w += cov[o]
      }
      val pos = if (w > 0) s / w else b.toDouble()
      found += classify(pos, slope, resolvable)
    }
    return RoadScan(found, visL, visR)
  }

  /** Solid, dashed or unknown, from the paint along the line at bin [pos]. */
  private fun classify(pos: Double, slope: Double, resolvable: BooleanArray): RoadLine {
    var valid = 0
    var hits = 0
    // Paint (true) / no paint (false) along the line, near to far, resolvable rows only.
    val seq = ArrayList<Boolean>(rows)
    for (k in 0 until rows) {
      val j0 = (pos + slope * k * rowStepM / colStepM).roundToInt()
      if (j0 - 2 < 0 || j0 + 2 >= cols) continue
      val base = k * cols
      if (!ok[base + j0]) continue
      var h = false
      for (j in j0 - 2..j0 + 2) if (hit[base + j]) { h = true; break }
      valid++
      if (h) hits++
      if (resolvable[k]) seq += h
    }
    // Runs of paint, a single missed row bridged.
    val runs = ArrayList<IntArray>() // [first, last] indices into seq
    var i = 0
    while (i < seq.size) {
      if (!seq[i]) { i++; continue }
      var j = i
      while (j + 1 < seq.size && (seq[j + 1] || (j + 2 < seq.size && seq[j + 2]))) j++
      runs += intArrayOf(i, j)
      i = j + 1
    }
    val rowM = rowStepM
    val longestRun = runs.maxOfOrNull { (it[1] - it[0] + 1) * rowM } ?: 0.0
    var interiorGap = 0.0
    for (r in 1 until runs.size) interiorGap = max(interiorGap, (runs[r][0] - runs[r - 1][1] - 1) * rowM)
    // One short dash with clear road before and after it.
    val loneDash = runs.size == 1 && longestRun in 0.5..5.0 && runs[0][0] * rowM >= 2.0 && (seq.size - 1 - runs[0][1]) * rowM >= 2.0
    val coverage = if (valid > 0) hits.toFloat() / valid else 0f
    val kind =
        when {
          longestRun >= 7.0 -> LineKind.SOLID
          // A real gap between two dashes (not just the far end hidden behind a car), and no long
          // stretch of paint.
          (interiorGap >= 1.5 || loneDash) && longestRun < 6.0 -> LineKind.DASHED
          else -> LineKind.UNKNOWN
        }
    return RoadLine(-halfSpanM + pos * colStepM, kind, coverage, valid * rowStepM)
  }
}

/**
 * What one side of the car tells about the lanes there: at least [atLeast] lanes, or exactly
 * [exactly] when the road's edge (a solid line) was seen.
 */
data class SideEvidence(val atLeast: Int, val exactly: Int?)

/** The lines of the car's own lane in [scan]: nearest left and right of the camera. */
fun ownLines(scan: RoadScan, laneWidthM: Double): Pair<RoadLine?, RoadLine?> {
  val w = laneWidthM.coerceIn(2.6, 4.2)
  val l = scan.lines.filter { it.xM < 0 && it.xM > -(w + 0.4) }.maxByOrNull { it.xM }
  val r = scan.lines.filter { it.xM > 0 && it.xM < w + 0.4 }.minByOrNull { it.xM }
  // Both found but not a lane apart (a stray mark between): trust neither.
  if (l != null && r != null && (r.xM - l.xM) !in 0.7 * w..1.35 * w) return null to null
  return l to r
}

/**
 * Lanes beyond the car's own lane on [side] (-1 left, +1 right), walking outwards from the own
 * lane's line one lane width at a time. Null when nothing can be said.
 */
fun sideEvidence(scan: RoadScan, laneWidthM: Double, side: Int): SideEvidence? {
  val w = laneWidthM.coerceIn(2.6, 4.2)
  val (l, r) = ownLines(scan, w)
  var current = (if (side < 0) l else r) ?: return null
  var beyond = 0
  while (true) {
    if (current.kind == LineKind.SOLID) return SideEvidence(beyond, beyond)
    val at = current.xM + side * w
    // Is that part of the road in view at all? If not, we can only say "at least".
    val visible = if (side < 0) at >= scan.visibleLeftM + 0.3 else at <= scan.visibleRightM - 0.3
    val next =
        if (visible) scan.lines.filter { abs(it.xM - at) < 0.6 && (it.xM - current.xM) * side > 1.8 }.minByOrNull { abs(it.xM - at) }
        else null
    if (next == null) {
      val atLeast = if (current.kind == LineKind.DASHED) beyond + 1 else beyond
      return if (atLeast == 0) null else SideEvidence(atLeast, null)
    }
    beyond++
    current = next
    if (beyond >= LanePositionTracker.MAX_COUNT) return SideEvidence(beyond, null)
  }
}

/**
 * Where the car is across the road: how many lanes to its left and to its right, each with how
 * sure we are. Null counts: not known.
 */
data class LanePosition(
    val lanesLeft: Int?,
    val lanesRight: Int?,
    val leftConfidence: Float,
    val rightConfidence: Float,
    /** Lane changes seen since the start, + right. For diagnostics. */
    val changesSeen: Int = 0,
    /** Probabilities of 0..[LanePositionTracker.MAX_COUNT] lanes to the left / right. */
    val left: DoubleArray = DoubleArray(0),
    val right: DoubleArray = DoubleArray(0),
) {
  companion object {
    val UNKNOWN = LanePosition(null, null, 0f, 0f)
  }
}

/**
 * Keeps track of the lanes left and right of the car, from the camera only:
 * - each frame's [sideEvidence] (a solid line beside the car: no lane there; dashed: one more);
 * - the car crossing a lane line (the own lane's centre jumps by a lane's width, and stays);
 * - with nothing seen for a while, it forgets: back to "don't know" within about 15 seconds, so
 *   the advice falls back to what it said before there was a camera.
 *
 * Kept as two probabilities (lanes to the left, lanes to the right) rather than one lane number,
 * because roads gain and lose lanes: before an exit lane opens on the right, "rightmost lane" is
 * the right answer for the lanes on the right and says nothing about the left.
 */
class LanePositionTracker {
  companion object {
    /** Counts go 0..MAX_COUNT, the last meaning "this many or more". */
    const val MAX_COUNT = 5
    private const val FLOOR = 0.01
  }

  private val pL = DoubleArray(MAX_COUNT + 1) { 1.0 / (MAX_COUNT + 1) }
  private val pR = DoubleArray(MAX_COUNT + 1) { 1.0 / (MAX_COUNT + 1) }
  private var lastNanos = 0L
  private var lastGoodNanos = 0L
  private var changes = 0

  /**
   * One analysed camera frame: the wide scan ([scan], null if not run or nothing seen) and the lane
   * width being seen. [turning]: the car is turning hard (lines then mean little).
   */
  fun onFrame(scan: RoadScan?, laneWidthM: Double, nowNanos: Long, turning: Boolean = false) {
    val dt = if (lastNanos == 0L) 0.2 else ((nowNanos - lastNanos) / 1e9).coerceIn(0.0, 2.0)
    lastNanos = nowNanos
    val w = laneWidthM.coerceIn(2.6, 4.2)
    val own = scan?.let { ownLines(it, w) }
    val good = !turning && own != null && (own.first != null || own.second != null)
    // Forget slowly while lines are seen (a missed lane change), quickly once they aren't.
    val blind = (nowNanos - lastGoodNanos) / 1e9
    val rate = if (good) 0.01 else if (blind > 3.0) 0.15 else 0.03
    diffuse(pL, rate * dt)
    diffuse(pR, rate * dt)
    // Lines passing under the camera count whether or not the own lane is clear this frame.
    if (scan != null && !turning) detectCrossing(scan, w, nowNanos)
    if (!good) {
      if ((nowNanos - lastGoodNanos) / 1e9 > 1.0) tracked = emptyList()
      return
    }
    scan!!
    // The lines were out of sight for a while: a lane change may have happened unseen. Not
    // knowing which way, spread the belief to the neighbouring counts so the edges must confirm
    // it again before advice relies on it.
    val gapS = if (lastGoodNanos == 0L) 0.0 else (nowNanos - lastGoodNanos) / 1e9
    if (gapS >= 0.7) {
      val k = (0.12 * gapS).coerceAtMost(0.3)
      blur(pL, k)
      blur(pR, k)
    }
    lastGoodNanos = nowNanos
    sideEvidence(scan, w, -1)?.let { apply(pL, it) }
    sideEvidence(scan, w, +1)?.let { apply(pR, it) }
  }

  /**
   * A lane change is a line passing under the camera: each line near the camera is followed from
   * frame to frame, and when one that was clearly on the right is now clearly on the left, the
   * car moved one lane to the right (and the other way round). "Clearly" = more than 0.2 m off
   * the camera, so driving on a line doesn't count lane changes back and forth.
   */
  private fun detectCrossing(scan: RoadScan, w: Double, nowNanos: Long) {
    val maxStep = 0.8
    val now = scan.lines.filter { abs(it.xM) < 0.6 * w }.map { it.xM }
    val next = ArrayList<Tracked>()
    val used = BooleanArray(now.size)
    // Closest pairs first, so a line is matched to the track it really continues.
    val pairs = ArrayList<Triple<Int, Int, Double>>()
    for ((ti, tr) in tracked.withIndex()) for (i in now.indices) {
      val d = abs(now[i] - tr.x)
      if (d < maxStep) pairs += Triple(ti, i, d)
    }
    pairs.sortBy { it.third }
    val match = IntArray(tracked.size) { -1 }
    for ((ti, i, _) in pairs) if (match[ti] < 0 && !used[i]) {
      match[ti] = i
      used[i] = true
    }
    for ((ti, tr) in tracked.withIndex()) {
      val bi = match[ti]
      if (bi < 0) {
        // Not seen this frame (a gap between dashes): keep it for a second.
        if ((nowNanos - tr.seenNanos) / 1e9 < 1.0) next += tr
        continue
      }
      val x = now[bi]
      val side = if (x > 0.2) 1 else if (x < -0.2) -1 else 0
      var pending = tr.pendingDir
      if (pending != 0) {
        // Seen again: still on its new side (or on the camera) = the change is real.
        if (side == 0 || side == -pending) {
          shift(pending)
          changes += pending
        }
        pending = 0
      } else if (side != 0 && tr.side != 0 && side != tr.side && tr.age >= 3) {
        // Right of the camera before, left now: the car moved right. Only for a line followed
        // for a few frames (raindrops and glare make short-lived "lines"), and only once the next
        // frame agrees.
        pending = if (tr.side > 0) 1 else -1
      }
      next += Tracked(x, if (side != 0) side else tr.side, nowNanos, tr.age + 1, pending)
    }
    for (i in now.indices) if (!used[i]) {
      val x = now[i]
      next += Tracked(x, if (x > 0.2) 1 else if (x < -0.2) -1 else 0, nowNanos, 1, 0)
    }
    tracked = next
  }

  private data class Tracked(val x: Double, val side: Int, val seenNanos: Long, val age: Int, val pendingDir: Int)

  private var tracked: List<Tracked> = emptyList()

  /** The car moved one lane: +1 right, -1 left. */
  private fun shift(dir: Int) {
    if (dir > 0) {
      shiftUp(pL)
      shiftDown(pR)
    } else {
      shiftDown(pL)
      shiftUp(pR)
    }
  }

  fun position(): LanePosition {
    val (l, lc) = best(pL)
    val (r, rc) = best(pR)
    return LanePosition(l, r, lc, rc, changes, pL.copyOf(), pR.copyOf())
  }

  fun reset() {
    pL.fill(1.0 / (MAX_COUNT + 1))
    pR.fill(1.0 / (MAX_COUNT + 1))
    tracked = emptyList()
    lastNanos = 0L
    lastGoodNanos = 0L
    changes = 0
  }

  private fun best(p: DoubleArray): Pair<Int?, Float> {
    var bi = 0
    for (i in p.indices) if (p[i] > p[bi]) bi = i
    return (if (p[bi] >= 0.5) bi else null) to p[bi].toFloat()
  }

  private fun apply(p: DoubleArray, e: SideEvidence) {
    // How much one frame is believed. A frame's verdict is often shared by the next few (same
    // paint), so this is kept mild: about a second of consistent frames makes it sure.
    val miss = 0.45
    for (k in p.indices) {
      val like =
          when {
            e.exactly != null -> if (k == min(e.exactly, MAX_COUNT)) 1.0 else if (k > e.exactly) miss + 0.1 else miss
            else -> if (k >= min(e.atLeast, MAX_COUNT)) 1.0 else miss
          }
      p[k] *= like
    }
    normalize(p)
  }

  /** Moves [k] of each count's chance to each neighbour (one lane more, one fewer). */
  private fun blur(p: DoubleArray, k: Double) {
    val q = p.copyOf()
    for (i in p.indices) {
      p[i] = q[i] * (1 - 2 * k) + (if (i > 0) q[i - 1] * k else q[i] * k) + (if (i < p.lastIndex) q[i + 1] * k else q[i] * k)
    }
    normalize(p)
  }

  private fun diffuse(p: DoubleArray, e: Double) {
    val u = 1.0 / p.size
    val a = e.coerceIn(0.0, 1.0)
    for (i in p.indices) p[i] = (1 - a) * p[i] + a * u
  }

  private fun shiftUp(p: DoubleArray) {
    val last = p[MAX_COUNT]
    for (i in MAX_COUNT downTo 1) p[i] = p[i - 1]
    p[MAX_COUNT] += last
    p[0] = 0.0
    normalize(p)
  }

  private fun shiftDown(p: DoubleArray) {
    // Mass at 0 can't move further out: that verdict was wrong. Spread it.
    for (i in 0 until MAX_COUNT) p[i] = p[i + 1]
    p[MAX_COUNT] = p[MAX_COUNT] * 0.5
    normalize(p)
  }

  private fun normalize(p: DoubleArray) {
    var s = p.sum()
    if (s <= 1e-12) {
      p.fill(1.0 / p.size)
      return
    }
    for (i in p.indices) p[i] = max(FLOOR, p[i] / s)
    s = p.sum()
    for (i in p.indices) p[i] /= s
  }
}

/**
 * What the lane position means for the next maneuver: [changes] lanes to move (+ right, - left,
 * 0 = already in a lane that works), and the car's lane counted from the left on the lane strip
 * ([carIndex], null if that can't be said).
 */
data class LaneMove(val changes: Int, val carIndex: Int?, val confidence: Float)

/** How sure the lane position must be before the advice uses it instead of the worst case. */
const val LANE_MOVE_MIN_CONFIDENCE = 0.7f

/**
 * Turns [pos] into advice for lanes [active] (one entry per lane, left to right, true where the
 * maneuver can be made from). Usable lanes on the right are counted from the right edge, on the
 * left from the left edge; in the middle both edges must be known and agree with the lane count.
 */
fun laneMove(active: List<Boolean>, pos: LanePosition): LaneMove? {
  val n = active.size
  if (n == 0 || active.none { it } || pos.left.isEmpty()) return null
  val idx = active.indices.filter { active[it] }
  val onRight = idx.last() == n - 1
  val onLeft = idx.first() == 0
  val cap = LanePositionTracker.MAX_COUNT
  fun chance(p: DoubleArray, k: Int) = if (k >= cap) p.drop(cap).sum() else p[k]
  return when {
    onRight && !onLeft -> {
      // Usable: the rightmost lanes up to the first unusable one from the right.
      var k = 0
      while (k < n && active[n - 1 - k]) k++
      val inGood = (0 until k).sumOf { chance(pos.right, it) }
      if (inGood >= LANE_MOVE_MIN_CONFIDENCE) return LaneMove(0, pos.lanesRight?.let { n - 1 - it }?.takeIf { it in 0 until n }, inGood.toFloat())
      val r = pos.lanesRight ?: return null
      if (pos.rightConfidence < LANE_MOVE_MIN_CONFIDENCE || r < k) return null
      LaneMove(r - (k - 1), (n - 1 - r).takeIf { it in 0 until n }, pos.rightConfidence)
    }
    onLeft && !onRight -> {
      var k = 0
      while (k < n && active[k]) k++
      val inGood = (0 until k).sumOf { chance(pos.left, it) }
      if (inGood >= LANE_MOVE_MIN_CONFIDENCE) return LaneMove(0, pos.lanesLeft?.takeIf { it < n }, inGood.toFloat())
      val l = pos.lanesLeft ?: return null
      if (pos.leftConfidence < LANE_MOVE_MIN_CONFIDENCE || l < k) return null
      LaneMove(-(l - (k - 1)), l.takeIf { it < n }, pos.leftConfidence)
    }
    else -> {
      // Middle lanes (or every lane): both edges, consistent with n lanes.
      val joint = DoubleArray(n) { i -> chance(pos.left, min(i, cap)) * chance(pos.right, min(n - 1 - i, cap)) }
      val total = joint.sum()
      if (total < 1e-6) return null
      for (i in joint.indices) joint[i] /= total
      // The two edges must actually agree on this road: not one sure of 1 lane left, the other of
      // 4 lanes right on a 3-lane road.
      if (total < 0.05) return null
      val inGood = idx.sumOf { joint[it] }
      var bi = 0
      for (i in joint.indices) if (joint[i] > joint[bi]) bi = i
      val conf = min(pos.leftConfidence, pos.rightConfidence)
      if (inGood >= LANE_MOVE_MIN_CONFIDENCE && conf >= 0.5f) return LaneMove(0, bi, inGood.toFloat())
      if (joint[bi] < LANE_MOVE_MIN_CONFIDENCE || conf < 0.5f) return null
      val target = idx.minByOrNull { abs(it - bi) } ?: return null
      LaneMove(target - bi, bi, joint[bi].toFloat())
    }
  }
}

/**
 * The carpet leads into the next lane when the driver should be moving over now: one lane at a
 * time (+1 right, -1 left, 0 stay). [startM] is where lane changes should start (see
 * laneChangeStartM in the lane strip); null distance = no maneuver with lanes ahead.
 */
fun carpetLaneStep(move: LaneMove?, distanceToManeuverM: Double?, startM: Double): Int {
  if (move == null || move.changes == 0 || distanceToManeuverM == null) return 0
  if (distanceToManeuverM > startM || distanceToManeuverM < 40.0) return 0
  return if (move.changes > 0) 1 else -1
}

/**
 * Moves the route line sideways by [shiftM] (+ right), but gradually: not at all before [fromM]
 * along the line, all of it after [toM], smoothly in between. That is the shape of a lane change
 * drawn on the road.
 */
fun shiftRamp(line: List<Enu>, shiftM: Double, fromM: Double, toM: Double): List<Enu> {
  if (abs(shiftM) < 0.01 || line.size < 2) return line
  val out = ArrayList<Enu>(line.size + 16)
  // Resample the ramp part finely so the S-curve is smooth even on a coarse OSM line.
  var walked = 0.0
  out += line[0]
  for (i in 1 until line.size) {
    val a = line[i - 1]
    val b = line[i]
    val len = kotlin.math.hypot(b.x - a.x, b.y - a.y)
    if (len < 1e-9) continue
    val steps = if (walked + len > fromM && walked < toM) max(1, (len / 2.0).toInt()) else 1
    val nx = (b.y - a.y) / len
    val ny = -(b.x - a.x) / len
    for (s in 1..steps) {
      val t = s.toDouble() / steps
      val along = walked + t * len
      val u = ((along - fromM) / (toM - fromM)).coerceIn(0.0, 1.0)
      val k = u * u * (3 - 2 * u)
      out += Enu(a.x + (b.x - a.x) * t + nx * shiftM * k, a.y + (b.y - a.y) * t + ny * shiftM * k)
    }
    walked += len
  }
  // The very first point stays at the car.
  return out
}

/**
 * How often the camera frames are analysed, and how much: less when the phone is warm, in battery
 * saver, or when nothing about the lanes is needed right now.
 *
 * @param thermalStatus PowerManager.THERMAL_STATUS_* (0 none .. 6 shutdown), or 0 if unknown.
 */
data class CameraBudget(val intervalMs: Long, val laneLines: Boolean, val laneScan: Boolean) {
  companion object {
    fun of(thermalStatus: Int, powerSave: Boolean, laneDetection: Boolean, lanesMatterNow: Boolean): CameraBudget {
      // 3 = SEVERE: the phone is about to throttle itself. Keep only the cheap mount tracking.
      if (thermalStatus >= 3) return CameraBudget(1000L, laneLines = false, laneScan = false)
      if (!laneDetection) return CameraBudget(if (powerSave || thermalStatus >= 2) 500L else 250L, false, false)
      val slow = powerSave || thermalStatus >= 2
      return CameraBudget(
          intervalMs = if (slow) 360L else 180L,
          laneLines = true,
          // The wide scan only while lanes matter (lane advice ahead) or when the lane isn't known.
          laneScan = lanesMatterNow || !slow,
      )
    }
  }
}

private fun sampleBilinear(img: LumaImage, x: Float, y: Float): Float {
  val x0 = x.toInt()
  val y0 = y.toInt()
  val ax = x - x0
  val ay = y - y0
  val a = img[x0, y0]
  val b = img[x0 + 1, y0]
  val c = img[x0, y0 + 1]
  val d = img[x0 + 1, y0 + 1]
  return (a * (1 - ax) + b * ax) * (1 - ay) + (c * (1 - ax) + d * ax) * ay
}
