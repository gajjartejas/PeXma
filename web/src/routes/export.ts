import type { Router } from 'express';
import { estimate, sendExport } from '../export/export.js';
import { LedgerError } from '../ledger/core.js';
import { addDays, addMonths, type DateRange, formatDay, type LocalDate, monthOf } from '../time.js';
import { html } from '../views/html.js';
import { form, page } from '../views/layout.js';
import * as ui from '../views/ui.js';
import { FieldError, Fields } from '../web/fields.js';
import type { Web } from '../web/http.js';
import { formatSize } from './attachments.js';
import { plural } from './common.js';

const PERIOD = {
  all: 'All time',
  month: 'This month',
  last: 'Last month',
  year: 'This financial year',
  custom: 'Custom',
} as const;

/** The dates asked for, or null for everything. */
function periodOf(fields: Fields, today: LocalDate): DateRange | null {
  const month = monthOf(today);
  switch (fields.choice('period', PERIOD)) {
    case 'all':
      return null;
    case 'month':
      return month;
    case 'last':
      return monthOf(addMonths(month.from, -1));
    case 'year': {
      // From April to March.
      const from = `${addMonths(month.from, -3).slice(0, 4)}-04-01`;
      return { from, to: addDays(addMonths(from, 12), -1) };
    }
    case 'custom': {
      const range = { from: fields.date('from'), to: fields.date('to') };
      if (range.from > range.to) throw new FieldError('to', 'To must be on or after From');
      return range;
    }
  }
}

export function exportRoutes(web: Web, router: Router): void {
  const { context } = web;

  web.form<null>(router, '/export', {
    load: () => null,
    initial: (_model, req) => {
      const range = req.res && web.view(req, req.res).range;
      return Fields.from({ period: 'all', from: range?.from, to: range?.to, documents: true });
    },
    render: (view, _model, values) => {
      let shown = values;
      let period: DateRange | null = null;
      try {
        period = periodOf(values, view.today);
      } catch (error) {
        if (!(error instanceof LedgerError)) throw error;
        shown = values.with({}).withError(error);
      }
      const held = shown.error ? null : estimate(context, period, values.flag('documents'));
      const address = new URLSearchParams({ period: values.text('period') });
      if (values.text('period') === 'custom') {
        address.set('from', values.text('from'));
        address.set('to', values.text('to'));
      }
      if (values.flag('documents')) address.set('documents', '1');
      return page(view, {
        title: 'Export',
        context: 'One ZIP file with spreadsheets, your documents and a database',
        back: '/more',
        body: form(
          view,
          '/export',
          html`${ui.chips(shown, 'period', 'Period', ui.optionsOf(PERIOD), 'radio', true)}
${
  values.text('period') === 'custom'
    ? ui.pair(
        ui.field(shown, 'from', 'From', { type: 'date', required: true, redraw: true }),
        ui.field(shown, 'to', 'To', { type: 'date', required: true, redraw: true }),
      )
    : html`${ui.hidden('from', values.text('from'))}${ui.hidden('to', values.text('to'))}`
}
${ui.toggle(shown, 'documents', 'Include documents', 'Receipts, photos and PDFs', true)}
<noscript>${ui.redrawButton('refresh', 'Show what it holds')}</noscript>
${
  held &&
  html`${ui.summary(
    period ? `${formatDay(period.from)} – ${formatDay(period.to)}` : 'All time',
    plural(held.transactions, 'transaction'),
    html`<p class="note">${[values.flag('documents') && plural(held.documents, 'document'), `about ${formatSize(held.bytes)}`].filter(Boolean).join(' · ')}</p>`,
  )}
${ui.banner(period ? 'An export of a period is for reading. Export all time to get a file that the phone app can restore.' : 'The phone app can restore this file: More → Export and restore.')}
${ui.banner('The file is not encrypted. Anyone who can open it can read it, so keep it somewhere private.')}
${ui.actions(ui.buttonLink(`/export/download?${address}`, 'Download ZIP', 'primary', 'download'))}`
}`,
        ),
      });
    },
    save: () => ({ to: '/export' }),
  });

  router.get('/export/download', async (req, res) => {
    const fields = Fields.fromBody(req.query);
    await sendExport(context, res, periodOf(fields, web.view(req, res).today), fields.flag('documents'));
  });
}
