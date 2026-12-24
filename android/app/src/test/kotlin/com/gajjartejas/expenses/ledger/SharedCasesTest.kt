package com.gajjartejas.expenses.ledger

import com.gajjartejas.expenses.TestLedger
import com.gajjartejas.expenses.core.model.BudgetPeriod
import com.gajjartejas.expenses.core.model.Classification
import com.gajjartejas.expenses.core.model.EntryDirection
import com.gajjartejas.expenses.core.model.ExpenseFrequency
import com.gajjartejas.expenses.core.model.ExpenseNecessity
import com.gajjartejas.expenses.core.model.ExpensePredictability
import com.gajjartejas.expenses.core.model.PaymentMethodType
import com.gajjartejas.expenses.core.model.PaymentSourceType
import com.gajjartejas.expenses.core.model.TransactionType
import com.gajjartejas.expenses.core.money.Allocation
import com.gajjartejas.expenses.core.money.LineMath
import com.gajjartejas.expenses.core.money.MoneyFormatter
import com.gajjartejas.expenses.core.money.MoneyParser
import com.gajjartejas.expenses.core.money.SignStyle
import com.gajjartejas.expenses.core.time.DateRange
import com.gajjartejas.expenses.reporting.ActivityFilter
import com.gajjartejas.expenses.reporting.QuickFilter
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Runs shared/ledger-cases.json, which the web app's tests also run, so the two apps cannot drift apart. */
class SharedCasesTest {
    private val cases = Json.parseToJsonElement(File(TestLedger.migrationsDir, "../shared/ledger-cases.json").readText()).jsonObject
    private val zone = ZoneId.of(cases.text("zone"))

    private fun JsonObject.text(key: String) = getValue(key).jsonPrimitive.content
    private fun JsonObject.textOrNull(key: String) = get(key)?.jsonPrimitive?.content
    private fun JsonObject.number(key: String) = getValue(key).jsonPrimitive.long
    private fun JsonObject.numberOrNull(key: String) = get(key)?.jsonPrimitive?.long
    private fun JsonObject.list(key: String): JsonArray = get(key)?.jsonArray ?: JsonArray(emptyList())
    private fun JsonObject.map(key: String): JsonObject = get(key)?.jsonObject ?: JsonObject(emptyMap())
    private val JsonElement.string get() = jsonPrimitive.content
    private val JsonElement.minor get() = jsonPrimitive.long
    private fun JsonElement.shares() = jsonArray.map { it.jsonArray[0].string to it.jsonArray[1].minor }
    private fun category(key: String): String = LedgerSeed::class.java.getField(key).get(null) as String

    @Test
    fun money() {
        val money = cases.map("money")
        money.list("format").map { it.jsonArray }.forEach { (minor, currency, sign, text) ->
            val style = mapOf("negative" to SignStyle.NEGATIVE_ONLY, "always" to SignStyle.ALWAYS, "none" to SignStyle.NONE).getValue(sign.string)
            assertEquals(text.string, MoneyFormatter.format(minor.minor, currency.string, style))
        }
        money.list("parse").map { it.jsonArray }.forEach { (text, currency, minor) ->
            assertEquals(text.string, if (minor is JsonNull) null else minor.minor, MoneyParser.parseOrNull(text.string, currency.string))
        }
        money.list("lineTotal").map { it.jsonArray }.forEach { (quantity, price, discount, total) ->
            assertEquals(total.minor, LineMath.lineTotal(quantity.jsonPrimitive.double, price.minor, if (discount is JsonNull) null else discount.minor))
        }
        money.list("allocate").map { it.jsonArray }.forEach { (total, weights, shares) ->
            assertEquals(shares.shares(), Allocation.largestRemainder(total.minor, weights.shares()))
        }
    }

    @Test
    fun scenarios() {
        cases.list("scenarios").map { it.jsonObject }.forEach { scenario ->
            try {
                Runner().run(scenario)
            } catch (e: Throwable) {
                throw AssertionError("Scenario “${scenario.text("name")}”: ${e.message}", e)
            }
        }
    }

