import type { Request, Router } from 'express';
import * as M from '../db/model.js';
import { type NewAttachment, newId } from '../ledger/core.js';
import { formatMoney, toInput } from '../money.js';
import { balanceEffect, type Engine } from '../reporting/engine.js';
import type { RecordIcon } from '../reporting/snapshot.js';
import { instantFor } from '../time.js';
import { type Html, html } from '../views/html.js';
import { form, page, postButton, tool, type View } from '../views/layout.js';
import * as ui from '../views/ui.js';
import { FieldError, Fields } from '../web/fields.js';
import { param, query, type Web } from '../web/http.js';
import { withFiles } from '../web/uploads.js';
import { attachmentsSection } from './attachments.js';
import {
  accountOptions,
  activityRow,
  byName,
  dayOf,
  formError,
  methodOptions,
  part,
  plural,
  postingFields,
  postingValues,
  readPosting,
  record,
  SOURCE_ICON,
  usable,
} from './common.js';
import { iconFields, iconValues, readIcon, recordBadge } from './recordIcon.js';

const DAYS: readonly ui.Option[] = [
  ['', 'Not set'],
  ...Array.from({ length: 31 }, (_, i): ui.Option => [String(i + 1), String(i + 1)]),
];

function accountRow(source: M.Source, engine: Engine): Html {
  return ui.row({
    title: source.name,
    sub: [
      source.institution_name,
      source.masked_number && `··\u00A0${source.masked_number}`,
      source.status !== 'ACTIVE' && M.SOURCE_STATUS[source.status],
    ]
      .filter(Boolean)
      .join(' · '),
    badge: recordBadge(engine.data.iconOf(source), SOURCE_ICON[source.type]),
    href: `/accounts/${source.id}`,
    amount: formatMoney(source.balance, source.currency),
    note: ui.balanceLabel(source),
    tone: source.balance_kind === 'ASSET' && source.balance < 0 ? 'negative' : null,
  });
}

/** Funds held and amounts owed per currency. Different currencies are never added together. */
function totals(sources: readonly M.Source[], reporting: string): Html {
  const byCurrency = Map.groupBy(sources, (source) => source.currency);
  const sum = (rows: readonly M.Source[], kind: 'ASSET' | 'LIABILITY'): number =>
    rows.reduce((total, row) => total + (row.balance_kind === kind ? row.balance : 0), 0);
  const main = byCurrency.get(reporting) ?? [];
  const others = [...byCurrency].filter(([currency]) => currency !== reporting);
  return ui.summary(
    `Funds held · ${reporting}`,
    formatMoney(sum(main, 'ASSET'), reporting),
    ui.figures(ui.figure('Amount owed', formatMoney(sum(main, 'LIABILITY'), reporting))),
    others.map(([currency, rows]) =>
      ui.figures(
        ui.figure(`Funds held · ${currency}`, formatMoney(sum(rows, 'ASSET'), currency)),
        sum(rows, 'LIABILITY') !== 0 && ui.figure(`Amount owed · ${currency}`, formatMoney(sum(rows, 'LIABILITY'), currency)),
      ),
    ),
  );
}

function entries(view: View, req: Request, source: M.Source): Html {
  const { engine } = view;
  const events = engine.data.events.filter((event) => event.entries.some((entry) => entry.payment_source_id === source.id));
  const { shown, more } = part(req, events);
  return html`${ui.section('Entries', plural(events.length, 'entry', 'entries'))}${
    events.length === 0
      ? ui.empty('receipt', 'No entries yet', 'Purchases, credits, transfers and other transactions on this account appear here.')
      : ui.group(
          ...shown.flatMap((event) =>
            event.entries
              .filter((entry) => entry.payment_source_id === source.id)
              .map((entry) => {
                if (event.status !== 'POSTED' && event.status !== 'PENDING')
                  return ui.row({
                    title: engine.row(event).title,
                    sub: M.TX_STATUS[event.status],
                    icon: 'close',
                    href: `/transactions/${event.id}`,
                    amount: formatMoney(entry.amount_minor, entry.currency),
                    tone: 'muted',
                  });
                // One side of a transfer: show it as this account saw it.
                const row = engine.row(event);
                return activityRow(
                  {
                    ...row,
                    event: { ...event, amount_minor: entry.amount_minor, currency: entry.currency },
                    movement: entry.direction === 'CREDIT' ? 'in' : 'out',
                  },
                  true,
                );
              }),
          ),
        )
  }${more}`;
}

