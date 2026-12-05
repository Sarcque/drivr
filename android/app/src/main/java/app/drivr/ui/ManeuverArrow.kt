package app.drivr.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import com.stadiamaps.ferrostar.core.NavigationUiState
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.pow
import org.maplibre.compose.expressions.dsl.asNumber
import org.maplibre.compose.expressions.dsl.const
import org.maplibre.compose.expressions.dsl.exponential
import org.maplibre.compose.expressions.dsl.feature
import org.maplibre.compose.expressions.dsl.image
import org.maplibre.compose.expressions.dsl.interpolate
import org.maplibre.compose.expressions.dsl.zoom
import org.maplibre.compose.expressions.value.IconPitchAlignment
import org.maplibre.compose.expressions.value.IconRotationAlignment
import org.maplibre.compose.expressions.value.LineCap
import org.maplibre.compose.expressions.value.LineJoin
import org.maplibre.compose.expressions.value.SymbolAnchor
import org.maplibre.compose.layers.LineLayer
import org.maplibre.compose.layers.SymbolLayer
import org.maplibre.compose.sources.GeoJsonData
import org.maplibre.compose.sources.GeoJsonOptions
import org.maplibre.compose.sources.rememberGeoJsonSource
import org.maplibre.compose.util.MaplibreComposable
import uniffi.ferrostar.GeographicCoordinate
import uniffi.ferrostar.ManeuverType

/**
 * The next turn painted on the map like a car navigator does: a white arrow with a dark edge
 * that follows the real road geometry through the junction (in along the road you're on, out
 * along the road you'll take), so it is obvious which exit, which arm of the roundabout or which
 * side street it is.
 *
 * Animated so the eye catches it without it being busy:
 * - When a new turn comes up the arrow *draws itself* from the tail into the junction (0.7 s).
 * - In the last 300 m a soft light runs along it into the new road every couple of seconds.
 */
@Composable
@MaplibreComposable
fun ManeuverArrowLayer(ui: NavigationUiState, zoom: Double) {
  val plan = remember(ui.routeGeometry, ui.remainingSteps?.size) { maneuverArrowPlan(ui) }
  val toTurn = ui.progress?.distanceToNextManeuver
  // Further zoomed out (motorway), a longer arrow so it is still the same size on screen.
  val scale = 2.0.pow((DrivingZoom.CITY_ZOOM - zoom).coerceIn(0.0, 2.0))
  val arrow = plan?.let { maneuverArrowLine(it.route, it.atM, before = 32.0 * scale, after = 24.0 * scale) }

  // Draw-in when a new turn becomes the next one, then the light sweep while close.
  var grow by remember { mutableFloatStateOf(1f) }
  var sweep by remember { mutableStateOf<Float?>(null) }
  val near = toTurn != null && toTurn < 300.0
  LaunchedEffect(plan?.key) {
    if (plan == null) return@LaunchedEffect
    val start = withFrameMillis { it }
    var now = start
    while (now - start < GROW_MS) {
      grow = easeOutCubic(((now - start) / GROW_MS.toFloat()).coerceIn(0f, 1f))
      now = withFrameMillis { it }
    }
    grow = 1f
  }
  LaunchedEffect(plan?.key, near) {
    sweep = null
    if (plan == null || !near) return@LaunchedEffect
    val start = withFrameMillis { it }
    while (true) {
      val t = ((withFrameMillis { it } - start) % SWEEP_PERIOD_MS) / SWEEP_MS.toFloat()
      sweep = if (t <= 1f) t else null
    }
  }

  val shown = arrow?.let { partialLine(it, grow.toDouble()) }?.takeIf { it.size >= 2 }
  val lineJson = shown?.let(::lineFeatureJson) ?: EMPTY_FC
  val headJson = shown?.let { headFeatureJson(it) } ?: EMPTY_FC
  val sweepJson =
      sweep?.let { f -> shown?.let { sweepSegment(it, f.toDouble(), 12.0 * scale) } }?.takeIf { it.size >= 2 }?.let(::lineFeatureJson)
          ?: EMPTY_FC
  val opts = GeoJsonOptions(synchronousUpdate = true)
  val lineSrc = rememberGeoJsonSource(GeoJsonData.JsonString(lineJson), options = opts)
  val headSrc = rememberGeoJsonSource(GeoJsonData.JsonString(headJson), options = opts)
  val sweepSrc = rememberGeoJsonSource(GeoJsonData.JsonString(sweepJson), options = opts)

  LineLayer(
      id = "drivr-turn-arrow-casing",
      source = lineSrc,
      color = const(RouteColors.casing),
      width = interpolate(exponential(1.5f), zoom(), 12 to const(6.dp), 18 to const(30.dp)),
      cap = const(LineCap.Butt),
      join = const(LineJoin.Round),
  )
  // The head under the shaft's fill, so they merge into one shape with one outline.
  SymbolLayer(
      id = "drivr-turn-arrow-head",
      source = headSrc,
      iconImage = image(remember { ArrowHeadPainter() }, size = DpSize(48.dp, 48.dp)),
      iconSize = interpolate(exponential(1.5f), zoom(), 12 to const(0.21f), 18 to const(1.15f)),
      iconAnchor = const(SymbolAnchor.Bottom),
      iconRotate = feature["bearing"].asNumber(const(0f)),
      iconPitchAlignment = const(IconPitchAlignment.Map),
      iconRotationAlignment = const(IconRotationAlignment.Map),
      iconAllowOverlap = const(true),
      iconIgnorePlacement = const(true),
  )
  LineLayer(
      id = "drivr-turn-arrow",
      source = lineSrc,
      color = const(Color.White),
      width = interpolate(exponential(1.5f), zoom(), 12 to const(4.dp), 18 to const(20.dp)),
      cap = const(LineCap.Butt),
      join = const(LineJoin.Round),
  )
  LineLayer(
      id = "drivr-turn-arrow-sweep",
      source = sweepSrc,
      color = const(SweepBlue),
      width = interpolate(exponential(1.5f), zoom(), 12 to const(2.dp), 18 to const(13.dp)),
      cap = const(LineCap.Round),
      join = const(LineJoin.Round),
      blur = const(2.dp),
  )
}

