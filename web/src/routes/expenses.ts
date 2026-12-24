import type { Router } from 'express';
import * as M from '../db/model.js';
import { compare, formatMoney, formatQuantity, lineTotal } from '../money.js';
import type { Engine, ExpenseSummary } from '../reporting/engine.js';
import { formatDay } from '../time.js';
import { type Content, type Html, html } from '../views/html.js';
import { categoryIcon } from '../views/icons.js';
import { form, page, postButton, tool, type View } from '../views/layout.js';
import * as ui from '../views/ui.js';
import { Fields } from '../web/fields.js';
import { param, type Web } from '../web/http.js';
import { attachmentsSection } from './attachments.js';
import {
  categoryOptions,
  classificationFields,
  classificationValues,
  dayOf,
  formError,
  merchantFields,
  part,
  plural,
  readClassification,
  readMerchant,
  readYesNo,
  record,
  TX_ICON,
  yesNo,
  yesNoText,
  yesNoValue,
} from './common.js';

const costLines = (s: ExpenseSummary): Html => {
  const line = (label: string, value: number, show: boolean, tone = '', sign: 'always' | 'negative' = 'negative'): Content =>
    show && html`<div><dt>${label}</dt><dd class="${tone}">${formatMoney(value, s.currency, sign)}</dd></div>`;
  return html`<dl class="lines">${line('Paid', s.paid, true)}
${line('Corrections', s.corrections, s.corrections !== 0, '', 'always')}${line('Fees and tax', s.charges, s.charges !== 0, '', 'always')}
${line('Cashback received', -s.cashback, s.cashback !== 0, 'credit')}${line('Cashback taken back', s.takenBack, s.takenBack !== 0, '', 'always')}
${line('Refunds', -s.refunds, s.refunds !== 0, 'credit')}${line('Pending payment', s.pendingPaid, s.pendingPaid !== 0)}
${line('Pending cashback (not yet counted)', s.pendingCashback, s.pendingCashback !== 0)}</dl>
${s.incomplete && html`<p class="note">Some linked amounts are in another currency and are not included.</p>`}`;
};

function itemLines(s: ExpenseSummary, engine: Engine): Html {
  const { data } = engine;
  if (s.expense.lines.length === 0) return ui.banner('Saved without item lines.');
  let sum = 0;
  const rows = s.expense.lines.map((line) => {
    const item = data.item.get(line.item_id);
    const currency = line.currency ?? s.currency;
    const total = lineTotal(line.quantity, line.unit_price_minor, line.discount_minor);
    sum += total ?? 0;
    const category = item?.categoryIds[0];
    return ui.row({
      title: item?.name ?? 'Item',
      sub: [
        `${formatQuantity(line.quantity)} × ${line.unit_price_minor === null ? '—' : formatMoney(line.unit_price_minor, currency)}`,
        line.discount_minor ? `− ${formatMoney(line.discount_minor, currency)} discount` : null,
        item && M.ITEM_TYPE[item.category],
        category && data.categoryName(category),
      ]
        .filter(Boolean)
        .join(' · '),
      icon: categoryIcon(data.category.get(category ?? '')?.icon),
      href: item ? `/items/${item.id}` : null,
      amount: total === null ? null : formatMoney(total, currency),
    });
  });
  return ui.group(
    ...rows,
    html`<dl class="details"><div><dt>Items total</dt><dd>${formatMoney(sum, s.currency)}</dd></div></dl>`,
  );
}

