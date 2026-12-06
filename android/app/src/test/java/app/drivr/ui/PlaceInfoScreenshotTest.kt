package app.drivr.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import app.drivr.PlacesState
import app.drivr.places.LatLng
import app.drivr.places.Place
import app.drivr.places.PlaceCategory
import app.drivr.places.PlaceExtras
import app.drivr.places.PlaceNote
import app.drivr.places.PlacePhoto
import app.drivr.places.PlaceResult
import app.drivr.places.PlaceReview
import app.drivr.places.PhotoSource
import app.drivr.places.rankPlaces
import app.drivr.share.LiveShareState
import app.drivr.share.ShareSession
import java.io.File
import java.time.Instant
import java.time.LocalDateTime
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Rule
import org.junit.Test

/**
 * Place cards with open/closed (OSM opening_hours, arrival-aware), photos, Mangrove reviews and
 * the driver's own notes; the live-location pill. In Dutch.
 *
 * Map backgrounds and place names/positions are real (see PlacesScreenshotTest). The opening
 * hours tags, reviews and notes are examples. The photos are PLACEHOLDERS: this build machine
 * can't reach Wikimedia or Panoramax, so no real pictures could be fetched.
 */
class PlaceInfoScreenshotTest {
  init {
    app.drivr.i18n.TestStrings.install(app.drivr.i18n.XmlStrings("values-nl"))
  }

  @get:Rule
  val paparazzi = Paparazzi(deviceConfig = DeviceConfig.PIXEL_6.copy(locale = "nl"), showSystemUi = false)

  /** Saturday 12 December 2026, 17:20. */
  private val now = LocalDateTime.of(2026, 12, 12, 17, 20)

  private fun text(name: String) = javaClass.getResource("/places/$name")!!.readText()

  private fun img(name: String) = BitmapFactory.decodeStream(javaClass.getResourceAsStream("/places/$name")).asImageBitmap()

