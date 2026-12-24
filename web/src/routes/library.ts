import type { Router } from 'express';
import * as M from '../db/model.js';
import { newId } from '../ledger/core.js';
import { compare, formatMoney, formatQuantity, lineTotal } from '../money.js';
import type { Engine } from '../reporting/engine.js';
import { formatDay } from '../time.js';
import { type Html, html } from '../views/html.js';
import { CATEGORY_ICONS, categoryIcon } from '../views/icons.js';
import { form, page, postButton, tool, type View } from '../views/layout.js';
import * as ui from '../views/ui.js';
import { Fields } from '../web/fields.js';
import { param, query, type Web } from '../web/http.js';
import { listImage, withFiles, withImage } from '../web/uploads.js';
import { attachmentsSection } from './attachments.js';
import { byName, categoryOptions, formError, part, plural, record } from './common.js';
import { itemFields, itemValues, readItem } from './items.js';

/** Accepts a web address with or without https:// in front, and nothing that is not one. */
function readWebsite(fields: Fields): string | null {
  const text = fields.optional('website');
  if (text === null) return null;
  const address = /^[a-z][a-z0-9+.-]*:/i.test(text) ? text : `https://${text}`;
  const valid = URL.canParse(address) && /^https?:$/.test(new URL(address).protocol) && new URL(address).hostname.includes('.');
  return valid ? address : fields.fail('website', 'Enter a web address such as https://www.amazon.in');
}

