package app.drivr.share

import app.drivr.places.await
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/** What the screen shows about a running share. */
data class LiveShareState(
    val session: ShareSession? = null,
    val link: String? = null,
    /** Epoch ms of the last update the relay accepted. */
    val lastSentAt: Long = 0,
    /** The relay refused or can't be reached; updates are paused for a while. */
    val problem: String? = null,
)

/** Posts encrypted positions for one share at a time; see [ShareSession]. */
class LiveSharer(
    private val http: OkHttpClient,
    private val scope: CoroutineScope,
    private val now: () -> Long = System::currentTimeMillis,
) {
  private val _state = MutableStateFlow(LiveShareState())
  val state: StateFlow<LiveShareState> = _state.asStateFlow()
  private val pacer = SharePacer()
  private val mutex = Mutex()
  private var pacerFor: String? = null

  fun start(relay: String, viewerUrl: String, untilMs: Long = 0): ShareSession {
    val s = ShareSession.start(relay, now(), untilMs)
    _state.value = LiveShareState(session = s, link = s.link(viewerUrl))
    return s
  }

  /** A new position; posted when [SharePacer] says it's time. */
  fun offer(p: SharedPosition) {
    val s = _state.value.session ?: return
    if (s.until > 0 && now() > s.until) {
      stop(p)
      return
    }
    scope.launch(Dispatchers.IO) { send(s, p, force = false) }
  }

  /** Ends the share: one last "stopped" message, so the page says so instead of going quiet. */
  fun stop(last: SharedPosition?) {
    val s = _state.value.session ?: return
    _state.value = LiveShareState()
    if (last != null) scope.launch(Dispatchers.IO) { send(s, last.copy(state = "stopped"), force = true) }
  }

  private suspend fun send(s: ShareSession, p: SharedPosition, force: Boolean) =
      mutex.withLock {
        if (pacerFor != s.topic) {
          pacerFor = s.topic
          pacer.reset()
        }
        val t = now()
        if (!force && !pacer.shouldSend(p, t)) return@withLock
        val body = ShareCrypto.encrypt(s.key, p.toJson())
        val request =
            Request.Builder()
                .url("${s.relay}/${s.topic}")
                .post(body.toRequestBody("text/plain".toMediaType()))
                // Don't ping phones that happen to subscribe to the topic in the ntfy app.
                .header("X-Priority", "1")
                .build()
        val result = runCatching { http.newCall(request).await { r -> r.code } }
        val code = result.getOrNull()
        val stillThisShare = _state.value.session?.topic == s.topic
        if (code != null && code in 200..299) {
          pacer.sent(p, t)
          if (stillThisShare) _state.value = _state.value.copy(lastSentAt = t, problem = null)
        } else {
          pacer.failed(t, rateLimited = code == 429)
          if (stillThisShare) {
            _state.value =
                _state.value.copy(
                    problem = when {
                      code == 429 -> "429"
                      code != null -> "HTTP $code"
                      else -> result.exceptionOrNull()?.javaClass?.simpleName ?: "error"
                    })
          }
        }
      }
}
