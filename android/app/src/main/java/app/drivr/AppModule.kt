package app.drivr

import android.content.Context
import com.stadiamaps.ferrostar.core.AndroidTtsObserver
import com.stadiamaps.ferrostar.core.FerrostarCore
import com.stadiamaps.ferrostar.core.http.OkHttpClientProvider.Companion.toOkHttpClientProvider
import com.stadiamaps.ferrostar.core.location.NavigationLocationProvider
import com.stadiamaps.ferrostar.core.location.SimulatedLocationProvider
import com.stadiamaps.ferrostar.core.location.toAndroidLocation
import com.stadiamaps.ferrostar.core.service.FerrostarForegroundServiceManager
import com.stadiamaps.ferrostar.core.withJsonOptions
import app.drivr.cameras.SpeedCameraClient
import app.drivr.places.FranceFuelPrices
import app.drivr.places.FuelPriceRepository
import app.drivr.places.OverpassClient
import app.drivr.places.PhotonClient
import app.drivr.places.PlacesRepository
import app.drivr.offline.isOnline
import app.drivr.traffic.TrafficRepository
import java.time.Duration
import okhttp3.OkHttpClient
import uniffi.ferrostar.CourseFiltering
import uniffi.ferrostar.NavigationControllerConfig
import uniffi.ferrostar.RouteDeviationTracking
import uniffi.ferrostar.WaypointAdvanceMode
import uniffi.ferrostar.WellKnownRouteProvider
import uniffi.ferrostar.stepAdvanceDistanceEntryAndExit
import uniffi.ferrostar.stepAdvanceDistanceToEndOfStep
import uniffi.ferrostar.stepAdvanceDistanceFromStep
import uniffi.ferrostar.stepAdvanceOr
import uniffi.ferrostar.DeviationCalculationPolicy

/**
 * Hand-rolled dependency wiring. Every service here is free and open:
 * - Location: Android's own LocationManager (no Google Play Services), high accuracy, filtered,
 *   smoothed and bridged through tunnels by [app.drivr.location.DrivrLocationProvider].
 * - Routing: Valhalla (FOSS) over one or more servers, see BuildConfig.ROUTING_URLS and FailoverRouting.
 * - Map: MapLibre Native (FOSS) with Drivr's own style on OpenFreeMap tiles (style/ in the repo).
 * - Traffic: NDW open data (Dutch government, free, no key).
 */
object AppModule {
  /** Ends the trip the way the screen's own Stop does; set by the view model while it lives. */
  @Volatile var stopNavigation: (() -> Unit)? = null
  /** Where the current trip goes, for the notification; set by the view model. */
  @Volatile var destinationLabel: (() -> String?)? = null

  /**
   * One trip for the whole app: the phone screen and the Android Auto screen show and steer the
   * same view model, so a trip started on the phone continues in the car and the other way round.
   * It lives as long as the app process (not as long as one screen).
   */
  private val viewModels = androidx.lifecycle.ViewModelStore()
  val navigation: DrivrViewModel by lazy {
    androidx.lifecycle.ViewModelProvider.create(viewModels, androidx.lifecycle.ViewModelProvider.NewInstanceFactory())[DrivrViewModel::class]
  }

  private lateinit var appContext: Context
  val context: Context get() = appContext

  fun init(context: Context) {
    appContext = context.applicationContext
  }

  /** The phone's real position (high accuracy, filtered; see DrivrLocationProvider). */
  val liveLocation: app.drivr.location.DrivrLocationProvider by lazy {
    app.drivr.location.DrivrLocationProvider(appContext)
  }

  val locationProvider: NavigationLocationProvider by lazy {
    NavigationLocationProvider(
        liveProviding = liveLocation,
        simulatedProvider =
            SimulatedLocationProvider(
                warpFactor = 2u,
                initialLocation = DemoRoute.origin.toAndroidLocation(),
            ),
    )
  }

  private val httpClient by lazy {
    OkHttpClient.Builder().callTimeout(Duration.ofSeconds(20)).build().toOkHttpClientProvider()
  }

  /**
   * Every route request (trip start, alternatives, reroutes, detours) goes through here: the
   * configured servers in order, a slow one overtaken by the next after 2.5 s, a dead one skipped
   * for a minute, FOSSGIS as the last resort. See [app.drivr.routing.FailoverRouting].
   */
  val routing: app.drivr.routing.FailoverRouting by lazy {
    // Valhalla options: metric units, and ask for lane-level banner data (Ferrostar requests
    // OSRM-format output with banner instructions, which carry the per-lane indications).
    // Turn instructions and the spoken prompts come back in the app language.
    val options = mapOf("units" to "kilometers", "language" to app.drivr.i18n.L10n.valhallaLanguage())
    settings.state // loads the avoid settings into RoutePreferences before the first request
    app.drivr.routing.FailoverRouting(
        endpoints = app.drivr.routing.RoutingConfig.parse(BuildConfig.ROUTING_URLS),
        adapterFor = { endpoint ->
          uniffi.ferrostar.RouteAdapter.fromWellKnownRouteProvider(
              WellKnownRouteProvider.Valhalla(endpoint.url, "auto").withJsonOptions(options))
        },
        http =
            OkHttpClient.Builder()
                .connectTimeout(Duration.ofSeconds(4))
                .readTimeout(Duration.ofSeconds(15))
                .build(),
    )
  }

