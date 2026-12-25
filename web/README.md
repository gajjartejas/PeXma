# Expense tracker web app

This is the web version of the Android app, for desktop and mobile browsers. It also keeps your phone and the web in sync. It runs in Docker with its own SQLite database, and one password protects it.

## Put it online

You need a server with Docker and Docker Compose, and a domain name that points to the server’s IP address. Ports 80 and 443 must be open.

1. Copy the project to the server. Only `compose.yaml`, `.dockerignore`, `web/` and `database/` are needed. Run this from the project folder, with your own server address:

   ```bash
   rsync -av --exclude node_modules --exclude dist --exclude data compose.yaml .dockerignore .env.example web database you@your-server:expenses/
   ```

2. On the server, create the settings file and enter your domain in it:

   ```bash
   cd expenses && cp .env.example .env && nano .env
   ```

3. Start it. The first start takes a few minutes, and Caddy gets the HTTPS certificate by itself.

   ```bash
   docker compose up -d --build
   ```

4. Find the setup code:

   ```bash
   docker compose logs app | grep "Setup code"
   ```

5. Open `https://your-domain/setup`, enter the code and choose a password of at least 10 characters. The code proves that you run the server, so nobody else can claim it first.

## Connect your phone

In the phone app, open **More → Settings and appearance → Sync with your web app**. Enter your domain and the web password. The phone uses the password once and does not keep it.

The phone syncs when you open the app, a few seconds after you save, every hour while online, and when you tap **Sync now**. It always works offline. If a record was changed on both sides, the latest change replaces the earlier one. Both changes stay in the audit history.

The first sync of a large ledger takes a few minutes: about five for 100,000 purchases on a fast connection. If it is interrupted, it goes on where it stopped.

If you lose a phone, remove it on the web under **More → Settings → Phones**. It can no longer sync, but the copy already on that phone stays there.

## Let an AI agent enter your documents

The server speaks MCP, so an assistant such as Claude can read your ledger and enter statements, card bills, orders, payment app exports, receipts and e-mails for you. It signs in with OAuth: a page of your own site asks whether to let it in, and it never sees your password. **More → AI agents** shows who is connected, what was imported and which statements are missing.

In Claude Code, on the computer that has your documents:

```bash
claude mcp add --transport http expenses https://your-domain/mcp
```

Then start `claude` in the folder with the documents, type `/mcp`, choose **expenses** and sign in. In the Claude app, add `https://your-domain/mcp` as a custom connector. Then say:

> Import everything in this folder into my expenses. Read the import guide first.

**Many years at once.** The assistant writes a small script for each kind of file and sends the lines in bulk, so thousands of files do not pass through the conversation. It can stop and go on another day: the server knows each file by its content and each line by its key, so nothing is entered twice.

**Each payment counts once.** The same payment can be in an order, a payment app and a statement, in any order. The server matches them by reference number, or by account, amount, date and payee, and adds what each document knows. When it cannot tell, the line waits for a decision.

**Checks.** The lines of a statement must add up to its balances. For every account the server says which months are missing and from which statement on the ledger differs.

**Ask about your money.** The assistant can filter by period, account, merchant, category, item, amount and more, leave things out, and compare two periods. The server adds everything up by the same rules as the app. For example:

> - How much did I spend on my credit cards last month, without Amazon?
> - How much went into my PPF account in the last three months?
> - Which spending went up compared with last year?
> - Which recharges and bills are due or overdue, such as electricity and gas?

Answers are only as complete as the ledger. The assistant can tell you which statements are missing. It also doesn't know who is a friend, so name the person.

Bills that were paid regularly are found by themselves, also when the amount differs each month. A bill counts as overdue only if the ledger has later payments from the same account. Otherwise the statement may simply be missing, and the assistant says so.

**Undo.** **More → AI agents → Imported files** takes back a single file. Payments that something else also shows stay. Nothing is ever deleted: a cancelled entry stays in the history and counts nowhere.

**Try it on your own computer first.** The web app also runs without a domain or Docker, on a Mac or Linux computer with Node 22 or newer. The assistant must run on the same computer, and no other device can reach the app. In the `web` folder:

```bash
npm ci
```

