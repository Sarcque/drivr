package app.drivr.places

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Parsers for the open photo and review sources, on answers shaped like the real ones. */
class PlaceInfoTest {
  private val place = Place("node/1", "De Koffiebar", PlaceCategory.COFFEE, 52.15530, 5.38710)

  @Test
  fun commons_file_from_osm_tags() {
    assertEquals("File:Kerk Baarn.jpg", PlaceInfoClient.commonsFileFromTags(mapOf("wikimedia_commons" to "File:Kerk Baarn.jpg")))
    assertEquals("File:Kerk Baarn.jpg", PlaceInfoClient.commonsFileFromTags(mapOf("image" to "https://commons.wikimedia.org/wiki/File:Kerk_Baarn.jpg")))
    assertEquals("File:Kerk Baarn.jpg",
        PlaceInfoClient.commonsFileFromTags(mapOf("image" to "https://upload.wikimedia.org/wikipedia/commons/a/ab/Kerk_Baarn.jpg")))
    assertNull(PlaceInfoClient.commonsFileFromTags(mapOf("image" to "https://example.com/x.jpg")))
    assertNull(PlaceInfoClient.commonsFileFromTags(mapOf("wikimedia_commons" to "Category:Baarn")))
    assertEquals(
        "https://commons.wikimedia.org/wiki/Special:FilePath/Kerk_Baarn.jpg?width=640",
        PlaceInfoClient.commonsThumb("File:Kerk Baarn.jpg"))
  }

  @Test
  fun wikidata_image() {
    val json = """{"entities":{"Q123":{"claims":{"P18":[{"mainsnak":{"datavalue":{"value":"Station Amersfoort Centraal.jpg","type":"string"}}}]}}}}"""
    assertEquals("File:Station Amersfoort Centraal.jpg", PlaceInfoClient.wikidataImage(json, "Q123"))
    assertNull(PlaceInfoClient.wikidataImage("""{"entities":{"Q123":{"claims":{}}}}""", "Q123"))
  }

  @Test
  fun commons_geosearch_keeps_photos_only() {
    val json = """{"batchcomplete":"","query":{"geosearch":[
      {"pageid":1,"ns":6,"title":"File:Lieve Vrouwetoren.jpg","lat":52.155,"lon":5.387,"dist":12.3},
      {"pageid":2,"ns":6,"title":"File:Map of Amersfoort.svg","lat":52.155,"lon":5.387,"dist":20.1},
      {"pageid":3,"ns":6,"title":"File:Interview.ogg","lat":52.155,"lon":5.387,"dist":30.0}]}}"""
    assertEquals(listOf("File:Lieve Vrouwetoren.jpg"), PlaceInfoClient.commonsGeosearch(json))
  }

  @Test
  fun panoramax_pictures() {
    val json = """{"type":"FeatureCollection","features":[{"type":"Feature","id":"a1b2","collection":"c9",
      "geometry":{"type":"Point","coordinates":[5.3870,52.1552]},
      "properties":{"datetime":"2024-06-12T10:20:00Z","view:azimuth":80},
      "providers":[{"name":"mapper_nl","roles":["producer"]}],
      "assets":{"thumb":{"href":"https://pnx/thumb.jpg"},"sd":{"href":"https://pnx/sd.jpg"},"hd":{"href":"https://pnx/hd.jpg"}}}]}"""
    val pics = PlaceInfoClient.panoramax(json)
    assertEquals(1, pics.size)
    assertEquals("https://pnx/sd.jpg", pics[0].thumbUrl)
    assertEquals(PhotoSource.STREET, pics[0].source)
    assertEquals("Panoramax · mapper_nl · 2024-06", pics[0].credit)
  }

  @Test
  fun mangrove_reviews_for_this_place_only() {
    val json = """{"reviews":[
      {"signature":"s1","kid":"k1","payload":{"iat":1730000000,"sub":"geo:52.1553,5.3871?q=De%20Koffiebar&u=30","rating":100,"opinion":"Beste flat white van Amersfoort.","metadata":{"nickname":"anna"}}},
      {"signature":"s2","kid":"k2","payload":{"iat":1720000000,"sub":"geo:52.15531,5.38709?q=De%20Koffiebar&u=15","rating":50,"opinion":"Druk op zaterdag."}},
      {"signature":"s3","kid":"k3","payload":{"iat":1725000000,"sub":"geo:52.2000,5.4000?q=Elders&u=10","rating":0,"opinion":"Ver weg."}},
      {"signature":"s4","kid":"k4","payload":{"iat":1726000000,"sub":"https://example.com","rating":75}}
    ]}"""
    val r = PlaceInfoClient.mangroveReviews(json, place)
    assertEquals(2, r.size)
    assertEquals(5, r[0].stars) // newest first
    assertEquals("anna", r[0].author)
    assertEquals(3, r[1].stars)
    assertTrue(PlaceInfoClient.mangroveSubject(place).startsWith("geo:52.1553,5.3871?q=De%20Koffiebar"))
  }

  @Test
  fun own_notes_round_trip_and_matching() {
    val note = PlaceNote("node/1", "De Koffiebar", 52.1553, 5.3871, stars = 4, text = "Goede koffie", photos = listOf("p1.jpg"), updatedAt = 5)
    val all = PlaceNote.decodeAll(PlaceNote.encodeAll(listOf(note)))
    assertEquals(note, all["node/1"])
    // The same café found by text search (other id) still finds the note.
    assertEquals(note, PlaceNote.find(all, place.copy(id = "photon/99")))
    assertNull(PlaceNote.find(all, place.copy(id = "photon/99", name = "Andere zaak")))
    assertTrue(PlaceNote("x", "x", 0.0, 0.0).isEmpty)
  }
}
