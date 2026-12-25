import type { Router } from 'express';
import * as M from '../db/model.js';
import { newId } from '../ledger/core.js';
import { formatMoney, toInput } from '../money.js';
import {
  type BudgetStatus,
  type CategoryLine,
  type Engine,
  QUICK,
  type SignedShare,
  type Total,
  when,
} from '../reporting/engine.js';
import { daysBetween, formatDay, formatDayShort, formatMonth, formatRange, type LocalDate, localDate } from '../time.js';
import { type Html, html } from '../views/html.js';
import { form, page, postButton, tool, type View } from '../views/layout.js';
import * as ui from '../views/ui.js';
import { FieldError, Fields } from '../web/fields.js';
import { notFound, param, query, type Web } from '../web/http.js';
import {
  accountOptions,
  activityRow,
  categoryOptions,
  classificationFields,
  classificationValues,
  eventHref,
  formError,
  merchantFields,
  netSpending,
  part,
  plural,
  rangeFields,
  readClassification,
  readMerchant,
  readYesNo,
  record,
  SOURCE_ICON,
  yesNo,
  yesNoText,
  yesNoValue,
} from './common.js';
import { recordBadge } from './recordIcon.js';

// Analytics ----------------------------------------------------------------------------------------------------------------

const context = (view: View): string => `${formatRange(view.range)} · posted, in ${view.engine.currency}`;

const quick = (view: View, back: string): Html =>
  ui.chipLinks(
    'Show',
    ...Object.entries(QUICK).map(([id, label]) => ui.chipLink(`/show?quick=${id}&back=${back}`, label, view.filter.quick === id)),
  );

/** Short amounts for chart labels, such as ₹1.4K. The full amounts are in the chart's description. */
function compact(minor: number, currency: string): string {
  if (Math.abs(minor) < 100_000) return formatMoney(minor, currency);
  const value = Number(toInput(Math.abs(minor), currency));
  const symbol = ui.currencyMark(currency);
  const text = value >= 1e6 ? `${(value / 1e6).toFixed(1)}M` : `${(value / 1e3).toFixed(1)}K`;
  return `${minor < 0 ? '−' : ''}${symbol}${text.replace('.0', '')}`;
}

const purchasesToNet = (total: Total, currency: string): Html =>
  ui.details(
    ['Purchases', formatMoney(total.purchases, currency)],
    total.charges !== total.purchases && [
      'Fees, tax and other charges',
      formatMoney(total.charges - total.purchases, currency, 'always'),
    ],
    ['Cashback and refunds', html`<span class="credit">${formatMoney(-total.credits, currency)}</span>`],
    ['Net spending', html`<b>${formatMoney(total.net, currency)}</b>`],
  );

const share = (part: number, whole: number): number => (whole > 0 ? Math.max(0, Math.min(1, part / whole)) : 0);

function categoryRows(engine: Engine, lines: readonly CategoryLine[], total: Total): Html {
  return ui.group(
    ...lines.map((line) => {
      const part = share(line.net, total.net);
      return html`<a class="row" href="/analytics/category/${line.id ?? 'none'}"><span class="badge">${recordBadge(engine.data.iconOf(engine.data.category.get(line.id ?? '')), 'tag')}</span>
<span class="text"><b>${line.name}</b><progress max="100" value="${(part * 100).toFixed(1)}"></progress><small>${plural(line.count, 'posting')} · ${Math.round(part * 100)}%</small></span>
<span class="end"><span class="${line.net < 0 ? 'credit' : ''}">${formatMoney(line.net, engine.currency)}</span></span></a>`;
    }),
  );
}

