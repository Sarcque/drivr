package app.drivr.ar

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.drivr.R
import app.drivr.nav.RouteStanding
import app.drivr.ui.Drivr
import app.drivr.ui.RouteStandingCard
import app.drivr.ui.Standing
import app.drivr.ui.formatDistance
import app.drivr.ui.MOTORWAY_HEADS_UP_M
import app.drivr.ui.laneChangeStartM
import app.drivr.ui.laneChangesNeeded
import app.drivr.ui.laneHint
import com.stadiamaps.ferrostar.composeui.views.components.maneuver.ManeuverImage
import com.stadiamaps.ferrostar.core.NavigationUiState
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.hypot
import kotlin.math.max
import uniffi.ferrostar.VisualInstructionContent

/** The route carpet: one strong, saturated blue that reads on any road, day or night. */
internal val CarpetBlue = Color(0xFF1F6BFF)
private val CarpetEdge = Color(0xFFBFD6FF)

/**
 * Half the carpet's width: 2.8 m in all, a bit narrower than a lane, so the lane lines on either
 * side stay visible and a small sideways error doesn't put it over the next lane.
 */
internal const val CARPET_HALF_WIDTH_M = 1.4

/** Where the route is, relative to the car, at the moment of the last GPS fix. */
internal class ArScene(
    /** Route ahead in local metres, 2 m steps, starting at the car (origin). */
    val ahead: List<Enu>,
    /** Metres along [ahead] to the next maneuver. */
    val maneuverAtM: Double?,
    val speedMps: Double,
    /** Compass direction of the route at the car; heading fallback before the sensors settle. */
    val routeHeadingDeg: Double,
    /** When the fix arrived (System.nanoTime), for moving the car on between fixes. */
    val fixNanos: Long,
)

/** Age of a fix by its own clock, 0-1.5 s (a phone clock a bit off can't make it silly). */
internal fun fixAgeNanos(taken: java.time.Instant?): Long {
  taken ?: return 0L
  val ms = System.currentTimeMillis() - taken.toEpochMilli()
  return ms.coerceIn(0L, 1500L) * 1_000_000L
}

/**
 * The scene moved on to [nowNanos]: the car advanced along the route at its last known speed
 * (at most 2.5 s worth, so a lost fix doesn't run away), re-centred on the car.
 */
internal fun ArScene.at(nowNanos: Long): Pair<List<Enu>, Double?> {
  val dt = ((nowNanos - fixNanos) / 1e9).coerceIn(0.0, 2.5)
  val s = speedMps * dt
  if (s < 0.05) return ahead to maneuverAtM
  return reOrigin(sliceAlong(ahead, s)) to maneuverAtM?.minus(s)
}

/**
 * AR view: the live camera with the route laid on the road as a solid blue carpet, chevrons
 * flowing along it and a big arrow at the turn.
 *
 * How it stays on the road (no ARCore, no Play Services):
 * - Heading: gyroscope at frame rate, anchored to the route's own direction at the car (the car
 *   drives along the road it is on); GPS course only before there is a route.
 * - Tilt: gravity sensor, slowly averaged and frozen while braking, accelerating or cornering.
 * - Mount: the camera image itself. On straight stretches the road's vanishing point (where lane
 *   lines meet) is straight ahead of the car, so its offset from the image centre is how the phone
 *   is turned and tilted on its mount. That is learned within seconds and corrects the overlay.
 * - Between GPS fixes the car is moved along the route at its speed, so nothing jumps.
 *
 * - The driver can drag the blue lane onto their lane; that is kept for next time.
 * - When the pose can't be right (camera aimed at the dashboard, weak GPS, the route not in
 *   front of the camera), nothing is drawn rather than something wrong.
 *
 * Going the wrong way turns the whole view red with a U-turn sign; leaving the route turns it
 * amber with an arrow towards the route.
 */
