import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { afterAll, beforeAll, describe, expect, it } from 'vitest';
import { emojiIn, isEmoji } from '../src/routes/recordIcon.js';
import { RECORD_ICONS, recordIcon } from '../src/views/recordIcons.js';
import { type Browser, TestServer } from './server.js';

const PNG = Buffer.from(
  'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==',
  'base64',
);

describe('the icons to choose from', () => {
  it('are the same as in the phone app', () => {
    const shared = JSON.parse(readFileSync(join(import.meta.dirname, '../../shared/icons.json'), 'utf8')) as unknown;
    expect(
      RECORD_ICONS.map(({ group, icons }) => ({ group, icons: icons.map(([name, label, words]) => [name, label, words]) })),
    ).toEqual(shared);
    expect(recordIcon('not_an_icon')).toBeUndefined();
  });

  it('are told from emoji and words', () => {
    for (const emoji of ['🍕', '☕', '❤️', '🇮🇳', '₹', '👨‍👩‍👧']) expect(isEmoji(emoji), emoji).toBe(true);
    for (const word of ['coffee', '', '7', 'local_cafe', 'चाय', 'a🍕']) expect(isEmoji(word), word).toBe(false);
    expect(emojiIn('pizza 👨‍👩‍👧☕')).toBe('👨‍👩‍👧');
    expect(emojiIn('pizza')).toBeNull();
  });
});

