package app.drivr.car

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.car.app.model.CarColor
import androidx.car.app.model.Distance
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import app.drivr.R
import app.drivr.i18n.L10n
import app.drivr.places.Place
import app.drivr.places.PlaceCategory
import app.drivr.places.PlaceResult
import com.stadiamaps.ferrostar.core.NavigationUiState
import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import uniffi.ferrostar.CourseOverGround
import uniffi.ferrostar.GeographicCoordinate
import uniffi.ferrostar.LaneInfo
import uniffi.ferrostar.ManeuverModifier
import uniffi.ferrostar.ManeuverType
import uniffi.ferrostar.RouteStep
import uniffi.ferrostar.TripProgress
import uniffi.ferrostar.UserLocation
import uniffi.ferrostar.VisualInstruction
import uniffi.ferrostar.VisualInstructionContent

/**
 * The Android Auto turn card, on a real route: Valhalla (FOSSGIS) from Utrecht Centraal to
 * Amsterdam, 6 Dec 2026, turned into Ferrostar route steps the way the app gets them. Checks what
 * the car is told at several points of the drive. Runs on Paparazzi's Android (real bitmaps and
 * resources), no car or emulator.
 *
 * With DRIVR_CAR_OUT=/some/dir it also writes the data and images used for the PR screenshots.
 */
class CarScreenTest {
  init {
    app.drivr.i18n.TestStrings.install()
  }

  @get:Rule val paparazzi = Paparazzi(deviceConfig = DeviceConfig.PIXEL_6, showSystemUi = false)

  private val route = OsrmRoute.load("/routes/utrecht_amsterdam_osrm.json")

  @Test
  fun motorway_fork_with_lanes() {
    // On the A2 near Oudenrijn, 1.2 km before "keep left to stay on the A2": the two left lanes.
    val ui = route.at(stepIndex = 9, toManeuverM = 1180.0)
    val info = CarGuidance.routingInfo(paparazzi.context, ui)!!
    val step = info.currentStep!!
    assertEquals("A2: Amsterdam, Breukelen", step.cue.toString())
    assertEquals(4, step.lanes.size)
    assertTrue("the two left lanes are the ones to use", step.lanes[0].directions.single().isRecommended)
    assertTrue(!step.lanes[3].directions.single().isRecommended)
    assertNotNull("the car's screen needs the lanes image", step.lanesImage)
    assertEquals(Distance.create(1.2, Distance.UNIT_KILOMETERS_P1).toString(), info.currentDistance.toString())
    assertNull("the next turn is 25 km further: no \"then\"", info.nextStep)
  }

  @Test
  fun lanes_image_has_one_arrow_per_lane() {
    val lanes =
        listOf(
            LaneInfo(true, listOf("straight"), "straight"),
            LaneInfo(true, listOf("straight"), "straight"),
            LaneInfo(false, listOf("slight right"), null),
            LaneInfo(false, listOf("slight right"), null),
        )
    val bmp = CarGuidance.lanesBitmap(lanes, cellPx = 96)
    assertEquals(4 * 96 + 3 * 12, bmp.width)
    assertEquals(96, bmp.height)
    // White arrow in the first lane's middle, grey in the last one, nothing between lanes.
    fun at(x: Int) = (0 until bmp.height).map { bmp.getPixel(x, it) }.filter { (it ushr 24) > 200 }
    assertTrue(at(48).any { it == android.graphics.Color.WHITE })
    assertTrue(at(3 * 108 + 48).none { it == android.graphics.Color.WHITE })
    assertTrue(at(3 * 108 + 48).isNotEmpty())
    assertTrue(at(100).isEmpty())
  }

