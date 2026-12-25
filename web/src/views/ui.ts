import type * as M from '../db/model.js';
import { COMMON_CURRENCIES, currencySymbol, formatMoney, type SignStyle } from '../money.js';
import { attrs, type Content, type Html, html } from './html.js';
import { type Icon, icon } from './icons.js';

/** The building blocks every page is made of. */

export const money = (minor: number, currency: string, sign?: SignStyle): string => formatMoney(minor, currency, sign);

export const section = (title: string, end: Content = null): Html => html`<div class="section"><h2>${title}</h2>${end}</div>`;
export const group = (...rows: readonly Content[]): Html => html`<div class="group">${rows}</div>`;
export const iconOf = icon;
export const currencyMark = (code: string): string => currencySymbol(code);
export const link = (href: string, text: string): Html => html`<a href="${href}">${text}</a>`;

export interface RowOptions {
  readonly title: string;
  readonly sub?: Content;
  readonly icon?: Icon;
  readonly image?: string;
  /** What stands in the circle instead of an icon or image: see recordBadge. */
  readonly badge?: Html | null;
  readonly href?: string | null;
  readonly amount?: string | null;
  readonly note?: string | null;
  readonly tone?: 'credit' | 'muted' | 'negative' | null;
  readonly indent?: boolean;
  readonly end?: Content;
}

/** A ledger row: icon, title and supporting line, then the amount with a short label. */
export function row(options: RowOptions): Html {
  const badge = options.badge
    ? html`<span class="badge">${options.badge}</span>`
    : options.image
      ? html`<span class="badge"><img src="${options.image}" alt="" loading="lazy"></span>`
      : options.icon && html`<span class="badge${options.tone === 'credit' ? ' credit' : ''}">${icon(options.icon)}</span>`;
  const end =
    (options.amount ?? options.note) != null &&
    html`<span class="end"><span class="${options.tone ?? ''}">${options.amount}</span>${options.note && html`<small>${options.note}</small>`}</span>`;
  const body = html`${badge}<span class="text"><b>${options.title}</b>${options.sub && html`<small>${options.sub}</small>`}</span>${end}${options.end}`;
  const name = `row${options.indent ? ' indent' : ''}`;
  return options.href ? html`<a class="${name}" href="${options.href}">${body}</a>` : html`<div class="${name}">${body}</div>`;
}

export const details = (...pairs: readonly (readonly [label: string, value: Content] | null | false)[]): Html =>
  html`<dl class="group details">${pairs.map((pair) => pair && html`<div><dt>${pair[0]}</dt><dd>${pair[1]}</dd></div>`)}</dl>`;

export const figure = (label: string, value: Content): Html => html`<div><small>${label}</small>${value}</div>`;
export const figures = (...items: readonly Content[]): Html => html`<div class="figures">${items}</div>`;
export const summary = (label: string, key: string, ...rest: readonly Content[]): Html =>
  html`<div class="summary"><small>${label}</small><div class="key">${key}</div>${rest}</div>`;

export const banner = (content: Content, kind: 'info' | 'error' | 'done' = 'info'): Html =>
  html`<div class="banner ${kind}" role="${kind === 'error' ? 'alert' : 'note'}">${icon(kind === 'error' ? 'alert' : kind === 'done' ? 'check' : 'info')}<div>${content}</div></div>`;
export const empty = (name: Icon, title: string, text: string, ...rest: readonly Content[]): Html =>
  html`<div class="empty"><span class="badge">${icon(name)}</span><h2>${title}</h2><p>${text}</p>${rest}</div>`;
export const pill = (text: string): Html => html`<span class="pill">${text}</span>`;

export const buttonLink = (href: string, text: string, kind: 'primary' | 'plain' | 'text' = 'primary', name?: Icon): Html =>
  html`<a class="button ${kind}" href="${href}">${name && icon(name)}${text}</a>`;
export const chipLink = (href: string, text: string, current = false, name?: Icon): Html =>
  html`<a class="chip" href="${href}"${attrs({ 'aria-current': current ? 'true' : null })}>${name && icon(name)}${text}</a>`;
export const chipLinks = (label: string, ...chips: readonly Content[]): Html =>
  html`<nav class="chips" aria-label="${label}">${chips}</nav>`;

// Form fields ------------------------------------------------------------------------------------------------------------

/** What a form was last filled in with, and the field that was refused. */
export interface Values {
  text(name: string): string;
  has(name: string, value: string): boolean;
  readonly error: { readonly field: string | null; readonly message: string } | null;
}

export interface FieldOptions {
  readonly type?: 'text' | 'date' | 'password' | 'url' | 'search' | 'file' | 'number';
  readonly hint?: string | null | undefined;
  readonly required?: boolean;
  readonly currency?: string;
  readonly disabled?: boolean;
  readonly rows?: number;
  readonly redraw?: boolean;
  readonly extra?: Readonly<Record<string, string | number | boolean | null>>;
}

