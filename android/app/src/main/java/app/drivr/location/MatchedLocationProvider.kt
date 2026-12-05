package app.drivr.location

import android.location.Location
import com.stadiamaps.ferrostar.core.location.NavigationLocationProviding
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map

/** Where the matcher last put the car, for the step watchdog. */
data class MatchState(
    val onRoute: Boolean,
    /** Metres along the route, when on it. */
    val progressM: Double?,
    /** Which route that progress is on (the geometry list it was set with). */
    val routeKey: Any?,
    /** Fix time, elapsedRealtime ms. */
    val timeMs: Long,
)

/**
 * What the navigation core sees: the same fixes as everyone else ([base]), but put on the route
 * line while the car is driving it (see [RouteMatcher]). Only Ferrostar uses this; the rest of the
 * app (wrong-way check, AR, places) keeps reading the unsnapped fixes from [base].
 */
class MatchedLocationProvider(private val base: NavigationLocationProviding) : NavigationLocationProviding {
  private val matcher = RouteMatcher()
  private val lock = Any()
  @Volatile private var routeKey: Any? = null
  private val _state = MutableStateFlow<MatchState?>(null)
  val state: StateFlow<MatchState?> = _state.asStateFlow()

  /** The route being driven (null when not navigating). */
  fun followRoute(points: List<Pair<Double, Double>>?, key: Any?) {
    synchronized(lock) {
      matcher.setRoute(points, key)
      routeKey = key
    }
    if (points == null) _state.value = null
  }

  /** Metres along the current route nearest to (lat, lon), searched around [nearM]. */
  fun progressOf(lat: Double, lon: Double, nearM: Double?): Double? =
      synchronized(lock) { matcher.progressOf(lat, lon, nearM) }

  override suspend fun lastLocation(): Location? = base.lastLocation()

  override fun locationUpdates(intervalMillis: Long): Flow<Location> =
      base.locationUpdates(intervalMillis).map { raw -> matchOne(raw) }

  private fun matchOne(raw: Location): Location {
    val fix = raw.toFix() ?: return raw
    val r = synchronized(lock) { matcher.match(fix) }
    if (routeKey != null) _state.value = MatchState(r.onRoute, r.progressM, routeKey, fix.timeMs)
    if (!r.onRoute) return raw
    return r.fix.toLocation(raw.time).also { it.provider = raw.provider }
  }
}
