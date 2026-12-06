package app.drivr.offline

import kotlin.math.PI
import kotlin.math.asinh
import kotlin.math.floor
import kotlin.math.tan

/**
 * A map area to download: a country or a Dutch province. [outline] (lon, lat pairs) limits the
 * download to tiles that touch the land, so the North Sea and the neighbours aren't fetched; areas
 * without one use their bounding box.
 */
data class RegionDef(
    val id: String,
    /** Shown as is: place names are the same in every app language. */
    val name: String,
    val south: Double,
    val west: Double,
    val north: Double,
    val east: Double,
    val country: String,
    val outline: List<Pair<Double, Double>>? = null,
)

object OfflineRegions {
  /** OpenFreeMap tiles stop at z14; the map draws z15+ from them. */
  const val MAX_ZOOM = 14
  const val MIN_ZOOM = 0

  private val NL_OUTLINE = listOf(
      3.30 to 51.36, 3.30 to 51.62, 3.95 to 52.00, 4.45 to 52.42, 4.65 to 52.98, 4.70 to 53.22,
      5.55 to 53.50, 6.90 to 53.58, 7.24 to 53.26, 7.22 to 52.95, 7.08 to 52.62, 6.72 to 52.47,
      7.08 to 52.38, 6.84 to 51.96, 6.42 to 51.82, 6.24 to 51.46, 6.12 to 51.14, 6.04 to 50.73,
      5.66 to 50.74, 5.62 to 51.22, 5.02 to 51.43, 4.40 to 51.35, 3.30 to 51.36,
  )

  val ALL: List<RegionDef> = listOf(
      RegionDef("nl", "Nederland", 50.73, 3.30, 53.58, 7.24, "nl", NL_OUTLINE),
      RegionDef("nl-gr", "Groningen", 52.84, 6.17, 53.56, 7.23, "nl"),
      RegionDef("nl-fr", "Fryslân", 52.79, 4.83, 53.50, 6.43, "nl"),
      RegionDef("nl-dr", "Drenthe", 52.61, 6.11, 53.21, 7.10, "nl"),
      RegionDef("nl-ov", "Overijssel", 52.15, 5.79, 52.80, 7.08, "nl"),
      RegionDef("nl-fl", "Flevoland", 52.25, 5.10, 52.88, 6.00, "nl"),
      RegionDef("nl-ge", "Gelderland", 51.73, 5.12, 52.52, 6.83, "nl"),
      RegionDef("nl-ut", "Utrecht", 51.86, 4.79, 52.31, 5.63, "nl"),
      RegionDef("nl-nh", "Noord-Holland", 52.16, 4.49, 53.19, 5.33, "nl"),
      RegionDef("nl-zh", "Zuid-Holland", 51.67, 3.84, 52.33, 4.99, "nl"),
      RegionDef("nl-ze", "Zeeland", 51.20, 3.36, 51.79, 4.29, "nl"),
      RegionDef("nl-nb", "Noord-Brabant", 51.21, 4.18, 51.83, 6.05, "nl"),
      RegionDef("nl-li", "Limburg", 50.75, 5.56, 51.78, 6.23, "nl"),
      RegionDef("be", "België / Belgique", 49.49, 2.54, 51.51, 6.41, "be"),
      RegionDef("lu", "Lëtzebuerg", 49.44, 5.73, 50.19, 6.53, "lu"),
  )

  fun byId(id: String) = ALL.firstOrNull { it.id == id }

  /**
   * Average OpenFreeMap tile size per zoom over Dutch land (120 random tiles each, as downloaded,
   * Nov 2026): z11 40 KB, z12 34 KB, z13 28 KB, z14 22 KB. Lower zooms are few.
   */
  private fun avgTileBytes(z: Int): Double =
      when {
        z >= 14 -> 21_800.0
        z == 13 -> 27_900.0
        z == 12 -> 33_900.0
        z == 11 -> 40_200.0
        else -> 60_000.0
      }

  /** Tiles a download fetches, per zoom (only those touching [RegionDef.outline] if it has one). */
  fun tileCount(r: RegionDef, z: Int): Long {
    val (x0, y1) = tileXY(r.south, r.west, z)
    val (x1, y0) = tileXY(r.north, r.east, z)
    val box = (x1 - x0 + 1).toLong() * (y1 - y0 + 1)
    val outline = r.outline ?: return box
    if (box > 400_000) return box
    var n = 0L
    val n2 = (1 shl z).toDouble()
    for (x in x0..x1) for (y in y0..y1) {
      // Tile touches the outline: its centre is inside, or the outline is within half a tile.
      val lon = (x + 0.5) / n2 * 360 - 180
      val lat = Math.toDegrees(kotlin.math.atan(kotlin.math.sinh(PI * (1 - 2 * (y + 0.5) / n2))))
      val half = 180.0 / n2
      if (inside(lon, lat, outline) || nearEdge(lon, lat, outline, half * 1.5)) n++
    }
    return n
  }

  /** Estimated download and storage for the map, bytes. */
  fun estimateBytes(r: RegionDef): Long = (MIN_ZOOM..MAX_ZOOM).sumOf { (tileCount(r, it) * avgTileBytes(it)).toLong() }

  /** z14 tiles: what the search index is built from (and roughly how long it takes). */
  fun searchTiles(r: RegionDef) = tileCount(r, 14)

  fun tileXY(lat: Double, lon: Double, z: Int): Pair<Int, Int> {
    val n = 1 shl z
    val x = floor((lon + 180) / 360 * n).toInt().coerceIn(0, n - 1)
    val y = floor((1 - asinh(tan(Math.toRadians(lat))) / PI) / 2 * n).toInt().coerceIn(0, n - 1)
    return x to y
  }

  internal fun inside(x: Double, y: Double, poly: List<Pair<Double, Double>>): Boolean {
    var c = false
    var j = poly.size - 1
    for (i in poly.indices) {
      val (xi, yi) = poly[i]
      val (xj, yj) = poly[j]
      if ((yi > y) != (yj > y) && x < (xj - xi) * (y - yi) / (yj - yi) + xi) c = !c
      j = i
    }
    return c
  }

  private fun nearEdge(x: Double, y: Double, poly: List<Pair<Double, Double>>, d: Double): Boolean =
      poly.zipWithNext().any { (a, b) ->
        val dx = b.first - a.first; val dy = b.second - a.second
        val l2 = dx * dx + dy * dy
        val t = if (l2 == 0.0) 0.0 else (((x - a.first) * dx + (y - a.second) * dy) / l2).coerceIn(0.0, 1.0)
        val px = a.first + t * dx - x; val py = a.second + t * dy - y
        px * px + py * py < d * d
      }
}
