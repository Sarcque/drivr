package app.drivr.car

import android.Manifest
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.util.Log
import androidx.car.app.CarAppService
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.Session
import androidx.car.app.navigation.NavigationManager
import androidx.car.app.validation.HostValidator
import androidx.core.content.ContextCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import app.drivr.AppModule
import app.drivr.R
import app.drivr.i18n.L10n
import app.drivr.places.Place
import com.stadiamaps.ferrostar.car.app.intent.CarAppMapIntent
import com.stadiamaps.ferrostar.car.app.intent.CarAppMapIntentParser
import com.stadiamaps.ferrostar.car.app.navigation.NavigationManagerBridge
import com.stadiamaps.ferrostar.car.app.navigation.TurnByTurnNotificationManager

/**
 * Drivr on Android Auto: the entry point the car's head unit binds to.
 *
 * Debug builds accept any host, so the Desktop Head Unit (DHU) and Android Auto in developer mode
 * can connect to a sideloaded APK. Other builds only accept Google's known Android Auto hosts.
 */
class DrivrCarAppService : CarAppService() {
  override fun createHostValidator(): HostValidator =
      if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) HostValidator.ALLOW_ALL_HOSTS_VALIDATOR
      else HostValidator.Builder(applicationContext).addAllowedHosts(androidx.car.app.R.array.hosts_allowlist_sample).build()

  override fun onCreateSession(): Session = DrivrCarSession()
}

/**
 * One connection to a car screen. It drives the same trip as the phone ([AppModule.navigation]):
 * start a route on either one and both follow it.
 */
class DrivrCarSession : Session() {
  private val viewModel get() = AppModule.navigation
  private var bridge: NavigationManagerBridge? = null
  private lateinit var mapScreen: CarNavigationScreen

  override fun onCreateScreen(intent: Intent): Screen {
    mapScreen = CarNavigationScreen(carContext)
    startGuidanceBridge()
    askForLocation()
    lifecycle.addObserver(
        object : DefaultLifecycleObserver {
          override fun onDestroy(owner: LifecycleOwner) {
            bridge?.stop()
            bridge = null
            viewModel.setCarOnScreen(false)
          }
        })
    // A "navigate to ..." from Google Assistant or another app may have opened Drivr.
    handleMapIntent(intent)
    return mapScreen
  }

  override fun onNewIntent(intent: Intent) {
    handleMapIntent(intent)
  }

  override fun onCarConfigurationChanged(newConfiguration: Configuration) {
    // Day/night follows the car (headlights); the map picks it up from here.
    CarMapState.carDark.value = carContext.isDarkMode
  }

  /**
   * Tells the car what the trip is doing (next turn, lanes, arrival time), for the instrument
   * cluster and head-up displays, and shows a turn notification while another app is on screen.
   * Ferrostar's bridge does the mapping.
   */
  private fun startGuidanceBridge() {
    bridge =
        NavigationManagerBridge(
                navigationManager = carContext.getCarService(NavigationManager::class.java),
                context = carContext,
                notificationManager =
                    TurnByTurnNotificationManager(
                        context = carContext,
                        smallIconRes = com.stadiamaps.ferrostar.composeui.R.drawable.notification_icon,
                    ),
                viewModel = viewModel,
                onStopNavigation = { viewModel.stopNavigation() },
                // The DHU's "autodrive" (and car simulators): drive the demo route.
                onAutoDriveEnabled = { if (!viewModel.navigationUiState.value.isNavigating()) viewModel.startDemoDrive() },
                isCarForeground = { mapScreen.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) },
            )
            .also { it.start(lifecycleScope) }
  }

  /** GPS comes from the phone. If Drivr was never allowed to use it, ask (the prompt is on the phone). */
  private fun askForLocation() {
    val fine = Manifest.permission.ACCESS_FINE_LOCATION
    if (ContextCompat.checkSelfPermission(carContext, fine) == PackageManager.PERMISSION_GRANTED) {
      viewModel.onLocationPermission(true)
      return
    }
    try {
      carContext.requestPermissions(listOf(fine, Manifest.permission.ACCESS_COARSE_LOCATION)) { granted, _ ->
        viewModel.onLocationPermission(fine in granted)
        if (fine !in granted) CarToast.makeText(carContext, L10n.s(R.string.car_location_needed), CarToast.LENGTH_LONG).show()
      }
    } catch (e: Exception) {
      Log.w(TAG, "Couldn't ask for location from the car", e)
      CarToast.makeText(carContext, L10n.s(R.string.car_location_needed), CarToast.LENGTH_LONG).show()
    }
  }

  private fun handleMapIntent(intent: Intent) {
    val parsed = runCatching { CarAppMapIntentParser.parse(intent) }.getOrNull() ?: return
    Log.i(TAG, "Map intent: $parsed")
    val screens = carContext.getCarService(androidx.car.app.ScreenManager::class.java)
    when (parsed) {
      is CarAppMapIntent.Navigate -> {
        val asStop = parsed.action == CarAppMapIntent.Navigate.Action.ADD_STOP
        when (val d = parsed.destination) {
          is CarAppMapIntent.Navigate.Destination.Coordinate ->
              CarActions.go(carContext, pin(d.location.lat, d.location.lng, d.label), asStop)
          is CarAppMapIntent.Navigate.Destination.Query ->
              screens.push(CarSearchScreen(carContext, initialQuery = d.query, pickFirst = true, asStop = asStop))
        }
      }
      is CarAppMapIntent.Search -> screens.push(CarSearchScreen(carContext, initialQuery = parsed.query))
      is CarAppMapIntent.Pin -> CarActions.go(carContext, pin(parsed.location.lat, parsed.location.lng, parsed.label), asStop = false)
      else -> Unit
    }
  }

  private fun pin(lat: Double, lon: Double, label: String?) =
      Place(id = "pin/$lat,$lon", name = label ?: L10n.format("%.5f, %.5f", lat, lon), category = null, lat = lat, lon = lon)

  companion object {
    private const val TAG = "DrivrCar"
  }
}
