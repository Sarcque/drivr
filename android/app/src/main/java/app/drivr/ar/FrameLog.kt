package app.drivr.ar

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.Executors
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlin.math.atan
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.tan

/**
 * One analysed AR camera frame as recorded in the car, with everything the lane pipeline used:
 * the picture (the road part of it), the pose, the route ahead, and what the app concluded. Read
 * back by the replay test, so lane detection can be tuned on real drives at a desk.
 */
class RecordedFrame(
    /** Phone's monotonic clock, ms. */
    val tMs: Long,
    /** Upright grey picture; rows outside the recorded band are mid-grey. */
    val img: LumaImage,
    val pose: CameraPose,
    val fovDeg: Double,
    val routeHeadingDeg: Double,
    /** The route ahead from the car (first point = car), m. */
    val route: List<Enu>,
    val speedMps: Double,
    val laneWidthM: Double,
    /** Lanes at the next maneuver (true = usable), and how far it is; empty / NaN if none. */
    val activeLanes: List<Boolean>,
    val distanceToManeuverM: Double,
    /** What the app concluded on the phone: lanes left / right (-1 unknown). */
    val appLanesLeft: Int,
    val appLanesRight: Int,
)

/**
 * The file format: gzip of a header ("DRVLANE1", version) and one record per frame. Only the band
 * of the picture where the road 5-40 m ahead is (plus a margin) is stored: with a phone on the
 * windscreen that is about a fifth of the picture, the rest being sky and dashboard.
 */
object FrameLog {
  private const val MAGIC = "DRVLANE1"
  private const val VERSION = 1

  fun writeHeader(out: DataOutputStream) {
    out.write(MAGIC.toByteArray(Charsets.US_ASCII))
    out.writeInt(VERSION)
  }

  /** Rows [first, last) of an upright picture [h] high that show the road 5-40 m ahead. */
  fun roadBand(pose: CameraPose, w: Int, h: Int, fovDeg: Double): Pair<Int, Int> {
    val f = (max(w, h) / 2.0) / tan(Math.toRadians(fovDeg) / 2.0)
    fun rowAt(d: Double): Double {
      val belowAxis = Math.toDegrees(atan(pose.heightM / d)) - pose.pitchDownDeg
      return h / 2.0 + f * tan(Math.toRadians(belowAxis))
    }
    // Margin for the pitch being off by up to 3°.
    val margin = f * tan(Math.toRadians(3.0))
    val y0 = (rowAt(40.0) - margin).roundToInt().coerceIn(0, h - 1)
    val y1 = (rowAt(5.0) + margin).roundToInt().coerceIn(y0 + 1, h)
    return y0 to y1
  }

  fun write(
      out: DataOutputStream,
      tMs: Long,
      img: LumaImage,
      pose: CameraPose,
      fovDeg: Double,
      routeHeadingDeg: Double,
      route: List<Enu>?,
      speedMps: Double,
      laneWidthM: Double,
      activeLanes: List<Boolean>,
      distanceToManeuverM: Double?,
      position: LanePosition,
  ) {
    val (y0, y1) = roadBand(pose, img.width, img.height, fovDeg)
    out.writeByte(1)
    out.writeLong(tMs)
    for (v in doubleArrayOf(pose.headingDeg, pose.pitchDownDeg, pose.rollDeg, pose.heightM, fovDeg, routeHeadingDeg, speedMps, laneWidthM)) {
      out.writeFloat(v.toFloat())
    }
    out.writeShort(img.width)
    out.writeShort(img.height)
    out.writeShort(y0)
    out.writeShort(y1 - y0)
    // The route's first 80 m, enough for the 32 m grid.
    val pts = ArrayList<Enu>()
    if (route != null && route.isNotEmpty()) {
      val o = route[0]
      var walked = 0.0
      pts += Enu(0.0, 0.0)
      for (i in 1 until route.size) {
        walked += kotlin.math.hypot(route[i].x - route[i - 1].x, route[i].y - route[i - 1].y)
        pts += Enu(route[i].x - o.x, route[i].y - o.y)
        if (walked > 80.0 || pts.size >= 60) break
      }
    }
    out.writeShort(pts.size)
    for (p in pts) {
      out.writeFloat(p.x.toFloat())
      out.writeFloat(p.y.toFloat())
    }
    out.writeByte(activeLanes.size)
    for (a in activeLanes) out.writeBoolean(a)
    out.writeFloat((distanceToManeuverM ?: Double.NaN).toFloat())
    out.writeByte(position.lanesLeft ?: -1)
    out.writeByte(position.lanesRight ?: -1)
    val row = ByteArray(img.width)
    for (y in y0 until y1) {
      for (x in 0 until img.width) row[x] = img[x, y].roundToInt().coerceIn(0, 255).toByte()
      out.write(row)
    }
  }

  /** All frames of a recording (gzip or not). */
  fun read(input: InputStream): List<RecordedFrame> {
    val buffered = BufferedInputStream(input)
    buffered.mark(4)
    val b0 = buffered.read()
    val b1 = buffered.read()
    buffered.reset()
    val raw = if (b0 == 0x1f && b1 == 0x8b) GZIPInputStream(buffered) else buffered
    val din = DataInputStream(BufferedInputStream(raw))
    val magic = ByteArray(MAGIC.length)
    din.readFully(magic)
    require(String(magic, Charsets.US_ASCII) == MAGIC) { "Not a Drivr lane recording" }
    val version = din.readInt()
    require(version == VERSION) { "Recording version $version, this reads $VERSION" }
    val frames = ArrayList<RecordedFrame>()
    while (true) {
      val tag = try { din.readByte().toInt() } catch (e: EOFException) { break }
      if (tag != 1) break
      try {
        frames += readFrame(din)
      } catch (e: EOFException) {
        // The app was stopped mid-write: keep what's complete.
        break
      }
    }
    return frames
  }