    private inner class Runner {
        val ledger = LedgerFixture()
        val ids = mutableMapOf<String, String>()
        val methods = mutableMapOf<String, String>()

        fun run(scenario: JsonObject) {
            ledger.writer.records.saveSetting(SharedSetting.ZONE, zone.id)
            scenario.map("accounts").forEach { (name, value) ->
                val (type, currency, opening) = value.jsonArray
                val kind = PaymentSourceType.valueOf(type.string)
                ids[name] = ledger.writer.records.saveSource(
                    SourceDraft(uuid(), name, kind, currency.string, opening.minor, lastFour = "1234".takeIf { kind == PaymentSourceType.CREDIT_CARD }),
                )
            }
            scenario.list("steps").forEach { step(it.jsonObject) }
            check(scenario.map("expect"))
            scenario.list("then").forEach { step(it.jsonObject) }
            check(scenario.map("finally"))
        }

        private fun id(name: String) = ids.getValue(name)
        private fun create(step: JsonObject) = uuid().also { ids[step.text("as")] = it }
        private fun method(type: String) = methods.getOrPut(type) { ledger.method(type, PaymentMethodType.valueOf(type)) }
        private fun instant(text: String): Instant = LocalDateTime.parse(text).atZone(zone).toInstant()

        private fun step(step: JsonObject) {
            val refused = step.textOrNull("refused") ?: return apply(step)
            val error = runCatching { apply(step) }.exceptionOrNull()
            assertTrue("Expected a refusal containing “$refused”, got $error", error is LedgerError && error.message!!.contains(refused))
        }

        private fun apply(step: JsonObject) {
            val w = ledger.writer
            val at = step.textOrNull("at")?.let(::instant) ?: Instant.EPOCH
            val posting = if (step["pending"]?.jsonPrimitive?.boolean == true) Posting.pending(at) else Posting.posted(at)
            when (step.text("do")) {
                "purchase" -> {
                    val need = Classification(ExpenseFrequency.ONE_TIME, ExpensePredictability.PLANNED, ExpenseNecessity.valueOf(step.textOrNull("necessity") ?: "IMPORTANT"))
                    val split = step["split"]?.shares()?.map { category(it.first) to it.second }
                    w.postPurchase(
                        PurchaseDraft(
                            uuid(), create(step), uuid(), step.text("as"), LocalDateTime.parse(step.text("at")).toLocalDate(), step.number("amount"),
                            step.textOrNull("currency") ?: "INR", posting, id(step.text("on")), methodId = step.textOrNull("via")?.let(::method),
                            billedAmountMinor = step.numberOrNull("billed"), allocations = split, classification = need,
                            categoryIds = split?.map { it.first } ?: listOfNotNull(step.textOrNull("category")?.let(::category)),
                            isSubscription = step["subscription"]?.jsonPrimitive?.boolean, lines = step.list("items").map { ledger.item("Item", it.minor) },
                        ),
                    )
                }
                "cashback" -> w.recordCashback(CashbackDraft(create(step), uuid(), uuid(), step.number("amount"), id(step.text("on")), posting, step.textOrNull("for")?.let(::id)))
                "reverse" -> w.reverseCashback(ReversalDraft(create(step), uuid(), uuid(), id(step.text("of")), step.number("amount"), posting))
                "refund" -> w.recordRefund(RefundDraft(create(step), uuid(), uuid(), id(step.text("of")), step.number("amount"), id(step.text("on")), posting))
                "correct" -> w.correctPayment(CorrectionDraft(create(step), uuid(), uuid(), id(step.text("of")), step.number("to"), "Test", at))
                "split" -> w.splitCategories(id(step.text("of")), step.getValue("shares").shares().map { category(it.first) to it.second })
                "transfer" -> w.transfer(
                    TransferDraft(
                        create(step), uuid(), uuid(), id(step.text("from")), id(step.text("to")), step.number("sent"), step.number("received"), posting,
                        fee = step.numberOrNull("fee")?.let { FeeDraft(uuid(), uuid(), uuid(), it) },
                    ),
                )
                "pay" -> w.payCreditCard(CardPaymentDraft(create(step), uuid(), uuid(), id(step.text("from")), id(step.text("card")), step.number("amount"), posting))
                "standalone" -> w.recordStandalone(
                    StandaloneDraft(create(step), uuid(), TransactionType.valueOf(step.text("type")), id(step.text("on")), EntryDirection.valueOf(step.text("direction")), step.number("amount"), posting),
                )
                "equivalent" -> w.saveEquivalent(id(step.text("of")), step.text("currency"), step.number("amount"))
                "post" -> w.markPosted(id(step.text("of")), at)
                "archive" -> w.records.setExpenseArchived(expenseOf(step.text("of")), true)
                "budget" -> w.records.saveBudget(
                    BudgetDraft(create(step), step.text("as"), step.number("amount"), step.text("currency"), step.textOrNull("category")?.let(::category), zone.id, BudgetPeriod.MONTHLY, LocalDate.parse(step.text("start")), null),
                )
                else -> error("Unknown step $step")
            }
        }

        private fun expenseOf(name: String) = ledger.snapshot().eventById.getValue(id(name)).expenseId!!
        private fun month(text: String) = DateRange.monthOf(LocalDate.parse("$text-01"))

        private fun check(expected: JsonObject) {
            val engine = ledger.engine()
            expected.map("balances").forEach { (name, minor) -> assertEquals("balance of $name", minor.minor, engine.snapshot.balanceOf(id(name))) }
            expected.map("netCost").forEach { (name, minor) -> assertEquals("net cost of $name", minor.minor, engine.expenseSummary(expenseOf(name))!!.netCostMinor) }
            expected.map("months").forEach { (text, value) ->
                val total = engine.total(month(text))
                val actual = mapOf("net" to total.netMinor, "purchases" to total.purchasesMinor, "credits" to total.creditsMinor, "incomplete" to total.incompleteCount.toLong())
                value.jsonObject.forEach { (key, minor) -> assertEquals("$text $key", minor.minor, actual.getValue(key)) }
            }
            expected.map("activity").forEach { (text, count) -> assertEquals("activity in $text", count.minor.toInt(), engine.activity(month(text)).size) }
            expected.map("shares").forEach { (name, value) ->
                val shares = engine.snapshot.eventById.getValue(id(name)).allocations.associate { it.categoryId to it.amountMinor }
                assertEquals("shares of $name", value.jsonObject.map { (key, minor) -> category(key) to minor.minor }.toMap(), shares)
            }
            expected.list("budgets").map { it.jsonArray }.forEach { (name, date, spent) ->
                val budget = engine.snapshot.budgets.single { it.id == id(name.string) }
                assertEquals("budget ${name.string}", spent.minor, engine.budgetStatus(budget, LocalDate.parse(date.string)).spentMinor)
            }
            expected.list("filters").map { it.jsonArray }.forEach { (text, value, net) ->
                val f = value.jsonObject
                val filter = ActivityFilter(
                    f.textOrNull("quick")?.let { QuickFilter.valueOf(it.uppercase()) } ?: QuickFilter.ALL, f.list("categories").map { category(it.string) }.toSet(),
                    f.list("accounts").map { id(it.string) }.toSet(), f.list("methods").map { method(it.string) }.toSet(),
                )
                assertEquals("${text.string} $f", net.minor, engine.total(month(text.string), filter).netMinor)
            }
        }
    }
}
