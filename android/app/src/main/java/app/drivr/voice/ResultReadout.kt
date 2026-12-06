package app.drivr.voice

import app.drivr.R
import app.drivr.i18n.L10n
import app.drivr.places.PlaceResult
import app.drivr.ui.formatDistance
import app.drivr.ui.formatDuration

/**
 * What Drivr says about a list of places, so it can be chosen without looking: a few at a time,
 * numbered the same way as the list on screen, with how far ahead each one is and how much time
 * the stop costs. Pure text, unit tested.
 */
object ResultReadout {
  /** How many results are read out in one go: three is what people remember while driving. */
  const val PAGE = 3

  /** The card line: "3 places on your route" (short, the list is on screen). */
  fun title(results: List<PlaceResult>, label: String, alongRoute: Boolean): String =
      if (alongRoute) L10n.s(R.string.voice_r_list_route, label, results.size)
      else L10n.s(R.string.voice_r_list_nearby, label, results.size)

  /**
   * Spoken: the [PAGE] results from [from] (0-based), each "2, Shell, in 12 km, 3 min extra.",
   * then what to say. Empty list: null (the caller says nothing was found).
   */
  fun spoken(results: List<PlaceResult>, from: Int, label: String, alongRoute: Boolean): String? {
    val page = results.drop(from).take(PAGE)
    if (page.isEmpty()) return null
    val items =
        page.mapIndexed { i, r -> item(from + i + 1, r) }.joinToString(" ")
    val head = if (from == 0) title(results, label, alongRoute) + ". " else ""
    return head + items + " " + ask(results.size, from)
  }

  fun item(number: Int, r: PlaceResult): String {
    val name = r.place.name
    val along = r.alongRouteM
    val detour = r.detourS
    return when {
      along != null && detour != null ->
          L10n.s(R.string.voice_r_item_route, number, name, formatDistance(along), formatDuration(detour))
      else -> L10n.s(R.string.voice_r_item_near, number, name, formatDistance(r.distanceM))
    }
  }

  /** "Which one? Say the first, the second or the third." (or "…, or more" when there are more). */
  fun ask(total: Int, from: Int): String {
    val more = total > from + PAGE
    return if (more) L10n.s(R.string.voice_r_list_ask_more) else L10n.s(R.string.voice_r_list_ask)
  }

  /** The hint under the card: what to answer. */
  fun hint(total: Int, from: Int): String =
      if (total > from + PAGE) L10n.s(R.string.voice_hint_pick_more) else L10n.s(R.string.voice_hint_pick)

  /** The offer after a pick: "Shell, in 12 km, 3 min extra. Add it as a stop?" */
  fun offer(r: PlaceResult, exactDetourS: Double?, asStop: Boolean): String {
    val name = r.place.name
    val along = r.alongRouteM
    val detour = exactDetourS ?: r.detourS
    return when {
      asStop && along != null && detour != null ->
          L10n.s(R.string.voice_r_offer_stop, name, formatDistance(along), formatDuration(detour))
      asStop -> L10n.s(R.string.voice_r_offer_stop_near, name, formatDistance(r.distanceM))
      else -> L10n.s(R.string.voice_r_offer_drive, name, formatDistance(r.distanceM))
    }
  }
}