private val SweepBlue = Color(0xFF9CC2FF)
private const val GROW_MS = 700L
private const val SWEEP_MS = 900L
private const val SWEEP_PERIOD_MS = 2400L
private const val EMPTY_FC = """{"type":"FeatureCollection","features":[]}"""

private fun easeOutCubic(t: Float) = 1f - (1f - t).pow(3)

/** The route and where along it the next maneuver is; [key] changes when the next turn does. */
internal class ArrowPlan(val route: List<GeographicCoordinate>, val atM: Double, val key: Any)

/** The next real turn on the route, or null (no route, straight on, arriving). */
internal fun maneuverArrowPlan(ui: NavigationUiState): ArrowPlan? {
  val route = ui.routeGeometry?.takeIf { it.size >= 2 } ?: return null
  val steps = ui.remainingSteps ?: return null
  val next = steps.getOrNull(1) ?: return null
  val content = next.visualInstructions.firstOrNull()?.primaryContent ?: steps[0].visualInstructions.firstOrNull()?.primaryContent
  // The maneuver of the step we're on is shown at its end, i.e. where the next step starts.
  val type = steps[0].visualInstructions.firstOrNull()?.primaryContent?.maneuverType ?: content?.maneuverType
  if (type == ManeuverType.ARRIVE || type == ManeuverType.DEPART) return null
  val at = next.geometry.firstOrNull() ?: return null
  val atM = alongRouteM(route, at, near = ui.location?.coordinates) ?: return null
  return ArrowPlan(route, atM, key = Triple(route.size, at.lat, at.lng))
}

/**
 * Metres along [route] to the point nearest [p]. With [near] (the car), the first match at or
 * after the car's own position wins, so a route that passes the same junction twice picks the
 * coming pass.
 */
internal fun alongRouteM(route: List<GeographicCoordinate>, p: GeographicCoordinate, near: GeographicCoordinate? = null): Double? {
  if (route.size < 2) return null
  val f = Flat(p.lat)
  val from = near?.let { projectOnto(route, it, f).first } ?: 0.0
  var best = Double.MAX_VALUE
  var bestAt: Double? = null
  var cum = 0.0
  for (i in 0 until route.size - 1) {
    val (ax, ay) = f.xy(route[i], p)
    val (bx, by) = f.xy(route[i + 1], p)
    val dx = bx - ax
    val dy = by - ay
    val len = hypot(dx, dy)
    val t = if (len == 0.0) 0.0 else ((-ax * dx - ay * dy) / (len * len)).coerceIn(0.0, 1.0)
    val d = hypot(ax + t * dx, ay + t * dy)
    val s = cum + t * len
    if (s >= from - 5.0 && d < best - 0.01) {
      best = d
      bestAt = s
    }
    cum += len
  }
  return bestAt?.takeIf { best < 30.0 }
}

/** The stretch of [route] from [before] metres before [atM] to [after] metres past it. */
internal fun maneuverArrowLine(route: List<GeographicCoordinate>, atM: Double, before: Double, after: Double): List<GeographicCoordinate> =
    sliceRoute(route, (atM - before).coerceAtLeast(0.0), atM + after)

/** [route] between [fromM] and [toM] metres along it, cut exactly at both ends. */
internal fun sliceRoute(route: List<GeographicCoordinate>, fromM: Double, toM: Double): List<GeographicCoordinate> {
  if (route.size < 2 || toM <= fromM) return emptyList()
  val f = Flat(route[0].lat)
  val out = ArrayList<GeographicCoordinate>()
  var cum = 0.0
  for (i in 0 until route.size - 1) {
    val a = route[i]
    val b = route[i + 1]
    val (bx, by) = f.xy(b, a)
    val len = hypot(bx, by)
    val s0 = cum
    val s1 = cum + len
    cum = s1
    if (s1 < fromM) continue
    if (s0 > toM) break
    if (len == 0.0) continue
    if (out.isEmpty()) out += lerp(a, b, ((fromM - s0) / len).coerceIn(0.0, 1.0))
    if (s1 <= toM) out += b else {
      out += lerp(a, b, ((toM - s0) / len).coerceIn(0.0, 1.0))
      break
    }
  }
  return out
}

