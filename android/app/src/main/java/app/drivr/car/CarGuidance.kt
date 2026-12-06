package app.drivr.car

import android.content.Context
import android.graphics.Bitmap
import androidx.car.app.model.CarColor
import androidx.car.app.model.CarIcon
import androidx.car.app.model.DateTimeWithZone
import androidx.car.app.model.Distance
import androidx.car.app.navigation.model.RoutingInfo
import androidx.car.app.navigation.model.Step
import androidx.car.app.navigation.model.TravelEstimate
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.core.graphics.drawable.IconCompat
import app.drivr.settings.DisplayUnits
import app.drivr.ui.drawLaneArrow
import app.drivr.ui.laneDirectionAngle
import com.stadiamaps.ferrostar.car.app.template.models.toCarLane
import com.stadiamaps.ferrostar.car.app.template.models.toCarManeuver
import com.stadiamaps.ferrostar.core.NavigationUiState
import java.util.TimeZone
import kotlin.math.roundToInt
import uniffi.ferrostar.DrivingSide
import uniffi.ferrostar.LaneInfo
import uniffi.ferrostar.VisualInstructionContent

/**
 * Trip state → what the car's navigation template shows: the turn card (maneuver, distance, road,
 * lanes, the turn after it) and the arrival estimate. Same data as the phone's banner.
 */
internal object CarGuidance {

  /** The turn card, or null when there is nothing to show yet. */
  fun routingInfo(context: Context, ui: NavigationUiState): RoutingInfo? {
    val instruction = ui.visualInstruction ?: return null
    val progress = ui.progress ?: return null
    val step = ui.remainingSteps?.firstOrNull()
    val side = step?.drivingSide ?: DrivingSide.RIGHT
    val current =
        carStep(context, instruction.primaryContent, side, step?.roundaboutExitNumber?.toInt(), road = instruction.secondaryContent?.text, lanes = currentStepLanes(ui))
    return RoutingInfo.Builder()
        .setCurrentStep(current, distance(progress.distanceToNextManeuver))
        .apply {
          // "Then ..." when the turn after it follows within a kilometre (the next step's length).
          val next = ui.remainingSteps?.getOrNull(1)
          val nextContent = next?.visualInstructions?.firstOrNull()?.primaryContent
          if (next != null && nextContent != null && next.distance < THEN_WITHIN_M) {
            setNextStep(carStep(context, nextContent, next.drivingSide ?: side, next.roundaboutExitNumber?.toInt(), road = null, lanes = null))
          }
        }
        .build()
  }

  private fun carStep(
      context: Context,
      content: VisualInstructionContent,
      side: DrivingSide,
      roundaboutExit: Int?,
      road: String?,
      lanes: List<LaneInfo>?,
  ): Step =
      Step.Builder(content.text)
          .setManeuver(content.toCarManeuver(context, side, roundaboutExit))
          .apply {
            road?.takeIf { it.isNotBlank() }?.let { setRoad(it) }
            if (!lanes.isNullOrEmpty()) {
              // The lanes themselves go to the cluster / head-up display; the image is what the
              // car's own screen draws under the turn.
              lanes.forEach { addLane(it.toCarLane()) }
              setLanesImage(CarIcon.Builder(IconCompat.createWithBitmap(lanesBitmap(lanes))).build())
            }
          }
          .build()

  /** Arrival time and what is left, with the delay of the jams ahead added (as on the phone). */
  fun travelEstimate(ui: NavigationUiState, jamDelayS: Double, nowMs: Long = System.currentTimeMillis()): TravelEstimate? {
    val progress = ui.progress ?: return null
    val totalS = progress.durationRemaining + jamDelayS
    return TravelEstimate.Builder(
            distance(progress.distanceRemaining),
            DateTimeWithZone.create(nowMs + (totalS * 1000).toLong(), TimeZone.getDefault()))
        .setRemainingTimeSeconds(totalS.toLong().coerceAtLeast(0))
        .setRemainingTimeColor(delayColor(jamDelayS))
        .build()
  }