function accountForm(v: Fields, existing: M.Source | null, icon: RecordIcon | null, locked: boolean): Html {
  const type = v.text('type');
  const card = type === 'CREDIT_CARD';
  const currency = v.text('currency') || 'INR';
  return html`${formError(v)}${ui.field(v, 'name', 'Name', { required: true, hint: card ? 'For example, ICICI Amazon Pay' : 'For example, HDFC Savings' })}
${ui.pair(ui.select(v, 'type', 'Type', ui.optionsOf(M.SOURCE_TYPE), { redraw: true, disabled: locked }), ui.select(v, 'currency', 'Currency', ui.currencyOptions(currency), { redraw: true, disabled: locked }))}
${locked && html`${ui.hidden('type', type)}${ui.hidden('currency', currency)}`}
${ui.field(v, 'opening', card ? 'Amount owed at the start' : 'Opening balance', { currency, disabled: locked, hint: locked ? 'Type, currency and opening balance are fixed once the account has entries.' : 'The balance before the first entry here' })}
${locked && ui.hidden('opening', v.text('opening'))}
${ui.field(v, 'institution', 'Institution (optional)')}
${ui.field(v, 'lastFour', card ? 'Last four digits' : 'Last four digits (optional)', { hint: card ? 'Never enter the full card number or CVV' : null, extra: { inputmode: 'numeric', maxlength: 4, pattern: '[0-9]{4}' } })}
${
  card &&
  html`${ui.field(v, 'limit', 'Credit limit (optional)', { currency })}${ui.pair(ui.select(v, 'billDay', 'Statement day', DAYS), ui.select(v, 'dueDay', 'Payment due day', DAYS))}`
}
${existing && ui.select(v, 'status', 'Status', ui.optionsOf(M.SOURCE_STATUS))}
${ui.field(v, 'description', 'Description (optional)', { rows: 2 })}
${iconFields(v, icon, { pictures: true })}
${ui.actions(ui.submit(existing ? 'Save changes' : 'Save source'))}`;
}

function accountDetails(view: View, req: Request, source: M.Source): Html {
  const { engine } = view;
  const card = source.type === 'CREDIT_CARD';
  const pending = engine.data.events
    .filter((event) => event.status === 'PENDING')
    .flatMap((event) => event.entries.filter((entry) => entry.payment_source_id === source.id));
  const effect = pending.reduce((sum, entry) => sum + balanceEffect(source, entry.direction, entry.amount_minor), 0);
  const available = source.credit_limit_minor === null ? null : source.credit_limit_minor - source.balance;
  const day = (value: number | null): string => (value === null ? 'Not set' : `Day ${value}`);
  const { id } = source;
  return html`${ui.summary(
    ui.balanceLabel(source),
    formatMoney(source.balance, source.currency),
    available !== null &&
      ui.figures(
        ui.figure(available >= 0 ? 'Available credit' : 'Over limit by', formatMoney(Math.abs(available), source.currency)),
        ui.figure('Credit limit', formatMoney(source.credit_limit_minor ?? 0, source.currency)),
      ),
    pending.length > 0 &&
      html`<p class="note">${plural(pending.length, 'pending entry', 'pending entries')} (${formatMoney(effect, source.currency, 'always')}) not included yet</p>`,
  )}
${ui.chipLinks(
  'Actions',
  usable(source) && [
    ui.chipLink(`/expenses/new?account=${id}`, 'Add expense', false, 'add'),
    source.balance_kind === 'LIABILITY'
      ? ui.chipLink(`/pay-card?card=${id}`, 'Pay card', false, 'card')
      : ui.chipLink(`/transfer?from=${id}`, 'Transfer', false, 'swap'),
    ui.chipLink(`/transactions/new?account=${id}`, 'Record transaction', false, 'receipt'),
  ],
  ui.chipLink(`/accounts/${id}/snapshots`, 'Balance snapshots', false, 'history'),
  ui.chipLink(`/history?type=${M.ENTITY.source}&id=${id}`, 'Audit history', false, 'history'),
)}
${!usable(source) && ui.banner(source.archived_at ? 'This source is archived. Its entries stay in reports; restore it to record new activity.' : 'This source is closed and cannot receive new entries.')}
${ui.section('Details')}${ui.details(
  ['Type', M.SOURCE_TYPE[source.type]],
  source.institution_name !== null && ['Institution', source.institution_name],
  source.masked_number !== null && [card ? 'Card' : 'Account', `··\u00A0${source.masked_number}`],
  (card || source.bill_date !== null) && ['Statement day', day(source.bill_date)],
  (card || source.bill_payment_due_date !== null) && ['Payment due day', day(source.bill_payment_due_date)],
  [
    source.balance_kind === 'LIABILITY' ? 'Amount owed at the start' : 'Opening balance',
    formatMoney(source.opening_balance_minor, source.currency),
  ],
  ['Currency', source.currency],
  ['Status', M.SOURCE_STATUS[source.status] + (source.archived_at ? ' · Archived' : '')],
  source.description !== null && ['Description', source.description],
)}
${entries(view, req, source)}${attachmentsSection(view, 'SOURCE', id)}
${
  source.archived_at === null
    ? postButton(view, `/accounts/${id}/archive`, 'Archive source', {
        icon: 'archive',
        confirm: 'Archive this source? Its entries stay in reports, and you can restore it.',
      })
    : postButton(view, `/accounts/${id}/restore`, 'Restore source', { icon: 'undo' })
}`;
}

