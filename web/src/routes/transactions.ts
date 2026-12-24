import type { Router } from 'express';
import * as M from '../db/model.js';
import { newId } from '../ledger/core.js';
import { STANDALONE_TYPES } from '../ledger/writer.js';
import { formatMoney, parseMoney, type Share, toInput } from '../money.js';
import { directionOf, type Engine, isLive, when } from '../reporting/engine.js';
import { formatMonth, instantFor, localDate } from '../time.js';
import { type Html, html } from '../views/html.js';
import { form, page, postButton, type View } from '../views/layout.js';
import * as ui from '../views/ui.js';
import { FieldError, Fields } from '../web/fields.js';
import { notFound, param, query, type Web } from '../web/http.js';
import { attachmentsSection } from './attachments.js';
import {
  accountOptions,
  categoryOptions,
  dayOf,
  formError,
  methodOptions,
  NO_ACCOUNT,
  postingFields,
  postingValues,
  readPosting,
  record,
} from './common.js';

const labelsFor = <T extends string>(all: Readonly<Record<T, string>>, keys: readonly T[]): ui.Option[] =>
  keys.map((key) => [key, all[key]]);

/** What a posting does to reported spending, in words. */
function effect(engine: Engine, event: M.Tx): { readonly text: string; readonly tone: string; readonly why: string } {
  const impact = engine.impact(event);
  const month = formatMonth(localDate(when(event), engine.zone));
  const text = !impact
    ? 'No spending impact'
    : impact.signed === null
      ? `Needs ${engine.currency} value`
      : formatMoney(impact.signed, engine.currency, 'always');
  const why =
    event.status === 'PENDING'
      ? 'Pending: no effect on balances or spending until it posts.'
      : event.status !== 'POSTED'
        ? `${M.TX_STATUS[event.status]}: never changes balances or spending.`
        : !impact
          ? event.type === 'TRANSFER'
            ? 'Transfer principal moves money between your accounts and adds zero spending.'
            : event.type === 'PAYMENT'
              ? 'A card repayment settles the amount owed and adds zero new spending.'
              : `This ${M.TX_TYPE[event.type].toLowerCase()} changes the account balance but not spending.`
          : impact.signed === null
            ? `Counts in ${month} once a value in ${engine.currency} is saved. Until then the month shows a known subtotal.`
            : impact.sign < 0
              ? `Reduces spending in ${month}, the month it was received.`
              : `Adds to spending in ${month}, the month it posted.`;
  return { text, tone: (impact?.signed ?? 0) < 0 ? 'credit' : '', why };
}

function actions(engine: Engine, event: M.Tx): Html {
  const { id, type } = event;
  const linked = engine.data.relatedPurchase(id);
  return ui.chipLinks(
    'Actions',
    type === 'CASHBACK' && [
      ui.chipLink(`/transactions/${id}/link-purchase`, linked ? 'Change linked purchase' : 'Link to purchase', false, 'link'),
      event.status === 'POSTED' &&
        engine.reversible(event) > 0 &&
        ui.chipLink(`/transactions/${id}/reverse`, 'Take back cashback', false, 'undo'),
    ],
    type === 'PURCHASE' &&
      isLive(event) && [
        ui.chipLink(`/cashback/new?purchase=${id}`, 'Record cashback', false, 'gift'),
        ui.chipLink(`/purchases/${id}/refund`, 'Record refund', false, 'undo'),
        event.status === 'POSTED' && ui.chipLink(`/purchases/${id}/correct`, 'Correct payment', false, 'edit'),
        ui.chipLink(`/purchases/${id}/split`, 'Split categories', false, 'tag'),
      ],
    event.currency !== engine.currency &&
      engine.amountIn(event) === null &&
      ui.chipLink(`/conversions/${id}`, `Save ${engine.currency} equivalent`, false, 'swap'),
    ui.chipLink(`/transactions/${id}/links`, 'Related transactions', false, 'link'),
    ui.chipLink(`/history?type=${M.ENTITY.transaction}&id=${id}`, 'Audit history', false, 'history'),
  );
}

