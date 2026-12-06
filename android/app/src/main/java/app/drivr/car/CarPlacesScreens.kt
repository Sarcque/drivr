package app.drivr.car

import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.CarIcon
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.lifecycleScope
import app.drivr.AppModule
import app.drivr.R
import app.drivr.i18n.L10n
import app.drivr.places.PlaceCategory
import app.drivr.places.PlaceResult
import app.drivr.places.PlacesException
import app.drivr.ui.formatDistance
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/** Fuel, charging, parking, food... near the car, or along the route while driving. */
class CarCategoriesScreen(carContext: CarContext, private val asStop: Boolean) : Screen(carContext) {
  override fun onGetTemplate(): Template {
    val navigating = AppModule.navigation.navigationUiState.value.isNavigating()
    val list = ItemList.Builder()
    CAR_CATEGORIES.take(CarActions.listLimit(carContext)).forEach { (category, iconRes) ->
      list.addItem(
          Row.Builder()
              .setTitle(category.label)
              .setImage(CarIcon.Builder(IconCompat.createWithResource(carContext, iconRes)).build())
              .setBrowsable(true)
              .setOnClickListener { screenManager.push(CarPlacesScreen(carContext, category, asStop || navigating)) }
              .build())
    }
    return ListTemplate.Builder()
        .setTitle(L10n.s(if (navigating) R.string.car_along_route else R.string.car_nearby))
        .setHeaderAction(Action.BACK)
        .setSingleList(list.build())
        .build()
  }

  companion object {
    /** The ones a driver needs most, first: cars may show only six rows while moving. */
    val CAR_CATEGORIES =
        listOf(
            PlaceCategory.FUEL to R.drawable.ic_car_fuel,
            PlaceCategory.CHARGING to R.drawable.ic_car_charging,
            PlaceCategory.PARKING to R.drawable.ic_car_parking,
            PlaceCategory.REST to R.drawable.ic_car_rest,
            PlaceCategory.FOOD to R.drawable.ic_car_food,
            PlaceCategory.COFFEE to R.drawable.ic_car_coffee,
            PlaceCategory.GROCERIES to R.drawable.ic_car_groceries,
        )
  }
}

/** The places of one category, nearest first or in driving order along the route. */
class CarPlacesScreen(carContext: CarContext, private val category: PlaceCategory, private val asStop: Boolean) :
    Screen(carContext) {
  private var results: List<PlaceResult> = emptyList()
  private var loading = true
  private var error: String? = null

  init {
    lifecycleScope.launch {
      val here = CarActions.here()
      if (here == null) {
        loading = false
        error = L10n.s(R.string.places_waiting_location)
        invalidate()
        return@launch
      }
      try {
        // Progressive: the first close places within a second or two, more along the route later.
        AppModule.places.byCategory(category, here, CarActions.routeAhead()).collect { u ->
          results = u.results
          loading = u.results.isEmpty() && !u.done
          invalidate()
        }
      } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
      } catch (e: Exception) {
        if (results.isEmpty()) error = L10n.s(R.string.places_failed, PlacesException.reason(e))
      }
      loading = false
      invalidate()
    }
  }

  override fun onGetTemplate(): Template {
    val b = ListTemplate.Builder().setTitle(category.label).setHeaderAction(Action.BACK)
    if (loading) return b.setLoading(true).build()
    val list = ItemList.Builder()
    when {
      error != null -> list.setNoItemsMessage(error!!)
      results.isEmpty() -> list.setNoItemsMessage(L10n.s(R.string.car_no_results))
      else -> results.take(CarActions.listLimit(carContext)).forEach { list.addItem(CarPlaceRows.row(carContext, it, asStop)) }
    }
    return b.setSingleList(list.build()).build()
  }
}

/** One place as a car list row: name, then distance (or how far along the route) and the detour. */
internal object CarPlaceRows {
  fun row(carContext: CarContext, r: PlaceResult, asStop: Boolean): Row =
      Row.Builder()
          .setTitle(r.place.name)
          .addText(details(r))
          .setOnClickListener { CarActions.go(carContext, r.place, asStop) }
          .build()

  fun details(r: PlaceResult): String =
      listOfNotNull(
              r.alongRouteM?.let { L10n.s(R.string.car_ahead, formatDistance(it)) } ?: formatDistance(r.distanceM),
              r.detourS?.let { L10n.s(R.string.delay_plus_min, (it / 60).roundToInt().coerceAtLeast(1)) },
              r.place.brand?.takeIf { !r.place.name.contains(it, ignoreCase = true) },
              r.place.address,
          )
          .joinToString(" · ")
}
