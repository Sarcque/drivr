package app.drivr.places

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * The driver's own notes on a place: stars, a line of text, photos and when they were there.
 * Kept on the phone only (app storage); nothing is uploaded.
 */
data class PlaceNote(
    val placeId: String,
    val name: String,
    val lat: Double,
    val lon: Double,
    /** 1–5, or 0 for none. */
    val stars: Int = 0,
    val text: String = "",
    /** File names in the app's place-photos folder. */
    val photos: List<String> = emptyList(),
    val updatedAt: Long = 0,
) {
  val isEmpty: Boolean get() = stars == 0 && text.isBlank() && photos.isEmpty()

  fun toJson(): JSONObject =
      JSONObject()
          .put("id", placeId).put("name", name).put("lat", lat).put("lon", lon)
          .put("stars", stars).put("text", text).put("photos", JSONArray(photos)).put("updated", updatedAt)

  companion object {
    fun fromJson(o: JSONObject): PlaceNote? =
        runCatching {
              val photos = o.optJSONArray("photos")
              PlaceNote(
                  placeId = o.getString("id"),
                  name = o.optString("name"),
                  lat = o.getDouble("lat"),
                  lon = o.getDouble("lon"),
                  stars = o.optInt("stars").coerceIn(0, 5),
                  text = o.optString("text"),
                  photos = if (photos == null) emptyList() else (0 until photos.length()).map { photos.getString(it) },
                  updatedAt = o.optLong("updated"),
              )
            }
            .getOrNull()

    fun encodeAll(notes: Collection<PlaceNote>): String = JSONArray(notes.map { it.toJson() }).toString()

    fun decodeAll(s: String?): Map<String, PlaceNote> {
      if (s.isNullOrBlank()) return emptyMap()
      val a = runCatching { JSONArray(s) }.getOrNull() ?: return emptyMap()
      return (0 until a.length()).mapNotNull { fromJson(a.getJSONObject(it)) }.associateBy { it.placeId }
    }

    /** The note for [place]: same OSM id, or the same spot and name (a place found by search). */
    fun find(notes: Map<String, PlaceNote>, place: Place): PlaceNote? =
        notes[place.id]
            ?: notes.values.firstOrNull {
              kotlin.math.abs(it.lat - place.lat) < 0.0004 && kotlin.math.abs(it.lon - place.lon) < 0.0006 &&
                  it.name.equals(place.name, ignoreCase = true)
            }
  }
}

class PlaceNotesStore(private val context: Context) {
  private val prefs = context.getSharedPreferences("drivr_place_notes", Context.MODE_PRIVATE)
  private val _notes = MutableStateFlow(PlaceNote.decodeAll(prefs.getString("notes", null)))
  val notes: StateFlow<Map<String, PlaceNote>> = _notes.asStateFlow()

  val photoDir: File get() = File(context.filesDir, "place-photos").apply { mkdirs() }

  fun noteFor(place: Place): PlaceNote? = PlaceNote.find(_notes.value, place)

  @Synchronized
  fun update(place: Place, change: (PlaceNote) -> PlaceNote) {
    val current = noteFor(place) ?: PlaceNote(place.id, place.name, place.lat, place.lon)
    val next = change(current).copy(updatedAt = System.currentTimeMillis())
    val map = _notes.value.toMutableMap()
    map.remove(current.placeId)
    if (!next.isEmpty) map[next.placeId] = next
    _notes.value = map
    prefs.edit().putString("notes", PlaceNote.encodeAll(map.values)).apply()
  }

  /**
   * Copies a picked picture into app storage, scaled down to at most 1600 px (a phone photo is
   * 5–10 MB; this keeps it under ~400 kB). Returns the file name, or null if it can't be read.
   */
  fun importPhoto(uri: Uri): String? =
      runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= 1600) sample *= 2
            val bmp = context.contentResolver.openInputStream(uri)?.use {
              BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
            } ?: return null
            val name = "p${System.currentTimeMillis()}.jpg"
            File(photoDir, name).outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 85, it) }
            bmp.recycle()
            name
          }
          .getOrNull()

  fun deletePhoto(place: Place, name: String) {
    update(place) { it.copy(photos = it.photos - name) }
    File(photoDir, name).delete()
  }

  fun photoFile(name: String) = File(photoDir, name)
}