  val ferrostarCore: FerrostarCore by lazy {
    FerrostarCore(
        routeProvider = com.stadiamaps.ferrostar.core.RouteProvider.CustomProvider(routing),
        httpClient = httpClient,
        // Ferrostar gets the fixes map-matched onto the route (see RouteMatcher); everything
        // else in the app reads [locationProvider] directly.
        locationProvider = matchedLocation,
        foregroundServiceManager =
            FerrostarForegroundServiceManager(
                appContext, app.drivr.nav.DrivrNotificationBuilder(appContext)),
        navigationControllerConfig =
            NavigationControllerConfig(
                WaypointAdvanceMode.WaypointWithinRange(100.0),
                // Next instruction when the car reaches the end of the step and moves on (as
                // before), OR as soon as it is on a later step of the route. The second one keeps
                // the trip going at motorway speed, when the 30 m window around the end of a step
                // is driven through between two fixes.
                stepAdvanceOr(
                    listOf(
                        stepAdvanceDistanceEntryAndExit(30u, 5u, ACCURACY_M),
                        stepAdvanceDistanceFromStep(OFF_STEP_M.toInt().toUShort(), ACCURACY_M, DeviationCalculationPolicy.WHILE_ON_ROUTE),
                    )),
                // The last turns before the destination: the same, with a wider window than 10 m.
                stepAdvanceOr(
                    listOf(
                        stepAdvanceDistanceToEndOfStep(25u, ACCURACY_M),
                        stepAdvanceDistanceFromStep(OFF_STEP_M.toInt().toUShort(), ACCURACY_M, DeviationCalculationPolicy.WHILE_ON_ROUTE),
                    )),
                // Fixes reach the core already checked by the RouteMatcher (they only leave the
                // route after 3 s away from it), so it may trust fixes up to 40 m accuracy: at
                // speed many phones report 15-30 m, and with 15 m the core never noticed leaving
                // the route (and kept the car pinned to the old step).
                RouteDeviationTracking.StaticThreshold(ACCURACY_M, OFF_STEP_M),
                CourseFiltering.SNAP_TO_ROUTE,
            ),
    ).apply {
      // "On a later step" is no reason to fetch a new route: the step advance above catches up.
      // Only being off the route altogether is.
      deviationHandler =
          com.stadiamaps.ferrostar.core.RouteDeviationHandler { _, deviation, waypoints ->
            if (deviation is uniffi.ferrostar.DeviationKind.OffStepOnRoute) {
              com.stadiamaps.ferrostar.core.CorrectiveAction.DoNothing
            } else {
              com.stadiamaps.ferrostar.core.CorrectiveAction.GetNewRoutes(waypoints)
            }
          }
      // No reroute storms when GPS is bad: at most one new route every 8 s, and 150 m apart.
      minimumTimeBeforeRecalculation = kotlin.time.Duration.parse("8s")
      minimumMovementBeforeRecalculation = 150.0
    }
  }

  /** Same fixes, put on the route line while driving it: only the navigation core reads these. */
  val matchedLocation: app.drivr.location.MatchedLocationProvider by lazy {
    app.drivr.location.MatchedLocationProvider(locationProvider)
  }

  /** Fixes worse than this don't advance steps or count as leaving the route, m. */
  private val ACCURACY_M: UShort = 40u
  /** Further than this from the current step = on another step, or off the route, m. */
  private const val OFF_STEP_M = 50.0

  /** The same routing, asking for up to three alternatives (trip start and jam checks). */
  val alternativeRoutes: AlternativeRoutesClient by lazy { AlternativeRoutesClient(routing) }

  /** Live border-check reports from the Autobahn GmbH open traffic API (free, no key). */
  val borderReports: app.drivr.traffic.BorderReportsClient by lazy {
    app.drivr.traffic.BorderReportsClient(OkHttpClient.Builder().callTimeout(Duration.ofSeconds(6)).build())
  }

  /** Live Dutch traffic from NDW open data (free, no key). */
  val traffic: TrafficRepository by lazy {
    TrafficRepository(OkHttpClient.Builder().callTimeout(Duration.ofSeconds(30)).build())
  }

