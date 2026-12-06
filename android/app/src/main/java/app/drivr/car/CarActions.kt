package app.drivr.car

import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.ScreenManager
import app.drivr.AppModule
import app.drivr.R
import app.drivr.i18n.L10n
import app.drivr.places.LatLng
import app.drivr.places.Place
import app.drivr.ui.remainingGeometry

/** What a pick on the car screen does: the same calls the phone makes, so both stay in step. */
internal object CarActions {
  /**
   * Drive to [place], or with [asStop] (and a trip running) stop there on the way and carry on to
   * the destination afterwards. Back to the map either way.
   */
  fun go(carContext: CarContext, place: Place, asStop: Boolean) {
    val vm = AppModule.navigation
    val navigating = vm.navigationUiState.value.isNavigating()
    if (asStop && navigating) {
      vm.addStop(place)
      CarToast.makeText(carContext, L10n.s(R.string.car_stop_added, place.name), CarToast.LENGTH_SHORT).show()
    } else {
      vm.driveTo(place)
      CarToast.makeText(carContext, L10n.s(R.string.car_route_to, place.name), CarToast.LENGTH_SHORT).show()
    }
    carContext.getCarService(ScreenManager::class.java).popToRoot()
  }

  /** Where the car is now, for searches; null before the first fix. */
  fun here(): LatLng? =
      AppModule.navigation.navigationUiState.value.location?.coordinates?.let { LatLng(it.lat, it.lng) }

  /** The rest of the route while navigating, so searches can look along it. */
  fun routeAhead(): List<LatLng>? {
    val ui = AppModule.navigation.navigationUiState.value
    if (!ui.isNavigating()) return null
    return remainingGeometry(ui)?.map { LatLng(it.lat, it.lng) }
  }

  /** How many rows the car allows in a list (fewer while driving on some cars). */
  fun listLimit(carContext: CarContext): Int =
      runCatching {
            carContext
                .getCarService(androidx.car.app.constraints.ConstraintManager::class.java)
                .getContentLimit(androidx.car.app.constraints.ConstraintManager.CONTENT_LIMIT_TYPE_LIST)
          }
          .getOrDefault(6)
          .coerceAtLeast(1)
}
