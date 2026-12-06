package app.drivr

import app.drivr.traffic.AvoidPoint
import app.drivr.traffic.BorderChecks
import app.drivr.traffic.BorderCrossing
import app.drivr.traffic.BorderInfo
import app.drivr.traffic.BorderReport
import app.drivr.traffic.ControlReport
import app.drivr.traffic.LatLon
import app.drivr.traffic.RouteChoice
import app.drivr.traffic.ScoredRoute
import app.drivr.traffic.TrafficEvent
import java.time.Instant
import org.json.JSONArray
import org.json.JSONObject
import uniffi.ferrostar.Route
import uniffi.ferrostar.RouteRequest
import uniffi.ferrostar.UserLocation
import uniffi.ferrostar.Waypoint

/**
 * Asks Valhalla for the route plus up to three alternatives. Reroutes and detour checks use plain
 * requests (quicker); only trip starts and jam checks use this. Same servers and failover as every
 * other route request ([app.drivr.routing.FailoverRouting]).
 */
class AlternativeRoutesClient(private val routing: app.drivr.routing.FailoverRouting) {
  /**
   * [avoid]: Valhalla `exclude_polygons` (e.g. border checkpoints, see [BorderChecks.avoidPolygons]);
   * with it only the one best route around them is asked for.
   */
  suspend fun routes(from: UserLocation, waypoints: List<Waypoint>, avoid: JSONArray? = null): List<Route> =
      // Alternatives take the server longer: give it 4 s before asking the next one as well.
      routing.routes(from, waypoints, hedgeAfterMs = 4_000) { body ->
        if (avoid == null) body.put("alternates", 3) else body.put("exclude_polygons", avoid).put("alternates", 0)
      }

  /**
   * The one best route that skips [avoid]: its points in their direction (Valhalla
   * `exclude_locations`) and its boxes whatever the direction (`exclude_polygons`). The way around
   * jams and closures, see [JamDetour.findOpenWay].
   */
  suspend fun around(from: UserLocation, waypoints: List<Waypoint>, avoid: app.drivr.traffic.Avoid): List<Route> =
      if (avoid.points.isEmpty() && avoid.boxes.isEmpty()) emptyList()
      else
          routing
              .routes(from, waypoints, hedgeAfterMs = 4_000) { body ->
                if (avoid.points.isNotEmpty()) body.put("exclude_locations", excludeLocations(avoid.points))
                if (avoid.boxes.isNotEmpty()) body.put("exclude_polygons", BorderChecks.avoidPoints(avoid.boxes, app.drivr.traffic.JamDetour.BOX_HALF_M))
                // Two more ways that skip the same roads, so there is still a choice.
                body.put("alternates", 2)
              }
              .filter { it.geometry.size >= 2 }
}

/** Valhalla `exclude_locations`: each point only blocks the carriageway in [AvoidPoint.headingDeg]. */
fun excludeLocations(points: List<AvoidPoint>): JSONArray =
    JSONArray().apply {
      for (p in points) {
        put(
            JSONObject()
                .put("lat", p.at.lat)
                .put("lon", p.at.lon)
                .put("heading", Math.round(p.headingDeg).toInt() % 360)
                .put("heading_tolerance", 45)
                .put("radius", 0))
      }
    }

/** A route and how it scores with live traffic right now. */
data class RouteOption(val route: Route, val score: ScoredRoute) {
  val geometry: List<LatLon> get() = route.geometry.map { LatLon(it.lat, it.lng) }
}

/** Border checks for [rankRoutes]: live reports, and which routes were asked to avoid a checkpoint. */
data class BorderContext(
    /** Live reports; null when the live sources couldn't be reached. */
    val reports: List<BorderReport>?,
    /** For each route given to [rankRoutes], the checkpoint it was routed around, or null. */
    val avoiding: List<BorderCrossing?>,
    val now: Instant = Instant.now(),
    /** Other reported checks (police, traffic), live. */
    val controls: List<ControlReport> = emptyList(),
    /** For each route, how many reported checks it was routed around. */
    val avoidingControls: List<Int> = emptyList(),
)

