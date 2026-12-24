package com.example.expenses.feature.insights

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.example.expenses.core.model.ExpenseFrequency
import com.example.expenses.core.model.RecurringExpense
import com.example.expenses.core.model.RecurringExpenseStatus
import com.example.expenses.core.money.Currencies
import com.example.expenses.core.money.MoneyFormatter
import com.example.expenses.core.time.DateRange
import com.example.expenses.core.ui.components.AmountTone
import com.example.expenses.core.ui.components.LedgerRow
import com.example.expenses.core.ui.components.Option
import com.example.expenses.core.ui.theme.LedgerTheme
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** One bar of a signed chart: a value in minor units with its text label. */
data class ChartBar(val label: String, val value: Long, val valueText: String, val note: String? = null)

/**
 * A vertical bar chart drawn on a Canvas. Bars rise above a zero baseline for spending and fall below it for net
 * credits, so a period where cashback exceeds purchases still reads correctly. Each bar has a value label above the
 * plot and a period label below it. Screen readers get [description] instead of the individual pieces.
 */
@Composable
fun SignedBarChart(
    bars: List<ChartBar>,
    description: String,
    modifier: Modifier = Modifier,
    plotHeight: Dp = 150.dp,
    minSlot: Dp = 60.dp,
) {
    if (bars.isEmpty()) return
    val positive = MaterialTheme.colorScheme.primary
    val negative = LedgerTheme.colors.credit
    val axis = MaterialTheme.colorScheme.outline
    BoxWithConstraints(modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = description }) {
        val slot = maxOf(maxWidth / bars.size, minSlot)
        val totalWidth = slot * bars.size
        val scrollModifier = if (totalWidth > maxWidth + 0.5.dp) Modifier.horizontalScroll(rememberScrollState()) else Modifier
        Column(scrollModifier.width(totalWidth.coerceAtLeast(maxWidth))) {
            Row(Modifier.width(totalWidth)) {
                bars.forEach { bar ->
                    Text(
                        bar.valueText,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (bar.value < 0) negative else MaterialTheme.colorScheme.onSurface,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.width(slot).padding(horizontal = 2.dp),
                    )
                }
            }
            Canvas(Modifier.width(totalWidth).height(plotHeight).padding(vertical = 6.dp)) {
                val maxPos = bars.maxOf { max(it.value, 0L) }.toFloat()
                val maxNeg = bars.maxOf { max(-it.value, 0L) }.toFloat()
                val span = maxPos + maxNeg
                val usable = size.height
                val baseline = if (span == 0f) usable else usable * (maxPos / span)
                val slotW = size.width / bars.size
                val barW = min(slotW * 0.56f, 40.dp.toPx())
                val radius = CornerRadius(4.dp.toPx())
                val rtl = layoutDirection == LayoutDirection.Rtl
                bars.forEachIndexed { i, bar ->
                    if (bar.value == 0L || span == 0f) return@forEachIndexed
                    val center = slotW * i + slotW / 2
                    val cx = if (rtl) size.width - center else center
                    val h = max(usable * (abs(bar.value.toFloat()) / span), 2.dp.toPx())
                    val top = if (bar.value > 0) baseline - h else baseline
                    drawRoundRect(
                        color = if (bar.value > 0) positive else negative,
                        topLeft = Offset(cx - barW / 2, top),
                        size = Size(barW, h),
                        cornerRadius = radius,
                    )
                }
                drawLine(axis, Offset(0f, baseline), Offset(size.width, baseline), strokeWidth = 1.dp.toPx())
            }
            Row(Modifier.width(totalWidth)) {
                bars.forEach { bar ->
                    Column(Modifier.width(slot).padding(horizontal = 2.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            bar.label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center, maxLines = 2,
                        )
                        if (bar.note != null) {
                            Text(bar.note, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center, maxLines = 1)
                        }
                    }
                }
            }
        }
    }
}

/** A thin magnitude bar. Negative (credit) shares use the credit color; callers pair it with a signed amount and a label. */
@Composable
fun ShareBar(fraction: Float, negative: Boolean, modifier: Modifier = Modifier) {
    val fill = if (negative) LedgerTheme.colors.credit else MaterialTheme.colorScheme.primary
    val track = MaterialTheme.colorScheme.surfaceContainerHighest
    Canvas(modifier.fillMaxWidth().height(6.dp)) {
        val r = CornerRadius(size.height / 2)
        drawRoundRect(track, cornerRadius = r)
        val w = size.width * fraction.coerceIn(0f, 1f)
        if (w > 0f) {
            val width = max(w, size.height)
            val x = if (layoutDirection == LayoutDirection.Rtl) size.width - width else 0f
            drawRoundRect(fill, topLeft = Offset(x, 0f), size = Size(width, size.height), cornerRadius = r)
        }
    }
}

/** A ledger row with a share bar under its text, for breakdown lists. */
@Composable
fun ShareRow(
    title: String,
    amount: String,
    fraction: Float,
    negative: Boolean,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    icon: ImageVector? = null,
    amountLabel: String? = null,
    onClick: (() -> Unit)? = null,
    accessibilityLabel: String? = null,
) {
    Column(
        modifier.fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .then(if (accessibilityLabel != null) Modifier.semantics(mergeDescendants = true) { contentDescription = accessibilityLabel } else Modifier),
    ) {
        LedgerRow(
            title = title,
            subtitle = subtitle,
            icon = icon,
            iconContainer = if (negative) LedgerTheme.colors.creditContainer else null,
            iconTint = if (negative) LedgerTheme.colors.credit else null,
            amount = amount,
            amountTone = if (negative) AmountTone.CREDIT else AmountTone.NEUTRAL,
            amountLabel = amountLabel,
        )
        ShareBar(fraction, negative, Modifier.padding(start = if (icon != null) 70.dp else 16.dp, end = 16.dp, bottom = 12.dp))
    }
}

