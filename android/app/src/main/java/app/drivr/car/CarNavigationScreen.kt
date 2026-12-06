package app.drivr.car

import androidx.car.app.AppManager
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.CarColor
import androidx.car.app.model.CarIcon
import androidx.car.app.model.Template
import androidx.car.app.navigation.model.MessageInfo
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.car.app.navigation.model.RoutingInfo
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import app.drivr.AppModule
import app.drivr.R
import app.drivr.RouteStatus
import app.drivr.i18n.L10n
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import uniffi.ferrostar.TripState

/**
 * The car's main screen: Drivr's map with the car's own navigation template on top. Driving: the
 * turn card with lanes, the arrival estimate, "Add stop" and "End". Not driving: "Search" and
 * "Nearby". Rerouting, finding a route and arriving show in the turn card's place.
 */
class CarNavigationScreen(carContext: CarContext) : Screen(carContext) {
  private val viewModel get() = AppModule.navigation
  private val surface = CarMapSurface(carContext) { CarMap(AppModule.navigation) }
  private var panning = false

  init {
    lifecycle.addObserver(
        object : DefaultLifecycleObserver {
          override fun onCreate(owner: LifecycleOwner) {
            carContext.getCarService(AppManager::class.java).setSurfaceCallback(surface)
            CarMapState.carDark.value = carContext.isDarkMode
            watchTrip()
          }

          override fun onStart(owner: LifecycleOwner) = viewModel.setCarOnScreen(true)

          override fun onStop(owner: LifecycleOwner) = viewModel.setCarOnScreen(false)

          override fun onDestroy(owner: LifecycleOwner) = surface.dispose()
        })
  }

  /** New template whenever what it shows changes (the car limits how often; see Screen.invalidate). */
  private fun watchTrip() {
    lifecycleScope.launch {
      combine(viewModel.navigationUiState, viewModel.routeStatus, viewModel.trafficAhead) { ui, status, jams ->
            TemplateKey(
                navigating = ui.isNavigating(),
                arrived = ui.tripState is TripState.Complete,
                rerouting = ui.isCalculatingNewRoute == true,
                instruction = ui.visualInstruction?.primaryContent?.text,
                // Distance in the rounding the car shows, so it updates as the numbers change.
                toTurn = ui.progress?.distanceToNextManeuver?.let { CarGuidance.distance(it).displayDistance },
                remainingMin = ui.progress?.let { ((it.durationRemaining + jams.sumOf { j -> j.event.delaySeconds ?: 0.0 }) / 60).toInt() },
                status = status,
            )
          }
          .distinctUntilChanged()
          .collect { invalidate() }
    }
    lifecycleScope.launch {
      viewModel.navigationUiState.map { it.isNavigating() }.distinctUntilChanged().collect {
        if (!it) panning = false
      }
    }
  }

  private data class TemplateKey(
      val navigating: Boolean,
      val arrived: Boolean,
      val rerouting: Boolean,
      val instruction: String?,
      val toTurn: Double?,
      val remainingMin: Int?,
      val status: RouteStatus,
  )

  override fun onGetTemplate(): Template {
    val ui = viewModel.navigationUiState.value
    val status = viewModel.routeStatus.value
    val jamDelayS = viewModel.trafficAhead.value.sumOf { it.event.delaySeconds ?: 0.0 }
    val navigating = ui.isNavigating()

    val builder = NavigationTemplate.Builder()
    when {
      ui.tripState is TripState.Complete ->
          builder.setNavigationInfo(
              MessageInfo.Builder(L10n.s(R.string.car_arrived))
                  .apply { viewModel.destinationLabel?.let { setText(it) } }
                  .setImage(icon(R.drawable.ic_car_flag))
                  .build())
      navigating && ui.isCalculatingNewRoute == true ->
          builder.setNavigationInfo(RoutingInfo.Builder().setLoading(true).build())
      navigating -> {
        CarGuidance.routingInfo(carContext, ui)?.let { builder.setNavigationInfo(it) }
        CarGuidance.travelEstimate(ui, jamDelayS)?.let { builder.setDestinationTravelEstimate(it) }
      }
      status is RouteStatus.Loading -> builder.setNavigationInfo(RoutingInfo.Builder().setLoading(true).build())
      status is RouteStatus.Failed ->
          builder.setNavigationInfo(MessageInfo.Builder(status.message).setImage(icon(R.drawable.ic_car_warning)).build())
    }

    builder.setActionStrip(
        ActionStrip.Builder()
            .apply {
              if (navigating) {
                addAction(
                    Action.Builder()
                        .setTitle(L10n.s(R.string.car_add_stop))
                        .setIcon(icon(R.drawable.ic_car_add_stop))
                        .setOnClickListener { screenManager.push(CarSearchScreen(carContext, asStop = true)) }
                        .build())
                addAction(
                    Action.Builder()
                        .setTitle(L10n.s(R.string.car_end_trip))
                        .setFlags(Action.FLAG_PRIMARY)
                        .setBackgroundColor(CarColor.RED)
                        .setOnClickListener { viewModel.stopNavigation() }
                        .build())
              } else {
                if (status is RouteStatus.Failed && status.canRetry) {
                  addAction(Action.Builder().setTitle(L10n.s(R.string.car_retry)).setOnClickListener { viewModel.retryRoute() }.build())
                }
                addAction(
                    Action.Builder()
                        .setIcon(icon(R.drawable.ic_car_search))
                        .setTitle(L10n.s(R.string.car_search))
                        .setOnClickListener { screenManager.push(CarSearchScreen(carContext)) }
                        .build())
                addAction(
                    Action.Builder()
                        .setIcon(icon(R.drawable.ic_car_nearby))
                        .setTitle(L10n.s(R.string.car_nearby))
                        .setOnClickListener { screenManager.push(CarCategoriesScreen(carContext, asStop = false)) }
                        .build())
              }
            }
            .build())

    builder.setMapActionStrip(
        ActionStrip.Builder()
            .addAction(Action.PAN)
            .apply {
              val map = CarMapState.map
              if (map != null && (panning || !map.isTrackingUser)) {
                addAction(
                    Action.Builder()
                        .setIcon(icon(R.drawable.ic_car_recenter))
                        .setOnClickListener {
                          CarMapState.map?.recenter(isNavigating = viewModel.navigationUiState.value.isNavigating())
                          invalidate()
                        }
                        .build())
              }
            }
            .addAction(Action.Builder().setIcon(icon(R.drawable.ic_car_zoom_in)).setOnClickListener { zoom(true) }.build())
            .addAction(Action.Builder().setIcon(icon(R.drawable.ic_car_zoom_out)).setOnClickListener { zoom(false) }.build())
            .build())

    builder.setPanModeListener { isPanning ->
      panning = isPanning
      invalidate()
    }
    return builder.build()
  }

  private fun zoom(zoomIn: Boolean) {
    val map = CarMapState.map ?: return
    if (zoomIn) map.zoomIn() else map.zoomOut()
    invalidate()
  }

  private fun icon(res: Int): CarIcon = CarIcon.Builder(IconCompat.createWithResource(carContext, res)).build()
}