export function field(v: Values, name: string, label: string, options: FieldOptions = {}): Html {
  const bad = v.error?.field === name;
  const hint = bad ? v.error.message : options.hint;
  const shared = {
    name,
    disabled: options.disabled ?? false,
    required: options.required ?? false,
    'aria-invalid': bad ? 'true' : null,
    'data-redraw': options.redraw ?? false,
    ...options.extra,
  };
  const control = options.rows
    ? html`<textarea${attrs({ ...shared, rows: options.rows })}>${v.text(name)}</textarea>`
    : html`<input${attrs({
        ...shared,
        type: options.type ?? 'text',
        value: options.type === 'password' || options.type === 'file' ? null : v.text(name),
        ...(options.currency !== undefined && { inputmode: 'decimal', autocomplete: 'off' }),
      })}>`;
  const text = options.currency === undefined ? label : `${label} (${currencySymbol(options.currency).trim()})`;
  return html`<label class="f${bad ? ' bad' : ''}"><span>${text}</span>${control}${hint && html`<small>${hint}</small>`}</label>`;
}

export type Option = readonly [value: string, label: string];
export const optionsOf = (labels: Readonly<Record<string, string>>): Option[] => Object.entries(labels);
export const currencyOptions = (current?: string): Option[] =>
  [...new Set([...COMMON_CURRENCIES, ...(current ? [current] : [])])].map((code) => [
    code,
    `${code} · ${currencySymbol(code).trim()}`,
  ]);

export function select(
  v: Values,
  name: string,
  label: string,
  options: readonly Option[],
  extra: Omit<FieldOptions, 'type' | 'rows' | 'currency'> = {},
): Html {
  const bad = v.error?.field === name;
  const hint = bad ? v.error.message : extra.hint;
  const current = v.text(name);
  return html`<label class="f${bad ? ' bad' : ''}"><span>${label}</span><select${attrs({
    name,
    disabled: extra.disabled ?? false,
    required: extra.required ?? false,
    'aria-invalid': bad ? 'true' : null,
    'data-redraw': extra.redraw ?? false,
  })}>${options.map(([value, text]) => html`<option${attrs({ value, selected: value === current })}>${text}</option>`)}</select>${hint && html`<small>${hint}</small>`}</label>`;
}

/** Chips backed by radio buttons (one choice) or checkboxes (several). */
export const chips = (
  v: Values,
  name: string,
  label: string,
  options: readonly Option[],
  kind: 'radio' | 'checkbox' = 'radio',
  redraw = false,
): Html =>
  html`<fieldset class="chips"><legend>${label}</legend>${options.map(
    ([value, text]) =>
      html`<label class="chip"><input${attrs({
        type: kind,
        name,
        value,
        checked: v.has(name, value),
        'data-redraw': redraw,
      })}>${text}</label>`,
  )}</fieldset>`;

export const toggle = (v: Values, name: string, label: string, hint?: string, redraw = false): Html =>
  html`<label class="switch"><input${attrs({ type: 'checkbox', name, value: '1', checked: v.has(name, '1'), 'data-redraw': redraw })}><span>${label}${hint && html`<small class="label">${hint}</small>`}</span></label>`;

export const pair = (...fields: readonly Content[]): Html => html`<div class="pair">${fields}</div>`;
export const hidden = (name: string, value: string): Html => html`<input type="hidden" name="${name}" value="${value}">`;

/** A button that redraws the form, such as Add item. It saves nothing. */
export const redrawButton = (action: string, text: string, name?: Icon): Html =>
  html`<button class="button text" name="action" value="${action}" formnovalidate data-redraw>${name && icon(name)}${text}</button>`;
export const submit = (text: string): Html => html`<button class="button">${text}</button>`;
export const actions = (...items: readonly Content[]): Html => html`<div class="actions">${items}</div>`;

/** Weekly bars around a zero line, drawn as SVG so the chart needs no script. */
export function barChart(
  bars: readonly { readonly label: string; readonly value: number; readonly text: string }[],
  title: string,
): Html {
  const width = Math.max(320, bars.length * 72);
  const top = Math.max(0, ...bars.map((bar) => bar.value));
  const bottom = Math.min(0, ...bars.map((bar) => bar.value));
  const scale = 110 / Math.max(1, top - bottom);
  const zero = 22 + top * scale;
  const step = width / Math.max(1, bars.length);
  return html`<svg class="chart" viewBox="0 0 ${width} 176" role="img" aria-label="${title}: ${bars.map((bar) => `${bar.label} ${bar.text}`).join(', ')}">
${bars.map((bar, index) => {
  const x = step * (index + 0.5);
  const height = Math.max(bar.value === 0 ? 0 : 2, Math.abs(bar.value) * scale);
  const y = bar.value >= 0 ? zero - height : zero;
  return html`<rect class="${bar.value < 0 ? 'minus' : ''}" x="${(x - 16).toFixed(1)}" y="${y.toFixed(1)}" width="32" height="${height.toFixed(1)}" rx="4"/><text x="${x.toFixed(1)}" y="${(bar.value >= 0 ? y - 6 : y + height + 12).toFixed(1)}">${bar.text}</text><text x="${x.toFixed(1)}" y="170">${bar.label}</text>`;
})}<line x1="0" x2="${width}" y1="${zero.toFixed(1)}" y2="${zero.toFixed(1)}"/></svg>`;
}

export const sourceName = (source: M.SourceRow | undefined): string =>
  source ? (source.masked_number ? `${source.name} ··\u00A0${source.masked_number}` : source.name) : 'Account';
export const balanceLabel = (source: M.SourceRow): string => (source.balance_kind === 'LIABILITY' ? 'Amount owed' : 'Balance');
