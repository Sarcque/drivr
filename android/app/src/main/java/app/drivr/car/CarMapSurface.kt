package app.drivr.car

import android.app.Presentation
import android.content.Context
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.os.Bundle
import android.util.Log
import androidx.car.app.SurfaceCallback
import androidx.car.app.SurfaceContainer
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.DpOffset
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.stadiamaps.ferrostar.maplibreui.runtime.NavigationMapState

/** What the car screen's map needs from outside the composition. */
internal object CarMapState {
  /** The car's own day/night (headlights), from the session. */
  val carDark = mutableStateOf(false)

  /** The part of the screen not covered by the car's turn card and buttons, in surface pixels. */
  val visibleArea = mutableStateOf<Rect?>(null)
  val stableArea = mutableStateOf<Rect?>(null)

  /** Set by the map composable, so the car's zoom/recenter buttons and gestures reach it. */
  @Volatile var map: NavigationMapState? = null
}

/**
 * Draws Drivr's map (a Compose UI with MapLibre in it) onto the car's screen: Android Auto gives
 * a Surface, a virtual display shows a Presentation on it. The display gets the car screen's own
 * density, so labels, the route line and the car arrow have the right size on the car screen.
 */
internal class CarMapSurface(
    private val context: Context,
    private val content: @androidx.compose.runtime.Composable () -> Unit,
) : SurfaceCallback {
  private val owner = SurfaceOwner()
  private var display: VirtualDisplay? = null
  private var presentation: Presentation? = null
  private var created = false

  override fun onSurfaceAvailable(surfaceContainer: SurfaceContainer) {
    val surface = surfaceContainer.surface ?: return
    // Called again when the size or density changes: start over with the new one.
    tearDown()
    Log.i(TAG, "Car surface ${surfaceContainer.width}x${surfaceContainer.height} @ ${surfaceContainer.dpi} dpi")
    val dm = context.getSystemService(DisplayManager::class.java)
    val vd =
        dm.createVirtualDisplay(
            "DrivrCarMap", surfaceContainer.width, surfaceContainer.height, surfaceContainer.dpi, surface, 0)
    display = vd
    val p = Presentation(context, vd.display)
    val view =
        ComposeView(p.context).apply {
          setViewTreeLifecycleOwner(owner)
          setViewTreeSavedStateRegistryOwner(owner)
          setViewTreeViewModelStoreOwner(owner)
          setContent { content() }
        }
    p.setContentView(view)
    if (!created) {
      owner.restore()
      owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
      created = true
    }
    owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
    owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
    p.show()
    presentation = p
  }

  override fun onSurfaceDestroyed(surfaceContainer: SurfaceContainer) = tearDown()

  override fun onVisibleAreaChanged(visibleArea: Rect) {
    CarMapState.visibleArea.value = Rect(visibleArea)
  }

  override fun onStableAreaChanged(stableArea: Rect) {
    CarMapState.stableArea.value = Rect(stableArea)
  }

  // Touch screens and rotary pan: move the map like a finger on the phone.
  override fun onScroll(distanceX: Float, distanceY: Float) {
    val map = CarMapState.map ?: return
    val d = density()
    map.panBy(DpOffset(androidx.compose.ui.unit.Dp(distanceX / d), androidx.compose.ui.unit.Dp(distanceY / d)))
  }

  override fun onFling(velocityX: Float, velocityY: Float) {
    val map = CarMapState.map ?: return
    val d = density()
    map.flingBy(DpOffset(androidx.compose.ui.unit.Dp(-velocityX * 0.1f / d), androidx.compose.ui.unit.Dp(-velocityY * 0.1f / d)))
  }

  override fun onScale(focusX: Float, focusY: Float, scaleFactor: Float) {
    CarMapState.map?.scaleBy(scaleFactor)
  }

  private fun density(): Float = presentation?.context?.resources?.displayMetrics?.density ?: 1f

  private fun tearDown() {
    presentation?.dismiss()
    presentation = null
    if (created && owner.registry.currentState.isAtLeast(Lifecycle.State.STARTED)) {
      owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
      owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
    }
    display?.release()
    display = null
  }

  /** The car screen is gone for good. */
  fun dispose() {
    tearDown()
    if (created) owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
    owner.viewModelStore.clear()
    CarMapState.map = null
  }

  private class SurfaceOwner : SavedStateRegistryOwner, ViewModelStoreOwner {
    val registry = LifecycleRegistry(this)
    private val saved = SavedStateRegistryController.create(this)
    override val lifecycle: Lifecycle get() = registry
    override val savedStateRegistry get() = saved.savedStateRegistry
    override val viewModelStore = ViewModelStore()

    fun restore() = saved.performRestore(null as Bundle?)
  }

  companion object {
    private const val TAG = "DrivrCarMap"
  }
}
