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
 * Files live in the app's own folder (Android/data/app.drivr/files/trips), the last 20 are kept.
 * Nothing leaves the phone unless you share a file.
 */
object TripRecorder {
  private const val TAG = "TripRecorder"
  private const val KEEP = 20

  @Volatile var enabled: Boolean = false
    set(value) {
      field = value
      if (!value) stop()
    }

  private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "drivr-trip-recorder").apply { isDaemon = true } }
  @Volatile private var dir: File? = null
  private var writer: BufferedWriter? = null // only touched on [io]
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

  private fun start() {
    val d = dir ?: return
    recording = true
    lastNav = null
    val nowWall = System.currentTimeMillis()
    io.execute {
      runCatching {
            d.mkdirs()
            val name = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US).format(Date(nowWall)) + ".jsonl"
            writer = File(d, name).bufferedWriter()
            writeLine(JSONObject().put("k", "start").put("t", monoMs()).put("wall", nowWall))
            // Keep the newest few trips only.
            d.listFiles { f -> f.name.endsWith(".jsonl") }?.sortedByDescending { it.name }?.drop(KEEP)?.forEach { it.delete() }
          }
          .onFailure { Log.w(TAG, "Can't start recording", it) }
    }
  }

  private fun stop() {
    if (!recording) return
    recording = false
    io.execute {
      runCatching {
        writeLine(JSONObject().put("k", "end").put("t", monoMs()).put("wall", System.currentTimeMillis()))
        writer?.close()
      }
      writer = null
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

  private fun write(o: JSONObject) = io.execute { runCatching { writeLine(o) } }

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

  /** Recorded trips, newest first. */
  fun trips(context: Context): List<File> {
    init(context)
    return dir?.listFiles { f -> f.name.endsWith(".jsonl") && f.length() > 0 }?.sortedByDescending { it.name } ?: emptyList()
  }

  /** Opens the share sheet with the newest recorded trip. False when there is none. */
  fun shareLatest(context: Context): Boolean {
    val file = trips(context).firstOrNull() ?: return false
    val uri = FileProvider.getUriForFile(context, context.packageName + ".files", file)
    val send =
        Intent(Intent.ACTION_SEND)
            .setType("application/json")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .putExtra(Intent.EXTRA_SUBJECT, "Drivr trip ${file.nameWithoutExtension}")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    return true
  }
}