export function accountRoutes(web: Web, router: Router): void {
  const { context } = web;

  web.get(router, '/accounts', (view) => {
    const active = view.engine.data.sources.filter((row) => row.archived_at === null);
    const archived = view.engine.data.sources.filter((row) => row.archived_at !== null);
    const groups = Map.groupBy(byName(active), (row) => row.type);
    return page(view, {
      title: 'Payment sources',
      context: `${plural(active.length, 'source')} · posted balances`,
      tab: 'accounts',
      fab: ['/accounts/new', 'Add source'],
      body: html`${totals(active, view.engine.currency)}
${ui.chipLinks('Actions', ui.chipLink('/methods', 'Payment methods', false, 'phone'), ui.chipLink('/transfer', 'Transfer funds', false, 'swap'), ui.chipLink('/pay-card', 'Pay credit card', false, 'card'), ui.chipLink('/transactions/new', 'Record transaction', false, 'receipt'))}
${active.length === 0 && ui.empty('wallet', 'No payment sources yet', 'Add a bank account, card or wallet. Its balance comes from the opening balance and posted entries.')}
${(Object.keys(M.SOURCE_TYPE) as M.SourceType[]).map((type) => {
  const rows = groups.get(type);
  return rows && html`${ui.section(M.SOURCE_TYPE_PLURAL[type])}${ui.group(...rows.map((row) => accountRow(row, view.engine)))}`;
})}
${archived.length > 0 && html`<details class="more"><summary>Archived (${archived.length})</summary>${ui.group(...byName(archived).map((row) => accountRow(row, view.engine)))}</details>`}`,
    });
  });

  const iconOf = (row: M.Source | M.MethodRow | null): RecordIcon | null => context.engine().data.iconOf(row ?? undefined);
  const readAccount = (fields: Fields, row: M.Source | null, id: string, status: M.SourceStatus, picture?: NewAttachment) => {
    const currency = fields.text('currency');
    const type = fields.choice('type', M.SOURCE_TYPE);
    const card = type === 'CREDIT_CARD';
    const day = (name: string): number | null =>
      card && fields.text(name) !== '' ? fields.positive(name, 'Choose a day') : null;
    return context.writer.saveSource({
      id,
      name: fields.required('name', 'Enter a name'),
      type,
      currency,
      openingBalance:
        fields.text('opening') === '' ? 0 : fields.money('opening', currency, { allowZero: true, allowNegative: true }),
      institution: fields.optional('institution'),
      lastFour: fields.optional('lastFour'),
      creditLimit: card ? fields.optionalMoney('limit', currency) : null,
      billDay: day('billDay'),
      dueDay: day('dueDay'),
      description: fields.optional('description'),
      status,
      icon: readIcon(fields, iconOf(row), picture),
    });
  };

  web.form(router, '/accounts/new', {
    load: () => null,
    initial: (_model, req) => {
      const type = query(req, 'type');
      return Fields.from({
        id: newId(),
        type: Object.hasOwn(M.SOURCE_TYPE, type) ? type : 'BANK_ACCOUNT',
        currency: context.engine().currency,
        ...iconValues(null),
      });
    },
    render: (view, _model, v) =>
      page(view, {
        title: v.text('type') === 'CREDIT_CARD' ? 'Add credit card' : 'Add payment source',
        context: 'An account, card or wallet that you own.',
        back: '/accounts',
        body: form(view, '/accounts/new', html`${ui.hidden('id', v.text('id'))}${accountForm(v, null, null, false)}`, {
          files: true,
        }),
      }),
    save: async (_model, fields, _req, uploads) => {
      const id = await withFiles(context, uploads.slice(0, 1), ([picture]) =>
        readAccount(fields, null, fields.id(), 'ACTIVE', picture),
      );
      return { to: `/accounts/${id}`, flash: 'Source saved' };
    },
  });

  web.get(router, '/accounts/:id', (view, req) => {
    const row = record(view.engine.data.source, req, 'That account');
    return page(view, {
      title: row.name,
      context: [M.SOURCE_TYPE[row.type], row.institution_name, row.currency, row.archived_at && 'Archived']
        .filter(Boolean)
        .join(' · '),
      back: '/accounts',
      tools: tool(`/accounts/${row.id}/edit`, 'Edit source', 'edit'),
      body: accountDetails(view, req, row),
    });
  });

  web.form(router, '/accounts/:id/edit', {
    load: (req) => record(context.engine().data.source, req, 'That account'),
    initial: (row) =>
      Fields.from({
        name: row.name,
        type: row.type,
        currency: row.currency,
        opening: toInput(row.opening_balance_minor, row.currency),
        institution: row.institution_name,
        lastFour: row.masked_number,
        limit: row.credit_limit_minor === null ? '' : toInput(row.credit_limit_minor, row.currency),
        billDay: row.bill_date,
        dueDay: row.bill_payment_due_date,
        status: row.status,
        description: row.description,
        ...iconValues(iconOf(row)),
      }),
    render: (view, row, v) =>
      page(view, {
        title: 'Edit payment source',
        context: `${ui.balanceLabel(row)} ${formatMoney(row.balance, row.currency)}, from the posted ledger`,
        back: `/accounts/${row.id}`,
        body: form(view, `/accounts/${row.id}/edit`, accountForm(v, row, iconOf(row), context.writer.hasHistory(row.id)), {
          files: true,
        }),
      }),
    save: async (row, fields, _req, uploads) => {
      const status = fields.choice('status', M.SOURCE_STATUS);
      await withFiles(context, uploads.slice(0, 1), ([picture]) => readAccount(fields, row, row.id, status, picture));
      return { to: `/accounts/${row.id}`, flash: 'Changes saved' };
    },
  });

  for (const [action, archived] of [
    ['archive', true],
    ['restore', false],
  ] as const) {
    web.post(router, `/accounts/:id/${action}`, (_fields, req) => {
      context.writer.setArchived('payment_source', param(req, 'id'), archived);
      return { to: `/accounts/${param(req, 'id')}`, flash: archived ? 'Source archived' : 'Source restored' };
    });
    web.post(router, `/methods/:id/${action}`, (_fields, req) => {
      context.writer.setArchived('payment_method', param(req, 'id'), archived);
      return { to: '/methods', flash: archived ? 'Method archived' : 'Method restored' };
    });
  }

  // Snapshots ------------------------------------------------------------------------------------------------------------

  web.get(router, '/accounts/:id/snapshots', (view, req) => {
    const { engine } = view;
    const row = record(engine.data.source, req, 'That account');
    const list = engine.data.snapshots
      .filter((snapshot) => snapshot.payment_source_id === row.id)
      .sort((a, b) => (a.snapshot_date < b.snapshot_date ? 1 : -1));
    return page(view, {
      title: 'Balance snapshots',
      context: `${ui.sourceName(row)} · ${ui.balanceLabel(row).toLowerCase()} ${formatMoney(row.balance, row.currency)} now`,
      back: `/accounts/${row.id}`,
      fab: [`/accounts/${row.id}/snapshots/new`, 'Add snapshot'],
      body:
        list.length === 0
          ? ui.empty('history', 'No snapshots yet', 'Record the balance your bank shows to check it against this ledger.')
          : html`${ui.banner('A snapshot is only an observation. It never changes the balance.')}${ui.group(
              ...list.map((snapshot) => {
                const difference = snapshot.balance_minor - engine.balanceAt(row, snapshot.snapshot_date);
                return ui.row({
                  title: dayOf(engine, snapshot.snapshot_date),
                  sub: [
                    difference === 0
                      ? 'Matches the ledger'
                      : `${formatMoney(difference, row.currency, 'always')} compared with the ledger`,
                    snapshot.description,
                  ]
                    .filter(Boolean)
                    .join(' · '),
                  icon: difference === 0 ? 'check' : 'alert',
                  tone: difference === 0 ? 'credit' : null,
                  end: html`<span class="end">${formatMoney(snapshot.balance_minor, snapshot.currency)}</span>`,
                });
              }),
            )}`,
    });
  });

  web.form(router, '/accounts/:id/snapshots/new', {
    load: (req) => record(context.engine().data.source, req, 'That account'),
    initial: (_row, req) => Fields.from({ id: newId(), date: req.res && web.view(req, req.res).today }),
    render: (view, row, v) =>
      page(view, {
        title: 'Record snapshot',
        context: ui.sourceName(row),
        back: `/accounts/${row.id}/snapshots`,
        body: form(
          view,
          `/accounts/${row.id}/snapshots/new`,
          html`${ui.hidden('id', v.text('id'))}${formError(v)}
${ui.field(v, 'balance', `Observed ${ui.balanceLabel(row).toLowerCase()}`, { currency: row.currency, required: true, hint: `The ledger shows ${formatMoney(row.balance, row.currency)} now` })}
${ui.field(v, 'date', 'Date', { type: 'date', required: true })}${ui.field(v, 'note', 'Note (optional)')}
${ui.banner('Recording a snapshot creates no payment or adjustment.')}${ui.actions(ui.submit('Save snapshot'))}`,
        ),
      }),
    save: (row, fields) => {
      context.writer.addSnapshot({
        id: fields.id(),
        sourceId: row.id,
        balance: fields.money('balance', row.currency, { allowZero: true, allowNegative: true }),
        at: instantFor(fields.date('date'), context.engine().zone),
        note: fields.optional('note'),
      });
      return { to: `/accounts/${row.id}/snapshots`, flash: 'Snapshot saved' };
    },
  });

  // Payment methods ------------------------------------------------------------------------------------------------------

  web.get(router, '/methods', (view) => {
    const rows = byName(view.engine.data.methods);
    const uses = (id: string): number =>
      view.engine.data.events.filter((event) => event.entries.some((entry) => entry.payment_method_id === id)).length;
    const line = (row: M.MethodRow): Html =>
      ui.row({
        title: row.name,
        sub: `${M.METHOD_TYPE[row.type]} · ${plural(uses(row.id), 'entry', 'entries')}`,
        badge: recordBadge(view.engine.data.iconOf(row), 'phone'),
        href: row.type === 'UNKNOWN' ? null : `/methods/${row.id}/edit`,
      });
    const archived = rows.filter((row) => row.archived_at !== null);
    return page(view, {
      title: 'Payment methods',
      context: 'How a payment moved, apart from the account that funded it.',
      back: '/accounts',
      fab: ['/methods/new', 'Add method'],
      body: html`${ui.group(...rows.filter((row) => row.archived_at === null).map(line))}
${archived.length > 0 && html`<details class="more"><summary>Archived (${archived.length})</summary>${ui.group(...archived.map(line))}</details>`}`,
    });
  });

  const methodForm = (path: string, title: string, load: (id: string | null) => M.MethodRow | null) =>
    web.form<M.MethodRow | null>(router, path, {
      load: (req) => load(typeof req.params['id'] === 'string' ? req.params['id'] : null),
      initial: (row) =>
        Fields.from({ id: row?.id ?? newId(), name: row?.name, type: row?.type ?? 'UPI', ...iconValues(iconOf(row)) }),
      render: (view, row, v) =>
        page(view, {
          title,
          context: 'For example UPI, a debit card or a bank transfer.',
          back: '/methods',
          body: html`${form(
            view,
            row ? `/methods/${row.id}/edit` : '/methods/new',
            html`${ui.hidden('id', v.text('id'))}${formError(v)}${ui.field(v, 'name', 'Name', { required: true })}
${ui.select(
  v,
  'type',
  'Type',
  ui.optionsOf(M.METHOD_TYPE).filter(([type]) => type !== 'UNKNOWN'),
)}
${iconFields(v, iconOf(row), { pictures: true })}${ui.actions(ui.submit('Save method'))}`,
            { files: true },
          )}${row && postButton(view, `/methods/${row.id}/${row.archived_at ? 'restore' : 'archive'}`, row.archived_at ? 'Restore method' : 'Archive method', { icon: 'archive' })}`,
        }),
      save: async (row, fields, _req, uploads) => {
        await withFiles(context, uploads.slice(0, 1), ([picture]) => {
          context.writer.saveMethod({
            id: row?.id ?? fields.id(),
            name: fields.required('name', 'Enter a name'),
            type: fields.choice('type', M.METHOD_TYPE),
            icon: readIcon(fields, iconOf(row), picture),
          });
        });
        return { to: '/methods', flash: 'Method saved' };
      },
    });
  methodForm('/methods/new', 'Add payment method', () => null);
  methodForm('/methods/:id/edit', 'Edit payment method', (id) => context.engine().data.method.get(id ?? '') ?? null);

  // Moving money between own accounts --------------------------------------------------------------------------------------

  const assets = (engine: Engine) => accountOptions(engine, (row) => row.balance_kind === 'ASSET');
  const balanceHint = (row: M.Source | undefined): string | null =>
    row ? `${ui.balanceLabel(row)} ${formatMoney(row.balance, row.currency)}` : null;

  web.form(router, '/transfer', {
    load: () => context.engine(),
    initial: (engine, req) => {
      const options = assets(engine).map(([id]) => id);
      const from = options.find((id) => id === query(req, 'from')) ?? options[0];
      return Fields.from({
        id: newId(),
        ...postingValues(req.res ? web.view(req, req.res) : { today: '' }),
        fromId: from,
        toId: options.find((id) => id !== from),
      });
    },
    render: (view, engine, v) => {
      const from = engine.data.source.get(v.text('fromId'));
      const to = engine.data.source.get(v.text('toId'));
      const options = assets(engine);
      return page(view, {
        title: 'Transfer funds',
        context: 'Between accounts you own. The amount moved is not spending.',
        back: '/accounts',
        body:
          options.length < 2 || !from || !to
            ? ui.empty(
                'swap',
                'Two accounts are needed',
                'Add another bank account, wallet or cash source first.',
                ui.buttonLink('/accounts/new', 'Add source'),
              )
            : form(
                view,
                '/transfer',
                html`${ui.hidden('id', v.text('id'))}${formError(v)}
${ui.select(v, 'fromId', 'From', options, { redraw: true, hint: balanceHint(from) })}${ui.select(v, 'toId', 'To', options, { redraw: true, hint: balanceHint(to) })}
${ui.field(v, 'sent', 'Amount sent', { currency: from.currency, required: true })}
${from.currency !== to.currency && ui.field(v, 'received', 'Amount received', { currency: to.currency, required: true, hint: `Credited to ${to.name}` })}
${postingFields(v)}${ui.select(v, 'methodId', 'Paid via', methodOptions(engine))}
${ui.field(v, 'fee', 'Fee (optional)', { currency: from.currency, hint: 'Recorded as a separate bank fee. The fee counts as spending.' })}
${ui.field(v, 'description', 'Description (optional)', { hint: `Defaults to “Transfer to ${to.name}”` })}${ui.actions(ui.submit('Record transfer'))}`,
              ),
      });
    },
    save: (engine, fields) => {
      const from = engine.data.source.get(fields.text('fromId')) ?? fields.fail('fromId', 'Choose an account');
      const to = engine.data.source.get(fields.text('toId')) ?? fields.fail('toId', 'Choose an account');
      if (from.id === to.id) throw new FieldError('toId', 'Choose a different account');
      const sent = fields.money('sent', from.currency);
      const id = context.writer.transfer({
        id: fields.id(),
        fromId: from.id,
        toId: to.id,
        sent,
        received: from.currency === to.currency ? sent : fields.money('received', to.currency),
        posting: readPosting(fields, engine),
        methodId: fields.optional('methodId'),
        description: fields.optional('description'),
        fee: fields.optionalMoney('fee', from.currency),
      });
      return { to: `/transactions/${id}`, flash: 'Transfer recorded' };
    },
  });

  web.form(router, '/pay-card', {
    load: () => context.engine(),
    initial: (engine, req) => {
      const cards = accountOptions(engine, (row) => row.balance_kind === 'LIABILITY').map(([id]) => id);
      const card = engine.data.source.get(cards.find((id) => id === query(req, 'card')) ?? cards[0] ?? '');
      const bank = accountOptions(engine, (row) => row.balance_kind === 'ASSET' && row.currency === card?.currency)[0]?.[0];
      return Fields.from({
        id: newId(),
        ...postingValues(req.res ? web.view(req, req.res) : { today: '' }),
        cardId: card?.id,
        bankId: bank,
        amount: card && card.balance > 0 ? toInput(card.balance, card.currency) : '',
      });
    },
    render: (view, engine, v) => {
      const cards = accountOptions(engine, (row) => row.balance_kind === 'LIABILITY');
      const card = engine.data.source.get(v.text('cardId'));
      const banks = accountOptions(engine, (row) => row.balance_kind === 'ASSET' && row.currency === card?.currency);
      return page(view, {
        title: 'Pay credit card',
        context: 'Repayment lowers what you owe. The purchases already counted as spending.',
        back: '/accounts',
        body:
          !card || banks.length === 0
            ? ui.empty(
                'card',
                card ? `No account in ${card.currency}` : 'No credit card yet',
                'Add the card and a bank account in the same currency first.',
                ui.buttonLink('/accounts/new', 'Add source'),
              )
            : html`${ui.summary('Amount owed now', formatMoney(card.balance, card.currency), card.bill_payment_due_date !== null && ui.figures(ui.figure('Payment due', `Day ${card.bill_payment_due_date}`)))}
${form(
  view,
  '/pay-card',
  html`${ui.hidden('id', v.text('id'))}${formError(v)}${ui.select(v, 'cardId', 'Card', cards, { redraw: true })}${ui.select(v, 'bankId', 'From account', banks)}
${ui.field(v, 'amount', 'Amount', { currency: card.currency, required: true })}${postingFields(v)}${ui.select(v, 'methodId', 'Paid via', methodOptions(engine))}
${ui.field(v, 'description', 'Description (optional)', { hint: `Defaults to “Payment to ${card.name}”` })}${ui.actions(ui.submit('Record payment'))}`,
)}`,
      });
    },
    save: (engine, fields) => {
      const card = engine.data.source.get(fields.text('cardId')) ?? fields.fail('cardId', 'Choose a card');
      const id = context.writer.payCreditCard({
        id: fields.id(),
        bankId: fields.required('bankId', 'Choose an account'),
        cardId: card.id,
        amount: fields.money('amount', card.currency),
        posting: readPosting(fields, engine),
        methodId: fields.optional('methodId'),
        description: fields.optional('description'),
      });
      return { to: `/transactions/${id}`, flash: 'Card payment recorded' };
    },
  });
}
