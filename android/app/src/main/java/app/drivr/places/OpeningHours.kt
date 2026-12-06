package app.drivr.places

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.Month
import java.time.temporal.ChronoUnit

/**
 * "Open now", "closes in 25 min" and "still open when you get there", from the OSM
 * `opening_hours` tag alone: parsed and evaluated on the phone, no service asked.
 *
 * Covers the syntax that the vast majority of shops, fuel stations and restaurants in OSM use:
 * - `24/7`, plain time spans (`08:00-18:00`, several with commas, past midnight `22:00-02:00`,
 *   `24:00` as end), weekday lists and ranges (`Mo-Fr`, `Sa,Su`, `Fr-Mo`);
 * - `PH` (public holidays, see [Holidays]), `PH off`, `Su,PH 10:00-16:00`;
 * - months and dates (`Jan-Mar`, `Dec 24`, `Dec 24-26`, `Nov-Feb Mo-Fr 09:00-17:00`);
 * - `off` / `closed`, `unknown`, comments in quotes, `;` rules that override earlier ones for
 *   the days they cover, `,` additional rules that add to them, and `||` fallbacks (ignored).
 * Anything else (sunrise/sunset, week numbers, school holidays, `Su[1]`, years) makes [parse]
 * return null, so the app shows the raw tag instead of guessing.
 */
