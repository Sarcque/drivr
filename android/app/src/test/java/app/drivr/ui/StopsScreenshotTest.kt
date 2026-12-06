package app.drivr.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import app.drivr.PlacesState
import app.drivr.R
import app.drivr.i18n.L10n
import app.drivr.i18n.TestStrings
import app.drivr.i18n.XmlStrings
import app.drivr.places.LatLng
import app.drivr.places.Place
import app.drivr.places.PlaceCategory
import app.drivr.places.rankPlaces
import app.drivr.voice.ResultReadout
import app.drivr.voice.VoiceReply
import app.drivr.voice.VoiceUi
import com.android.resources.Density
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Rule
import org.junit.Test
import uniffi.ferrostar.ManeuverModifier
import uniffi.ferrostar.ManeuverType
import uniffi.ferrostar.VisualInstruction
import uniffi.ferrostar.VisualInstructionContent

/**
 * Stops on the way, at the size of Joris's phone: the big stop tiles with the trip's stops, the
 * numbered list with one-tap Add, and the handsfree flow (Drivr reads the list out, "the second
 * one", "add it?", "navigate to …"). Real OSM fuel stations along Valhalla's Utrecht → Amersfoort
 * route, ranked by the app's own code; the texts are the app's own strings.
 */
class StopsScreenshotTest {
  init {
    TestStrings.install()
  }

  private val device = DeviceConfig.PIXEL_6.copy(screenWidth = 1220, screenHeight = 2712, xdpi = 480, ydpi = 480, density = Density.XXHIGH)

  @get:Rule
  val paparazzi = Paparazzi(deviceConfig = device, showSystemUi = false, maxPercentDifference = 0.1)

  @After
  fun englishAgain() = TestStrings.install()

  private fun language(folder: String, tag: String) {
    TestStrings.install(XmlStrings(folder))
    paparazzi.unsafeUpdateConfig(deviceConfig = device.copy(locale = tag))
  }

  private val origin = LatLng(52.08935, 5.11200)

  private fun text(name: String) = javaClass.getResource("/places/$name")!!.readText()

  private val route: List<LatLng> by lazy {
    val arr = JSONArray(text("route_utrecht_amersfoort.json"))
    (0 until arr.length()).map { arr.getJSONArray(it).let { c -> LatLng(c.getDouble(1), c.getDouble(0)) } }
  }

  private fun fuel(): List<app.drivr.places.PlaceResult> {
    val arr = JSONObject(text("osm_pois_utrecht_a28.json")).getJSONArray("fuel")
    val places =
        (0 until arr.length()).map { i ->
          val o = arr.getJSONObject(i)
          Place("node/fuel$i", o.getString("name"), PlaceCategory.FUEL, o.getDouble("lat"), o.getDouble("lon"),
              mapOf("fuel:diesel" to "yes", "fuel:octane_95" to "yes"))
        }
    return rankPlaces(places, origin, route, 2000.0)
  }

  private fun turn(street: String) =
      VisualInstruction(
          primaryContent = VisualInstructionContent(street, ManeuverType.TURN, ManeuverModifier.RIGHT, null, null, emptyList()),
          secondaryContent = null,
          subContent = null,
          triggerDistanceBeforeManeuver = 400.0,
      )

