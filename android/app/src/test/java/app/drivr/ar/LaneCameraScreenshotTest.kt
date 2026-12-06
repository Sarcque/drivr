package app.drivr.ar

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import app.drivr.nav.RouteStanding
import org.junit.Rule
import org.junit.Test
import uniffi.ferrostar.LaneInfo
import uniffi.ferrostar.ManeuverModifier
import uniffi.ferrostar.ManeuverType
import uniffi.ferrostar.VisualInstructionContent

/**
 * AR with lane detection, over a simulated camera picture of the [MotorwayWorld] (the same
 * pictures the lane tests measure on): the exit lane has opened on the right, and the camera
 * knows which lane the car is in.
 */
class LaneCameraScreenshotTest {
  init {
    app.drivr.i18n.TestStrings.install()
  }

  @get:Rule val paparazzi = Paparazzi(deviceConfig = DeviceConfig.PIXEL_6, showSystemUi = false)

  private val world = MotorwayWorld()
  private val pose = CameraPose(headingDeg = 0.0, pitchDownDeg = 6.0, rollDeg = 0.0, heightM = 1.3)

  private val exit =
      VisualInstructionContent("A27: Hilversum, Amersfoort", ManeuverType.OFF_RAMP, ManeuverModifier.SLIGHT_RIGHT, null, null, emptyList())

  private val lanes =
      listOf(
          LaneInfo(false, listOf("straight"), null),
          LaneInfo(false, listOf("straight"), null),
          LaneInfo(false, listOf("straight"), null),
          LaneInfo(true, listOf("slight right"), "slight right"),
      )

  private fun cameraPicture(lane: Int, traffic: Boolean = false): Bitmap {
    val w = 360
    val h = 800
    val rgb = IntArray(w * h)
    val y = 1500.0
    val c = MotorwayWorld.Conditions(traffic = traffic)
    world.render(world.laneCentreX(lane), y, pose, w, h, 68.0, c, world.trucks(3.0, y, lane, c), seed = 1, rgbOut = rgb)
    return Bitmap.createBitmap(rgb, w, h, Bitmap.Config.ARGB_8888)
  }

  @Composable
  private fun Scene(lane: Int, move: LaneMove?, toManeuverM: Double, leadLanes: Int) {
    var size by remember { mutableStateOf(IntSize.Zero) }
    val picture = remember { cameraPicture(lane).asImageBitmap() }
    Box(Modifier.fillMaxSize().onSizeChanged { size = it }) {
      Image(picture, null, Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds)
      if (size.width == 0) return@Box
      val p = ArProjector(pose, size.width.toFloat(), size.height.toFloat(), 68.0)
      // The route along the car's lane; when it's time to move over, the carpet leads across.
      val inLane = routeAhead(listOf(Enu(0.0, 0.0), Enu(0.0, 400.0)), 400.0, 2.0)
      val line = if (leadLanes == 0) inLane else shiftRamp(inLane, leadLanes * world.laneW, 12.0, 12.0 + 27.8 * 2.2)
      Canvas(Modifier.fillMaxSize()) { drawArRoute(line, toManeuverM, RouteStanding.OnRoute, p, phaseM = 4.0, track = ArTrack.ON_LANE) }
      ArChrome(exit, toManeuverM, RouteStanding.OnRoute, rerouting = false, track = ArTrack.ON_LANE, cameraOk = true, onClose = {}, lanes = lanes, laneMove = move)
    }
  }

  @Test
  fun move_right_one_lane_to_the_exit() {
    // In the rightmost through lane, the exit lane open to the right: one lane to go.
    paparazzi.snapshot { Scene(lane = 2, move = LaneMove(1, 2, 0.9f), toManeuverM = 700.0, leadLanes = 1) }
  }

  @Test
  fun in_the_exit_lane() {
    paparazzi.snapshot { Scene(lane = 3, move = LaneMove(0, 3, 0.9f), toManeuverM = 450.0, leadLanes = 0) }
  }

  @Test
  fun camera_unsure_falls_back_to_lane_names() {
    // No confident lane position (night, rain, worn paint): the strip names the lanes as before
    // and the carpet stays on the car's lane.
    paparazzi.snapshot { Scene(lane = 1, move = null, toManeuverM = 700.0, leadLanes = 0) }
  }
}
