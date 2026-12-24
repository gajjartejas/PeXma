package com.gajjartejas.expenses.core.time

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters
import java.util.Locale

fun interface Clock {
    fun now(): Instant

    companion object {
        val System = Clock { Instant.now() }
    }
}

/** Storage formats: instants as fixed-width UTC strings (they sort as text), dates as YYYY-MM-DD. */
object Iso {
    private val instantFormat = DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC)

    fun instant(value: Instant): String = instantFormat.format(value)
    fun parseInstant(value: String): Instant = Instant.parse(value)
    fun date(value: LocalDate): String = value.toString()
    fun parseDate(value: String): LocalDate = LocalDate.parse(value.take(10))
}

/** An inclusive From–To range of calendar days in a reporting time zone. */
data class DateRange(val from: LocalDate, val to: LocalDate) {
    init {
        require(!from.isAfter(to)) { "From must be on or before To" }
    }

    val days: Long get() = java.time.temporal.ChronoUnit.DAYS.between(from, to) + 1

    /** Local midnight at the start of From. */
    fun startInstant(zone: ZoneId): Instant = from.atStartOfDay(zone).toInstant()

    /** Start of the day after To (exclusive bound). */
    fun endExclusiveInstant(zone: ZoneId): Instant = to.plusDays(1).atStartOfDay(zone).toInstant()

    fun startIso(zone: ZoneId) = Iso.instant(startInstant(zone))
    fun endExclusiveIso(zone: ZoneId) = Iso.instant(endExclusiveInstant(zone))

    fun contains(instant: Instant, zone: ZoneId): Boolean =
        !instant.isBefore(startInstant(zone)) && instant.isBefore(endExclusiveInstant(zone))

    fun contains(date: LocalDate): Boolean = !date.isBefore(from) && !date.isAfter(to)

    fun isWholeMonth(): Boolean = from.dayOfMonth == 1 && to == from.with(TemporalAdjusters.lastDayOfMonth())

    companion object {
        fun monthOf(date: LocalDate) = DateRange(date.withDayOfMonth(1), date.with(TemporalAdjusters.lastDayOfMonth()))

        fun validated(from: LocalDate?, to: LocalDate?): Result<DateRange> = when {
            from == null || to == null -> Result.failure(IllegalArgumentException("Choose both dates"))
            from.isAfter(to) -> Result.failure(IllegalArgumentException("From must be on or before To"))
            else -> Result.success(DateRange(from, to))
        }
    }
}

object LedgerDates {
    private val day = DateTimeFormatter.ofPattern("dd MMM yyyy", Locale.ENGLISH)
    private val dayShort = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH)
    private val dayWithWeekday = DateTimeFormatter.ofPattern("EEE, d MMM yyyy", Locale.ENGLISH)
    private val month = DateTimeFormatter.ofPattern("MMMM yyyy", Locale.ENGLISH)
    private val monthShort = DateTimeFormatter.ofPattern("MMM yyyy", Locale.ENGLISH)
    private val time = DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH)

    fun day(date: LocalDate): String = day.format(date)
    fun dayShort(date: LocalDate): String = dayShort.format(date)
    fun dayWithWeekday(date: LocalDate): String = dayWithWeekday.format(date)
    fun month(date: LocalDate): String = month.format(date)
    fun monthShort(date: LocalDate): String = monthShort.format(date)
    fun time(instant: Instant, zone: ZoneId): String = time.format(instant.atZone(zone))
    fun dateTime(instant: Instant, zone: ZoneId): String = "${day(instant.atZone(zone).toLocalDate())}, ${time(instant, zone)}"

    fun localDate(instant: Instant, zone: ZoneId): LocalDate = instant.atZone(zone).toLocalDate()

    /** Describes a range compactly: “October 2026”, “22 Oct 2026”, or “01 Oct 2026 – 15 Oct 2026”. */
    fun range(range: DateRange): String = when {
        range.isWholeMonth() -> month(range.from)
        range.from == range.to -> day(range.from)
        else -> "${day(range.from)} – ${day(range.to)}"
    }

    /**
     * The instant to record for an event the user dated [date]: now when it is today, otherwise noon local time.
     * Noon keeps the event on the chosen day in the reporting zone.
     */
    fun instantFor(date: LocalDate, zone: ZoneId, now: Instant): Instant {
        val today = now.atZone(zone).toLocalDate()
        return if (date == today) now else date.atTime(LocalTime.NOON).atZone(zone).toInstant()
    }

    /** Monday-based weeks that intersect [range], each clipped to the range. */
    fun weeks(range: DateRange): List<DateRange> {
        val result = mutableListOf<DateRange>()
        var start = range.from
        while (!start.isAfter(range.to)) {
            val weekEnd = start.with(TemporalAdjusters.nextOrSame(DayOfWeek.SUNDAY))
            val end = if (weekEnd.isAfter(range.to)) range.to else weekEnd
            result += DateRange(start, end)
            start = end.plusDays(1)
        }
        return result
    }
}
