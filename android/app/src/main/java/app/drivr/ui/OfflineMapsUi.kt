package app.drivr.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.drivr.R
import app.drivr.offline.OfflineMapsState
import app.drivr.offline.OfflineRegions
import app.drivr.offline.RegionDef
import app.drivr.offline.RegionPhase
import app.drivr.offline.RegionState
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.delay

/** What the offline-maps screen can ask for. */
data class OfflineMapsActions(
    val onDownload: (RegionDef) -> Unit = {},
    val onPause: (RegionDef) -> Unit = {},
    val onResume: (RegionDef) -> Unit = {},
    val onUpdate: (RegionDef) -> Unit = {},
    val onRetry: (RegionDef) -> Unit = {},
    val onDelete: (RegionDef) -> Unit = {},
    val onWifiOnly: (Boolean) -> Unit = {},
)

/** One line for the Settings row: "Utrecht, Gelderland · 412 MB" or the invitation to download. */
@Composable
fun offlineMapsSummary(state: OfflineMapsState): String =
    if (state.regions.isEmpty()) stringResource(R.string.offline_summary_none)
    else stringResource(R.string.offline_summary, state.regions.joinToString(", ") { it.def.name }, formatBytes(state.regions.sumOf { it.mapBytes + it.searchBytes }))

/**
 * Settings › Offline maps: areas on the phone (progress, size, update, delete) and areas to add,
 * each with its size before you download it.
 */
@Composable
fun OfflineMapsScreen(state: OfflineMapsState, actions: OfflineMapsActions, onClose: () -> Unit, modifier: Modifier = Modifier) {
  Column(modifier.fillMaxSize().background(Color(0xFF0E1013)).statusBarsPadding().navigationBarsPadding()) {
    Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = 12.dp, top = 12.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
      Text("‹", color = Drivr.accent, fontSize = 30.sp, modifier = Modifier.clip(RoundedCornerShape(10.dp)).clickable(onClick = onClose).padding(horizontal = 12.dp))
      Text(stringResource(R.string.offline_title), color = Drivr.text, fontSize = 24.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
    }
    Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
      Text(stringResource(R.string.offline_intro), color = Drivr.textMuted, fontSize = 14.sp, lineHeight = 20.sp, modifier = Modifier.padding(horizontal = 4.dp))
      if (state.regions.isNotEmpty()) {
        Section(stringResource(R.string.offline_on_phone)) {
          state.regions.forEachIndexed { i, r ->
            if (i > 0) Divider()
            DownloadedRegion(r, state, actions)
          }
        }
      }
      Section(stringResource(R.string.offline_add)) {
        val have = state.regions.map { it.def.id }.toSet()
        OfflineRegions.ALL.filter { it.id !in have }.forEachIndexed { i, def ->
          if (i > 0) Divider()
          AvailableRegion(def, state.freeBytes, actions)
        }
      }
      Section(stringResource(R.string.offline_downloads)) {
        Toggle(stringResource(R.string.offline_wifi_only), stringResource(R.string.offline_wifi_only_sub), state.wifiOnly, onChange = actions.onWifiOnly)
        if (state.freeBytes > 0) {
          Text(stringResource(R.string.offline_free, formatBytes(state.freeBytes)), color = Drivr.textMuted, fontSize = 13.sp,
              modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp))
        }
      }
      Text(stringResource(R.string.offline_routing_note), color = Drivr.inactive, fontSize = 12.sp, lineHeight = 17.sp,
          modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp))
    }
  }
}

@Composable
private fun DownloadedRegion(r: RegionState, state: OfflineMapsState, actions: OfflineMapsActions) {
  Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 10.dp)) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      Column(Modifier.weight(1f)) {
        Text(r.def.name, color = Drivr.text, fontSize = 17.sp, fontWeight = FontWeight.Medium)
        val (line, color) = statusLine(r, state)
        Text(line, color = color, fontSize = 13.sp)
      }
      when (r.phase) {
        RegionPhase.DOWNLOADING, RegionPhase.WAITING_WIFI -> SmallAction(stringResource(R.string.offline_pause)) { actions.onPause(r.def) }
        RegionPhase.PAUSED -> SmallAction(stringResource(R.string.offline_resume)) { actions.onResume(r.def) }
        RegionPhase.FAILED -> SmallAction(stringResource(R.string.offline_retry)) { actions.onRetry(r.def) }
        RegionPhase.READY -> if (!r.updating) SmallAction(stringResource(if (r.error != null) R.string.offline_retry else R.string.offline_update)) { actions.onUpdate(r.def) }
        RegionPhase.INDEXING -> {}
      }
      DeleteAction { actions.onDelete(r.def) }
    }
    val showBar = r.phase == RegionPhase.DOWNLOADING || r.phase == RegionPhase.PAUSED || r.phase == RegionPhase.WAITING_WIFI || r.phase == RegionPhase.INDEXING || r.updating
    if (showBar) {
      Spacer(Modifier.height(8.dp))
      LinearProgressIndicator(
          progress = { r.progress },
          modifier = Modifier.fillMaxWidth().padding(end = 8.dp),
          color = if (r.phase == RegionPhase.INDEXING) Drivr.ok else Drivr.accent,
          trackColor = Drivr.cardBand,
      )
    }
  }
}

