package app.drivr.voice

import app.drivr.i18n.TestStrings
import app.drivr.i18n.XmlStrings
import app.drivr.places.Place
import app.drivr.places.PlaceCategory
import app.drivr.places.PlaceResult
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What Drivr says about stops on the way, so they can be picked without looking. */
class ResultReadoutTest {
  private fun fuel(n: Int, name: String, alongKm: Double, detourMin: Double) =
      PlaceResult(
          Place("node/$n", name, PlaceCategory.FUEL, 52.0, 5.0),
          distanceM = alongKm * 1000,
          alongRouteM = alongKm * 1000,
          offRouteM = 300.0,
          detourS = detourMin * 60,
      )

  private val results =
      listOf(
          fuel(1, "Shell Hoevelaken", 12.0, 2.0),
          fuel(2, "Esso De Brand", 19.8, 3.0),
          fuel(3, "TinQ Baarn", 31.0, 5.0),
          fuel(4, "BP A1", 44.0, 1.0),
      )

  @After fun english() = TestStrings.install()

  @Test
  fun english_reads_three_with_numbers_and_detour() {
    TestStrings.install()
    val s = ResultReadout.spoken(results, 0, "Fuel", alongRoute = true)!!
    assertEquals(
        "Fuel: 4 on your route. 1, Shell Hoevelaken, in 12 km, 2 min extra. 2, Esso De Brand, in 20 km, 3 min extra. " +
            "3, TinQ Baarn, in 31 km, 5 min extra. Which one? Say a number, or more.",
        s)
    assertEquals("“the first” · “the second” · “more”", ResultReadout.hint(results.size, 0))
  }

  @Test
  fun dutch_reads_the_next_page_after_more() {
    TestStrings.install(XmlStrings("values-nl"))
    val s = ResultReadout.spoken(results, 3, "Tanken", alongRoute = true)!!
    assertEquals("4, BP A1, over 44 km, 1 min omrijden. Welke? Zeg de eerste, de tweede of de derde.", s)
    assertNull(ResultReadout.spoken(results, 6, "Tanken", alongRoute = true))
  }

  @Test
  fun dutch_offer_after_a_pick() {
    TestStrings.install(XmlStrings("values-nl"))
    val offer = ResultReadout.offer(results[1], exactDetourS = 4 * 60.0, asStop = true)
    assertEquals("Esso De Brand, over 20 km, 4 min omrijden. Toevoegen als tussenstop?", offer)
  }

  /** The hints under the card are phrases the grammar understands, in every language. */
  @Test
  fun hints_are_understood() {
    for ((folder, lang) in listOf("values" to "en", "values-nl" to "nl", "values-de" to "de", "values-fr" to "fr", "values-es" to "es")) {
      val strings = XmlStrings(folder)
      val g = CommandGrammar.forLanguage(lang)
      val hints =
          listOf(app.drivr.R.string.voice_hint_pick_more, app.drivr.R.string.voice_hint_offer_stop, app.drivr.R.string.voice_hint_which_stop)
      for (id in hints) {
        for (part in strings.get(id, emptyArray()).split('·')) {
          val words = CommandGrammar.normalise(part).split(' ').filter { it.isNotEmpty() }
          assertTrue("$folder: '$part' not understood", g.command(words) in VoiceAssistant.ANSWERS)
        }
      }
    }
  }
}