/** A label, a right-aligned amount and a bar, for comparing a few figures. */
@Composable
fun ComparisonLine(label: String, amount: String, fraction: Float, negative: Boolean, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
            Text(
                amount, style = MaterialTheme.typography.bodyLarge,
                color = if (negative) LedgerTheme.colors.credit else MaterialTheme.colorScheme.onSurface,
            )
        }
        ShareBar(fraction, negative)
    }
}

// -------------------------------------------------------------------------------------------------
// Text helpers

private val monthShort = DateTimeFormatter.ofPattern("MMM", Locale.ENGLISH)

/** “1–4 Oct”, “31 Oct”, or “26 Oct–1 Nov”. */
fun weekLabel(range: DateRange): String = when {
    range.from == range.to -> "${range.from.dayOfMonth} ${monthShort.format(range.from)}"
    range.from.month == range.to.month && range.from.year == range.to.year ->
        "${range.from.dayOfMonth}–${range.to.dayOfMonth} ${monthShort.format(range.to)}"
    else -> "${range.from.dayOfMonth} ${monthShort.format(range.from)}–${range.to.dayOfMonth} ${monthShort.format(range.to)}"
}

/** Short amounts for chart labels: ₹1,393 · ₹12.5K · ₹1.2L · ₹3.4Cr · US$1.2M. Exact values stay in descriptions. */
fun compactMoney(minor: Long, currency: String): String {
    val digits = Currencies.fractionDigits(currency)
    val major = BigDecimal.valueOf(minor).movePointLeft(digits).abs()
    if (major < BigDecimal(10_000)) return MoneyFormatter.format(minor, currency)
    val sign = if (minor < 0) MoneyFormatter.MINUS.toString() else ""
    fun scaled(unit: Long, suffix: String) =
        sign + Currencies.symbol(currency) + major.divide(BigDecimal(unit), 1, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString() + suffix
    return when {
        currency == "INR" && major >= BigDecimal(10_000_000) -> scaled(10_000_000, "Cr")
        currency == "INR" && major >= BigDecimal(100_000) -> scaled(100_000, "L")
        major >= BigDecimal(1_000_000_000) -> scaled(1_000_000_000, "B")
        major >= BigDecimal(1_000_000) -> scaled(1_000_000, "M")
        else -> scaled(1_000, "K")
    }
}

fun plural(count: Int, one: String, many: String = one + "s") = "$count ${if (count == 1) one else many}"

/** Percentage of [part] in [whole] using integer math; null when the whole is not positive. */
fun percentOf(part: Long, whole: Long): Int? {
    if (whole <= 0) return null
    return BigDecimal.valueOf(part).multiply(BigDecimal(100)).divide(BigDecimal.valueOf(whole), 0, RoundingMode.HALF_UP).toInt()
}

fun frequencyLabel(frequency: ExpenseFrequency, customDays: Int?): String = when (frequency) {
    ExpenseFrequency.CUSTOM -> if (customDays != null) "Every ${plural(customDays, "day")}" else "Custom"
    else -> frequency.label
}

fun reminderLabel(days: Int?): String = when (days) {
    null -> "Off"
    0 -> "On the due date"
    else -> "${plural(days, "day")} before"
}

/** “Due today”, “Due tomorrow”, “Due in 12 days”, “Overdue by 2 days”. */
fun dueLabel(next: LocalDate, today: LocalDate): String {
    val days = ChronoUnit.DAYS.between(today, next)
    return when {
        days == 0L -> "Due today"
        days == 1L -> "Due tomorrow"
        days > 1 -> "Due in $days days"
        days == -1L -> "Overdue by 1 day"
        else -> "Overdue by ${-days} days"
    }
}

fun scheduleTiming(schedule: RecurringExpense, today: LocalDate): String = when (schedule.status) {
    RecurringExpenseStatus.ACTIVE -> dueLabel(schedule.nextDueDate, today)
    RecurringExpenseStatus.PAUSED -> "Paused"
    RecurringExpenseStatus.COMPLETED -> "Completed"
    RecurringExpenseStatus.CANCELLED -> "Cancelled"
}

fun isOverdue(schedule: RecurringExpense, today: LocalDate) =
    schedule.status == RecurringExpenseStatus.ACTIVE && schedule.nextDueDate.isBefore(today)

/** Time zones offered for budgets: the device zone first, then common IANA zones. */
fun zoneOptions(current: String?): List<Option<String>> {
    val device = ZoneId.systemDefault().id
    val ids = listOf(
        device, "Asia/Kolkata", "UTC", "Europe/London", "Europe/Berlin", "America/New_York", "America/Los_Angeles",
        "Asia/Dubai", "Asia/Singapore", "Asia/Tokyo", "Australia/Sydney",
    ) + listOfNotNull(current)
    val now = Instant.now()
    return ids.distinct().mapNotNull { id ->
        val zone = runCatching { ZoneId.of(id) }.getOrNull() ?: return@mapNotNull null
        val offset = zone.rules.getOffset(now).id.let { if (it == "Z") "+00:00" else it }
        Option(id, "$id · UTC$offset" + if (id == device) " · device" else "")
    }
}