@Composable
private fun statusLine(r: RegionState, state: OfflineMapsState): Pair<String, Color> {
  val pct = (r.progress * 100).toInt()
  return when {
    r.updating && r.phase == RegionPhase.READY ->
        stringResource(R.string.offline_status_updating, pct) to Drivr.textMuted
    r.phase == RegionPhase.DOWNLOADING && r.error != null ->
        stringResource(R.string.offline_status_retrying_reason, r.error) to Drivr.hint
    r.phase == RegionPhase.DOWNLOADING && r.mapBytes == 0L -> stringResource(R.string.offline_status_starting) to Drivr.textMuted
    r.phase == RegionPhase.DOWNLOADING ->
        stringResource(R.string.offline_status_downloading, pct, formatBytes(r.mapBytes)) to Drivr.textMuted
    r.phase == RegionPhase.WAITING_WIFI -> stringResource(R.string.offline_status_waiting_wifi, pct) to Drivr.hint
    r.phase == RegionPhase.PAUSED -> stringResource(R.string.offline_status_paused, pct) to Drivr.textMuted
    r.phase == RegionPhase.INDEXING -> stringResource(R.string.offline_status_indexing, pct) to Drivr.textMuted
    r.phase == RegionPhase.FAILED ->
        (r.error?.let { stringResource(R.string.offline_status_failed_reason, pct, it) } ?: stringResource(R.string.offline_status_failed)) to Drivr.hint
    r.phase == RegionPhase.READY && r.error != null -> stringResource(R.string.offline_status_update_failed, r.error) to Drivr.hint
    else -> {
      val date = DateFormat.getDateInstance(DateFormat.MEDIUM, app.drivr.i18n.L10n.locale).format(Date(r.downloadedAtMs))
      stringResource(R.string.offline_status_ready, formatBytes(r.mapBytes + r.searchBytes), formatCount(r.addresses), date) to Drivr.ok
    }
  }
}

@Composable
private fun AvailableRegion(def: RegionDef, freeBytes: Long, actions: OfflineMapsActions) {
  val bytes = remember(def) { OfflineRegions.estimateBytes(def) }
  // The search index adds roughly a fifth to the map.
  val total = bytes + bytes / 5
  val fits = freeBytes == 0L || total * 2 < freeBytes
  Row(Modifier.fillMaxWidth().clickable(enabled = fits) { actions.onDownload(def) }.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
    Column(Modifier.weight(1f)) {
      Text(def.name, color = Drivr.text, fontSize = 16.sp)
      Text(
          if (fits) stringResource(R.string.offline_size_estimate, formatBytes(total)) else stringResource(R.string.offline_no_space, formatBytes(total)),
          color = if (fits) Drivr.textMuted else Drivr.hint, fontSize = 13.sp)
    }
    Text(stringResource(R.string.offline_download), color = if (fits) Drivr.accent else Drivr.inactive, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
  }
}

@Composable
private fun SmallAction(label: String, onClick: () -> Unit) {
  Text(label, color = Drivr.accent, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
      modifier = Modifier.clip(RoundedCornerShape(10.dp)).clickable(onClick = onClick).padding(horizontal = 10.dp, vertical = 8.dp))
}

/** Delete takes two taps: the first turns it into "Delete?" for a few seconds. */
@Composable
private fun DeleteAction(onDelete: () -> Unit) {
  var armed by remember { mutableStateOf(false) }
  LaunchedEffect(armed) { if (armed) { delay(3500); armed = false } }
  Text(
      if (armed) stringResource(R.string.offline_delete_confirm) else "✕",
      color = if (armed) Color(0xFFFF6B5E) else Drivr.textMuted, fontSize = if (armed) 15.sp else 17.sp, fontWeight = FontWeight.SemiBold,
      modifier = Modifier.clip(RoundedCornerShape(10.dp)).clickable { if (armed) { armed = false; onDelete() } else armed = true }
          .padding(horizontal = 10.dp, vertical = 8.dp))
}

@Composable
private fun Divider() {
  Spacer(Modifier.fillMaxWidth().padding(start = 16.dp).height(1.dp).background(Drivr.cardBand))
}

fun formatBytes(b: Long): String =
    when {
      b >= 1_000_000_000 -> String.format(java.util.Locale.getDefault(), "%.1f GB", b / 1e9)
      b >= 1_000_000 -> "${b / 1_000_000} MB"
      else -> "${(b / 1000).coerceAtLeast(1)} KB"
    }

private fun formatCount(n: Long): String =
    when {
      n >= 1_000_000 -> String.format(java.util.Locale.getDefault(), "%.1f M", n / 1e6)
      n >= 10_000 -> "${n / 1000}k"
      else -> n.toString()
    }
