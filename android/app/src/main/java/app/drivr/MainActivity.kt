package app.drivr

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import app.drivr.i18n.AppLanguage
import app.drivr.i18n.L10n
import app.drivr.ui.NavigationScene
import com.stadiamaps.ferrostar.core.AndroidTtsStatusListener

class MainActivity : ComponentActivity(), AndroidTtsStatusListener {
  // Shared with the Android Auto screen (see AppModule.navigation).
  private val viewModel: DrivrViewModel get() = AppModule.navigation

  override fun attachBaseContext(newBase: Context) {
    super.attachBaseContext(AppLanguage.wrap(newBase))
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    AppModule.ttsObserver.statusObserver = this
    AppModule.ferrostarCore.spokenInstructionObserver = AppModule.ttsObserver

    enableEdgeToEdge()
    setContent {
      MaterialTheme(colorScheme = darkColorScheme()) { Surface { NavigationScene(viewModel) } }
    }
  }

  override fun onStart() {
    super.onStart()
    viewModel.setInForeground(true)
    AppModule.ttsObserver.start()
  }

  override fun onResume() {
    super.onResume()
    // Picks up notification access granted in system settings, and the current player.
    AppModule.music.refresh()
  }

  override fun onStop() {
    super.onStop()
    viewModel.setInForeground(false)
  }

  override fun onDestroy() {
    super.onDestroy()
    AppModule.ttsObserver.shutdown()
  }

  override fun onTtsInitialized(tts: TextToSpeech?, status: Int) {
    tts?.language = L10n.locale
    AppModule.tts = tts
  }

  override fun onTtsSpeakError(utteranceId: String, status: Int) {
    Log.e("MainActivity", "TTS error for $utteranceId: $status")
  }

  override fun onTtsShutdownAndRelease() {
    AppModule.tts = null
  }
}
