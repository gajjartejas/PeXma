# PeXma

Personal Expense Manager — self-hosted web app, Android app, and MCP server backed by SQLite.

![PeXma Home](docs/screenshots/home.png)

| Analytics | Accounts |
| --- | --- |
| ![Analytics](docs/screenshots/analytics.png) | ![Accounts](docs/screenshots/accounts.png) |

## Features

- **Ledger & tracking** — expenses, line items, refunds, linked cashback, transfers, and card bill payments.
- **Multiple accounts** — bank accounts, credit cards (with statement/due dates), and cash; tracks **Account** and **Paid via** separately.
- **Analytics & budgets** — inclusive date ranges, Needs / Wants / Subscriptions filters, weekly trends, category breakdowns, and monthly budgets.
- **Sync & portability** — offline-first Android ↔ Web sync, nightly backups, and full ZIP exports/restores with attachments.
- **Privacy first** — single-password auth (scrypt), no third-party scripts, read-only Docker container, and encrypted Android backups.

## Mobile App (Android)

Native Kotlin / Jetpack Compose app (`android/`) that works offline and syncs with your web server over HTTPS.

- See [android/README.md](android/README.md) for building, testing, and backup setup.

## MCP Server

Built-in MCP endpoint (`/mcp`) with OAuth 2.1 + PKCE so AI assistants (e.g. Claude) can read your ledger, import bank statements/receipts, answer spending questions, and flag due or missing bills.

```bash
claude mcp add --transport http pexma https://your-domain/mcp
```

- OpenAPI 3.1 spec: [web/openapi.json](web/openapi.json)

## Quick Start

**Web (local, Node 22+)**

```bash
cd web
npm ci
npm run local
```

Open `http://localhost:8090/setup` and enter the setup code printed in the terminal.

**Web (Docker)**

```bash
cp .env.example .env   # set DOMAIN
docker compose up -d --build
```

## Docs

- [Web app & self-hosting](web/README.md)
- [Android app](android/README.md)
- [Database schema](database/README.md)