@Composable
fun ArJunctionView(
    ui: NavigationUiState,
    standing: RouteStanding,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    /** Settings › Lane detection with the camera. */
    laneDetection: Boolean = true,
    /** Lanes at the next maneuver (OSM turn:lanes), left to right. */
    lanes: List<uniffi.ferrostar.LaneInfo> = emptyList(),
) {
  val context = LocalContext.current
  var hasCamera by remember {
    mutableStateOf(
        ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
    )
  }
  val launcher =
      rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        hasCamera = it
        if (!it) onClose()
      }
  LaunchedEffect(Unit) { if (!hasCamera) launcher.launch(Manifest.permission.CAMERA) }

  var fovDeg by remember { mutableStateOf(68.0) }
  val engine = remember { ArPoseEngine({ fovDeg }) }
  RegisterPoseSensors(engine)
  LaunchedEffect(laneDetection) { engine.laneLockEnabled = laneDetection }
  // Lanes ahead: the wide lane scan runs while their advice is (nearly) on screen.
  val distanceToManeuver = ui.progress?.distanceToNextManeuver
  val lanesStart = laneChangeStartM(laneChangesNeeded(lanes))
  LaunchedEffect(lanes, distanceToManeuver) {
    engine.activeLanes = lanes.map { it.active }
    engine.distanceToManeuverM = distanceToManeuver
    engine.lanesMatter = lanes.isNotEmpty() && (distanceToManeuver ?: Double.MAX_VALUE) <= lanesStart + MOTORWAY_HEADS_UP_M + 500.0
  }
  // Which lane the camera sees the car in, for the lane strip and the carpet. Polled: it changes
  // a few times a second at most.
  var laneMove by remember { mutableStateOf<LaneMove?>(null) }
  LaunchedEffect(engine, lanes) {
    while (true) {
      laneMove = if (lanes.isEmpty()) null else laneMove(lanes.map { it.active }, engine.lanePosition())
      kotlinx.coroutines.delay(300)
    }
  }
  val latestMove by rememberUpdatedState(laneMove)
  val latestDistance by rememberUpdatedState(distanceToManeuver)
  // The carpet's lead into the next lane, eased so it slides over instead of jumping.
  val laneStepAnim = remember { doubleArrayOf(0.0, 0.0) } // value, last frame nanos
  // The driver's own alignment survives closing AR and restarting the app: a mount stays put.
  val prefs = remember { context.getSharedPreferences("drivr_ar", android.content.Context.MODE_PRIVATE) }
  LaunchedEffect(engine) {
    if (prefs.contains("yaw")) engine.setManual(prefs.getFloat("yaw", 0f).toDouble(), prefs.getFloat("pitch", 0f).toDouble())
  }

  // Where the car is along the route, filtered for what GPS really does at speed (missing speed,
  // jumps, gaps): the carpet moves smoothly with the car and never jumps back.
  val geometry = ui.routeGeometry
  val follower =
      remember(geometry) {
        geometry?.takeIf { it.size >= 2 }?.let { g -> ArRouteFollower(g.map { LatLng(it.lat, it.lng) }) }
      }
  LaunchedEffect(ui.location, follower) {
    val loc = ui.location ?: return@LaunchedEffect
    follower ?: return@LaunchedEffect
    val now = System.nanoTime()
    follower.onFix(
        p = LatLng(loc.coordinates.lat, loc.coordinates.lng),
        accuracyM = loc.horizontalAccuracy,
        speedMps = loc.speed?.value,
        courseDeg = loc.courseOverGround?.degrees?.toDouble(),
        // The fix is already a little old when it gets here (GPS chip, snapping): count from when
        // it was taken, or the car is drawn behind where it is.
        takenNanos = now - fixAgeNanos(loc.timestamp),
        fixTimeMs = loc.timestamp.toEpochMilli(),
        distanceToManeuverM = ui.progress?.distanceToNextManeuver,
        distanceRemainingM = ui.progress?.distanceRemaining,
    )
    engine.onFix(loc.courseOverGround?.degrees?.toDouble(), follower.odometer.speedMps())
    follower.frame(now - (engine.cameraLatencyS * 1e9).toLong())?.let { engine.routeStraightAhead = isStraight(it.ahead) }
  }

  // A wrong-way or off-route verdict from one bad fix shouldn't flash the view red: it has to
  // hold for a moment. Back on route counts at once.
  val latestStanding by rememberUpdatedState(standing)
  var settledStanding by remember { mutableStateOf<RouteStanding>(RouteStanding.OnRoute) }
  LaunchedEffect(standing::class) {
    if (standing !is RouteStanding.OnRoute) kotlinx.coroutines.delay(STANDING_DEBOUNCE_MS)
    settledStanding = latestStanding
  }
  // Once shown, it follows the live details (distance, direction to the route).
  val shownStanding = if (settledStanding !is RouteStanding.OnRoute && standing !is RouteStanding.OnRoute) standing else settledStanding

  // Frame clock: read only inside the draw lambda, so each frame redraws without recomposing.
  var frameNanos by remember { mutableLongStateOf(System.nanoTime()) }
  LaunchedEffect(Unit) { while (true) withFrameNanos { frameNanos = System.nanoTime() } }

  var viewSize by remember { mutableStateOf(IntSize.Zero) }
  var track by remember { mutableStateOf(ArTrack.FINE_TUNING) }
  LaunchedEffect(follower) {
    while (true) {
      // Hidden only when the position is really unknown: no fix that fits for a long while.
      // A rough fix or two at speed doesn't blank the view any more.
      val lost = follower == null || follower.odometer.lost(System.nanoTime())
      track = engine.track(if (lost) Double.POSITIVE_INFINITY else null)
      kotlinx.coroutines.delay(400)
    }
  }
  var dragging by remember { mutableStateOf(false) }
  // Animation clocks for the turn arrow, the sign and the carpet's pulse (see ArAnim).
  val animClock = remember { ArAnimClock() }
  // When the overlay started drawing (frame clock), for its fade-in; a plain holder, set while drawing.
  val drawingSince = remember { longArrayOf(0L) }
  val maneuverKey = ui.remainingSteps?.size to ui.visualInstruction?.primaryContent?.text

  Box(modifier.fillMaxSize().background(Color.Black).onSizeChanged { viewSize = it }) {
    if (hasCamera) CameraWithRoadTracking(engine, onFov = { fovDeg = it }, Modifier.fillMaxSize())

    if (follower != null && viewSize.width > 0) {
      // Drag to slide the blue lane onto your lane (sideways = phone's turn on the mount, up and
      // down = its tilt); double-tap to hand it back to automatic.
      val focalPx = (max(viewSize.width, viewSize.height) / 2.0) / kotlin.math.tan(Math.toRadians(fovDeg) / 2.0)
      Canvas(
          Modifier.fillMaxSize()
              .pointerInput(engine) {
                detectDragGestures(
                    onDragStart = {
                      dragging = true
                      val (y, pb) = engine.offsets()
                      engine.setManual(y, pb)
                    },
                    onDragEnd = {
                      dragging = false
                      engine.manualOffsets()?.let { (y, pb) ->
                        prefs.edit().putFloat("yaw", y.toFloat()).putFloat("pitch", pb.toFloat()).apply()
                      }
                    },
                    onDragCancel = { dragging = false },
                ) { change, d ->
                  change.consume()
                  val (y, pb) = engine.offsets()
                  engine.setManual(
                      y - Math.toDegrees(atan(d.x / focalPx)),
                      pb - Math.toDegrees(atan(d.y / focalPx)),
                  )
                }
              }
              .pointerInput(engine) {
                detectTapGestures(
                    onDoubleTap = {
                      engine.clearManual()
                      prefs.edit().remove("yaw").remove("pitch").apply()
                    })
              }) {
        val now = frameNanos
        // For the moment the camera picture on screen was taken, like the pose.
        val frame = follower.frame(now - (engine.cameraLatencyS * 1e9).toLong()) ?: return@Canvas
        val raw = frame.ahead
        val maneuverAt = frame.maneuverAtM
        val routeHeading = routeHeadingAtCar(raw, bearingDeg(raw.first(), raw[minOf(5, raw.lastIndex)]))
        engine.routeLine = raw
        // Onto the lane the camera sees.
        val inLane = shiftSideways(raw, routeHeading, engine.laneShiftM())
        // Time to move over (the camera knows which lane we're in): the carpet leads one lane
        // across, as a lane change drawn on the road, starting 12 m ahead and done about 2 s further on.
        val step = carpetLaneStep(latestMove, latestDistance, lanesStart)
        val dtA = if (laneStepAnim[1] == 0.0) 0.0 else ((now - laneStepAnim[1]) / 1e9).coerceIn(0.0, 0.1)
        laneStepAnim[1] = now.toDouble()
        laneStepAnim[0] += (step - laneStepAnim[0]).coerceIn(-dtA, dtA)
        val lead = laneStepAnim[0] * engine.laneWidthM()
        val rampFrom = 12.0
        val line = if (abs(lead) < 0.02) inLane else shiftRamp(inLane, lead, rampFrom, rampFrom + maxOf(25.0, follower.odometer.speedMps() * 2.2))
        val projector = ArProjector(engine.pose(routeHeading), size.width, size.height, fovDeg)
        val t = if (dragging) ArTrack.MANUAL else track
        // Chevrons fixed to the road (they pass under the car like the lane dashes do), which is what
        // makes the carpet look painted on the road instead of floating in front of the camera.
        val phase = (CHEVRON_GAP_M - frame.s % CHEVRON_GAP_M) % CHEVRON_GAP_M
        val anim = animClock.at(now, maneuverKey, maneuverAt)
        // The whole overlay fades in when it starts drawing, instead of popping on.
        if (!t.draws) drawingSince[0] = 0L else if (drawingSince[0] == 0L) drawingSince[0] = now
        val fadeIn = if (drawingSince[0] == 0L) 0f else ((now - drawingSince[0]) / 400e6f).coerceIn(0f, 1f)
        if (fadeIn < 1f) {
          drawContext.canvas.saveLayer(androidx.compose.ui.geometry.Rect(0f, 0f, size.width, size.height),
              androidx.compose.ui.graphics.Paint().apply { alpha = fadeIn })
          drawArRoute(line, maneuverAt, shownStanding, projector, phaseM = phase, track = t, anim = anim)
          drawContext.canvas.restore()
        } else {
          drawArRoute(line, maneuverAt, shownStanding, projector, phaseM = phase, track = t, anim = anim)
        }
        if (dragging) drawAlignGuide(projector, line)
      }
    }
    if (shownStanding !is RouteStanding.OnRoute) StandingTint(shownStanding)

    ArChrome(
        maneuver = ui.visualInstruction?.primaryContent,
        distanceToManeuver = ui.progress?.distanceToNextManeuver,
        standing = shownStanding,
        rerouting = ui.isCalculatingNewRoute == true,
        track = track,
        dragging = dragging,
        cameraOk = hasCamera,
        onClose = onClose,
        lanes = lanes,
        laneMove = laneMove,
        lanesPaused = laneDetection && engine.lanesPausedForHeat,
    )
  }
}

