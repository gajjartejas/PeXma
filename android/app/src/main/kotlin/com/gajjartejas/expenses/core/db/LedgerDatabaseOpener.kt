package com.gajjartejas.expenses.core.db

import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.android.AndroidSqliteDriver

/**
 * Opens the ledger database in app-private storage.
 *
 * Foreign keys are enabled on every connection. A new database (user_version 0) runs every migration in order, an
 * older one runs those after its version, and the latest version opens directly. The open helper wraps the upgrade in one transaction and
 * sets user_version on commit, so the scripts' own BEGIN/COMMIT and version pragmas are skipped here.
 * Any failing statement rolls the whole upgrade back and leaves the version unchanged.
 */
object LedgerDatabaseOpener {
    const val DATABASE_NAME = "ledger.db"

    fun openHelper(context: Context, name: String? = DATABASE_NAME): SupportSQLiteOpenHelper {
        val scripts = AssetScripts(context)
        val configuration = SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(name)
            .callback(LedgerOpenCallback(scripts::load))
            .build()
        return FrameworkSQLiteOpenHelperFactory().create(configuration)
    }

    fun driver(context: Context, name: String? = DATABASE_NAME): SqlDriver = AndroidSqliteDriver(openHelper(context, name))

    private class AssetScripts(private val context: Context) {
        fun load(fileName: String): String = context.assets.open("migrations/$fileName").bufferedReader().use { it.readText() }
    }
}

class LedgerOpenCallback(private val loadScript: (String) -> String) :
    SupportSQLiteOpenHelper.Callback(LedgerMigrations.LATEST_VERSION) {

    override fun onConfigure(db: SupportSQLiteDatabase) {
        db.setForeignKeyConstraintsEnabled(true)
        db.enableWriteAheadLogging()
        db.setMaxSqlCacheSize(100) // The most Android allows. A long sync goes round more statements than the usual 25.
    }

    override fun onCreate(db: SupportSQLiteDatabase) = apply(db, 1..LedgerMigrations.LATEST_VERSION)

    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = apply(db, (oldVersion + 1)..newVersion)

    override fun onDowngrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {
        throw IllegalStateException("Ledger database version $oldVersion is newer than this app supports ($newVersion)")
    }

    private fun apply(db: SupportSQLiteDatabase, versions: IntRange) {
        for (version in versions) {
            LedgerMigrations.bodyStatements(loadScript(LedgerMigrations.fileName(version))).forEach(db::execSQL)
        }
    }
}
