package app.drivr.ui

import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import app.drivr.i18n.L10n
import app.drivr.R
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.drivr.PlacesState
import app.drivr.places.FuelPrices
import app.drivr.places.Place
import app.drivr.places.PlaceCategory
import app.drivr.places.PlaceResult
import java.util.Locale
import kotlin.math.roundToInt
import org.maplibre.compose.expressions.dsl.const
import org.maplibre.compose.expressions.dsl.exponential
import org.maplibre.compose.expressions.dsl.feature
import org.maplibre.compose.expressions.dsl.interpolate
import org.maplibre.compose.expressions.dsl.zoom
import org.maplibre.compose.expressions.dsl.offset
import org.maplibre.compose.expressions.value.SymbolAnchor
import androidx.compose.ui.unit.em
import org.maplibre.compose.layers.CircleLayer
import org.maplibre.compose.layers.SymbolLayer
import org.maplibre.compose.sources.GeoJsonData
import org.maplibre.compose.sources.rememberGeoJsonSource
import org.maplibre.compose.util.MaplibreComposable

// ---- Category look ------------------------------------------------------------------------------

fun PlaceCategory.color(): Color =
    when (this) {
      PlaceCategory.FUEL -> Color(0xFFE0782F)
      PlaceCategory.CHARGING -> Color(0xFF22A06B)
      PlaceCategory.FOOD -> Color(0xFFD9473F)
      PlaceCategory.COFFEE -> Color(0xFF9B6A4C)
      PlaceCategory.GROCERIES -> Color(0xFF6C5CE7)
      PlaceCategory.SHOPS -> Color(0xFFC2457F)
      PlaceCategory.PARKING -> Color(0xFF2F6FDB)
      PlaceCategory.REST -> Color(0xFF4E7D8C)
    }

/** Small line icons drawn on a 24-unit grid, so there is no icon-font dependency. */
@Composable
fun PlaceIcon(category: PlaceCategory?, size: Dp = 36.dp, modifier: Modifier = Modifier) {
  val bg = category?.color() ?: Drivr.inactive
  Box(modifier.size(size).clip(CircleShape).background(bg), contentAlignment = Alignment.Center) {
    Canvas(Modifier.size(size * 0.62f)) { drawGlyph(category) }
  }
}

