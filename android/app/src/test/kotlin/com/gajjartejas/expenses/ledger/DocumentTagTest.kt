package com.gajjartejas.expenses.ledger

import com.gajjartejas.expenses.TestLedger
import com.gajjartejas.expenses.core.model.AttachmentOwner
import com.gajjartejas.expenses.core.model.AttachmentType
import com.gajjartejas.expenses.core.model.DocumentTag
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** What a document is, such as an invoice or a photo of the product. */
class DocumentTagTest {
    private val ledger = LedgerFixture()
    private val records = ledger.writer.records

    private fun file(name: String) = uuid().let { DraftAttachment(it, name, "attachments/$it.pdf", "application/pdf", AttachmentType.PDF, 10, null, null) }

    @Test
    fun aDocumentIsTaggedFromItsNameAndCanBeChanged() {
        val bank = AttachmentOwner(AttachmentOwner.Kind.SOURCE, ledger.bank())
        val statement = file("HDFC statement.pdf")
        records.attach(bank, statement)
        fun tag() = ledger.snapshot().attachmentById.getValue(statement.id).tag
        assertEquals(DocumentTag.STATEMENT, tag())
        records.tagAttachment(statement.id, DocumentTag.OTHER)
        assertEquals(DocumentTag.OTHER, tag())
        assertEquals("Other document", ledger.snapshot().attachmentById.getValue(statement.id).label)
        records.tagAttachment(statement.id, null)
        assertNull(tag())
        assertEquals("The type of the file stands in", "PDF", ledger.snapshot().attachmentById.getValue(statement.id).label)
    }

    @Test
    fun namesAreReadAsInTheWebApp() {
        Json.parseToJsonElement(File(TestLedger.migrationsDir, "../shared/document-names.json").readText()).jsonArray.map { it.jsonArray }.forEach { (name, tag) ->
            assertEquals(name.toString(), tag.jsonPrimitive.contentOrNull, DocumentTag.guess(name.jsonPrimitive.content)?.name)
        }
        assertNull("A tag that only a newer version knows", DocumentTag.of("HOLOGRAM"))
    }
}