function details(view: View, s: ExpenseSummary): Html {
  const { engine } = view;
  const { data } = engine;
  const { expense, currency } = s;
  const purchase = s.purchases[0];
  const entry = purchase?.entries[0];
  const id = expense.id;
  return html`${expense.archived_at !== null && ui.banner('Archived: hidden from browsing. Its posted payments still count in balances and reports.')}
${ui.summary('Net cost', formatMoney(s.netCost, currency), costLines(s))}
${ui.chipLinks(
  'Actions',
  purchase && [
    ui.chipLink(`/cashback/new?purchase=${purchase.id}`, 'Record cashback', false, 'gift'),
    ui.chipLink(`/purchases/${purchase.id}/link-cashback`, 'Link cashback', false, 'link'),
    ui.chipLink(`/purchases/${purchase.id}/refund`, 'Record refund', false, 'undo'),
    ui.chipLink(`/purchases/${purchase.id}/split`, 'Split categories', false, 'tag'),
    purchase.status === 'POSTED' && ui.chipLink(`/purchases/${purchase.id}/correct`, 'Correct payment', false, 'edit'),
  ],
  ui.chipLink(`/history?type=${M.ENTITY.expense}&id=${id}`, 'Audit history', false, 'history'),
)}
${ui.section('Items')}${itemLines(s, engine)}
${
  purchase &&
  html`${ui.section('Payment', ui.link(`/transactions/${purchase.id}`, 'Payment details'))}${ui.details(
    [
      'Account',
      entry ? ui.link(`/accounts/${entry.payment_source_id}`, ui.sourceName(data.source.get(entry.payment_source_id))) : '—',
    ],
    ['Paid via', entry?.payment_method_id ? data.method.get(entry.payment_method_id)?.name : 'Not recorded'],
    ['Status', M.TX_STATUS[purchase.status] + (purchase.posted_date ? ` · ${dayOf(engine, purchase.posted_date)}` : '')],
    entry !== undefined && entry.currency !== purchase.currency && ['Billed', formatMoney(entry.amount_minor, entry.currency)],
    [
      'Categories',
      purchase.allocations.length === 0
        ? 'Uncategorized'
        : purchase.allocations
            .map((row) => `${data.categoryPath(row.category_id)} ${formatMoney(row.amount_minor, row.currency)}`)
            .join('\n'),
    ],
    ['Necessity', expense.necessity ? M.NECESSITY[expense.necessity] : 'Not set'],
    ['Subscription', yesNoText(expense.is_subscription)],
    expense.description !== null && ['Description', expense.description],
  )}`
}
${ui.section('Linked credits and events', purchase && ui.link(`/transactions/${purchase.id}/links`, 'Related transactions'))}
${
  s.linked.length === 0
    ? ui.banner('No cashback, refunds or corrections are linked yet.')
    : ui.group(
        ...s.linked.map(({ event, label, effect }) =>
          ui.row({
            title: label,
            sub: [
              dayOf(engine, event.posted_date ?? event.transaction_date),
              data.source.get(event.entries[0]?.payment_source_id ?? '')?.name,
              event.status === 'PENDING' && 'not yet counted',
            ]
              .filter(Boolean)
              .join(' · '),
            icon: TX_ICON[event.type],
            href: `/transactions/${event.id}`,
            amount: effect === null ? formatMoney(event.amount_minor, event.currency) : formatMoney(effect, currency, 'always'),
            note: 'Net cost effect',
            tone: event.status !== 'POSTED' ? 'muted' : (effect ?? 0) < 0 ? 'credit' : null,
          }),
        ),
      )
}
${attachmentsSection(view, 'EXPENSE', id)}
${
  expense.archived_at === null
    ? postButton(view, `/expenses/${id}/archive`, 'Archive expense', {
        icon: 'archive',
        confirm:
          'Archive this expense? It leaves everyday lists. Its posted payments still count in balances and reports, and you can restore it.',
      })
    : postButton(view, `/expenses/${id}/restore`, 'Restore expense', { icon: 'undo' })
}`;
}

/** Category checkboxes, folded away because the list is long. */
export const categoryChecks = (v: Fields, engine: Engine, name: string, label: string): Html => {
  const chosen = v.all(name).map((id) => engine.data.categoryPath(id));
  return html`<details class="more"><summary>${label}: ${chosen.length > 0 ? chosen.join(', ') : 'not set'}</summary><div class="fields">${ui.chips(
    v,
    name,
    'Choose one or more',
    categoryOptions(engine, null, v.all(name)),
    'checkbox',
  )}</div></details>`;
};

