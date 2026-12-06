package app.drivr.places

import java.net.URLEncoder
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

/** A picture of a place, with where it came from (shown under it: the licences ask for credit). */
data class PlacePhoto(
    /** Small version for the card (a few hundred px). */
    val thumbUrl: String,
    /** Page to open for the full picture, author and licence. */
    val pageUrl: String?,
    val source: PhotoSource,
    /** "Wikimedia Commons", "Panoramax · jdoe", taken date when known. */
    val credit: String,
)

enum class PhotoSource {
  /** The place's own picture: OSM `image`, `wikimedia_commons` or its Wikidata item. */
  WIKIMEDIA_OWN,
  /** A geotagged Commons photo taken within a few tens of metres; may show something else. */
  WIKIMEDIA_NEARBY,
  /** Street-level picture looking at the place (Panoramax, the open street-view). */
  STREET,
  /** Taken by the driver, kept on the phone. */
  OWN,
}

/** A review from Mangrove (open, signed reviews of OSM places). */
data class PlaceReview(
    /** 1–5 stars, or null for a text-only review. */
    val stars: Int?,
    val text: String?,
    val at: Instant,
    val author: String?,
)

/** Photos and reviews for one place; each part null while loading, empty when there is none. */
data class PlaceExtras(
    val placeId: String,
    val photos: List<PlacePhoto>? = null,
    val reviews: List<PlaceReview>? = null,
    /** A source that failed (offline, busy); the card says so instead of "none". */
    val photosFailed: Boolean = false,
    val reviewsFailed: Boolean = false,
)

/**
 * Pictures and reviews for a place from open, keyless sources only. Nothing here scrapes Google
 * or any other closed service, and nothing needs an account:
 * - Wikidata / Wikimedia Commons: the picture a place's OSM tags point at (`image`,
 *   `wikimedia_commons`, `wikidata` → P18), else a geotagged Commons photo right next to it.
 * - Panoramax (api.panoramax.xyz, the federated open street-level imagery from IGN/OSM France):
 *   a street-level picture that looks at the place.
 * - Mangrove (api.mangrove.reviews, Open Reviews Association): reviews of OSM places, CC-BY 4.0.
 * All are best-effort with short deadlines; most ordinary places have no picture and no review.
 */
