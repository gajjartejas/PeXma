package com.gajjartejas.expenses.core.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gajjartejas.expenses.core.money.MoneyFormatter
import com.gajjartejas.expenses.core.money.SignStyle
import com.gajjartejas.expenses.core.ui.theme.Dimens
import com.gajjartejas.expenses.core.ui.theme.LedgerTheme

/** How an amount reads: credits are green with “+”, everything else uses the primary text color. */
enum class AmountTone { NEUTRAL, CREDIT, MUTED, ERROR }

@Composable
fun AmountTone.color(): Color = when (this) {
    AmountTone.NEUTRAL -> MaterialTheme.colorScheme.onSurface
    AmountTone.CREDIT -> LedgerTheme.colors.credit
    AmountTone.MUTED -> MaterialTheme.colorScheme.onSurfaceVariant
    AmountTone.ERROR -> MaterialTheme.colorScheme.error
}

/** Formats money; the sign is part of the text so it still reads in grayscale and for screen readers. */
@Composable
fun MoneyText(
    minor: Long,
    currency: String,
    modifier: Modifier = Modifier,
    style: TextStyle = MaterialTheme.typography.bodyLarge,
    sign: SignStyle = SignStyle.NEGATIVE_ONLY,
    tone: AmountTone = AmountTone.NEUTRAL,
    textAlign: TextAlign? = null,
) {
    Text(MoneyFormatter.format(minor, currency, sign), modifier = modifier, style = style, color = tone.color(), textAlign = textAlign, maxLines = 1)
}

fun money(minor: Long, currency: String, sign: SignStyle = SignStyle.NEGATIVE_ONLY) = MoneyFormatter.format(minor, currency, sign)

/**
 * A ledger row: outlined icon, title and supporting line on the left, the amount right-aligned with a short label.
 */
@Composable
fun LedgerRow(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    icon: ImageVector? = null,
    iconContainer: Color? = null,
    iconTint: Color? = null,
    amount: String? = null,
    amountTone: AmountTone = AmountTone.NEUTRAL,
    amountLabel: String? = null,
    trailing: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null,
    accessibilityLabel: String? = null,
    /** Takes the place of the icon. */
    leading: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier.fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .then(if (accessibilityLabel != null) Modifier.semantics(mergeDescendants = true) { contentDescription = accessibilityLabel } else Modifier)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        if (leading != null) leading() else if (icon != null) {
            IconBadge(
                icon,
                container = iconContainer ?: MaterialTheme.colorScheme.surfaceContainerHighest,
                tint = iconTint ?: MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        RowText(title, subtitle, amount, amountTone.color(), amountLabel, Modifier.weight(1f))
        trailing?.invoke()
    }
}

/** The words of a row and its amount. Nothing is cut off: names wrap, and a wide amount moves below them. */
@Composable
fun RowText(title: String, subtitle: String?, amount: String?, amountColor: Color, amountLabel: String?, modifier: Modifier = Modifier) {
    Layout(
        contents = listOf(
            {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(title, style = MaterialTheme.typography.bodyLarge)
                    if (!subtitle.isNullOrBlank()) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            },
            {
                if (amount != null || amountLabel != null) {
                    Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        if (amount != null) FitText(amount, MaterialTheme.typography.bodyLarge, color = amountColor)
                        if (amountLabel != null) {
                            Text(amountLabel, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.End)
                        }
                    }
                }
            },
        ),
        modifier = modifier,
    ) { (words, amounts), constraints ->
        val width = constraints.maxWidth
        val end = amounts.firstOrNull() ?: return@Layout words.first().measure(constraints.copy(minWidth = width)).let { only ->
            layout(width, only.height) { only.placeRelative(0, 0) }
        }
        val gap = 14.dp.roundToPx()
        val endWidth = end.maxIntrinsicWidth(Int.MAX_VALUE / 4).coerceAtMost(width)
        val needed = minOf(words.first().maxIntrinsicWidth(Int.MAX_VALUE / 4), (132.dp.toPx() * fontScale).toInt())
        if (width - gap - endWidth >= needed) {
            val amountPart = end.measure(Constraints(maxWidth = endWidth))
            val wordPart = words.first().measure(Constraints.fixedWidth(width - gap - amountPart.width))
            val height = maxOf(amountPart.height, wordPart.height)
            layout(width, height) {
                wordPart.placeRelative(0, (height - wordPart.height) / 2)
                amountPart.placeRelative(width - amountPart.width, (height - amountPart.height) / 2)
            }
        } else {
            val wordPart = words.first().measure(Constraints.fixedWidth(width))
            val amountPart = end.measure(Constraints(maxWidth = width))
            val below = wordPart.height + 4.dp.roundToPx()
            layout(width, below + amountPart.height) {
                wordPart.placeRelative(0, 0)
                amountPart.placeRelative(width - amountPart.width, below)
            }
        }
    }
}