export function expenseRoutes(web: Web, router: Router): void {
  const { context } = web;

  web.get(router, '/expenses/:id', (view, req) => {
    const found = record(view.engine.data.expense, req, 'That expense');
    const s = view.engine.expenseSummary(found.id) as ExpenseSummary;
    const merchant = found.platform_id && view.engine.data.platform.get(found.platform_id)?.name;
    return page(view, {
      title: found.title,
      context: [merchant, formatDay(found.date.slice(0, 10))].filter(Boolean).join(' · '),
      back: '/expenses',
      tools: tool(`/expenses/${found.id}/edit`, 'Edit expense', 'edit'),
      body: details(view, s),
    });
  });

  web.form(router, '/expenses/:id/edit', {
    load: (req) => record(context.engine().data.expense, req, 'That expense'),
    initial: (row) =>
      Fields.from({
        title: row.title,
        date: row.date.slice(0, 10),
        platformId: row.platform_id,
        categories: row.categoryIds,
        ...classificationValues(row),
        subscription: yesNoValue(row.is_subscription),
        status: row.status,
        description: row.description,
      }),
    render: (view, row, v) => {
      const purchase = view.engine.data.eventsByExpense.get(row.id)?.find((event) => event.type === 'PURCHASE');
      return page(view, {
        title: 'Edit expense',
        context: 'Describes the purchase. The posted payment does not change.',
        back: `/expenses/${row.id}`,
        body: form(
          view,
          `/expenses/${row.id}/edit`,
          html`${formError(v)}${ui.field(v, 'title', 'Title', { required: true })}
${ui.pair(ui.field(v, 'date', 'Date', { type: 'date', required: true }), ui.select(v, 'status', 'Status', ui.optionsOf(M.EXPENSE_STATUS)))}
${merchantFields(v, view.engine)}${categoryChecks(v, view.engine, 'categories', 'Categories')}
${classificationFields(v)}${yesNo(v, 'subscription', 'Subscription')}
${ui.field(v, 'description', 'Notes (optional)', { rows: 3 })}
${purchase && ui.banner(html`To change the amount paid, use ${ui.link(`/purchases/${purchase.id}/correct`, 'Correct payment')}. To divide it, use ${ui.link(`/purchases/${purchase.id}/split`, 'Split categories')}.`)}
${ui.actions(ui.submit('Save changes'))}`,
        ),
      });
    },
    save: (row, fields) => {
      const { data } = context.engine();
      context.writer.editExpense({
        expenseId: row.id,
        title: fields.required('title', 'Enter a title'),
        date: fields.date('date'),
        ...readMerchant(fields),
        categoryIds: fields.all('categories').filter((id) => data.category.has(id)),
        classification: readClassification(fields),
        isSubscription: readYesNo(fields, 'subscription'),
        description: fields.optional('description'),
        status: fields.choice('status', M.EXPENSE_STATUS),
      });
      return { to: `/expenses/${row.id}`, flash: 'Changes saved' };
    },
  });

  for (const [action, archived, flash] of [
    ['archive', true, 'Expense archived'],
    ['restore', false, 'Expense restored'],
  ] as const) {
    web.post(router, `/expenses/:id/${action}`, (_fields, req) => {
      context.writer.setArchived('expense', param(req, 'id'), archived);
      return { to: `/expenses/${param(req, 'id')}`, flash };
    });
  }

  web.get(router, '/archived', (view, req) => {
    const rows = view.engine.data.expenses
      .filter((row) => row.archived_at !== null)
      .toArray()
      .sort((a, b) => compare(b.date, a.date));
    const { shown, more } = part(req, rows);
    return page(view, {
      title: 'Archived expenses',
      context: `${plural(rows.length, 'expense')} hidden from everyday lists. Their payments still count.`,
      back: '/more',
      body:
        rows.length === 0
          ? ui.empty('archive', 'Nothing archived', 'Archive an expense from its details to hide it from browsing.')
          : html`${ui.group(
              ...shown.map((row) =>
                ui.row({
                  title: row.title,
                  sub: formatDay(row.date.slice(0, 10)),
                  icon: 'archive',
                  href: `/expenses/${row.id}`,
                  end: postButton(view, `/expenses/${row.id}/restore`, 'Restore', { kind: 'text' }),
                }),
              ),
            )}${more}`,
    });
  });
}