  /** Green on time, yellow a few minutes late from jams, red for a real hold-up. */
  fun delayColor(jamDelayS: Double): CarColor =
      when {
        jamDelayS >= 10 * 60 -> CarColor.RED
        jamDelayS >= 3 * 60 -> CarColor.YELLOW
        else -> CarColor.GREEN
      }

  /** Rounded like the phone's banner (see formatDistance): 12 km, 3.4 km, 650 m, 80 m. */
  fun distance(meters: Double): Distance {
    val m = meters.coerceAtLeast(0.0)
    if (DisplayUnits.imperial) {
      val miles = m / 1609.344
      return when {
        miles >= 10 -> Distance.create(miles.roundToInt().toDouble(), Distance.UNIT_MILES)
        miles >= 0.1 -> Distance.create((miles * 10).roundToInt() / 10.0, Distance.UNIT_MILES_P1)
        else -> Distance.create(((m * 3.28084) / 50).roundToInt() * 50.0, Distance.UNIT_FEET)
      }
    }
    return when {
      m >= 10_000 -> Distance.create((m / 1000).roundToInt().toDouble(), Distance.UNIT_KILOMETERS)
      m >= 1_000 -> Distance.create((m / 100).roundToInt() / 10.0, Distance.UNIT_KILOMETERS_P1)
      m >= 100 -> Distance.create((m / 50).roundToInt() * 50.0, Distance.UNIT_METERS)
      else -> Distance.create((m / 10).roundToInt() * 10.0, Distance.UNIT_METERS)
    }
  }

  /** The lanes for the coming turn, the same pick as the phone's lane strip. */
  fun currentStepLanes(ui: NavigationUiState): List<LaneInfo>? =
      ui.remainingSteps?.firstOrNull()?.visualInstructions
          ?.mapNotNull { (it.subContent?.laneInfo ?: it.primaryContent.laneInfo)?.takeIf { l -> l.isNotEmpty() } }
          ?.lastOrNull()

  /**
   * The lane strip as an image, drawn with the phone's own painted-arrow shapes: lanes to use in
   * white, the others in grey, on a transparent background (the car puts it on its turn card).
   */
  fun lanesBitmap(lanes: List<LaneInfo>, cellPx: Int = 96): Bitmap {
    val gap = cellPx / 8
    val width = lanes.size * cellPx + (lanes.size - 1) * gap
    val image = ImageBitmap(width, cellPx)
    CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(image), Size(width.toFloat(), cellPx.toFloat())) {
      lanes.forEachIndexed { i, lane ->
        val dir =
            if (lane.active) lane.activeDirection ?: lane.directions.firstOrNull() ?: "straight"
            else lane.directions.firstOrNull() ?: "straight"
        translate(left = i * (cellPx + gap).toFloat()) {
          val cell = this
          // drawLaneArrow fills the scope's size: draw it into the top of one lane's cell, and
          // underline the lanes to use in Drivr blue, as on the phone.
          drawContext.size = Size(cellPx.toFloat(), cellPx * 0.82f)
          cell.drawLaneArrow(laneDirectionAngle(dir) ?: 0f, if (lane.active) LANE_ACTIVE else LANE_INACTIVE, cellPx * 0.12f)
          drawContext.size = Size(width.toFloat(), cellPx.toFloat())
          if (lane.active) {
            drawRoundRect(
                app.drivr.ui.Drivr.accent,
                topLeft = androidx.compose.ui.geometry.Offset(cellPx * 0.08f, cellPx * 0.9f),
                size = Size(cellPx * 0.84f, cellPx * 0.08f),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(cellPx * 0.04f))
          }
        }
      }
    }
    return image.asAndroidBitmap()
  }

  private val LANE_ACTIVE = Color.White
  private val LANE_INACTIVE = Color(0xFF7A8594)

  /** Show the turn after the next one when they are this close together. */
  private const val THEN_WITHIN_M = 1000.0
}