export function analyticsRoutes(web: Web, router: Router): void {
  web.get(router, '/analytics', (view) => {
    const { engine, range, filter } = view;
    const total = engine.total(range, filter);
    const lines = engine.byCategory(range, filter);
    const weeks = engine.byWeek(range, filter);
    const active = engine.data.recurring.filter((row) => row.status === 'ACTIVE').length;
    const budgets = engine.data.budgets.filter((row) => row.archived_at === null).length;
    return page(view, {
      title: 'Analytics',
      context: context(view),
      tab: 'analytics',
      body: html`${rangeFields(view, '/analytics')}${quick(view, '/analytics')}${netSpending(total, engine.currency)}${purchasesToNet(total, engine.currency)}
${ui.section('By week')}<div class="group pad">${ui.barChart(
        weeks.map((week) => ({
          label: `${formatDayShort(week.range.from).split(' ')[0]}–${formatDayShort(week.range.to)}`,
          value: week.total.net,
          text: compact(week.total.net, engine.currency),
        })),
        'Net spending by week',
      )}</div>${weeks.some((week) => week.total.net < 0) && html`<p class="note">Bars below the line are weeks where cashback and refunds exceeded charges.</p>`}
${ui.section('By category', ui.link('/analytics/methods', 'By payment method'))}
${
  lines.length > 0
    ? categoryRows(engine, lines, total)
    : ui.empty(
        'chart',
        'No spending in this range',
        total.incomplete > 0
          ? `Postings without a value in ${engine.currency} are not shown until one is saved.`
          : 'Choose other dates or clear the quick filter to see a breakdown.',
      )
}
${ui.section('Plan and review')}${ui.group(
  ui.row({
    title: 'Budgets',
    sub: budgets === 0 ? 'Set a limit for a period' : plural(budgets, 'budget'),
    icon: 'target',
    href: '/budgets',
  }),
  ui.row({
    title: 'Recurring expenses',
    sub: active === 0 ? 'Track expected payments' : plural(active, 'active schedule'),
    icon: 'repeat',
    href: '/recurring',
  }),
)}`,
    });
  });

  web.get(router, '/analytics/category/:id', (view, req) => {
    const { engine, range, filter } = view;
    const { data } = engine;
    const id = param(req, 'id') === 'none' ? null : param(req, 'id');
    if (id !== null && !data.category.has(id)) notFound('That category');
    const wanted = id === null ? null : data.withDescendants(id);
    const mine = ([category]: SignedShare): boolean =>
      wanted === null ? category === null : category !== null && wanted.has(category);
    const rows = engine
      .impacts(range, filter)
      .map((impact) => ({ impact, amount: impact.signed === null ? null : engine.shares(impact).filter(mine) }))
      .flatMap(({ impact, amount }) =>
        amount && amount.length > 0 ? [{ impact, amount: amount.reduce((sum, [, value]) => sum + value, 0) }] : [],
      );
    const { shown, more } = part(req, rows);
    const net = rows.reduce((sum, row) => sum + row.amount, 0);
    const children =
      id === null
        ? []
        : engine
            .byCategory(range, filter, false)
            .filter((line) => line.id !== null && line.id !== id && data.category.get(line.id)?.parent_id === id);
    const name = id === null ? 'Uncategorized' : data.categoryName(id);
    return page(view, {
      title: name,
      context: id === null ? context(view) : `${data.categoryPath(id)} · ${context(view)}`,
      back: '/analytics',
      body: html`${rangeFields(view, `/analytics/category/${id ?? 'none'}`)}${ui.summary(`Net in ${name}`, formatMoney(net, engine.currency), html`<p class="context">${children.length > 0 || (wanted?.size ?? 0) > 1 ? 'Includes the categories below it' : plural(rows.length, 'posting')}</p>`)}
${children.length > 0 && html`${ui.section('Below this category')}${ui.group(...children.map((line) => ui.row({ title: line.name, sub: plural(line.count, 'posting'), badge: recordBadge(data.iconOf(data.category.get(line.id ?? '')), 'tag'), href: `/analytics/category/${line.id}`, amount: formatMoney(line.net, engine.currency) })))}`}
${ui.section('Signed amounts')}${
  rows.length === 0
    ? ui.empty('chart', 'Nothing in this range', 'Choose other dates to see postings in this category.')
    : html`${ui.group(
        ...shown.map(({ impact, amount }) => {
          const row = engine.row(impact.event);
          return ui.row({
            title: row.title,
            sub: `${formatDay(row.date)} · ${row.subtitle}`,
            href: eventHref(impact.event, row.expenseId),
            amount: formatMoney(amount, engine.currency, 'always'),
            tone: amount < 0 ? 'credit' : null,
          });
        }),
        html`<dl class="details"><div><dt>Net in ${name}</dt><dd><b>${formatMoney(net, engine.currency)}</b></dd></div></dl>`,
      )}${more}`
}`,
    });
  });

  web.get(router, '/analytics/methods', (view) => {
    const { engine, range, filter } = view;
    const lines = engine.byMethod(range, filter);
    const accounts = Map.groupBy(lines, (line) => line.sourceId);
    const total = engine.total(range, filter);
    return page(view, {
      title: 'By payment method',
      context: context(view),
      back: '/analytics',
      body: html`${rangeFields(view, '/analytics/methods')}${netSpending(total, engine.currency)}
${lines.length === 0 && ui.empty('chart', 'No spending in this range', 'Choose other dates to compare payment methods.')}
${[...accounts].map(([sourceId, rows]) => {
  const source = engine.data.source.get(sourceId);
  const sum = rows.reduce((value, row) => value + row.net, 0);
  return html`${ui.section(ui.sourceName(source), formatMoney(sum, engine.currency))}${ui.group(
    ...rows.map((line) => {
      const method = line.methodId === null ? undefined : engine.data.method.get(line.methodId);
      const label =
        source?.type === 'CREDIT_CARD' && !method
          ? 'Charged to the card'
          : !method || method.type === 'UNKNOWN'
            ? 'Method not recorded'
            : method.name;
      return ui.row({
        title: label,
        sub: plural(line.count, 'posting'),
        badge: recordBadge(
          engine.data.iconOf(method) ?? engine.data.iconOf(source),
          source ? SOURCE_ICON[source.type] : 'wallet',
        ),
        amount: formatMoney(line.net, engine.currency),
        tone: line.net < 0 ? 'credit' : null,
      });
    }),
  )}`;
})}`,
    });
  });
}

