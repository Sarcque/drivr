package app.drivr.location

import android.content.Context
import android.content.Intent
import android.location.Location
import android.util.Log
import androidx.core.content.FileProvider
import java.io.BufferedWriter
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import org.json.JSONObject

/**
 * Trip recorder (Settings › Developer › Record trips, off by default): while a route is being
 * driven, every raw GPS fix the phone gives, what the location filter made of it, and what the
 * app showed (instruction, distance to the turn, speed, off-route, map zoom) are written to one
 * file per trip, so a drive that went wrong in the car can be shared and replayed exactly.
 *
 * One JSON object per line ("JSON Lines"), `t` = milliseconds on the phone's monotonic clock:
 * - `{"k":"raw", t, lat, lon, acc, spd?, brg?, prov}` a fix as Android delivered it
 * - `{"k":"out", t, lat, lon, acc, spd?, brg?, pred}` the fix after filtering / tunnel bridging
 * - `{"k":"imu", t, yaw, a1, a2, vib?}` motion sensors, 10 per second: turn rate (°/s, clockwise),
 *   level acceleration in the phone's own level axes (m/s²) and vibration (see InertialNav)
 * - `{"k":"nav", t, step, toTurn, dev, kmh, zoom}` what the screen showed (when it changes)
 * - `{"k":"start"|"end", t, wall}` trip boundaries
 *
 * - `{"k":"start", t, wall, to?}` also names the destination, when there is one
 *
 * Every trip gets its own file, named after the moment it started (2026-12-05_15-12-03.jsonl), and
 * a file is never written to again once its trip ended: a new destination, even while driving,
 * starts a new file. Files live in the app's own folder (Android/data/app.drivr/files/trips);
 * the newest [KEEP] trips are kept (and at most [MAX_BYTES] together), trips without a single GPS
 * fix are thrown away. Settings › Developer lists them, each with its own share button.
 * Nothing leaves the phone unless you share a file.
 */
object TripRecorder {
  private const val TAG = "TripRecorder"
  const val KEEP = 30
  const val MAX_BYTES = 300L * 1024 * 1024

  @Volatile var enabled: Boolean = false
    set(value) {
      field = value
      if (!value) stop()
    }

