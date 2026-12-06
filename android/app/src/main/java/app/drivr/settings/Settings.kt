package app.drivr.settings

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Map colours: light by day and dark at night (by the sun where you are), or always one of them. */
enum class MapTheme(@androidx.annotation.StringRes val labelRes: Int) {
  AUTO(app.drivr.R.string.map_theme_auto),
  DAY(app.drivr.R.string.map_theme_day),
  NIGHT(app.drivr.R.string.map_theme_night),
}

enum class Units(@androidx.annotation.StringRes val labelRes: Int) {
  METRIC(app.drivr.R.string.units_metric),
  IMPERIAL(app.drivr.R.string.units_imperial),
}

/** Everything the driver can switch. Defaults favour a calm screen: AR off, sound on. */
data class Settings(
    /** AR junction view available at all (camera). Off by default. */
    val arEnabled: Boolean = false,
    /** Open AR by itself ~300 m before each turn. Off by default. */
    val arAuto: Boolean = false,
    /**
     * AR: find the lane lines in the camera picture (on the phone): the blue lane on the car's
     * lane, which lane of the road the car is in, exact lane-change advice. On by default; off =
     * the overlay follows the pose alone and the lane advice plans for the worst case.
     */
    val arLaneDetection: Boolean = true,
    val voice: Boolean = true,
    /**
     * "Hey Drivr" voice commands. Off by default: needs the microphone and a speech model download
     * (~40 MB). Listens only while Drivr is on screen; recognition runs on the phone.
     */
    val voiceCommands: Boolean = false,
    val speedCameras: Boolean = true,
    val trafficOnMap: Boolean = true,
    val trafficAlerts: Boolean = true,
    val buildings3d: Boolean = true,
    val units: Units = Units.METRIC,
    /** Day or night map; Auto follows sunset and sunrise where the car is. */
    val mapTheme: MapTheme = MapTheme.AUTO,
    /** Music card reachable from the driving menu. Off by default to keep the drive calm. */
    val musicWhileDriving: Boolean = false,
    /** Offer a quicker way when a jam is ahead (the driver decides; never switches by itself). */
    val fasterRoutes: Boolean = true,
    /** Into Germany over a border checkpoint: offer a way around it and show live reports. */
    val borderChecks: Boolean = true,
    /** Always drive the route around border checkpoints, even when it is slower. Off by default. */
    val alwaysAvoidBorderChecks: Boolean = false,
    /** Always route around reported checks (police/traffic), even when slower. Off by default. */
    val alwaysAvoidChecks: Boolean = false,
    /** Route preferences, sent to Valhalla as costing options (strong avoidance, not a ban). */
    val avoidTolls: Boolean = false,
    val avoidMotorways: Boolean = false,
    val avoidFerries: Boolean = false,
    /** Developer: show the simulated Utrecht → Amersfoort test drive on the start screen. Off by default. */
    val showTestDrive: Boolean = false,
    /** Developer: write every trip's GPS and what the screen showed to a file (see TripRecorder). */
    val recordTrips: Boolean = false,
    /** Developer: with [recordTrips], also keep small grey AR camera frames for replaying lane detection. */
    val recordCameraFrames: Boolean = false,
    /** Live location sharing: the name the follower sees ("Joris"); blank = none. */
    val shareName: String = "",
    /** Live location sharing: ntfy server for the encrypted updates; blank = ntfy.sh. */
    val shareRelay: String = "",
)

/** Settings kept in SharedPreferences, exposed as a flow. */
class SettingsStore(context: Context) {
  private val prefs: SharedPreferences = context.getSharedPreferences("drivr_settings", Context.MODE_PRIVATE)
  private val _state = MutableStateFlow(read())
  val state: StateFlow<Settings> = _state.asStateFlow()

  fun update(change: (Settings) -> Settings) {
    val next = change(_state.value).let { if (!it.arEnabled) it.copy(arAuto = false) else it }
    _state.value = next
    prefs.edit()
        .putBoolean("arEnabled", next.arEnabled)
        .putBoolean("arAuto", next.arAuto)
        .putBoolean("arLaneDetection", next.arLaneDetection)
        .putBoolean("voice", next.voice)
        .putBoolean("voiceCommands", next.voiceCommands)
        .putBoolean("speedCameras", next.speedCameras)
        .putBoolean("trafficOnMap", next.trafficOnMap)
        .putBoolean("trafficAlerts", next.trafficAlerts)
        .putBoolean("buildings3d", next.buildings3d)
        .putString("units", next.units.name)
        .putString("mapTheme", next.mapTheme.name)
        .putBoolean("musicWhileDriving", next.musicWhileDriving)
        .putBoolean("fasterRoutes", next.fasterRoutes)
        .putBoolean("borderChecks", next.borderChecks)
        .putBoolean("alwaysAvoidBorderChecks", next.alwaysAvoidBorderChecks)
        .putBoolean("alwaysAvoidChecks", next.alwaysAvoidChecks)
        .putBoolean("avoidTolls", next.avoidTolls)
        .putBoolean("avoidMotorways", next.avoidMotorways)
        .putBoolean("avoidFerries", next.avoidFerries)
        .putBoolean("showTestDrive", next.showTestDrive)
        .putBoolean("recordTrips", next.recordTrips)
        .putBoolean("recordCameraFrames", next.recordCameraFrames)
        .putString("shareName", next.shareName)
        .putString("shareRelay", next.shareRelay)
        .apply()
    app.drivr.location.TripRecorder.enabled = next.recordTrips
    app.drivr.ar.FrameRecorder.enabled = next.recordTrips && next.recordCameraFrames
    DisplayUnits.imperial = next.units == Units.IMPERIAL
    RoutePreferences.set(next)
  }