/** Gravity, gyroscope -> [engine], while in composition. */
@Composable
private fun RegisterPoseSensors(engine: ArPoseEngine) {
  val tilt by rememberDeviceTilt()
  LaunchedEffect(tilt) { engine.onTilt(tilt) }
  val context = LocalContext.current
  DisposableEffect(engine) {
    val sm = context.getSystemService(android.content.Context.SENSOR_SERVICE) as android.hardware.SensorManager
    val gyro = sm.getDefaultSensor(android.hardware.Sensor.TYPE_GYROSCOPE)
    val gravitySensor = sm.getDefaultSensor(android.hardware.Sensor.TYPE_GRAVITY)
    val g = floatArrayOf(0f, 0f, 9.81f)
    var lastNs = 0L
    val listener =
        object : android.hardware.SensorEventListener {
          override fun onSensorChanged(e: android.hardware.SensorEvent) {
            when (e.sensor.type) {
              android.hardware.Sensor.TYPE_GRAVITY -> e.values.copyInto(g, 0, 0, 3)
              android.hardware.Sensor.TYPE_GYROSCOPE -> {
                if (lastNs != 0L) {
                  val rate = headingRateDegPerS(g[0], g[1], g[2], e.values[0], e.values[1], e.values[2])
                  engine.onGyro(rate, (e.timestamp - lastNs) / 1e9)
                  engine.onTiltRate(tiltRateDegPerS(g[0], g[1], g[2], e.values[0], e.values[1], e.values[2]))
                }
                lastNs = e.timestamp
              }
            }
          }

          override fun onAccuracyChanged(s: android.hardware.Sensor?, accuracy: Int) {}
        }
    gravitySensor?.let { sm.registerListener(listener, it, android.hardware.SensorManager.SENSOR_DELAY_GAME) }
    gyro?.let { sm.registerListener(listener, it, android.hardware.SensorManager.SENSOR_DELAY_GAME) }
    onDispose { sm.unregisterListener(listener) }
  }
}

/**
 * Camera preview plus a small analysis stream (about 5 frames a second, 640x480) in which we find
 * the road's vanishing point and feed it to [engine].
 */