  private fun readFrame(din: DataInputStream): RecordedFrame {
    val t = din.readLong()
    val v = DoubleArray(8) { din.readFloat().toDouble() }
    val w = din.readShort().toInt()
    val h = din.readShort().toInt()
    val y0 = din.readShort().toInt()
    val bh = din.readShort().toInt()
    val n = din.readShort().toInt()
    val route = List(n) { Enu(din.readFloat().toDouble(), din.readFloat().toDouble()) }
    val nl = din.readByte().toInt()
    val lanes = List(nl) { din.readBoolean() }
    val dist = din.readFloat().toDouble()
    val al = din.readByte().toInt()
    val ar = din.readByte().toInt()
    val px = FloatArray(w * h) { 128f }
    val row = ByteArray(w)
    for (y in y0 until y0 + bh) {
      din.readFully(row)
      for (x in 0 until w) px[y * w + x] = (row[x].toInt() and 0xFF).toFloat()
    }
    return RecordedFrame(
        t, LumaImage(w, h, px), CameraPose(v[0], v[1], v[2], v[3]), v[4], v[5], route, v[6], v[7], lanes, dist, al, ar)
  }
}

/**
 * Settings › Developer › Record trips + Also record AR camera frames: while AR is open, two frames
 * a second go into a file next to the trip's ("<trip>.lanecam.gz"), shared together with it.
 * Writing happens on its own thread; a frame that arrives while the last is still being written
 * is skipped. Stops at [MAX_BYTES] per trip.
 */
object FrameRecorder {
  const val MAX_BYTES = 150L * 1024 * 1024
  const val INTERVAL_MS = 500L

  @Volatile var enabled = false
    set(value) {
      field = value
      if (!value) close()
    }

  /** The trip file frames belong to (null: no trip is being recorded). Set by the trip recorder. */
  @Volatile var tripFile: File? = null
    set(value) {
      if (field != value) close()
      field = value
    }

  private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "drivr-frame-recorder").apply { isDaemon = true } }
  @Volatile private var busy = false
  @Volatile private var lastMs = 0L
  private var out: DataOutputStream? = null // only on [io]
  private var counting: CountingStream? = null // only on [io]
  private var openFor: File? = null // only on [io]

  /** The frames file that goes with [trip]. */
  fun framesFileFor(trip: File): File = File(trip.parentFile, trip.name.removeSuffix(".jsonl") + ".lanecam.gz")

  /** Whether a frame offered now would be kept: check before copying a picture for it. */
  fun wants(nowMs: Long): Boolean = enabled && tripFile != null && !busy && nowMs - lastMs >= INTERVAL_MS

  fun offer(
      nowMs: Long,
      img: LumaImage,
      pose: CameraPose,
      fovDeg: Double,
      routeHeadingDeg: Double,
      route: List<Enu>?,
      speedMps: Double,
      laneWidthM: Double,
      activeLanes: List<Boolean>,
      distanceToManeuverM: Double?,
      position: LanePosition,
  ) {
    val trip = tripFile ?: return
    if (!wants(nowMs)) return
    lastMs = nowMs
    busy = true
    // The picture buffer is reused by the camera thread: copy it.
    val copy = LumaImage(img.width, img.height, img.pixels.copyOf())
    io.execute {
      try {
        if (openFor != trip) openFile(trip)
        val o = out ?: return@execute
        if ((counting?.count ?: 0L) > MAX_BYTES) return@execute
        FrameLog.write(o, nowMs, copy, pose, fovDeg, routeHeadingDeg, route, speedMps, laneWidthM, activeLanes, distanceToManeuverM, position)
      } catch (e: Exception) {
        closeNow()
      } finally {
        busy = false
      }
    }
  }

  private fun openFile(trip: File) {
    closeNow()
    val f = framesFileFor(trip)
    val c = CountingStream(f.outputStream())
    counting = c
    // Appending to an existing file (the app was restarted mid-trip) would need a second gzip
    // member and header; simpler: a fresh file each time.
    out = DataOutputStream(BufferedOutputStream(GZIPOutputStream(c, 64 * 1024), 64 * 1024)).also { FrameLog.writeHeader(it) }
    openFor = trip
  }

  private fun close() {
    io.execute { closeNow() }
  }

  private fun closeNow() {
    runCatching { out?.close() }
    out = null
    counting = null
    openFor = null
  }

  private class CountingStream(private val inner: OutputStream) : OutputStream() {
    var count = 0L
      private set

    override fun write(b: Int) {
      inner.write(b)
      count++
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
      inner.write(b, off, len)
      count += len
    }

    override fun flush() = inner.flush()

    override fun close() = inner.close()
  }
}

/** For the replay: lanes, maneuver distance and what the phone said, per frame. */
internal fun RecordedFrame.summary(): String =
    "t=%d lanes=%s dist=%.0f app L=%d R=%d".format(tMs, activeLanes.joinToString("") { if (it) "1" else "0" }, distanceToManeuverM, appLanesLeft, appLanesRight)
