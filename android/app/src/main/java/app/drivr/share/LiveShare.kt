package app.drivr.share

import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.math.abs
import org.json.JSONObject

/**
 * Live location sharing without a Drivr server and without accounts.
 *
 * The phone encrypts each position (AES-256-GCM, a fresh random key per share) and posts it to a
 * free public relay (ntfy.sh by default, or your own ntfy server) under a random topic. Whoever
 * has the link opens a static page (site/live/ on GitHub Pages) that reads the topic and
 * decrypts in the browser. The key only exists in the link's #fragment, which browsers never
 * send to a server, so the relay and the page host see random bytes and timing only.
 *
 * What it can't hide: that someone posts to that topic, how often, and from which IP address
 * (the relay sees the phone's IP). Anyone with the link can follow until the share stops.
 */
data class ShareSession(
    /** Random topic name on the relay (also unguessable: 120 bits). */
    val topic: String,
    /** AES-256 key, raw bytes. */
    val key: ByteArray,
    val relay: String,
    val startedAt: Long,
    /** Stop by itself at this time (epoch ms), or 0 = when the trip ends. */
    val until: Long,
) {
  /** The link to send: the page, then everything it needs in the #fragment. */
  fun link(viewerUrl: String): String {
    val k = Base64.getUrlEncoder().withoutPadding().encodeToString(key)
    val relayPart = if (relay.trimEnd('/') == DEFAULT_RELAY) "" else "&r=" + java.net.URLEncoder.encode(relay.trimEnd('/'), "UTF-8")
    return "${viewerUrl.trimEnd('/')}/#t=$topic&k=$k$relayPart"
  }

  override fun equals(other: Any?) = other is ShareSession && other.topic == topic
  override fun hashCode() = topic.hashCode()

  companion object {
    const val DEFAULT_RELAY = "https://ntfy.sh"
    const val DEFAULT_VIEWER = "https://sarcque.github.io/drivr/live"

    fun start(relay: String = DEFAULT_RELAY, now: Long = System.currentTimeMillis(), untilMs: Long = 0, random: SecureRandom = SecureRandom()): ShareSession {
      val alphabet = "abcdefghijklmnopqrstuvwxyz234567"
      val topic = "drivr-" + (1..24).map { alphabet[random.nextInt(alphabet.length)] }.joinToString("")
      val key = ByteArray(32).also(random::nextBytes)
      return ShareSession(topic, key, relay.trimEnd('/').ifBlank { DEFAULT_RELAY }, now, untilMs)
    }
  }
}

/** What the follower sees. Kept small: one ntfy message each time. */
data class SharedPosition(
    val lat: Double,
    val lon: Double,
    /** m/s, or null. */
    val speed: Double? = null,
    /** Degrees, or null. */
    val bearing: Double? = null,
    val accuracyM: Double? = null,
    /** Epoch seconds of the fix. */
    val time: Long,
    /** Expected arrival, epoch seconds, while navigating. */
    val eta: Long? = null,
    val destination: String? = null,
    val destLat: Double? = null,
    val destLon: Double? = null,
    val remainingM: Double? = null,
    /** "driving", "arrived" or "stopped" (share ended). */
    val state: String = "driving",
    /** Name the sharer gave, shown on the page ("Joris"). */
    val name: String? = null,
) {
  fun toJson(): String =
      JSONObject().apply {
            put("v", 1)
            put("lat", round(lat, 5)); put("lon", round(lon, 5))
            speed?.let { put("spd", round(it, 1)) }
            bearing?.let { put("brg", it.toInt()) }
            accuracyM?.let { put("acc", it.toInt()) }
            put("t", time)
            eta?.let { put("eta", it) }
            destination?.let { put("dest", it) }
            if (destLat != null && destLon != null) { put("dlat", round(destLat, 5)); put("dlon", round(destLon, 5)) }
            remainingM?.let { put("rem", it.toInt()) }
            put("st", state)
            name?.let { put("name", it) }
          }
          .toString()

  companion object {
    private fun round(d: Double, places: Int): Double {
      val f = Math.pow(10.0, places.toDouble())
      return Math.round(d * f) / f
    }

    fun fromJson(s: String): SharedPosition {
      val o = JSONObject(s)
      fun optD(k: String) = if (o.has(k)) o.getDouble(k) else null
      return SharedPosition(
          lat = o.getDouble("lat"), lon = o.getDouble("lon"), speed = optD("spd"), bearing = optD("brg"),
          accuracyM = optD("acc"), time = o.getLong("t"), eta = if (o.has("eta")) o.getLong("eta") else null,
          destination = o.optString("dest").takeIf { o.has("dest") }, destLat = optD("dlat"), destLon = optD("dlon"),
          remainingM = optD("rem"), state = o.optString("st", "driving"), name = o.optString("name").takeIf { o.has("name") })
    }
  }
}

/** AES-256-GCM, 12-byte random IV in front, Base64 (standard, padded) for the relay. */
object ShareCrypto {
  private val random = SecureRandom()

  fun encrypt(key: ByteArray, plain: String): String {
    val iv = ByteArray(12).also(random::nextBytes)
    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
    val out = iv + cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
    return b64(out)
  }

  fun decrypt(key: ByteArray, message: String): String {
    val bytes = Base64.getDecoder().decode(message)
    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, bytes, 0, 12))
    return String(cipher.doFinal(bytes, 12, bytes.size - 12), Charsets.UTF_8)
  }

  // java.util.Base64 is on Android 8+ (minSdk 26) and in plain JVM tests alike.
  private fun b64(b: ByteArray): String = Base64.getEncoder().encodeToString(b)
}

/**
 * When to post the next update, so the follower sees a moving car without running into the
 * public relay's limits (ntfy.sh allows a burst, then roughly one request per few seconds per IP,
 * and limits messages per day). About every 30 s while moving, every 2 min while standing still,
 * at once when something the follower cares about changes (arrival time by 2+ min, arrived,
 * stopped), and never more than once per 10 s. After a refusal (HTTP 429) it backs off.
 */
class SharePacer(
    private val movingIntervalMs: Long = 30_000,
    private val stillIntervalMs: Long = 120_000,
    private val minIntervalMs: Long = 10_000,
) {
  private var lastSentAt = 0L
  private var last: SharedPosition? = null
  private var backoffUntil = 0L
  private var backoffMs = 0L

  fun shouldSend(p: SharedPosition, now: Long): Boolean {
    if (now < backoffUntil) return false
    val prev = last ?: return true
    val since = now - lastSentAt
    if (p.state != prev.state) return since >= 2_000 // arrived / stopped: right away
    if (since < minIntervalMs) return false
    val etaJump = p.eta != null && prev.eta != null && abs(p.eta - prev.eta) >= 120
    if (etaJump || p.destination != prev.destination) return true
    val moving = (p.speed ?: 0.0) > 1.5
    return since >= if (moving) movingIntervalMs else stillIntervalMs
  }

  fun sent(p: SharedPosition, now: Long) {
    last = p
    lastSentAt = now
    backoffMs = 0
  }

  /** The relay refused or failed: wait 30 s, then 1, 2, 4 … up to 10 min. */
  fun failed(now: Long, rateLimited: Boolean) {
    backoffMs = if (backoffMs == 0L) (if (rateLimited) 60_000 else 30_000) else minOf(backoffMs * 2, 600_000)
    backoffUntil = now + backoffMs
  }

  val backingOff: Boolean get() = backoffMs > 0

  fun reset() {
    last = null
    lastSentAt = 0
    backoffUntil = 0
    backoffMs = 0
  }
}