private fun DrawScope.drawGlyph(category: PlaceCategory?) {
  val u = this.size.width / 24f
  val stroke = Stroke(width = 2f * u, cap = StrokeCap.Round, join = StrokeJoin.Round)
  val w = Color.White
  fun path(block: Path.() -> Unit) = Path().apply(block)
  fun p(x: Float, y: Float) = Offset(x * u, y * u)
  when (category) {
    PlaceCategory.FUEL -> {
      drawRoundRect(w, p(4f, 3f), Size(10f * u, 18f * u), androidx.compose.ui.geometry.CornerRadius(2f * u))
      drawRect(category.color(), p(6f, 5.5f), Size(6f * u, 5f * u))
      drawPath(
          path {
            moveTo(14f * u, 8f * u); lineTo(17.5f * u, 8f * u); lineTo(19f * u, 10f * u)
            lineTo(19f * u, 17f * u); quadraticTo(19f * u, 19f * u, 17.5f * u, 19f * u)
            quadraticTo(16f * u, 19f * u, 16f * u, 17f * u); lineTo(16f * u, 13f * u); lineTo(14f * u, 13f * u)
          },
          w, style = stroke)
    }
    PlaceCategory.CHARGING ->
        drawPath(
            path {
              moveTo(13.5f * u, 2f * u); lineTo(5f * u, 13.5f * u); lineTo(11f * u, 13.5f * u)
              lineTo(10f * u, 22f * u); lineTo(19f * u, 10f * u); lineTo(13f * u, 10f * u); close()
            },
            w)
    PlaceCategory.FOOD -> {
      // Fork
      drawLine(w, p(7f, 3f), p(7f, 21f), 2f * u, StrokeCap.Round)
      drawPath(path { moveTo(4f * u, 3f * u); lineTo(4f * u, 8f * u); quadraticTo(4f * u, 11f * u, 7f * u, 11f * u); quadraticTo(10f * u, 11f * u, 10f * u, 8f * u); lineTo(10f * u, 3f * u) }, w, style = stroke)
      // Knife
      drawPath(path { moveTo(17f * u, 21f * u); lineTo(17f * u, 3f * u); quadraticTo(13.5f * u, 6f * u, 14f * u, 13f * u); lineTo(17f * u, 13f * u) }, w, style = stroke)
    }
    PlaceCategory.COFFEE -> {
      drawPath(path { moveTo(4f * u, 9f * u); lineTo(16f * u, 9f * u); lineTo(15f * u, 17f * u); quadraticTo(14.5f * u, 20f * u, 11.5f * u, 20f * u); lineTo(8.5f * u, 20f * u); quadraticTo(5.5f * u, 20f * u, 5f * u, 17f * u); close() }, w)
      drawArc(w, -90f, 180f, false, p(13.5f, 10f), Size(6f * u, 6f * u), style = stroke)
      drawLine(w, p(8f, 3f), p(8f, 6f), 1.6f * u, StrokeCap.Round)
      drawLine(w, p(12f, 3f), p(12f, 6f), 1.6f * u, StrokeCap.Round)
    }
    PlaceCategory.GROCERIES -> {
      drawPath(path { moveTo(2.5f * u, 4f * u); lineTo(5.5f * u, 4f * u); lineTo(8f * u, 15f * u); lineTo(18.5f * u, 15f * u); lineTo(20.5f * u, 7.5f * u); lineTo(6.5f * u, 7.5f * u) }, w, style = stroke)
      drawCircle(w, 1.8f * u, p(9f, 19.5f))
      drawCircle(w, 1.8f * u, p(17.5f, 19.5f))
    }
    PlaceCategory.SHOPS -> {
      drawRoundRect(w, p(4f, 8f), Size(16f * u, 13f * u), androidx.compose.ui.geometry.CornerRadius(1.5f * u))
      drawArc(w, 180f, 180f, false, p(8f, 3f), Size(8f * u, 10f * u), style = stroke)
    }
    PlaceCategory.PARKING ->
        drawPath(
            path { moveTo(8f * u, 20f * u); lineTo(8f * u, 4f * u); lineTo(13f * u, 4f * u); quadraticTo(18f * u, 4f * u, 18f * u, 9f * u); quadraticTo(18f * u, 14f * u, 13f * u, 14f * u); lineTo(8f * u, 14f * u) },
            w, style = Stroke(width = 3f * u, cap = StrokeCap.Round, join = StrokeJoin.Round))
    PlaceCategory.REST -> {
      // A tree and a bench: the Dutch "verzorgingsplaats" sign.
      drawCircle(w, 5f * u, p(8f, 8f))
      drawLine(w, p(8f, 12f), p(8f, 21f), 2f * u, StrokeCap.Round)
      drawLine(w, p(12f, 15f), p(21f, 15f), 2f * u, StrokeCap.Round)
      drawLine(w, p(13.5f, 15f), p(13.5f, 20f), 2f * u, StrokeCap.Round)
      drawLine(w, p(19.5f, 15f), p(19.5f, 20f), 2f * u, StrokeCap.Round)
    }
    null -> drawCircle(w, 4f * u, p(12f, 12f))
  }
}

// ---- Search bar and category chips --------------------------------------------------------------

@Composable
fun PlacesSearchBar(
    query: String,
    onQuery: (String) -> Unit,
    modifier: Modifier = Modifier,
    onFocus: () -> Unit = {},
) {
  Row(
      modifier
          .fillMaxWidth()
          .clip(RoundedCornerShape(26.dp))
          .background(Drivr.card)
          .padding(horizontal = 18.dp, vertical = 14.dp),
      verticalAlignment = Alignment.CenterVertically,
  ) {
    SearchGlyph(Drivr.textMuted, Modifier.size(18.dp))
    Spacer(Modifier.width(12.dp))
    Box(Modifier.weight(1f)) {
      if (query.isEmpty()) Text(stringResource(R.string.places_where_to), color = Drivr.textMuted, fontSize = 17.sp)
      BasicTextField(
          value = query,
          onValueChange = {
            onFocus()
            onQuery(it)
          },
          singleLine = true,
          textStyle = TextStyle(color = Drivr.text, fontSize = 17.sp),
          cursorBrush = SolidColor(Drivr.accent),
          modifier = Modifier.fillMaxWidth(),
      )
    }
  }
}