function details(view: View, event: M.Tx): Html {
  const { engine } = view;
  const { data } = engine;
  const expense = data.effectiveExpense(event);
  const related = data.relatedPurchase(event.id);
  const purchase = related?.id === event.id ? undefined : related;
  const spending = effect(engine, event);
  const conversion = event.conversion;
  const merchant = expense?.platform_id && data.platform.get(expense.platform_id)?.name;
  const credit = directionOf(event) === 'CREDIT';
  return html`${ui.summary(
    M.TX_TYPE[event.type],
    formatMoney(event.amount_minor, event.currency, credit ? 'always' : 'negative'),
    html`<p class="context">${M.TX_STATUS[event.status]} · ${dayOf(engine, when(event))}</p>`,
  )}
${
  event.status === 'PENDING' &&
  html`${form(view, `/transactions/${event.id}/post`, html`${ui.field(Fields.from({ date: view.today }), 'date', 'Posted on', { type: 'date', required: true })}<button class="button">Mark as posted</button>`)}
${postButton(view, `/transactions/${event.id}/cancel`, 'Cancel pending', { confirm: 'Cancel this pending transaction? It stays in history and never changes balances or spending.' })}`
}
${actions(engine, event)}
${ui.section('Spending effect')}${ui.details([`Effect on ${formatMonth(localDate(when(event), engine.zone))}`, html`<span class="${spending.tone}">${spending.text}</span>`])}<p class="note">${spending.why}</p>
${ui.section(event.entries.length === 1 ? 'Account entry' : 'Account entries')}
${event.entries.map((entry) =>
  ui.details(
    ['Account', ui.link(`/accounts/${entry.payment_source_id}`, ui.sourceName(data.source.get(entry.payment_source_id)))],
    ['Direction', entry.direction === 'DEBIT' ? 'Debit · money out' : 'Credit · money in'],
    ['Amount', formatMoney(entry.amount_minor, entry.currency, entry.direction === 'CREDIT' ? 'always' : 'negative')],
    entry.payment_method_id !== null && ['Paid via', data.method.get(entry.payment_method_id)?.name],
  ),
)}
${
  (expense || purchase) &&
  html`${ui.section('Purchase')}${ui.details(
    ['Merchant', merchant || 'Not set'],
    expense !== undefined && ['Expense', ui.link(`/expenses/${expense.id}`, expense.title)],
    purchase !== undefined && [
      'Original purchase',
      ui.link(
        `/transactions/${purchase.id}`,
        `${engine.row(purchase).title} · ${formatMoney(purchase.amount_minor, purchase.currency)}`,
      ),
    ],
  )}`
}
${
  conversion &&
  html`${ui.section('Conversion')}${ui.details(
    ['Original amount', formatMoney(conversion.original_amount_minor, conversion.original_currency)],
    ['Converted amount', formatMoney(conversion.converted_amount_minor, conversion.converted_currency)],
    ['Rate', `1 ${conversion.original_currency} = ${conversion.exchange_rate} ${conversion.converted_currency}`],
  )}`
}
${
  event.currency !== engine.currency &&
  html`${ui.section(`${engine.currency} value`, ui.link(`/conversions/${event.id}`, 'Change'))}${ui.details([
    'Equivalent',
    engine.amountIn(event) === null ? 'Not saved yet' : formatMoney(engine.amountIn(event) ?? 0, engine.currency),
  ])}`
}
${ui.section('Category shares')}${
  event.allocations.length === 0
    ? ui.banner('No category shares. An uncategorized posting still counts once toward overall spending.')
    : ui.details(
        ...event.allocations.map(
          (row) => [data.categoryPath(row.category_id), formatMoney(row.amount_minor, row.currency)] as const,
        ),
      )
}
${ui.section('Description and notes')}${ui.details(
  ['Description', event.description ?? 'None'],
  ['Notes', event.notes ?? 'None'],
  event.external_transaction_id !== null && ['Bank reference', event.external_transaction_id],
)}
${attachmentsSection(view, 'TRANSACTION', event.id)}`;
}

/** Radio rows for choosing one existing event. */
const choose = (v: Fields, name: string, label: string, engine: Engine, events: readonly M.Tx[]): Html =>
  html`<fieldset class="pick"><legend class="label">${label}</legend>${v.error?.field === name && html`<small class="negative">${v.error.message}</small>`}<div class="group">${events.map(
    (event) => {
      const row = engine.row(event);
      return html`<label class="row"><input type="radio" name="${name}" value="${event.id}"${v.has(name, event.id) && html` checked`}><span class="text"><b>${row.title}</b><small>${dayOf(engine, when(event))} · ${row.subtitle}</small></span><span class="end">${formatMoney(event.amount_minor, event.currency)}</span></label>`;
    },
  )}</div></fieldset>`;

