package app.drivr.offline

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.StatFs
import android.util.Log
import java.io.File
import java.util.zip.GZIPInputStream
import java.util.zip.InflaterInputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.maplibre.android.MapLibre
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.offline.OfflineGeometryRegionDefinition
import org.maplibre.android.offline.OfflineManager
import org.maplibre.android.offline.OfflineRegion
import org.maplibre.android.offline.OfflineRegionError
import org.maplibre.android.offline.OfflineRegionStatus
import org.maplibre.android.offline.OfflineTilePyramidRegionDefinition
import org.maplibre.android.storage.FileSource
import org.maplibre.geojson.Point
import org.maplibre.geojson.Polygon

/** Where a downloaded area stands. */
enum class RegionPhase { WAITING_WIFI, DOWNLOADING, PAUSED, INDEXING, READY, FAILED }

data class RegionState(
    val def: RegionDef,
    val phase: RegionPhase,
    /** 0..1 of the download (or of building the search index while [phase] is INDEXING). */
    val progress: Float = 0f,
    /** Map data on the phone, bytes. */
    val mapBytes: Long = 0,
    /** Search index on the phone, bytes. */
    val searchBytes: Long = 0,
    val addresses: Long = 0,
    val names: Long = 0,
    /** When this copy of the map was downloaded (epoch ms). */
    val downloadedAtMs: Long = 0,
    /** A fresh copy is downloading next to this one ("Update"). */
    val updating: Boolean = false,
    val error: String? = null,
)

data class OfflineMapsState(
    val regions: List<RegionState> = emptyList(),
    val wifiOnly: Boolean = true,
    val onWifi: Boolean = true,
    val freeBytes: Long = 0,
) {
  fun regionFor(id: String) = regions.firstOrNull { it.def.id == id }
}

/**
 * Map areas on the phone. The map tiles go through MapLibre's own offline database (the same
 * tiles, fonts and style the map uses online), so with the area downloaded the map draws exactly
 * the same without a connection. Then a search index is built on the phone from those tiles
 * ([SearchIndexBuilder]); nothing else is downloaded.
 *
 * - Wi-Fi only by default: a download waits (and pauses) on mobile data.
 * - Downloads resume where they were after the app was closed.
 * - Update downloads a fresh copy next to the old one; the old one stays usable until the new one
 *   is complete, then is deleted.
 */
class OfflineMaps(private val context: Context, val searchFiles: SearchIndexFiles) {
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
  private val prefs = context.getSharedPreferences("offline_maps", Context.MODE_PRIVATE)
  private val _state = MutableStateFlow(OfflineMapsState(wifiOnly = prefs.getBoolean("wifi_only", true)))
  val state: StateFlow<OfflineMapsState> = _state.asStateFlow()

  private val manager: OfflineManager by lazy {
    MapLibre.getInstance(context)
    OfflineManager.getInstance(context)
  }

  /** MapLibre region per area: the live one, and a fresh copy while updating. */
  private val live = HashMap<String, OfflineRegion>()
  private val fresh = HashMap<String, OfflineRegion>()
  private val indexJobs = HashMap<String, Job>()
  private val lastProgressAt = HashMap<String, Long>()
  private val lastError = HashMap<String, String>()
  private var started = false

  /** Load what is on the phone and carry on with unfinished downloads. Call on the main thread. */
  fun start() {
    if (started) return
    started = true
    watchNetwork()
    watchStalls()
    refreshFreeSpace()
    manager.listOfflineRegions(object : OfflineManager.ListOfflineRegionsCallback {
      override fun onList(offlineRegions: Array<OfflineRegion>?) {
        val regions = offlineRegions.orEmpty().mapNotNull { r -> Meta.parse(r.metadata)?.let { it to r } }
        // A copy that replaces another one is the "fresh" one of its area.
        for ((meta, r) in regions.sortedBy { it.first.created }) {
          val def = OfflineRegions.byId(meta.id) ?: continue
          if (r.definition.styleURL != STYLE_URL) {
            // Made by the first version (asset:// style, which never downloads): start it again.
            r.delete(object : OfflineRegion.OfflineRegionDeleteCallback {
              override fun onDelete() { if (!live.containsKey(def.id)) download(def) }
              override fun onError(error: String) { Log.w(TAG, "delete old region: $error") }
            })
            continue
          }
          val old = live[def.id]
          if (old != null && meta.replaces == old.id) fresh[def.id] = r else {
            if (old != null) fresh[def.id] = r else live[def.id] = r
          }
          observe(def, r, meta)
        }
      }
      override fun onError(error: String) { Log.w(TAG, "listOfflineRegions: $error") }
    })
  }

