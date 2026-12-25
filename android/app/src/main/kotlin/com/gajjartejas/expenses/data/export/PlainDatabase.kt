package com.gajjartejas.expenses.data.export

import android.database.sqlite.SQLiteDatabase
import java.io.Closeable
import java.io.File

/** A copy of the ledger, opened without the app's own rules: no foreign keys and no journal of changes to keep. */
interface PlainDatabase : Closeable {
    fun execute(sql: String, vararg values: String)

    /** The first column of every row. */
    fun column(sql: String): List<String?>

    fun interface Opener { fun open(file: File): PlainDatabase }
}

/** With [keepJournal] the file can be one that the app has open too: its way of saving changes stays as it is. */
class AndroidPlainDatabase(file: File, keepJournal: Boolean = false) : PlainDatabase {
    private val db = SQLiteDatabase.openDatabase(
        file.path, null,
        SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.NO_LOCALIZED_COLLATORS or (if (keepJournal) SQLiteDatabase.ENABLE_WRITE_AHEAD_LOGGING else 0),
    )

    override fun execute(sql: String, vararg values: String) = db.execSQL(sql, values)

    override fun column(sql: String): List<String?> = db.rawQuery(sql, null).use { rows ->
        buildList { while (rows.moveToNext()) add(rows.getString(0)) }
    }

    override fun close() = db.close()
}