  @Test
  fun city_turn_shows_the_turn_after_it() {
    // Exit 12 off the A10 ring, then 431 m later left onto the Gooiseweg: "then" shows.
    val ui = route.at(stepIndex = 12, toManeuverM = 350.0)
    val info = CarGuidance.routingInfo(paparazzi.context, ui)!!
    assertEquals(Distance.create(350.0, Distance.UNIT_METERS).toString(), info.currentDistance.toString())
    assertEquals("Gooiseweg", info.nextStep?.cue?.toString())
  }

  @Test
  fun arrival_estimate_includes_jams() {
    val ui = route.at(stepIndex = 9, toManeuverM = 1180.0)
    val now = 1_765_000_000_000L
    val onTime = CarGuidance.travelEstimate(ui, jamDelayS = 0.0, nowMs = now)!!
    val late = CarGuidance.travelEstimate(ui, jamDelayS = 12 * 60.0, nowMs = now)!!
    assertEquals(onTime.remainingTimeSeconds + 12 * 60, late.remainingTimeSeconds)
    assertEquals(CarColor.GREEN, onTime.remainingTimeColor)
    assertEquals(CarColor.RED, late.remainingTimeColor)
    assertEquals(CarColor.YELLOW, CarGuidance.delayColor(4 * 60.0))
  }

  @Test
  fun nothing_to_show_before_a_route() {
    assertNull(CarGuidance.routingInfo(paparazzi.context, NavigationUiState.empty()))
    assertNull(CarGuidance.travelEstimate(NavigationUiState.empty(), 0.0))
  }

  @Test
  fun distances_round_like_the_phone() {
    fun d(m: Double) = CarGuidance.distance(m).let { it.displayDistance to it.displayUnit }
    assertEquals(80.0 to Distance.UNIT_METERS, d(78.0))
    assertEquals(650.0 to Distance.UNIT_METERS, d(642.0))
    assertEquals(1.2 to Distance.UNIT_KILOMETERS_P1, d(1234.0))
    assertEquals(25.0 to Distance.UNIT_KILOMETERS, d(25_102.0))
  }

  @Test
  fun place_rows_say_how_far_along_the_route() {
    val place = Place("node/1", "Shell De Haar", PlaceCategory.FUEL, 52.2, 4.98, mapOf("brand" to "Shell"))
    assertEquals("12 km ahead · +3 min", CarPlaceRows.details(PlaceResult(place, 3000.0, alongRouteM = 12_300.0, detourS = 170.0)))
    assertEquals("650 m", CarPlaceRows.details(PlaceResult(place.copy(tags = emptyMap()), 640.0)))
    assertEquals("Stop added: Shell De Haar", L10n.s(R.string.car_stop_added, place.name))
  }

  /** Data and images for the PR's car screenshots; skipped unless DRIVR_CAR_OUT is set. */
  @Test
  fun dump_for_screenshots() {
    val out = System.getenv("DRIVR_CAR_OUT") ?: return
    val dir = File(out).apply { mkdirs() }
    val scenes = JSONArray()
    val ctx = paparazzi.context
    fun scene(name: String, step: Int, toM: Double, jamS: Double) {
      val ui = route.at(step, toM)
      val info = CarGuidance.routingInfo(ctx, ui)!!
      val est = CarGuidance.travelEstimate(ui, jamS, nowMs = 1_765_014_000_000L)!! // 10:40 Amsterdam time
      val cur = info.currentStep!!
      val o = JSONObject()
      o.put("name", name)
      o.put("cue", cur.cue.toString())
      o.put("road", cur.road?.toString())
      o.put("distance", info.currentDistance!!.displayDistance)
      o.put("unit", info.currentDistance!!.displayUnit)
      o.put("remainingS", est.remainingTimeSeconds)
      o.put("remainingM", ui.progress!!.distanceRemaining)
      o.put("etaMs", est.arrivalTimeAtDestination!!.timeSinceEpochMillis)
      o.put("late", jamS)
      o.put("then", info.nextStep?.cue?.toString())
      val car = ui.location!!
      o.put("car", JSONArray(listOf(car.coordinates.lng, car.coordinates.lat)))
      o.put("bearing", car.courseOverGround!!.degrees.toInt())
      icon(cur.maneuver!!.icon!!.icon!!.resId, File(dir, "$name-maneuver.png"))
      info.nextStep?.maneuver?.icon?.icon?.resId?.let { icon(it, File(dir, "$name-then.png")) }
      cur.lanesImage?.let { File(dir, "$name-lanes.png").outputStream().use { s -> CarGuidance.lanesBitmap(CarGuidance.currentStepLanes(ui)!!, 96).compress(Bitmap.CompressFormat.PNG, 100, s) } }
      scenes.put(o)
    }
    scene("a2-fork", 9, 1180.0, 0.0)
    scene("amstel", 10, 900.0, 7 * 60.0)
    scene("exit12", 12, 350.0, 0.0)
    File(dir, "scenes.json").writeText(JSONObject().put("scenes", scenes).put("route", JSONArray(route.geometry.map { JSONArray(listOf(it.lng, it.lat)) })).toString())
  }

