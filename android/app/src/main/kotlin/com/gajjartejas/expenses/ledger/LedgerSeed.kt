package com.gajjartejas.expenses.ledger

import com.gajjartejas.expenses.core.model.CategoryType
import com.gajjartejas.expenses.core.model.PaymentMethodType
import com.gajjartejas.expenses.db.LedgerDb
import java.time.ZoneId

/** Keys in app_setting. */
object SharedSetting {
    const val CURRENCY = "reporting_currency"
    const val ZONE = "reporting_zone"
}

/** Reference rows every ledger needs. Inserted with fixed IDs, so running it again changes nothing. */
object LedgerSeed {
    /** The method recorded on a bank-funded entry when the user does not know how it was paid. */
    const val UNKNOWN_METHOD_ID = "cbd212ad-cba6-4582-a4e1-f2564f778248"

    const val FOOD = "5eb4d38b-a5d3-4cd6-b31a-aaf49cf6a681"
    const val GROCERIES = "353e074e-e181-4a2b-b1b6-bf1d46edcb4e"
    const val RESTAURANTS = "62a811d8-1a27-4049-9fc4-877c8529908c"
    const val SNACKS = "4a510f30-5bbc-47c9-b185-e0cd462004a1"
    const val SHOPPING = "ed7ea955-e79b-4f98-8b81-0117d26cc0ab"
    const val ELECTRONICS = "30dddbf9-b430-4981-9720-a2fddcf3989c"
    const val CLOTHING = "11e8b29b-d084-4304-9a58-31cca2b9236e"
    const val HOUSEHOLD = "9e415751-1adc-4ad9-97b9-59d43567f3a7"
    const val DIGITAL = "b2bacac1-88ad-4456-ad5d-202f89e111d2"
    const val DOMAINS = "78ae8208-bf43-44a7-90f7-2e6281680674"
    const val HOSTING = "dfac3a7f-f0a9-416e-9795-265a9564324e"
    const val SOFTWARE = "0c18f89a-4f9f-4134-924e-0ec9bc252758"
    const val OTT = "0b002d31-14f4-44b3-9a8a-cc8899021b31"
    const val TRANSPORTATION = "a21e95e5-f6c6-4300-890a-3e9d603959d2"
    const val FUEL = "a33d01ef-c5ad-4b9a-b291-35261dbf5e7b"
    const val MAINTENANCE = "63484169-9574-41a0-af88-651b9526d3bd"
    const val VEHICLE_INSURANCE = "4a9fd174-4a3a-4eae-a4ac-47680f69f578"
    const val BILLS = "94d50ddd-ca6a-4779-92f3-07cd2f70a800"
    const val HEALTH = "8e45e5ff-c783-4139-910b-9a2f8fa5c227"
    const val ENTERTAINMENT = "32e42548-f183-49a1-8e99-ae8511005a57"
    const val INCOME = "4c69360f-710e-42c8-adf6-ec8f3e65851f"
    const val INTEREST = "2138a456-26de-4fce-b09d-f8e23f3da2dc"

    private data class Seed(val id: String, val name: String, val parent: String?, val type: CategoryType, val icon: String)

    private val categories = listOf(
        Seed(FOOD, "Food", null, CategoryType.EXPENSE, "restaurant"),
        Seed(GROCERIES, "Groceries", FOOD, CategoryType.EXPENSE, "shopping_basket"),
        Seed(RESTAURANTS, "Restaurants", FOOD, CategoryType.EXPENSE, "restaurant"),
        Seed(SNACKS, "Snacks", FOOD, CategoryType.EXPENSE, "cookie"),
        Seed(SHOPPING, "Shopping", null, CategoryType.EXPENSE, "shopping_bag"),
        Seed(ELECTRONICS, "Electronics", SHOPPING, CategoryType.EXPENSE, "devices"),
        Seed(CLOTHING, "Clothing", SHOPPING, CategoryType.EXPENSE, "checkroom"),
        Seed(HOUSEHOLD, "Household", SHOPPING, CategoryType.EXPENSE, "home"),
        Seed(DIGITAL, "Digital", null, CategoryType.EXPENSE, "cloud"),
        Seed(DOMAINS, "Domains", DIGITAL, CategoryType.EXPENSE, "language"),
        Seed(HOSTING, "Hosting", DIGITAL, CategoryType.EXPENSE, "dns"),
        Seed(SOFTWARE, "Software", DIGITAL, CategoryType.EXPENSE, "apps"),
        Seed(OTT, "OTT", DIGITAL, CategoryType.EXPENSE, "movie"),
        Seed(TRANSPORTATION, "Transportation", null, CategoryType.EXPENSE, "directions_car"),
        Seed(FUEL, "Fuel", TRANSPORTATION, CategoryType.EXPENSE, "local_gas_station"),
        Seed(MAINTENANCE, "Maintenance", TRANSPORTATION, CategoryType.EXPENSE, "build"),
        Seed(VEHICLE_INSURANCE, "Insurance", TRANSPORTATION, CategoryType.EXPENSE, "verified_user"),
        Seed(BILLS, "Bills & utilities", null, CategoryType.EXPENSE, "receipt"),
        Seed(HEALTH, "Health", null, CategoryType.EXPENSE, "favorite"),
        Seed(ENTERTAINMENT, "Entertainment", null, CategoryType.EXPENSE, "theaters"),
        Seed(INCOME, "Income", null, CategoryType.INCOME, "payments"),
        Seed(INTEREST, "Interest", INCOME, CategoryType.INCOME, "percent"),
    )

    /** Older than any real change, so an untouched default never replaces what another device has saved. */
    const val OLDEST = "1970-01-01T00:00:00.000Z"

    fun ensure(db: LedgerDb, now: String) {
        db.accountsQueries.insertMethodIfAbsent(UNKNOWN_METHOD_ID, "Unknown", PaymentMethodType.UNKNOWN.name, now, now)
        categories.forEach {
            db.catalogQueries.insertCategoryIfAbsent(it.id, it.name, it.parent, it.type.name, it.icon, null, null, now, now)
        }
        db.syncQueries.insertSettingIfAbsent(SharedSetting.CURRENCY, "INR", OLDEST)
        db.syncQueries.insertSettingIfAbsent(SharedSetting.ZONE, ZoneId.systemDefault().id, OLDEST)

        // Rows nobody has edited keep the oldest change time.
        val seeded = categories.map { it.id }.toSet()
        db.catalogQueries.allCategories().executeAsList().filter { it.id in seeded && it.created_at == it.updated_at }
            .forEach { db.syncQueries.setChangeTime(OLDEST, "category", it.id) }
        db.accountsQueries.methodById(UNKNOWN_METHOD_ID).executeAsOneOrNull()?.takeIf { it.created_at == it.updated_at }
            ?.let { db.syncQueries.setChangeTime(OLDEST, "payment_method", it.id) }
        db.syncQueries.allSettings().executeAsList().filter { it.updated_at == OLDEST }
            .forEach { db.syncQueries.setChangeTime(OLDEST, "setting", it.key) }
    }
}
