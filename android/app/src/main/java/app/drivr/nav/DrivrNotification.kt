package app.drivr.nav

import android.app.Notification
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.util.Log
import app.drivr.AppModule
import app.drivr.R
import com.stadiamaps.ferrostar.composeui.notification.DefaultForegroundNotificationBuilder
import com.stadiamaps.ferrostar.core.service.ForegroundNotificationBuilder
import uniffi.ferrostar.TripState

/**
 * The notification while a route runs (it keeps GPS going with the screen off). Ferrostar's own
 * one shows the next turn; on top of that, Drivr's has a Stop button in every state and, once
 * arrived, can be swiped away: both end the trip, so GPS and the motion sensors stop and a trip
 * being recorded is closed. (Ferrostar's "Arrived" notification had neither, and stayed.)
 */
class DrivrNotificationBuilder(private val appContext: Context) : ForegroundNotificationBuilder(appContext) {
  private val turnByTurn = DefaultForegroundNotificationBuilder(appContext)

  private val stopIntent: PendingIntent by lazy {
    PendingIntent.getBroadcast(
        appContext,
        1,
        Intent(appContext, StopNavigationReceiver::class.java).setAction(ACTION_STOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
  }

  override fun build(tripState: TripState?): Notification {
    val channel = channelId ?: error("channelId must be set before building the notification")
    val stop =
        Notification.Action.Builder(
                Icon.createWithResource(appContext, com.stadiamaps.ferrostar.composeui.R.drawable.notification_icon),
                appContext.getString(R.string.notification_stop),
                stopIntent)
            .build()
    if (tripState is TripState.Navigating && tripState.visualInstruction != null) {
      turnByTurn.channelId = channel
      val n = turnByTurn.build(tripState)
      return Notification.Builder.recoverBuilder(appContext, n).addAction(stop).build()
    }
    val arrived = tripState is TripState.Complete
    val b =
        Notification.Builder(appContext, channel)
            .setSmallIcon(com.stadiamaps.ferrostar.composeui.R.drawable.notification_icon)
            .setColorized(true)
            .setColor(appContext.getColor(com.stadiamaps.ferrostar.composeui.R.color.background_color))
            .setContentIntent(openPendingIntent)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .addAction(stop)
    if (arrived) {
      val dest = AppModule.destinationLabel?.invoke()
      b.setContentTitle(appContext.getString(R.string.notification_arrived_title))
          .setContentText(
              if (dest != null) appContext.getString(R.string.notification_arrived_at, dest)
              else appContext.getString(R.string.notification_arrived_text))
          // Swiping it away ends the trip too.
          .setOngoing(false)
          .setDeleteIntent(stopIntent)
    } else {
      b.setContentTitle(appContext.getString(R.string.notification_preparing)).setOngoing(true)
    }
    return b.build()
  }

  companion object {
    const val ACTION_STOP = "app.drivr.action.STOP_NAVIGATION"
  }
}

/** The notification's Stop button (and swiping away the "Arrived" one): ends the trip. */
class StopNavigationReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    if (intent.action != DrivrNotificationBuilder.ACTION_STOP) return
    Log.i("StopNavigation", "Stop from the notification")
    // The view model also resets the planner and its own state; without one (the screen was
    // closed), stop the core directly. Either way Ferrostar ends the foreground service.
    val viaViewModel = AppModule.stopNavigation?.let { runCatching { it() }.isSuccess } ?: false
    if (!viaViewModel) runCatching { AppModule.ferrostarCore.stopNavigation() }
  }
}
