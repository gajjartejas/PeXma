import type { Sql } from '../db/sql.js';

/** The same fixed IDs as LedgerSeed.kt, so both apps share one set of defaults. */
export const UNKNOWN_METHOD_ID = 'cbd212ad-cba6-4582-a4e1-f2564f778248';
export const OLDEST = '1970-01-01T00:00:00.000Z';
export const SETTING = { currency: 'reporting_currency', zone: 'reporting_zone' } as const;

export const CATEGORY = {
  FOOD: '5eb4d38b-a5d3-4cd6-b31a-aaf49cf6a681',
  GROCERIES: '353e074e-e181-4a2b-b1b6-bf1d46edcb4e',
  RESTAURANTS: '62a811d8-1a27-4049-9fc4-877c8529908c',
  SNACKS: '4a510f30-5bbc-47c9-b185-e0cd462004a1',
  SHOPPING: 'ed7ea955-e79b-4f98-8b81-0117d26cc0ab',
  ELECTRONICS: '30dddbf9-b430-4981-9720-a2fddcf3989c',
  CLOTHING: '11e8b29b-d084-4304-9a58-31cca2b9236e',
  HOUSEHOLD: '9e415751-1adc-4ad9-97b9-59d43567f3a7',
  DIGITAL: 'b2bacac1-88ad-4456-ad5d-202f89e111d2',
  DOMAINS: '78ae8208-bf43-44a7-90f7-2e6281680674',
  HOSTING: 'dfac3a7f-f0a9-416e-9795-265a9564324e',
  SOFTWARE: '0c18f89a-4f9f-4134-924e-0ec9bc252758',
  OTT: '0b002d31-14f4-44b3-9a8a-cc8899021b31',
  TRANSPORTATION: 'a21e95e5-f6c6-4300-890a-3e9d603959d2',
  FUEL: 'a33d01ef-c5ad-4b9a-b291-35261dbf5e7b',
  MAINTENANCE: '63484169-9574-41a0-af88-651b9526d3bd',
  VEHICLE_INSURANCE: '4a9fd174-4a3a-4eae-a4ac-47680f69f578',
  BILLS: '94d50ddd-ca6a-4779-92f3-07cd2f70a800',
  HEALTH: '8e45e5ff-c783-4139-910b-9a2f8fa5c227',
  ENTERTAINMENT: '32e42548-f183-49a1-8e99-ae8511005a57',
  INCOME: '4c69360f-710e-42c8-adf6-ec8f3e65851f',
  INTEREST: '2138a456-26de-4fce-b09d-f8e23f3da2dc',
} as const;

type Seed = readonly [id: string, name: string, parent: string | null, type: 'EXPENSE' | 'INCOME', icon: string];

const categories: readonly Seed[] = [
  [CATEGORY.FOOD, 'Food', null, 'EXPENSE', 'restaurant'],
  [CATEGORY.GROCERIES, 'Groceries', CATEGORY.FOOD, 'EXPENSE', 'shopping_basket'],
  [CATEGORY.RESTAURANTS, 'Restaurants', CATEGORY.FOOD, 'EXPENSE', 'restaurant'],
  [CATEGORY.SNACKS, 'Snacks', CATEGORY.FOOD, 'EXPENSE', 'cookie'],
  [CATEGORY.SHOPPING, 'Shopping', null, 'EXPENSE', 'shopping_bag'],
  [CATEGORY.ELECTRONICS, 'Electronics', CATEGORY.SHOPPING, 'EXPENSE', 'devices'],
  [CATEGORY.CLOTHING, 'Clothing', CATEGORY.SHOPPING, 'EXPENSE', 'checkroom'],
  [CATEGORY.HOUSEHOLD, 'Household', CATEGORY.SHOPPING, 'EXPENSE', 'home'],
  [CATEGORY.DIGITAL, 'Digital', null, 'EXPENSE', 'cloud'],
  [CATEGORY.DOMAINS, 'Domains', CATEGORY.DIGITAL, 'EXPENSE', 'language'],
  [CATEGORY.HOSTING, 'Hosting', CATEGORY.DIGITAL, 'EXPENSE', 'dns'],
  [CATEGORY.SOFTWARE, 'Software', CATEGORY.DIGITAL, 'EXPENSE', 'apps'],
  [CATEGORY.OTT, 'OTT', CATEGORY.DIGITAL, 'EXPENSE', 'movie'],
  [CATEGORY.TRANSPORTATION, 'Transportation', null, 'EXPENSE', 'directions_car'],
  [CATEGORY.FUEL, 'Fuel', CATEGORY.TRANSPORTATION, 'EXPENSE', 'local_gas_station'],
  [CATEGORY.MAINTENANCE, 'Maintenance', CATEGORY.TRANSPORTATION, 'EXPENSE', 'build'],
  [CATEGORY.VEHICLE_INSURANCE, 'Insurance', CATEGORY.TRANSPORTATION, 'EXPENSE', 'verified_user'],
  [CATEGORY.BILLS, 'Bills & utilities', null, 'EXPENSE', 'receipt'],
  [CATEGORY.HEALTH, 'Health', null, 'EXPENSE', 'favorite'],
  [CATEGORY.ENTERTAINMENT, 'Entertainment', null, 'EXPENSE', 'theaters'],
  [CATEGORY.INCOME, 'Income', null, 'INCOME', 'payments'],
  [CATEGORY.INTEREST, 'Interest', CATEGORY.INCOME, 'INCOME', 'percent'],
];

/** Adds the default records. Untouched defaults keep the oldest change time, so they never replace a saved change. */
export function ensureDefaults(sql: Sql, at: string, zone: string): void {
  sql.write(() => {
    const times = { created_at: at, updated_at: at, archived_at: null };
    sql.insert('payment_method', { id: UNKNOWN_METHOD_ID, name: 'Unknown', type: 'UNKNOWN', ...times }, 'OR IGNORE');
    for (const [id, name, parent_id, type, icon] of categories) {
      sql.insert('category', { id, name, parent_id, type, icon, color: null, description: null, ...times }, 'OR IGNORE');
    }
    sql.insert('app_setting', { key: SETTING.currency, value: 'INR', updated_at: OLDEST }, 'OR IGNORE');
    sql.insert('app_setting', { key: SETTING.zone, value: zone, updated_at: OLDEST }, 'OR IGNORE');
    for (const [id] of categories) {
      sql.run(
        `UPDATE sync_change SET changed_at = ? WHERE kind = 'category' AND record_id = ?
         AND EXISTS (SELECT 1 FROM category WHERE id = record_id AND created_at = updated_at)`,
        OLDEST,
        id,
      );
    }
    sql.run(
      `UPDATE sync_change SET changed_at = ? WHERE kind = 'payment_method' AND record_id = ?
       AND EXISTS (SELECT 1 FROM payment_method WHERE id = record_id AND created_at = updated_at)`,
      OLDEST,
      UNKNOWN_METHOD_ID,
    );
    sql.run(
      `UPDATE sync_change SET changed_at = ? WHERE kind = 'setting'
       AND EXISTS (SELECT 1 FROM app_setting WHERE key = record_id AND updated_at = ?)`,
      OLDEST,
      OLDEST,
    );
  });
}