  private fun icon(resId: Int, file: File) {
    val d = paparazzi.context.getDrawable(resId)!!
    val bmp = Bitmap.createBitmap(192, 192, Bitmap.Config.ARGB_8888)
    d.setBounds(0, 0, 192, 192)
    d.setTint(android.graphics.Color.WHITE)
    d.draw(Canvas(bmp))
    file.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
  }
}

/** A Valhalla route in OSRM format (as Ferrostar requests it), turned into Ferrostar steps. */
internal class OsrmRoute(val steps: List<RouteStep>) {
  val geometry: List<GeographicCoordinate> = steps.flatMap { it.geometry }

  /** The trip state [toManeuverM] before the end of step [stepIndex]. */
  fun at(stepIndex: Int, toManeuverM: Double): NavigationUiState {
    val step = steps[stepIndex]
    val along = (step.distance - toManeuverM).coerceAtLeast(0.0)
    val (pos, bearing) = pointAlong(step.geometry, along)
    val later = steps.drop(stepIndex + 1)
    val remainingM = toManeuverM + later.sumOf { it.distance }
    val speed = step.distance / step.duration.coerceAtLeast(1.0)
    val remainingS = toManeuverM / speed + later.sumOf { it.duration }
    // Ferrostar shows the banner whose trigger distance the car has passed.
    val instruction =
        step.visualInstructions.filter { it.triggerDistanceBeforeManeuver >= toManeuverM }.minByOrNull { it.triggerDistanceBeforeManeuver }
            ?: step.visualInstructions.first()
    return NavigationUiState.empty()
        .copy(
            location = UserLocation(pos, 5.0, CourseOverGround(bearing.toInt().toUShort(), 5u), java.time.Instant.EPOCH, null),
            routeGeometry = geometry,
            visualInstruction = instruction,
            progress = TripProgress(distanceToNextManeuver = toManeuverM, distanceRemaining = remainingM, durationRemaining = remainingS, durationToNextManeuver = toManeuverM / speed),
            remainingSteps = steps.drop(stepIndex),
        )
  }