/** An amount or other value that must stay on one line. It gets smaller when there is not enough room. */
@Composable
fun FitText(text: String, style: TextStyle, modifier: Modifier = Modifier, color: Color = Color.Unspecified) {
    Text(
        text, modifier = modifier, style = style, color = color, maxLines = 1, softWrap = false,
        autoSize = TextAutoSize.StepBased(minFontSize = minOf(style.fontSize.value, 10f).sp, maxFontSize = style.fontSize, stepSize = 0.5.sp),
    )
}

/** A small label above its value, as used in pairs on summary cards. Amounts stay whole; words wrap. */
@Composable
fun SummaryFigure(label: String, value: String, modifier: Modifier = Modifier, color: Color = Color.Unspecified, style: TextStyle = MaterialTheme.typography.bodyLarge) {
    Column(modifier) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = LedgerTheme.colors.onSummarySurfaceVariant)
        if (value.any { it == ' ' }) Text(value, style = style, color = color) else FitText(value, style, color = color)
    }
}

/** A single row on its own surface, for lists of separate records. */
@Composable
fun LedgerCard(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Surface(modifier.fillMaxWidth(), shape = RoundedCornerShape(Dimens.rowRadius), color = LedgerTheme.colors.rowSurface) { content() }
}

/** Single- or multi-select chips that wrap onto more lines; the selected chip shows a check mark. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun <T> ChoiceChips(
    options: List<T>,
    selected: Set<T>,
    label: (T) -> String,
    onToggle: (T) -> Unit,
    modifier: Modifier = Modifier,
) {
    FlowRow(modifier = modifier, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { option -> ChoiceChip(label(option), option in selected, { onToggle(option) }, Modifier.chipSpacing()) }
    }
}

/** One line of chips that scrolls sideways, for lists that can get long. It runs to both edges of the screen. */
@Composable
fun <T> ScrollingChips(
    options: List<T>,
    selected: Set<T>,
    label: (T) -> String,
    onToggle: (T) -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyRow(
        modifier = modifier.layout { measurable, constraints ->
            val inset = Dimens.sideInset.roundToPx()
            val row = measurable.measure(constraints.copy(minWidth = constraints.maxWidth + inset * 2, maxWidth = constraints.maxWidth + inset * 2))
            layout(constraints.maxWidth, row.height) { row.place(-inset, 0) }
        },
        contentPadding = PaddingValues(horizontal = Dimens.sideInset),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(options, key = { label(it) }) { option -> ChoiceChip(label(option), option in selected, { onToggle(option) }) }
    }
}

@Composable
private fun ChoiceChip(label: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(label) },
        leadingIcon = if (selected) ({ Icon(Icons.Outlined.Check, contentDescription = null, modifier = Modifier.size(18.dp)) }) else null,
        colors = FilterChipDefaults.filterChipColors(selectedContainerColor = MaterialTheme.colorScheme.secondaryContainer),
        modifier = modifier,
    )
}

/** Chips already keep a gap through their 48-unit touch area. One whose label wraps fills that area and needs its own gap. */
fun Modifier.chipSpacing() = layout { measurable, constraints ->
    val chip = measurable.measure(constraints)
    val gap = if (chip.height > 48.dp.roundToPx()) 8.dp.roundToPx() else 0
    layout(chip.width, chip.height + gap) { chip.place(0, gap / 2) }
}

/** Budget usage bar with the spent fraction. */
@Composable
fun UsageBar(fraction: Float, over: Boolean, modifier: Modifier = Modifier) {
    LinearProgressIndicator(
        progress = { fraction.coerceIn(0f, 1f) },
        modifier = modifier.fillMaxWidth().padding(vertical = 4.dp),
        color = if (over) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
        trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
    )
}
