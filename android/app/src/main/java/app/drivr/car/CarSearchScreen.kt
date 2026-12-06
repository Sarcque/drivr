package app.drivr.car

import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.CarIcon
import androidx.car.app.model.ItemList
import androidx.car.app.model.Row
import androidx.car.app.model.SearchTemplate
import androidx.car.app.model.Template
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.lifecycleScope
import app.drivr.AppModule
import app.drivr.R
import app.drivr.i18n.L10n
import app.drivr.places.Place
import app.drivr.places.PlaceResult
import app.drivr.places.PlacesException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * "Where to?" on the car: home, work and recent places straight away, typed or spoken search
 * (Photon over OSM, ranked near the car or along the route), and a way into the nearby
 * categories. With [asStop] a pick becomes a stop on the current trip. With [pickFirst] (an
 * assistant's "navigate to …") the best match is driven to right away.
 */
class CarSearchScreen(
    carContext: CarContext,
    initialQuery: String? = null,
    private val asStop: Boolean = false,
    private var pickFirst: Boolean = false,
) : Screen(carContext) {
  private var query = initialQuery.orEmpty()
  private var results: List<PlaceResult> = emptyList()
  private var loading = false
  private var error: String? = null
  private var job: Job? = null

  init {
    if (query.isNotBlank()) search(query, debounceMs = 0)
  }

  override fun onGetTemplate(): Template {
    val builder =
        SearchTemplate.Builder(
                object : SearchTemplate.SearchCallback {
                  override fun onSearchTextChanged(searchText: String) = search(searchText, debounceMs = 600)

                  override fun onSearchSubmitted(searchText: String) = search(searchText, debounceMs = 0)
                })
            .setHeaderAction(Action.BACK)
            .setShowKeyboardByDefault(false)
            .setSearchHint(L10n.s(if (asStop) R.string.car_search_stop_hint else R.string.car_search_hint))
            .setInitialSearchText(query)
    if (loading) return builder.setLoading(true).build()
    return builder.setItemList(if (query.isBlank()) startList() else resultList()).build()
  }

  /** Before typing: the nearby categories, home, work, recents. */
  private fun startList(): ItemList {
    val limit = CarActions.listLimit(carContext)
    val saved = AppModule.savedPlaces.state.value
    val rows = mutableListOf<Row>()
    rows +=
        Row.Builder()
            .setTitle(L10n.s(if (asStop) R.string.car_along_route else R.string.car_nearby))
            .setImage(icon(R.drawable.ic_car_nearby))
            .setBrowsable(true)
            .setOnClickListener { screenManager.push(CarCategoriesScreen(carContext, asStop)) }
            .build()
    saved.home?.let { rows += placeRow(it, L10n.s(R.string.plan_home), R.drawable.ic_car_home) }
    saved.work?.let { rows += placeRow(it, L10n.s(R.string.plan_work), R.drawable.ic_car_work) }
    saved.recent.forEach { rows += placeRow(it, it.name, R.drawable.ic_car_recent, it.address) }
    return ItemList.Builder().apply { rows.take(limit).forEach { addItem(it) } }.build()
  }

  private fun placeRow(place: Place, title: String, iconRes: Int, text: String? = place.name.takeIf { it != title }): Row =
      Row.Builder()
          .setTitle(title)
          .apply { text?.takeIf { it.isNotBlank() }?.let { addText(it) } }
          .setImage(icon(iconRes))
          .setOnClickListener { CarActions.go(carContext, place, asStop) }
          .build()

  private fun resultList(): ItemList {
    val b = ItemList.Builder()
    error?.let { return b.setNoItemsMessage(it).build() }
    if (results.isEmpty()) return b.setNoItemsMessage(L10n.s(R.string.car_no_results)).build()
    results.take(CarActions.listLimit(carContext)).forEach { b.addItem(CarPlaceRows.row(carContext, it, asStop)) }
    return b.build()
  }

  private fun search(text: String, debounceMs: Long) {
    query = text
    job?.cancel()
    if (text.isBlank()) {
      results = emptyList()
      loading = false
      error = null
      invalidate()
      return
    }
    job =
        lifecycleScope.launch {
          if (debounceMs > 0) delay(debounceMs)
          val here = CarActions.here()
          if (here == null) {
            error = L10n.s(R.string.places_waiting_location)
            invalidate()
            return@launch
          }
          loading = true
          error = null
          invalidate()
          try {
            results = AppModule.places.search(text.trim(), here, CarActions.routeAhead())
          } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
          } catch (e: Exception) {
            results = emptyList()
            error = L10n.s(R.string.places_failed, PlacesException.reason(e))
          }
          loading = false
          if (pickFirst) {
            pickFirst = false
            results.firstOrNull()?.let {
              CarActions.go(carContext, it.place, asStop)
              return@launch
            }
          }
          invalidate()
        }
  }

  private fun icon(res: Int) = CarIcon.Builder(IconCompat.createWithResource(carContext, res)).build()
}
