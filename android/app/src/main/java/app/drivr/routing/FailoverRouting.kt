package app.drivr.routing

import android.util.Log
import app.drivr.PreferencesRouteAdapter
import com.stadiamaps.ferrostar.core.CustomRouteProvider
import java.io.IOException
import java.io.InterruptedIOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONObject
import uniffi.ferrostar.Route
import uniffi.ferrostar.RouteAdapterInterface
import uniffi.ferrostar.RouteRequest
import uniffi.ferrostar.UserLocation
import uniffi.ferrostar.Waypoint

/**
 * One Valhalla-compatible routing server: our own, a hosted one (Stadia Maps: the key goes in the
 * URL as `?api_key=...`) or the free FOSSGIS demo.
 */
data class RoutingEndpoint(val url: String) {
  /** Host only, for logs: never the API key. */
  val label: String get() = url.substringAfter("://").substringBefore('/').substringBefore('?')
}

object RoutingConfig {
  /** The free public FOSSGIS server: fair use, no guarantees. Always the last resort. */
  const val FOSSGIS = "https://valhalla1.openstreetmap.de/route"

  /**
   * Servers from a comma / whitespace separated list, in order of preference, without duplicates.
   * The FOSSGIS server is added at the end so a down or misconfigured own server never strands the
   * driver.
   */
  fun parse(spec: String?): List<RoutingEndpoint> =
      (spec.orEmpty().split(',', ' ', '\n', '\t').map { it.trim() }.filter { it.startsWith("http") } + FOSSGIS)
          .distinct()
          .map(::RoutingEndpoint)
}

/** A server answered, but not with a route. */
class RoutingHttpException(val code: Int, val serverMessage: String?) :
    IOException(serverMessage?.takeIf { it.isNotBlank() } ?: "HTTP $code")

/**
 * Remembers which servers failed lately, so a dead server is not waited on at every reroute.
 * A failed server goes to the back of the line for [penaltyMs]; then it gets its turn again.
 */
class EndpointHealth(
    private val count: Int,
    private val penaltyMs: Long = 60_000,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
) {
  private val failedAt = LongArray(count) { Long.MIN_VALUE }

  /** Indexes in the order to try them: healthy servers in configured order, then the rest. */
  @Synchronized
  fun order(): List<Int> {
    val now = clock()
    val (sick, ok) = (0 until count).partition { failedAt[it] != Long.MIN_VALUE && now - failedAt[it] < penaltyMs }
    return ok + sick.sortedBy { failedAt[it] }
  }

  @Synchronized fun failed(i: Int) { failedAt[i] = clock() }

  @Synchronized fun succeeded(i: Int) { failedAt[i] = Long.MIN_VALUE }
}

/**
 * Runs [attempts] one after the other, but does not wait idle on a slow one: if no answer came
 * within [hedgeAfterMs], the next one starts alongside it, and the first good answer wins (the
 * others are cancelled). A failed attempt starts the next one at once. Each attempt has at most
 * [attemptTimeoutMs]. When all fail, throws the most telling error: a server's own refusal
 * (e.g. "no route found") over a network error.
 */
suspend fun <T> hedged(
    attempts: List<suspend () -> T>,
    hedgeAfterMs: Long,
    attemptTimeoutMs: Long,
    onResult: (index: Int, error: Throwable?) -> Unit = { _, _ -> },
): T = coroutineScope {
  require(attempts.isNotEmpty())
  val results = Channel<Pair<Int, Result<T>>>(Channel.UNLIMITED)
  val jobs = mutableListOf<Job>()
  var started = 0
  var done = 0
  val errors = mutableListOf<Throwable>()
  fun startNext() {
    val i = started++
    jobs +=
        launch {
          val r =
              try {
                Result.success(withTimeout(attemptTimeoutMs) { attempts[i]() })
              } catch (e: TimeoutCancellationException) {
                Result.failure(InterruptedIOException("Routing server did not answer in time").apply { initCause(e) })
              } catch (e: CancellationException) {
                throw e
              } catch (e: Throwable) {
                Result.failure(e)
              }
          results.send(i to r)
        }
  }
  startNext()
  while (true) {
    val next =
        if (started < attempts.size) withTimeoutOrNull(hedgeAfterMs) { results.receive() }
        else results.receive()
    if (next == null) {
      startNext() // the current one is slow: ask the next server too
      continue
    }
    done++
    val (i, r) = next
    onResult(i, r.exceptionOrNull())
    if (r.isSuccess) {
      jobs.forEach { it.cancel() }
      return@coroutineScope r.getOrThrow()
    }
    errors += r.exceptionOrNull()!!
    if (started < attempts.size) startNext()
    else if (done == started) throw errors.firstOrNull { it is RoutingHttpException } ?: errors.last()
  }
  @Suppress("UNREACHABLE_CODE")
  error("unreachable")
}

