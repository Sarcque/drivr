package app.drivr.places

import java.time.LocalDate
import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OpeningHoursTest {
  // 7 Dec 2026 is a Monday.
  private fun at(day: Int, h: Int, m: Int = 0, month: Int = 12, year: Int = 2026) = LocalDateTime.of(year, month, day, h, m)

  private fun oh(s: String) = OpeningHours.parse(s) ?: error("did not parse: $s")

  @Test
  fun weekdays_and_times() {
    val h = oh("Mo-Fr 08:00-18:00; Sa 09:00-17:00")
    assertEquals(true, h.isOpen(at(7, 8)))
    assertEquals(false, h.isOpen(at(7, 18)))
    assertEquals(true, h.isOpen(at(12, 16, 59)))
    assertEquals(false, h.isOpen(at(13, 12))) // Sunday
  }

  @Test
  fun status_says_when_it_closes_and_opens() {
    val h = oh("Mo-Fr 08:00-18:00; Sa 09:00-17:00")
    val open = h.status(at(7, 17, 35))
    assertEquals(true, open.open)
    assertEquals(at(7, 18), open.changesAt)
    assertEquals(25L, open.minutesUntilChange(at(7, 17, 35)))
    // Saturday evening: next opening is Monday 08:00.
    val closed = h.status(at(12, 20))
    assertEquals(false, closed.open)
    assertEquals(at(14, 8), closed.changesAt)
  }

  @Test
  fun lunch_break_and_additional_rules() {
    val h = oh("Mo,We 08:30-12:00,13:00-17:30, Sa 10:00-14:00")
    assertEquals(true, h.isOpen(at(7, 11)))
    assertEquals(false, h.isOpen(at(7, 12, 30)))
    assertEquals(true, h.isOpen(at(9, 17)))
    assertEquals(false, h.isOpen(at(8, 11))) // Tuesday
    assertEquals(true, h.isOpen(at(12, 13)))
    assertEquals(at(7, 13), h.status(at(7, 12, 30)).changesAt)
  }

  @Test
  fun past_midnight() {
    val h = oh("Fr-Sa 18:00-02:00")
    assertEquals(true, h.isOpen(at(11, 23)))
    assertEquals(true, h.isOpen(at(12, 1, 30))) // Friday's night, on Saturday
    assertEquals(true, h.isOpen(at(13, 1, 30))) // Saturday's night, on Sunday
    assertEquals(false, h.isOpen(at(14, 1, 30))) // Sunday night: closed
    assertEquals(at(12, 2), h.status(at(12, 1)).changesAt)
  }

  @Test
  fun around_the_clock() {
    assertTrue(oh("24/7").alwaysOpen)
    assertTrue(oh("Mo-Su 00:00-24:00").alwaysOpen)
    assertEquals(true, oh("Mo-Su 00:00-24:00").isOpen(at(13, 3)))
    // Open every day round the clock but closed Sunday: a closing time is still found.
    val h = oh("Mo-Sa 00:00-24:00")
    assertEquals(at(13, 0), h.status(at(12, 22)).changesAt)
  }

  @Test
  fun public_holidays() {
    val nl = { d: LocalDate -> Holidays.isHoliday("NL", d) }
    val h = oh("Mo-Sa 08:00-20:00; Su 12:00-18:00; PH off")
    // Christmas 2026 (Friday) and Boxing Day (Saturday) are closed.
    assertEquals(false, h.isOpen(at(25, 10), nl))
    assertEquals(false, h.isOpen(at(26, 10), nl))
    assertEquals(true, h.isOpen(at(24, 10), nl))
    // Sunday the 27th is no holiday: opens at noon.
    assertEquals(at(27, 12), h.status(at(25, 10), nl).changesAt)

    val sundays = oh("Mo-Fr 09:00-17:00; Su,PH 10:00-14:00")
    assertEquals(true, sundays.isOpen(at(25, 11), nl))
    assertEquals(false, sundays.isOpen(at(25, 15), nl))
  }

  @Test
  fun easter_and_holiday_tables() {
    assertEquals(LocalDate.of(2026, 4, 5), Holidays.easter(2026))
    assertEquals(LocalDate.of(2027, 3, 28), Holidays.easter(2027))
    assertEquals(LocalDate.of(2024, 3, 31), Holidays.easter(2024))
    assertTrue(Holidays.isHoliday("NL", LocalDate.of(2026, 4, 27))) // King's Day, Monday
    assertTrue(Holidays.isHoliday("NL", LocalDate.of(2025, 4, 26))) // 27th was a Sunday
    assertTrue(Holidays.isHoliday("NL", LocalDate.of(2026, 5, 14))) // Ascension
    assertTrue(Holidays.isHoliday("DE", LocalDate.of(2026, 10, 3)))
    assertTrue(Holidays.isHoliday("BE", LocalDate.of(2026, 7, 21)))
    assertFalse(Holidays.isHoliday("NL", LocalDate.of(2026, 7, 21)))
  }

  @Test
  fun off_and_months() {
    val h = oh("Mo-Fr 09:00-17:00; Dec 24 09:00-14:00; Dec 25-26 off")
    assertEquals(true, h.isOpen(at(24, 13)))
    assertEquals(false, h.isOpen(at(24, 15)))
    assertEquals(false, h.isOpen(at(25, 10)))
    val season = oh("Apr-Oct Mo-Su 10:00-18:00; Nov-Mar Sa,Su 11:00-16:00")
    assertEquals(false, season.isOpen(at(7, 12))) // Monday in December
    assertEquals(true, season.isOpen(at(12, 12)))
    assertEquals(true, season.isOpen(LocalDateTime.of(2026, 6, 1, 17, 0)))
  }

  @Test
  fun unknown_comments_and_open_end() {
    assertNull(oh("Mo-Fr 08:00-17:00 unknown").isOpen(at(7, 10)))
    assertEquals(true, oh("Mo-Fr 08:00-17:00 \"call ahead\"").isOpen(at(7, 10)))
    assertEquals(true, oh("Fr 18:00+").isOpen(at(11, 23)))
    assertEquals(true, oh("Mo-Fr 08:00-18:00 || \"by appointment\"").isOpen(at(7, 9)))
    assertEquals(true, oh("Mo-Fr: 08:00-18:00").isOpen(at(7, 9)))
  }

  @Test
  fun unsupported_syntax_returns_null() {
    assertNull(OpeningHours.parse("Mo-Fr sunrise-sunset"))
    assertNull(OpeningHours.parse("SH off"))
    assertNull(OpeningHours.parse("Su[1] 10:00-12:00"))
    assertNull(OpeningHours.parse("week 1-53/2 Fr 09:00-12:00"))
    assertNull(OpeningHours.parse(""))
    assertNotNull(OpeningHours.parse("Mo-Sa 07:00-22:00; Su 09:00-21:00"))
  }

  @Test
  fun country_guess() {
    assertEquals("NL", Holidays.countryOf(emptyMap(), 52.15, 5.38)) // Amersfoort
    assertEquals("NL", Holidays.countryOf(emptyMap(), 50.85, 5.69)) // Maastricht
    assertEquals("BE", Holidays.countryOf(emptyMap(), 51.22, 4.40)) // Antwerp
    assertEquals("BE", Holidays.countryOf(emptyMap(), 50.85, 4.35)) // Brussels
    assertEquals("DE", Holidays.countryOf(emptyMap(), 51.23, 6.78)) // Düsseldorf
    assertEquals("DE", Holidays.countryOf(emptyMap(), 50.78, 6.08)) // Aachen
    assertEquals("FR", Holidays.countryOf(mapOf("addr:country" to "fr"), 52.0, 5.0))
  }
}
