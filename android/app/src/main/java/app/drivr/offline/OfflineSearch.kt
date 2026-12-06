package app.drivr.offline

import app.drivr.places.LatLng
import app.drivr.places.Place
import app.drivr.places.PlaceCategory
import java.text.Normalizer
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sqrt

/**
 * The few SQLite calls the offline search needs, so the same code runs on the phone (Android's
 * SQLite) and in unit tests (sqlite-jdbc). Both have FTS4.
 */
interface Sql : AutoCloseable {
  fun exec(sql: String)
  /** A reusable insert; returns the new rowid. */
  fun prepare(sql: String): (Array<Any?>) -> Long
  fun <T> query(sql: String, args: Array<Any?>, row: (Row) -> T): List<T>
  fun <T> transaction(block: () -> T): T
  /** Streams rows without collecting them (the house table is millions of rows). */
  fun forEach(sql: String, row: (Row) -> Unit) { query(sql, emptyArray(), row) }

  interface Row {
    fun str(i: Int): String?
    fun long(i: Int): Long
    fun dbl(i: Int): Double
    fun blob(i: Int): ByteArray?
  }
}

/** What a search entry is: a town, a street, a named place (POI), or a street + house number. */
enum class EntryKind(val code: Int, val weight: Double) {
  CITY(0, 3.0), TOWN(1, 2.4), VILLAGE(2, 1.9), SUBURB(3, 1.3), STREET(4, 1.2), POI(5, 1.0), ADDRESS(6, 1.1);
  companion object { fun of(code: Int) = entries.firstOrNull { it.code == code } ?: POI }
}

