import type { Router } from 'express';
import { SCOPES } from '../agent/access.js';
import { FILE_KIND, FILE_STATUS, type FileRow } from '../agent/files.js';
import { consentRoutes, mcpUrl } from '../agent/oauth.js';
import { coverage } from '../agent/status.js';
import { formatDateTime, formatRange } from '../time.js';
import { type Html, html } from '../views/html.js';
import { page, postButton } from '../views/layout.js';
import * as ui from '../views/ui.js';
import { notFound, param, type Web } from '../web/http.js';
import { part, plural } from './common.js';

/** Who may use the ledger through MCP, and what they brought. */
export function agentPages(web: Web, router: Router): void {
  const { context } = web;
  const { agents } = context.auth;
  consentRoutes(web, router);

  web.get(router, '/agents', (view) => {
    const { zone, data } = view.engine;
    const connected = agents.agents();
    const url = mcpUrl(context);
    const files = context.imports.counts();
    const total = files.reduce((sum, row) => sum + row.files, 0);
    const done = files.filter((row) => row.status === 'done').reduce((sum, row) => sum + row.files, 0);
    const accounts = data.sources.flatMap((row) => coverage(context, row, zone) ?? []);
    return page(view, {
      title: 'AI agents',
      context: 'Let an assistant such as Claude enter your statements, orders and receipts',
      back: '/more',
      body: html`${ui.section('Connect')}
${ui.details(['Address', html`<code>${url}</code>`], ['Claude Code', html`<code>claude mcp add --transport http expenses ${url}</code>`])}
${ui.banner('In the Claude app, add the address as a custom connector instead. A page of this site then asks whether to let it in.')}
${ui.banner('Then open the folder with your documents in Claude and say: “Import everything in this folder into my expenses. Read the import guide first.”')}
${ui.section('Connected', connected.length > 0 && plural(connected.length, 'agent'))}
${
  connected.length === 0
    ? ui.banner('None yet.')
    : ui.group(
        ...connected.map((agent) =>
          ui.row({
            title: agent.name,
            sub: [
              agent.scope.includes(SCOPES.write) ? 'Reads and changes' : 'Only reads',
              agent.last_used_at ? `Last here ${formatDateTime(agent.last_used_at, zone)}` : 'Not used yet',
            ].join(' · '),
            icon: 'phone',
            end: postButton(view, `/agents/${agent.id}/disconnect`, 'Disconnect', {
              kind: 'text',
              confirm: `Disconnect ${agent.name}? What it entered stays.`,
            }),
          }),
        ),
      )
}
${
  total > 0 &&
  html`${ui.section('Imports')}${ui.group(
    ui.row({
      title: 'Imported files',
      sub: `${done} of ${plural(total, 'file')} done${context.imports.openCount() > 0 ? ` · ${plural(context.imports.openCount(), 'line')} open` : ''}`,
      icon: 'file',
      href: '/agents/files',
    }),
  )}`
}
${
  accounts.length > 0 &&
  html`${ui.section('Statements')}${ui.group(
    ...accounts.map((row) =>
      ui.row({
        title: row.account,
        sub: [
          `${formatRange({ from: row.from, to: row.to })} · ${plural(row.statements, 'statement')}`,
          row.missing.length > 0 &&
            `Missing: ${row.missing.slice(0, 3).map(formatRange).join(', ')}${row.missing.length > 3 ? ` and ${row.missing.length - 3} more` : ''}`,
          row.first_difference && `Differs by ${row.first_difference.difference} from ${row.first_difference.file}`,
        ]
          .filter(Boolean)
          .join(' · '),
        icon: row.missing.length > 0 || row.first_difference ? 'alert' : 'check',
        href: `/accounts/${row.account_id}`,
      }),
    ),
  )}`
}`,
    });
  });

  web.post(router, '/agents/:id/disconnect', (_fields, req) => {
    agents.disconnect(param(req, 'id'));
    return { to: '/agents', flash: 'Disconnected' };
  });

  web.get(router, '/agents/files', (view, req) => {
    const files = context.imports.files({}, 10_000);
    const { shown, more } = part(req, files);
    const line = (file: FileRow): Html => {
      const { lines } = context.imports.sums(file.id);
      return ui.row({
        title: file.name.split('/').at(-1) ?? file.name,
        sub: [
          file.kind && FILE_KIND[file.kind],
          file.period_from && file.period_to && formatRange({ from: file.period_from, to: file.period_to }),
          lines > 0 && plural(lines, 'line'),
          file.note ?? FILE_STATUS[file.status],
        ]
          .filter(Boolean)
          .join(' · '),
        icon: file.status === 'done' ? 'check' : file.status === 'partial' || file.status === 'failed' ? 'alert' : 'file',
        end:
          lines > 0 &&
          postButton(view, `/agents/files/${file.id}/undo`, 'Undo', {
            kind: 'text',
            confirm: `Undo the import of ${file.name}? Payments that only came from this file are cancelled.`,
          }),
      });
    };
    return page(view, {
      title: 'Imported files',
      context: plural(files.length, 'file'),
      back: '/agents',
      body:
        files.length === 0
          ? ui.empty('file', 'Nothing imported yet', 'Files that an AI agent reads are listed here.')
          : html`${ui.group(...shown.map(line))}${more}`,
    });
  });

  web.form(router, '/agents/files/:id/undo', {
    load: (req) => context.imports.file(param(req, 'id')) ?? notFound('That file'),
    initial: () => notFound(),
    render: () => notFound(),
    save: async (file) => {
      const { cancelled, kept } = await context.importer.undo(file.id);
      return {
        to: '/agents/files',
        flash: `${plural(cancelled, 'transaction')} cancelled${kept > 0 ? `, ${kept} kept because something else also has them` : ''}`,
      };
    },
  });
}