// Budgets ------------------------------------------------------------------------------------------------------------------

/** Budgets follow the chosen range: today when it is inside, otherwise the last day shown. */
const budgetDate = (view: View): LocalDate =>
  view.today >= view.range.from && view.today <= view.range.to ? view.today : view.range.to;

const budgetCategory = (engine: Engine, budget: M.BudgetRow): string =>
  budget.category_id === null ? 'All spending' : engine.data.categoryPath(budget.category_id);
const remaining = (status: BudgetStatus): number => status.budget.amount_minor - status.spent;
const remainingText = (status: BudgetStatus): string => {
  const left = remaining(status);
  return left < 0
    ? `${formatMoney(-left, status.budget.currency)} over`
    : `${formatMoney(left, status.budget.currency)} available`;
};
const usage = (status: BudgetStatus): Html =>
  html`<progress class="${remaining(status) < 0 ? 'over' : ''}" max="100" value="${(share(status.spent, status.budget.amount_minor) * 100).toFixed(1)}"></progress>`;
const incomplete = (status: BudgetStatus): Html | false =>
  status.incomplete > 0 &&
  html`<small>${plural(status.incomplete, 'posting')} without a value in ${status.budget.currency}. The amount is a known subtotal.</small>`;

export function budgetRoutes(web: Web, router: Router): void {
  const ledger = web.context;
  const find = (id: string): M.BudgetRow => ledger.engine().data.budgets.find((row) => row.id === id) ?? notFound('That budget');

  web.get(router, '/budgets', (view) => {
    const { engine } = view;
    const active = engine.data.budgets.filter((row) => row.archived_at === null);
    const archived = engine.data.budgets.filter((row) => row.archived_at !== null);
    const on = budgetDate(view);
    return page(view, {
      title: 'Budgets',
      context: `Net spending by posting date, in the period that includes ${formatDay(on)}`,
      back: '/more',
      fab: ['/budgets/new', 'Add budget'],
      body: html`${active.length === 0 && ui.empty('target', 'No budgets yet', 'Set a limit for a week, month or year, for one category or all spending.')}
${active.map((budget) => {
  const status = engine.budgetStatus(budget, on);
  return html`<a class="group card" href="/budgets/${budget.id}"><div class="between"><h2>${budget.name}</h2>${budget.is_active === 0 && ui.pill('Paused')}</div>
<small class="muted">${budgetCategory(engine, budget)} · ${formatRange(status.period)}</small>${usage(status)}
<div class="between"><span><b>${formatMoney(status.spent, budget.currency)}</b> <span class="muted">of ${formatMoney(budget.amount_minor, budget.currency)}</span></span><span class="${remaining(status) < 0 ? 'negative' : ''}">${remainingText(status)}</span></div>${incomplete(status)}</a>`;
})}
${archived.length > 0 && html`<details class="more"><summary>Archived (${archived.length})</summary>${ui.group(...archived.map((row) => ui.row({ title: row.name, sub: `${budgetCategory(engine, row)} · ${M.BUDGET_PERIOD[row.period]}`, icon: 'archive', href: `/budgets/${row.id}` })))}</details>`}`,
    });
  });

  const budgetForm = (path: string, title: string, load: (id: string | null) => M.BudgetRow | null) =>
    web.form<M.BudgetRow | null>(router, path, {
      load: (req) => load(typeof req.params['id'] === 'string' ? req.params['id'] : null),
      initial: (row, req) => {
        const engine = ledger.engine();
        return Fields.from({
          id: row?.id ?? newId(),
          name: row?.name,
          amount: row && toInput(row.amount_minor, row.currency),
          currency: row?.currency ?? engine.currency,
          categoryId: row?.category_id,
          period: row?.period ?? 'MONTHLY',
          start: row?.start_date.slice(0, 10) ?? (req.res ? `${web.view(req, req.res).today.slice(0, 7)}-01` : ''),
          end: row?.end_date?.slice(0, 10),
          zone: row?.time_zone ?? engine.zone,
          active: (row?.is_active ?? 1) === 1,
        });
      },
      render: (view, row, v) =>
        page(view, {
          title,
          context: 'Purchases and charges add to a budget; linked cashback and refunds reduce it.',
          back: row ? `/budgets/${row.id}` : '/budgets',
          body: form(
            view,
            row ? `/budgets/${row.id}/edit` : '/budgets/new',
            html`${ui.hidden('id', v.text('id'))}${formError(v)}${ui.field(v, 'name', 'Name', { required: true })}
${ui.pair(ui.field(v, 'amount', 'Limit', { currency: v.text('currency'), required: true }), ui.select(v, 'currency', 'Currency', ui.currencyOptions(v.text('currency')), { redraw: true }))}
${ui.select(v, 'categoryId', 'Category', categoryOptions(view.engine, 'All spending', [v.text('categoryId')]), { hint: 'Includes the categories below it' })}
${ui.select(v, 'period', 'Period', ui.optionsOf(M.BUDGET_PERIOD))}
${ui.pair(ui.field(v, 'start', 'Start date', { type: 'date', required: true }), ui.field(v, 'end', 'End date', { type: 'date', hint: 'Needed for a custom period' }))}
${ui.field(v, 'zone', 'Reporting time zone', { required: true, hint: 'Days start at midnight in this zone, for example Asia/Kolkata' })}
${ui.toggle(v, 'active', 'Active', 'Inactive budgets keep their settings but are shown as paused')}${ui.actions(ui.submit('Save budget'))}`,
          ),
        }),
      save: (row, fields) => {
        const currency = fields.text('currency');
        const id = ledger.writer.saveBudget({
          id: row?.id ?? fields.id(),
          name: fields.required('name', 'Enter a name'),
          amount: fields.money('amount', currency),
          currency,
          categoryId: fields.optional('categoryId'),
          timeZone: fields.text('zone'),
          period: fields.choice('period', M.BUDGET_PERIOD),
          startDate: fields.date('start'),
          endDate: fields.optionalDate('end'),
          isActive: fields.flag('active'),
        });
        return { to: `/budgets/${id}`, flash: 'Budget saved' };
      },
    });
  budgetForm('/budgets/new', 'Add budget', () => null);
  budgetForm('/budgets/:id/edit', 'Edit budget', (id) => find(id ?? ''));

  web.get(router, '/budgets/:id', (view, req) => {
    const { engine } = view;
    const budget = find(param(req, 'id'));
    const status = engine.budgetStatus(budget, budgetDate(view));
    const { currency } = budget;
    const { shown, more } = part(req, status.lines);
    return page(view, {
      title: budget.name,
      context: `${budgetCategory(engine, budget)} · ${M.BUDGET_PERIOD[budget.period].toLowerCase()} budget`,
      back: '/budgets',
      tools: tool(`/budgets/${budget.id}/edit`, 'Edit budget', 'edit'),
      body: html`${ui.summary(
        remaining(status) < 0 ? 'Over budget by' : 'Remaining',
        formatMoney(Math.abs(remaining(status)), currency),
        usage(status),
        ui.figures(
          ui.figure('Net spent', formatMoney(status.spent, currency)),
          ui.figure('Limit', formatMoney(budget.amount_minor, currency)),
        ),
        incomplete(status),
      )}
${budget.archived_at !== null && ui.banner('Archived. It no longer appears with active budgets; restoring it brings it back unchanged.')}
${ui.section('Settings')}${ui.details(
  ['Period', M.BUDGET_PERIOD[budget.period]],
  ['Period shown', formatRange(status.period)],
  ['Starts', formatDay(budget.start_date.slice(0, 10))],
  ['Ends', budget.end_date ? formatDay(budget.end_date.slice(0, 10)) : 'No end date'],
  ['Category', budgetCategory(engine, budget)],
  ['Reporting time zone', budget.time_zone],
  ['Status', budget.archived_at ? 'Archived' : budget.is_active === 1 ? 'Active' : 'Paused'],
)}
${ui.section('Postings this period', plural(status.lines.length, 'posting'))}${
  status.lines.length === 0
    ? ui.empty('target', 'Nothing posted yet', 'Spending that matches this budget appears here.')
    : html`${ui.group(
        ...shown.map(({ impact, share: amount }) => {
          const row = engine.row(impact.event);
          return ui.row({
            title: row.title,
            sub: `${formatDay(localDate(when(impact.event), budget.time_zone))} · ${row.subtitle}`,
            href: eventHref(impact.event, row.expenseId),
            amount: amount === null ? `Needs ${currency}` : formatMoney(amount, currency, 'always'),
            tone: amount === null ? 'muted' : amount < 0 ? 'credit' : null,
          });
        }),
        html`<dl class="details"><div><dt>Net spent</dt><dd><b>${formatMoney(status.spent, currency)}</b></dd></div></dl>`,
      )}${more}`
}
${postButton(view, `/budgets/${budget.id}/${budget.archived_at ? 'restore' : 'archive'}`, budget.archived_at ? 'Restore budget' : 'Archive budget', { icon: 'archive' })}`,
    });
  });
  for (const [action, archived] of [
    ['archive', true],
    ['restore', false],
  ] as const) {
    web.post(router, `/budgets/:id/${action}`, (_fields, req) => {
      ledger.writer.setArchived('budget', param(req, 'id'), archived);
      return { to: `/budgets/${param(req, 'id')}`, flash: archived ? 'Budget archived' : 'Budget restored' };
    });
  }

  // Conversions ----------------------------------------------------------------------------------------------------------

  web.get(router, '/conversions', (view, req) => {
    const { engine } = view;
    const lists = engine.valuationCurrencies().map((currency) => [currency, engine.pendingConversions(currency)] as const);
    const count = lists.reduce((sum, [, events]) => sum + events.length, 0);
    return page(view, {
      title: 'Pending conversions',
      context: count === 0 ? 'Every posting has the values reports need' : `${plural(count, 'posting')} without a value`,
      back: '/more',
      body:
        count === 0
          ? ui.empty(
              'check',
              'Nothing to convert',
              'Postings in another currency appear here until you save what they are worth.',
            )
          : html`${ui.banner('Account balances already include these. Reports and budgets wait for a value in their own currency.')}${lists.map(
              ([currency, events]) =>
                events.length > 0 &&
                html`${ui.section(`Needs a value in ${currency}`)}${ui.group(
                  ...part(req, events).shown.map((event) => {
                    const row = engine.row(event);
                    return ui.row({
                      title: row.title,
                      sub: `${row.subtitle} · Posted ${formatDay(row.date)}`,
                      icon: 'swap',
                      href: `/conversions/${event.id}?currency=${currency}`,
                      amount: formatMoney(event.amount_minor, event.currency),
                      note: 'Add value',
                    });
                  }),
                )}${part(req, events).more}`,
            )}`,
    });
  });

  web.form(router, '/conversions/:id', {
    load: (req) => {
      const engine = ledger.engine();
      const event = record(engine.data.event, req, 'That transaction');
      const wanted = query(req, 'currency');
      const currencies = engine.valuationCurrencies().filter((code) => code !== event.currency);
      return {
        engine,
        event,
        currency: currencies.find((code) => code === wanted) ?? currencies[0] ?? notFound('A value to convert'),
      };
    },
    initial: ({ engine, event, currency }) => {
      const saved = engine.amountIn(event, currency);
      return Fields.from({ amount: saved === null ? '' : toInput(saved, currency) });
    },
    render: (view, { engine, event, currency }, v) => {
      const day = localDate(when(event), engine.zone);
      return page(view, {
        title: `Save ${currency} equivalent`,
        context: `Posted ${formatDay(day)} · counts in ${formatMonth(day)}`,
        back: '/conversions',
        body: html`${ui.summary(engine.row(event).title, formatMoney(event.amount_minor, event.currency))}
${form(
  view,
  `/conversions/${event.id}?currency=${currency}`,
  html`${formError(v)}${ui.field(v, 'amount', 'Equivalent', { currency, required: true, hint: `What ${formatMoney(event.amount_minor, event.currency)} was worth that day` })}
${ui.banner('This fills in the original month. It moves no money and creates no other debit.')}${ui.actions(ui.submit('Save equivalent'))}`,
)}`,
      });
    },
    save: ({ event, currency }, fields) => {
      ledger.writer.saveEquivalent(event.id, currency, fields.money('amount', currency, { allowZero: true }));
      return { to: '/conversions', flash: 'Equivalent saved' };
    },
  });
}