  fun setWifiOnly(on: Boolean) {
    prefs.edit().putBoolean("wifi_only", on).apply()
    _state.update { it.copy(wifiOnly = on) }
    applyNetworkRule()
  }

  fun download(def: RegionDef) {
    if (live.containsKey(def.id)) return
    put(RegionState(def, RegionPhase.DOWNLOADING, downloadedAtMs = System.currentTimeMillis()))
    create(def, replaces = null) { live[def.id] = it }
  }

  /** Download a fresh copy; the current one stays until it is complete. */
  fun update(def: RegionDef) {
    val old = live[def.id] ?: return download(def)
    if (fresh.containsKey(def.id)) return retry(def)
    modify(def.id) { it.copy(updating = true, error = null) }
    create(def, replaces = old.id) { fresh[def.id] = it }
  }

  fun pause(def: RegionDef) {
    regionDownloading(def.id)?.let { r ->
      r.setDownloadState(OfflineRegion.STATE_INACTIVE)
      setPaused(r, true)
    }
    modify(def.id) { it.copy(phase = RegionPhase.PAUSED) }
  }

  fun resume(def: RegionDef) {
    regionDownloading(def.id)?.let { r ->
      setPaused(r, false)
      modify(def.id) { it.copy(phase = RegionPhase.DOWNLOADING, error = null) }
      applyNetworkRule()
    }
  }

  /** Start a stopped or failed download again where it was. */
  fun retry(def: RegionDef) {
    val r = regionDownloading(def.id) ?: return download(def)
    lastError.remove(def.id)
    lastProgressAt[def.id] = System.currentTimeMillis()
    setPaused(r, false)
    if (fresh.containsKey(def.id)) modify(def.id) { it.copy(updating = true, error = null) }
    else modify(def.id) { it.copy(phase = RegionPhase.DOWNLOADING, error = null) }
    r.setDownloadState(OfflineRegion.STATE_INACTIVE)
    applyNetworkRule()
  }

  /** A download that should be running but hasn't moved for [STALL_MS] stops with its reason. */
  private fun watchStalls() {
    scope.launch {
      while (isActive) {
        kotlinx.coroutines.delay(10_000)
        val now = System.currentTimeMillis()
        for (rs in state.value.regions) {
          val downloading = rs.phase == RegionPhase.DOWNLOADING || (rs.updating && rs.phase == RegionPhase.READY)
          if (!downloading) continue
          val since = lastProgressAt.getOrPut(rs.def.id) { now }
          if (now - since < STALL_MS) continue
          regionDownloading(rs.def.id)?.setDownloadState(OfflineRegion.STATE_INACTIVE)
          val reason = lastError[rs.def.id] ?: app.drivr.i18n.L10n.s(app.drivr.R.string.offline_err_no_answer)
          modify(rs.def.id) {
            if (it.updating && it.phase == RegionPhase.READY) it.copy(updating = false, error = reason)
            else it.copy(phase = RegionPhase.FAILED, error = reason)
          }
        }
      }
    }
  }

  private fun describe(reason: String, message: String): String {
    val r = app.drivr.i18n.L10n
    return when (reason) {
      OfflineRegionError.REASON_CONNECTION -> r.s(app.drivr.R.string.offline_err_connection)
      OfflineRegionError.REASON_SERVER -> r.s(app.drivr.R.string.offline_err_server, message.take(80))
      OfflineRegionError.REASON_NOT_FOUND -> r.s(app.drivr.R.string.offline_err_not_found)
      else -> message.take(120).ifBlank { reason }
    }
  }

  fun delete(def: RegionDef) {
    indexJobs.remove(def.id)?.cancel()
    listOfNotNull(live.remove(def.id), fresh.remove(def.id)).forEach { r ->
      r.setDownloadState(OfflineRegion.STATE_INACTIVE)
      r.setObserver(null)
      r.delete(object : OfflineRegion.OfflineRegionDeleteCallback {
        override fun onDelete() = refreshFreeSpace()
        override fun onError(error: String) { Log.w(TAG, "delete: $error") }
      })
    }
    scope.launch(Dispatchers.IO) { searchFiles.delete(def.id) }
    _state.update { s -> s.copy(regions = s.regions.filterNot { it.def.id == def.id }) }
  }

  // --- MapLibre regions -------------------------------------------------------------------------

