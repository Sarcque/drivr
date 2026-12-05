package app.drivr.location

import android.annotation.SuppressLint
import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.location.LocationRequest
import android.os.Build
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.stadiamaps.ferrostar.core.location.NavigationLocationProviding
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * The phone's position for driving: Android's own location services (no Google Play Services),
 * asked for the best accuracy once a second, then cleaned up by [FixFilter] and bridged through
 * tunnels by [TunnelBridge], both helped by the gyroscope and accelerometer ([InertialNav]).
 *
 * Replaces Ferrostar's AndroidLocationProvider, which asked the fused provider with the default
 * "balanced power" quality (Wi-Fi/cell-tower accuracy on many phones, tens of metres off while
 * driving), passed every fix through unfiltered, and dropped the speed on phones that don't report
 * a speed accuracy.
 *
 * One shared subscription: the navigation core and the rest of the app see the same fixes.
 */
class DrivrLocationProvider(context: Context) : NavigationLocationProviding {
  private val lm = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
  private val mainExecutor = androidx.core.content.ContextCompat.getMainExecutor(context)
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
  private val pipeline = LocationPipeline()
  private val inertial = pipeline.inertial
  private val sensors = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
  @Volatile private var lastOut: Location? = null

  /** The route being driven, so GPS gaps (tunnels) are bridged along it. Null when not navigating. */
  fun followRoute(points: List<Pair<Double, Double>>?, key: Any?) {
    scope.launch { pipeline.setRoute(points, key) }
  }

  @SuppressLint("MissingPermission")
  override suspend fun lastLocation(): Location? =
      lastOut ?: runCatching { freshLastKnown() }.getOrNull()

  private val shared: Flow<Location> =
      callbackFlow {
            // Long gap since the last session (app was in the background): start fresh.
            val prev = pipeline.last
            if (prev != null && SystemClock.elapsedRealtime() - prev.timeMs > 60_000) pipeline.reset()

            fun handle(raw: Fix, wallTimeMs: Long) {
              // Predicted (tunnel) fixes skip the filter: it only ever learns from measurements,
              // so a real fix after the tunnel is never mistaken for an out-of-order one.
              val out = if (raw.predicted) raw else pipeline.onMeasured(raw) ?: return
              TripRecorder.onOut(out)
              val loc = out.toLocation(wallTimeMs)
              lastOut = loc
              trySend(loc)
            }

            val listener = LocationListener { l ->
              TripRecorder.onRaw(l)
              l.toFix()?.let { handle(it, l.time) }
            }
            val providers = mutableListOf<String>()
            runCatching {
                  freshLastKnown()?.let { l -> l.toFix()?.let { handle(it, l.time) } }
                  val all = lm.allProviders.toSet()
                  val main =
                      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && LocationManager.FUSED_PROVIDER in all &&
                          lm.isProviderEnabled(LocationManager.FUSED_PROVIDER))
                          LocationManager.FUSED_PROVIDER
                      else LocationManager.GPS_PROVIDER
                  request(main, 1000L, listener)
                  providers += main
                  // Plain GPS can take a while for its first fix (cold start, indoors): Wi-Fi/cell
                  // gives a rough one meanwhile; the filter ignores those once GPS is good.
                  if (main == LocationManager.GPS_PROVIDER && LocationManager.NETWORK_PROVIDER in all) {
                    request(LocationManager.NETWORK_PROVIDER, 4000L, listener)
                    providers += LocationManager.NETWORK_PROVIDER
                  }
                  Log.d(TAG, "Location from $providers")
                }
                .onFailure { Log.w(TAG, "No location updates", it) }

            val motion = registerMotionSensors()

            // Tunnel: no fixes for a few seconds while driving → carry on along the route (at the
            // speed the sensors say), or without a route, dead-reckon with gyro and accelerometer.
            val ticker = launch {
              while (isActive) {
                delay(1000)
                pipeline.tick(SystemClock.elapsedRealtime())?.let { handle(it, System.currentTimeMillis()) }
              }
            }

