package app.drivr.ui

import java.io.File
import org.junit.Assume.assumeTrue
import org.junit.Test
import uniffi.ferrostar.GeographicCoordinate

/**
 * Writes the turn arrow exactly as [ManeuverArrowLayer] builds it, on a real route through
 * Utrecht, for rendering the map screenshots with MapLibre GL (see the PR). Runs only with
 * DRIVR_ARROW_OUT=/path/file.json.
 */
class MapArrowRenderDump {
  @Test
  fun dump() {
    val out = System.getenv("DRIVR_ARROW_OUT")
    assumeTrue(out != null)
    val pts = org.json.JSONArray(javaClass.getResource("/places/route_utrecht_amersfoort.json")!!.readText())
    val route = (0 until pts.length()).map { val p = pts.getJSONArray(it); GeographicCoordinate(p.getDouble(1), p.getDouble(0)) }
    val turn = route[26]
    val atM = alongRouteM(route, turn)!!
    val arrow = maneuverArrowLine(route, atM, before = 32.0, after = 24.0)
    fun line(l: List<GeographicCoordinate>) = l.joinToString(",", "[", "]") { "[${it.lng},${it.lat}]" }
    val half = partialLine(arrow, 0.55)
    val car = sliceRoute(route, atM - 95.0, atM - 94.0).first()
    File(out!!).writeText(
        """{"route":${line(route)},"arrow":${line(arrow)},"arrowBearing":${endBearingDeg(arrow)},""" +
            """"half":${line(half)},"halfBearing":${endBearingDeg(half)},"sweep":${line(sweepSegment(arrow, 0.55, 12.0))},""" +
            """"car":[${car.lng},${car.lat}],"carBearing":${endBearingDeg(sliceRoute(route, atM - 110.0, atM - 94.0))}}""")
  }
}