@Composable
fun CategoryChips(
    selected: PlaceCategory?,
    onSelect: (PlaceCategory) -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
  var more by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
  val shown = if (more || (selected != null && selected !in MainCategories)) PlaceCategory.entries else MainCategories
  Row(
      modifier.horizontalScroll(rememberScrollState()),
      horizontalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    shown.forEach { c ->
      val on = c == selected
      Row(
          Modifier.clip(RoundedCornerShape(20.dp))
              .background(if (on) c.color() else if (compact) Drivr.cardBand else Drivr.card)
              .clickable { onSelect(c) }
              .padding(start = 6.dp, end = 12.dp, top = 5.dp, bottom = 5.dp),
          verticalAlignment = Alignment.CenterVertically,
      ) {
        PlaceIcon(c, size = 22.dp)
        Spacer(Modifier.width(7.dp))
        Text(c.label, color = Drivr.text, fontSize = 14.sp, fontWeight = FontWeight.Medium)
      }
    }
    if (shown.size < PlaceCategory.entries.size) {
      Text(
          stringResource(R.string.places_more),
          color = Drivr.text,
          fontSize = 14.sp,
          fontWeight = FontWeight.Medium,
          modifier = Modifier.clip(RoundedCornerShape(20.dp)).background(if (compact) Drivr.cardBand else Drivr.card)
              .clickable { more = true }.padding(horizontal = 14.dp, vertical = 7.dp),
      )
    }
  }
}

// ---- Results list -------------------------------------------------------------------------------

/** The four categories drivers want most; the rest sit behind "More". */
val MainCategories = listOf(PlaceCategory.FUEL, PlaceCategory.CHARGING, PlaceCategory.FOOD, PlaceCategory.GROCERIES)

/**
 * Bottom sheet with places. Shows the first close results as soon as they arrive, then refines
 * them with places along the route (in driving order) while a small line says so.
 */