/** The first [fraction] (0-1) of [line] by length. */
internal fun partialLine(line: List<GeographicCoordinate>, fraction: Double): List<GeographicCoordinate> {
  if (fraction >= 1.0) return line
  return sliceRoute(line, 0.0, lineLengthM(line) * fraction.coerceAtLeast(0.0))
}

/** A [lengthM] piece of [line] whose head is at [fraction] of the way along it. */
internal fun sweepSegment(line: List<GeographicCoordinate>, fraction: Double, lengthM: Double): List<GeographicCoordinate> {
  val total = lineLengthM(line)
  // Stop short of the tip, so the light never pokes out through the arrowhead.
  val head = total * fraction * 0.92
  return sliceRoute(line, (head - lengthM).coerceAtLeast(0.0), head)
}

internal fun lineLengthM(line: List<GeographicCoordinate>): Double {
  if (line.size < 2) return 0.0
  val f = Flat(line[0].lat)
  var s = 0.0
  for (i in 0 until line.size - 1) {
    val (x, y) = f.xy(line[i + 1], line[i])
    s += hypot(x, y)
  }
  return s
}

/** Compass bearing of the line's last few metres, where the arrowhead points. */
internal fun endBearingDeg(line: List<GeographicCoordinate>): Double {
  val total = lineLengthM(line)
  val from = sliceRoute(line, (total - 4.0).coerceAtLeast(0.0), total).firstOrNull() ?: line[line.size - 2]
  val f = Flat(from.lat)
  val (x, y) = f.xy(line.last(), from)
  return (Math.toDegrees(atan2(x, y)) + 360.0) % 360.0
}

private fun headFeatureJson(line: List<GeographicCoordinate>): String {
  val tip = line.last()
  return """{"type":"FeatureCollection","features":[{"type":"Feature","geometry":{"type":"Point",""" +
      """"coordinates":[${tip.lng},${tip.lat}]},"properties":{"bearing":${endBearingDeg(line)}}}]}"""
}

private fun lineFeatureJson(points: List<GeographicCoordinate>): String {
  val coords = points.joinToString(",") { "[${it.lng},${it.lat}]" }
  return """{"type":"FeatureCollection","features":[{"type":"Feature","geometry":{"type":"LineString","coordinates":[$coords]},"properties":{}}]}"""
}

private fun lerp(a: GeographicCoordinate, b: GeographicCoordinate, t: Double) =
    GeographicCoordinate(a.lat + (b.lat - a.lat) * t, a.lng + (b.lng - a.lng) * t)

/** Nearest point of [route] to [p]: (metres along, distance). */
private fun projectOnto(route: List<GeographicCoordinate>, p: GeographicCoordinate, f: Flat): Pair<Double, Double> {
  var best = Double.MAX_VALUE
  var bestAt = 0.0
  var cum = 0.0
  for (i in 0 until route.size - 1) {
    val (ax, ay) = f.xy(route[i], p)
    val (bx, by) = f.xy(route[i + 1], p)
    val dx = bx - ax
    val dy = by - ay
    val len = hypot(dx, dy)
    val t = if (len == 0.0) 0.0 else ((-ax * dx - ay * dy) / (len * len)).coerceIn(0.0, 1.0)
    val d = hypot(ax + t * dx, ay + t * dy)
    if (d < best) {
      best = d
      bestAt = cum + t * len
    }
    cum += len
  }
  return bestAt to best
}

/** Local flat-earth metres, good for the few hundred metres around a junction. */
private class Flat(lat0: Double) {
  private val kx = 111_320.0 * cos(lat0 * PI / 180.0)

  /** (east, north) metres of [p] from [origin]. */
  fun xy(p: GeographicCoordinate, origin: GeographicCoordinate) = ((p.lng - origin.lng) * kx) to ((p.lat - origin.lat) * 110_540.0)
}

/** The arrowhead: a white triangle with the route's dark edge, pointing up (rotated by bearing). */
internal class ArrowHeadPainter : Painter() {
  override val intrinsicSize: Size = Size.Unspecified

  override fun DrawScope.onDraw() {
    val w = size.width
    val h = size.height
    val head =
        Path().apply {
          moveTo(w * 0.5f, h * 0.06f)
          lineTo(w * 0.94f, h * 0.86f)
          lineTo(w * 0.5f, h * 0.74f)
          lineTo(w * 0.06f, h * 0.86f)
          close()
        }
    drawPath(head, RouteColors.casing, style = Stroke(w * 0.11f, join = StrokeJoin.Round))
    drawPath(head, Color.White)
    // The base runs on into the shaft (same width as its white fill): no seam where they meet.
    drawRect(Color.White, topLeft = androidx.compose.ui.geometry.Offset(w * 0.32f, h * 0.62f), size = Size(w * 0.36f, h * 0.38f))
  }
}