  private fun create(def: RegionDef, replaces: Long?, created: (OfflineRegion) -> Unit) {
    val pixelRatio = context.resources.displayMetrics.density
    val definition =
        if (def.outline != null) {
          val ring = def.outline.map { (lon, lat) -> Point.fromLngLat(lon, lat) }
          OfflineGeometryRegionDefinition(STYLE_URL, Polygon.fromLngLats(listOf(ring)), OfflineRegions.MIN_ZOOM.toDouble(), OfflineRegions.MAX_ZOOM.toDouble(), pixelRatio)
        } else {
          val bounds = LatLngBounds.Builder()
              .include(org.maplibre.android.geometry.LatLng(def.south, def.west))
              .include(org.maplibre.android.geometry.LatLng(def.north, def.east))
              .build()
          OfflineTilePyramidRegionDefinition(STYLE_URL, bounds, OfflineRegions.MIN_ZOOM.toDouble(), OfflineRegions.MAX_ZOOM.toDouble(), pixelRatio)
        }
    val meta = Meta(def.id, System.currentTimeMillis(), paused = false, replaces = replaces)
    manager.createOfflineRegion(definition, meta.bytes(), object : OfflineManager.CreateOfflineRegionCallback {
      override fun onCreate(offlineRegion: OfflineRegion) {
        created(offlineRegion)
        observe(def, offlineRegion, meta)
      }
      override fun onError(error: String) {
        modify(def.id) { it.copy(phase = RegionPhase.FAILED, error = error, updating = false) }
      }
    })
  }

  private fun observe(def: RegionDef, r: OfflineRegion, meta: Meta) {
    val isFresh = { fresh[def.id] === r }
    if (state.value.regionFor(def.id) == null) {
      put(RegionState(def, if (meta.paused) RegionPhase.PAUSED else RegionPhase.DOWNLOADING, downloadedAtMs = meta.created))
    }
    r.setObserver(object : OfflineRegion.OfflineRegionObserver {
      override fun onStatusChanged(status: OfflineRegionStatus) = onStatus(def, r, status, isFresh())
      override fun onError(error: OfflineRegionError) {
        // MapLibre retries by itself; show why it is retrying. If nothing moves for STALL_MS the
        // watchdog stops the download and offers Retry with this reason.
        Log.w(TAG, "${def.id}: ${error.reason} ${error.message}")
        lastError[def.id] = describe(error.reason, error.message)
        modify(def.id) { it.copy(error = lastError[def.id]) }
      }
      override fun mapboxTileCountLimitExceeded(limit: Long) {
        modify(def.id) { it.copy(phase = RegionPhase.FAILED, error = "Tile limit $limit") }
      }
    })
    r.getStatus(object : OfflineRegion.OfflineRegionStatusCallback {
      override fun onStatus(status: OfflineRegionStatus?) {
        status ?: return
        if (status.isComplete) onStatus(def, r, status, isFresh())
        else if (!meta.paused) applyNetworkRule()
        else modify(def.id) { it.copy(phase = RegionPhase.PAUSED, progress = fraction(status)) }
      }
      override fun onError(error: String?) { Log.w(TAG, "getStatus: $error") }
    })
  }

  private fun onStatus(def: RegionDef, r: OfflineRegion, status: OfflineRegionStatus, isFresh: Boolean) {
    lastProgressAt[def.id] = System.currentTimeMillis()
    if (status.completedResourceCount > 0) lastError.remove(def.id)
    if (!status.isComplete) {
      if (isFresh) modify(def.id) { it.copy(updating = true, progress = fraction(status)) }
      else modify(def.id) { s ->
        s.copy(progress = fraction(status), mapBytes = status.completedResourceSize, error = lastError[def.id],
            phase = if (s.phase == RegionPhase.PAUSED || s.phase == RegionPhase.WAITING_WIFI) s.phase else RegionPhase.DOWNLOADING)
      }
      return
    }
    r.setDownloadState(OfflineRegion.STATE_INACTIVE)
    refreshFreeSpace()
    val haveIndex = searchFiles.file(def.id).exists()
    if (!isFresh && haveIndex && fresh[def.id] == null) {
      ready(def, status.completedResourceSize)
    } else if (indexJobs[def.id]?.isActive != true) {
      buildIndex(def, r, status.completedResourceSize, isFresh)
    }
  }