  private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "drivr-trip-recorder").apply { isDaemon = true } }
  @Volatile private var dir: File? = null
  private var writer: BufferedWriter? = null // only touched on [io]
  private var file: File? = null // only touched on [io]
  private var fixes = 0 // only touched on [io]
  @Volatile private var current: File? = null
  /** Where the trip being planned or driven goes: name and a rounded coordinate key. */
  @Volatile private var destName: String? = null
  @Volatile private var destKey: String? = null
  @Volatile private var recordingDestKey: String? = null
  private var lastFlushMs = 0L
  @Volatile private var recording = false
  private var lastNav: String? = null

  fun init(context: Context) {
    if (dir == null) dir = File(context.getExternalFilesDir(null) ?: context.filesDir, "trips")
  }

  /** Start or stop with the trip. Called with the navigating state every time it may change. */
  fun setNavigating(navigating: Boolean) {
    if (navigating && enabled && !recording) start() else if (!navigating && recording) stop()
  }

  /**
   * A route was started to [name] at [lat], [lon]. When a trip is already being recorded to
   * somewhere else (a new destination picked while driving), that file is closed and a new one
   * begins; a re-route, an added stop or a faster way to the same place keeps the same file.
   */
  fun onRouteStarted(name: String?, lat: Double, lon: Double) {
    val key = "%.4f,%.4f".format(Locale.US, lat, lon)
    destName = name
    destKey = key
    if (recording && recordingDestKey != null && recordingDestKey != key) {
      stop()
      start()
    }
  }

  private fun start() {
    val d = dir ?: return
    recording = true
    lastNav = null
    recordingDestKey = destKey
    val to = destName
    val nowWall = System.currentTimeMillis()
    io.execute {
      runCatching {
            d.mkdirs()
            val f = TripFiles.newFile(d, nowWall)
            file = f
            current = f
            app.drivr.ar.FrameRecorder.tripFile = f
            fixes = 0
            writer = f.bufferedWriter()
            val o = JSONObject().put("k", "start").put("t", monoMs()).put("wall", nowWall)
            to?.let { o.put("to", it) }
            writeLine(o)
            writer?.flush()
            TripFiles.prune(d, keep = KEEP, maxBytes = MAX_BYTES, except = f)
          }
          .onFailure { Log.w(TAG, "Can't start recording", it) }
    }
  }

  private fun stop() {
    if (!recording) return
    recording = false
    recordingDestKey = null
    app.drivr.ar.FrameRecorder.tripFile = null
    io.execute {
      runCatching {
        writeLine(JSONObject().put("k", "end").put("t", monoMs()).put("wall", System.currentTimeMillis()))
        writer?.close()
      }
      // Started and ended without a single GPS fix (a route tried out at home with no signal):
      // nothing to replay, so it doesn't take a place among the kept trips.
      if (fixes == 0) file?.let {
        it.delete()
        app.drivr.ar.FrameRecorder.framesFileFor(it).delete()
      }
      writer = null
      file = null
      current = null
    }
  }

  /** A fix exactly as Android gave it. */
  fun onRaw(l: Location) {
    if (!recording) return
    val o =
        JSONObject()
            .put("k", "raw")
            .put("t", l.elapsedRealtimeNanos / 1_000_000)
            .put("lat", l.latitude)
            .put("lon", l.longitude)
            .put("acc", if (l.hasAccuracy()) l.accuracy.toDouble() else JSONObject.NULL)
            .put("prov", l.provider ?: "")
    if (l.hasSpeed()) o.put("spd", l.speed.toDouble())
    if (l.hasBearing()) o.put("brg", l.bearing.toDouble())
    write(o)
  }

  /** True while a trip is being written. */
  val isRecording: Boolean
    get() = recording

  /** A motion-sensor sample (averaged over 0.1 s), see [InertialNav.onMotion]. */
  fun onImu(tMs: Long, yawRateDegPerS: Double, a1: Double, a2: Double, vibration: Double?) {
    if (!recording) return
    val o =
        JSONObject()
            .put("k", "imu")
            .put("t", tMs)
            .put("yaw", Math.round(yawRateDegPerS * 1000) / 1000.0)
            .put("a1", Math.round(a1 * 1000) / 1000.0)
            .put("a2", Math.round(a2 * 1000) / 1000.0)
    vibration?.let { o.put("vib", Math.round(it * 10000) / 10000.0) }
    write(o)
  }

  /** A fix after the filter / tunnel bridge, as the rest of the app sees it. */
  fun onOut(f: Fix) {
    if (!recording) return
    val o =
        JSONObject()
            .put("k", "out")
            .put("t", f.timeMs)
            .put("lat", f.lat)
            .put("lon", f.lon)
            .put("acc", f.accuracyM)
            .put("pred", f.predicted)
    f.speedMps?.let { o.put("spd", it) }
    f.bearingDeg?.let { o.put("brg", it) }
    write(o)
  }

  /** What the driving screen shows; written only when something in it changed. */
  fun onNav(step: String?, toTurnM: Double?, deviated: Boolean, kmh: Int?, zoom: Double) {
    if (!recording) return
    val key = "$step|${toTurnM?.let { Math.round(it / 5.0) }}|$deviated|$kmh|${"%.1f".format(Locale.US, zoom)}"
    if (key == lastNav) return
    lastNav = key
    write(
        JSONObject()
            .put("k", "nav")
            .put("t", monoMs())
            .put("step", step ?: JSONObject.NULL)
            .put("toTurn", toTurnM?.let { Math.round(it).toInt() } ?: JSONObject.NULL)
            .put("dev", deviated)
            .put("kmh", kmh ?: JSONObject.NULL)
            .put("zoom", Math.round(zoom * 100) / 100.0))
  }

  private fun write(o: JSONObject) =
      io.execute {
        runCatching {
          if (o.optString("k") == "raw") fixes++
          writeLine(o)
        }
      }

  private fun writeLine(o: JSONObject) {
    val w = writer ?: return
    w.write(o.toString())
    w.newLine()
    val now = monoMs()
    // Flushed every few seconds, so a crash or a killed app loses little.
    if (now - lastFlushMs > 3000) {
      w.flush()
      lastFlushMs = now
    }
  }

  private fun monoMs() = android.os.SystemClock.elapsedRealtime()

  /** Recorded trips, newest first (reads a line or two of each file: call off the main thread). */
  fun trips(context: Context): List<TripFiles.Trip> {
    init(context)
    val d = dir ?: return emptyList()
    // Let the trip being recorded show what it has so far.
    if (recording) runCatching { io.submit { writer?.flush() }.get(2, java.util.concurrent.TimeUnit.SECONDS) }
    return TripFiles.list(d, recordingNow = current?.takeIf { recording })
  }

  /** Opens the share sheet with one recorded trip. */
  fun share(context: Context, trip: File) =
      shareFiles(context, listOf(trip) + framesOf(trip), "Drivr trip ${trip.nameWithoutExtension}")

  /** The AR camera frames recorded with [trip], if any (Settings › Developer). */
  private fun framesOf(trip: File): List<File> =
      listOfNotNull(app.drivr.ar.FrameRecorder.framesFileFor(trip).takeIf { it.isFile && it.length() > 0 })

  /** Opens the share sheet with every recorded trip at once. False when there is none. */
  fun shareAll(context: Context, trips: List<File>): Boolean {
    if (trips.isEmpty()) return false
    shareFiles(context, trips + trips.flatMap { framesOf(it) }, "Drivr trips (${trips.size})")
    return true
  }

  /** Removes one recorded trip (not the one being recorded). */
  fun delete(trip: File): Boolean =
      trip != current && trip.delete().also { app.drivr.ar.FrameRecorder.framesFileFor(trip).delete() }

  private fun shareFiles(context: Context, files: List<File>, subject: String) {
    val uris = ArrayList(files.map { FileProvider.getUriForFile(context, context.packageName + ".files", it) })
    val send =
        if (uris.size == 1) Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0])
        else Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
    send.setType(if (files.all { it.name.endsWith(".jsonl") }) "application/json" else "*/*").putExtra(Intent.EXTRA_SUBJECT, subject).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
  }
}