class OpeningHours private constructor(
    private val rules: List<Rule>,
    /** "24/7". */
    val alwaysOpen: Boolean,
) {
  /** Open, closed or unknown at [t] (local time at the place). */
  fun isOpen(t: LocalDateTime, holidays: (LocalDate) -> Boolean = { false }): Boolean? {
    if (alwaysOpen) return true
    val m = t.toLocalDate().toEpochDay() * DAY + t.hour * 60 + t.minute
    val spans = timeline(t.toLocalDate().minusDays(1), t.toLocalDate().plusDays(1), holidays)
    val span = spans.firstOrNull { m >= it.from && m < it.to } ?: return false
    return if (span.unknown) null else true
  }

  /**
   * Where things stand at [now]: open or not, and when that changes (looked for up to a week
   * ahead), so the UI can say "closes 18:00" or "opens tomorrow 08:00".
   */
  fun status(now: LocalDateTime, holidays: (LocalDate) -> Boolean = { false }): OpenStatus {
    if (alwaysOpen) return OpenStatus(open = true, alwaysOpen = true)
    val day = now.toLocalDate()
    val m = day.toEpochDay() * DAY + now.hour * 60 + now.minute
    val spans = timeline(day.minusDays(1), day.plusDays(8), holidays)
    val current = spans.firstOrNull { m >= it.from && m < it.to }
    if (current != null) {
      if (current.unknown) return OpenStatus(open = null)
      val closes = current.to.takeIf { it < (day.plusDays(8).toEpochDay()) * DAY }
      return OpenStatus(open = true, changesAt = closes?.let(::toDateTime))
    }
    val next = spans.firstOrNull { it.from > m && !it.unknown }
    return OpenStatus(open = false, changesAt = next?.let { toDateTime(it.from) })
  }

  // ---- Evaluation -------------------------------------------------------------------------------

  private data class Span(val from: Long, val to: Long, val unknown: Boolean = false)

  /** Open spans (absolute minutes), merged and sorted, for the days [first]..[last]. */
  private fun timeline(first: LocalDate, last: LocalDate, holidays: (LocalDate) -> Boolean): List<Span> {
    val out = mutableListOf<Span>()
    var d = first
    while (!d.isAfter(last)) {
      val base = d.toEpochDay() * DAY
      for (s in daySpans(d, holidays)) out += Span(base + s.from, base + s.to, s.unknown)
      d = d.plusDays(1)
    }
    out.sortBy { it.from }
    val merged = mutableListOf<Span>()
    for (s in out) {
      val last = merged.lastOrNull()
      if (last != null && s.from <= last.to && s.unknown == last.unknown) {
        merged[merged.size - 1] = last.copy(to = maxOf(last.to, s.to))
      } else merged += s
    }
    return merged
  }

  /** The spans that start on [date] (minutes from that midnight; may run past 24:00). */
  private fun daySpans(date: LocalDate, holidays: (LocalDate) -> Boolean): List<Span> {
    val isPh = holidays(date)
    var spans = listOf<Span>()
    // Normal rules replace what earlier rules said about a day: by default only once per rule
    // block, so "Mo-Fr 08:00-12:00,13:00-17:00" keeps both spans.
    for (rule in rules) {
      if (!rule.matches(date, isPh)) continue
      val own =
          when (rule.state) {
            State.OFF -> emptyList()
            State.UNKNOWN -> rule.times.ifEmpty { listOf(0 to DAY_MIN) }.map { Span(it.first.toLong(), it.second.toLong(), unknown = true) }
            State.OPEN -> rule.times.ifEmpty { listOf(0 to DAY_MIN) }.map { Span(it.first.toLong(), it.second.toLong()) }
          }
      spans =
          if (!rule.additional) own
          else if (rule.state == State.OFF) {
            if (rule.times.isEmpty()) emptyList() else subtract(spans, rule.times)
          } else spans + own
    }
    return spans
  }

  private fun subtract(spans: List<Span>, cut: List<Pair<Int, Int>>): List<Span> =
      cut.fold(spans) { acc, (a, b) ->
        acc.flatMap { s ->
          if (b <= s.from || a >= s.to) listOf(s)
          else listOfNotNull(
              s.copy(to = a.toLong()).takeIf { a > s.from },
              s.copy(from = b.toLong()).takeIf { b < s.to })
        }
      }

  private fun toDateTime(abs: Long): LocalDateTime =
      LocalDate.ofEpochDay(Math.floorDiv(abs, DAY)).atStartOfDay().plusMinutes(Math.floorMod(abs, DAY))

  // ---- Model ------------------------------------------------------------------------------------

  private enum class State { OPEN, OFF, UNKNOWN }

  /** A month and day, or a whole month (day = 0). */
  private data class MonthDay(val month: Int, val day: Int)

  private class Rule(
      val months: List<Pair<MonthDay, MonthDay>>,
      /** 1 = Monday … 7 = Sunday; empty with [ph] false = every day. */
      val weekdays: Set<Int>,
      val ph: Boolean,
      val times: List<Pair<Int, Int>>,
      val state: State,
      val additional: Boolean,
  ) {
    fun matches(date: LocalDate, isPh: Boolean): Boolean {
      if (months.isNotEmpty() && months.none { inRange(date, it.first, it.second) }) return false
      if (weekdays.isEmpty() && !ph) return true
      return (ph && isPh) || date.dayOfWeek.value in weekdays
    }

    private fun inRange(date: LocalDate, a: MonthDay, b: MonthDay): Boolean {
      val x = date.monthValue * 100 + date.dayOfMonth
      val from = a.month * 100 + (if (a.day == 0) 1 else a.day)
      val to = b.month * 100 + (if (b.day == 0) 31 else b.day)
      return if (from <= to) x in from..to else x >= from || x <= to
    }
  }

  companion object {
    private const val DAY = 24 * 60L
    private const val DAY_MIN = 24 * 60

    private val WEEKDAYS = listOf("Mo", "Tu", "We", "Th", "Fr", "Sa", "Su")
    private val MONTHS = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")

    /** The parsed tag, or null when it uses syntax this parser doesn't evaluate. */
    fun parse(raw: String?): OpeningHours? {
      val text = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
      if (text == "24/7") return OpeningHours(emptyList(), alwaysOpen = true)
      return runCatching {
            // Fallback rules ("||") only apply when nothing else matched: rare, and mostly
            // comments like "by appointment". Drop them.
            val main = text.split("||").first()
            val rules = mutableListOf<Rule>()
            for (part in main.split(';').map { it.trim() }.filter { it.isNotEmpty() }) {
              splitAdditional(part).forEachIndexed { i, p -> rules += parseRule(p, additional = i > 0) }
            }
            if (rules.isEmpty()) null
            else {
              val all = rules.singleOrNull()
              if (all != null && (all.weekdays.isEmpty() || all.weekdays.size == 7) && !all.ph && all.months.isEmpty() &&
                  all.state == State.OPEN && all.times == listOf(0 to DAY_MIN)) OpeningHours(emptyList(), alwaysOpen = true)
              else OpeningHours(rules, alwaysOpen = false)
            }
          }
          .getOrNull()
    }

    /**
     * "Mo-Fr 08:00-18:00, Sa 09:00-12:00" → two rules; "Mo,We 08:00-12:00,13:00-17:00" → one.
     * A comma starts a new rule only when a weekday, PH or month follows a time.
     */
    private fun splitAdditional(rule: String): List<String> {
      val out = mutableListOf<String>()
      val re = Regex(""",\s*(?=(Mo|Tu|We|Th|Fr|Sa|Su|PH|Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Oct|Nov|Dec)\b)""")
      var start = 0
      for (m in re.findAll(rule)) {
        val before = rule.substring(start, m.range.first).trim()
        // Only after a time or a state word; "Sa,Su" stays together.
        if (Regex("""(\d\d:\d\d|off|closed|open|unknown|"[^"]*")\s*$""").containsMatchIn(before)) {
          out += before
          start = m.range.last + 1
        }
      }
      out += rule.substring(start).trim()
      return out.filter { it.isNotEmpty() }
    }

    private fun parseRule(text: String, additional: Boolean): Rule {
      var s = text.replace(Regex(""""[^"]*""""), " ").trim() // comments
      var state = State.OPEN
      Regex("""\b(off|closed|open|unknown)\s*$""").find(s)?.let { m ->
        state = when (m.groupValues[1]) { "off", "closed" -> State.OFF; "unknown" -> State.UNKNOWN; else -> State.OPEN }
        s = s.substring(0, m.range.first).trim()
      }
      if (s.endsWith(":")) s = s.dropLast(1).trim() // "Mo-Fr: 08:00-18:00" (common slip)

      // Times: everything from the first hh:mm on.
      val firstTime = Regex("""\d{1,2}:\d\d""").find(s)
      val selectorText = (if (firstTime != null) s.substring(0, firstTime.range.first) else s).trim().trimEnd(':').trim()
      val times = if (firstTime != null) parseTimes(s.substring(firstTime.range.first)) else emptyList()

      val months = mutableListOf<Pair<MonthDay, MonthDay>>()
      val weekdays = mutableSetOf<Int>()
      var ph = false
      // Month selectors first ("Dec 24-26", "Jan-Mar", "Dec 24,Dec 31"), then weekdays.
      var rest = selectorText
      val monthRe = Regex("""(Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Oct|Nov|Dec)(?:\s+(\d{1,2}))?(?:\s*-\s*(?:(Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Oct|Nov|Dec)\s*)?(\d{1,2})?)?""")
      while (true) {
        val m = monthRe.find(rest) ?: break
        val m1 = MONTHS.indexOf(m.groupValues[1]) + 1
        val d1 = m.groupValues[2].toIntOrNull() ?: 0
        val m2 = m.groupValues[3].takeIf { it.isNotEmpty() }?.let { MONTHS.indexOf(it) + 1 }
        val d2 = m.groupValues[4].toIntOrNull()
        val hasDash = m.value.contains('-')
        val from = MonthDay(m1, d1)
        val to =
            when {
              !hasDash -> MonthDay(m1, d1)
              m2 != null -> MonthDay(m2, d2 ?: 0)
              d2 != null -> MonthDay(m1, d2)
              else -> error("bad month range")
            }
        months += from to to
        rest = rest.removeRange(m.range).trim().trimStart(',').trim()
      }
      if (rest.isNotEmpty()) {
        for (tok in rest.split(',').map { it.trim() }.filter { it.isNotEmpty() }) {
          when {
            tok == "PH" -> ph = true
            Regex("""^(Mo|Tu|We|Th|Fr|Sa|Su)$""").matches(tok) -> weekdays += WEEKDAYS.indexOf(tok) + 1
            Regex("""^(Mo|Tu|We|Th|Fr|Sa|Su)\s*-\s*(Mo|Tu|We|Th|Fr|Sa|Su)$""").matches(tok) -> {
              val (a, b) = tok.split('-').map { WEEKDAYS.indexOf(it.trim()) + 1 }
              var d = a
              while (true) {
                weekdays += d
                if (d == b) break
                d = d % 7 + 1
              }
            }
            else -> error("unsupported selector: $tok") // SH, week numbers, Su[1], years …
          }
        }
      }
      return Rule(months, weekdays, ph, times, state, additional)
    }

    private fun parseTimes(text: String): List<Pair<Int, Int>> =
        text.split(',').map { it.trim() }.filter { it.isNotEmpty() }.map { span ->
          val open = span.endsWith("+")
          val parts = span.trimEnd('+').split('-').map { it.trim() }
          val a = minutes(parts[0])
          val b =
              when {
                parts.size >= 2 -> minutes(parts[1])
                open -> DAY_MIN // "18:00+": open end; count it as open until midnight
                else -> error("time without end: $span")
              }
          a to (if (b <= a) b + DAY_MIN else b) // past midnight
        }

    private fun minutes(hhmm: String): Int {
      val m = Regex("""^(\d{1,2}):(\d\d)$""").find(hhmm) ?: error("bad time: $hhmm")
      val h = m.groupValues[1].toInt()
      val min = m.groupValues[2].toInt()
      require(h in 0..48 && min in 0..59)
      return h * 60 + min
    }
  }
}

/** Open or not, and when that changes. [open] null = the tag says "unknown". */
data class OpenStatus(val open: Boolean?, val changesAt: LocalDateTime? = null, val alwaysOpen: Boolean = false) {
  fun minutesUntilChange(now: LocalDateTime): Long? = changesAt?.let { ChronoUnit.MINUTES.between(now, it) }
}

/**
 * National public holidays (`PH` in opening_hours) for the countries Drivr is used in. Regional
 * holidays (German states, Spanish regions) are not included.
 */
object Holidays {
  fun isHoliday(country: String?, date: LocalDate): Boolean = date in forYear(country ?: return false, date.year)

  private val cache = java.util.concurrent.ConcurrentHashMap<String, Set<LocalDate>>()

  fun forYear(country: String, year: Int): Set<LocalDate> =
      cache.getOrPut("$country$year") {
        val e = easter(year)
        fun d(m: Month, day: Int) = LocalDate.of(year, m, day)
        when (country.uppercase()) {
          "NL" -> setOf(
              d(Month.JANUARY, 1), e, e.plusDays(1),
              // King's Day moves to the 26th when the 27th is a Sunday.
              d(Month.APRIL, 27).let { if (it.dayOfWeek == DayOfWeek.SUNDAY) it.minusDays(1) else it },
              d(Month.MAY, 5), e.plusDays(39), e.plusDays(49), e.plusDays(50),
              d(Month.DECEMBER, 25), d(Month.DECEMBER, 26))
          "BE" -> setOf(
              d(Month.JANUARY, 1), e, e.plusDays(1), d(Month.MAY, 1), e.plusDays(39), e.plusDays(49), e.plusDays(50),
              d(Month.JULY, 21), d(Month.AUGUST, 15), d(Month.NOVEMBER, 1), d(Month.NOVEMBER, 11), d(Month.DECEMBER, 25))
          "DE" -> setOf(
              d(Month.JANUARY, 1), e.minusDays(2), e, e.plusDays(1), d(Month.MAY, 1), e.plusDays(39), e.plusDays(49),
              e.plusDays(50), d(Month.OCTOBER, 3), d(Month.DECEMBER, 25), d(Month.DECEMBER, 26))
          "FR" -> setOf(
              d(Month.JANUARY, 1), e.plusDays(1), d(Month.MAY, 1), d(Month.MAY, 8), e.plusDays(39), e.plusDays(50),
              d(Month.JULY, 14), d(Month.AUGUST, 15), d(Month.NOVEMBER, 1), d(Month.NOVEMBER, 11), d(Month.DECEMBER, 25))
          "ES" -> setOf(
              d(Month.JANUARY, 1), d(Month.JANUARY, 6), e.minusDays(2), d(Month.MAY, 1), d(Month.AUGUST, 15),
              d(Month.OCTOBER, 12), d(Month.NOVEMBER, 1), d(Month.DECEMBER, 6), d(Month.DECEMBER, 8), d(Month.DECEMBER, 25))
          "LU" -> setOf(
              d(Month.JANUARY, 1), e.plusDays(1), d(Month.MAY, 1), d(Month.MAY, 9), e.plusDays(39), e.plusDays(50),
              d(Month.JUNE, 23), d(Month.AUGUST, 15), d(Month.NOVEMBER, 1), d(Month.DECEMBER, 25), d(Month.DECEMBER, 26))
          else -> emptySet()
        }
      }

  /** Easter Sunday (Gregorian, anonymous algorithm). */
  fun easter(year: Int): LocalDate {
    val a = year % 19
    val b = year / 100
    val c = year % 100
    val d = b / 4
    val e = b % 4
    val f = (b + 8) / 25
    val g = (b - f + 1) / 3
    val h = (19 * a + b - d - g + 15) % 30
    val i = c / 4
    val k = c % 4
    val l = (32 + 2 * e + 2 * i - h - k) % 7
    val m = (a + 11 * h + 22 * l) / 451
    val month = (h + l - 7 * m + 114) / 31
    val day = (h + l - 7 * m + 114) % 31 + 1
    return LocalDate.of(year, month, day)
  }

  /**
   * The country a place is in: its `addr:country` tag, else a rough guess from the position
   * (good enough for holidays in the Benelux and neighbours; borders are approximate).
   */
  fun countryOf(tags: Map<String, String>, lat: Double, lon: Double): String? {
    tags["addr:country"]?.takeIf { it.length == 2 }?.let { return it.uppercase() }
    return when {
      lat in 50.75..53.7 && lon in 3.35..7.25 && !(lat < 51.37 && lon < 5.0 && lat < 51.3 + (lon - 3.35) * 0.04) &&
          !(lat < 51.2 && lon in 5.0..5.65) -> if ((lat < 51.85 && lon > 6.2) || (lat < 52.45 && lon > 6.95) || lon > 7.1 || (lat < 50.8 && lon > 6.0)) "DE" else "NL"
      lat in 49.45..51.55 && lon in 2.5..6.45 -> if (lat < 50.2 && lon > 5.7) "LU" else "BE"
      lat in 47.2..55.1 && lon in 5.8..15.1 -> "DE"
      lat in 42.3..51.1 && lon in -5.2..8.3 -> "FR"
      lat in 36.0..43.8 && lon in -9.4..3.4 -> "ES"
      else -> null
    }
  }
}
