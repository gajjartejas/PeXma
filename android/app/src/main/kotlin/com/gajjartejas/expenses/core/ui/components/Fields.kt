package com.gajjartejas.expenses.core.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.FocusInteraction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.gajjartejas.expenses.core.money.Currencies
import com.gajjartejas.expenses.core.time.LedgerDates
import com.gajjartejas.expenses.core.ui.ReportBackGestures
import com.gajjartejas.expenses.core.ui.theme.Dimens
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.awaitCancellation

/** Outlined field with a floating label and 6-unit corners. */
@Composable
fun LedgerTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    supporting: String? = null,
    error: String? = null,
    singleLine: Boolean = true,
    keyboardType: KeyboardType = KeyboardType.Text,
    capitalization: KeyboardCapitalization = KeyboardCapitalization.Sentences,
    prefix: String? = null,
    suffix: String? = null,
    enabled: Boolean = true,
    minLines: Int = 1,
    trailingIcon: (@Composable () -> Unit)? = null,
    visualTransformation: VisualTransformation = VisualTransformation.None,
) {
    // A one-line name may still be long. It wraps so its end stays visible, but it never contains a line break.
    val wraps = singleLine && keyboardType == KeyboardType.Text && prefix == null && visualTransformation == VisualTransformation.None
    OutlinedTextField(
        value = value,
        onValueChange = if (wraps) ({ text -> onValueChange(text.replace('\n', ' ')) }) else onValueChange,
        label = { Text(label) },
        modifier = modifier.fillMaxWidth(),
        singleLine = singleLine && !wraps,
        minLines = minLines,
        enabled = enabled,
        isError = error != null,
        supportingText = (error ?: supporting)?.let { { Text(it) } },
        keyboardOptions = KeyboardOptions(
            keyboardType = keyboardType, capitalization = capitalization, imeAction = if (wraps) ImeAction.Next else ImeAction.Default,
        ),
        prefix = prefix?.let { { Text(it) } },
        suffix = suffix?.let { { Text(it) } },
        trailingIcon = trailingIcon,
        visualTransformation = visualTransformation,
        shape = MaterialTheme.shapes.extraSmall,
    )
}

/** An amount in a currency; parsing happens in the caller with MoneyParser. */
@Composable
fun AmountField(
    value: String,
    onValueChange: (String) -> Unit,
    currency: String,
    label: String,
    modifier: Modifier = Modifier,
    error: String? = null,
    supporting: String? = null,
    enabled: Boolean = true,
    allowNegative: Boolean = false,
) {
    LedgerTextField(
        value = value,
        onValueChange = { text ->
            val negative = allowNegative && (text.startsWith("-") || text.startsWith("\u2212"))
            onValueChange((if (negative) "-" else "") + text.filter { it.isDigit() || it == '.' || it == ',' })
        },
        label = label,
        modifier = modifier,
        prefix = Currencies.symbol(currency).trim() + " ",
        // Decimal keyboards have no minus key on many devices.
        keyboardType = if (allowNegative) KeyboardType.Text else KeyboardType.Decimal,
        error = error,
        supporting = supporting,
        enabled = enabled,
    )
}

/** The narrowest column, at normal text size, in which a paired field still shows a whole date on one line. */
private const val NARROWEST_COLUMN = 148f

/** Two paired fields in equal columns with a 12-unit gap. They stack where a column is too narrow for its values. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PairedFields(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    val density = LocalDensity.current
    val screen = with(density) { LocalWindowInfo.current.containerSize.width.toDp() }
    val column = (screen - Dimens.sideInset * 2 - Dimens.fieldGap) / 2
    if (column.value < NARROWEST_COLUMN * density.fontScale) {
        FlowRow(
            modifier.fillMaxWidth(), maxItemsInEachRow = 1,
            verticalArrangement = Arrangement.spacedBy(Dimens.fieldGap),
        ) { content() }
    } else {
        Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Dimens.fieldGap), content = content)
    }
}

/** Marks a [ValueField] for UI tests, which cannot find it as a text field. */
const val VALUE_FIELD_TAG = "value-field"