/** Lowercase, no accents, only letters and digits split by single spaces: "Café 't Hoekje" → "cafe t hoekje". */
fun normalizeForSearch(s: String): String {
  val noAccents = Normalizer.normalize(s, Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")
  return noAccents.lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()
}

/** Tile (z/x/y, MVT units) to WGS84. */
internal fun tileToLatLng(z: Int, x: Int, y: Int, extent: Int, px: Int, py: Int): LatLng {
  val n = (1 shl z).toDouble()
  val fx = (x + px.toDouble() / extent) / n
  val fy = (y + py.toDouble() / extent) / n
  val lon = fx * 360.0 - 180.0
  val lat = Math.toDegrees(atan(kotlin.math.sinh(PI * (1 - 2 * fy))))
  return LatLng(lat, lon)
}

/**
 * Builds a region's search index from its OpenMapTiles z14 tiles (the ones the offline map already
 * holds): towns and villages (`place`), named places (`poi`, `aerodrome_label`), street names
 * (`transportation_name`) and house numbers (`housenumber`).
 *
 * The tiles don't say which street a house number belongs to, so each number takes the nearest
 * named street in its tile within [STREET_RADIUS_M]. That is right for nearly every house; a corner
 * house may land on the side street. Each entry gets the nearest town or village as its place name.
 */
class SearchIndexBuilder(private val db: Sql) {
  private data class Locality(val name: String, val lat: Double, val lon: Double, val kind: EntryKind)

  private val localities = ArrayList<Locality>()
  private val localityGrid = HashMap<Long, MutableList<Locality>>()
  private val streetIds = HashMap<String, Long>()
  private val seenPoi = HashSet<String>()
  private val seenNum = HashSet<String>()
  private val sameNear = ArrayList<Pair<String, LatLng>>()
  private var insertName: ((Array<Any?>) -> Long)? = null
  private var insertNum: ((Array<Any?>) -> Long)? = null
  private var insertCell: ((Array<Any?>) -> Long)? = null
  private val seenCell = HashSet<Long>()
  var names = 0L; private set
  var addresses = 0L; private set

  init {
    createSchema(db)
    // Houses while building, one row each; packed per street in [finish].
    db.exec("CREATE TABLE IF NOT EXISTS h(street INTEGER, num TEXT, lat INTEGER, lon INTEGER)")
  }

  /** Pass 1, every tile: towns and villages, so pass 2 can name the place of each street. */
  fun addPlaces(z: Int, x: Int, y: Int, tile: ByteArray) {
    val layer = Mvt.decode(tile, setOf("place")).firstOrNull() ?: return
    for (f in layer.features) {
      val name = f.str("name") ?: continue
      val kind = when (f.str("class")) {
        "city" -> EntryKind.CITY
        "town" -> EntryKind.TOWN
        "village", "hamlet" -> EntryKind.VILLAGE
        "suburb", "quarter", "neighbourhood" -> EntryKind.SUBURB
        else -> continue
      }
      val p = f.parts.firstOrNull() ?: continue
      val ll = tileToLatLng(z, x, y, layer.extent, p[0], p[1])
      // A town is in the next tile's buffer too: same name close by is the same place.
      if (sameNear.any { it.first == "${kind.code}|$name" && approxM(it.second.lat, it.second.lon, ll.lat, ll.lon) < 3000 }) continue
      sameNear += "${kind.code}|$name" to ll
      val loc = Locality(name, ll.lat, ll.lon, kind)
      if (kind != EntryKind.SUBURB) {
        localities += loc
        localityGrid.getOrPut(cell(ll.lat, ll.lon, 10.0)) { ArrayList() } += loc
      }
      db.transaction { addName(kind, name, null, null, ll.lat, ll.lon) }
    }
  }

  /** Pass 2, every tile: streets, house numbers and named places. */
  fun addTile(z: Int, x: Int, y: Int, tile: ByteArray) {
    val layers = Mvt.decode(tile, setOf("transportation_name", "housenumber", "poi", "aerodrome_label")).associateBy { it.name }
    db.transaction {
      val streets = ArrayList<Pair<Long, IntArray>>() // street id, line in tile units
      layers["transportation_name"]?.let { layer ->
        for (f in layer.features) {
          val name = f.str("name") ?: continue
          if (f.str("class") in NOT_STREETS) continue
          val line = f.parts.maxByOrNull { it.size } ?: continue
          val mid = line.size / 4 * 2
          val ll = tileToLatLng(z, x, y, layer.extent, line[mid], line[mid + 1])
          val city = localityNear(ll)
          val key = "${normalizeForSearch(name)}|${city ?: ""}"
          val id = streetIds.getOrPut(key) { addName(EntryKind.STREET, name, f.str("class"), city, ll.lat, ll.lon) }
          f.parts.forEach { part ->
            streets += id to part
            // Which ~200 m cells the street runs through, for "what is here" (reverse lookup).
            var k = 0
            while (k + 1 < part.size) {
              val v = tileToLatLng(z, x, y, layer.extent, part[k], part[k + 1])
              if (seenCell.add(cell(v.lat, v.lon, CELL_PER_DEG) * 31 + id)) insertCell!!(arrayOf(cell(v.lat, v.lon, CELL_PER_DEG), id))
              if (k + 3 < part.size) {
                val w = tileToLatLng(z, x, y, layer.extent, (part[k] + part[k + 2]) / 2, (part[k + 1] + part[k + 3]) / 2)
                if (seenCell.add(cell(w.lat, w.lon, CELL_PER_DEG) * 31 + id)) insertCell!!(arrayOf(cell(w.lat, w.lon, CELL_PER_DEG), id))
              }
              k += 2
            }
          }
        }
      }
      layers["housenumber"]?.let { layer ->
        val unitM = 40_075_016.0 * cos(Math.toRadians(tileToLatLng(z, x, y, 1, 0, 0).lat)) / (1 shl z) / layer.extent
        val maxD2 = (STREET_RADIUS_M / unitM).let { it * it }
        for (f in layer.features) {
          val num = f.str("housenumber")?.lowercase() ?: continue
          for (p in f.parts) {
            var best = -1L
            var bestD = maxD2
            for ((id, line) in streets) {
              val d = distSqToLine(p[0], p[1], line)
              if (d < bestD) { bestD = d; best = id }
            }
            if (best < 0) continue
            val ll = tileToLatLng(z, x, y, layer.extent, p[0], p[1])
            // The same house sits in the buffer of the next tile too.
            if (!seenNum.add("$best|$num|${(ll.lat * 4000).toInt()}|${(ll.lon * 2500).toInt()}")) continue
            insertNum!!(arrayOf(best, num, e5(ll.lat), e5(ll.lon)))
            addresses++
          }
        }
      }
      for (layerName in listOf("poi", "aerodrome_label")) {
        val layer = layers[layerName] ?: continue
        for (f in layer.features) {
          val name = f.str("name") ?: continue
          val p = f.parts.firstOrNull() ?: continue
          val ll = tileToLatLng(z, x, y, layer.extent, p[0], p[1])
          val sub = if (layerName == "aerodrome_label") "aerodrome" else (f.str("subclass") ?: f.str("class"))
          if (!seenPoi.add("${normalizeForSearch(name)}|$sub|${(ll.lat * 2000).toInt()}|${(ll.lon * 2000).toInt()}")) continue
          addName(EntryKind.POI, name, sub, localityNear(ll), ll.lat, ll.lon)
        }
      }
    }
  }

  fun finish(meta: Map<String, String>) {
    // Pack each street's houses into one blob (~8 bytes a house instead of ~45 for indexed rows):
    // the whole Netherlands has ~9 million house numbers.
    db.transaction {
      val put = db.prepare("INSERT OR REPLACE INTO houses(street, data) VALUES(?, ?)")
      var street = -1L
      var refLat = 0
      var refLon = 0
      val buf = HouseBlob.Writer()
      fun flush() { if (street >= 0) put(arrayOf(street, buf.bytes())) }
      db.forEach("SELECT h.street, h.num, h.lat, h.lon, n.lat, n.lon FROM h JOIN names n ON n.id = h.street ORDER BY h.street") { r ->
        val s = r.long(0)
        if (s != street) {
          flush()
          street = s
          refLat = e5(r.dbl(4)); refLon = e5(r.dbl(5))
          buf.reset()
        }
        buf.add(r.str(1)!!, r.long(2).toInt() - refLat, r.long(3).toInt() - refLon)
      }
      flush()
      db.exec("DROP TABLE h")
    }
    db.transaction {
      db.exec("INSERT INTO names_fts(names_fts) VALUES('optimize')")
      val put = db.prepare("INSERT OR REPLACE INTO meta(k, v) VALUES(?, ?)")
      (meta + mapOf("names" to names.toString(), "addresses" to addresses.toString(), "complete" to "1")).forEach { (k, v) -> put(arrayOf(k, v)) }
    }
  }

  private fun addName(kind: EntryKind, name: String, sub: String?, city: String?, lat: Double, lon: Double): Long {
    val ins = insertName ?: db.prepare("INSERT INTO names(kind, name, sub, city, lat, lon) VALUES(?, ?, ?, ?, ?, ?)").also { insertName = it }
    if (insertNum == null) insertNum = db.prepare("INSERT INTO h(street, num, lat, lon) VALUES(?, ?, ?, ?)")
    if (insertCell == null) insertCell = db.prepare("INSERT OR IGNORE INTO street_cells(cell, street) VALUES(?, ?)")
    val id = ins(arrayOf(kind.code.toLong(), name, sub, city, lat, lon))
    names++
    ftsInsert(id, name, city)
    return id
  }

  private var insertFts: ((Array<Any?>) -> Long)? = null
  private fun ftsInsert(id: Long, name: String, city: String?) {
    val ins = insertFts ?: db.prepare("INSERT INTO names_fts(docid, name, city) VALUES(?, ?, ?)").also { insertFts = it }
    ins(arrayOf(id, normalizeForSearch(name), city?.let(::normalizeForSearch) ?: ""))
  }

  /** Nearest town/village, a city counting from further away than a village. */
  private fun localityNear(at: LatLng): String? {
    val c = cell(at.lat, at.lon, 10.0)
    var best: Locality? = null
    var bestScore = Double.MAX_VALUE
    for (dy in -1..1) for (dx in -1..1) {
      for (l in localityGrid[c + dy * 100_000L + dx] ?: continue) {
        val score = approxM(at.lat, at.lon, l.lat, l.lon) / l.kind.weight
        if (score < bestScore) { bestScore = score; best = l }
      }
    }
    return best?.name
  }

  companion object {
    const val STREET_RADIUS_M = 70.0
    /** Cells for the reverse lookup: 0.002° (~220 m north-south). */
    const val CELL_PER_DEG = 500.0
    private val NOT_STREETS = setOf("rail", "transit", "ferry", "path", "track", "bridleway", "aerialway", "busway")

    fun createSchema(db: Sql) {
      db.exec("CREATE TABLE IF NOT EXISTS meta(k TEXT PRIMARY KEY, v TEXT)")
      db.exec("CREATE TABLE IF NOT EXISTS names(id INTEGER PRIMARY KEY, kind INTEGER, name TEXT, sub TEXT, city TEXT, lat REAL, lon REAL)")
      db.exec("CREATE VIRTUAL TABLE IF NOT EXISTS names_fts USING fts4(name, city)")
      db.exec("CREATE TABLE IF NOT EXISTS houses(street INTEGER PRIMARY KEY, data BLOB)")
      db.exec("CREATE TABLE IF NOT EXISTS street_cells(cell INTEGER, street INTEGER, PRIMARY KEY(cell, street)) WITHOUT ROWID")
    }

    internal fun e5(deg: Double): Int = Math.round(deg * 1e5).toInt()

    fun cell(lat: Double, lon: Double, perDeg: Double): Long =
        kotlin.math.floor(lat * perDeg).toLong() * 100_000L + kotlin.math.floor(lon * perDeg).toLong()

    internal fun approxM(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
      val dy = (lat2 - lat1) * 111_320.0
      val dx = (lon2 - lon1) * 111_320.0 * cos(Math.toRadians((lat1 + lat2) / 2))
      return sqrt(dx * dx + dy * dy)
    }

    private fun distSqToLine(px: Int, py: Int, line: IntArray): Double {
      var best = Double.MAX_VALUE
      if (line.size == 2) return sq(px - line[0].toDouble()) + sq(py - line[1].toDouble())
      var i = 0
      while (i + 3 < line.size) {
        val ax = line[i].toDouble(); val ay = line[i + 1].toDouble()
        val bx = line[i + 2].toDouble(); val by = line[i + 3].toDouble()
        val dx = bx - ax; val dy = by - ay
        val len2 = dx * dx + dy * dy
        val t = if (len2 == 0.0) 0.0 else (((px - ax) * dx + (py - ay) * dy) / len2).coerceIn(0.0, 1.0)
        val d = sq(px - (ax + t * dx)) + sq(py - (ay + t * dy))
        if (d < best) best = d
        i += 2
      }
      return best
    }

    private fun sq(v: Double) = v * v
  }
}

/** Search over one or more region indexes (each its own SQLite file). */
class OfflineSearch(private val indexes: () -> List<Sql>) {
  val available: Boolean get() = indexes().isNotEmpty()

  /**
   * "Stationsplein 12 Baarn", "albert heijn baarn", "Soest": every word must start a word of the
   * name or its town. A trailing number (12, 12a) looks up that house on the street found.
   */
  fun search(query: String, near: LatLng?, limit: Int = 15): List<Place> {
    val norm = normalizeForSearch(query)
    if (norm.isEmpty()) return emptyList()
    val words = norm.split(' ')
    val numIdx = words.indexOfLast { HOUSE_NUMBER.matches(it) }
    val number = if (numIdx > 0) words[numIdx] else null
    val textWords = if (number != null) words.filterIndexed { i, _ -> i != numIdx } else words
    if (textWords.isEmpty()) return emptyList()
    val match = textWords.joinToString(" ") { "${it.replace("\"", "")}*" }
    val out = ArrayList<Scored>()
    for (db in indexes()) {
      val hits = db.query(
          "SELECT n.id, n.kind, n.name, n.sub, n.city, n.lat, n.lon FROM names_fts f JOIN names n ON n.id = f.docid WHERE names_fts MATCH ? LIMIT 400",
          arrayOf(match)) { r -> Hit(r.long(0), EntryKind.of(r.long(1).toInt()), r.str(2)!!, r.str(3), r.str(4), r.dbl(5), r.dbl(6)) }
      for (h in hits) {
        val base = score(h, textWords, near)
        if (number != null && h.kind == EntryKind.STREET) {
          val house = houses(db, h.id, h.lat, h.lon).firstOrNull { it.num == number }
          if (house != null) {
            out += Scored(base + 3.0, Place("offline/addr/${h.id}/${house.num}", "${h.name} ${house.num.uppercase()}", null, house.lat, house.lon, address = h.city))
            continue
          }
        }
        out += Scored(base, h.toPlace())
      }
    }
    // The same town or street from two tiles (or two regions) is one result.
    val kept = ArrayList<Place>()
    for (c in out.sortedByDescending { it.score }) {
      val p = c.place
      if (kept.none { it.name == p.name && it.address == p.address && SearchIndexBuilder.approxM(it.lat, it.lon, p.lat, p.lon) < 1500 }) kept += p
      if (kept.size == limit) break
    }
    return kept
  }

  /** The house (street + number) nearest to [at] within ~60 m, else null. */
  fun reverse(at: LatLng): Place? {
    var best: Place? = null
    var bestD = 60.0
    val c = SearchIndexBuilder.cell(at.lat, at.lon, SearchIndexBuilder.CELL_PER_DEG)
    val cells = (-1..1).flatMap { dy -> (-1..1).map { dx -> c + dy * 100_000L + dx } }
    for (db in indexes()) {
      val streets = db.query(
          "SELECT DISTINCT n.id, n.name, n.city, n.lat, n.lon FROM street_cells c JOIN names n ON n.id = c.street WHERE c.cell IN (${cells.joinToString(",")})",
          emptyArray()) { r -> Hit(r.long(0), EntryKind.STREET, r.str(1)!!, null, r.str(2), r.dbl(3), r.dbl(4)) }
      for (st in streets) {
        for (hs in houses(db, st.id, st.lat, st.lon)) {
          val d = SearchIndexBuilder.approxM(at.lat, at.lon, hs.lat, hs.lon)
          if (d < bestD) {
            bestD = d
            best = Place("offline/addr/${st.id}/${hs.num}", "${st.name} ${hs.num.uppercase()}", null, hs.lat, hs.lon, address = st.city)
          }
        }
      }
    }
    return best
  }

  private fun houses(db: Sql, street: Long, lat: Double, lon: Double): List<HouseBlob.House> {
    val data = db.query("SELECT data FROM houses WHERE street = ?", arrayOf(street)) { it.blob(0) }.firstOrNull() ?: return emptyList()
    return HouseBlob.read(data, SearchIndexBuilder.e5(lat), SearchIndexBuilder.e5(lon))
  }

  private data class Hit(val id: Long, val kind: EntryKind, val name: String, val sub: String?, val city: String?, val lat: Double, val lon: Double) {
    fun toPlace(): Place {
      val tags = sub?.let(::tagsFor) ?: emptyMap()
      return Place("offline/${kind.name.lowercase()}/$id", name, if (kind == EntryKind.POI) PlaceCategory.fromTags(tags) else null, lat, lon, tags,
          address = city?.takeIf { it != name })
    }
  }

  private class Scored(val score: Double, val place: Place)

  private fun score(h: Hit, words: List<String>, near: LatLng?): Double {
    val name = normalizeForSearch(h.name)
    val q = words.joinToString(" ")
    var s = ln(h.kind.weight + 1) * 2
    if (name == q) s += 4.0 else if (name.startsWith(q)) s += 2.5
    else if (words.all { w -> name.split(' ').any { it.startsWith(w) } }) s += 1.5
    if (near != null) {
      val km = SearchIndexBuilder.approxM(near.lat, near.lon, h.lat, h.lon) / 1000
      s += 3.0 * exp(-km / 15.0) - ln(1 + km / 50.0)
    }
    return s
  }

  companion object {
    private val HOUSE_NUMBER = Regex("^\\d{1,5}[a-z]?$")

    /** OpenMapTiles poi subclass (the OSM value) back to an OSM tag for [PlaceCategory]. */
    fun tagsFor(sub: String): Map<String, String> =
        when (sub) {
          "supermarket", "convenience", "bakery", "mall", "department_store", "chemist", "doityourself", "hardware", "electronics" -> mapOf("shop" to sub)
          "services", "rest_area" -> mapOf("highway" to sub)
          else -> mapOf("amenity" to sub)
        }
  }
}