```bash
npm run local
```

It prints a setup code. Open `http://localhost:8090/setup`, enter the code and choose a password. Then connect the assistant to `http://localhost:8090/mcp`. The data is in the `expenses-web-data` folder in your home folder. Press Ctrl+C to stop the app, and use `npm run local` to start it again.

To move the result, use **Export** and restore the file on the phone, which replaces what the phone has. Or download a backup and restore it on your server.

**API description.** `openapi.json` describes the whole agent API in OpenAPI 3.1: signing in, every MCP tool with a real example, and the addresses for scripts. Open it in Swagger UI or Swagger Editor to read it, or import it into Postman to send requests. The app refuses requests from pages of other sites, so **Try it out** does not work in an online editor. After a change to the tools, `npm run openapi` writes the file again. The tests fail until it is up to date.

## Look after it

**Update to a new version.** Copy the files again as in step 1, then run:

```bash
docker compose up -d --build
```

**Back up.** The server copies the ledger every night and keeps 14 copies. They are on the same server, so also use **More → Settings → Download backup** now and then. That file holds the ledger and all receipts.

**Export to read or to keep.** **More → Export** gives a ZIP with spreadsheets, the documents and a database, for all time or for the dates you choose. The phone app can restore an export of all time. To restore this server, use the backup below.

**Restore a downloaded backup.** This replaces everything on the server with the backup:

```bash
docker compose stop app
```

```bash
docker compose run --rm -T --no-deps --entrypoint sh app -c 'cd /data && rm -f ledger.db* imports.db* && tar -xzf -' < expenses-backup-2026-12-24.tar.gz
```

```bash
docker compose start app
```

Then disconnect and connect each phone again. Changes that are newer on a phone return to the server.

**Forgotten password.** Remove it, restart, and use the new setup code from step 4. Your data stays.

```bash
docker compose exec app node dist/reset-password.js && docker compose restart app
```

## Settings

Set these in `.env`. Only `DOMAIN` is required.

| Name | Meaning | Default |
| --- | --- | --- |
| `DOMAIN` | The address people open, without `https://` | none |
| `DEFAULT_TIME_ZONE` | Time zone of a new ledger. You can change it later in the app. | `Asia/Kolkata` |
| `MAX_UPLOAD_MB` | The largest single file it accepts, of any type. Larger ones stay on the phone. | `100` |
| `BACKUPS_KEPT` | Nightly copies of the ledger to keep, without its files. A copy is about 4 MB for every 1,000 purchases. | `14` |
| `HTTP_PORT`, `HTTPS_PORT` | Ports on the server | `80`, `443` |

**Behind your own proxy.** If something else already handles HTTPS, set `SITE_ADDRESS=:80`, `PUBLIC_URL=https://your-domain` and a free `HTTP_PORT`, and point your proxy at that port. `PUBLIC_URL` must be exactly the address in the browser, because the app refuses changes from any other.

## What protects your data

- The password is stored only as a scrypt hash, and 10 wrong tries block an address for 15 minutes.
- Phones hold a token that you can revoke, encrypted by the Android Keystore. Release builds of the app connect over HTTPS only.
- Pages allow no outside scripts and cannot be framed. Changes need a token from the app’s own pages.
- AI agents get tokens of their own through OAuth 2.1 with PKCE. Access tokens last an hour, only hashes are stored, and **Disconnect** ends access at once. An agent can be limited to reading.
- Uploaded files never run as web pages. Types that are not photos or PDFs are only downloaded. HEIC photos from phones are shown as a JPEG copy.
- The app runs without root rights on a read-only filesystem, and only Caddy is reachable from outside.

## Work on the code

```bash
npm install && PUBLIC_URL=http://localhost:3000 npm run dev
```

```bash
npm run typecheck && npm run lint && npm test
```

- `src/ledger` writes records and enforces the ledger rules. `src/reporting` calculates every total. Both follow the Kotlin code in `../android`.
- `../shared/ledger-cases.json` holds cases that both apps must pass. Add a case there when you change a rule.
- `src/sync` is the phone API. `src/routes` holds the pages, and `src/views` their building blocks.
- Every form works without JavaScript. `src/public/app.js` only saves page loads.