/**
 * An outlined field that shows a chosen value and opens a menu or picker when tapped. It looks like a text field, but
 * long values wrap onto more lines, where a text field would hide their end.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ValueField(
    label: String,
    value: String,
    icon: ImageVector,
    open: Boolean,
    modifier: Modifier = Modifier,
    supporting: String? = null,
    error: String? = null,
    enabled: Boolean = true,
    /** A small picture in front of the value. */
    leading: (@Composable () -> Unit)? = null,
) {
    val interaction = remember { MutableInteractionSource() }
    // The outline and label use the focused color while the menu or picker is open.
    LaunchedEffect(open) {
        if (open) {
            val focus = FocusInteraction.Focus()
            interaction.emit(focus)
            try { awaitCancellation() } finally { interaction.tryEmit(FocusInteraction.Unfocus(focus)) }
        }
    }
    val labelHalf = with(LocalDensity.current) { MaterialTheme.typography.bodySmall.lineHeight.toDp() / 2 }
    val colors = OutlinedTextFieldDefaults.colors()
    val content = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
    Box(
        modifier.fillMaxWidth().testTag(VALUE_FIELD_TAG)
            .semantics(mergeDescendants = true) {
                if (error != null) error(error)
                if (!enabled) disabled()
            }
            .padding(top = labelHalf).heightIn(min = 56.dp),
        propagateMinConstraints = true,
    ) {
        OutlinedTextFieldDefaults.DecorationBox(
            value = value,
            innerTextField = {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    leading?.invoke()
                    Text(value, style = MaterialTheme.typography.bodyLarge, color = content, modifier = Modifier.weight(1f))
                    Icon(icon, contentDescription = null, tint = if (enabled) MaterialTheme.colorScheme.onSurfaceVariant else content, modifier = Modifier.size(20.dp))
                }
            },
            enabled = enabled,
            singleLine = false,
            visualTransformation = VisualTransformation.None,
            interactionSource = interaction,
            isError = error != null,
            label = { Text(label) },
            supportingText = (error ?: supporting)?.let { { Text(it) } },
            colors = colors,
            contentPadding = PaddingValues(start = 16.dp, top = 16.dp, end = 12.dp, bottom = 16.dp),
            container = {
                OutlinedTextFieldDefaults.Container(
                    enabled = enabled, isError = error != null, interactionSource = interaction, colors = colors, shape = MaterialTheme.shapes.extraSmall,
                )
            },
        )
    }
}

data class Option<T>(val value: T, val label: String)

/** A read-only outlined field that opens a menu of options. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun <T> PickerField(
    label: String,
    options: List<Option<T>>,
    selected: T?,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "",
    supporting: String? = null,
    error: String? = null,
    enabled: Boolean = true,
) {
    var expanded by remember { mutableStateOf(false) }
    val selectedLabel = remember(options, selected) { options.firstOrNull { it.value == selected }?.label } ?: placeholder
    if (options.size > MENU_LIMIT) {
        ValueField(
            label, selectedLabel, Icons.Filled.ArrowDropDown, open = expanded, supporting = supporting, error = error, enabled = enabled,
            modifier = modifier.clickable(interactionSource = null, indication = null, enabled = enabled, onClickLabel = "Choose", role = Role.DropdownList) { expanded = true },
        )
        if (expanded) SearchSheet(label, options, selected, { onSelect(it); expanded = false }, onDismiss = { expanded = false })
        return
    }
    ExposedDropdownMenuBox(expanded = expanded && enabled, onExpandedChange = { if (enabled) expanded = it }, modifier = modifier) {
        ValueField(
            label, selectedLabel, Icons.Filled.ArrowDropDown, open = expanded, supporting = supporting, error = error, enabled = enabled,
            modifier = Modifier.menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable, enabled),
        )
        ExposedDropdownMenu(expanded = expanded && enabled, onDismissRequest = { expanded = false }) {
            options.forEach { option ->
                DropdownMenuItem(
                    text = { Text(option.label) },
                    onClick = { onSelect(option.value); expanded = false },
                    contentPadding = ExposedDropdownMenuDefaults.ItemContentPadding,
                )
            }
        }
    }
}

/** With more choices than this, a menu is slow to open and to scroll through, so a searchable list opens instead. */
private const val MENU_LIMIT = 40

