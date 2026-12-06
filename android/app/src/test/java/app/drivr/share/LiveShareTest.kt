package app.drivr.share

import java.security.SecureRandom
import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveShareTest {
  private val pos = SharedPosition(
      lat = 52.15123456, lon = 5.38765432, speed = 27.5, bearing = 81.0, accuracyM = 6.0, time = 1_800_000_000,
      eta = 1_800_000_900, destination = "Amersfoort", destLat = 52.153, destLon = 5.374, remainingM = 9400.0, name = "Joris")

  @Test
  fun encrypts_and_decrypts() {
    val s = ShareSession.start()
    val msg = ShareCrypto.encrypt(s.key, pos.toJson())
    assertFalse("no plain text on the relay", msg.contains("Amersfoort"))
    val back = SharedPosition.fromJson(ShareCrypto.decrypt(s.key, msg))
    assertEquals(52.15123, back.lat, 1e-9) // rounded to ~1 m
    assertEquals("Amersfoort", back.destination)
    assertEquals(1_800_000_900L, back.eta)
    assertEquals("Joris", back.name)
    // A fresh IV each time: the same position never gives the same message.
    assertNotEquals(msg, ShareCrypto.encrypt(s.key, pos.toJson()))
  }

  @Test(expected = javax.crypto.AEADBadTagException::class)
  fun wrong_key_fails() {
    val msg = ShareCrypto.encrypt(ShareSession.start().key, pos.toJson())
    ShareCrypto.decrypt(ShareSession.start().key, msg)
  }

  /** The page decrypts with Web Crypto: 12-byte IV, then ciphertext with the 16-byte tag at the end. */
  @Test
  fun message_layout_matches_the_web_page() {
    val key = ByteArray(32) { it.toByte() }
    val msg = ShareCrypto.encrypt(key, "{}")
    val bytes = Base64.getDecoder().decode(msg)
    assertEquals(12 + 2 + 16, bytes.size)
  }

  @Test
  fun link_keeps_key_in_fragment() {
    val s = ShareSession.start(random = SecureRandom())
    val link = s.link(ShareSession.DEFAULT_VIEWER)
    assertTrue(link.startsWith("https://sarcque.github.io/drivr/live/#t=drivr-"))
    val fragment = link.substringAfter('#')
    val k = fragment.split('&').first { it.startsWith("k=") }.removePrefix("k=")
    assertTrue(Base64.getUrlDecoder().decode(k).contentEquals(s.key))
    assertFalse("default relay not repeated", link.contains("&r="))
    assertTrue(ShareSession.start("https://ntfy.example.org/").link("https://x/live").endsWith("&r=https%3A%2F%2Fntfy.example.org"))
    assertNotEquals(ShareSession.start().topic, ShareSession.start().topic)
  }

  @Test
  fun pacer_spaces_updates() {
    val p = SharePacer()
    var t = 0L
    assertTrue(p.shouldSend(pos, t)); p.sent(pos, t)
    t += 15_000
    assertFalse("moving: every 30 s", p.shouldSend(pos, t))
    t += 16_000
    assertTrue(p.shouldSend(pos, t)); p.sent(pos, t)
    // Arrival time jumps by 3 min: send soon (after the 10 s floor).
    val later = pos.copy(eta = pos.eta!! + 180)
    assertFalse(p.shouldSend(later, t + 5_000))
    assertTrue(p.shouldSend(later, t + 11_000)); p.sent(later, t + 11_000)
    t += 11_000
    // Standing still: every 2 min.
    val still = later.copy(speed = 0.0)
    assertFalse(p.shouldSend(still, t + 60_000))
    assertTrue(p.shouldSend(still, t + 121_000))
    // Arrived: right away.
    assertTrue(p.shouldSend(still.copy(state = "arrived"), t + 3_000))
  }

  @Test
  fun pacer_backs_off_after_refusal() {
    val p = SharePacer()
    p.failed(0, rateLimited = true)
    assertFalse(p.shouldSend(pos, 59_000))
    assertTrue(p.shouldSend(pos, 61_000))
    p.failed(61_000, rateLimited = true)
    assertFalse(p.shouldSend(pos, 61_000 + 119_000))
    assertTrue(p.shouldSend(pos, 61_000 + 121_000))
  }

  /** 2 hours of motorway driving stays well inside a public relay's daily limits. */
  @Test
  fun two_hour_drive_message_count() {
    val p = SharePacer()
    var sent = 0
    var t = 0L
    while (t < 2 * 3600_000L) {
      val q = pos.copy(time = t / 1000)
      if (p.shouldSend(q, t)) { p.sent(q, t); sent++ }
      t += 1000
    }
    assertEquals(240, sent)
  }
}