  /** Fixed speed cameras and average-speed sections from OSM, along the route. */
  val speedCameras: SpeedCameraClient by lazy {
    // Other mirror order and one server at a time, so these long background queries leave the
    // main server free for the driver's own searches.
    SpeedCameraClient(
        OverpassClient(
            OkHttpClient.Builder()
                .callTimeout(Duration.ofSeconds(45))
                .addInterceptor { chain ->
                  chain.proceed(chain.request().newBuilder().header("User-Agent", PhotonClient.USER_AGENT).build())
                }
                .build(),
            endpoints = OverpassClient.BACKGROUND_ENDPOINTS,
            parallel = 1,
            staggerMs = 50_000,
        ))
  }

  /** Places: OSM via Overpass, typed search via Photon, official fuel prices where published. */
  val places: PlacesRepository by lazy {
    val http =
        OkHttpClient.Builder()
            .connectTimeout(Duration.ofSeconds(4))
            .readTimeout(Duration.ofSeconds(9))
            .callTimeout(Duration.ofSeconds(10))
            .addInterceptor { chain ->
              // OSM services ask clients to identify themselves.
              chain.proceed(chain.request().newBuilder().header("User-Agent", PhotonClient.USER_AGENT).build())
            }
            .build()
    PlacesRepository(
        OverpassClient(http),
        PhotonClient(http),
        FuelPriceRepository(listOf(FranceFuelPrices(http))),
        offline = offlineSearch,
        online = { appContext.isOnline() },
    )
  }

  /** Search indexes of the downloaded map areas (files only: no MapLibre needed to read them). */
  val searchIndexFiles: app.drivr.offline.SearchIndexFiles by lazy {
    app.drivr.offline.SearchIndexFiles(java.io.File(appContext.filesDir, "offline"))
  }

  val offlineSearch: app.drivr.offline.OfflineSearch by lazy { app.drivr.offline.OfflineSearch { searchIndexFiles.indexes() } }

  /** Downloaded map areas (Settings › Offline maps). Touch it on the main thread first: MapLibre. */
  val offlineMaps: app.drivr.offline.OfflineMaps by lazy { app.drivr.offline.OfflineMaps(appContext, searchIndexFiles) }

  /** Home, work and recent destinations (on the phone only). */
  val savedPlaces: app.drivr.places.SavedPlacesStore by lazy { app.drivr.places.SavedPlacesStore(appContext) }

  /** The driver's own stars, notes and photos per place; on the phone only. */
  val placeNotes: app.drivr.places.PlaceNotesStore by lazy { app.drivr.places.PlaceNotesStore(appContext) }

  /** Photos (Wikimedia, Panoramax) and reviews (Mangrove) for a place: open sources, no keys. */
  val placeInfo: app.drivr.places.PlaceInfoClient by lazy {
    app.drivr.places.PlaceInfoClient(
        OkHttpClient.Builder().connectTimeout(Duration.ofSeconds(4)).callTimeout(Duration.ofSeconds(8)).build())
  }

  /** Images for place cards, cached in memory. */
  val images: app.drivr.ui.ImageLoader by lazy {
    app.drivr.ui.ImageLoader(
        OkHttpClient.Builder()
            .connectTimeout(Duration.ofSeconds(4))
            .callTimeout(Duration.ofSeconds(12))
            .addInterceptor { chain ->
              chain.proceed(chain.request().newBuilder().header("User-Agent", app.drivr.places.PlaceInfoClient.USER_AGENT).build())
            }
            .build())
  }

  /** Live location sharing: end-to-end encrypted positions through a public ntfy relay. */
  val liveSharer: app.drivr.share.LiveSharer by lazy {
    app.drivr.share.LiveSharer(
        OkHttpClient.Builder().connectTimeout(Duration.ofSeconds(5)).callTimeout(Duration.ofSeconds(10)).build(),
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO),
    )
  }

  val settings: app.drivr.settings.SettingsStore by lazy { app.drivr.settings.SettingsStore(appContext) }

  /** Now-playing and play/pause/skip for whatever music app is playing (needs notification access). */
  val music: app.drivr.music.MusicController by lazy { app.drivr.music.MusicController(appContext) }

  val ttsObserver: AndroidTtsObserver by lazy { AndroidTtsObserver(appContext) }

  /** "Hey Drivr": offline speech models and the microphone listener (only used when switched on). */
  val voice: app.drivr.voice.VoiceEngine by lazy {
    app.drivr.voice.VoiceEngine(appContext, OkHttpClient.Builder().readTimeout(Duration.ofSeconds(60)).build())
  }

  /** The navigation voice's engine, so voice commands can tell when Drivr itself is talking. */
  @Volatile var tts: android.speech.tts.TextToSpeech? = null
  @Volatile private var lastSpokeMs = 0L

  /** True while Drivr is speaking and briefly after, so the recogniser doesn't hear Drivr's own voice. */
  fun drivrIsSpeaking(): Boolean {
    val now = android.os.SystemClock.elapsedRealtime()
    if (tts?.isSpeaking == true) lastSpokeMs = now
    return now - lastSpokeMs < 700
  }
}