@OptIn(ExperimentalCamera2Interop::class)
@Composable
private fun CameraWithRoadTracking(engine: ArPoseEngine, onFov: (Double) -> Unit, modifier: Modifier) {
  val context = LocalContext.current
  val lifecycleOwner = LocalLifecycleOwner.current
  val executor = remember { Executors.newSingleThreadExecutor() }
  DisposableEffect(Unit) { onDispose { executor.shutdown() } }
  AndroidView(
      modifier = modifier,
      factory = { ctx ->
        val view = PreviewView(ctx).apply { scaleType = PreviewView.ScaleType.FILL_CENTER }
        val providerFuture = ProcessCameraProvider.getInstance(ctx)
        providerFuture.addListener(
            {
              val provider = providerFuture.get()
              // Preview and analysis both 4:3 (the full sensor): the pose maths assumes both see the
              // same field of view along the long side.
              val fourThree =
                  androidx.camera.core.resolutionselector.ResolutionSelector.Builder()
                      .setAspectRatioStrategy(
                          androidx.camera.core.resolutionselector.AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                      .build()
              val preview =
                  Preview.Builder().setResolutionSelector(fourThree).build().also { it.surfaceProvider = view.surfaceProvider }
              val estimator = VanishingPointEstimator()
              val laneDetector = LaneDetector()
              val scanner = RoadLineScanner()
              var lastMs = 0L
              var lumaBuf: ByteArray? = null
              var hiBuf: FloatArray? = null
              // Battery and heat: how often and how much to analyse, looked at every few seconds.
              val power = ctx.getSystemService(android.content.Context.POWER_SERVICE) as android.os.PowerManager
              var budget = CameraBudget.of(0, false, engine.laneLockEnabled, engine.lanesMatter)
              var budgetMs = 0L
              val analysis =
                  ImageAnalysis.Builder()
                      .setResolutionSelector(
                          androidx.camera.core.resolutionselector.ResolutionSelector.Builder()
                              .setAspectRatioStrategy(
                                  androidx.camera.core.resolutionselector.AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                              .setResolutionStrategy(
                                  androidx.camera.core.resolutionselector.ResolutionStrategy(
                                      android.util.Size(640, 480),
                                      androidx.camera.core.resolutionselector.ResolutionStrategy
                                          .FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER))
                              .build())
                      .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                      .build()
              analysis.setAnalyzer(executor) { image ->
                image.use {
                  val now = System.currentTimeMillis()
                  if (now - budgetMs > 3000) {
                    budgetMs = now
                    val thermal = if (android.os.Build.VERSION.SDK_INT >= 29) power.currentThermalStatus else 0
                    budget = CameraBudget.of(thermal, power.isPowerSaveMode, engine.laneLockEnabled, engine.lanesMatter)
                    engine.lanesPausedForHeat = thermal >= 3
                  }
                  if (now - lastMs < budget.intervalMs) return@use
                  lastMs = now
                  val plane = it.planes[0]
                  val buf = plane.buffer
                  // One buffer for the whole session: a fresh 300 kB array 5 times a second kept the
                  // garbage collector busy, which shows as stutter while driving.
                  val n = buf.remaining()
                  val bytes = lumaBuf?.takeIf { b -> b.size == n } ?: ByteArray(n).also { b -> lumaBuf = b }
                  buf.get(bytes)
                  val img = uprightLuma(bytes, it.width, it.height, plane.rowStride, it.imageInfo.rotationDegrees)
                  estimator.estimate(img)?.let { vp ->
                    engine.onVanishingPoint(vp, img.width.toFloat() / img.height)
                  }
                  // Lane lines, laid out along the route with the pose we draw with.
                  val pose = engine.peekPose()
                  val heading = engine.routeHeading()
                  if (pose != null && heading != null && budget.laneLines) {
                    val route = engine.routeLine
                    val m = laneDetector.detect(img, pose, engine.fovDeg(), heading, route, engine.laneWidthM())
                    engine.onLane(m)
                    if (budget.laneScan) {
                      // Which lane of the road: every line across it, on the full-size picture
                      // (dashes 15-20 m ahead are only a few pixels long).
                      val hi = uprightLuma(bytes, it.width, it.height, plane.rowStride, it.imageInfo.rotationDegrees,
                          longSide = minOf(640, maxOf(it.width, it.height)), reuse = hiBuf)
                      hiBuf = hi.pixels
                      val scanPose = pose.copy(pitchDownDeg = pose.pitchDownDeg + (m?.pitchErrorDeg ?: 0.0).coerceIn(-3.0, 3.0))
                      engine.onRoadScan(scanner.scan(hi, scanPose, engine.fovDeg(), heading, route))
                      if (FrameRecorder.wants(android.os.SystemClock.elapsedRealtime())) {
                        FrameRecorder.offer(android.os.SystemClock.elapsedRealtime(), hi, scanPose, engine.fovDeg(), heading, route,
                            engine.speed(), engine.laneWidthM(), engine.activeLanes, engine.distanceToManeuverM, engine.lanePosition())
                      }
                    } else {
                      engine.onRoadScan(null)
                    }
                  }
                }
              }
              provider.unbindAll()
              val camera =
                  provider.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
              // Real field of view from the lens and sensor, instead of a typical value.
              runCatching {
                    val info = Camera2CameraInfo.from(camera.cameraInfo)
                    val focal =
                        info.getCameraCharacteristic(
                                android.hardware.camera2.CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
                            ?.firstOrNull()
                    val sensor =
                        info.getCameraCharacteristic(
                            android.hardware.camera2.CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
                    // Only the active part of the sensor makes the picture.
                    val pixels =
                        info.getCameraCharacteristic(
                            android.hardware.camera2.CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE)
                    val active =
                        info.getCameraCharacteristic(
                            android.hardware.camera2.CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
                    val activeFraction =
                        if (pixels != null && active != null && pixels.width > 0)
                            (active.width().toFloat() / pixels.width).coerceIn(0.5f, 1f)
                        else 1f
                    if (focal != null && sensor != null && focal > 0f) {
                      val long = max(sensor.width, sensor.height) * activeFraction
                      Math.toDegrees(2.0 * atan(long / (2.0 * focal)))
                    } else null
                  }
                  .getOrNull()
                  ?.takeIf { it in 40.0..110.0 }
                  ?.let(onFov)
            },
            ContextCompat.getMainExecutor(context),
        )
        view
      },
      onRelease = { ProcessCameraProvider.getInstance(context).get().unbindAll() },
  )
}

// ---- Drawing ---------------------------------------------------------------------------------

internal const val CHEVRON_GAP_M = 9.0

/** How long a wrong-way or off-route verdict must hold before the AR view shows it. */
private const val STANDING_DEBOUNCE_MS = 1_800L

/**
 * Closer than this the road is hidden by the bonnet and dashboard for a phone on the windscreen:
 * painting there puts blue over the dashboard instead of the road.
 */
internal const val CARPET_START_M = 7.0

/** The carpet fades in over this stretch after [CARPET_START_M], so it never ends in a hard edge. */
private const val CARPET_FADE_M = 7.0

/** The whole route overlay for one frame. [line] starts at the car. */
internal fun DrawScope.drawArRoute(
    line: List<Enu>,
    maneuverAtM: Double?,
    standing: RouteStanding,
    p: ArProjector,
    phaseM: Double,
    track: ArTrack = ArTrack.LOCKED,
    anim: ArAnim = ArAnim.STILL,
) {
  when (standing) {
    // Wrong way: the route is behind; painting it ahead would say "carry on". The tint and the
    // U-turn card do the talking.
    is RouteStanding.WrongWay -> return
    // Off route: the old route ahead of the snapped position may be on another road entirely.
    // The card's arrow shows where the route is; a new one is on its way.
    is RouteStanding.OffRoute -> return
    RouteStanding.OnRoute -> {}
  }
  if (!track.draws) return
  if (!routeIsInView(line, p)) return
  // While the mount isn't learned, a degree or two of yaw is a lane's width at 60 m: keep the
  // carpet to the part we can trust.
  val reach = if (track == ArTrack.FINE_TUNING) 80.0 else 150.0
  // Past the turn only a short stub into the new road; the rest would lie along the horizon.
  val carpetTo = minOf(reach, maneuverAtM?.plus(14.0) ?: reach)
  drawCarpet(line, p, CarpetBlue, alphaNear = 0.6f, fromM = CARPET_START_M, toM = carpetTo)
  anim.pulse?.let { drawCarpetPulse(line, p, it, toM = minOf(carpetTo, 60.0)) }
  drawChevrons(line, p, phaseM, until = minOf(maneuverAtM?.minus(8.0) ?: 70.0, 70.0, reach))
  if (maneuverAtM != null && maneuverAtM > CARPET_START_M && maneuverAtM < 300.0) {
    if (maneuverAtM < TURN_BOARDS_FROM_M) drawTurnChevrons(line, maneuverAtM, p, grow = anim.arrowGrow, sweep = anim.arrowSweep)
    drawTurnSign(line, maneuverAtM, p, pop = anim.signPop)
  }
}

/**
 * Where the overlay's animations are at this frame. Times come from the frame clock in
 * [ArJunctionView]; screenshots and tests use [STILL] (everything shown in full, nothing moving).
 */
internal data class ArAnim(
    /** Chevron boards at the corner appearing one by one: 0 = none yet, 1 = all of them. */
    val arrowGrow: Float = 1f,
    /** A light running along the boards into the turn, 0-1 along them, or null between runs. */
    val arrowSweep: Float? = null,
    /** Turn sign popping up: 0 = not yet, 1 = full size (overshoots a little on the way). */
    val signPop: Float = 1f,
    /** A soft band of light moving away along the carpet, 0-1 of the way, or null. */
    val pulse: Float? = null,
) {
  companion object {
    val STILL = ArAnim()
  }
}

/** Keeps the animation clocks for [ArAnim] across frames (plain fields: read and set while drawing). */
internal class ArAnimClock {
  private var key: Any? = null
  private var arrowSince = 0L
  private var signSince = 0L
  private var arrowOn = false
  private var signOn = false
  private val startedAt = System.nanoTime()

  fun at(nowNanos: Long, maneuverKey: Any?, maneuverAtM: Double?): ArAnim {
    if (maneuverKey != key) {
      key = maneuverKey
      arrowOn = false
      signOn = false
    }
    val m = maneuverAtM
    if (m != null && m < TURN_BOARDS_FROM_M && !arrowOn) { arrowOn = true; arrowSince = nowNanos }
    if (m != null && m < 300.0 && !signOn) { signOn = true; signSince = nowNanos }
    val arrowS = (nowNanos - arrowSince) / 1e9
    val grow = if (!arrowOn) 0f else easeOut((arrowS / ARROW_GROW_S).toFloat())
    // Once they are all up, they light up one after another every 1.6 s.
    val sweepT = if (arrowOn && arrowS > ARROW_GROW_S) ((arrowS - ARROW_GROW_S) % 1.6) / 0.9 else 2.0
    val signS = (nowNanos - signSince) / 1e9
    val pop = if (!signOn) 0f else backOut((signS / 0.45).toFloat())
    // The carpet's pulse: every 2.2 s, a band of light runs away from the car for 1.4 s.
    val pulseT = (((nowNanos - startedAt) / 1e9) % 2.2) / 1.4
    return ArAnim(
        arrowGrow = grow,
        arrowSweep = sweepT.takeIf { it <= 1.0 }?.toFloat(),
        signPop = pop,
        pulse = pulseT.takeIf { it <= 1.0 }?.toFloat(),
    )
  }
}

private const val ARROW_GROW_S = 0.6

private fun easeOut(t: Float): Float {
  val c = t.coerceIn(0f, 1f)
  return 1f - (1f - c) * (1f - c) * (1f - c)
}

/** Ease with a small overshoot (to ~1.08 and back), for things that pop up. */
private fun backOut(t: Float): Float {
  val c = t.coerceIn(0f, 1f) - 1f
  val k = 1.70158f
  return 1f + c * c * ((k + 1f) * c + k)
}

/**
 * Sanity check before drawing anything: the route 12-20 m ahead must land in the lower half of the
 * view and roughly in front. If it doesn't, the pose is wrong (or the phone isn't looking down the
 * road) and a carpet would only mislead, so nothing is drawn.
 */
internal fun DrawScope.routeIsInView(line: List<Enu>, p: ArProjector): Boolean {
  val probe = pointAndDirectionAt(line, 15.0)?.first ?: line.lastOrNull() ?: return false
  val s = p.project(probe, 1.0) ?: return false
  return s.x in -0.25f * size.width..1.25f * size.width && s.y in 0.2f * size.height..1.4f * size.height
}

/**
 * The carpet: a band on the road surface from just beyond the dashboard to [toM], fading in at
 * the near end and out towards the horizon, with bright edges.
 */
internal fun DrawScope.drawCarpet(
    line: List<Enu>,
    p: ArProjector,
    color: Color,
    alphaNear: Float,
    fromM: Double = CARPET_START_M,
    toM: Double = 150.0,
) {
  val visible = sliceAlong(line, fromM, toM)
  if (visible.size < 2) return
  val (left, right) = ribbonEdges(densify(visible, 1.5), CARPET_HALF_WIDTH_M)
  val l = ArrayList<ScreenPoint>()
  val r = ArrayList<ScreenPoint>()
  for (i in left.indices) {
    val a = p.project(left[i], nearPlaneM = 1.0) ?: break
    val b = p.project(right[i], nearPlaneM = 1.0) ?: break
    l += a
    r += b
  }
  if (l.size < 2) return
  val n = l.lastIndex
  val ribbon =
      Path().apply {
        moveTo(l[0].x, l[0].y)
        for (i in 1..n) lineTo(l[i].x, l[i].y)
        for (i in n downTo 0) lineTo(r[i].x, r[i].y)
        close()
      }
  val nearY = max(l[0].y, r[0].y)
  val farY = minOf(l.minOf { it.y }, r.minOf { it.y })
  // Where the fade-in ends, on screen.
  val fadeY = pointAndDirectionAt(line, fromM + CARPET_FADE_M)?.first?.let { p.project(it, 1.0)?.y } ?: nearY
  val span = (nearY - farY).coerceAtLeast(1f)
  val fadeStop = ((fadeY - farY) / span).coerceIn(0.05f, 0.98f)
  drawPath(
      ribbon,
      Brush.verticalGradient(
          0f to color.copy(alpha = alphaNear * 0.4f),
          fadeStop to color.copy(alpha = alphaNear),
          1f to color.copy(alpha = 0f),
          startY = farY,
          endY = nearY,
      ),
  )
  for (edge in listOf(l, r)) {
    val path = Path().apply {
      moveTo(edge[0].x, edge[0].y)
      for (i in 1..n) lineTo(edge[i].x, edge[i].y)
    }
    drawPath(
        path,
        Brush.verticalGradient(
            0f to CarpetEdge.copy(alpha = 0.5f),
            fadeStop to CarpetEdge,
            1f to CarpetEdge.copy(alpha = 0f),
            startY = farY,
            endY = nearY,
        ),
        style = Stroke(2.5.dp.toPx(), join = StrokeJoin.Round),
    )
  }
}

/** Points every [stepM] or closer, so curves stay round once projected. */
private fun densify(line: List<Enu>, stepM: Double): List<Enu> {
  val out = ArrayList<Enu>(line.size * 2)
  for (i in 0 until line.size - 1) {
    val a = line[i]
    val b = line[i + 1]
    val d = hypot(b.x - a.x, b.y - a.y)
    val k = max(1, (d / stepM).toInt())
    for (j in 0 until k) out += a + (b - a) * (j.toDouble() / k)
  }
  out += line.last()
  return out
}

/**
 * White chevrons painted flat on the carpet, flowing forward so the direction is obvious. Only
 * where they are big enough to read: far away they'd squash into a pile of white dashes.
 */
private fun DrawScope.drawChevrons(line: List<Enu>, p: ArProjector, phaseM: Double, until: Double) {
  var s = CARPET_START_M + 5.0 + phaseM
  var lastY = Float.MAX_VALUE
  val minGapPx = 26.dp.toPx()
  while (s < until) {
    val (c, dir) = pointAndDirectionAt(line, s) ?: break
    val nrm = Enu(-dir.y, dir.x)
    val tip = p.project(c + dir * 1.0, 1.0)
    val lw = p.project(c - dir * 0.6 + nrm * 0.85, 1.0)
    val rw = p.project(c - dir * 0.6 - nrm * 0.85, 1.0)
    if (tip == null || lw == null || rw == null) break
    if (lastY - tip.y < minGapPx) break
    lastY = tip.y
    val width = (p.pixelsPerMetreAt(tip.depth) * 0.34f).coerceIn(2.5f, 22f)
    // Fade in after the carpet's own fade, and towards the far end.
    val nearFade = ((s - CARPET_START_M - 3.0) / 6.0).coerceIn(0.0, 1.0).toFloat()
    val farFade = (1f - ((s - CARPET_START_M) / (until - CARPET_START_M)).toFloat() * 0.5f).coerceIn(0.4f, 1f)
    drawPath(
        Path().apply {
          moveTo(lw.x, lw.y)
          lineTo(tip.x, tip.y)
          lineTo(rw.x, rw.y)
        },
        Color.White.copy(alpha = 0.9f * nearFade * farFade),
        style = Stroke(width, cap = StrokeCap.Round, join = StrokeJoin.Round),
    )
    s += CHEVRON_GAP_M
  }
}

/** Signed turn at the maneuver, ° (positive right), from the route itself. */
internal fun turnAngleDeg(line: List<Enu>, maneuverAtM: Double): Double {
  val before = pointAndDirectionAt(line, maxOf(0.0, maneuverAtM - 8.0)) ?: return 0.0
  val after = pointAndDirectionAt(line, maneuverAtM + 12.0) ?: pointAndDirectionAt(line, lengthM(line) - 0.5) ?: return 0.0
  val b0 = Math.toDegrees(atan2(before.second.x, before.second.y))
  val b1 = Math.toDegrees(atan2(after.second.x, after.second.y))
  return angleDiffDeg(b1, b0)
}

/** The chevron boards at the corner appear this far before the turn, m. */
internal const val TURN_BOARDS_FROM_M = 160.0

private val ArrowEdge = Color(0xFF0A3A94)

/**
 * Upright chevrons standing along the new road just past the corner, like the black-and-white
 * chevron boards on a sharp bend. Paint on the road lies almost flat from a car's height and is
 * hard to read beyond 30 m; boards standing up stay readable from far and show exactly which
 * road to take. They light up one after another into the turn ([sweep]) once the arrow has
 * drawn in, so the eye follows them round the corner.
 */
private fun DrawScope.drawTurnChevrons(line: List<Enu>, maneuverAtM: Double, p: ArProjector, grow: Float, sweep: Float?) {
  val angle = turnAngleDeg(line, maneuverAtM)
  if (abs(angle) < 25.0) return
  // Fade in from 160 m, full from 110 m.
  val reach = ((TURN_BOARDS_FROM_M - maneuverAtM) / 50.0).coerceIn(0.0, 1.0).toFloat()
  val count = 3
  for (i in 0 until count) {
    val at = maneuverAtM + 5.0 + i * 4.0
    val (c, dir) = pointAndDirectionAt(line, at) ?: return
    val up = Enu(0.0, 0.0, 1.0)
    val mid = c + up * 1.3
    val top = p.project(mid - dir * 0.7 + up * 0.65, 1.0) ?: continue
    val tip = p.project(mid + dir * 0.7, 1.0) ?: continue
    val bottom = p.project(mid - dir * 0.7 - up * 0.65, 1.0) ?: continue
    val post = p.project(c, 1.0) ?: continue
    val ppm = p.pixelsPerMetreAt(tip.depth)
    // Too small to read, or squashed edge-on: skip rather than draw a smudge.
    if (kotlin.math.hypot((tip.x - top.x).toDouble(), (tip.y - top.y).toDouble()) < 6.dp.toPx()) continue
    // Each one lights up in turn: [sweep] runs 0-1 over all of them.
    val lit = sweep?.let { (1f - abs(it * (count + 1) - (i + 1)).coerceIn(0f, 1f)) } ?: 0f
    val appear = ((grow * (count + 1)) - i).coerceIn(0f, 1f)
    val a = reach * appear
    if (a <= 0.01f) continue
    val w = (ppm * 0.35f).coerceIn(3.dp.toPx(), 26.dp.toPx())
    val path = Path().apply { moveTo(top.x, top.y); lineTo(tip.x, tip.y); lineTo(bottom.x, bottom.y) }
    drawLine(Color.White.copy(alpha = 0.55f * a), Offset(post.x, post.y), Offset((top.x + bottom.x) / 2f, maxOf(top.y, bottom.y)), (w * 0.18f).coerceAtLeast(1.5f))
    drawPath(path, ArrowEdge.copy(alpha = 0.9f * a), style = Stroke(w + 3.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    val fill = lerpColor(CarpetBlue, Color.White, 0.55f + 0.45f * lit)
    drawPath(path, fill.copy(alpha = a), style = Stroke(w, cap = StrokeCap.Round, join = StrokeJoin.Round))
  }
}

private fun lerpColor(a: Color, b: Color, t: Float) =
    Color(a.red + (b.red - a.red) * t, a.green + (b.green - a.green) * t, a.blue + (b.blue - a.blue) * t, 1f)

/**
 * A soft band of brighter blue moving away from the car along the carpet ([t] 0-1 of the way):
 * the carpet reads as "this way" and looks alive without blinking.
 */
private fun DrawScope.drawCarpetPulse(line: List<Enu>, p: ArProjector, t: Float, toM: Double) {
  val start = CARPET_START_M + CARPET_FADE_M
  if (toM <= start + 6.0) return
  val at = start + (toM - start) * t
  val band = densify(sliceAlong(line, at - 3.0, at + 3.0), 0.8)
  if (band.size < 2) return
  val (l, r) = ribbonEdges(band, CARPET_HALF_WIDTH_M)
  val pts = (l + r.reversed()).map { p.project(it, 1.0) }
  if (pts.any { it == null }) return
  // Strongest halfway, gone at both ends.
  val a = sin(Math.PI * t).toFloat().coerceIn(0f, 1f) * 0.35f
  drawPath(
      Path().apply {
        moveTo(pts[0]!!.x, pts[0]!!.y)
        for (i in 1 until pts.size) lineTo(pts[i]!!.x, pts[i]!!.y)
        close()
      },
      Color.White.copy(alpha = a),
  )
}

/**
 * The turn as a sign standing at the corner: a blue tile with the turn arrow, on a thin post down
 * to the road. Flat paint at 100 m is a few pixels tall and reads as a line on the horizon; a
 * sign stays readable from far away and still shows exactly which corner it is.
 */
private fun DrawScope.drawTurnSign(line: List<Enu>, maneuverAtM: Double, p: ArProjector, pop: Float = 1f) {
  if (pop <= 0.01f) return
  val corner = pointAndDirectionAt(line, maneuverAtM)?.first ?: return
  val angle = turnAngleDeg(line, maneuverAtM)
  if (abs(angle) < 12.0) return
  val foot = p.project(corner, 1.0) ?: return
  val top = p.project(corner + Enu(0.0, 0.0, 3.2), 1.0) ?: return
  // Pops up out of the post when it first appears (a little overshoot, then settles).
  val side = (p.pixelsPerMetreAt(foot.depth) * 2.2f).coerceIn(48.dp.toPx(), 104.dp.toPx()) * pop.coerceAtLeast(0.05f)
  // Tile centre: above the post, nudged so it stays on screen.
  val half = side / 2f
  val cx = top.x.coerceIn(half + 8f, size.width - half - 8f)
  val cy = (top.y - half).coerceIn(half + 8f, size.height - half - 8f)
  // Fade in from 300 m, full from 200 m.
  val alpha = ((300.0 - maneuverAtM) / 100.0).coerceIn(0.0, 1.0).toFloat() * pop.coerceIn(0f, 1f)
  drawLine(Color.White.copy(alpha = 0.85f * alpha), Offset(cx, cy + half), Offset(foot.x, foot.y), 2.5.dp.toPx(), cap = StrokeCap.Round)
  drawCircle(Color.White.copy(alpha = alpha), radius = 3.5.dp.toPx(), center = Offset(foot.x, foot.y))
  val corner2 = androidx.compose.ui.geometry.CornerRadius(side * 0.22f)
  drawRoundRect(CarpetBlue.copy(alpha = alpha), Offset(cx - half, cy - half), androidx.compose.ui.geometry.Size(side, side), corner2)
  drawRoundRect(Color.White.copy(alpha = alpha), Offset(cx - half, cy - half), androidx.compose.ui.geometry.Size(side, side), corner2, style = Stroke(2.dp.toPx()))
  drawTurnGlyph(Offset(cx, cy), side * 0.62f, angle, Color.White.copy(alpha = alpha))
}

/** A turn arrow: up from the bottom, then bending to [angleDeg] (positive right). */
internal fun DrawScope.drawTurnGlyph(c: Offset, s: Float, angleDeg: Double, color: Color) {
  val a = Math.toRadians(angleDeg.coerceIn(-150.0, 150.0))
  val bend = Offset(c.x - (sin(a) * s * 0.18).toFloat(), c.y + s * 0.05f)
  val start = Offset(bend.x, c.y + s * 0.5f)
  val dx = sin(a).toFloat()
  val dy = -cos(a).toFloat()
  val end = Offset(bend.x + dx * s * 0.42f, bend.y + dy * s * 0.42f)
  val w = s * 0.16f
  drawPath(
      Path().apply { moveTo(start.x, start.y); lineTo(bend.x, bend.y); lineTo(end.x, end.y) },
      color,
      style = Stroke(w, cap = StrokeCap.Butt, join = StrokeJoin.Round),
  )
  val nx = -dy
  val ny = dx
  val hs = s * 0.24f
  drawPath(
      Path().apply {
        moveTo(end.x + dx * hs * 0.9f, end.y + dy * hs * 0.9f)
        lineTo(end.x + nx * hs, end.y + ny * hs)
        lineTo(end.x - nx * hs, end.y - ny * hs)
        close()
      },
      color,
  )
}

/** While the driver drags to line up: the horizon and the lane the overlay thinks it is in. */
internal fun DrawScope.drawAlignGuide(p: ArProjector, line: List<Enu>) {
  val dir = pointAndDirectionAt(line, 10.0)?.second ?: return
  val h0 = p.project(Enu(dir.x * 5000.0 + dir.y * 3000.0, dir.y * 5000.0 - dir.x * 3000.0, 1.25), 1.0)
  val h1 = p.project(Enu(dir.x * 5000.0 - dir.y * 3000.0, dir.y * 5000.0 + dir.x * 3000.0, 1.25), 1.0)
  if (h0 != null && h1 != null) {
    drawLine(Color.White.copy(alpha = 0.7f), Offset(h0.x, h0.y), Offset(h1.x, h1.y), 1.5.dp.toPx(),
        pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(18f, 14f)))
  }
  for (side in listOf(CARPET_HALF_WIDTH_M, -CARPET_HALF_WIDTH_M)) {
    val n = Enu(-dir.y, dir.x)
    val a = p.project(dir * CARPET_START_M + n * side, 1.0) ?: continue
    val b = p.project(dir * 200.0 + n * side, 1.0) ?: continue
    drawLine(Color.White, Offset(a.x, a.y), Offset(b.x, b.y), 2.dp.toPx())
  }
}

/** Red (wrong way) or amber (off route) wash over the camera, strongest at the edges. */
@Composable
internal fun StandingTint(standing: RouteStanding) {
  val c = if (standing is RouteStanding.WrongWay) Standing.wrongWay else Standing.offRoute
  val strength = if (standing is RouteStanding.WrongWay) 0.6f else 0.35f
  // The middle stays clear: the driver has to see the road to turn around.
  Canvas(Modifier.fillMaxSize()) {
    drawRect(
        Brush.radialGradient(
            0.35f to Color.Transparent,
            1f to c.copy(alpha = strength),
            center = center,
            radius = maxOf(size.width, size.height) * 0.62f,
        ))
  }
}

// ---- Chrome: the few things over the camera ------------------------------------------------

/** Top: the next turn (or the wrong-way / off-route card). Bottom: alignment status and Map. */
@Composable
internal fun ArChrome(
    maneuver: VisualInstructionContent?,
    distanceToManeuver: Double?,
    standing: RouteStanding,
    rerouting: Boolean,
    track: ArTrack,
    cameraOk: Boolean,
    dragging: Boolean = false,
    onClose: () -> Unit,
    lanes: List<uniffi.ferrostar.LaneInfo> = emptyList(),
    laneMove: LaneMove? = null,
    lanesPaused: Boolean = false,
) {
  Box(Modifier.fillMaxSize()) {
    Column(Modifier.statusBarsPadding().padding(12.dp).fillMaxWidth()) {
      if (standing !is RouteStanding.OnRoute) {
        RouteStandingCard(standing, rerouting)
      } else if (maneuver != null) {
        ArTurnCard(maneuver, distanceToManeuver)
        if (lanes.isNotEmpty() && laneHint(lanes) != null) {
          Spacer(Modifier.height(8.dp))
          // The lane strip, with the car's lane marked when the camera knows it.
          app.drivr.ui.LaneGuidanceStrip(
              lanes,
              distanceToManeuverM = distanceToManeuver,
              motorway = maneuver.maneuverType == uniffi.ferrostar.ManeuverType.OFF_RAMP ||
                  maneuver.maneuverType == uniffi.ferrostar.ManeuverType.FORK || lanes.size >= 3,
              move = laneMove,
              modifier = Modifier.fillMaxWidth()
                  .clip(RoundedCornerShape(Drivr.cardRadius))
                  .background(Drivr.card.copy(alpha = 0.92f))
                  .padding(horizontal = 14.dp, vertical = 10.dp),
          )
        }
      }
    }
    if (standing is RouteStanding.WrongWay) {
      // Unmissable: a big U-turn sign in the middle of the view as well as the card.
      Box(
          Modifier.align(Alignment.Center).size(132.dp).clip(CircleShape).background(Standing.wrongWay),
          contentAlignment = Alignment.Center,
      ) {
        app.drivr.ui.UTurnIcon(Color.White, 92.dp)
      }
    }
    Row(
        Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(16.dp).fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
      Box(Modifier.weight(1f)) {
      Row(
          Modifier.clip(RoundedCornerShape(50)).background(Drivr.card.copy(alpha = 0.85f)).padding(horizontal = 14.dp, vertical = 10.dp),
          verticalAlignment = Alignment.CenterVertically,
      ) {
        val good = track == ArTrack.LOCKED || track == ArTrack.MANUAL || track == ArTrack.ON_LANE
        Box(Modifier.size(10.dp).clip(CircleShape).background(if (good && cameraOk) Drivr.ok else Drivr.hint))
        Spacer(Modifier.width(8.dp))
        Text(
            when {
              !cameraOk -> stringResource(R.string.ar_no_camera)
              dragging -> stringResource(R.string.ar_dragging)
              lanesPaused -> stringResource(R.string.ar_lanes_paused)
              track == ArTrack.AIM_AT_ROAD -> stringResource(R.string.ar_aim_at_road)
              track == ArTrack.WEAK_GPS -> stringResource(R.string.ar_weak_gps)
              track == ArTrack.MANUAL -> stringResource(R.string.ar_manual)
              track == ArTrack.ON_LANE -> stringResource(R.string.ar_on_lane)
              track == ArTrack.LOCKED -> stringResource(R.string.ar_locked)
              else -> stringResource(R.string.ar_fine_tuning)
            },
            color = Color.White,
            fontSize = 14.sp,
            maxLines = 2,
        )
      }
      }
      Spacer(Modifier.width(12.dp))
      Text(
          stringResource(R.string.ar_map),
          color = Color.White,
          fontSize = 17.sp,
          fontWeight = FontWeight.Bold,
          modifier =
              Modifier.clip(RoundedCornerShape(50))
                  .background(Drivr.accent)
                  .clickable(onClick = onClose)
                  .padding(horizontal = 22.dp, vertical = 12.dp),
      )
    }
  }
}

/** One big, simple card: arrow, distance, where to. */
@Composable
internal fun ArTurnCard(maneuver: VisualInstructionContent, distanceToManeuver: Double?) {
  Row(
      Modifier.fillMaxWidth()
          .clip(RoundedCornerShape(Drivr.cardRadius))
          .background(Drivr.card.copy(alpha = 0.92f))
          .padding(horizontal = 14.dp, vertical = 12.dp),
      verticalAlignment = Alignment.CenterVertically,
  ) {
    Box(
        Modifier.size(60.dp).clip(RoundedCornerShape(14.dp)).background(CarpetBlue).padding(6.dp),
    ) {
      ManeuverImage(maneuver, tint = Color.White)
    }
    Spacer(Modifier.width(14.dp))
    Column {
      Text(
          formatDistance(distanceToManeuver ?: 0.0),
          color = Color.White,
          fontSize = 34.sp,
          fontWeight = FontWeight.Black,
          lineHeight = 36.sp,
      )
      Text(
          maneuver.text,
          color = Drivr.textMuted,
          fontSize = 17.sp,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
      )
    }
  }
}
