package com.gajjartejas.expenses.feature.accounts

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import com.gajjartejas.expenses.core.model.PaymentSource
import com.gajjartejas.expenses.core.model.PaymentSourceStatus
import com.gajjartejas.expenses.core.model.PaymentSourceType
import com.gajjartejas.expenses.core.money.MoneyFormatter
import com.gajjartejas.expenses.core.money.MoneyParser
import com.gajjartejas.expenses.core.ui.components.AmountField
import com.gajjartejas.expenses.core.ui.components.LedgerTextField
import com.gajjartejas.expenses.core.ui.components.Option
import com.gajjartejas.expenses.core.ui.components.PairedFields
import com.gajjartejas.expenses.core.ui.components.PickerField
import com.gajjartejas.expenses.core.ui.components.SectionHeader
import com.gajjartejas.expenses.core.ui.components.currencyOptions
import com.gajjartejas.expenses.core.ui.components.dayOptions
import com.gajjartejas.expenses.ledger.IconDraft
import com.gajjartejas.expenses.ledger.SourceDraft

/** Editable values of a payment source form. Serializable so the form survives recreation. */
internal data class SourceFields(
    val name: String = "",
    val type: PaymentSourceType = PaymentSourceType.BANK_ACCOUNT,
    val currency: String = "INR",
    val opening: String = "0",
    val institution: String = "",
    val status: PaymentSourceStatus = PaymentSourceStatus.ACTIVE,
    val description: String = "",
    /** Card: exactly the final four digits. Bank: optional final 2–4 digits. Never a full number or CVV. */
    val lastDigits: String = "",
    val billDay: Int? = null,
    val dueDay: Int? = null,
    val limit: String = "",
) : java.io.Serializable {
    val isCard get() = type == PaymentSourceType.CREDIT_CARD

    companion object {
        fun from(source: PaymentSource) = SourceFields(
            name = source.name,
            type = source.type,
            currency = source.currency,
            opening = if (source.openingBalanceMinor >= 0) MoneyFormatter.toInput(source.openingBalanceMinor, source.currency) else "",
            institution = source.institution.orEmpty(),
            status = source.status,
            description = source.description.orEmpty(),
            lastDigits = source.maskedNumber.orEmpty(),
            billDay = source.billDay,
            dueDay = source.dueDay,
            limit = source.creditLimitMinor?.let { MoneyFormatter.toInput(it, source.currency) }.orEmpty(),
        )
    }
}

internal data class SourceErrors(val name: String? = null, val opening: String? = null, val lastDigits: String? = null, val limit: String? = null) {
    val any get() = name != null || opening != null || lastDigits != null || limit != null
}

internal fun SourceFields.errors(fixedOpening: Long?): SourceErrors = SourceErrors(
    name = if (name.isBlank()) "Enter a name" else null,
    opening = if (fixedOpening != null) null else MoneyParser.parse(opening, currency, allowZero = true, allowNegative = true).errorText,
    lastDigits = when {
        isCard && !Regex("^[0-9]{4}$").matches(lastDigits) -> "Enter the final four digits"
        !isCard && lastDigits.isNotEmpty() && !Regex("^[0-9]{2,4}$").matches(lastDigits) -> "Enter 2 to 4 final digits, or leave it empty"
        else -> null
    },
    limit = if (isCard && limit.isNotBlank()) MoneyParser.parse(limit, currency).errorText else null,
)

/** Builds the draft, or null when a field is invalid. [fixedOpening] keeps the stored opening balance once it is locked. */
internal fun SourceFields.toDraft(id: String, fixedOpening: Long?, icon: IconDraft): SourceDraft? {
    if (errors(fixedOpening).any) return null
    return SourceDraft(
        id = id,
        name = name.trim(),
        type = type,
        currency = currency,
        openingBalanceMinor = fixedOpening ?: MoneyParser.parse(opening, currency, allowZero = true, allowNegative = true).okMinor ?: return null,
        institution = institution.trim().ifEmpty { null },
        // Switching type clears the digits; other types keep any stored suffix unchanged.
        lastFour = lastDigits.ifEmpty { null },
        creditLimitMinor = if (isCard && limit.isNotBlank()) MoneyParser.parse(limit, currency).okMinor else null,
        billDay = if (isCard) billDay else null,
        dueDay = if (isCard) dueDay else null,
        description = description.trim().ifEmpty { null },
        status = status,
        icon = icon,
    )
}

/**
 * Fields shared by Add payment source (23), Add credit card (24) and Edit payment source (26).
 * [typeOptions] null hides the type picker. [moneyLocked] disables currency and opening balance.
 */
