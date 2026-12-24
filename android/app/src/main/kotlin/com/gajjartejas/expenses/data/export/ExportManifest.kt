package com.gajjartejas.expenses.data.export

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** What manifest.json says about an export. The web app writes the same: see web/src/export/export.ts. */
@Serializable
data class ExportManifest(
    val format: String,
    val version: Int,
    /** “android” or “web”. */
    val madeBy: String,
    val createdAt: String,
    /** The version of the database layout. */
    val ledgerVersion: Int,
    /** Null when the export holds everything. Only then can it be restored. */
    val period: Period?,
    val timeZone: String,
    val currency: String,
    val transactions: Int,
    val database: Packed,
    val documentsIncluded: Boolean,
    val documents: List<Document>,
    /** Documents whose file was not on the device that made the export. */
    val missingFiles: List<String>,
) {
    @Serializable
    data class Period(val from: String, val to: String)

    @Serializable
    data class Packed(val path: String, val size: Long, val sha256: String)

    @Serializable
    data class Document(val id: String, val path: String, val size: Long, val sha256: String)

    fun write(): String = json.encodeToString(serializer(), this)

    companion object {
        const val FORMAT = "expenses-export"
        const val VERSION = 1
        const val FILE = "manifest.json"
        const val DATABASE = "ledger.db"
        private val json = Json { ignoreUnknownKeys = true; prettyPrint = true; prettyPrintIndent = " " }

        fun read(text: String): ExportManifest = json.decodeFromString(serializer(), text)
    }
}

/** Why an export or restore did not work, in words for the user. */
class ExportError(message: String, cause: Throwable? = null) : Exception(message, cause)

/** Part of a long job that is done. Throwing from it stops the job. */
fun interface Progress {
    fun at(done: Long, of: Long)
}