  private fun ready(def: RegionDef, mapBytes: Long) {
    scope.launch {
      val meta = withContext(Dispatchers.IO) { searchFiles.meta(def.id) }
      val bytes = withContext(Dispatchers.IO) { searchFiles.file(def.id).length() }
      modify(def.id) {
        it.copy(phase = RegionPhase.READY, progress = 1f, mapBytes = mapBytes, searchBytes = bytes, error = null, updating = fresh.containsKey(def.id) && it.updating,
            names = meta["names"]?.toLongOrNull() ?: 0, addresses = meta["addresses"]?.toLongOrNull() ?: 0)
      }
    }
  }

  // --- Search index -----------------------------------------------------------------------------

  private fun buildIndex(def: RegionDef, r: OfflineRegion, mapBytes: Long, isFresh: Boolean) {
    if (!isFresh) modify(def.id) { it.copy(phase = RegionPhase.INDEXING, progress = 0f, mapBytes = mapBytes) }
    indexJobs[def.id] = scope.launch {
      val ok = withContext(Dispatchers.IO) {
        runCatching { indexTiles(def, r.id) { p -> scope.launch { if (!isFresh) modify(def.id) { it.copy(progress = p) } } } }
            .onFailure { Log.w(TAG, "search index ${def.id}", it) }
            .isSuccess
      }
      if (!ok) {
        modify(def.id) { it.copy(phase = if (isFresh) it.phase else RegionPhase.FAILED, error = "Search index", updating = false) }
        return@launch
      }
      if (isFresh) {
        // The fresh copy is complete: it becomes the area, the old one goes.
        val old = live[def.id]
        live[def.id] = r
        fresh.remove(def.id)
        old?.delete(object : OfflineRegion.OfflineRegionDeleteCallback {
          override fun onDelete() = refreshFreeSpace()
          override fun onError(error: String) {}
        })
        modify(def.id) { it.copy(updating = false, downloadedAtMs = System.currentTimeMillis()) }
      }
      ready(def, mapBytes)
    }
  }

  /** Reads the area's z14 tiles from MapLibre's database and writes `search-<id>.db`. */
  private fun indexTiles(def: RegionDef, regionId: Long, progress: (Float) -> Unit) {
    val mbgl = File(FileSource.getResourcesCachePath(context), "mbgl-offline.db")
    val tmp = searchFiles.tempFile(def.id).apply { delete() }
    AndroidSql.open(mbgl, readOnly = true).use { tiles ->
      // Short queries in small batches: a long-running read would block the map's own cache writes.
      val ids = tiles.query(TILE_IDS, arrayOf(regionId)) { it.long(0) }
      val count = ids.size.coerceAtLeast(1)
      AndroidSql.open(tmp, readOnly = false).use { out ->
        out.exec("PRAGMA journal_mode=OFF")
        out.exec("PRAGMA synchronous=OFF")
        val b = SearchIndexBuilder(out)
        var done = 0L
        for (pass in 0..1) {
          for (batch in ids.chunked(16)) {
            val rows = tiles.query("SELECT x, y, data, compressed FROM tiles WHERE id IN (${batch.joinToString(",")})", emptyArray()) { r ->
              Triple(r.long(0).toInt(), r.long(1).toInt(), r.blob(2)?.let { unpack(it, r.long(3) != 0L) })
            }
            for ((x, y, data) in rows) {
              if (data == null) continue
              if (pass == 0) b.addPlaces(14, x, y, data) else b.addTile(14, x, y, data)
            }
            done += batch.size
            progress(done.toFloat() / (2 * count))
          }
        }
        b.finish(mapOf("region" to def.id, "tiles" to count.toString(), "built" to System.currentTimeMillis().toString()))
        runCatching { out.exec("VACUUM") }
      }
    }
    searchFiles.install(def.id)
  }

  private fun unpack(blob: ByteArray, compressed: Boolean): ByteArray {
    val raw = if (compressed) InflaterInputStream(blob.inputStream()).readBytes() else blob
    return if (raw.size > 2 && raw[0] == 0x1f.toByte() && raw[1] == 0x8b.toByte()) GZIPInputStream(raw.inputStream()).readBytes() else raw
  }

  // --- Network ----------------------------------------------------------------------------------

