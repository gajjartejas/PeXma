import * as M from '../db/model.js';
import type { ItemDraft } from '../ledger/core.js';
import { formatQuantity } from '../money.js';
import type { Engine } from '../reporting/engine.js';
import { type Html, html } from '../views/html.js';
import * as ui from '../views/ui.js';
import type { Fields } from '../web/fields.js';
import { categoryOptions, classificationFields, classificationValues, readClassification } from './common.js';

/** Fields that describe an item, used by the catalog and while adding an expense. A prefix keeps several apart. */
export function itemFields(v: Fields, engine: Engine, prefix = ''): Html {
  const name = (field: string): string => prefix + field;
  const units: ui.Option[] = [['', 'No unit'], ...ui.optionsOf(M.UNIT)];
  return html`${ui.field(v, name('name'), 'Item name', { required: true })}
${ui.pair(ui.select(v, name('type'), 'Type', ui.optionsOf(M.ITEM_TYPE)), ui.select(v, name('category'), 'Catalog category', categoryOptions(engine)))}
<details class="more"><summary>Brand, classification and measurements</summary><div class="stack fields">
${ui.field(v, name('company'), 'Brand (optional)')}${classificationFields(v, true, prefix)}
${ui.pair(ui.field(v, name('weight'), 'Weight', { extra: { inputmode: 'decimal' } }), ui.select(v, name('weightUnit'), 'Weight unit', units))}
${ui.pair(ui.field(v, name('size'), 'Size', { extra: { inputmode: 'decimal' } }), ui.select(v, name('sizeUnit'), 'Size unit', units))}
${ui.field(v, name('validUntil'), 'Valid until (optional)', { type: 'date', hint: 'Warranty or subscription end' })}
${ui.field(v, name('about'), 'Notes (optional)', { rows: 2 })}</div></details>`;
}

export const itemValues = (item: M.Item | null, prefix = ''): Record<string, string> => {
  const values = {
    name: item?.name ?? '',
    type: item?.category ?? 'PHYSICAL',
    category: item?.categoryIds[0] ?? '',
    company: item?.company ?? '',
    weight: item?.weight == null ? '' : formatQuantity(item.weight),
    weightUnit: item?.weight_unit ?? '',
    size: item?.size == null ? '' : formatQuantity(item.size),
    sizeUnit: item?.size_unit ?? '',
    validUntil: item?.valid_until?.slice(0, 10) ?? '',
    about: item?.description ?? '',
  };
  return {
    ...Object.fromEntries(Object.entries(values).map(([name, value]) => [prefix + name, value])),
    ...classificationValues(item ?? { necessity: 'IMPORTANT', predictability: 'PLANNED', frequency: 'ONE_TIME' }, prefix),
  };
};

/** Categories beyond the first are kept when an item is edited, because the form shows only one. */
export function readItem(fields: Fields, id: string, prefix = '', others: readonly string[] = []): ItemDraft {
  const name = (field: string): string => prefix + field;
  const category = fields.optional(name('category'));
  return {
    id,
    name: fields.required(name('name'), 'Enter an item name'),
    company: fields.optional(name('company')),
    category: fields.choice(name('type'), M.ITEM_TYPE),
    catalogCategoryIds: [...new Set([...(category === null ? [] : [category]), ...others])],
    classification: readClassification(fields, prefix) ?? fields.fail(name('necessity'), 'Choose an option'),
    weight: fields.optionalPositive(name('weight'), 'Enter a weight above zero'),
    weightUnit: fields.optionalChoice(name('weightUnit'), M.UNIT),
    size: fields.optionalPositive(name('size'), 'Enter a size above zero'),
    sizeUnit: fields.optionalChoice(name('sizeUnit'), M.UNIT),
    description: fields.optional(name('about')),
    validUntil: fields.optionalDate(name('validUntil')),
    attachments: [],
  };
}