class PlaceInfoClient(
    private val http: OkHttpClient,
    private val panoramaxUrl: String = "https://api.panoramax.xyz/api",
    private val mangroveUrl: String = "https://api.mangrove.reviews",
    private val cache: TtlCache<String, PlaceExtras> = TtlCache(ttlMs = 30 * 60_000L, maxEntries = 50),
) {
  fun cached(place: Place): PlaceExtras? = cache[place.id]

  /** Photos and reviews, fetched side by side; [onUpdate] gets each part as it arrives. */
  suspend fun load(place: Place, onUpdate: (PlaceExtras) -> Unit): PlaceExtras = coroutineScope {
    cache[place.id]?.let {
      onUpdate(it)
      return@coroutineScope it
    }
    var extras = PlaceExtras(place.id)
    val lock = Any()
    fun publish(change: (PlaceExtras) -> PlaceExtras) {
      synchronized(lock) {
        extras = change(extras)
        onUpdate(extras)
      }
    }
    val photos = async {
      val r = bestEffort { photos(place) }
      publish { it.copy(photos = r ?: emptyList(), photosFailed = r == null) }
    }
    val reviews = async {
      val r = bestEffort { reviews(place) }
      publish { it.copy(reviews = r ?: emptyList(), reviewsFailed = r == null) }
    }
    photos.await()
    reviews.await()
    if (!extras.photosFailed && !extras.reviewsFailed) cache[place.id] = extras
    extras
  }

  private suspend fun <T> bestEffort(block: suspend () -> T): T? =
      try {
        withTimeoutOrNull(9_000) { block() }
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        null
      }

  // ---- Photos -----------------------------------------------------------------------------------

  /** Up to four pictures; throws only when every source failed (offline), not when none exist. */
  suspend fun photos(place: Place): List<PlacePhoto> = coroutineScope {
    val own = async { runCatching { ownPhoto(place) } }
    val street = async { runCatching { streetPhotos(place) } }
    val ownPhoto = own.await()
    val nearby = if (ownPhoto.getOrNull() == null) runCatching { nearbyCommons(place) } else Result.success(emptyList())
    val parts = listOf(ownPhoto.map { listOfNotNull(it) }, street.await(), nearby)
    if (parts.all { it.isFailure }) throw parts.first().exceptionOrNull()!!
    parts.flatMap { it.getOrDefault(emptyList()) }.take(4)
  }

  private suspend fun ownPhoto(place: Place): PlacePhoto? {
    commonsFileFromTags(place.tags)?.let { return commonsPhoto(it, PhotoSource.WIKIMEDIA_OWN) }
    val qid = place.tags["wikidata"]?.takeIf { Regex("^Q\\d+$").matches(it) } ?: return null
    val json = get("https://www.wikidata.org/wiki/Special:EntityData/$qid.json")
    val file = wikidataImage(json, qid) ?: return null
    return commonsPhoto(file, PhotoSource.WIKIMEDIA_OWN)
  }

  private suspend fun nearbyCommons(place: Place): List<PlacePhoto> {
    val url =
        "https://commons.wikimedia.org/w/api.php?action=query&list=geosearch&gsnamespace=6&gslimit=3&gsradius=40" +
            "&gscoord=${place.lat}%7C${place.lon}&format=json&origin=*"
    return commonsGeosearch(get(url)).map { commonsPhoto(it, PhotoSource.WIKIMEDIA_NEARBY) }.take(2)
  }

  private suspend fun streetPhotos(place: Place): List<PlacePhoto> {
    val url = "$panoramaxUrl/search?place_position=${place.lon},${place.lat}&place_distance=3-40&place_fov_tolerance=60&limit=2"
    return panoramax(get(url))
  }

  // ---- Reviews ----------------------------------------------------------------------------------

  suspend fun reviews(place: Place): List<PlaceReview> {
    val sub = mangroveSubject(place)
    val json = get("$mangroveUrl/reviews?sub=${URLEncoder.encode(sub, "UTF-8")}")
    return mangroveReviews(json, place)
  }

  private suspend fun get(url: String): String {
    val request = Request.Builder().url(url).header("User-Agent", USER_AGENT).header("Accept", "application/json").build()
    return http.newCall(request).await { r ->
      if (!r.isSuccessful) throw PlacesException.http(r.code, url)
      r.body.string()
    }
  }

  companion object {
    /** Wikimedia asks automated clients to say who they are. */
    const val USER_AGENT = "Drivr/0.1 (open-source navigation app; https://github.com/Sarcque/drivr)"

    fun commonsThumb(file: String, width: Int = 640): String =
        "https://commons.wikimedia.org/wiki/Special:FilePath/" + enc(file.removePrefix("File:").replace(' ', '_')) + "?width=$width"

    fun commonsPage(file: String): String =
        "https://commons.wikimedia.org/wiki/File:" + enc(file.removePrefix("File:").replace(' ', '_'))

    private fun commonsPhoto(file: String, source: PhotoSource) =
        PlacePhoto(commonsThumb(file), commonsPage(file), source, "Wikimedia Commons")

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    /** "File:Foo.jpg" from `wikimedia_commons`, or from an `image` tag that links to Commons. */
    fun commonsFileFromTags(tags: Map<String, String>): String? {
      tags["wikimedia_commons"]?.takeIf { it.startsWith("File:") }?.let { return it }
      val image = tags["image"] ?: return null
      if (image.startsWith("File:")) return image
      Regex("""commons\.wikimedia\.org/wiki/(File:[^?#]+)""").find(image)?.let {
        return java.net.URLDecoder.decode(it.groupValues[1], "UTF-8").replace('_', ' ')
      }
      Regex("""upload\.wikimedia\.org/wikipedia/commons/(?:thumb/)?[0-9a-f]/[0-9a-f]{2}/([^/?#]+)""").find(image)?.let {
        return "File:" + java.net.URLDecoder.decode(it.groupValues[1], "UTF-8").replace('_', ' ')
      }
      return null
    }

    /** P18 (image) of a Wikidata item, as "File:…". */
    fun wikidataImage(json: String, qid: String): String? {
      val entity = JSONObject(json).optJSONObject("entities")?.optJSONObject(qid) ?: return null
      val p18 = entity.optJSONObject("claims")?.optJSONArray("P18") ?: return null
      if (p18.length() == 0) return null
      val value = p18.getJSONObject(0).optJSONObject("mainsnak")?.optJSONObject("datavalue")?.optString("value")
      return value?.takeIf { it.isNotBlank() }?.let { "File:$it" }
    }

    /** Titles ("File:…") from a Commons geosearch answer, photos only. */
    fun commonsGeosearch(json: String): List<String> {
      val arr = JSONObject(json).optJSONObject("query")?.optJSONArray("geosearch") ?: return emptyList()
      return (0 until arr.length()).map { arr.getJSONObject(it).getString("title") }
          .filter { Regex("""\.(jpe?g|png|webp)$""", RegexOption.IGNORE_CASE).containsMatchIn(it) }
    }

    /** Street-level pictures from a Panoramax STAC search answer. */
    fun panoramax(json: String): List<PlacePhoto> {
      val features = JSONObject(json).optJSONArray("features") ?: return emptyList()
      return (0 until features.length()).mapNotNull { i ->
        val f = features.getJSONObject(i)
        val assets = f.optJSONObject("assets") ?: return@mapNotNull null
        val thumb = (assets.optJSONObject("sd") ?: assets.optJSONObject("thumb"))?.optString("href")?.takeIf { it.isNotBlank() }
            ?: return@mapNotNull null
        val props = f.optJSONObject("properties")
        val date = props?.optString("datetime")?.take(7)?.takeIf { it.length == 7 } // "2024-06"
        val providers = f.optJSONArray("providers")
        val author = if (providers != null && providers.length() > 0) providers.getJSONObject(0).optString("name").takeIf { it.isNotBlank() } else null
        val collection = f.optString("collection")
        val page = "https://api.panoramax.xyz/#focus=pic&pic=${f.optString("id")}"
        PlacePhoto(thumb, page.takeIf { f.has("id") } ?: collection, PhotoSource.STREET,
            listOfNotNull("Panoramax", author, date).joinToString(" · "))
      }
    }

    /** The Mangrove subject for an OSM place, as MapComplete writes it. */
    fun mangroveSubject(place: Place): String =
        "geo:${round6(place.lat)},${round6(place.lon)}?q=${enc(place.name)}&u=30"

    private fun round6(d: Double) = String.format(java.util.Locale.ROOT, "%.6f", d).trimEnd('0').trimEnd('.')

    /** Reviews from a Mangrove answer that are about this place (within 100 m, same name or none). */
    fun mangroveReviews(json: String, place: Place): List<PlaceReview> {
      val arr = JSONObject(json).optJSONArray("reviews") ?: return emptyList()
      return (0 until arr.length()).mapNotNull { i ->
        val payload = arr.getJSONObject(i).optJSONObject("payload") ?: return@mapNotNull null
        val sub = payload.optString("sub")
        val m = Regex("""^geo:(-?[\d.]+),(-?[\d.]+)""").find(sub) ?: return@mapNotNull null
        val d = RouteCorridor.distanceM(LatLng(place.lat, place.lon), LatLng(m.groupValues[1].toDouble(), m.groupValues[2].toDouble()))
        if (d > 100) return@mapNotNull null
        val rating = if (payload.has("rating") && !payload.isNull("rating")) payload.optInt("rating", -1) else -1
        val stars = if (rating in 0..100) ((rating / 25.0).toInt() + 1).coerceIn(1, 5) else null
        val text = payload.optString("opinion").takeIf { it.isNotBlank() && it != "null" }
        if (stars == null && text == null) return@mapNotNull null
        PlaceReview(
            stars = stars,
            text = text,
            at = Instant.ofEpochSecond(payload.optLong("iat")),
            author = payload.optJSONObject("metadata")?.optString("nickname")?.takeIf { it.isNotBlank() },
        )
      }.sortedByDescending { it.at }
    }
  }
}
