package app.drivr.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.drivr.R
import app.drivr.i18n.L10n
import app.drivr.places.Holidays
import app.drivr.places.OpeningHours
import app.drivr.places.Place
import app.drivr.places.PlaceExtras
import app.drivr.places.PlaceNote
import app.drivr.places.PlacePhoto
import app.drivr.places.PlaceResult
import app.drivr.places.PhotoSource
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle as DayTextStyle
import java.time.temporal.ChronoUnit

// ---- Open now -----------------------------------------------------------------------------------

val OpenGreen = Color(0xFF3FB97A)
val ClosingAmber = Color(0xFFE5A33B)
val ClosedRed = Color(0xFFE5675F)

/** "Open · closes 18:00" and, when driving there, how it will be on arrival. */
data class OpenInfo(
    val text: String,
    val color: Color,
    val arrival: String? = null,
    val arrivalColor: Color = Color.Unspecified,
    /** Closed by the time the driver gets there. */
    val closedOnArrival: Boolean = false,
)

private val hhmm = DateTimeFormatter.ofPattern("HH:mm")

/**
 * Open-now text for [place] at [now], from its OSM opening_hours (null when there's no tag or
 * it can't be read). With [travelS] (time to get there), also the state on arrival.
 */
fun openInfo(place: Place, now: LocalDateTime, travelS: Double?): OpenInfo? {
  val hours = OpeningHours.parse(place.openingHours) ?: return null
  val country = Holidays.countryOf(place.tags, place.lat, place.lon)
  val ph = { d: java.time.LocalDate -> Holidays.isHoliday(country, d) }
  val st = hours.status(now, ph)
  val main =
      when {
        st.alwaysOpen -> OpenInfo(L10n.s(R.string.open_24_7), OpenGreen)
        st.open == null -> return null
        st.open -> {
          val at = st.changesAt
          val min = st.minutesUntilChange(now)
          when {
            at == null || min == null || min > 24 * 60 -> OpenInfo(L10n.s(R.string.open_now), OpenGreen)
            min <= 60 -> OpenInfo(L10n.s(R.string.open_closes_in, formatDuration(min * 60.0)), ClosingAmber)
            else -> OpenInfo(L10n.s(R.string.open_closes_at, at.format(hhmm)), OpenGreen)
          }
        }
        else -> {
          val at = st.changesAt
          when {
            at == null -> OpenInfo(L10n.s(R.string.closed_now), ClosedRed)
            at.toLocalDate() == now.toLocalDate() -> OpenInfo(L10n.s(R.string.closed_opens_at, at.format(hhmm)), ClosedRed)
            at.toLocalDate() == now.toLocalDate().plusDays(1) -> OpenInfo(L10n.s(R.string.closed_opens_tomorrow, at.format(hhmm)), ClosedRed)
            else -> OpenInfo(L10n.s(R.string.closed_opens_day, at.dayOfWeek.getDisplayName(DayTextStyle.SHORT, L10n.locale), at.format(hhmm)), ClosedRed)
          }
        }
      }
  if (travelS == null || travelS < 120 || st.alwaysOpen) return main
  val arrive = now.plusSeconds(travelS.toLong())
  val there = hours.status(arrive, ph)
  val arrival =
      when {
        there.open == false -> L10n.s(R.string.arrival_closed, arrive.format(hhmm)) to ClosedRed
        there.open == true && st.open == false -> L10n.s(R.string.arrival_open, arrive.format(hhmm)) to OpenGreen
        there.open == true && there.changesAt != null && ChronoUnit.MINUTES.between(arrive, there.changesAt) <= 30 ->
            L10n.s(R.string.arrival_closes_soon, formatDuration(ChronoUnit.MINUTES.between(arrive, there.changesAt) * 60.0)) to ClosingAmber
        else -> null
      }
  return main.copy(arrival = arrival?.first, arrivalColor = arrival?.second ?: Color.Unspecified, closedOnArrival = there.open == false)
}

/**
 * Time to get to a place: along the route, the share of what's left of the trip plus the
 * detour; otherwise straight-line distance at a town-and-country average (~45 km/h, ×1.3 for
 * roads not being straight).
 */
