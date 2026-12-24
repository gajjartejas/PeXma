import type { Router } from 'express';
import { type Filter, NO_FILTER, QUICK, type Quick } from '../reporting/engine.js';
import {
  addDays,
  addMonths,
  type DateRange,
  daysBetween,
  formatDay,
  formatRange,
  formatWeekday,
  isDate,
  monthOf,
} from '../time.js';
import { type Html, html } from '../views/html.js';
import { page, tool, type View } from '../views/layout.js';
import * as ui from '../views/ui.js';
import { FieldError, Fields } from '../web/fields.js';
import { localPath, query, type Web } from '../web/http.js';
import { accountOptions, activityList, byName, categoryOptions, netSpending, part, plural, rangeFields } from './common.js';

const advanced = (filter: Filter): number => filter.categories.size + filter.accounts.size + filter.methods.size;

const quickChips = (view: View, back: string): Html =>
  ui.chipLinks(
    'Show',
    ...Object.entries(QUICK).map(([id, label]) =>
      ui.chipLink(`/show?quick=${id}&back=${encodeURIComponent(back)}`, label, view.filter.quick === id),
    ),
    advanced(view.filter) > 0 &&
      ui.chipLink(
        `/show?clear=1&back=${encodeURIComponent(back)}`,
        `Clear ${plural(advanced(view.filter), 'filter')}`,
        false,
        'close',
      ),
  );

const rangeText = (view: View): string => `${formatRange(view.range)} · posted, in ${view.engine.currency}`;

/** Expected payments in the next week, and overdue ones. A schedule never counts as spending until a payment posts. */
function dueSoon(view: View): Html | false {
  const { data } = view.engine;
  const due = data.recurring
    .filter(
      (row) =>
        row.status === 'ACTIVE' && daysBetween(view.today, row.next_due_date) <= Math.max(7, row.reminder_days_before ?? 0),
    )
    .sort((a, b) => (a.next_due_date < b.next_due_date ? -1 : 1));
  if (due.length === 0) return false;
  return html`${ui.section('Due soon', ui.link('/recurring', 'See all'))}${ui.group(
    ...due.slice(0, 5).map((row) => {
      const days = daysBetween(view.today, row.next_due_date);
      return ui.row({
        title: data.expense.get(row.expense_id)?.title ?? 'Recurring expense',
        sub:
          days < 0
            ? `Was due ${formatDay(row.next_due_date)}`
            : days === 0
              ? 'Due today'
              : days === 1
                ? 'Due tomorrow'
                : `Due ${formatDay(row.next_due_date)}`,
        icon: 'repeat',
        href: `/recurring/${row.id}`,
        amount: ui.money(row.expected_amount_minor, row.currency),
        note: 'Expected',
        tone: 'muted',
      });
    }),
  )}`;
}