/** The newest of these events, as many as a list to choose from can hold. */
const latest = (events: readonly M.Tx[]): readonly M.Tx[] => events.slice(0, 60);

export function transactionRoutes(web: Web, router: Router): void {
  const { context } = web;
  const today = (req: Parameters<Web['view']>[0]): { today: string } => (req.res ? web.view(req, req.res) : { today: '' });
  const purchaseOf = (req: Parameters<typeof param>[0]): { engine: Engine; purchase: M.Tx } => {
    const engine = context.engine();
    const purchase = record(engine.data.event, req, 'That purchase');
    return purchase.type === 'PURCHASE' && isLive(purchase) ? { engine, purchase } : notFound('That purchase');
  };
  const backTo = (purchase: M.Tx): string =>
    purchase.expense_id ? `/expenses/${purchase.expense_id}` : `/transactions/${purchase.id}`;
  const title = (engine: Engine, purchase: M.Tx): string =>
    `${engine.row(purchase).title} · ${formatMoney(purchase.amount_minor, purchase.currency)}`;

  // Standalone events ----------------------------------------------------------------------------------------------------

  web.form(router, '/transactions/new', {
    load: () => context.engine(),
    initial: (engine, req) => {
      const accounts = accountOptions(engine).map(([id]) => id);
      return Fields.from({
        id: newId(),
        ...postingValues(today(req)),
        type: 'INTEREST',
        direction: 'DEBIT',
        sourceId: accounts.find((id) => id === query(req, 'account')) ?? accounts[0],
      });
    },
    render: (view, engine, v) => {
      const accounts = accountOptions(engine);
      const source = engine.data.source.get(v.text('sourceId'));
      return page(view, {
        title: 'Record transaction',
        context: 'A single event such as interest, a fee, a deposit or a correction.',
        back: '/accounts',
        body:
          accounts.length === 0
            ? NO_ACCOUNT
            : form(
                view,
                '/transactions/new',
                html`${ui.hidden('id', v.text('id'))}${formError(v)}${ui.select(v, 'type', 'Type', labelsFor(M.TX_TYPE, STANDALONE_TYPES))}
${ui.chips(v, 'direction', 'Direction', [
  ['DEBIT', 'Debit · money out'],
  ['CREDIT', 'Credit · money in'],
])}${ui.select(v, 'sourceId', 'Account', accounts, { redraw: true })}
${ui.field(v, 'amount', 'Amount', { currency: source?.currency ?? engine.currency, required: true })}${postingFields(v)}
${ui.select(v, 'methodId', 'Paid via (optional)', methodOptions(engine))}${ui.select(
  v,
  'categoryId',
  'Category (optional)',
  categoryOptions(engine, 'Not set', [], () => true),
)}
${ui.field(v, 'description', 'Description (optional)')}${ui.field(v, 'notes', 'Notes (optional)', { rows: 2 })}${ui.actions(ui.submit('Record transaction'))}`,
              ),
      });
    },
    save: (engine, fields) => {
      const source = engine.data.source.get(fields.text('sourceId')) ?? fields.fail('sourceId', 'Choose an account');
      const type = STANDALONE_TYPES.find((name) => name === fields.text('type')) ?? fields.fail('type', 'Choose a type');
      const id = context.writer.recordStandalone({
        id: fields.id(),
        type,
        sourceId: source.id,
        direction: fields.choice('direction', M.DIRECTION),
        amount: fields.money('amount', source.currency),
        posting: readPosting(fields, engine),
        methodId: fields.optional('methodId'),
        categoryId: fields.optional('categoryId'),
        description: fields.optional('description'),
        notes: fields.optional('notes'),
      });
      return { to: `/transactions/${id}`, flash: 'Transaction recorded' };
    },
  });

  web.get(router, '/transactions/:id', (view, req) => {
    const event = record(view.engine.data.event, req, 'That transaction');
    const row = view.engine.row(event);
    return page(view, {
      title: 'Transaction details',
      context: `${row.title} · ${M.TX_TYPE[event.type]}`,
      back: '/expenses',
      body: details(view, event),
    });
  });
  web.post(router, '/transactions/:id/post', (fields, req) => {
    const id = param(req, 'id');
    context.writer.markPosted(id, instantFor(fields.date('date'), context.engine().zone));
    return { to: `/transactions/${id}`, flash: 'Marked as posted' };
  });
  web.post(router, '/transactions/:id/cancel', (_fields, req) => {
    context.writer.cancelPending(param(req, 'id'));
    return { to: `/transactions/${param(req, 'id')}`, flash: 'Transaction cancelled' };
  });

  // Links ----------------------------------------------------------------------------------------------------------------

  web.form(router, '/transactions/:id/links', {
    load: (req) => record(context.engine().data.event, req, 'That transaction'),
    initial: (_event, req) => Fields.from({ type: 'RELATED_TO', q: query(req, 'q') }),
    render: (view, event, v) => {
      const { engine } = view;
      const { data } = engine;
      const linked = [...(data.linksTo.get(event.id) ?? []), ...(data.linksFrom.get(event.id) ?? [])].map((link) => {
        const incoming = link.target_transaction_id === event.id;
        const other = data.event.get(incoming ? link.source_transaction_id : link.target_transaction_id);
        return {
          link,
          other,
          label: incoming ? `${M.LINK_TYPE[link.type]} this` : `This is ${M.LINK_TYPE[link.type].toLowerCase()}`,
        };
      });
      const q = v.text('q');
      const found = (q === '' ? latest(data.events.filter(isLive)) : engine.search(q).map((row) => row.event))
        .filter((other) => other.id !== event.id)
        .slice(0, 30);
      const types: M.LinkType[] = [
        'RELATED_TO',
        'FEE_FOR',
        'TAX_ON',
        'REFUND_OF',
        'ADJUSTMENT_OF',
        'INSTALLMENT_OF',
        'SETTLEMENT_OF',
        ...(event.type === 'REVERSAL' ? (['REVERSAL_OF'] as const) : []),
      ];
      return page(view, {
        title: 'Related transactions',
        context: title(engine, event),
        back: backTo(event),
        body: html`${
          linked.length === 0
            ? ui.banner('No links yet.')
            : ui.group(
                ...linked.map(({ link, other, label }) =>
                  ui.row({
                    title: other ? engine.row(other).title : 'Transaction',
                    sub: [
                      label,
                      other && dayOf(engine, when(other)),
                      other && formatMoney(other.amount_minor, other.currency),
                      link.description,
                    ]
                      .filter(Boolean)
                      .join(' · '),
                    icon: 'link',
                    href: null,
                    end: html`${other && ui.link(`/transactions/${other.id}`, 'Open')}${postButton(view, `/links/${link.id}/remove?back=${event.id}`, 'Unlink', { kind: 'text', confirm: 'Remove this link? Neither transaction is deleted.' })}`,
                  }),
                ),
              )
        }
${ui.section('Link another transaction')}<form action="/transactions/${event.id}/links" role="search" class="stack">${ui.field(v, 'q', 'Find by title, merchant or account', { type: 'search' })}<button class="button plain">Find</button></form>
${
  found.length > 0 &&
  form(
    view,
    `/transactions/${event.id}/links`,
    html`${formError(v)}${choose(v, 'other', q === '' ? 'Latest activity' : 'Results', engine, found)}${ui.select(v, 'type', 'This transaction is', labelsFor(M.LINK_TYPE, types))}${ui.field(v, 'note', 'Note (optional)')}${ui.actions(ui.submit('Link transaction'))}`,
  )
}`,
      });
    },
    save: (event, fields) => {
      context.writer.link(
        event.id,
        fields.required('other', 'Choose a transaction'),
        fields.choice('type', M.LINK_TYPE),
        fields.optional('note'),
      );
      return { to: `/transactions/${event.id}/links`, flash: 'Transactions linked' };
    },
  });
  web.post(router, '/links/:id/remove', (_fields, req) => {
    context.writer.unlink(param(req, 'id'));
    const back = query(req, 'back');
    return { to: context.engine().data.event.has(back) ? `/transactions/${back}/links` : '/', flash: 'Link removed' };
  });

  // Cashback -------------------------------------------------------------------------------------------------------------

  /** Links an existing credit to a purchase, starting from either side. */
  const linkForm = (path: string, from: M.TxType) =>
    web.form(router, path, {
      load: (req) => {
        const engine = context.engine();
        const event = record(engine.data.event, req, 'That transaction');
        return event.type === from && isLive(event) ? { engine, event } : notFound('That transaction');
      },
      initial: ({ engine, event }, req) =>
        Fields.from({
          other: engine.data.linksFrom.get(event.id)?.find((link) => link.type === 'CASHBACK_FOR')?.target_transaction_id,
          q: query(req, 'q'),
        }),
      render: (view, { engine, event }, v) => {
        const wanted: M.TxType = from === 'PURCHASE' ? 'CASHBACK' : 'PURCHASE';
        const q = v.text('q');
        const pool = q === '' ? engine.data.events.filter(isLive) : engine.search(q).map((row) => row.event);
        const free = (other: M.Tx): boolean =>
          wanted === 'PURCHASE' ||
          !(engine.data.linksFrom.get(other.id) ?? []).some((link) => link.target_transaction_id === event.id);
        const options = latest(pool.filter((other) => other.type === wanted && free(other)));
        const action = path.replace(':id', event.id);
        return page(view, {
          title: 'Link cashback',
          context:
            from === 'PURCHASE'
              ? `To ${title(engine, event)}`
              : `${formatMoney(event.amount_minor, event.currency, 'always')} received ${dayOf(engine, when(event))}`,
          back: from === 'PURCHASE' ? backTo(event) : `/transactions/${event.id}`,
          body: html`<form action="${action}" role="search" class="stack">${ui.field(v, 'q', from === 'PURCHASE' ? 'Find a credit' : 'Find a purchase', { type: 'search' })}<button class="button plain">Find</button></form>
${
  options.length === 0
    ? ui.empty(
        'gift',
        wanted === 'CASHBACK' ? 'No credits to link' : 'No matching purchase',
        wanted === 'CASHBACK' ? 'Record the cashback first, or search for it.' : 'Try another word.',
        wanted === 'CASHBACK' && ui.buttonLink(`/cashback/new?purchase=${event.id}`, 'Record cashback'),
      )
    : form(
        view,
        action,
        html`${formError(v)}${choose(v, 'other', wanted === 'CASHBACK' ? 'Posted credits' : 'Purchases', engine, options)}
${ui.banner('The credit keeps its receipt date and is counted only once.')}${ui.actions(ui.submit('Link cashback'))}`,
      )
}`,
        });
      },
      save: ({ event }, fields) => {
        const other = fields.required('other', from === 'PURCHASE' ? 'Choose a credit' : 'Choose a purchase');
        const [cashback, purchase] = from === 'PURCHASE' ? [other, event.id] : [event.id, other];
        context.writer.linkCashback(cashback, purchase);
        const target = context.engine().data.event.get(purchase);
        return { to: target ? backTo(target) : '/', flash: 'Cashback linked' };
      },
    });
  linkForm('/purchases/:id/link-cashback', 'PURCHASE');
  linkForm('/transactions/:id/link-purchase', 'CASHBACK');

  web.form(router, '/cashback/new', {
    load: () => context.engine(),
    initial: (engine, req) => {
      const purchase = engine.data.event.get(query(req, 'purchase'));
      return Fields.from({
        id: newId(),
        ...postingValues(today(req)),
        purchaseId: purchase?.id,
        sourceId: purchase?.entries[0]?.payment_source_id ?? accountOptions(engine)[0]?.[0],
      });
    },
    render: (view, engine, v) => {
      const accounts = accountOptions(engine);
      const source = engine.data.source.get(v.text('sourceId'));
      const chosen = v.text('purchaseId');
      const purchases = latest(engine.data.events.filter((event) => event.type === 'PURCHASE' && isLive(event)));
      const options = [...new Set([engine.data.event.get(chosen), ...purchases])].flatMap((event): ui.Option[] =>
        event ? [[event.id, `${title(engine, event)} · ${dayOf(engine, when(event))}`]] : [],
      );
      const back = engine.data.event.get(chosen);
      return page(view, {
        title: 'Record cashback',
        context: 'A posted credit lowers spending in the month you receive it.',
        back: back ? backTo(back) : '/',
        body:
          accounts.length === 0
            ? NO_ACCOUNT
            : form(
                view,
                '/cashback/new',
                html`${ui.hidden('id', v.text('id'))}${formError(v)}${ui.select(v, 'purchaseId', 'For purchase', [['', 'Not linked yet'], ...options])}
${ui.select(v, 'sourceId', 'Received in', accounts, { redraw: true })}${ui.field(v, 'amount', 'Amount', { currency: source?.currency ?? engine.currency, required: true })}
${postingFields(v)}${ui.field(v, 'description', 'Description (optional)')}${ui.actions(ui.submit('Save cashback'))}`,
              ),
      });
    },
    save: (engine, fields) => {
      const source = engine.data.source.get(fields.text('sourceId')) ?? fields.fail('sourceId', 'Choose an account');
      const purchaseId = fields.optional('purchaseId');
      const id = context.writer.recordCashback({
        id: fields.id(),
        amount: fields.money('amount', source.currency),
        posting: readPosting(fields, engine),
        description: fields.optional('description'),
        sourceId: source.id,
        purchaseId,
      });
      const purchase = engine.data.event.get(purchaseId ?? '');
      return { to: purchase ? backTo(purchase) : `/transactions/${id}`, flash: 'Cashback recorded' };
    },
  });

  web.form(router, '/transactions/:id/reverse', {
    load: (req) => {
      const engine = context.engine();
      const event = record(engine.data.event, req, 'That cashback');
      return event.type === 'CASHBACK' && event.status === 'POSTED' ? { engine, event } : notFound('That cashback');
    },
    initial: ({ engine, event }, req) =>
      Fields.from({ id: newId(), ...postingValues(today(req)), amount: toInput(engine.reversible(event), event.currency) }),
    render: (view, { engine, event }, v) =>
      page(view, {
        title: 'Reverse cashback',
        context: `${formatMoney(event.amount_minor, event.currency, 'always')} received ${dayOf(engine, when(event))}`,
        back: `/transactions/${event.id}`,
        body: form(
          view,
          `/transactions/${event.id}/reverse`,
          html`${ui.hidden('id', v.text('id'))}${formError(v)}${ui.field(v, 'amount', 'Amount taken back', { currency: event.currency, required: true, hint: `Up to ${formatMoney(engine.reversible(event), event.currency)}` })}
${postingFields(v)}${ui.field(v, 'description', 'Reason (optional)')}${ui.banner('This adds the amount back to spending in the month it posts. The original reward stays as it was.')}${ui.actions(ui.submit('Record reversal'))}`,
        ),
      }),
    save: ({ engine, event }, fields) => {
      const id = context.writer.reverseCashback({
        id: fields.id(),
        cashbackId: event.id,
        sourceId: null,
        amount: fields.money('amount', event.currency),
        posting: readPosting(fields, engine),
        description: fields.optional('description'),
      });
      return { to: `/transactions/${id}`, flash: 'Reversal recorded' };
    },
  });

  // Purchases ------------------------------------------------------------------------------------------------------------

  web.form(router, '/purchases/:id/refund', {
    load: purchaseOf,
    initial: ({ purchase }, req) =>
      Fields.from({ id: newId(), ...postingValues(today(req)), sourceId: purchase.entries[0]?.payment_source_id }),
    render: (view, { engine, purchase }, v) => {
      const source = engine.data.source.get(v.text('sourceId'));
      return page(view, {
        title: 'Record refund',
        context: title(engine, purchase),
        back: backTo(purchase),
        body: form(
          view,
          `/purchases/${purchase.id}/refund`,
          html`${ui.hidden('id', v.text('id'))}${formError(v)}${ui.select(v, 'sourceId', 'Refunded to', accountOptions(engine), { redraw: true })}
${ui.field(v, 'amount', 'Amount', { currency: source?.currency ?? purchase.currency, required: true, hint: `Up to ${formatMoney(engine.paidFor(purchase).refundable, purchase.currency)} can still be refunded` })}
${postingFields(v)}${ui.field(v, 'description', 'Reason (optional)', { hint: 'For example, returned the keyboard' })}${ui.actions(ui.submit('Save refund'))}`,
        ),
      });
    },
    save: ({ engine, purchase }, fields) => {
      const source = engine.data.source.get(fields.text('sourceId')) ?? fields.fail('sourceId', 'Choose an account');
      context.writer.recordRefund({
        id: fields.id(),
        purchaseId: purchase.id,
        sourceId: source.id,
        amount: fields.money('amount', source.currency),
        posting: readPosting(fields, engine),
        description: fields.optional('description'),
      });
      return { to: backTo(purchase), flash: 'Refund recorded' };
    },
  });

  web.form(router, '/purchases/:id/correct', {
    load: purchaseOf,
    initial: ({ engine, purchase }, req) =>
      Fields.from({ id: newId(), date: today(req).today, amount: toInput(engine.paidFor(purchase).paid, purchase.currency) }),
    render: (view, { engine, purchase }, v) => {
      const { paid } = engine.paidFor(purchase);
      const typed = parseMoney(v.text('amount'), purchase.currency, { allowZero: true });
      const difference = typed.ok ? typed.minor - paid : 0;
      return page(view, {
        title: 'Correct payment',
        context: title(engine, purchase),
        back: backTo(purchase),
        body: form(
          view,
          `/purchases/${purchase.id}/correct`,
          html`${ui.hidden('id', v.text('id'))}${formError(v)}${ui.details(
            ['Amount now', formatMoney(paid, purchase.currency)],
            ['Correction', difference === 0 ? 'None' : formatMoney(difference, purchase.currency, 'always')],
          )}
${ui.field(v, 'amount', 'Correct amount', { currency: purchase.currency, required: true, redraw: true })}${ui.field(v, 'reason', 'Reason', { required: true, hint: 'Kept in the audit history' })}
${ui.field(v, 'date', 'Date', { type: 'date', required: true })}${ui.banner('The original payment stays as it was. The difference is recorded as a linked correction.')}${ui.actions(ui.submit('Record correction'))}`,
        ),
      });
    },
    save: ({ engine, purchase }, fields) => {
      context.writer.correctPayment({
        id: fields.id(),
        purchaseId: purchase.id,
        corrected: fields.money('amount', purchase.currency, { allowZero: true }),
        reason: fields.required('reason', 'Enter a reason'),
        at: instantFor(fields.date('date'), engine.zone),
      });
      return { to: backTo(purchase), flash: 'Correction recorded' };
    },
  });

  const rows = (v: Fields): readonly string[] => v.all('row').filter((id) => /^\d{1,3}$/.test(id));
  web.form(router, '/purchases/:id/split', {
    load: purchaseOf,
    initial: ({ purchase }) => {
      const shares = purchase.allocations.length > 0 ? purchase.allocations : [null];
      const list = shares.length === 1 ? [...shares, null] : shares;
      return Fields.from({
        row: list.map((_share, index) => String(index)),
        ...Object.fromEntries(
          list.flatMap((share, index) => [
            [`category-${index}`, share?.category_id ?? ''],
            [`amount-${index}`, share ? toInput(share.amount_minor, purchase.currency) : ''],
          ]),
        ),
      });
    },
    redraw: (_model, v, action) => {
      if (action === 'add') return v.with({ row: [...rows(v), String(Math.max(-1, ...rows(v).map(Number)) + 1)] });
      return action.startsWith('remove:') ? v.with({ row: rows(v).filter((id) => id !== action.slice(7)) }) : v;
    },
    render: (view, { engine, purchase }, v) => {
      const { currency, amount_minor: amount } = purchase;
      const left = rows(v).reduce((rest, id) => {
        const typed = parseMoney(v.text(`amount-${id}`), currency, { allowZero: true });
        return typed.ok ? rest - typed.minor : rest;
      }, amount);
      return page(view, {
        title: 'Split categories',
        context: title(engine, purchase),
        back: backTo(purchase),
        body: form(
          view,
          `/purchases/${purchase.id}/split`,
          html`${formError(v)}${rows(v).map((id, index) => html`<div class="item">${ui.hidden('row', id)}${ui.select(v, `category-${id}`, `Category ${index + 1}`, categoryOptions(engine, 'Not set', [v.text(`category-${id}`)]))}<div class="foot">${ui.field(v, `amount-${id}`, 'Share', { currency, redraw: true })}${ui.redrawButton(`remove:${id}`, 'Remove', 'trash')}</div></div>`)}
<div class="between">${ui.redrawButton('add', 'Add category', 'add')}<output>${left === 0 ? html`<b class="credit">Shares match</b>` : html`<b class="negative">${formatMoney(left, currency)}</b> left to assign`}</output></div>
${ui.banner('Linked cashback, refunds and corrections follow the same proportions.')}${ui.actions(ui.submit('Save split'))}`,
        ),
      });
    },
    save: ({ purchase }, fields) => {
      const shares = rows(fields)
        .filter((id) => fields.text(`category-${id}`) !== '' || fields.text(`amount-${id}`) !== '')
        .map(
          (id): Share => [
            fields.required(`category-${id}`, 'Choose a category'),
            fields.money(`amount-${id}`, purchase.currency, { allowZero: true }),
          ],
        );
      if (shares.length === 0) throw new FieldError('category-0', 'Choose at least one category');
      context.writer.splitCategories(purchase.id, shares);
      return { to: backTo(purchase), flash: 'Split saved' };
    },
  });
}
