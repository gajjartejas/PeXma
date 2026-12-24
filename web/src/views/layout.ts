import type { Engine, Filter } from '../reporting/engine.js';
import type { DateRange, LocalDate } from '../time.js';
import { attrs, type Content, type Html, html } from './html.js';
import { type Icon, icon } from './icons.js';
import { banner } from './ui.js';

export interface Assets {
  readonly css: string;
  readonly js: string;
}

/** What every signed-in page can use. */
export interface View {
  readonly engine: Engine;
  readonly csrf: string;
  readonly theme: 'system' | 'light' | 'dark';
  readonly flash: string | null;
  readonly assets: Assets;
  /** The From/To range and filters shared by Home, Expenses and Analytics, remembered per browser. */
  readonly range: DateRange;
  readonly filter: Filter;
  readonly today: LocalDate;
}

const TABS = [
  ['home', '/', 'Home', 'home'],
  ['expenses', '/expenses', 'Expenses', 'receipt'],
  ['analytics', '/analytics', 'Analytics', 'chart'],
  ['accounts', '/accounts', 'Accounts', 'wallet'],
  ['more', '/more', 'More', 'more'],
] as const satisfies readonly (readonly [string, string, string, Icon])[];
export type Tab = (typeof TABS)[number][0];

export interface Page {
  readonly title: string;
  readonly context?: Content;
  /** Where the back arrow leads. Tab pages have none. */
  readonly back?: string;
  readonly tab?: Tab;
  readonly tools?: Content;
  readonly fab?: readonly [href: string, text: string];
  readonly body: Content;
}

const shell = (assets: Assets, theme: View['theme'], title: string, body: Content, kind = ''): Html => html`<!doctype html>
<html lang="en"${attrs({ 'data-theme': theme === 'system' ? null : theme })}><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1, viewport-fit=cover">
<title>${title} · My Expenses</title><meta name="robots" content="noindex"><meta name="color-scheme" content="light dark">
<link rel="stylesheet" href="${assets.css}"><link rel="icon" href="/icon.svg" type="image/svg+xml"><link rel="manifest" href="/manifest.webmanifest"><script src="${assets.js}" defer></script></head>
<body class="${kind}">${body}</body></html>`;

export function page(view: View, options: Page): Html {
  return shell(
    view.assets,
    view.theme,
    options.title,
    html`<a class="skip" href="#main">Skip to content</a>
<nav class="nav" aria-label="Main">${TABS.map(([id, href, label, name]) => html`<a href="${href}"${attrs({ 'aria-current': options.tab === id ? 'page' : null })}><span>${icon(name)}</span>${label}</a>`)}</nav>
<main id="main"><div class="bar">${options.back && html`<a class="icon" href="${options.back}" aria-label="Back">${icon('back')}</a>`}<span class="grow"></span>${options.tools}</div>
<header class="title"><h1>${options.title}</h1>${options.context && html`<p class="context">${options.context}</p>`}</header>
<div class="stack">${view.flash && banner(view.flash, 'done')}${options.body}</div></main>
${options.fab && html`<a class="fab" href="${options.fab[0]}">${icon('add')}${options.fab[1]}</a>`}`,
    options.tab ? 'rail tabs' : 'rail',
  );
}

/** Pages before signing in, and error pages: no navigation. */
export const barePage = (assets: Assets, title: string, context: Content, body: Content): Html =>
  shell(
    assets,
    'system',
    title,
    html`<main id="main" class="login"><header class="title"><h1>${title}</h1>${context && html`<p class="context">${context}</p>`}</header><div class="stack">${body}</div></main>`,
  );

export const tool = (href: string, label: string, name: Icon): Html =>
  html`<a class="icon" href="${href}" aria-label="${label}" title="${label}">${icon(name)}</a>`;

/** A form that posts, with its request token. */
export const form = (
  view: View,
  action: string,
  body: Content,
  options: { readonly files?: boolean; readonly confirm?: string; readonly plain?: boolean } = {},
): Html =>
  html`<form method="post"${attrs({
    action,
    class: options.plain ? null : 'stack',
    enctype: options.files ? 'multipart/form-data' : null,
    'data-confirm': options.confirm ?? null,
  })}><input type="hidden" name="_csrf" value="${view.csrf}">${body}</form>`;

/** A single button that posts straight away. */
export const postButton = (
  view: View,
  action: string,
  text: string,
  options: { readonly confirm?: string; readonly kind?: 'primary' | 'plain' | 'text'; readonly icon?: Icon } = {},
): Html =>
  form(
    view,
    action,
    html`<button class="button ${options.kind ?? 'plain'}">${options.icon && icon(options.icon)}${text}</button>`,
    { plain: true, ...(options.confirm && { confirm: options.confirm }) },
  );