/** Choices for a [PickerField] that has too many for a menu: type part of the name, or scroll. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun <T> SearchSheet(label: String, options: List<Option<T>>, selected: T?, onSelect: (T) -> Unit, onDismiss: () -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    val found = remember(options, query) { if (query.isBlank()) options else options.filter { it.label.contains(query.trim(), ignoreCase = true) } }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        ReportBackGestures()
        Column(Modifier.fillMaxHeight(0.85f).imePadding()) {
            Text(label, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = Dimens.sideInset))
            LedgerTextField(
                query, { query = it }, "Search", modifier = Modifier.padding(horizontal = Dimens.sideInset, vertical = 12.dp),
                trailingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
            )
            if (found.isEmpty()) {
                Text(
                    "Nothing matches “${query.trim()}”.", modifier = Modifier.padding(horizontal = Dimens.sideInset),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            LazyColumn(state = rememberLazyListState(options.indexOfFirst { it.value == selected }.coerceAtLeast(0)), modifier = Modifier.weight(1f)) {
                items(found) { option ->
                    DropdownMenuItem(
                        text = { Text(option.label) },
                        onClick = { onSelect(option.value) },
                        trailingIcon = if (option.value == selected) ({ Icon(Icons.Filled.Check, contentDescription = "Selected") }) else null,
                        contentPadding = PaddingValues(horizontal = Dimens.sideInset, vertical = 8.dp),
                    )
                }
            }
        }
    }
}

/** A read-only date field that opens the Material date picker. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DateField(
    label: String,
    date: LocalDate?,
    onDate: (LocalDate) -> Unit,
    modifier: Modifier = Modifier,
    error: String? = null,
    supporting: String? = null,
    selectable: (LocalDate) -> Boolean = { true },
) {
    var open by rememberSaveable { mutableStateOf(false) }
    ValueField(
        label, date?.let(LedgerDates::day) ?: "", Icons.Outlined.CalendarMonth, open = open, supporting = supporting, error = error,
        modifier = modifier.clickable(interactionSource = null, indication = null, onClickLabel = "Choose a date", role = Role.Button) { open = true },
    )
    if (open) {
        val state = rememberDatePickerState(
            initialSelectedDateMillis = date?.atStartOfDay(ZoneOffset.UTC)?.toInstant()?.toEpochMilli(),
            selectableDates = object : SelectableDates {
                override fun isSelectableDate(utcTimeMillis: Long) = selectable(Instant.ofEpochMilli(utcTimeMillis).atZone(ZoneOffset.UTC).toLocalDate())
            },
        )
        DatePickerDialog(
            onDismissRequest = { open = false },
            confirmButton = {
                TextButton(onClick = {
                    state.selectedDateMillis?.let { onDate(Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate()) }
                    open = false
                }) { Text("OK") }
            },
            dismissButton = { TextButton(onClick = { open = false }) { Text("Cancel") } },
        ) { DatePicker(state = state) }
    }
}

fun currencyOptions(extra: String? = null): List<Option<String>> =
    (Currencies.common + listOfNotNull(extra)).distinct().map { Option(it, "$it · ${Currencies.symbol(it).trim()}") }

fun dayOptions(): List<Option<Int>> = (1..31).map { Option(it, it.toString()) }

/** Spacing helper for form sections. */
val FieldSpacing = 12.dp