  private fun read(): Settings {
    val d = Settings()
    return Settings(
            arEnabled = prefs.getBoolean("arEnabled", d.arEnabled),
            arAuto = prefs.getBoolean("arAuto", d.arAuto),
            arLaneDetection = prefs.getBoolean("arLaneDetection", d.arLaneDetection),
            voice = prefs.getBoolean("voice", d.voice),
            voiceCommands = prefs.getBoolean("voiceCommands", d.voiceCommands),
            speedCameras = prefs.getBoolean("speedCameras", d.speedCameras),
            trafficOnMap = prefs.getBoolean("trafficOnMap", d.trafficOnMap),
            trafficAlerts = prefs.getBoolean("trafficAlerts", d.trafficAlerts),
            buildings3d = prefs.getBoolean("buildings3d", d.buildings3d),
            musicWhileDriving = prefs.getBoolean("musicWhileDriving", d.musicWhileDriving),
            fasterRoutes = prefs.getBoolean("fasterRoutes", d.fasterRoutes),
            borderChecks = prefs.getBoolean("borderChecks", d.borderChecks),
            alwaysAvoidBorderChecks = prefs.getBoolean("alwaysAvoidBorderChecks", d.alwaysAvoidBorderChecks),
            alwaysAvoidChecks = prefs.getBoolean("alwaysAvoidChecks", d.alwaysAvoidChecks),
            avoidTolls = prefs.getBoolean("avoidTolls", d.avoidTolls),
            avoidMotorways = prefs.getBoolean("avoidMotorways", d.avoidMotorways),
            avoidFerries = prefs.getBoolean("avoidFerries", d.avoidFerries),
            showTestDrive = prefs.getBoolean("showTestDrive", d.showTestDrive),
            recordTrips = prefs.getBoolean("recordTrips", d.recordTrips),
            recordCameraFrames = prefs.getBoolean("recordCameraFrames", d.recordCameraFrames),
            shareName = prefs.getString("shareName", d.shareName) ?: "",
            shareRelay = prefs.getString("shareRelay", d.shareRelay) ?: "",
            units = runCatching { Units.valueOf(prefs.getString("units", d.units.name)!!) }.getOrDefault(d.units),
            mapTheme = runCatching { MapTheme.valueOf(prefs.getString("mapTheme", d.mapTheme.name)!!) }.getOrDefault(d.mapTheme),
        )
        .also {
          DisplayUnits.imperial = it.units == Units.IMPERIAL
          RoutePreferences.set(it)
          app.drivr.location.TripRecorder.enabled = it.recordTrips
          app.drivr.ar.FrameRecorder.enabled = it.recordTrips && it.recordCameraFrames
        }
  }
}

/** Read by the formatters, so every distance on screen follows the setting. */
object DisplayUnits {
  @Volatile var imperial: Boolean = false
}

/**
 * What to avoid, read by every route request (trip start, alternatives, reroutes), so a change in
 * Settings applies to the next route without rebuilding the routing client.
 */
object RoutePreferences {
  @Volatile var avoidTolls = false
  @Volatile var avoidMotorways = false
  @Volatile var avoidFerries = false

  fun set(s: Settings) {
    avoidTolls = s.avoidTolls
    avoidMotorways = s.avoidMotorways
    avoidFerries = s.avoidFerries
  }

  /**
   * Adds Valhalla `costing_options.auto.use_tolls/use_highways/use_ferries` (0 = avoid as much as
   * possible) to a route request body. Avoid, not exclude: when there is no other way (a ferry to an
   * island), Valhalla still finds a route instead of failing.
   */
  fun applyTo(body: org.json.JSONObject): org.json.JSONObject {
    if (!avoidTolls && !avoidMotorways && !avoidFerries) return body
    val costing = body.optString("costing", "auto").ifEmpty { "auto" }
    val all = body.optJSONObject("costing_options") ?: org.json.JSONObject().also { body.put("costing_options", it) }
    val opts = all.optJSONObject(costing) ?: org.json.JSONObject().also { all.put(costing, it) }
    if (avoidTolls) opts.put("use_tolls", 0.0)
    if (avoidMotorways) opts.put("use_highways", 0.0)
    if (avoidFerries) opts.put("use_ferries", 0.0)
    return body
  }
}