export function homeRoutes(web: Web, router: Router): void {
  web.get(router, '/', (view) => {
    const activity = view.engine.activity(view.range, view.filter);
    return page(view, {
      title: 'My Expenses',
      context: rangeText(view),
      tab: 'home',
      tools: tool('/search', 'Search expenses', 'search'),
      fab: ['/expenses/new', 'Add expense'],
      body: html`${rangeFields(view, '/')}${netSpending(view.engine.total(view.range, view.filter), view.engine.currency)}${quickChips(view, '/')}
${dueSoon(view)}${ui.section('Recent activity', ui.link('/expenses', 'See all'))}
${
  activity.length > 0
    ? activityList(
        activity.slice(0, 8).map((event) => view.engine.row(event)),
        true,
      )
    : ui.empty('receipt', 'Nothing posted in this range', 'Add an expense, or choose other dates to see earlier activity.')
}`,
    });
  });

  web.get(router, '/expenses', (view, req) => {
    const { engine, range, filter } = view;
    const events = engine.activity(range, filter);
    const { shown, more } = part(req, events);
    const days = Map.groupBy(
      shown.map((event) => engine.row(event)),
      (row) => row.date,
    );
    return page(view, {
      title: 'Expenses',
      context: `${rangeText(view)} · ${plural(events.length, 'entry', 'entries')}`,
      tab: 'expenses',
      tools: html`${tool('/search', 'Search expenses', 'search')}${tool('/filter', 'Filter expenses', 'filter')}`,
      fab: ['/expenses/new', 'Add expense'],
      body: html`${rangeFields(view, '/expenses')}${quickChips(view, '/expenses')}
${[...days].map(([date, list]) => html`${ui.section(formatWeekday(date))}${activityList(list)}`)}${more}
${
  events.length === 0 &&
  ui.empty(
    'search',
    'No matching activity',
    `Nothing was posted in ${formatRange(range)}${advanced(filter) > 0 || filter.quick !== 'all' ? ' with these filters' : ''}.`,
    ui.buttonLink('/range?back=/expenses', 'Adjust dates', 'plain'),
    (advanced(filter) > 0 || filter.quick !== 'all') && ui.buttonLink('/show?clear=all&back=/expenses', 'Clear filters', 'text'),
  )
}`,
    });
  });

  web.get(router, '/search', (view, req) => {
    const text = query(req, 'q').slice(0, 200);
    const rows = view.engine.search(text);
    return page(view, {
      title: 'Search expenses',
      context: 'Titles, merchants, items, accounts and notes, across all dates.',
      back: '/expenses',
      body: html`<form action="/search" role="search" class="stack">${ui.field(Fields.from({ q: text }), 'q', 'Search', { type: 'search', extra: { autofocus: true } })}${ui.submit('Search')}</form>
${text.trim() !== '' && html`${ui.section(plural(rows.length, 'result'))}${rows.length > 0 ? activityList(rows, true) : ui.empty('search', 'No matches', 'Try fewer words, or part of a name.')}`}`,
    });
  });

  // Changing what is shown -----------------------------------------------------------------------------------------------

  router.get('/show', (req, res) => {
    const { filter } = web.view(req, res);
    const quick = query(req, 'quick');
    const clear = query(req, 'clear');
    const next: Filter = { ...(clear === '' ? filter : clear === 'all' ? NO_FILTER : { ...NO_FILTER, quick: filter.quick }) };
    web.remember(res, { filter: Object.hasOwn(QUICK, quick) ? { ...next, quick: quick as Quick } : next });
    res.redirect(303, localPath(query(req, 'back')));
  });

  web.form<null>(router, '/range', {
    load: () => null,
    initial: (_model, req) => {
      const from = query(req, 'from');
      const to = query(req, 'to');
      return Fields.from({ from: isDate(from) ? from : '', to: isDate(to) ? to : '', back: localPath(query(req, 'back')) });
    },
    render: (view, _model, v) => {
      const month = monthOf(view.today);
      const last = monthOf(addMonths(month.from, -1));
      const presets: [string, DateRange][] = [
        ['This month', month],
        ['Last month', last],
        ['Last 7 days', { from: addDays(view.today, -6), to: view.today }],
        ['This year', { from: `${view.today.slice(0, 4)}-01-01`, to: `${view.today.slice(0, 4)}-12-31` }],
      ];
      const shown = v.with({ from: v.text('from') || view.range.from, to: v.text('to') || view.range.to });
      return page(view, {
        title: 'Choose dates',
        context: 'Both dates are included. Activity and totals use the reporting time zone.',
        back: v.text('back') || '/',
        body: ranged(
          view,
          html`${ui.hidden('back', v.text('back'))}
${ui.pair(ui.field(shown, 'from', 'From', { type: 'date', required: true }), ui.field(shown, 'to', 'To', { type: 'date', required: true }))}
${ui.chipLinks(
  'Quick ranges',
  ...presets.map(([label, range]) =>
    ui.chipLink(
      `/range?from=${range.from}&to=${range.to}&back=${encodeURIComponent(v.text('back'))}`,
      label,
      shown.text('from') === range.from && shown.text('to') === range.to,
    ),
  ),
)}`,
        ),
      });
    },
    save: (_model, fields, req) => {
      const range = { from: fields.date('from'), to: fields.date('to') };
      if (range.from > range.to) throw new FieldError('to', 'To must be on or after From');
      if (req.res) web.remember(req.res, { range });
      return { to: localPath(fields.text('back')) };
    },
  });

  const ranged = (view: View, body: Html): Html =>
    html`<form method="post" action="/range" class="stack">${ui.hidden('_csrf', view.csrf)}${body}${ui.actions(ui.submit('Apply dates'))}</form>`;

  web.form<null>(router, '/filter', {
    load: () => null,
    initial: (_model, req) => {
      const { filter } = req.res ? web.view(req, req.res) : { filter: NO_FILTER };
      return Fields.from({
        quick: filter.quick,
        categories: [...filter.categories],
        accounts: [...filter.accounts],
        methods: [...filter.methods],
      });
    },
    render: (view, _model, v) => {
      const { data } = view.engine;
      return page(view, {
        title: 'Filter expenses',
        context: 'Account and payment method must match the same entry. A category includes those below it.',
        back: '/expenses',
        body: html`<form method="post" action="/filter" class="stack">${ui.hidden('_csrf', view.csrf)}
${ui.chips(v, 'quick', 'Show', Object.entries(QUICK))}
${ui.chips(v, 'categories', 'Categories', categoryOptions(view.engine, null), 'checkbox')}
${ui.chips(v, 'accounts', 'Accounts', accountOptions(view.engine), 'checkbox')}
${ui.chips(
  v,
  'methods',
  'Paid via',
  byName(data.methods.filter((row) => row.archived_at === null)).map((row) => [row.id, row.name]),
  'checkbox',
)}
${ui.actions(ui.buttonLink('/show?clear=all&back=/expenses', 'Clear all', 'plain'), ui.submit('Apply filters'))}</form>`,
      });
    },
    save: (_model, fields, req) => {
      const { data } = web.context.engine();
      const known = (name: string, map: ReadonlyMap<string, unknown>): Set<string> =>
        new Set(fields.all(name).filter((id) => map.has(id)));
      const filter = {
        quick: fields.choice('quick', QUICK),
        categories: known('categories', data.category),
        accounts: known('accounts', data.source),
        methods: known('methods', data.method),
      };
      if (req.res) web.remember(req.res, { filter });
      return { to: '/expenses' };
    },
  });
}
