package com.gajjartejas.expenses.ledger

import com.gajjartejas.expenses.TestLedger
import com.gajjartejas.expenses.core.model.AttachmentType
import com.gajjartejas.expenses.core.model.CategoryType
import com.gajjartejas.expenses.core.model.PaymentMethodType
import com.gajjartejas.expenses.core.model.RecordIcon
import com.gajjartejas.expenses.core.ui.LedgerIcons
import com.gajjartejas.expenses.feature.common.emojiIn
import com.gajjartejas.expenses.feature.common.isEmoji
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Icons that people give to categories, merchants, accounts, payment methods and items. */
class RecordIconTest {
    private val ledger = LedgerFixture()
    private val records = ledger.writer.records
    private fun picture() = uuid().let { DraftAttachment(it, "icon.png", "attachments/$it.png", "image/png", AttachmentType.IMAGE, 10, null, null) }

    @Test
    fun anIconStaysUntilSomeoneChangesIt() {
        val id = records.saveCategory(CategoryDraft(uuid(), "Tea", CategoryType.EXPENSE, icon = IconDraft("local_cafe")))
        fun icon() = ledger.snapshot().categoryById.getValue(id).icon
        assertEquals(RecordIcon("local_cafe"), icon())
        records.saveCategory(CategoryDraft(id, "Tea and coffee", CategoryType.EXPENSE)) // This form did not ask about the icon.
        assertEquals(RecordIcon("local_cafe"), icon())
        val own = picture()
        records.saveCategory(CategoryDraft(id, "Tea", CategoryType.EXPENSE, icon = IconDraft("local_cafe", picture = own)))
        assertEquals("The picture takes the place of the icon", RecordIcon(null, own.id), icon())
        assertEquals(own.fileName, ledger.snapshot().attachmentById.getValue(own.id).fileName)
        records.saveCategory(CategoryDraft(id, "Tea", CategoryType.EXPENSE, icon = IconDraft("\uD83C\uDF75")))
        assertEquals(RecordIcon("\uD83C\uDF75"), icon())
        records.saveCategory(CategoryDraft(id, "Tea", CategoryType.EXPENSE, icon = IconDraft()))
        assertTrue(icon().isEmpty)
    }

    @Test
    fun everyKindOfRecordKeepsItsIcon() {
        val logo = picture(); val card = picture()
        val merchant = records.savePlatform(PlatformDraft(uuid(), "Chroma", icon = IconDraft(picture = logo)))
        val method = records.saveMethod(MethodDraft(uuid(), "PhonePe", PaymentMethodType.UPI, IconDraft("qr_code")))
        val account = ledger.bank()
        val bank = ledger.snapshot().sourceById.getValue(account)
        records.saveSource(SourceDraft(bank.id, bank.name, bank.type, bank.currency, bank.openingBalanceMinor, icon = IconDraft(picture = card)))
        val s = ledger.snapshot()
        assertEquals(RecordIcon(attachmentId = logo.id), s.platformById.getValue(merchant).icon)
        assertEquals(RecordIcon("qr_code"), s.methodById.getValue(method).icon)
        assertEquals(RecordIcon(attachmentId = card.id), s.sourceById.getValue(account).icon)
    }

    @Test
    fun aPurchaseShowsItsMerchantOrElseItsCategory() {
        val bank = ledger.bank()
        ledger.purchase(bank, 100, ist(2026, 10, 2), title = "Lunch", categories = listOf(LedgerSeed.FOOD), platform = "Diner")
        fun row() = ledger.engine().let { engine -> engine.row(engine.snapshot.events.single { it.description == "Lunch" }) }
        assertEquals("restaurant", row().icon?.name)
        val diner = ledger.snapshot().platforms.single { it.name == "Diner" }
        records.savePlatform(PlatformDraft(diner.id, diner.name, icon = IconDraft("lunch_dining")))
        assertEquals("lunch_dining", row().icon?.name)
        records.saveItem(ItemDraft(uuid(), "Soup", category = com.gajjartejas.expenses.core.model.ItemCategoryType.OTHER, catalogCategoryIds = listOf(LedgerSeed.FOOD), classification = NEED))
        val soup = ledger.snapshot().let { s -> s.items.single { it.name == "Soup" } to s }
        assertEquals("restaurant", soup.second.iconOf(soup.first)?.name)
    }

    @Test
    fun emojiAreToldFromWords() {
        for (emoji in listOf("\uD83C\uDF55", "\u2615", "\u2764\uFE0F", "\uD83C\uDDEE\uD83C\uDDF3", "\u20B9")) assertTrue(emoji, isEmoji(emoji))
        for (word in listOf("coffee", "", "7", "local_cafe", "\u091A\u093E\u092F", "a\uD83C\uDF55")) assertFalse(word, isEmoji(word))
        assertEquals("\uD83C\uDF55", emojiIn("pizza \uD83C\uDF55\u2615"))
        assertNull(emojiIn("pizza"))
    }

    @Test
    fun theWebAppHasTheSameIcons() {
        val shared = Json.parseToJsonElement(File(TestLedger.migrationsDir, "../shared/icons.json").readText()).jsonArray.map { group ->
            group.jsonObject.getValue("group").jsonPrimitive.content to group.jsonObject.getValue("icons").jsonArray.map { icon -> icon.jsonArray.map { it.jsonPrimitive.content } }
        }
        assertEquals(shared, LedgerIcons.groups.map { (name, icons) -> name to icons.map { listOf(it.name, it.label, it.words) } })
        for (category in LedgerFixture().snapshot().categories) assertTrue(category.name, LedgerIcons.named(category.icon.name) != null)
    }
}