@Composable
fun PlacesSheet(
    state: PlacesState,
    onSelectCategory: (PlaceCategory) -> Unit,
    onSelect: (PlaceResult) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    priceCountry: String? = null,
    maxListHeight: Dp = 360.dp,
    onRetry: () -> Unit = {},
    /** While driving: one tap adds the place as a stop (no detail card in between). */
    onAdd: ((PlaceResult) -> Unit)? = null,
    /** While driving: take a stop off the trip. */
    onRemoveStop: ((Place) -> Unit)? = null,
    /** Open-now state of a result (from OSM opening_hours, ETA-aware); null = no hours known. */
    openFor: (PlaceResult) -> OpenInfo? = { openInfo(it.place, java.time.LocalDateTime.now(), null) },
) {
  Column(
      modifier
          .fillMaxWidth()
          .clip(RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp))
          .background(Drivr.card)
          .padding(top = 8.dp, bottom = 8.dp)
  ) {
    Box(Modifier.align(Alignment.CenterHorizontally).size(width = 36.dp, height = 4.dp).clip(CircleShape).background(Drivr.inactive))
    Row(Modifier.padding(start = 20.dp, end = 12.dp, top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
      Column(Modifier.weight(1f)) {
        Text(sheetTitle(state), color = Drivr.text, fontSize = 19.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        StatusLine(state)
      }
      CloseButton(onClose)
    }
    val driving = state.alongRoute && onAdd != null
    if (driving && state.category == null && state.query.isBlank()) {
      // While driving: big tiles instead of small chips, and the trip's stops with a big Remove.
      StopCategoryGrid(onSelectCategory, Modifier.padding(horizontal = 16.dp, vertical = 10.dp))
      if (state.stops.isNotEmpty() && onRemoveStop != null) StopsList(state.stops, onRemoveStop)
      return@Column
    }
    if (state.query.isBlank()) {
      CategoryChips(state.category, onSelectCategory, Modifier.padding(start = 16.dp, top = 10.dp, bottom = 8.dp), compact = true)
    }
    when {
      state.loading -> Message(stringResource(R.string.places_looking), spinner = true)
      state.error != null -> ErrorMessage(state.error, onRetry)
      state.results.isEmpty() && state.refining -> Message(stringResource(R.string.places_checking_ahead), spinner = true)
      state.results.isEmpty() && (state.category != null || state.query.isNotBlank()) ->
          Message(stringResource(if (state.alongRoute) R.string.places_none_route else R.string.places_none_nearby))
      state.results.isEmpty() -> {}
      else ->
          LazyColumn(Modifier.heightIn(max = maxListHeight)) {
            itemsIndexed(state.results, key = { _, r -> r.place.id }) { i, r ->
              PlaceRow(
                  r, onClick = { onSelect(r) },
                  open = openFor(r),
                  number = if (state.numbered) i + 1 else null,
                  onAdd = if (driving) ({ onAdd(r) }) else null,
              )
            }
            if (state.category == PlaceCategory.FUEL && priceCountry == null && !state.refining) {
              item { PriceCoverageNote(Modifier.padding(horizontal = 20.dp, vertical = 10.dp)) }
            }
          }
    }
  }
}

@Composable
private fun StatusLine(s: PlacesState) {
  Row(verticalAlignment = Alignment.CenterVertically) {
    if (s.refining && s.results.isNotEmpty()) {
      CircularProgressIndicator(Modifier.size(11.dp), color = Drivr.textMuted, strokeWidth = 1.5.dp)
      Spacer(Modifier.width(6.dp))
    }
    val text =
        when {
          s.loading -> stringResource(R.string.places_searching)
          s.refining && s.results.isNotEmpty() -> pluralStringResource(R.plurals.places_close_by_checking, s.results.size, s.results.size)
          s.note != null -> s.note
          s.results.isEmpty() -> if (s.category == null && s.query.isBlank()) stringResource(R.string.places_pick) else ""
          s.alongRoute && s.category != null -> pluralStringResource(R.plurals.places_on_route, s.results.size, s.results.size)
          else -> pluralStringResource(R.plurals.places_nearby, s.results.size, s.results.size)
        }
    Text(text, color = if (s.note != null && !s.refining) Drivr.hint else Drivr.textMuted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
  }
}

private fun sheetTitle(s: PlacesState): String =
    when {
      s.category != null -> s.category.label
      s.query.isNotBlank() -> s.query.trim()
      else -> L10n.s(if (s.alongRoute) R.string.places_add_stop_title else R.string.places_find)
    }

@Composable
private fun CloseButton(onClick: () -> Unit) {
  Box(
      Modifier.size(36.dp).clip(CircleShape).background(Drivr.cardBand).clickable(onClick = onClick),
      contentAlignment = Alignment.Center,
  ) {
    Canvas(Modifier.size(12.dp)) {
      drawLine(Drivr.textMuted, Offset.Zero, Offset(size.width, size.height), 2.dp.toPx(), StrokeCap.Round)
      drawLine(Drivr.textMuted, Offset(size.width, 0f), Offset(0f, size.height), 2.dp.toPx(), StrokeCap.Round)
    }
  }
}

@Composable
private fun Message(text: String, spinner: Boolean = false) {
  Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 22.dp), verticalAlignment = Alignment.CenterVertically) {
    if (spinner) {
      CircularProgressIndicator(Modifier.size(18.dp), color = Drivr.accent, strokeWidth = 2.dp)
      Spacer(Modifier.width(12.dp))
    }
    Text(text, color = Drivr.textMuted, fontSize = 15.sp)
  }
}

@Composable
private fun ErrorMessage(text: String, onRetry: () -> Unit) {
  Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp)) {
    Text(text, color = Drivr.textMuted, fontSize = 15.sp)
    Spacer(Modifier.height(10.dp))
    Text(
        stringResource(R.string.action_try_again),
        color = Drivr.accent,
        fontSize = 15.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.clip(RoundedCornerShape(10.dp)).background(Drivr.cardBand).clickable(onClick = onRetry)
            .padding(horizontal = 16.dp, vertical = 10.dp),
    )
  }
}

/**
 * One place: name, one line of the facts that matter, and how far. While driving it carries its
 * number (what to say to pick it by voice) and a big Add button that makes it a stop in one tap.
 */
