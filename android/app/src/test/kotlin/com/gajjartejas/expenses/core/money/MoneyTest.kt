package com.gajjartejas.expenses.core.money

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MoneyTest {
    @Test
    fun formatsLikeTheDesigns() {
        assertEquals("₹1,398", MoneyFormatter.format(139_800, "INR"))
        assertEquals("₹3.50", MoneyFormatter.format(350, "INR"))
        assertEquals("+₹5", MoneyFormatter.format(500, "INR", SignStyle.ALWAYS))
        assertEquals("−₹5", MoneyFormatter.format(-500, "INR"))
        assertEquals("₹1,00,000", MoneyFormatter.format(10_000_000, "INR"))
        assertEquals("₹12,34,567.89", MoneyFormatter.format(123_456_789, "INR"))
        assertEquals("US$100", MoneyFormatter.format(10_000, "USD"))
        assertEquals("US$1,234,567", MoneyFormatter.format(123_456_700, "USD"))
        assertEquals("₹0.00", MoneyFormatter.format(0, "INR", forceFraction = true))
        assertEquals("JP¥500", MoneyFormatter.format(500, "JPY"))
    }

    @Test
    fun parsesWithoutFloatingPoint() {
        assertEquals(ParseResult.Ok(139_850), MoneyParser.parse("1,398.50", "INR"))
        assertEquals(ParseResult.Ok(500), MoneyParser.parse("₹5", "INR"))
        assertEquals(ParseResult.Ok(1), MoneyParser.parse("0.01", "INR"))
        assertTrue(MoneyParser.parse("0.001", "INR") is ParseResult.Error)
        assertTrue(MoneyParser.parse("-5", "INR") is ParseResult.Error)
        assertTrue(MoneyParser.parse("0", "INR") is ParseResult.Error)
        assertEquals(ParseResult.Ok(0), MoneyParser.parse("0", "INR", allowZero = true))
        assertTrue(MoneyParser.parse("90071992547409.92", "INR") is ParseResult.Error)
        assertEquals(ParseResult.Ok(500), MoneyParser.parse("500", "JPY"))
        assertEquals("1398.5", MoneyFormatter.toInput(139_850, "INR").trimEnd('0'))
        assertEquals("1398", MoneyFormatter.toInput(139_800, "INR"))
    }

    @Test
    fun largestRemainderBreaksTiesByCategoryId() {
        assertEquals(listOf("a" to 350L, "b" to 150L), Allocation.largestRemainder(500, listOf("a" to 70_000L, "b" to 30_000L)))
        assertEquals(listOf("b" to 1L, "a" to 1L, "c" to 1L), Allocation.largestRemainder(3, listOf("b" to 1L, "a" to 1L, "c" to 1L)))
        // 2 units over three equal weights: remainders tie, so a and b (lowest IDs) receive them.
        assertEquals(listOf("c" to 0L, "b" to 1L, "a" to 1L), Allocation.largestRemainder(2, listOf("c" to 1L, "b" to 1L, "a" to 1L)))
        val shares = Allocation.largestRemainder(1_001, listOf("x" to 1L, "y" to 2L, "z" to 4L))
        assertEquals(1_001L, shares.sumOf { it.second })
    }

    @Test
    fun lineTotalsRoundHalfUp() {
        assertEquals(79_900L, LineMath.lineTotal(1.0, 79_900, null))
        assertEquals(150L, LineMath.lineTotal(1.5, 100, null))
        assertEquals(17L, LineMath.lineTotal(0.333, 50, null))
        assertEquals(69_900L, LineMath.lineTotal(1.0, 79_900, 10_000))
    }
}
