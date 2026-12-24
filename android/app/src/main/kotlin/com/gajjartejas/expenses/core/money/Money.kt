package com.gajjartejas.expenses.core.money

import java.math.BigDecimal
import java.math.BigInteger
import java.math.RoundingMode
import java.util.Currency

/** Largest integer that JavaScript can represent exactly; the SQL schema caps every amount at this value. */
const val MAX_SAFE_MINOR: Long = 9_007_199_254_740_991L

/** An amount in integer minor units together with its ISO 4217 currency. */
data class Money(val minor: Long, val currency: String) {
    operator fun plus(other: Money): Money {
        require(other.currency == currency) { "Currency mismatch: $currency vs ${other.currency}" }
        return Money(minor + other.minor, currency)
    }

    operator fun minus(other: Money): Money {
        require(other.currency == currency) { "Currency mismatch: $currency vs ${other.currency}" }
        return Money(minor - other.minor, currency)
    }

    operator fun unaryMinus(): Money = Money(-minor, currency)

    companion object {
        fun zero(currency: String) = Money(0, currency)
    }
}

object Currencies {
    /** Currencies offered in pickers. Any valid ISO code still works when stored. */
    val common = listOf("INR", "USD", "EUR", "GBP", "AED", "SGD", "JPY", "AUD", "CAD")

    fun fractionDigits(code: String): Int = runCatching { Currency.getInstance(code).defaultFractionDigits }
        .getOrDefault(2).let { if (it < 0) 2 else it }

    fun symbol(code: String): String = when (code) {
        "INR" -> "₹"
        "USD" -> "US$"
        "EUR" -> "€"
        "GBP" -> "£"
        "JPY" -> "JP¥"
        "AUD" -> "A$"
        "CAD" -> "CA$"
        "SGD" -> "SGD\u00A0"
        "AED" -> "AED\u00A0"
        else -> "$code\u00A0"
    }

    fun isValidCode(code: String): Boolean = code.length == 3 && code.all { it in 'A'..'Z' }
}

enum class SignStyle {
    /** Only negative values carry a sign (a true minus, U+2212). */
    NEGATIVE_ONLY,

    /** Positive values carry “+” and negative values “−”. Zero has no sign. */
    ALWAYS,

    /** No sign at all; the caller describes direction with a label. */
    NONE,
}

object MoneyFormatter {
    const val MINUS = '\u2212'

    fun format(money: Money, sign: SignStyle = SignStyle.NEGATIVE_ONLY, forceFraction: Boolean = false): String =
        format(money.minor, money.currency, sign, forceFraction)

    /**
     * Formats minor units for display: ₹1,398 · ₹3.50 · US$100 · −₹5 · ₹1,00,000.
     * Whole amounts drop the fraction unless [forceFraction] is set. INR uses Indian digit grouping.
     */
    fun format(minor: Long, currency: String, sign: SignStyle = SignStyle.NEGATIVE_ONLY, forceFraction: Boolean = false): String {
        val digits = Currencies.fractionDigits(currency)
        val abs = BigInteger.valueOf(minor).abs()
        val scale = BigInteger.TEN.pow(digits)
        val whole = abs.divide(scale)
        val fraction = abs.mod(scale)
        val wholeText = group(whole.toString(), indian = currency == "INR")
        val body = buildString {
            append(Currencies.symbol(currency))
            append(wholeText)
            if (digits > 0 && (forceFraction || fraction.signum() != 0)) {
                append('.')
                append(fraction.toString().padStart(digits, '0'))
            }
        }
        val prefix = when (sign) {
            SignStyle.NONE -> ""
            SignStyle.NEGATIVE_ONLY -> if (minor < 0) MINUS.toString() else ""
            SignStyle.ALWAYS -> when {
                minor < 0 -> MINUS.toString()
                minor > 0 -> "+"
                else -> ""
            }
        }
        return prefix + body
    }

    /** Plain editable text without symbol or grouping, e.g. 1398.50. */
    fun toInput(minor: Long, currency: String): String {
        val digits = Currencies.fractionDigits(currency)
        val value = BigDecimal.valueOf(minor, digits)
        return if (minor % BigInteger.TEN.pow(digits).toLong() == 0L) value.setScale(0).toPlainString() else value.toPlainString()
    }

    private fun group(digits: String, indian: Boolean): String {
        if (digits.length <= 3) return digits
        val last3 = digits.takeLast(3)
        var rest = digits.dropLast(3)
        val size = if (indian) 2 else 3
        val groups = ArrayDeque<String>()
        while (rest.length > size) {
            groups.addFirst(rest.takeLast(size))
            rest = rest.dropLast(size)
        }
        if (rest.isNotEmpty()) groups.addFirst(rest)
        return (groups + last3).joinToString(",")
    }
}

