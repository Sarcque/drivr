package app.drivr.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.flow.collectLatest
import app.drivr.location.distanceM
import com.stadiamaps.ferrostar.core.NavigationUiState
import com.stadiamaps.ferrostar.core.isNavigating
import com.stadiamaps.ferrostar.maplibreui.runtime.NavigationCameraMode
import com.stadiamaps.ferrostar.maplibreui.runtime.NavigationMapState
import kotlin.math.abs
import kotlin.math.exp

/**
 * How far the driving camera is zoomed, like a car navigator: close in town, further out the faster
 * you go (at 130 km/h a fixed street-level zoom shows ~150 m of road, which passes in four seconds
 * and makes the map race under the car), and in again as a turn or exit comes up, so you see the
 * junction itself. Changes are eased over a couple of seconds, so the map never jumps.
 *
 * Pure logic, no Android: [DrivingZoomTest] drives it through a trip.
 */
class DrivingZoom {
  /** Zoom the camera is shown at now. */
  var zoom: Double = CITY_ZOOM
    private set

  private var speedMps = 0.0
  private var lastPos: Triple<Double, Double, Long>? = null
  private var lastReportedSpeedMs = Long.MIN_VALUE

  /**
   * A fix (about once a second). [speedMps] is the phone's speed when it gives one; without it the
   * speed comes from the distance between fixes, so the zoom still follows on phones that leave
   * the speed out.
   */
  fun onFix(lat: Double, lon: Double, speedMps: Double?, timeMs: Long) {
    val measured =
        if (speedMps != null && speedMps.isFinite()) {
          lastReportedSpeedMs = timeMs
          speedMps
        } else {
          lastPos?.let { (pLat, pLon, pT) ->
            val dt = (timeMs - pT) / 1000.0
            if (dt in 0.3..5.0) distanceM(pLat, pLon, lat, lon) / dt else null
          }
        }
    lastPos = Triple(lat, lon, timeMs)
    // Phone speed is trusted; computed speed is noisier, so it's averaged a bit more.
    if (measured != null) {
      val k = if (timeMs == lastReportedSpeedMs) 0.6 else 0.35
      this.speedMps += (measured.coerceIn(0.0, 70.0) - this.speedMps) * k
    }
  }

  /** The zoom to aim for at [speedMps] with the next maneuver [toManeuverM] metres ahead. */
  fun target(toManeuverM: Double?): Double = targetZoom(speedMps * 3.6, toManeuverM, speedMps)

  /** Moves [zoom] towards the target, [dtMs] after the previous frame. Returns the new zoom. */
  fun frame(dtMs: Double, toManeuverM: Double?): Double {
    val goal = target(toManeuverM)
    val dt = dtMs.coerceIn(0.0, 250.0) / 1000.0
    var step = (goal - zoom) * (1 - exp(-dt / EASE_S))
    val maxStep = MAX_RATE_PER_S * dt
    step = step.coerceIn(-maxStep, maxStep)
    zoom += step
    return zoom
  }

  /** Jump straight to the target (start of a trip, back from overview). */
  fun snap(toManeuverM: Double?): Double {
    zoom = target(toManeuverM)
    return zoom
  }

  val speedKmh: Double
    get() = speedMps * 3.6

  companion object {
    const val CITY_ZOOM = 17.6
    private const val EASE_S = 1.6
    private const val MAX_RATE_PER_S = 0.5

    /** Cruising zoom by speed (km/h → zoom). Each zoom step out doubles the road shown ahead. */
    private val CRUISE = listOf(0.0 to 17.6, 30.0 to 17.6, 50.0 to 17.2, 80.0 to 16.5, 100.0 to 16.0, 130.0 to 15.5)

    /** Zoom right at a turn or exit: close in town, a bit wider for a motorway exit. */
    private val AT_TURN = listOf(0.0 to 17.9, 50.0 to 17.7, 80.0 to 17.2, 100.0 to 16.9, 130.0 to 16.6)

    internal fun targetZoom(kmh: Double, toManeuverM: Double?, mps: Double = kmh / 3.6): Double {
      val cruise = interp(CRUISE, kmh)
      if (toManeuverM == null || !toManeuverM.isFinite() || toManeuverM < 0) return cruise
      // Start closing in about 15 s before the maneuver (200 m in town, up to 1.2 km on a motorway).
      val approach = (mps * 15.0).coerceIn(200.0, 1200.0)
      if (toManeuverM >= approach) return cruise
      val t = 1 - toManeuverM / approach
      val eased = t * t * (3 - 2 * t)
      val turn = interp(AT_TURN, kmh)
      return cruise + (turn - cruise) * eased
    }

    private fun interp(table: List<Pair<Double, Double>>, x: Double): Double {
      if (x <= table.first().first) return table.first().second
      for (i in 1 until table.size) {
        val (x1, y1) = table[i]
        if (x <= x1) {
          val (x0, y0) = table[i - 1]
          return y0 + (y1 - y0) * (x - x0) / (x1 - x0)
        }
      }
      return table.last().second
    }
  }
}

/**
 * Applies [DrivingZoom] to the driving camera while the map follows the car. Ferrostar keeps the
 * camera's current zoom while tracking, so this only changes the zoom; position, bearing and tilt
 * stay Ferrostar's. Pinching (free camera), the overview and the browse map are left alone.
 */
@Composable
fun DrivingZoomEffect(mapState: NavigationMapState, ui: NavigationUiState, zoom: DrivingZoom) {
  val latest = rememberUpdatedState(ui)

  LaunchedEffect(ui.location) {
    val loc = ui.location ?: return@LaunchedEffect
    zoom.onFix(loc.coordinates.lat, loc.coordinates.lng, loc.speed?.value, System.nanoTime() / 1_000_000)
  }

  LaunchedEffect(mapState) {
    var followingSinceNs = 0L
    var lastNs = 0L
    // Ferrostar animates the camera back to the car for 1 s after a recenter; stay out of its way.
    snapshotFlow { mapState.cameraMode }.collectLatest { mode ->
      followingSinceNs = 0L
      if (mode != NavigationCameraMode.FOLLOW_USER_WITH_BEARING) return@collectLatest
      // Ferrostar flies back to the car at its template zoom, which is this target.
      zoom.snap(latest.value.progress?.distanceToNextManeuver)
      while (true) {
        withFrameNanos { now ->
          if (followingSinceNs == 0L) {
            followingSinceNs = now
            lastNs = now
          }
          val dtMs = (now - lastNs) / 1e6
          lastNs = now
          val u = latest.value
          if (!u.isNavigating()) return@withFrameNanos
          val z = zoom.frame(dtMs, u.progress?.distanceToNextManeuver)
          if (now - followingSinceNs < 1_200_000_000L) return@withFrameNanos
          val cam = mapState.cameraState
          if (abs(cam.position.zoom - z) > 0.003) cam.position = cam.position.copy(zoom = z)
        }
      }
    }
  }
}