@Composable
internal fun SourceFormFields(
    fields: SourceFields,
    onChange: (SourceFields) -> Unit,
    icon: @Composable () -> Unit,
    errors: SourceErrors?,
    typeOptions: List<PaymentSourceType>?,
    moneyLocked: Boolean,
    showStatus: Boolean = true,
) {
    val lockedNote = "Fixed once the account has entries or snapshots"
    LedgerTextField(
        value = fields.name,
        onValueChange = { onChange(fields.copy(name = it)) },
        label = "Name",
        supporting = if (fields.isCard) "For example, ICICI Amazon Pay Card" else "For example, HDFC Savings",
        error = errors?.name,
        capitalization = KeyboardCapitalization.Words,
    )
    icon()
    if (typeOptions != null) {
        PickerField(
            label = "Type",
            options = typeOptions.map { Option(it, it.label) },
            selected = fields.type,
            onSelect = { onChange(fields.copy(type = it, lastDigits = if (it == fields.type) fields.lastDigits else "")) },
            supporting = if (fields.isCard) "Tracks an amount owed" else "Tracks funds held",
        )
    }
    if (fields.isCard) {
        LastDigitsField(fields, onChange, errors, card = true)
    }
    if (showStatus) {
        PairedFields {
            PickerField(
                label = "Currency",
                options = currencyOptions(fields.currency),
                selected = fields.currency,
                onSelect = { onChange(fields.copy(currency = it)) },
                enabled = !moneyLocked,
                modifier = Modifier.weight(1f),
            )
            PickerField(
                label = "Status",
                options = PaymentSourceStatus.entries.map { Option(it, it.label) },
                selected = fields.status,
                onSelect = { onChange(fields.copy(status = it)) },
                modifier = Modifier.weight(1f),
            )
        }
        if (moneyLocked) SupportingText("Currency: $lockedNote.")
    } else {
        PickerField(
            label = "Currency",
            options = currencyOptions(fields.currency),
            selected = fields.currency,
            onSelect = { onChange(fields.copy(currency = it)) },
            enabled = !moneyLocked,
            supporting = if (moneyLocked) lockedNote else null,
        )
    }
    AmountField(
        value = fields.opening,
        onValueChange = { onChange(fields.copy(opening = it)) },
        currency = fields.currency,
        label = if (fields.isCard) "Opening amount owed" else "Opening balance",
        enabled = !moneyLocked,
        error = errors?.opening,
        supporting = if (moneyLocked) "$lockedNote. Record an adjustment instead." else if (fields.isCard) "The starting point for the ledger balance. Use 0 if none, or a minus if the card is in credit."
            else "The starting point for the ledger balance. Use 0 if none, or a minus if overdrawn.",
        allowNegative = true,
    )
    if (fields.isCard) {
        SectionHeader("Billing")
        PairedFields {
            PickerField(
                label = "Statement day",
                options = dayOptions(),
                selected = fields.billDay,
                onSelect = { onChange(fields.copy(billDay = it)) },
                placeholder = "Choose",
                supporting = "Day of month",
                modifier = Modifier.weight(1f),
            )
            PickerField(
                label = "Payment due day",
                options = dayOptions(),
                selected = fields.dueDay,
                onSelect = { onChange(fields.copy(dueDay = it)) },
                placeholder = "Choose",
                supporting = "Day of month",
                modifier = Modifier.weight(1f),
            )
        }
        AmountField(
            value = fields.limit,
            onValueChange = { onChange(fields.copy(limit = it)) },
            currency = fields.currency,
            label = "Credit limit (optional)",
            error = errors?.limit,
        )
    }
    LedgerTextField(
        value = fields.institution,
        onValueChange = { onChange(fields.copy(institution = it)) },
        label = "Institution (optional)",
        supporting = "Bank or card issuer",
        capitalization = KeyboardCapitalization.Words,
    )
    if (fields.type == PaymentSourceType.BANK_ACCOUNT) {
        LastDigitsField(fields, onChange, errors, card = false)
    }
    LedgerTextField(
        value = fields.description,
        onValueChange = { onChange(fields.copy(description = it)) },
        label = "Description (optional)",
        singleLine = false,
        minLines = 2,
    )
}

@Composable
private fun LastDigitsField(fields: SourceFields, onChange: (SourceFields) -> Unit, errors: SourceErrors?, card: Boolean) {
    LedgerTextField(
        value = fields.lastDigits,
        // Digits only, at most four. The value is never logged.
        onValueChange = { text -> onChange(fields.copy(lastDigits = text.filter(Char::isDigit).take(4))) },
        label = if (card) "Last four digits" else "Last digits (optional)",
        supporting = if (card) "Only the final four digits. Never the full number or CVV." else "Only the final 2–4 digits of the account number.",
        error = errors?.lastDigits,
        keyboardType = KeyboardType.Number,
        capitalization = KeyboardCapitalization.None,
        prefix = "·· ",
    )
}