/** A street's houses packed as (number, offset from the street's point in 1e-5°) varints. */
object HouseBlob {
  data class House(val num: String, val lat: Double, val lon: Double)

  class Writer {
    private val out = java.io.ByteArrayOutputStream()
    fun reset() = out.reset()
    fun bytes(): ByteArray = out.toByteArray()
    fun add(num: String, dLat: Int, dLon: Int) {
      val b = num.toByteArray(Charsets.UTF_8)
      varint(b.size); out.write(b); varint(zig(dLat)); varint(zig(dLon))
    }
    private fun zig(v: Int) = (v shl 1) xor (v shr 31)
    private fun varint(v0: Int) {
      var v = v0
      while (v and 0x7f.inv() != 0) { out.write((v and 0x7f) or 0x80); v = v ushr 7 }
      out.write(v)
    }
  }

  fun read(data: ByteArray, refLat: Int, refLon: Int): List<House> {
    val out = ArrayList<House>()
    var p = 0
    fun varint(): Int {
      var r = 0; var shift = 0
      while (true) { val b = data[p++].toInt(); r = r or ((b and 0x7f) shl shift); if (b and 0x80 == 0) return r; shift += 7 }
    }
    while (p < data.size) {
      val len = varint()
      val num = String(data, p, len, Charsets.UTF_8); p += len
      val dLat = varint().let { (it ushr 1) xor -(it and 1) }
      val dLon = varint().let { (it ushr 1) xor -(it and 1) }
      out += House(num, (refLat + dLat) / 1e5, (refLon + dLon) / 1e5)
    }
    return out
  }
}
