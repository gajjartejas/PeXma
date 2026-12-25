import type { Router } from 'express';
import * as M from '../db/model.js';
import { newId } from '../ledger/core.js';
import type { PurchaseDraft, PurchaseLine } from '../ledger/writer.js';
import { lineTotal, parseMoney, toInput } from '../money.js';
import type { Engine } from '../reporting/engine.js';
import { type Html, html } from '../views/html.js';
import { form, page } from '../views/layout.js';
import * as ui from '../views/ui.js';
import { Fields } from '../web/fields.js';
import { query, type Web } from '../web/http.js';
import { withFiles } from '../web/uploads.js';
import {
  accountOptions,
  byName,
  categoryOptions,
  classificationFields,
  classificationValues,
  formError,
  merchantFields,
  methodOptions,
  NO_ACCOUNT,
  plural,
  postingFields,
  postingValues,
  readClassification,
  readMerchant,
  readPosting,
  readYesNo,
  yesNo,
  yesNoValue,
} from './common.js';
import { itemFields, itemValues, readItem } from './items.js';

/** Item rows are named by a generated ID, which also becomes the ID of a new item. */
const lineIds = (v: Fields): readonly string[] => v.all('line').filter((id) => /^[0-9a-f-]{36}$/.test(id));

/** What the filled-in rows add up to, or null while an amount cannot be read. */
function itemsTotal(v: Fields, currency: string): number | null {
  let sum = 0;
  for (const id of lineIds(v)) {
    const price = parseMoney(v.text(`${id}-price`), currency, { allowZero: true });
    const discount =
      v.text(`${id}-discount`) === ''
        ? { ok: true as const, minor: 0 }
        : parseMoney(v.text(`${id}-discount`), currency, { allowZero: true });
    const total = price.ok && discount.ok ? lineTotal(Number(v.text(`${id}-quantity`)), price.minor, discount.minor) : null;
    if (total === null || !Number.isFinite(total)) return null;
    sum += total;
  }
  return sum;
}

function lineCard(v: Fields, engine: Engine, id: string, index: number, currency: string): Html {
  const name = (field: string): string => `${id}-${field}`;
  const catalog = byName(engine.data.items.filter((item) => item.archived_at === null || item.id === v.text(name('item'))));
  return html`<div class="item">${ui.hidden('line', id)}
${ui.select(v, name('item'), `Item ${index + 1}`, [['', 'New item'], ...catalog.map((item): ui.Option => [item.id, item.company ? `${item.name} · ${item.company}` : item.name])], { redraw: true })}
${v.text(name('item')) === '' && itemFields(v, engine, `${id}-`)}
${ui.pair(
  ui.field(v, name('quantity'), 'Quantity', { required: true, redraw: true, extra: { inputmode: 'decimal' } }),
  ui.field(v, name('price'), 'Unit price', { currency, required: true, redraw: true }),
  ui.field(v, name('discount'), 'Discount', { currency, redraw: true }),
)}<div class="foot">${ui.redrawButton(`remove:${id}`, 'Remove item', 'trash')}</div></div>`;
}

function itemsSection(v: Fields, engine: Engine, currency: string): Html {
  const ids = lineIds(v);
  const total = itemsTotal(v, currency);
  const amount = parseMoney(v.text('amount'), currency);
  const matches = total !== null && amount.ok && total === amount.minor;
  return html`${ui.section('Items (optional)', ids.length > 0 && plural(ids.length, 'item'))}
${ids.map((id, index) => lineCard(v, engine, id, index, currency))}
<div class="between">${ui.redrawButton('add-item', 'Add item', 'add')}${
    ids.length > 0 &&
    html`<output>${total === null ? 'Fill in the prices' : html`Items total <b class="${matches ? 'credit' : 'negative'}">${ui.money(total, currency)}</b>${matches ? ' · matches the amount' : ' · must equal the amount'}`}</output>`
  }</div>`;
}

const addItem = (v: Fields, id: string): Fields =>
  v.with({
    line: [...lineIds(v), id],
    [`${id}-item`]: '',
    [`${id}-quantity`]: '1',
    ...itemValues(null, `${id}-`),
    [`${id}-category`]: v.text('category'),
  });