/** Categories, merchants and the item catalog. They can be archived but never deleted, because past records use them. */
export function libraryRoutes(web: Web, router: Router): void {
  const { context } = web;

  const archiving = (path: string, table: 'category' | 'platform' | 'item', name: string): void => {
    for (const [action, archived] of [
      ['archive', true],
      ['restore', false],
    ] as const) {
      web.post(router, `/${path}/:id/${action}`, (_fields, req) => {
        context.writer.setArchived(table, param(req, 'id'), archived);
        return { to: `/${path}`, flash: `${name} ${archived ? 'archived' : 'restored'}` };
      });
    }
  };
  const archiveButton = (
    view: View,
    path: string,
    row: { readonly id: string; readonly archived_at: string | null },
    name: string,
  ): Html =>
    row.archived_at === null
      ? postButton(view, `/${path}/${row.id}/archive`, `Archive ${name}`, {
          icon: 'archive',
          confirm: `Archive this ${name}? Past records keep it, but it is hidden when choosing.`,
        })
      : postButton(view, `/${path}/${row.id}/restore`, `Restore ${name}`, { icon: 'undo' });
  const archivedList = (count: number, rows: Html): Html | false =>
    count > 0 && html`<details class="more"><summary>Archived (${count})</summary>${rows}</details>`;

  // Categories -----------------------------------------------------------------------------------------------------------

  web.get(router, '/categories', (view) => {
    const { data } = view.engine;
    const uses = new Map<string, number>();
    for (const row of data.expenses) for (const id of row.categoryIds) uses.set(id, (uses.get(id) ?? 0) + 1);
    const line = (row: M.CategoryRow, depth = 0): Html =>
      ui.row({
        title: row.name,
        sub: [row.type !== 'EXPENSE' && M.CATEGORY_TYPE[row.type], uses.has(row.id) && plural(uses.get(row.id) ?? 0, 'expense')]
          .filter(Boolean)
          .join(' · '),
        icon: categoryIcon(row.icon),
        href: `/categories/${row.id}/edit`,
        indent: depth > 0,
      });
    const tree = (rows: readonly M.CategoryRow[], depth = 0): Html[] =>
      byName(rows).flatMap((row) => [
        line(row, depth),
        ...tree(
          (data.children.get(row.id) ?? []).filter((child) => child.archived_at === null),
          depth + 1,
        ),
      ]);
    const active = data.categories.filter((row) => row.archived_at === null);
    const archived = data.categories.filter((row) => row.archived_at !== null);
    // A child of an archived parent still needs a place in the list.
    const roots = active.filter((row) => row.parent_id === null || data.category.get(row.parent_id)?.archived_at !== null);
    return page(view, {
      title: 'Categories',
      context: `${active.length} active · ${archived.length} archived`,
      back: '/more',
      fab: ['/categories/new', 'Add category'],
      body: html`${ui.section('Expense categories')}${ui.group(...tree(roots.filter((row) => row.type === 'EXPENSE')))}
${ui.section('Income, transfers and other types')}${ui.group(...tree(roots.filter((row) => row.type !== 'EXPENSE')))}
${archivedList(archived.length, ui.group(...byName(archived).map((row) => line(row))))}`,
    });
  });

  const categoryForm = (path: string, title: string, isNew: boolean) =>
    web.form<M.CategoryRow | null>(router, path, {
      load: (req) => (isNew ? null : record(context.engine().data.category, req, 'That category')),
      initial: (row, req) =>
        Fields.from({
          id: row?.id ?? newId(),
          name: row?.name,
          type: row?.type ?? 'EXPENSE',
          parentId: row?.parent_id ?? query(req, 'parent'),
          icon: row?.icon ?? '',
          description: row?.description,
        }),
      render: (view, row, v) => {
        const below = row ? view.engine.data.withDescendants(row.id) : new Set<string>();
        const parents = categoryOptions(view.engine, 'None', [v.text('parentId')], () => true).filter(([id]) => !below.has(id));
        return page(view, {
          title,
          context: row ? view.engine.data.categoryPath(row.id) : 'For example, Electronics under Shopping.',
          back: '/categories',
          body: html`${row?.archived_at && ui.banner('This category is archived. It stays on past expenses and in reports but is hidden from pickers.')}${form(
            view,
            row ? `/categories/${row.id}/edit` : '/categories/new',
            html`${ui.hidden('id', v.text('id'))}${formError(v)}${ui.field(v, 'name', 'Name', { required: true })}
${ui.pair(ui.select(v, 'type', 'Type', ui.optionsOf(M.CATEGORY_TYPE)), ui.select(v, 'parentId', 'Parent', parents, { hint: 'Reports for a parent include the categories below it' }))}
<fieldset class="chips icons"><legend>Icon</legend>${Object.entries(CATEGORY_ICONS).map(([name, [glyph, label]]) => html`<label class="chip" title="${label}"><input type="radio" name="icon" value="${name}"${v.has('icon', name) && html` checked`}>${ui.iconOf(glyph)}<span class="sr">${label}</span></label>`)}</fieldset>
${ui.field(v, 'description', 'Description (optional)', { rows: 3, hint: 'What belongs here?' })}${ui.actions(ui.submit('Save category'))}`,
          )}${row && archiveButton(view, 'categories', row, 'category')}`,
        });
      },
      save: (row, fields) => {
        context.writer.saveCategory({
          id: row?.id ?? fields.id(),
          name: fields.required('name', 'Enter a name'),
          type: fields.choice('type', M.CATEGORY_TYPE),
          parentId: fields.optional('parentId'),
          icon: fields.optional('icon'),
          description: fields.optional('description'),
        });
        return { to: '/categories', flash: 'Category saved' };
      },
    });
  categoryForm('/categories/new', 'Add category', true);
  categoryForm('/categories/:id/edit', 'Edit category', false);
  archiving('categories', 'category', 'Category');

  // Merchants ------------------------------------------------------------------------------------------------------------

  const logo = (engine: Engine, row: M.PlatformRow): string | null => {
    const file = engine.data.attachment.get(row.logo_attachment_id ?? '');
    return file && context.files.has(file.id) ? listImage(file) : null;
  };

  web.get(router, '/merchants', (view, req) => {
    const { engine } = view;
    const q = query(req, 'q').toLowerCase();
    const purchases = new Map<string, number>();
    for (const row of engine.data.expenses)
      if (row.platform_id !== null && engine.data.eventsByExpense.has(row.id))
        purchases.set(row.platform_id, (purchases.get(row.platform_id) ?? 0) + 1);
    const line = (row: M.PlatformRow): Html => {
      const image = logo(engine, row);
      const count = purchases.get(row.id) ?? 0;
      return ui.row({
        title: row.name,
        sub: [
          row.website?.replace(/^https?:\/\/(www\.)?/, '').replace(/\/$/, ''),
          count === 0 ? 'No purchases yet' : plural(count, 'purchase'),
        ]
          .filter(Boolean)
          .join(' · '),
        ...withImage(image, 'store'),
        href: `/merchants/${row.id}/edit`,
      });
    };
    const rows = byName(engine.data.platforms.filter((row) => row.name.toLowerCase().includes(q)));
    const active = rows.filter((row) => row.archived_at === null);
    const archived = rows.filter((row) => row.archived_at !== null);
    const { shown, more } = part(req, active);
    return page(view, {
      title: 'Merchants',
      context: `${plural(active.length, 'merchant')} · sellers, platforms and service providers`,
      back: '/more',
      fab: ['/merchants/new', 'Add merchant'],
      body: html`<form action="/merchants" role="search">${ui.field(Fields.from({ q: query(req, 'q') }), 'q', 'Search merchants', { type: 'search' })}</form>
${active.length > 0 ? html`${ui.group(...shown.map(line))}${more}` : ui.empty('store', q === '' ? 'No merchants yet' : 'No matching merchant', q === '' ? 'Add the shops, websites and services you buy from.' : 'Check the spelling, or add it as a new merchant.')}
${archivedList(archived.length, ui.group(...archived.map(line)))}`,
    });
  });

  const merchantForm = (path: string, title: string, isNew: boolean) =>
    web.form<M.PlatformRow | null>(router, path, {
      load: (req) => (isNew ? null : record(context.engine().data.platform, req, 'That merchant')),
      initial: (row) =>
        Fields.from({ id: row?.id ?? newId(), name: row?.name, website: row?.website, description: row?.description }),
      render: (view, row, v) => {
        const image = row && logo(view.engine, row);
        return page(view, {
          title,
          context: 'A seller, platform or service provider.',
          back: '/merchants',
          body: html`${row?.archived_at && ui.banner('This merchant is archived. Past purchases keep it, but it is hidden when adding expenses.')}${form(
            view,
            row ? `/merchants/${row.id}/edit` : '/merchants/new',
            html`${ui.hidden('id', v.text('id'))}${formError(v)}${ui.field(v, 'name', 'Name', { required: true })}
${ui.field(v, 'website', 'Website (optional)', { extra: { inputmode: 'url', autocapitalize: 'none' }, hint: 'For example, https://www.amazon.in' })}
${ui.field(v, 'description', 'Description (optional)', { rows: 3 })}
${ui.section('Logo (optional)')}${image && html`<img class="logo" src="${image}" alt="Current logo">`}
<label class="f file"><span>${image ? 'Replace the logo' : 'Choose an image'}</span><input type="file" name="files" accept="image/*"></label>${ui.actions(ui.submit('Save merchant'))}`,
            { files: true },
          )}${row && archiveButton(view, 'merchants', row, 'merchant')}`,
        });
      },
      save: async (row, fields, _req, uploads) => {
        await withFiles(context, uploads.slice(0, 1), ([file]) => {
          if (file && file.type !== 'IMAGE') fields.fail('files', 'Choose an image');
          context.writer.savePlatform({
            id: row?.id ?? fields.id(),
            name: fields.required('name', 'Enter a name'),
            website: readWebsite(fields),
            description: fields.optional('description'),
            logo: file ?? null,
          });
        });
        return { to: '/merchants', flash: 'Merchant saved' };
      },
    });
  merchantForm('/merchants/new', 'Add merchant', true);
  merchantForm('/merchants/:id/edit', 'Edit merchant', false);
  archiving('merchants', 'platform', 'Merchant');

  // Items ----------------------------------------------------------------------------------------------------------------

  web.get(router, '/items', (view, req) => {
    const { data } = view.engine;
    const q = query(req, 'q').toLowerCase();
    const line = (row: M.Item): Html => {
      const photo = row.attachmentIds.flatMap((id) => data.attachment.get(id) ?? []).find((file) => listImage(file) !== null);
      return ui.row({
        title: row.name,
        sub: [row.company, M.ITEM_TYPE[row.category], row.categoryIds[0] && data.categoryName(row.categoryIds[0])]
          .filter(Boolean)
          .join(' · '),
        ...withImage(photo ? listImage(photo) : null, categoryIcon(data.category.get(row.categoryIds[0] ?? '')?.icon)),
        href: `/items/${row.id}`,
      });
    };
    const rows = byName(
      data.items.filter((row) =>
        `${row.name} ${row.company ?? ''} ${row.categoryIds.map((id) => data.categoryPath(id)).join(' ')}`
          .toLowerCase()
          .includes(q),
      ),
    );
    const active = rows.filter((row) => row.archived_at === null);
    const archived = rows.filter((row) => row.archived_at !== null);
    const { shown, more } = part(req, active);
    return page(view, {
      title: 'Item catalog',
      context: `${plural(active.length, 'item')} you have bought or saved`,
      back: '/more',
      fab: ['/items/new', 'Add item'],
      body: html`<form action="/items" role="search">${ui.field(Fields.from({ q: query(req, 'q') }), 'q', 'Search items', { type: 'search' })}</form>
${active.length > 0 ? html`${ui.group(...shown.map(line))}${more}` : ui.empty('box', q === '' ? 'No items yet' : 'No matching item', q === '' ? 'Items you add to an expense are kept here for next time.' : 'Try another word.')}
${archivedList(archived.length, ui.group(...archived.map(line)))}`,
    });
  });

  const itemForm = (path: string, title: string, isNew: boolean) =>
    web.form<M.Item | null>(router, path, {
      load: (req) => (isNew ? null : record(context.engine().data.item, req, 'That item')),
      initial: (row) => Fields.from({ id: row?.id ?? newId(), ...itemValues(row) }),
      render: (view, row, v) =>
        page(view, {
          title,
          context: 'What it is, apart from any one purchase.',
          back: row ? `/items/${row.id}` : '/items',
          body: form(
            view,
            row ? `/items/${row.id}/edit` : '/items/new',
            html`${ui.hidden('id', v.text('id'))}${formError(v)}${itemFields(v, view.engine)}${ui.actions(ui.submit('Save item'))}`,
          ),
        }),
      save: (row, fields) => {
        const id = context.writer.saveItem(readItem(fields, row?.id ?? fields.id(), '', row?.categoryIds.slice(1) ?? []));
        return { to: `/items/${id}`, flash: 'Item saved' };
      },
    });
  itemForm('/items/new', 'Add item', true);
  itemForm('/items/:id/edit', 'Edit item', false);
  archiving('items', 'item', 'Item');

  web.get(router, '/items/:id', (view, req) => {
    const { engine } = view;
    const { data } = engine;
    const row = record(data.item, req, 'That item');
    const measure = (value: number | null, unit: M.Unit | null): string =>
      `${formatQuantity(value ?? 0)} ${unit ? M.UNIT_SYMBOL[unit] : ''}`;
    const purchases = data.expenses
      .filter((expense) => expense.lines.some((line) => line.item_id === row.id))
      .toArray()
      .sort((a, b) => compare(b.date, a.date));
    const { shown, more } = part(req, purchases);
    return page(view, {
      title: row.name,
      context: [row.company, M.ITEM_TYPE[row.category]].filter(Boolean).join(' · '),
      back: '/items',
      tools: tool(`/items/${row.id}/edit`, 'Edit item', 'edit'),
      body: html`${row.archived_at !== null && ui.banner('Archived: hidden when choosing items. Past purchases keep it.')}
${ui.details(
  ['Catalog category', row.categoryIds.map((id) => data.categoryPath(id)).join(', ') || 'None'],
  ['Item type', M.ITEM_TYPE[row.category]],
  ['Necessity', M.NECESSITY[row.necessity]],
  ['Planning', M.PREDICTABILITY[row.predictability]],
  ['Frequency', M.FREQUENCY[row.frequency]],
  row.weight !== null && ['Weight', measure(row.weight, row.weight_unit)],
  row.size !== null && ['Size', measure(row.size, row.size_unit)],
  row.valid_until !== null && ['Valid until', formatDay(row.valid_until.slice(0, 10))],
  row.description !== null && ['Notes', row.description],
)}
${ui.section('Purchases', plural(purchases.length, 'purchase'))}${
  purchases.length === 0
    ? ui.banner('Not bought yet.')
    : html`${ui.group(
        ...shown.flatMap((expense) =>
          expense.lines
            .filter((line) => line.item_id === row.id)
            .map((line) => {
              const total = lineTotal(line.quantity, line.unit_price_minor, line.discount_minor);
              return ui.row({
                title: expense.title,
                sub: `${formatDay(expense.date.slice(0, 10))} · ${formatQuantity(line.quantity)} bought`,
                icon: 'bag',
                href: `/expenses/${expense.id}`,
                amount: total === null ? null : formatMoney(total, line.currency ?? engine.currency),
              });
            }),
        ),
      )}${more}`
}
${attachmentsSection(view, 'ITEM', row.id)}${archiveButton(view, 'items', row, 'item')}`,
    });
  });
}
