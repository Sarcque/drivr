package app.drivr.car

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import app.drivr.DrivrViewModel
import app.drivr.settings.MapTheme
import app.drivr.ui.CamerasLayer
import app.drivr.ui.ChevronPuck
import app.drivr.ui.Drivr
import app.drivr.ui.DrivingZoom
import app.drivr.ui.DrivingZoomEffect
import app.drivr.ui.DrivrRouteLine
import app.drivr.ui.ManeuverArrowLayer
import app.drivr.ui.TrafficLayers
import app.drivr.ui.WithSmoothedLocation
import app.drivr.ui.rememberDrivrStyle
import com.stadiamaps.ferrostar.maplibreui.NavigationMapView
import com.stadiamaps.ferrostar.maplibreui.routeline.RouteOverlayBuilder
import com.stadiamaps.ferrostar.maplibreui.runtime.NavigationCameraOptions
import com.stadiamaps.ferrostar.maplibreui.runtime.rememberNavigationMapState
import org.maplibre.compose.map.MapOptions
import org.maplibre.compose.map.OrnamentOptions

/**
 * The map on the car screen: the phone's map (Drivr style, route line, turn arrow through the
 * junction, traffic, speed cameras, the car arrow), with the camera fitted into the part of the
 * screen the car leaves free next to its turn card.
 */
@Composable
internal fun CarMap(viewModel: DrivrViewModel) {
  val uiState by viewModel.navigationUiState.collectAsState()
  val settings by viewModel.settings.collectAsState()
  val trafficEvents by viewModel.trafficEvents.collectAsState()
  val cameraList by viewModel.cameraList.collectAsState()
  val carDark by CarMapState.carDark
  val visible by CarMapState.visibleArea
  val mapState = rememberNavigationMapState()
  DisposableEffect(mapState) {
    CarMapState.map = mapState
    onDispose { if (CarMapState.map === mapState) CarMapState.map = null }
  }
  val navigating = uiState.isNavigating()

  // A trip starts or ends (from the car or the phone): follow the car.
  LaunchedEffect(navigating) { mapState.recenter(isNavigating = navigating) }

  val drivingZoom = remember { DrivingZoom() }
  DrivingZoomEffect(mapState, uiState, drivingZoom)

  val night =
      when (settings.mapTheme) {
        MapTheme.AUTO -> carDark
        MapTheme.DAY -> false
        MapTheme.NIGHT -> true
      }

  BoxWithConstraints(Modifier.fillMaxSize().background(Drivr.card)) {
    val density = LocalDensity.current
    val screenH = maxHeight
    // The free part of the screen (the car's turn card sits on the left, its buttons on the right).
    val free =
        with(density) {
          visible?.let {
            PaddingValues(
                start = it.left.toDp(),
                top = it.top.toDp(),
                end = (constraints.maxWidth - it.right).coerceAtLeast(0).toDp(),
                bottom = (constraints.maxHeight - it.bottom).coerceAtLeast(0).toDp())
          } ?: PaddingValues(0.dp)
        }
    val freeH = screenH - free.calculateTopPadding() - free.calculateBottomPadding()
    val camera =
        NavigationCameraOptions(
            browsingZoom = 15.0,
            navigationZoom = drivingZoom.zoom,
            navigationTilt = 55.0,
            browsingPadding = free,
            // The car low in the free area, the road ahead above it.
            navigationPadding =
                PaddingValues(
                    start = free.calculateStartPadding(androidx.compose.ui.unit.LayoutDirection.Ltr),
                    end = free.calculateEndPadding(androidx.compose.ui.unit.LayoutDirection.Ltr),
                    top = free.calculateTopPadding() + freeH * 0.45f,
                    bottom = free.calculateBottomPadding() + 12.dp),
        )

    WithSmoothedLocation(uiState) { mapUi ->
      NavigationMapView(
          baseStyle = rememberDrivrStyle(buildings3d = settings.buildings3d, night = night),
          navigationMapState = mapState,
          uiState = mapUi,
          mapOptions = MapOptions(ornamentOptions = OrnamentOptions.AllDisabled),
          routeOverlayBuilder =
              RouteOverlayBuilder(
                  navigationPath = {
                    DrivrRouteLine(uiState)
                    if (navigating) ManeuverArrowLayer(uiState, drivingZoom.zoom)
                  }),
          navigationCameraOptions = camera,
          showDefaultPuck = false,
          content = { state ->
            if (settings.trafficOnMap) TrafficLayers(trafficEvents)
            if (settings.speedCameras) CamerasLayer(cameraList)
            ChevronPuck(state)
          },
      )
    }
  }
}