fun travelSecondsTo(r: PlaceResult, remainingS: Double?, remainingM: Double?, detourS: Double? = null): Double {
  val along = r.alongRouteM
  if (along != null && remainingS != null && remainingM != null && remainingM > 0) {
    return remainingS * (along / remainingM).coerceIn(0.0, 1.0) + (detourS ?: r.detourS ?: 0.0) / 2
  }
  return r.distanceM * 1.3 / 12.5
}

@Composable
fun OpenStatusLine(info: OpenInfo, modifier: Modifier = Modifier) {
  Column(modifier) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      Box(Modifier.size(9.dp).clip(RoundedCornerShape(5.dp)).background(info.color))
      Spacer(Modifier.width(8.dp))
      Text(info.text, color = info.color, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
    }
    if (info.arrival != null) {
      Text(info.arrival, color = info.arrivalColor, fontSize = 14.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(start = 17.dp, top = 2.dp))
    }
  }
}

// ---- Photos -------------------------------------------------------------------------------------

/** One picture in the strip: open photo from the web, or the driver's own from app storage. */
data class StripPhoto(val url: String?, val file: File?, val label: String?, val credit: String?, val ownName: String? = null)

fun stripPhotos(extras: PlaceExtras?, note: PlaceNote?, ownFile: (String) -> File?): List<StripPhoto> {
  val own = note?.photos.orEmpty().mapNotNull { n -> ownFile(n)?.let { StripPhoto(null, it, L10n.s(R.string.photo_yours), null, ownName = n) } }
  val web = extras?.photos.orEmpty().map { p: PlacePhoto ->
    val label = when (p.source) {
      PhotoSource.WIKIMEDIA_NEARBY -> L10n.s(R.string.photo_nearby)
      PhotoSource.STREET -> L10n.s(R.string.photo_street)
      else -> null
    }
    StripPhoto(p.thumbUrl, null, label, p.credit)
  }
  return own + web
}

