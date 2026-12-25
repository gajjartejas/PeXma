import type { Router } from 'express';
import { newPassword } from '../auth/routes.js';
import { MIN_PASSWORD } from '../auth/store.js';
import { sendBackup } from '../backup.js';
import { SETTING } from '../ledger/seed.js';
import { formatDateTime } from '../time.js';
import { html } from '../views/html.js';
import { form, page, postButton } from '../views/layout.js';
import * as ui from '../views/ui.js';
import { FieldError, Fields } from '../web/fields.js';
import { param, type Web } from '../web/http.js';
import { formError, plural } from './common.js';

const THEMES = { system: 'Follow the system', light: 'Light', dark: 'Dark' } as const;
const ZONES: readonly string[] = Intl.supportedValuesOf('timeZone');

export function settingsRoutes(web: Web, router: Router): void {
  const { context } = web;

  web.get(router, '/more', (view) => {
    const { data } = view.engine;
    const pending = view.engine
      .valuationCurrencies()
      .reduce((sum, currency) => sum + view.engine.pendingConversions(currency).length, 0);
    const archived = data.expenses.filter((row) => row.archived_at !== null).toArray().length;
    const live = <T extends { readonly archived_at: string | null }>(rows: readonly T[]): number =>
      rows.filter((row) => row.archived_at === null).length;
    return page(view, {
      title: 'More',
      context: 'Planning, library, records and settings',
      tab: 'more',
      body: html`${ui.section('Plan')}${ui.group(
        ui.row({
          title: 'Budgets',
          sub: live(data.budgets) === 0 ? 'Set a limit for a period' : plural(live(data.budgets), 'budget'),
          icon: 'target',
          href: '/budgets',
        }),
        ui.row({
          title: 'Recurring expenses',
          sub: 'Expected payments and when they are due',
          icon: 'repeat',
          href: '/recurring',
        }),
        ui.row({
          title: 'Pending conversions',
          sub: pending === 0 ? 'Every posting has the values reports need' : `${plural(pending, 'posting')} without a value`,
          icon: 'swap',
          href: '/conversions',
        }),
      )}
${ui.section('Library')}${ui.group(
  ui.row({ title: 'Item catalog', sub: plural(live(data.items), 'item'), icon: 'box', href: '/items' }),
  ui.row({ title: 'Categories', sub: plural(live(data.categories), 'category', 'categories'), icon: 'tag', href: '/categories' }),
  ui.row({ title: 'Merchants', sub: plural(live(data.platforms), 'merchant'), icon: 'store', href: '/merchants' }),
  ui.row({ title: 'Payment methods', sub: plural(live(data.methods), 'method'), icon: 'phone', href: '/methods' }),
)}
${ui.section('Records')}${ui.group(
  ui.row({
    title: 'Archived expenses',
    sub: archived === 0 ? 'None' : plural(archived, 'expense'),
    icon: 'archive',
    href: '/archived',
  }),
  ui.row({ title: 'Audit history', sub: 'Every recorded change', icon: 'history', href: '/history' }),
)}
${ui.section('App')}${ui.group(
  ui.row({ title: 'AI agents', sub: 'Let Claude enter statements, orders and receipts', icon: 'phone', href: '/agents' }),
  ui.row({ title: 'Export', sub: 'Spreadsheets, documents and database in one file', icon: 'download', href: '/export' }),
  ui.row({ title: 'Settings', sub: 'Theme, currency, phones, backup and password', icon: 'settings', href: '/settings' }),
)}
${postButton(view, '/logout', 'Sign out', { icon: 'logout' })}`,
    });
  });

  web.form(router, '/settings', {
    load: () => context.engine(),
    initial: (engine) => Fields.from({ currency: engine.currency, zone: engine.zone }),
    render: (view, engine, v) => {
      const devices = context.auth.devices();
      return page(view, {
        title: 'Settings',
        context: 'Theme stays in this browser. Currency and time zone sync.',
        back: '/more',
        body: html`${ui.section('Appearance')}${form(view, '/settings/theme', html`<div class="chips">${Object.entries(THEMES).map(([value, label]) => html`<label class="chip"><input type="radio" name="theme" value="${value}" data-submit${view.theme === value && html` checked`}>${label}</label>`)}</div><noscript><button class="button plain">Use this theme</button></noscript>`)}
${ui.section('Reporting')}${form(
  view,
  '/settings',
  html`${formError(v)}${ui.select(v, 'currency', 'Reporting currency', ui.currencyOptions(v.text('currency')), { hint: 'Totals, budgets and analytics use this currency. Other currencies need a saved equivalent.' })}
${ui.select(
  v,
  'zone',
  'Reporting time zone',
  [...new Set([v.text('zone'), ...ZONES])].map((zone) => [zone, zone.replaceAll('_', ' ')]),
  { hint: 'Days, date ranges and budgets start at midnight in this zone' },
)}${ui.submit('Save')}`,
)}
${ui.section('Phones', devices.length > 0 && plural(devices.length, 'phone'))}
${ui.banner(html`In the phone app, open More → Settings → Sync. Enter <b>${new URL(context.config.origin).host}</b> and your password.`)}
${
  devices.length > 0 &&
  ui.group(
    ...devices.map((device) =>
      ui.row({
        title: device.name,
        sub: device.last_sync_at
          ? `Last synced ${formatDateTime(device.last_sync_at, engine.zone)}`
          : `Added ${formatDateTime(device.created_at, engine.zone)}, not synced yet`,
        icon: 'phone',
        end: postButton(view, `/settings/devices/${device.id}/remove`, 'Remove', {
          kind: 'text',
          confirm: `Remove ${device.name}? It keeps its own copy, but can no longer sync until you sign in on it again.`,
        }),
      }),
    ),
  )
}
${ui.section('Backup')}${ui.banner(`The server copies the ledger every night and keeps ${plural(context.config.backupsKept, 'copy', 'copies')}. Download one now and then to keep a copy elsewhere. It holds everything except your password.`)}
${ui.buttonLink('/backup', 'Download backup', 'plain', 'download')}
${ui.section('Password')}${ui.link('/settings/password', 'Change password')}`,
      });
    },
    save: (_engine, fields) => {
      context.sql.write(() => {
        const { data } = context.engine();
        if (fields.text('currency') !== data.currency) context.writer.saveSetting(SETTING.currency, fields.text('currency'));
        if (fields.text('zone') !== data.zone) context.writer.saveSetting(SETTING.zone, fields.text('zone'));
      });
      return { to: '/settings', flash: 'Settings saved' };
    },
  });

  web.post(router, '/settings/theme', (fields, _req, res) => {
    web.setCookie(res, 'theme', fields.choice('theme', THEMES), 365);
    return { to: '/settings' };
  });
  web.post(router, '/settings/devices/:id/remove', (_fields, req) => {
    context.auth.removeDevice(param(req, 'id'));
    return { to: '/settings', flash: 'Phone removed' };
  });

  web.form(router, '/settings/password', {
    load: () => null,
    initial: () => Fields.from({}),
    render: (view, _model, v) =>
      page(view, {
        title: 'Change password',
        context: 'Signs out every browser. Phones and AI agents stay connected until you remove them.',
        back: '/settings',
        body: form(
          view,
          '/settings/password',
          html`${formError(v)}${ui.field(v, 'current', 'Current password', { type: 'password', required: true, extra: { autocomplete: 'current-password' } })}
${ui.field(v, 'password', 'New password', { type: 'password', required: true, hint: `At least ${MIN_PASSWORD} characters`, extra: { autocomplete: 'new-password' } })}
${ui.field(v, 'repeat', 'Repeat new password', { type: 'password', required: true, extra: { autocomplete: 'new-password' } })}${ui.actions(ui.submit('Change password'))}`,
        ),
      }),
    save: async (_model, fields, req) => {
      const password = newPassword(fields);
      if (!(await context.auth.checkPassword(fields.all('current')[0] ?? '')))
        throw new FieldError('current', 'That password is not right');
      await context.auth.setPassword(password);
      if (req.res) web.signIn(req.res);
      return { to: '/settings', flash: 'Password changed' };
    },
  });

  web.post(router, '/logout', (_fields, req, res) => {
    web.signOut(req, res);
    return { to: '/login' };
  });

  router.get('/backup', async (_req, res) => {
    await sendBackup(context, res);
  });
}