/**
 * Valhalla routing over several servers. Ferrostar uses this for every route, reroutes included,
 * and so does the alternatives request. Each request carries the driver's avoid settings.
 *
 * Why: with one server, a server that hangs means a reroute that takes 20 s or never comes. Here a
 * slow server is overtaken after [hedgeAfterMs], a down server is skipped for a minute, and the free
 * FOSSGIS server is always there as the last resort.
 */
class FailoverRouting(
    val endpoints: List<RoutingEndpoint>,
    adapterFor: (RoutingEndpoint) -> RouteAdapterInterface,
    private val http: OkHttpClient,
    private val hedgeAfterMs: Long = 2_500,
    private val attemptTimeoutMs: Long = 10_000,
) : CustomRouteProvider {
  private val adapters by lazy { endpoints.map { PreferencesRouteAdapter(adapterFor(it)) } }
  val health = EndpointHealth(endpoints.size)

  /** The server that answered last, for the debug log and the settings screen. */
  @Volatile var lastServer: RoutingEndpoint? = null
    private set

  override suspend fun getRoutes(userLocation: UserLocation, waypoints: List<Waypoint>): List<Route> =
      routes(userLocation, waypoints)

  /** [editBody] changes the Valhalla request (alternatives, areas to avoid). */
  suspend fun routes(
      from: UserLocation,
      waypoints: List<Waypoint>,
      hedgeAfterMs: Long = this.hedgeAfterMs,
      editBody: ((JSONObject) -> JSONObject)? = null,
  ): List<Route> {
    // With a single server (FOSSGIS only), a slow or dropped request is asked once more instead
    // of waited out: the free server sometimes loses a request under load.
    val order = health.order().let { if (it.size == 1) it + it else it }
    val started = System.nanoTime()
    return hedged(
        order.map { i -> suspend { fetch(adapters[i], from, waypoints, editBody) } },
        hedgeAfterMs,
        attemptTimeoutMs,
    ) { pos, error ->
      val i = order[pos]
      val ms = (System.nanoTime() - started) / 1_000_000
      if (error == null) {
        health.succeeded(i)
        lastServer = endpoints[i]
        Log.i(TAG, "Route from ${endpoints[i].label} in $ms ms")
      } else {
        // A refusal ("no route") is an answer, not a sick server; a timeout or 5xx is.
        if (error !is RoutingHttpException || error.code >= 500 || error.code == 429 || error.code == 401 || error.code == 403) {
          health.failed(i)
        }
        Log.w(TAG, "Routing via ${endpoints[i].label} failed after $ms ms: ${error.message}")
      }
    }
  }

  private suspend fun fetch(
      adapter: RouteAdapterInterface,
      from: UserLocation,
      waypoints: List<Waypoint>,
      editBody: ((JSONObject) -> JSONObject)?,
  ): List<Route> {
    val request =
        when (val r = adapter.generateRequest(from, waypoints)) {
          is RouteRequest.HttpPost -> {
            val body = if (editBody == null) r.body else editBody(JSONObject(String(r.body))).toString().toByteArray()
            Request.Builder()
                .url(r.url)
                .apply { r.headers.forEach { (k, v) -> header(k, v) } }
                .post(body.toRequestBody((r.headers["Content-Type"] ?: "application/json").toMediaType()))
                .build()
          }
          is RouteRequest.HttpGet -> Request.Builder().url(r.url).apply { r.headers.forEach { (k, v) -> header(k, v) } }.build()
        }
    val bytes = http.newCall(request).await()
    val routes = adapter.parseResponse(bytes)
    if (routes.isEmpty()) throw RoutingHttpException(200, "No route")
    return routes
  }

  private companion object {
    const val TAG = "DrivrRouting"
  }
}

/** Runs the call without blocking a thread, and cancels it when the coroutine is cancelled. */
private suspend fun Call.await(): ByteArray =
    suspendCancellableCoroutine { cont ->
      cont.invokeOnCancellation { cancel() }
      enqueue(
          object : Callback {
            override fun onFailure(call: Call, e: IOException) {
              if (cont.isActive) cont.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
              response.use {
                val body = runCatching { it.body.bytes() }
                when {
                  !cont.isActive -> Unit
                  body.isFailure -> cont.resumeWithException(body.exceptionOrNull()!!)
                  !it.isSuccessful ->
                      cont.resumeWithException(RoutingHttpException(it.code, valhallaError(body.getOrNull())))
                  cont.isActive -> cont.resume(body.getOrThrow())
                }
              }
            }
          })
    }

/** Valhalla's own error text ("No path could be found for input"), if the body has one. */
private fun valhallaError(body: ByteArray?): String? =
    runCatching { JSONObject(String(body ?: return null)).optString("error").takeIf { it.isNotBlank() } }.getOrNull()