@Composable
fun PhotoStrip(
    photos: List<StripPhoto>,
    loading: Boolean,
    modifier: Modifier = Modifier,
    previews: Map<String, ImageBitmap> = emptyMap(),
    onDeleteOwn: ((String) -> Unit)? = null,
    onOpen: ((StripPhoto) -> Unit)? = null,
) {
  Row(modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    photos.forEach { p ->
      Column(Modifier.width(150.dp)) {
        Box {
          AsyncPhoto(
              p.url, p.file, p.credit,
              Modifier.size(width = 150.dp, height = 104.dp).clip(RoundedCornerShape(12.dp))
                  .let { m -> if (onOpen != null) m.clickable { onOpen(p) } else m },
              preview = previews[p.url ?: p.file?.name ?: ""],
          )
          if (p.label != null) {
            Text(
                p.label, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(6.dp).clip(RoundedCornerShape(6.dp)).background(Color(0x99000000)).padding(horizontal = 6.dp, vertical = 2.dp))
          }
          if (p.ownName != null && onDeleteOwn != null) {
            val desc = stringResource(R.string.photo_delete)
            Box(
                Modifier.align(Alignment.TopEnd).padding(4.dp).size(30.dp).clip(RoundedCornerShape(15.dp)).background(Color(0x99000000))
                    .clickable { onDeleteOwn(p.ownName) }.semantics { contentDescription = desc },
                contentAlignment = Alignment.Center) {
              Canvas(Modifier.size(10.dp)) {
                drawLine(Color.White, Offset.Zero, Offset(size.width, size.height), 2.dp.toPx(), StrokeCap.Round)
                drawLine(Color.White, Offset(size.width, 0f), Offset(0f, size.height), 2.dp.toPx(), StrokeCap.Round)
              }
            }
          }
        }
        if (p.credit != null) Text(p.credit, color = Drivr.inactive, fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
      }
    }
    if (loading) {
      AsyncPhoto(null, null, null, Modifier.size(width = 150.dp, height = 104.dp).clip(RoundedCornerShape(12.dp)))
    }
  }
}

// ---- Reviews ------------------------------------------------------------------------------------

@Composable
fun Stars(stars: Int, size: Int = 14, color: Color = ClosingAmber, onTap: ((Int) -> Unit)? = null) {
  Row(horizontalArrangement = Arrangement.spacedBy(if (onTap != null) 6.dp else 1.dp)) {
    for (i in 1..5) {
      val on = i <= stars
      val desc = L10n.s(R.string.my_stars_desc, i)
      Canvas(
          Modifier.size(size.dp)
              .let { m -> if (onTap != null) m.clip(RoundedCornerShape(6.dp)).clickable { onTap(i) }.semantics { contentDescription = desc } else m }) {
        val r = this.size.width / 2
        val c = Offset(r, r)
        val path = Path()
        for (k in 0 until 10) {
          val a = Math.PI / 5 * k - Math.PI / 2
          val rr = if (k % 2 == 0) r else r * 0.45f
          val x = c.x + (rr * Math.cos(a)).toFloat()
          val y = c.y + (rr * Math.sin(a)).toFloat()
          if (k == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()
        if (on) drawPath(path, color) else drawPath(path, Drivr.inactive, style = Stroke(1.2.dp.toPx()))
      }
    }
  }
}

@Composable
fun ReviewsSection(extras: PlaceExtras?, modifier: Modifier = Modifier, max: Int = 2) {
  val reviews = extras?.reviews ?: return
  Column(modifier) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      Text(stringResource(R.string.reviews_title), color = Drivr.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
      val rated = reviews.mapNotNull { it.stars }
      if (rated.isNotEmpty()) {
        Spacer(Modifier.width(8.dp))
        Stars(Math.round(rated.average()).toInt())
        Text(" ${L10n.format("%.1f", rated.average())} (${rated.size})", color = Drivr.textMuted, fontSize = 13.sp)
      }
    }
    if (reviews.isEmpty()) {
      Text(stringResource(R.string.reviews_none), color = Drivr.textMuted, fontSize = 13.sp, modifier = Modifier.padding(top = 2.dp))
      return@Column
    }
    reviews.take(max).forEach { r ->
      Column(Modifier.padding(top = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
          r.stars?.let { Stars(it, size = 12) }
          val who = listOfNotNull(r.author, r.at.atZone(java.time.ZoneId.systemDefault()).toLocalDate().format(DateTimeFormatter.ofPattern("MMM yyyy", L10n.locale)))
          Text("  " + who.joinToString(" · "), color = Drivr.textMuted, fontSize = 12.sp)
        }
        r.text?.let { Text(it, color = Drivr.text, fontSize = 14.sp, maxLines = 3, overflow = TextOverflow.Ellipsis) }
      }
    }
    Text(stringResource(R.string.reviews_source), color = Drivr.inactive, fontSize = 10.sp, modifier = Modifier.padding(top = 4.dp))
  }
}

// ---- The driver's own notes ---------------------------------------------------------------------

@Composable
fun MyNotesSection(
    note: PlaceNote?,
    onStars: (Int) -> Unit,
    onText: (String) -> Unit,
    onAddPhoto: () -> Unit,
    modifier: Modifier = Modifier,
) {
  Column(modifier) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      Column(Modifier.weight(1f)) {
        Text(stringResource(R.string.my_notes_title), color = Drivr.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        Text(stringResource(R.string.my_notes_private), color = Drivr.inactive, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
      }
      Stars(note?.stars ?: 0, size = 26, onTap = onStars)
    }
    Spacer(Modifier.height(8.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
      var text by remember(note?.placeId) { mutableStateOf(note?.text.orEmpty()) }
      Box(Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).background(Drivr.cardBand).padding(horizontal = 12.dp, vertical = 11.dp)) {
        if (text.isEmpty()) Text(stringResource(R.string.my_note_hint), color = Drivr.inactive, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        BasicTextField(
            value = text,
            onValueChange = {
              text = it
              onText(it)
            },
            textStyle = TextStyle(color = Drivr.text, fontSize = 14.sp),
            cursorBrush = SolidColor(Drivr.accent),
            maxLines = 4,
            modifier = Modifier.fillMaxWidth(),
        )
      }
      Spacer(Modifier.width(8.dp))
      Text(
          stringResource(R.string.my_add_photo), color = Drivr.accent, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
          modifier = Modifier.clip(RoundedCornerShape(12.dp)).background(Drivr.cardBand).clickable(onClick = onAddPhoto)
              .padding(horizontal = 12.dp, vertical = 11.dp))
    }
  }
}