describe('icons on the web', () => {
  let server: TestServer;
  let web: Browser;
  const one = <T>(sql: string): T => server.context.sql.one<T>(sql) as T;

  beforeAll(async () => {
    server = await TestServer.start();
    web = await server.signedIn();
  });
  afterAll(() => server.stop());

  /** Sends a form with a picture, as a browser does. */
  async function upload(path: string, fields: Record<string, string>, content: Buffer, type = 'image/png'): Promise<number> {
    const page = await web.get(path);
    const body = new FormData();
    const token = /name="_csrf" value="([^"]+)"/.exec(page.body)?.[1] ?? '';
    const id = /name="id" value="([^"]+)"/.exec(page.body)?.[1] ?? '';
    for (const [name, value] of Object.entries({ _csrf: token, id, iconKind: 'picture', ...fields })) body.append(name, value);
    body.append('files', new Blob([new Uint8Array(content)], { type }), 'My logo.png');
    return (await web.request(path, { method: 'POST', body })).status;
  }

  it('keeps an icon, an emoji and a picture for every kind of record', async () => {
    await web.save('/categories/new', { name: 'Tea', iconKind: 'icon', icon: 'local_cafe' });
    await web.save('/methods/new', { name: 'PhonePe', iconKind: 'emoji', emoji: 'like 📱 this' });
    await web.save('/items/new', { name: 'Kettle', iconKind: 'icon', icon: 'kitchen_that_is_not_there' }).then(
      () => expect.fail('An unknown icon was accepted'),
      () => null,
    );
    expect(await upload('/merchants/new', { name: 'Chroma', website: '', description: '' }, PNG)).toBe(303);
    expect(await upload('/accounts/new', { name: 'Bank', type: 'BANK_ACCOUNT', currency: 'INR', opening: '100' }, PNG)).toBe(303);
    expect(one("SELECT icon, icon_attachment_id FROM category WHERE name = 'Tea'")).toEqual({
      icon: 'local_cafe',
      icon_attachment_id: null,
    });
    expect(one("SELECT icon FROM payment_method WHERE name = 'PhonePe'")).toEqual({ icon: '📱' });
    const logo = one<{ id: string }>("SELECT logo_attachment_id AS id FROM platform WHERE name = 'Chroma'").id;
    const bank = one<{ id: string }>("SELECT icon_attachment_id AS id FROM payment_source WHERE name = 'Bank'").id;

    expect((await web.get('/merchants')).body).toContain(`/attachments/${logo}/file`);
    expect((await web.get('/accounts')).body).toContain(`/attachments/${bank}/file`);
    expect((await web.get('/methods')).body).toContain('📱');
    expect((await web.get('/categories')).body).toContain(recordIcon('local_cafe')?.[3]);
  });

  it('keeps the icon when something else changes, and takes it away when asked', async () => {
    const { id } = one<{ id: string }>("SELECT id FROM platform WHERE name = 'Chroma'");
    const logo = (): unknown => one(`SELECT icon, logo_attachment_id IS NOT NULL AS has FROM platform WHERE id = '${id}'`);
    await web.save(`/merchants/${id}/edit`, { name: 'Croma' });
    expect(logo()).toEqual({ icon: null, has: 1 });
    await web.save(`/merchants/${id}/edit`, { iconKind: 'icon', icon: 'storefront' });
    expect(logo()).toEqual({ icon: 'storefront', has: 0 });
    await web.save(`/merchants/${id}/edit`, { iconKind: 'none' });
    expect(logo()).toEqual({ icon: null, has: 0 });
  });

  it('keeps an icon that only a newer version knows', async () => {
    const { id } = one<{ id: string }>("SELECT id FROM category WHERE name = 'Tea'");
    server.context.sql.run("UPDATE category SET icon = 'from_the_future' WHERE id = ?", id);
    await web.save(`/categories/${id}/edit`, { name: 'Green tea' });
    expect(one(`SELECT name, icon FROM category WHERE id = '${id}'`)).toEqual({ name: 'Green tea', icon: 'from_the_future' });
    await web.save(`/categories/${id}/edit`, { name: 'Tea', iconKind: 'icon', icon: 'local_cafe' });
  });

  it('refuses what is not a small picture, and leaves nothing behind', async () => {
    const files = server.context.files.ids().length;
    expect(await upload('/categories/new', { name: 'A', type: 'EXPENSE' }, Buffer.alloc(300_001, 1))).toBe(422);
    expect(await upload('/categories/new', { name: 'B', type: 'EXPENSE' }, Buffer.from('<svg/>'), 'image/svg+xml')).toBe(422);
    expect((await web.submit('/categories/new', { name: 'C', iconKind: 'picture' })).status).toBe(422);
    expect((await web.submit('/categories/new', { name: 'D', iconKind: 'emoji', emoji: 'word' })).status).toBe(422);
    expect(server.context.files.ids()).toHaveLength(files);
    expect(one("SELECT count(*) AS n FROM category WHERE name IN ('A', 'B', 'C', 'D')")).toEqual({ n: 0 });
  });

  it('shows a purchase with the icon of its merchant, or else of its category', async () => {
    const { id: account } = one<{ id: string }>("SELECT id FROM payment_source WHERE name = 'Bank'");
    const { id: tea } = one<{ id: string }>("SELECT id FROM category WHERE name = 'Tea'");
    const { id: shop } = one<{ id: string }>("SELECT id FROM platform WHERE name = 'Croma'");
    const { writer } = server.context;
    const at = new Date().toISOString();
    const [expenseId, transactionId] = ['11111111-1111-4111-8111-111111111111', '22222222-2222-4222-8222-222222222222'];
    writer.postPurchase({
      ...{ expenseId, transactionId, title: 'Masala chai', date: at.slice(0, 10), amount: 1000, currency: 'INR' },
      ...{ posting: { at, posted: true }, sourceId: account, methodId: null, billed: null, platformId: shop, newPlatform: null },
      ...{
        description: null,
        categoryIds: [tea],
        split: null,
        classification: null,
        isSubscription: null,
        lines: [],
        attachments: [],
      },
    });
    const row = (): string => /<a class="row"[^>]*>((?!<\/a>).)*Masala chai/s.exec(home)?.[0] ?? '';
    let home = (await web.get('/')).body;
    expect(row()).toContain(recordIcon('local_cafe')?.[3]);
    await web.save(`/merchants/${shop}/edit`, { iconKind: 'emoji', emoji: '🫖' });
    home = (await web.get('/')).body;
    expect(row()).toContain('🫖');
  });
});