/**
 * Scores [routes] with [events] (and border checks, when [border] is given), drops near-duplicates,
 * and returns them quickest first. A route that goes over a different border crossing is never
 * a duplicate: that is the whole point of offering it.
 */
fun rankRoutes(
    routes: List<Route>,
    events: List<TrafficEvent>,
    border: BorderContext? = null,
    /** The routes asked for around the jams and closures ([JamDetour]), if any. */
    aroundJam: List<Route> = emptyList(),
): List<RouteOption> {
  val via = RouteChoice.viaLabels(routes.map { r -> r.steps.map { RouteChoice.stepRoad(it.roadName, it.instruction, it.distance) } })
  val geometries = routes.map { r -> r.geometry.map { LatLon(it.lat, it.lng) } }
  val checks = if (border == null) emptyList() else geometries.map { BorderChecks.checkOn(it) }
  // Same destination, so a route without the checkpoint that another one has crosses elsewhere.
  val someCheck = checks.firstNotNullOfOrNull { it }?.crossing
  val scored =
      routes.mapIndexed { i, r ->
        val geom = geometries[i]
        val (delay, closures) = RouteChoice.traffic(geom, events)
        var info: BorderInfo? = null
        var borderDelay = 0.0
        if (border != null) {
          val check = checks[i]
          val avoids = border.avoiding.getOrNull(i) ?: if (check == null) someCheck else null
          if (check != null) {
            val ndw = BorderChecks.ndwQueue(geom, check, events, border.now)
            val report = BorderChecks.bestReport(border.reports.orEmpty() + listOfNotNull(ndw), check.crossing.id, border.now)
            borderDelay = BorderChecks.extraDelay(report, ndw?.delaySeconds ?: 0.0)
            info = BorderInfo(check.crossing, report, avoids, liveChecked = border.reports != null)
          } else if (avoids != null) {
            info = BorderInfo(null, null, avoids, liveChecked = border.reports != null)
          }
          val onRoute = BorderChecks.controlsOn(geom, border.controls)
          val avoided = border.avoidingControls.getOrNull(i) ?: 0
          if (onRoute.isNotEmpty() || avoided > 0) {
            info = (info ?: BorderInfo(null, liveChecked = border.reports != null)).copy(controlsOnRoute = onRoute, avoidsControls = avoided)
          }
        }
        RouteOption(r, ScoredRoute(r.steps.sumOf { it.duration }, r.distance, delay, closures, via[i], info, borderDelay, aroundJam = aroundJam.any { it === r }))
      }
  // The way around was asked for because of a closure when the others run into one.
  val closedElsewhere = scored.any { o -> aroundJam.none { it === o.route } && o.score.closures > 0 }
  val labelled = scored.map { if (it.score.aroundJam && closedElsewhere) it.copy(score = it.score.copy(aroundClosure = true)) else it }
  return RouteChoice.distinct(labelled.sortedWith(compareBy(RouteChoice.QUICKEST_OPEN_FIRST) { it.score }), { it.geometry }) { a, b ->
    a.score.border?.crossing?.id == b.score.border?.crossing?.id
  }
}

/**
 * Wraps Valhalla's request builder so every request (also Ferrostar's own reroutes) carries the
 * driver's avoid settings (tolls, motorways, ferries) as they are at that moment.
 */
class PreferencesRouteAdapter(private val inner: uniffi.ferrostar.RouteAdapterInterface) : uniffi.ferrostar.RouteAdapterInterface {
  override fun generateRequest(userLocation: UserLocation, waypoints: List<Waypoint>): RouteRequest =
      when (val r = inner.generateRequest(userLocation, waypoints)) {
        is RouteRequest.HttpPost ->
            RouteRequest.HttpPost(
                r.url, r.headers,
                app.drivr.settings.RoutePreferences.applyTo(JSONObject(String(r.body))).toString().toByteArray())
        else -> r
      }

  override fun parseResponse(response: ByteArray): List<Route> = inner.parseResponse(response)
}
