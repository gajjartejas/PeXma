package com.example.expenses.core.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.expenses.core.money.MoneyFormatter
import com.example.expenses.core.money.SignStyle
import com.example.expenses.core.ui.theme.Dimens
import com.example.expenses.core.ui.theme.LedgerTheme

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
) {
    Row(
        modifier.fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .then(if (accessibilityLabel != null) Modifier.semantics(mergeDescendants = true) { contentDescription = accessibilityLabel } else Modifier)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        if (icon != null) {
            IconBadge(
                icon,
                container = iconContainer ?: MaterialTheme.colorScheme.surfaceContainerHighest,
                tint = iconTint ?: MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (!subtitle.isNullOrBlank()) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        if (amount != null || amountLabel != null) {
            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                if (amount != null) Text(amount, style = MaterialTheme.typography.bodyLarge, color = amountTone.color(), maxLines = 1, textAlign = TextAlign.End)
                if (amountLabel != null) Text(amountLabel, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            }
        }
        trailing?.invoke()
    }
}

/** A single row on its own surface, for lists of separate records. */
@Composable
fun LedgerCard(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Surface(modifier.fillMaxWidth(), shape = RoundedCornerShape(Dimens.rowRadius), color = LedgerTheme.colors.rowSurface) { content() }
}

/** Single- or multi-select chips; the selected chip shows a check mark. */
@Composable
fun <T> ChoiceChips(
    options: List<T>,
    selected: Set<T>,
    label: (T) -> String,
    onToggle: (T) -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyRow(modifier = modifier, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(options, key = { label(it) }) { option ->
            val isSelected = option in selected
            FilterChip(
                selected = isSelected,
                onClick = { onToggle(option) },
                label = { Text(label(option)) },
                leadingIcon = if (isSelected) ({ Icon(Icons.Outlined.Check, contentDescription = null, modifier = Modifier.size(18.dp)) }) else null,
                colors = FilterChipDefaults.filterChipColors(selectedContainerColor = MaterialTheme.colorScheme.secondaryContainer),
            )
        }
    }
}

/** Wrapping chips for filter groups. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun <T> ChoiceChipsFlow(
    options: List<T>,
    selected: Set<T>,
    label: (T) -> String,
    onToggle: (T) -> Unit,
    modifier: Modifier = Modifier,
) {
    androidx.compose.foundation.layout.FlowRow(modifier = modifier, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { option ->
            val isSelected = option in selected
            FilterChip(
                selected = isSelected,
                onClick = { onToggle(option) },
                label = { Text(label(option)) },
                leadingIcon = if (isSelected) ({ Icon(Icons.Outlined.Check, contentDescription = null, modifier = Modifier.size(18.dp)) }) else null,
                colors = FilterChipDefaults.filterChipColors(selectedContainerColor = MaterialTheme.colorScheme.secondaryContainer),
            )
        }
    }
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