/** The recorded-trip files themselves: naming, listing and cleaning up. No Android in here. */
object TripFiles {
  /** One recorded trip, as the list in Settings shows it. */
  /** Trips that keep their AR camera frames (the rest keep only GPS). */
  const val KEEP_FRAMES = 3

  data class Trip(
      val file: File,
      /** When it started (wall clock, ms). */
      val startMs: Long,
      /** When it ended; null while recording or when the app was stopped mid-trip. */
      val endMs: Long?,
      /** Where it went, when known. */
      val destination: String?,
      val bytes: Long,
      val recording: Boolean,
  ) {
    /** How long it lasted: to its end, or to the last write when it never got one. */
    val durationMs: Long
      get() = ((endMs ?: file.lastModified()) - startMs).coerceAtLeast(0)
  }

  private val nameFormat get() = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US)

  /** A file for a trip starting at [wallMs] that doesn't exist yet: never one that's there already. */
  fun newFile(dir: File, wallMs: Long): File {
    val base = nameFormat.format(Date(wallMs))
    var f = File(dir, "$base.jsonl")
    var n = 2
    while (f.exists()) f = File(dir, "$base-${n++}.jsonl")
    return f
  }

  /** Trip files, newest first: the name starts with when it started, so names sort by time. */
  fun files(dir: File): List<File> =
      dir.listFiles { f -> f.isFile && f.name.endsWith(".jsonl") }?.sortedByDescending { sortKey(it.name) } ?: emptyList()

  /** "2026-12-05_15-12-03-2" (a second trip in the same second) sorts after "2026-12-05_15-12-03". */
  internal fun sortKey(name: String): String {
    val n = name.removeSuffix(".jsonl")
    val m = Regex("""^(\d{4}-\d{2}-\d{2}_\d{2}-\d{2}-\d{2})(?:-(\d+))?$""").find(n) ?: return n
    return m.groupValues[1] + "#" + m.groupValues[2].ifEmpty { "1" }.padStart(4, '0')
  }

  /**
   * Keeps the newest [keep] trips and, of those, only as many as fit in [maxBytes] together
   * (the newest always stays). [except] (the trip being recorded) is never removed.
   */
  fun prune(dir: File, keep: Int, maxBytes: Long, except: File? = null) {
    var total = 0L
    files(dir).forEachIndexed { i, f ->
      if (f == except) {
        total += f.length()
        return@forEachIndexed
      }
      total += f.length()
      val frames = File(f.parentFile, f.name.removeSuffix(".jsonl") + ".lanecam.gz")
      if (i >= keep || (i > 0 && total > maxBytes)) {
        f.delete()
        frames.delete()
      } else if (i >= KEEP_FRAMES) {
        // Camera frames are big: only for the newest few trips.
        frames.delete()
      } else {
        total += frames.length()
      }
    }
  }

  /** The trips in [dir] for the list, newest first. */
  fun list(dir: File, recordingNow: File? = null): List<Trip> =
      files(dir).filter { it.length() > 0 }.mapNotNull { f -> runCatching { read(f, f == recordingNow) }.getOrNull() }

  /** Start, end and destination of one trip, from its first and last line only. */
  fun read(f: File, recording: Boolean = false): Trip {
    val first = f.bufferedReader().use { it.readLine() }?.let { runCatching { JSONObject(it) }.getOrNull() }
    val last = lastLine(f)?.let { runCatching { JSONObject(it) }.getOrNull() }
    val start = first?.takeIf { it.optString("k") == "start" }
    val startMs = start?.optLong("wall", 0L)?.takeIf { it > 0 } ?: f.lastModified()
    val endMs = last?.takeIf { it.optString("k") == "end" }?.optLong("wall", 0L)?.takeIf { it > 0 }
    val to = start?.optString("to", "")?.takeIf { it.isNotBlank() }
    return Trip(f, startMs, endMs, to, f.length(), recording)
  }

  private fun lastLine(f: File): String? =
      java.io.RandomAccessFile(f, "r").use { raf ->
        val len = raf.length()
        if (len == 0L) return null
        val n = minOf(len, 4096L).toInt()
        val buf = ByteArray(n)
        raf.seek(len - n)
        raf.readFully(buf)
        String(buf, Charsets.UTF_8).trimEnd().substringAfterLast('\n')
      }
}