            awaitClose {
              ticker.cancel()
              runCatching { lm.removeUpdates(listener) }
              motion?.let { runCatching { sensors?.unregisterListener(it) } }
              liveTurnRateDegPerS = null
            }
          }
          .shareIn(scope, SharingStarted.WhileSubscribed(3000), replay = 1)

  /**
   * Gyroscope, gravity and accelerometer into [inertial], about 50 times a second, while fixes
   * are being listened to. Null when the phone has no gyroscope (then the GPS-only behaviour stays).
   */
  private fun registerMotionSensors(): SensorEventListener? {
    val sm = sensors ?: return null
    val gyro = sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE) ?: return null
    val acc = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    val grav = sm.getDefaultSensor(Sensor.TYPE_GRAVITY)
    val g = floatArrayOf(0f, 0f, 9.81f)
    val a = floatArrayOf(0f, 0f, 9.81f)
    val lin = FloatArray(3)
    var haveAcc = false
    var clockOffsetMs = Long.MIN_VALUE
    // Trip recorder: 10 samples a second, averaged.
    var recT = 0L; var recN = 0; var recYaw = 0.0; var recA1 = 0.0; var recA2 = 0.0; var recVib = 0.0
    inertial.sampleListener = { t, yaw, a1, a2, vib ->
      liveTurnRateDegPerS = inertial.turnRateDegPerS
      if (TripRecorder.isRecording) {
        recN++; recYaw += yaw; recA1 += a1; recA2 += a2; recVib += if (vib.isFinite()) vib else 0.0
        if (t - recT >= 100) {
          TripRecorder.onImu(t, recYaw / recN, recA1 / recN, recA2 / recN, if (vib.isFinite()) recVib / recN else null)
          recT = t; recN = 0; recYaw = 0.0; recA1 = 0.0; recA2 = 0.0; recVib = 0.0
        }
      }
    }
    val l =
        object : SensorEventListener {
          override fun onSensorChanged(e: SensorEvent) {
            when (e.sensor.type) {
              Sensor.TYPE_GRAVITY -> e.values.copyInto(g, 0, 0, 3)
              Sensor.TYPE_ACCELEROMETER -> {
                e.values.copyInto(a, 0, 0, 3)
                haveAcc = true
                // No gravity sensor: a slow average of the accelerometer is gravity.
                if (grav == null) for (i in 0..2) g[i] += 0.02f * (a[i] - g[i])
              }
              Sensor.TYPE_GYROSCOPE -> {
                // Sensor time is elapsedRealtime on nearly every phone; correct it on the few where not.
                val ms = e.timestamp / 1_000_000
                if (clockOffsetMs == Long.MIN_VALUE) {
                  val d = SystemClock.elapsedRealtime() - ms
                  clockOffsetMs = if (kotlin.math.abs(d) > 1_000) d else 0L
                }
                for (i in 0..2) lin[i] = a[i] - g[i]
                inertial.onSensors(ms + clockOffsetMs, g, e.values, if (haveAcc) lin else null)
              }
            }
          }

          override fun onAccuracyChanged(s: Sensor?, accuracy: Int) {}
        }
    val rate = SensorManager.SENSOR_DELAY_GAME
    sm.registerListener(l, gyro, rate)
    acc?.let { sm.registerListener(l, it, rate) }
    grav?.let { sm.registerListener(l, it, rate) }
    return l
  }

  /** Every caller gets the same shared, cleaned-up fixes (about once a second). */
  override fun locationUpdates(intervalMillis: Long): Flow<Location> = shared

  @SuppressLint("MissingPermission")
  private fun request(provider: String, intervalMs: Long, listener: LocationListener) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
      val req =
          LocationRequest.Builder(intervalMs)
              .setQuality(LocationRequest.QUALITY_HIGH_ACCURACY)
              .setMinUpdateIntervalMillis(intervalMs / 2)
              .setMinUpdateDistanceMeters(0f)
              .build()
      lm.requestLocationUpdates(provider, req, mainExecutor, listener)
    } else {
      lm.requestLocationUpdates(provider, intervalMs, 0f, listener, Looper.getMainLooper())
    }
  }

  /** The system's last known position, only when it's recent enough to be where the car is. */
  @SuppressLint("MissingPermission")
  private fun freshLastKnown(): Location? =
      listOf(LocationManager.GPS_PROVIDER, LocationManager.FUSED_PROVIDER, LocationManager.NETWORK_PROVIDER)
          .filter { it in lm.allProviders }
          .mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }
          .filter { SystemClock.elapsedRealtime() - it.elapsedRealtimeNanos / 1_000_000 < 60_000 }
          .minByOrNull { if (it.hasAccuracy()) it.accuracy else Float.MAX_VALUE }

  companion object {
    private const val TAG = "DrivrLocation"

    /** The car's turn rate right now from the gyroscope, °/s clockwise; null without one. For drawing. */
    @Volatile
    var liveTurnRateDegPerS: Double? = null
      private set
  }
}

internal fun Location.toFix(): Fix? {
  if (!latitude.isFinite() || !longitude.isFinite()) return null
  return Fix(
      lat = latitude,
      lon = longitude,
      accuracyM = if (hasAccuracy()) accuracy.toDouble() else 50.0,
      speedMps = if (hasSpeed()) speed.toDouble() else null,
      bearingDeg = if (hasBearing() && hasSpeed() && speed > 0.5f) bearing.toDouble() else null,
      // The monotonic clock: GPS / network time can jump, this can't.
      timeMs = elapsedRealtimeNanos / 1_000_000,
      predicted = provider == PREDICTED_PROVIDER,
  )
}

internal const val PREDICTED_PROVIDER = "drivr-predicted"

/** Back to an Android Location, with speed and course always marked as known when we have them. */
internal fun Fix.toLocation(wallTimeMs: Long): Location =
    Location(if (predicted) PREDICTED_PROVIDER else "drivr").apply {
      latitude = lat
      longitude = lon
      accuracy = accuracyM.toFloat()
      time = wallTimeMs
      elapsedRealtimeNanos = timeMs * 1_000_000
      speedMps?.let {
        speed = it.toFloat()
        // Ferrostar only reads the speed when an accuracy comes with it.
        speedAccuracyMetersPerSecond = 1.0f
      }
      bearingDeg?.let {
        bearing = normDeg(it).toFloat()
        bearingAccuracyDegrees = 10f
      }
    }