// Recurring ----------------------------------------------------------------------------------------------------------------

const frequencyText = (row: M.RecurringRow): string =>
  row.frequency === 'CUSTOM' ? `Every ${plural(row.custom_interval_days ?? 1, 'day')}` : M.FREQUENCY[row.frequency];
const dueText = (date: LocalDate, today: LocalDate): string => {
  const days = daysBetween(today, date);
  return days < 0 ? `${plural(-days, 'day')} overdue` : days === 0 ? 'due today' : `in ${plural(days, 'day')}`;
};
const EXPECTATION = 'An expected amount is not spending. It counts only when you record a payment.';

export function recurringRoutes(web: Web, router: Router): void {
  const ledger = web.context;
  const find = (id: string): M.RecurringRow =>
    ledger.engine().data.recurring.find((row) => row.id === id) ?? notFound('That schedule');
  const title = (engine: Engine, row: M.RecurringRow): string =>
    engine.data.expense.get(row.expense_id)?.title ?? 'Recurring expense';

  web.get(router, '/recurring', (view) => {
    const { engine, today } = view;
    const rows = [...engine.data.recurring].sort((a, b) => (a.next_due_date < b.next_due_date ? -1 : 1));
    const current = rows.filter((row) => row.status === 'ACTIVE' || row.status === 'PAUSED');
    const ended = rows.filter((row) => !current.includes(row));
    const line = (row: M.RecurringRow): Html =>
      ui.row({
        title: title(engine, row),
        sub: `${frequencyText(row)} · ${formatDay(row.next_due_date.slice(0, 10))}${row.status === 'ACTIVE' ? ` · ${dueText(row.next_due_date, today)}` : ''}`,
        icon: 'repeat',
        href: `/recurring/${row.id}`,
        amount: formatMoney(row.expected_amount_minor, row.currency),
        note: row.status === 'ACTIVE' ? 'Expected' : M.RECURRING_STATUS[row.status],
        tone: row.status === 'ACTIVE' ? null : 'muted',
      });
    return page(view, {
      title: 'Recurring expenses',
      context:
        current.length === 0 ? 'Expected payments and their due dates' : `${plural(current.length, 'schedule')} · next due first`,
      back: '/more',
      fab: ['/recurring/new', 'Add recurrence'],
      body: html`${current.length === 0 ? ui.empty('repeat', 'No schedules yet', 'Add rent, subscriptions or insurance to see when they are due.') : html`${ui.group(...current.map(line))}${ui.banner(EXPECTATION)}`}
${ended.length > 0 && html`${ui.section('Ended')}${ui.group(...ended.map(line))}`}`,
    });
  });

  const scheduleForm = (path: string, heading: string, load: (id: string | null) => M.RecurringRow | null) =>
    web.form<M.RecurringRow | null>(router, path, {
      load: (req) => load(typeof req.params['id'] === 'string' ? req.params['id'] : null),
      initial: (row, req) => {
        const engine = ledger.engine();
        const today = req.res ? web.view(req, req.res).today : '';
        return Fields.from({
          id: row?.id ?? newId(),
          expenseId: row?.expense_id ?? newId(),
          amount: row && toInput(row.expected_amount_minor, row.currency),
          currency: row?.currency ?? engine.currency,
          frequency: row?.frequency ?? 'MONTHLY',
          days: row?.custom_interval_days,
          start: row?.start_date.slice(0, 10) ?? today,
          next: row?.next_due_date.slice(0, 10) ?? today,
          end: row?.end_date?.slice(0, 10),
          sourceId: row?.payment_source_id,
          renewal: yesNoValue(row?.auto_renewal ?? null),
          reminder: row ? row.reminder_days_before : 1,
          status: row?.status ?? 'ACTIVE',
          ...classificationValues(null, 'template-'),
          subscription: '1',
        });
      },
      render: (view, row, v) => {
        const { engine } = view;
        return page(view, {
          title: heading,
          context: row ? title(engine, row) : 'What repeats, how much you expect and when it is due.',
          back: row ? `/recurring/${row.id}` : '/recurring',
          body: form(
            view,
            row ? `/recurring/${row.id}/edit` : '/recurring/new',
            html`${ui.hidden('id', v.text('id'))}${ui.hidden('expenseId', v.text('expenseId'))}${formError(v)}
${
  row
    ? ui.banner(
        html`The title, merchant and category belong to the ${ui.link(`/expenses/${row.expense_id}/edit`, 'expense template')}.`,
      )
    : html`${ui.section('Expense template')}${ui.field(v, 'title', 'Title', { required: true, hint: 'For example, Netflix' })}${merchantFields(v, engine)}
${ui.select(v, 'category', 'Category', categoryOptions(engine))}${classificationFields(v, false, 'template-')}${yesNo(v, 'subscription', 'Subscription')}`
}
${ui.section('Amount and timing')}
${ui.pair(ui.field(v, 'amount', 'Expected amount', { currency: v.text('currency'), required: true }), ui.select(v, 'currency', 'Currency', ui.currencyOptions(v.text('currency')), { redraw: true }))}
${ui.pair(ui.select(v, 'frequency', 'Repeats', ui.optionsOf(M.FREQUENCY), { redraw: true }), v.text('frequency') === 'CUSTOM' && ui.field(v, 'days', 'Every how many days', { required: true, extra: { inputmode: 'numeric' } }))}
${ui.pair(ui.field(v, 'start', 'Start date', { type: 'date', required: true }), ui.field(v, 'next', 'Next due date', { type: 'date', required: true }), ui.field(v, 'end', 'End date (optional)', { type: 'date' }))}
${ui.section('Payment and reminder')}
${ui.select(v, 'sourceId', 'Funding account', [['', 'Not set'], ...accountOptions(engine)], { hint: 'The account expected to pay. The payment records the actual one.' })}
${ui.pair(ui.field(v, 'reminder', 'Remind days before', { extra: { inputmode: 'numeric' }, hint: 'The phone app sends the notification' }), yesNo(v, 'renewal', 'Renews automatically'))}
${row && ui.select(v, 'status', 'Status', ui.optionsOf(M.RECURRING_STATUS))}
${ui.banner(EXPECTATION)}${ui.actions(ui.submit('Save schedule'))}`,
          ),
        });
      },
      save: (row, fields) => {
        const currency = fields.text('currency');
        const count = (name: string): number | null => {
          const text = fields.text(name);
          if (text === '') return null;
          if (!/^\d{1,3}$/.test(text)) throw new FieldError(name, 'Enter a number of days');
          return Number(text);
        };
        const expenseId = row?.expense_id ?? fields.id('expenseId');
        const id = row?.id ?? fields.id();
        const start = fields.date('start');
        const draft = {
          id,
          expenseId,
          amount: fields.money('amount', currency),
          currency,
          frequency: fields.choice('frequency', M.FREQUENCY),
          customDays: fields.text('frequency') === 'CUSTOM' ? count('days') : null,
          startDate: start,
          endDate: fields.optionalDate('end'),
          nextDueDate: fields.date('next'),
          sourceId: fields.optional('sourceId'),
          autoRenewal: readYesNo(fields, 'renewal'),
          status: row ? fields.choice('status', M.RECURRING_STATUS) : ('ACTIVE' as const),
          reminderDays: count('reminder'),
        };
        const category = fields.optional('category');
        ledger.sql.write(() => {
          if (!row && !ledger.engine().data.expense.has(expenseId)) {
            const merchant = readMerchant(fields);
            if (merchant.newPlatform) ledger.writer.savePlatform({ ...merchant.newPlatform, website: null, description: null });
            ledger.writer.createTemplate(
              {
                id: expenseId,
                title: fields.required('title', 'Enter a title'),
                platformId: merchant.newPlatform?.id ?? merchant.platformId,
                categoryIds: category === null ? [] : [category],
                classification: readClassification(fields, 'template-'),
                isSubscription: readYesNo(fields, 'subscription'),
              },
              start,
            );
          }
          ledger.writer.saveRecurring(draft);
        });
        return { to: `/recurring/${id}`, flash: 'Schedule saved' };
      },
    });
  scheduleForm('/recurring/new', 'Add recurrence', () => null);
  scheduleForm('/recurring/:id/edit', 'Edit recurrence', (id) => find(id ?? ''));

  web.get(router, '/recurring/:id', (view, req) => {
    const { engine, today } = view;
    const row = find(param(req, 'id'));
    const expense = engine.data.expense.get(row.expense_id);
    const next = row.next_due_date.slice(0, 10);
    const ended = row.status === 'COMPLETED' || row.status === 'CANCELLED';
    const payments = engine.paymentsFor(row);
    return page(view, {
      title: title(engine, row),
      context: `${frequencyText(row)} · ${M.RECURRING_STATUS[row.status]}`,
      back: '/recurring',
      tools: tool(`/recurring/${row.id}/edit`, 'Edit schedule', 'edit'),
      body: html`${ui.summary('Expected amount', formatMoney(row.expected_amount_minor, row.currency), html`<p class="context">${ended ? 'Last due' : 'Next due'} ${formatDay(next)}${!ended && ` · ${dueText(next, today)}`}</p>`)}
${ui.banner(EXPECTATION)}
${ui.section('Schedule')}${ui.details(
  ['Frequency', frequencyText(row)],
  ['Starts', formatDay(row.start_date.slice(0, 10))],
  ['Ends', row.end_date ? formatDay(row.end_date.slice(0, 10)) : 'No end date'],
  ['Funding account', row.payment_source_id ? ui.sourceName(engine.data.source.get(row.payment_source_id)) : 'Not set'],
  [
    'Reminder',
    row.reminder_days_before === null
      ? 'Off'
      : row.reminder_days_before === 0
        ? 'On the due date'
        : `${plural(row.reminder_days_before, 'day')} before`,
  ],
  ['Renews automatically', yesNoText(row.auto_renewal)],
)}
${expense && html`${ui.section('Expense template')}${ui.group(ui.row({ title: expense.title, sub: [expense.platform_id && engine.data.platform.get(expense.platform_id)?.name, ...expense.categoryIds.map((id) => engine.data.categoryPath(id))].filter(Boolean).join(' · ') || 'No merchant or category', icon: 'receipt', href: `/expenses/${expense.id}` }))}`}
${ui.section('Payments recorded')}${payments.length === 0 ? ui.banner('No payment has posted for this schedule yet. Record payment adds one when you pay.') : ui.group(...payments.slice(0, 12).map((event) => activityRow(engine.row(event), true)))}
${ui.actions(
  !ended &&
    postButton(
      view,
      `/recurring/${row.id}/status/${row.status === 'PAUSED' ? 'ACTIVE' : 'PAUSED'}`,
      row.status === 'PAUSED' ? 'Resume' : 'Pause',
    ),
  ended
    ? ui.buttonLink(`/recurring/${row.id}/edit`, 'Edit schedule', 'plain')
    : ui.buttonLink(`/expenses/new?recurring=${row.id}`, 'Record payment'),
)}`,
    });
  });
  web.post(router, '/recurring/:id/status/:status', (_fields, req) => {
    const status = param(req, 'status');
    if (status !== 'ACTIVE' && status !== 'PAUSED') return notFound();
    ledger.writer.setRecurringStatus(param(req, 'id'), status);
    return { to: `/recurring/${param(req, 'id')}`, flash: status === 'ACTIVE' ? 'Schedule resumed' : 'Schedule paused' };
  });
}