export function purchaseRoutes(web: Web, router: Router): void {
  const { context } = web;

  web.form<{ readonly engine: Engine; readonly recurring: M.RecurringRow | null }>(router, '/expenses/new', {
    load: (req) => {
      const engine = context.engine();
      return { engine, recurring: engine.data.recurring.find((row) => row.id === query(req, 'recurring')) ?? null };
    },
    initial: ({ engine, recurring }, req) => {
      const { data } = engine;
      const template = recurring && data.expense.get(recurring.expense_id);
      let last: M.Tx | undefined;
      for (const event of data.events) if (event.type === 'PURCHASE' && event.created_at > (last?.created_at ?? '')) last = event;
      const usual = last?.entries[0]?.payment_source_id;
      const accounts = accountOptions(engine).map(([id]) => id);
      const wanted =
        [query(req, 'account'), recurring?.payment_source_id, usual].find((id) => id && accounts.includes(id)) ??
        accounts[0] ??
        '';
      const today = req.res ? web.view(req, req.res).today : '';
      return Fields.from({
        id: newId(),
        transactionId: newId(),
        ...postingValues({ today: recurring && recurring.next_due_date < today ? recurring.next_due_date : today }),
        title: template?.title,
        amount: recurring && toInput(recurring.expected_amount_minor, recurring.currency),
        currency: recurring?.currency ?? data.source.get(wanted)?.currency ?? engine.currency,
        sourceId: wanted,
        platformId: template?.platform_id,
        category: template?.categoryIds[0],
        subscription: yesNoValue(template?.is_subscription ?? null),
        ...classificationValues(template ?? null),
      });
    },
    redraw: (_model, v, action) => {
      if (action === 'add-item') return addItem(v, newId());
      if (action.startsWith('remove:')) return v.with({ line: lineIds(v).filter((id) => id !== action.slice(7)) });
      return v;
    },
    render: (view, { engine, recurring }, v) => {
      const accounts = accountOptions(engine);
      const currency = v.text('currency');
      const source = engine.data.source.get(v.text('sourceId'));
      const foreign = source !== undefined && source.currency !== currency;
      return page(view, {
        title: recurring ? 'Record payment' : 'Add expense',
        context: recurring
          ? 'This posts the actual payment. The schedule then moves to its next date.'
          : 'What you paid, from which account.',
        back: recurring ? `/recurring/${recurring.id}` : '/',
        body:
          accounts.length === 0
            ? NO_ACCOUNT
            : form(
                view,
                `/expenses/new${recurring ? `?recurring=${recurring.id}` : ''}`,
                html`${ui.hidden('id', v.text('id'))}${ui.hidden('transactionId', v.text('transactionId'))}${formError(v)}
${ui.field(v, 'title', 'Title', { hint: 'Leave empty to use the merchant’s name' })}
${ui.pair(ui.field(v, 'amount', 'Amount', { currency, required: true, redraw: true }), ui.select(v, 'currency', 'Currency', ui.currencyOptions(currency), { redraw: true }))}
${ui.pair(ui.select(v, 'sourceId', 'Account', accounts, { redraw: true }), ui.select(v, 'methodId', 'Paid via', methodOptions(engine)))}
${foreign && ui.field(v, 'billed', `Billed to ${source.name}`, { currency: source.currency, required: true, hint: `What the account was charged in ${source.currency}` })}
${postingFields(v)}
${merchantFields(v, engine)}
${ui.select(v, 'category', 'Category', categoryOptions(engine), { hint: 'You can split the amount between categories after saving' })}
${classificationFields(v)}${yesNo(v, 'subscription', 'Subscription')}
${ui.field(v, 'description', 'Description (optional)', { rows: 2 })}
${itemsSection(v, engine, currency)}
${ui.section('Documents (optional)')}${filesField()}${tagField(v)}
${ui.actions(ui.submit(recurring ? 'Record payment' : 'Save expense'))}`,
                { files: true },
              ),
      });
    },
    save: async ({ engine, recurring }, fields, _req, uploads) => {
      const currency = fields.text('currency');
      const source = engine.data.source.get(fields.text('sourceId')) ?? fields.fail('sourceId', 'Choose an account');
      const lines = lineIds(fields).map((id): PurchaseLine => {
        const existing = fields.optional(`${id}-item`);
        return {
          itemId: existing ?? id,
          newItem: existing === null ? readItem(fields, id, `${id}-`) : null,
          quantity: fields.positive(`${id}-quantity`, 'Enter a quantity above zero'),
          unitPrice: fields.money(`${id}-price`, currency, { allowZero: true }),
          discount: fields.optionalMoney(`${id}-discount`, currency),
          notes: null,
        };
      });
      const category = fields.optional('category');
      const expenseId = fields.id();
      await withFiles(
        context,
        uploads,
        (attachments) => {
          const known = context.engine().data.expense.has(expenseId);
          const merchant = readMerchant(fields);
          const merchantName = merchant.newPlatform?.name ?? engine.data.platform.get(merchant.platformId ?? '')?.name;
          const draft: PurchaseDraft = {
            expenseId,
            transactionId: fields.id('transactionId'),
            title: fields.optional('title') ?? merchantName ?? fields.fail('title', 'Enter a title or choose a merchant'),
            date: fields.date('date'),
            amount: fields.money('amount', currency),
            currency,
            posting: readPosting(fields, engine),
            sourceId: source.id,
            methodId: fields.optional('methodId'),
            billed: source.currency === currency ? null : fields.money('billed', source.currency),
            ...merchant,
            description: fields.optional('description'),
            categoryIds: category === null ? [] : [category],
            split: null,
            classification: readClassification(fields),
            isSubscription: readYesNo(fields, 'subscription'),
            lines,
            attachments,
          };
          context.sql.write(() => {
            context.writer.postPurchase(draft);
            // A form sent twice must not move the schedule twice.
            if (recurring && !known) context.writer.advanceRecurring(recurring.id);
          });
        },
        readTag(fields),
      );
      return { to: `/expenses/${expenseId}`, flash: 'Expense saved' };
    },
  });
}

export const filesField = (label = 'Photos or files', required = false): Html =>
  html`<label class="f file"><span>${label}</span><input type="file" name="files" multiple${required && html` required`}><small>Up to 10 files of any type. Phones offer the camera here.</small></label>`;

/** What the chosen files are. They can also be tagged one by one afterwards. */
export const tagField = (v: Fields): Html =>
  ui.select(v, 'tag', 'What they are', [['', 'Tell from the file name'], ...ui.optionsOf(M.DOCUMENT_TAG)]);
export const readTag = (fields: Fields): M.DocumentTag | null => fields.optionalChoice('tag', M.DOCUMENT_TAG);