sealed interface ParseResult {
    data class Ok(val minor: Long) : ParseResult
    data class Error(val message: String) : ParseResult
}

object MoneyParser {
    /** Parses user input such as “1,398.50” into minor units. Never goes through floating point. */
    fun parse(text: String, currency: String, allowZero: Boolean = false, allowNegative: Boolean = false): ParseResult {
        if (allowNegative) {
            val trimmed = text.trim()
            if (trimmed.startsWith("-") || trimmed.startsWith("\u2212")) {
                // Balances may be overdrawn; the magnitude follows the same rules.
                val magnitude = parse(trimmed.drop(1), currency, allowZero)
                return if (magnitude is ParseResult.Ok) ParseResult.Ok(-magnitude.minor) else magnitude
            }
        }
        val cleaned = text.trim().replace(",", "").replace("\u00A0", "").replace(" ", "")
            .removePrefix(Currencies.symbol(currency).trim())
            .removePrefix("₹")
        if (cleaned.isEmpty()) return ParseResult.Error("Enter an amount")
        if (cleaned.startsWith("-") || cleaned.startsWith("\u2212")) return ParseResult.Error("Enter a positive amount")
        val value = cleaned.toBigDecimalOrNull() ?: return ParseResult.Error("Enter a number")
        val digits = Currencies.fractionDigits(currency)
        if (value.stripTrailingZeros().scale() > digits) {
            return ParseResult.Error(if (digits == 0) "$currency has no decimal places" else "Use at most $digits decimal places")
        }
        val minor = runCatching { value.movePointRight(digits).setScale(0, RoundingMode.UNNECESSARY).longValueExact() }
            .getOrElse { return ParseResult.Error("Amount is too large") }
        if (minor > MAX_SAFE_MINOR) return ParseResult.Error("Amount is too large")
        if (minor == 0L && !allowZero) return ParseResult.Error("Enter an amount above zero")
        return ParseResult.Ok(minor)
    }

    fun parseOrNull(text: String, currency: String, allowZero: Boolean = false): Long? =
        (parse(text, currency, allowZero) as? ParseResult.Ok)?.minor
}

object LineMath {
    /** quantity × unit price, rounded half-up to a minor unit, less the discount. */
    fun lineTotal(quantity: Double, unitPriceMinor: Long?, discountMinor: Long?): Long? {
        if (unitPriceMinor == null) return null
        val gross = BigDecimal(quantity.toString()).multiply(BigDecimal.valueOf(unitPriceMinor)).setScale(0, RoundingMode.HALF_UP).toLong()
        return gross - (discountMinor ?: 0L)
    }

    fun formatQuantity(quantity: Double): String {
        val bd = BigDecimal(quantity.toString()).stripTrailingZeros()
        return if (bd.scale() <= 0) bd.toBigInteger().toString() else bd.toPlainString()
    }
}

object Allocation {
    /**
     * Splits [total] across [weights] in proportion. Each share is rounded down; the remaining minor units go
     * one at a time in descending order of fractional remainder, ties broken by key (category ID).
     * Returns shares in the same key order as [weights]. Keys with zero weight receive zero.
     */
    fun largestRemainder(total: Long, weights: List<Pair<String, Long>>): List<Pair<String, Long>> {
        require(total >= 0) { "Total must not be negative" }
        if (weights.isEmpty()) return emptyList()
        require(weights.all { it.second >= 0 }) { "Weights must not be negative" }
        val sum = weights.fold(BigInteger.ZERO) { acc, w -> acc + BigInteger.valueOf(w.second) }
        if (sum.signum() == 0) {
            // No basis for proportions: the first key takes everything.
            return weights.mapIndexed { i, w -> w.first to if (i == 0) total else 0L }
        }
        val t = BigInteger.valueOf(total)
        val base = LongArray(weights.size)
        val remainders = Array(weights.size) { BigInteger.ZERO }
        weights.forEachIndexed { i, (_, w) ->
            val product = t * BigInteger.valueOf(w)
            base[i] = (product / sum).toLong()
            remainders[i] = product.mod(sum)
        }
        var leftover = total - base.sum()
        val order = weights.indices.sortedWith(
            compareByDescending<Int> { remainders[it] }.thenBy { weights[it].first },
        )
        var k = 0
        while (leftover > 0) {
            base[order[k % order.size]] += 1
            leftover--
            k++
        }
        return weights.mapIndexed { i, w -> w.first to base[i] }
    }
}