  private fun watchNetwork() {
    val cm = context.getSystemService(ConnectivityManager::class.java) ?: return
    fun set(caps: NetworkCapabilities?) {
      val wifi = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == true
      scope.launch {
        _state.update { it.copy(onWifi = wifi) }
        applyNetworkRule()
      }
    }
    set(cm.getNetworkCapabilities(cm.activeNetwork))
    cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
      override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = set(caps)
      override fun onLost(network: Network) = set(null)
    })
  }

  /** Run downloads that aren't paused, unless "Wi-Fi only" and on mobile data. */
  private fun applyNetworkRule() {
    val s = state.value
    val allowed = !s.wifiOnly || s.onWifi
    for (def in OfflineRegions.ALL) {
      val r = regionDownloading(def.id) ?: continue
      val rs = s.regionFor(def.id) ?: continue
      if (rs.phase == RegionPhase.PAUSED || rs.phase == RegionPhase.INDEXING || rs.phase == RegionPhase.FAILED && !rs.updating) continue
      if (rs.phase == RegionPhase.READY && !rs.updating) continue
      if (allowed && rs.phase != RegionPhase.DOWNLOADING) lastProgressAt[def.id] = System.currentTimeMillis()
      r.setDownloadState(if (allowed) OfflineRegion.STATE_ACTIVE else OfflineRegion.STATE_INACTIVE)
      if (rs.phase != RegionPhase.READY) modify(def.id) { it.copy(phase = if (allowed) RegionPhase.DOWNLOADING else RegionPhase.WAITING_WIFI) }
    }
  }

  // --- Helpers ----------------------------------------------------------------------------------

  /** The region still downloading for an area: the fresh copy while updating, else the live one. */
  private fun regionDownloading(id: String): OfflineRegion? = fresh[id] ?: live[id]

  private fun setPaused(r: OfflineRegion, paused: Boolean) {
    val meta = Meta.parse(r.metadata) ?: return
    r.updateMetadata(meta.copy(paused = paused).bytes(), object : OfflineRegion.OfflineRegionUpdateMetadataCallback {
      override fun onUpdate(metadata: ByteArray) {}
      override fun onError(error: String) {}
    })
  }

  private fun refreshFreeSpace() {
    scope.launch {
      val free = withContext(Dispatchers.IO) { runCatching { StatFs(context.filesDir.path).availableBytes }.getOrDefault(0L) }
      _state.update { it.copy(freeBytes = free) }
    }
  }

  private fun put(rs: RegionState) =
      _state.update { s -> s.copy(regions = (s.regions.filterNot { it.def.id == rs.def.id } + rs).sortedBy { OfflineRegions.ALL.indexOf(it.def) }) }

  private fun modify(id: String, f: (RegionState) -> RegionState) =
      _state.update { s -> s.copy(regions = s.regions.map { if (it.def.id == id) f(it) else it }) }

  private fun fraction(s: OfflineRegionStatus) =
      if (s.requiredResourceCount <= 0) 0f else (s.completedResourceCount.toFloat() / s.requiredResourceCount).coerceIn(0f, 1f)

  /** What Drivr stores with each MapLibre region. */
  data class Meta(val id: String, val created: Long, val paused: Boolean, val replaces: Long?) {
    fun bytes(): ByteArray =
        JSONObject().apply {
          put("id", id); put("created", created); put("paused", paused)
          replaces?.let { put("replaces", it) }
        }.toString().toByteArray()

    companion object {
      fun parse(b: ByteArray?): Meta? =
          runCatching {
            val o = JSONObject(String(b ?: return null))
            Meta(o.getString("id"), o.optLong("created"), o.optBoolean("paused"), if (o.has("replaces")) o.getLong("replaces") else null)
          }.getOrNull()
    }
  }

  companion object {
    private const val TAG = "OfflineMaps"
    /**
     * The style MapLibre reads to know what to download. It must be an http(s) URL: the offline
     * downloader fetches it over the network and can't open `asset://` (with an asset style every
     * download failed on its very first request and stayed at 0 %). OpenFreeMap's Positron uses the
     * same tile source (`https://tiles.openfreemap.org/planet`) and font host as Drivr's own day and
     * night styles, with the same fonts (Noto Sans Regular and Bold) plus Italic, so everything
     * Drivr's map needs is in the download and the map looks the same offline.
     */
    const val STYLE_URL = "https://tiles.openfreemap.org/styles/positron"
    /** No progress for this long while it should be downloading: stop and say why. */
    const val STALL_MS = 60_000L
    private const val TILE_IDS =
        "SELECT t.id FROM region_tiles rt JOIN tiles t ON t.id = rt.tile_id WHERE rt.region_id = ? AND t.z = 14"
  }
}

/** Online = a network that reaches the internet (validated). */
fun Context.isOnline(): Boolean {
  val cm = getSystemService(ConnectivityManager::class.java) ?: return true
  val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
  return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
}
