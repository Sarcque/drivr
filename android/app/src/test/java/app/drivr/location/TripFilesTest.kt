package app.drivr.location

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Every trip keeps its own file: names never collide, old ones go only past the limit. */
class TripFilesTest {
  private val dir: File = Files.createTempDirectory("trips").toFile()

  private fun trip(name: String, body: String = """{"k":"start","t":1,"wall":1}""") =
      File(dir, "$name.jsonl").apply { writeText(body + "\n") }

  @Test
  fun two_trips_in_the_same_second_get_two_files() {
    val wall = 1_764_946_323_000L
    val a = TripFiles.newFile(dir, wall).apply { writeText("a") }
    val b = TripFiles.newFile(dir, wall).apply { writeText("b") }
    val c = TripFiles.newFile(dir, wall)
    assertNotEquals(a, b)
    assertNotEquals(b, c)
    assertEquals("a", a.readText())
    assertEquals(listOf(b, a), TripFiles.files(dir))
  }

  @Test
  fun newest_first_and_only_the_last_n_kept() {
    for (d in 1..9) trip("2026-12-0${d}_10-00-00")
    TripFiles.prune(dir, keep = 5, maxBytes = Long.MAX_VALUE)
    assertEquals((9 downTo 5).map { "2026-12-0${it}_10-00-00.jsonl" }, TripFiles.files(dir).map { it.name })
  }

  @Test
  fun the_trip_being_recorded_is_never_pruned_and_size_limit_keeps_the_newest() {
    val old = trip("2026-12-01_10-00-00", "x".repeat(600))
    val mid = trip("2026-12-02_10-00-00", "x".repeat(600))
    val now = trip("2026-12-03_10-00-00", "x".repeat(600))
    TripFiles.prune(dir, keep = 30, maxBytes = 1000, except = now)
    assertTrue(now.exists())
    assertFalse(mid.exists())
    assertFalse(old.exists())
  }

  @Test
  fun reads_start_end_and_destination() {
    val f =
        trip(
            "2026-12-05_15-12-03",
            """{"k":"start","t":10,"wall":1000,"to":"Baarn"}
{"k":"raw","t":11,"lat":52.1,"lon":5.2}
{"k":"end","t":20,"wall":61000}""")
    val t = TripFiles.read(f)
    assertEquals(1000L, t.startMs)
    assertEquals(61000L, t.endMs)
    assertEquals("Baarn", t.destination)
    assertEquals(60_000L, t.durationMs)
  }

  @Test
  fun a_trip_cut_off_mid_line_still_lists() {
    val f = trip("2026-12-05_15-12-03", """{"k":"start","t":10,"wall":1000}
{"k":"raw","t":11,"lat":52.""")
    val t = TripFiles.read(f)
    assertNull(t.endMs)
    assertNull(t.destination)
    assertEquals(1, TripFiles.list(dir).size)
  }
}
