package app.drivr.ui

import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import app.drivr.i18n.TestStrings
import app.drivr.i18n.XmlStrings
import app.drivr.offline.OfflineMapsState
import app.drivr.offline.OfflineRegions
import app.drivr.offline.RegionPhase
import app.drivr.offline.RegionState
import app.drivr.settings.Settings
import com.android.resources.Density
import org.junit.After
import org.junit.Rule
import org.junit.Test

/** Settings › Offline maps at the size of Joris's phone: areas on the phone, areas to add, Settings row. */
class OfflineMapsScreenshotTest {
  init {
    TestStrings.install()
  }

  private val device = DeviceConfig.PIXEL_6.copy(screenWidth = 1220, screenHeight = 2712, xdpi = 480, ydpi = 480, density = Density.XXHIGH)

  @get:Rule
  val paparazzi = Paparazzi(deviceConfig = device, showSystemUi = false, maxPercentDifference = 0.1)

  @After
  fun englishAgain() = TestStrings.install()

  private val day = 1_764_979_200_000L // 6 Dec 2025, fixed for the screenshot

  private val state =
      OfflineMapsState(
          regions = listOf(
              RegionState(OfflineRegions.byId("nl-ut")!!, RegionPhase.READY, 1f, mapBytes = 61_000_000, searchBytes = 11_000_000, addresses = 612_000, names = 41_000, downloadedAtMs = day),
              RegionState(OfflineRegions.byId("nl-ge")!!, RegionPhase.DOWNLOADING, 0.42f, mapBytes = 58_000_000, downloadedAtMs = day),
              RegionState(OfflineRegions.byId("nl-nh")!!, RegionPhase.INDEXING, 0.63f, mapBytes = 102_000_000, downloadedAtMs = day),
          ),
          wifiOnly = true, onWifi = true, freeBytes = 23_400_000_000,
      )

  @Test fun offlineMaps() = paparazzi.snapshot { OfflineMapsScreen(state, OfflineMapsActions(), {}) }

  @Test fun offlineMapsWaitingForWifiNl() {
    TestStrings.install(XmlStrings("values-nl"))
    paparazzi.unsafeUpdateConfig(deviceConfig = device.copy(locale = "nl"))
    val s = state.copy(onWifi = false, regions = state.regions.map { if (it.def.id == "nl-ge") it.copy(phase = RegionPhase.WAITING_WIFI) else it })
    paparazzi.snapshot { OfflineMapsScreen(s, OfflineMapsActions(), {}) }
  }

  @Test fun settingsRow() = paparazzi.snapshot { SettingsScreen(Settings(), {}, {}, offline = state.copy(regions = state.regions.take(1))) }
}