@Composable
fun PlaceRow(
    r: PlaceResult,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    number: Int? = null,
    onAdd: (() -> Unit)? = null,
    open: OpenInfo? = null,
) {
  val p = r.place
  Row(
      modifier.fillMaxWidth().heightIn(min = if (onAdd != null) 76.dp else 0.dp).clickable(onClick = onClick)
          .padding(start = 20.dp, end = if (onAdd != null) 12.dp else 20.dp, top = 11.dp, bottom = 11.dp),
      verticalAlignment = Alignment.CenterVertically,
  ) {
    if (number != null) {
      Box(Modifier.size(30.dp).clip(CircleShape).background(Drivr.cardBand), contentAlignment = Alignment.Center) {
        Text("$number", color = Drivr.text, fontSize = 16.sp, fontWeight = FontWeight.Bold)
      }
      Spacer(Modifier.width(10.dp))
    }
    PlaceIcon(p.category, size = 34.dp)
    Spacer(Modifier.width(14.dp))
    Column(Modifier.weight(1f)) {
      Text(p.name, color = Drivr.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
      val line = facts(p).take(2) + listOfNotNull(stringResource(R.string.open_24_7).takeIf { p.is24h && open == null })
      if (line.isNotEmpty() || open != null) {
        // Open/closed first, in its colour (the arrival warning wins: that's what matters on the way).
        val status = open?.let { o -> if (o.closedOnArrival) stringResource(R.string.arrival_closed_short) to o.arrivalColor else o.text to o.color }
        Text(
            androidx.compose.ui.text.buildAnnotatedString {
              if (status != null) {
                pushStyle(androidx.compose.ui.text.SpanStyle(color = status.second, fontWeight = FontWeight.Medium))
                append(status.first)
                pop()
                if (line.isNotEmpty()) append(" · ")
              }
              append(line.joinToString(" · "))
            },
            color = Drivr.textMuted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
      }
    }
    Spacer(Modifier.width(10.dp))
    Column(horizontalAlignment = Alignment.End) {
      val price = r.prices?.let { cheapest(it) }
      if (price != null) {
        Text(formatPrice(price.second), color = Drivr.text, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        Text(price.first, color = Drivr.textMuted, fontSize = 12.sp)
      } else if (r.alongRouteM != null) {
        Text(formatDistance(r.alongRouteM), color = Drivr.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        r.detourS?.let { Text(detourText(it, estimate = true), color = Drivr.textMuted, fontSize = 12.sp) }
      } else {
        Text(formatDistance(r.distanceM), color = Drivr.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
      }
    }
    if (onAdd != null) {
      Spacer(Modifier.width(12.dp))
      AddButton(p.name, onAdd)
    }
  }
}

/**
 * A big "+" (64 × 56 dp, easy to hit on a bumpy road). Icon only, so the place's name keeps the
 * room; TalkBack reads "Add Esso as a stop".
 */
@Composable
private fun AddButton(name: String, onClick: () -> Unit) {
  val desc = stringResource(R.string.places_add_named, name)
  Box(
      Modifier.size(width = 64.dp, height = 56.dp).clip(RoundedCornerShape(16.dp)).background(Drivr.accent)
          .clickable(onClickLabel = desc, onClick = onClick)
          .semantics { contentDescription = desc },
      contentAlignment = Alignment.Center,
  ) {
    Canvas(Modifier.size(22.dp)) {
      val w = 3.dp.toPx()
      drawLine(Color.White, Offset(size.width / 2, 0f), Offset(size.width / 2, size.height), w, StrokeCap.Round)
      drawLine(Color.White, Offset(0f, size.height / 2), Offset(size.width, size.height / 2), w, StrokeCap.Round)
    }
  }
}

/** The stop kinds drivers want on the way, as big tiles (2 rows of 3). */
val StopCategories =
    listOf(PlaceCategory.FUEL, PlaceCategory.CHARGING, PlaceCategory.FOOD, PlaceCategory.COFFEE, PlaceCategory.PARKING, PlaceCategory.REST)

@Composable
fun StopCategoryGrid(onSelect: (PlaceCategory) -> Unit, modifier: Modifier = Modifier) {
  Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
    StopCategories.chunked(3).forEach { row ->
      Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        row.forEach { c ->
          Column(
              Modifier.weight(1f).height(88.dp).clip(RoundedCornerShape(16.dp)).background(Drivr.cardBand)
                  .clickable { onSelect(c) }.padding(8.dp),
              horizontalAlignment = Alignment.CenterHorizontally,
              verticalArrangement = Arrangement.Center,
          ) {
            PlaceIcon(c, size = 40.dp)
            Spacer(Modifier.height(6.dp))
            Text(c.label, color = Drivr.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
          }
        }
      }
    }
  }
}

/** The trip's stops still ahead, each with a big Remove. */
@Composable
private fun StopsList(stops: List<Place>, onRemove: (Place) -> Unit) {
  Column(Modifier.padding(horizontal = 20.dp, vertical = 6.dp)) {
    Text(stringResource(R.string.places_your_stops), color = Drivr.textMuted, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
    stops.forEachIndexed { i, s ->
      Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(26.dp).clip(CircleShape).background(Drivr.accent), contentAlignment = Alignment.Center) {
          Text(('A' + i).toString(), color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.width(10.dp))
        PlaceIcon(s.category, size = 30.dp)
        Spacer(Modifier.width(10.dp))
        Text(s.name, color = Drivr.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        Text(
            stringResource(R.string.places_remove_stop),
            color = Drivr.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.height(52.dp).clip(RoundedCornerShape(14.dp)).background(Drivr.cardBand)
                .clickable { onRemove(s) }.padding(horizontal = 18.dp, vertical = 15.dp),
        )
      }
    }
  }
}

private fun facts(p: Place): List<String> =
    when (p.category) {
      PlaceCategory.FUEL -> listOfNotNull(p.brand?.takeIf { !p.name.contains(it, ignoreCase = true) }) + p.fuels
      PlaceCategory.CHARGING ->
          listOfNotNull(p.maxPowerKw?.let { L10n.s(R.string.places_up_to_kw, Place.formatKw(it)) }) + p.sockets.map { it.substringBefore(' ') }.distinct()
      PlaceCategory.FOOD, PlaceCategory.COFFEE -> listOfNotNull(p.cuisine, p.address)
      else -> listOfNotNull(p.brand?.takeIf { it != p.name }, p.address)
    }

fun detourText(seconds: Double, estimate: Boolean): String {
  val min = (seconds / 60).roundToInt()
  val t = if (min < 1) L10n.s(R.string.detour_less_than_min) else L10n.s(R.string.duration_min, min)
  return if (estimate) "+$t" else L10n.s(R.string.detour_adds, t)
}

fun formatPrice(euro: Double): String = String.format(Locale.ROOT, "€%.3f", euro).replace('.', ',')

private fun cheapest(p: FuelPrices): Pair<String, Double>? =
    (p.perLitre["Euro 95"]?.let { "Euro 95" to it } ?: p.perLitre["E10"]?.let { "E10" to it }
        ?: p.perLitre["Diesel"]?.let { "Diesel" to it })

@Composable
fun PriceCoverageNote(modifier: Modifier = Modifier) {
  Text(
      stringResource(R.string.places_no_prices_nl),
      color = Drivr.inactive,
      fontSize = 12.sp,
      modifier = modifier,
  )
}

// ---- Place details ------------------------------------------------------------------------------

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PlaceDetailCard(
    result: PlaceResult,
    navigating: Boolean,
    exactDetourS: Double?,
    onAddStop: () -> Unit,
    onDrive: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    priceCountry: String? = null,
    /** Not driving: open the route planner to this place (routes first, or start from elsewhere). */
    onRoute: (() -> Unit)? = null,
    /** Open now / on arrival (see [openInfo]). */
    open: OpenInfo? = null,
    /** Photos and reviews from open sources; null = not asked. */
    extras: app.drivr.places.PlaceExtras? = null,
    /** The driver's own stars, note and photos. */
    note: app.drivr.places.PlaceNote? = null,
    ownPhotoFile: (String) -> java.io.File? = { null },
    onStars: ((Int) -> Unit)? = null,
    onNote: ((String) -> Unit)? = null,
    onAddPhoto: (() -> Unit)? = null,
    onDeletePhoto: ((String) -> Unit)? = null,
    onRetryExtras: (() -> Unit)? = null,
    onOpenPhoto: ((StripPhoto) -> Unit)? = null,
    maxScrollHeight: Dp = 420.dp,
    /** Screenshots: pictures by URL or file name, instead of loading them. */
    photoPreviews: Map<String, androidx.compose.ui.graphics.ImageBitmap> = emptyMap(),
) {
  val p = result.place
  Column(
      modifier
          .fillMaxWidth()
          .clip(RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp))
          .background(Drivr.card)
          .padding(horizontal = 20.dp, vertical = 18.dp)
  ) {
   Column(Modifier.heightIn(max = maxScrollHeight).verticalScroll(androidx.compose.foundation.rememberScrollState())) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      PlaceIcon(p.category, size = 40.dp)
      Spacer(Modifier.width(14.dp))
      Column(Modifier.weight(1f)) {
        Text(p.name, color = Drivr.text, fontSize = 20.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(summary(result, exactDetourS), color = Drivr.textMuted, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
      }
      Spacer(Modifier.width(8.dp))
      CloseButton(onBack)
    }

    if (open != null) {
      Spacer(Modifier.height(10.dp))
      OpenStatusLine(open)
    }
    val chips = buildList {
      addAll(p.fuels)
      addAll(p.sockets)
      p.cuisine?.let { add(it) }
      // The raw tag only when it couldn't be read; otherwise the status line says it better.
      if (open == null) { if (p.is24h) add(stringResource(R.string.open_24_7)) else p.openingHours?.let { add(it) } }
      if (p.hasShop) add(stringResource(R.string.places_shop))
      if (p.hasToilets) add(stringResource(R.string.places_toilets))
    }.take(6)
    if (chips.isNotEmpty()) {
      Spacer(Modifier.height(12.dp))
      FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        chips.forEach { Chip(it) }
      }
    }

    if (p.category == PlaceCategory.FUEL) {
      val prices = result.prices
      if (prices != null) {
        Spacer(Modifier.height(12.dp))
        PriceTable(prices)
      } else if (priceCountry == null) {
        Spacer(Modifier.height(10.dp))
        PriceCoverageNote()
      }
    }

    // Photos: own first, then open ones (Wikimedia, Panoramax street view).
    val photos = stripPhotos(extras, note, ownPhotoFile)
    val loadingPhotos = extras != null && extras.photos == null
    if (photos.isNotEmpty() || loadingPhotos) {
      Spacer(Modifier.height(14.dp))
      PhotoStrip(photos, loadingPhotos, previews = photoPreviews, onDeleteOwn = if (navigating) null else onDeletePhoto, onOpen = onOpenPhoto)
    } else if (extras != null && !navigating) {
      Spacer(Modifier.height(10.dp))
      Text(
          stringResource(if (extras.photosFailed) R.string.place_info_failed else R.string.photos_none),
          color = Drivr.inactive, fontSize = 12.sp,
          modifier = if (extras.photosFailed && onRetryExtras != null) Modifier.clickable(onClick = onRetryExtras) else Modifier)
    }
    // Reviews and notes only when not driving: reading and typing are for the parking spot.
    if (!navigating) {
      if (extras?.reviews != null && !extras.reviewsFailed) {
        Spacer(Modifier.height(14.dp))
        ReviewsSection(extras)
      }
      if (onStars != null && onNote != null && onAddPhoto != null) {
        Spacer(Modifier.height(14.dp))
        MyNotesSection(note, onStars, onNote, onAddPhoto)
      }
    } else if (note != null && (note.stars > 0 || note.text.isNotBlank())) {
      Spacer(Modifier.height(10.dp))
      Row(verticalAlignment = Alignment.CenterVertically) {
        if (note.stars > 0) Stars(note.stars)
        if (note.text.isNotBlank()) Text("  " + note.text, color = Drivr.textMuted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
      }
    }
   }

    Spacer(Modifier.height(16.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
      if (navigating) {
        BigButton(stringResource(R.string.places_add_stop), primary = true, onClick = onAddStop, modifier = Modifier.weight(1f))
        BigButton(stringResource(R.string.places_go_here), primary = false, onClick = onDrive, modifier = Modifier.weight(0.7f))
      } else if (onRoute != null) {
        BigButton(stringResource(R.string.plan_route), primary = true, onClick = onRoute, modifier = Modifier.weight(1f))
        BigButton(stringResource(R.string.plan_start), primary = false, onClick = onDrive, modifier = Modifier.weight(0.8f))
      } else {
        BigButton(stringResource(R.string.places_drive_here), primary = true, onClick = onDrive, modifier = Modifier.weight(1f))
      }
    }
  }
}

/** "20 km ahead · +1 min" while driving, "2.3 km away · Amersfoort" otherwise. */
private fun summary(r: PlaceResult, exactDetourS: Double?): String {
  val along = r.alongRouteM
  return if (along != null) {
    val extra = exactDetourS ?: r.detourS
    listOfNotNull(L10n.s(R.string.places_ahead, formatDistance(along)), extra?.let { detourText(it, estimate = exactDetourS == null) }, r.place.address)
        .joinToString(" · ")
  } else {
    listOfNotNull(L10n.s(R.string.places_away, formatDistance(r.distanceM)), r.place.address).joinToString(" · ")
  }
}

@Composable
private fun Chip(text: String) {
  Text(
      text,
      color = Drivr.textMuted,
      fontSize = 13.sp,
      modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(Drivr.cardBand).padding(horizontal = 9.dp, vertical = 4.dp),
  )
}

@Composable
private fun PriceTable(prices: FuelPrices) {
  Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    prices.perLitre.entries.take(3).forEach { (fuel, price) ->
      Column(Modifier.weight(1f).clip(RoundedCornerShape(10.dp)).background(Drivr.cardBand).padding(horizontal = 10.dp, vertical = 8.dp)) {
        Text(fuel, color = Drivr.textMuted, fontSize = 12.sp)
        Text(formatPrice(price), color = Drivr.text, fontSize = 16.sp, fontWeight = FontWeight.Bold)
      }
    }
  }
}

@Composable
private fun BigButton(text: String, primary: Boolean, onClick: () -> Unit, modifier: Modifier) {
  Box(
      modifier
          .clip(RoundedCornerShape(14.dp))
          .background(if (primary) Drivr.accent else Drivr.cardBand)
          .clickable(onClick = onClick)
          .padding(vertical = 14.dp),
      contentAlignment = Alignment.Center,
  ) {
    Text(text, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
  }
}

// ---- Driving controls ---------------------------------------------------------------------------

@Composable
fun SearchGlyph(color: Color, modifier: Modifier = Modifier.size(20.dp)) {
  Canvas(modifier) {
    val u = size.width / 24f
    drawCircle(color, 7f * u, Offset(10f * u, 10f * u), style = Stroke(2.5f * u))
    drawLine(color, Offset(15.5f * u, 15.5f * u), Offset(21f * u, 21f * u), 2.5f * u, StrokeCap.Round)
  }
}

// ---- Map pins -----------------------------------------------------------------------------------

/** Result pins on the map: category colour, white ring, the selected one larger and labelled. */
@Composable
@MaplibreComposable
fun PlacesLayer(results: List<PlaceResult>, selectedId: String?, numbered: Boolean = false) {
  val json = remember(results, selectedId, numbered) { placesGeoJson(results, selectedId, numbered) }
  val source = rememberGeoJsonSource(GeoJsonData.JsonString(json))
  CircleLayer(
      id = "drivr-places",
      source = source,
      color = feature["color"].cast(),
      radius = interpolate(exponential(1.5f), zoom(), 9 to const(5.dp), 16 to const(11.dp)),
      strokeColor = const(Color.White),
      strokeWidth = const(2.5.dp),
  )
  SymbolLayer(
      id = "drivr-places-label",
      source = source,
      minZoom = 12f,
      textField = feature["name"].cast(),
      textFont = const(listOf("Noto Sans Bold")),
      textSize = const(13.sp),
      textColor = const(Color(0xFF1B1F24)),
      textHaloColor = const(Color.White),
      textHaloWidth = const(2.dp),
      textOffset = offset(0.em, 1.1.em),
      textAnchor = const(SymbolAnchor.Top),
      textOptional = const(true),
  )
}

private fun placesGeoJson(results: List<PlaceResult>, selectedId: String?, numbered: Boolean = false): String {
  val features =
      results.withIndex().joinToString(",") { (i, r) ->
        val p = r.place
        val color = "#%06X".format(0xFFFFFF and (p.category?.color() ?: Drivr.inactive).toArgb())
        // Numbered like the list, so "the second one" can be matched with a glance at the map.
        val label = if (numbered) "${i + 1} · ${p.name}" else p.name
        val name = label.replace("\\", "").replace("\"", "'")
        """{"type":"Feature","geometry":{"type":"Point","coordinates":[${p.lon},${p.lat}]},"properties":{"color":"$color","name":"$name","selected":${p.id == selectedId}}}"""
      }
  return """{"type":"FeatureCollection","features":[$features]}"""
}