  @Composable
  private fun Screen(voice: VoiceUi?, bottom: @Composable (Modifier) -> Unit) {
    val bmp = remember { BitmapFactory.decodeStream(javaClass.getResourceAsStream("/places/bg_fuel_route.png")).asImageBitmap() }
    Box(Modifier.fillMaxSize()) {
      Image(bmp, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
      Column(Modifier.align(Alignment.TopCenter).padding(horizontal = 12.dp, vertical = 36.dp)) {
        InstructionBanner(turn("A28"), 2400.0)
        if (voice != null) {
          androidx.compose.foundation.layout.Spacer(Modifier.padding(top = 10.dp))
          VoiceCard(voice, {})
        }
      }
      bottom(Modifier.align(Alignment.BottomCenter))
    }
  }

  /** Tapped the search button while driving: six big tiles, and the stop already on the trip. */
  @Test
  fun add_stop_tiles_with_stops_nl() {
    language("values-nl", "nl")
    val stop = Place("node/s", "Esso De Brand", PlaceCategory.FUEL, 52.126645, 5.36496)
    val state = PlacesState(open = true, alongRoute = true, numbered = true, stops = listOf(stop))
    paparazzi.snapshot {
      Screen(null) { m -> PlacesSheet(state, {}, {}, {}, m, onAdd = {}, onRemoveStop = {}) }
    }
  }

  /** "Hey Drivr, tanken": the list is read out; numbered like on the map, Add in one tap. */
  @Test
  fun fuel_read_out_nl() {
    language("values-nl", "nl")
    val results = fuel()
    val state = PlacesState(open = true, category = PlaceCategory.FUEL, alongRoute = true, numbered = true, results = results)
    val label = PlaceCategory.FUEL.label
    val reply = VoiceReply(ResultReadout.title(results, label, true), asks = true, hint = ResultReadout.hint(results.size, 0))
    paparazzi.snapshot {
      Screen(VoiceUi.Answer("tanken", reply, Long.MAX_VALUE)) { m ->
        PlacesSheet(state, {}, {}, {}, m, onAdd = {}, onRemoveStop = {})
      }
    }
  }

  /** "De tweede": the place opens, with the real extra time, and Drivr asks to add it. */
  @Test
  fun second_one_offer_nl() {
    language("values-nl", "nl")
    val r = fuel()[1]
    val exact = 3 * 60.0
    val reply =
        VoiceReply(ResultReadout.offer(r, exact, asStop = true), asks = true, hint = L10n.s(R.string.voice_hint_offer_stop))
    paparazzi.snapshot {
      Screen(VoiceUi.Answer("de tweede", reply, Long.MAX_VALUE)) { m ->
        PlaceDetailCard(r, navigating = true, exactDetourS = exact, onAddStop = {}, onDrive = {}, onBack = {}, modifier = m)
      }
    }
  }

  /** "Hey Drivr, navigeer naar": listening to a free answer. */
  @Test
  fun navigate_to_dictation_nl() {
    language("values-nl", "nl")
    paparazzi.snapshot {
      Screen(VoiceUi.Dictating("albert heijn baarn", ready = true)) { m ->
        TripCards(speedLimitKmh = 100, speedKmh = 98, distanceRemainingM = 27_400.0, durationRemainingS = 1500.0,
            onEnd = null, now = java.time.LocalTime.of(11, 32), modifier = m.padding(12.dp))
      }
    }
  }

  @Test
  fun fuel_read_out_en() {
    val results = fuel()
    val state = PlacesState(open = true, category = PlaceCategory.FUEL, alongRoute = true, numbered = true, results = results)
    val reply = VoiceReply(ResultReadout.title(results, PlaceCategory.FUEL.label, true), asks = true, hint = ResultReadout.hint(results.size, 0))
    paparazzi.snapshot {
      Screen(VoiceUi.Answer("fuel", reply, Long.MAX_VALUE)) { m ->
        PlacesSheet(state, {}, {}, {}, m, onAdd = {}, onRemoveStop = {})
      }
    }
  }

  private fun trip(m: Modifier) =
      @Composable {
        TripCards(speedLimitKmh = 100, speedKmh = 98, distanceRemainingM = 27_400.0, durationRemainingS = 1500.0,
            onEnd = null, now = java.time.LocalTime.of(11, 32), modifier = m.padding(12.dp))
      }

  /** Microphone getting ready (before the beep), then listening with the retry note. */
  @Test
  fun dictation_getting_ready_nl() {
    language("values-nl", "nl")
    paparazzi.snapshot { Screen(VoiceUi.Dictating("", ready = false)) { m -> trip(m)() } }
  }

  @Test
  fun dictation_listening_again_nl() {
    language("values-nl", "nl")
    val note = app.drivr.voice.DictationText.note(app.drivr.voice.DictationFlow.Retry.SILENCE)
    paparazzi.snapshot { Screen(VoiceUi.Dictating("", ready = false, note = note)) { m -> trip(m)() } }
  }

  @Test
  fun dictation_speak_now_nl() {
    language("values-nl", "nl")
    paparazzi.snapshot { Screen(VoiceUi.Dictating("", ready = true)) { m -> trip(m)() } }
  }

  /** The real reason, with engine and code, when every engine failed. */
  @Test
  fun dictation_failed_language_nl() {
    language("values-nl", "nl")
    val failed = app.drivr.voice.DictationOutcome.Failed(app.drivr.voice.SpeechError.fromAndroid(13), "android-on-device")
    val reply = VoiceReply(app.drivr.voice.DictationText.shown(failed), ok = false, asks = true, hint = L10n.s(R.string.voice_dict_try_again))
    paparazzi.snapshot { Screen(VoiceUi.Answer("", reply, Long.MAX_VALUE)) { m -> trip(m)() } }
  }
}