  @Composable
  private fun Screen(bg: String, content: @Composable BoxScope.() -> Unit) {
    Box(Modifier.fillMaxSize()) {
      Image(img(bg), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
      content()
    }
  }

  private val cafe =
      Place(
          "node/9001", "Koffiebranderij Het Hof", PlaceCategory.COFFEE, 52.15586, 5.38730,
          tags = mapOf("amenity" to "cafe", "opening_hours" to "Mo-Sa 08:00-18:00; Su 10:00-17:00; PH off", "cuisine" to "coffee_shop"),
          address = "Hof 24, Amersfoort")

  private val photos =
      listOf(
          PlacePhoto("https://example/a.jpg", null, PhotoSource.WIKIMEDIA_OWN, "Wikimedia Commons"),
          PlacePhoto("https://example/b.jpg", null, PhotoSource.STREET, "Panoramax · mapper_nl · 2025-08"),
      )

  private val previews by lazy {
    mapOf("https://example/a.jpg" to img("photo_placeholder_a.png"), "https://example/b.jpg" to img("photo_placeholder_b.png"),
        "own1.jpg" to img("photo_placeholder_c.png"))
  }

  @Test
  fun detail_open_photos_reviews_notes() {
    val extras =
        PlaceExtras(
            cafe.id, photos = photos,
            reviews = listOf(
                PlaceReview(5, "Beste flat white van de binnenstad, en je kunt er goed zitten.", Instant.parse("2026-10-03T10:00:00Z"), "anna"),
                PlaceReview(4, "Zaterdagmiddag druk, wel snel geholpen.", Instant.parse("2026-07-19T10:00:00Z"), null)))
    val note = PlaceNote(cafe.id, cafe.name, cafe.lat, cafe.lon, stars = 4, text = "Taart van de dag is goed", photos = listOf("own1.jpg"))
    val r = PlaceResult(cafe, distanceM = 6_400.0)
    paparazzi.snapshot {
      Screen("bg_browse.png") {
        PlaceDetailCard(
            r, navigating = false, exactDetourS = null, onAddStop = {}, onDrive = {}, onBack = {}, onRoute = {},
            modifier = Modifier.align(Alignment.BottomCenter),
            open = openInfo(cafe, now, travelSecondsTo(r, null, null)),
            extras = extras, note = note, ownPhotoFile = { File(it) },
            onStars = {}, onNote = {}, onAddPhoto = {}, onDeletePhoto = {},
            maxScrollHeight = 620.dp, photoPreviews = previews)
      }
    }
  }

  /** Fuel along the A28 with each station's hours: open, closing soon, closed when you get there. */
  @Test
  fun route_list_with_open_status() {
    val route: List<LatLng> by lazy {
      val arr = JSONArray(text("route_utrecht_amersfoort.json"))
      (0 until arr.length()).map { arr.getJSONArray(it).let { c -> LatLng(c.getDouble(1), c.getDouble(0)) } }
    }
    val hours = listOf("24/7", "Mo-Fr 06:00-22:00; Sa 07:00-18:00; Su 09:00-17:00", "Mo-Sa 07:00-17:30", "Mo-Su 07:00-23:00", "Mo-Fr 07:00-19:00; Sa 08:00-17:00", "Mo-Sa 06:30-21:00; Su off")
    val arr = JSONObject(text("osm_pois_utrecht_a28.json")).getJSONArray("fuel")
    val fuel = (0 until arr.length()).map { i ->
      val o = arr.getJSONObject(i)
      Place("node/fuel$i", o.getString("name"), PlaceCategory.FUEL, o.getDouble("lat"), o.getDouble("lon"),
          mapOf("amenity" to "fuel", "fuel:diesel" to "yes", "fuel:octane_95" to "yes", "opening_hours" to hours[i % hours.size]))
    }
    val results = rankPlaces(fuel, LatLng(52.08935, 5.11200), route, 600.0)
    val remainingS = 1_500.0
    val remainingM = 26_000.0
    val state = PlacesState(open = true, category = PlaceCategory.FUEL, alongRoute = true, results = results, numbered = true)
    paparazzi.snapshot {
      Screen("bg_fuel_route.png") {
        PlacesSheet(
            state, {}, {}, {}, Modifier.align(Alignment.BottomCenter), priceCountry = "NL",
            onAdd = {}, maxListHeight = 460.dp,
            openFor = { r -> openInfo(r.place, now, travelSecondsTo(r, remainingS, remainingM)) })
      }
    }
  }

  /** Driving to a supermarket that will have closed: said in red before you add the stop. */
  @Test
  fun detail_while_driving_closed_on_arrival() {
    val ah = Place(
        "node/9002", "Albert Heijn", PlaceCategory.GROCERIES, 52.1712, 5.3605,
        tags = mapOf("shop" to "supermarket", "brand" to "Albert Heijn", "opening_hours" to "Mo-Fr 08:00-21:00; Sa 08:00-17:30; Su 12:00-17:00"),
        address = "Amersfoort")
    val r = PlaceResult(ah, distanceM = 21_000.0, alongRouteM = 19_000.0, offRouteM = 600.0, detourS = 180.0)
    paparazzi.snapshot {
      Screen("bg_detail.png") {
        PlaceDetailCard(
            r, navigating = true, exactDetourS = 160.0, onAddStop = {}, onDrive = {}, onBack = {},
            modifier = Modifier.align(Alignment.BottomCenter),
            open = openInfo(ah, now, travelSecondsTo(r, 1_500.0, 26_000.0, 160.0)),
            extras = PlaceExtras(ah.id, photos = listOf(photos[1]), reviews = emptyList()),
            photoPreviews = previews)
      }
    }
  }

  @Test
  fun live_share_pill_while_driving() {
    val s = ShareSession.start(untilMs = 0)
    paparazzi.snapshot {
      Screen("bg_drive.png") {
        Column(Modifier.align(Alignment.TopCenter).padding(top = 180.dp)) {
          LiveSharePill(LiveShareState(session = s, link = s.link(ShareSession.DEFAULT_VIEWER), lastSentAt = 1), {}, {})
        }
        Column(Modifier.align(Alignment.BottomCenter).padding(12.dp)) {
          TripCards(speedLimitKmh = 100, speedKmh = 98, distanceRemainingM = 26_000.0, durationRemainingS = 1_500.0,
              trafficDelayS = 0.0, onEnd = null, now = java.time.LocalTime.of(17, 20))
        }
      }
    }
  }
}