  companion object {
    fun load(resource: String): OsrmRoute {
      val json = JSONObject(OsrmRoute::class.java.getResource(resource)!!.readText())
      val leg = json.getJSONArray("routes").getJSONObject(0).getJSONArray("legs").getJSONObject(0)
      val steps = leg.getJSONArray("steps")
      return OsrmRoute((0 until steps.length()).map { step(steps.getJSONObject(it)) })
    }

    private fun step(s: JSONObject): RouteStep {
      val banners = s.optJSONArray("bannerInstructions") ?: JSONArray()
      return RouteStep(
          geometry = decodePolyline6(s.getString("geometry")),
          distance = s.getDouble("distance"),
          duration = s.getDouble("duration"),
          roadName = s.optString("name").takeIf { it.isNotBlank() },
          exits = emptyList(),
          instruction = s.getJSONObject("maneuver").optString("instruction"),
          visualInstructions = (0 until banners.length()).map { banner(banners.getJSONObject(it)) },
          spokenInstructions = emptyList(),
          annotations = null,
          incidents = emptyList(),
          drivingSide = null,
          roundaboutExitNumber = null,
      )
    }

    private fun banner(b: JSONObject): VisualInstruction {
      fun content(c: JSONObject?): VisualInstructionContent? {
        c ?: return null
        val comps = c.optJSONArray("components") ?: JSONArray()
        val lanes =
            (0 until comps.length())
                .map { comps.getJSONObject(it) }
                .filter { it.optString("type") == "lane" }
                .map { l ->
                  val dirs = l.getJSONArray("directions")
                  LaneInfo(l.optBoolean("active"), (0 until dirs.length()).map { dirs.getString(it) }, l.optString("active_direction").takeIf { it.isNotBlank() })
                }
        return VisualInstructionContent(
            text = c.optString("text"),
            maneuverType = c.optString("type").takeIf { it.isNotBlank() }?.let { runCatching { ManeuverType.valueOf(it.uppercase().replace(' ', '_')) }.getOrNull() },
            maneuverModifier = c.optString("modifier").takeIf { it.isNotBlank() }?.let { runCatching { ManeuverModifier.valueOf(it.uppercase().replace(' ', '_')) }.getOrNull() },
            roundaboutExitDegrees = null,
            laneInfo = lanes.takeIf { it.isNotEmpty() },
            exitNumbers = emptyList(),
        )
      }
      return VisualInstruction(
          primaryContent = content(b.getJSONObject("primary"))!!,
          secondaryContent = content(b.optJSONObject("secondary")),
          subContent = content(b.optJSONObject("sub")),
          triggerDistanceBeforeManeuver = b.getDouble("distanceAlongGeometry"),
      )
    }

    private fun decodePolyline6(s: String): List<GeographicCoordinate> {
      val out = mutableListOf<GeographicCoordinate>()
      var i = 0
      var lat = 0L
      var lng = 0L
      fun next(): Long {
        var result = 0L
        var shift = 0
        while (true) {
          val b = s[i++].code - 63
          result = result or ((b and 0x1f).toLong() shl shift)
          shift += 5
          if (b < 0x20) break
        }
        return if (result and 1L != 0L) (result shr 1).inv() else result shr 1
      }
      while (i < s.length) {
        lat += next()
        lng += next()
        out += GeographicCoordinate(lat / 1e6, lng / 1e6)
      }
      return out
    }

    private fun pointAlong(line: List<GeographicCoordinate>, m: Double): Pair<GeographicCoordinate, Double> {
      var left = m
      for (k in 0 until line.size - 1) {
        val a = line[k]
        val b = line[k + 1]
        val seg = app.drivr.location.distanceM(a.lat, a.lng, b.lat, b.lng)
        if (seg >= left || k == line.size - 2) {
          val t = if (seg > 0) (left / seg).coerceIn(0.0, 1.0) else 0.0
          val p = GeographicCoordinate(a.lat + (b.lat - a.lat) * t, a.lng + (b.lng - a.lng) * t)
          return p to bearing(a, b)
        }
        left -= seg
      }
      return line.last() to 0.0
    }

    private fun bearing(a: GeographicCoordinate, b: GeographicCoordinate): Double {
      val y = Math.sin(Math.toRadians(b.lng - a.lng)) * Math.cos(Math.toRadians(b.lat))
      val x =
          Math.cos(Math.toRadians(a.lat)) * Math.sin(Math.toRadians(b.lat)) -
              Math.sin(Math.toRadians(a.lat)) * Math.cos(Math.toRadians(b.lat)) * Math.cos(Math.toRadians(b.lng - a.lng))
      return (Math.toDegrees(Math.atan2(y, x)) + 360) % 360
    }
  }
}
