import { mkdtempSync, readdirSync, readFileSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { afterAll, beforeAll, describe, expect, it } from 'vitest';
import { guessTag } from '../src/db/model.js';
import { type Browser, formFields, TestServer } from './server.js';

/** Stands in for libheif's program: "photo" becomes two pictures, as for a file that holds several, and anything else fails. */
const CONVERTER = `#!/bin/sh
[ "$1" = --version ] && exit 0
[ "$1 $2 $3" = "--quiet -q 82" ] || exit 2
grep -q '^photo' "$4" || { echo part > "$5"; exit 1; }
printf 'first jpeg' > "\${5%.jpg}-1.jpg"; printf 'second' > "\${5%.jpg}-2.jpg"
`;

const signedIn = async (server: TestServer): Promise<Browser> => {
  const web = await server.signedIn();
  await web.save('/accounts/new?type=DIGITAL_WALLET', { name: 'Wallet' });
  return web;
};

/** Adds an expense with one file. */
const upload = async (
  web: Browser,
  name: string,
  type: string,
  content: string,
  fields: Record<string, string> = {},
): Promise<void> => {
  const page = await web.get('/expenses/new');
  const form = new FormData();
  for (const [key, value] of Object.entries(formFields(page.body, '/expenses/new'))) form.set(key, value[0] ?? '');
  form.set('amount', '10');
  form.set('title', name);
  for (const [key, value] of Object.entries(fields)) form.set(key, value);
  form.append('files', new Blob([content], { type }), name);
  const saved = await web.request('/expenses/new', { method: 'POST', body: form });
  expect(saved.status).toBe(303);
};

describe('files of every type', () => {
  let server: TestServer;
  let web: Browser;
  const file = (name: string) => {
    const found = server.context.engine().data.attachments.find((one) => one.file_name === name);
    if (!found) throw new Error(`${name} was not saved`);
    return found;
  };

  beforeAll(async () => {
    const program = join(mkdtempSync(join(tmpdir(), 'heif-')), 'heif-dec');
    writeFileSync(program, CONVERTER, { mode: 0o755 });
    server = await TestServer.start({ heifDec: program });
    web = await signedIn(server);
  });
  afterAll(() => server.stop());

  it('lets any file be chosen', async () => {
    const [input] = /<input type="file"[^>]*>/.exec((await web.get('/expenses/new')).body) ?? [];
    expect(input).toContain('multiple');
    expect(input).not.toContain('accept');
  });

  it('shows a HEIC photo as a JPEG copy and keeps the original', async () => {
    await upload(web, 'IMG_1.HEIC', '', 'photo from a phone'); // Some browsers do not know the type.
    const { id, mime_type, type } = file('IMG_1.HEIC');
    expect({ mime_type, type }).toEqual({ mime_type: 'image/heic', type: 'IMAGE' });
    const page = (await web.get(`/attachments/${id}`)).body;
    expect(page).toContain(`src="/attachments/${id}/preview"`);
    expect(page).toContain('shown as a JPEG copy');
    const preview = await web.get(`/attachments/${id}/preview`);
    expect([preview.status, preview.headers.get('content-type'), preview.body]).toEqual([200, 'image/jpeg', 'first jpeg']);
    const original = await web.get(`/attachments/${id}/file`);
    expect([original.headers.get('content-type'), original.body]).toEqual(['application/octet-stream', 'photo from a phone']);
    expect((await server.browser().get(`/attachments/${id}/preview`)).location).toContain('/login');
  });

  it('answers when a photo is damaged, and leaves nothing behind', async () => {
    await upload(web, 'bad.heic', 'image/heic', 'nonsense');
    await upload(web, 'plain.txt', 'text/plain', 'photo');
    expect((await web.get(`/attachments/${file('bad.heic').id}/preview`)).status).toBe(404);
    expect((await web.get(`/attachments/${file('plain.txt').id}/preview`)).status).toBe(404);
    const { id } = file('IMG_1.HEIC');
    const both = await Promise.all([web.get(`/attachments/${id}/preview`), web.get(`/attachments/${id}/preview`)]);
    expect(both.map(({ status }) => status)).toEqual([200, 200]);
    expect(readdirSync(server.context.paths.temp)).toEqual([]);
  });

  it('shows the photo types that browsers know, and only downloads the rest', async () => {
    for (const [name, type] of [
      ['a.avif', 'image/avif'],
      ['b.bmp', 'image/bmp'],
    ] as const) {
      await upload(web, name, type, 'pixels');
      const { id } = file(name);
      expect((await web.get(`/attachments/${id}`)).body).toContain(`src="/attachments/${id}/file"`);
      const raw = await web.get(`/attachments/${id}/file`);
      expect(raw.headers.get('content-type')).toBe(type);
      expect(raw.headers.get('content-security-policy')).toContain('sandbox');
    }
    for (const [name, type] of [
      ['clip.mp4', 'video/mp4'],
      ['mail.eml', 'message/rfc822'],
    ] as const) {
      await upload(web, name, type, 'content');
      const { id } = file(name);
      expect((await web.get(`/attachments/${id}`)).body).toContain('No preview for this type');
      expect((await web.get(`/attachments/${id}/file`)).headers.get('content-type')).toBe('application/octet-stream');
    }
  });

  it('says what a document is, from its name or as chosen', async () => {
    await upload(web, 'Invoice 402-1.pdf', 'application/pdf', '%PDF-');
    await upload(web, 'scan.pdf', 'application/pdf', '%PDF-', { tag: 'PRODUCT_PAGE' });
    expect([file('Invoice 402-1.pdf').tag, file('scan.pdf').tag]).toEqual(['INVOICE', 'PRODUCT_PAGE']);
    const { id } = file('scan.pdf');
    expect((await web.get(`/attachments/${id}`)).body).toContain('Product page');
    await web.save(`/attachments/${id}`, { tag: 'WARRANTY' }, `/attachments/${id}/tag`);
    expect(file('scan.pdf').tag).toBe('WARRANTY');
    await web.save(`/attachments/${id}`, { tag: '' }, `/attachments/${id}/tag`);
    expect(file('scan.pdf').tag).toBeNull();
    expect((await web.submit(`/attachments/${id}`, { tag: 'NONSENSE' }, `/attachments/${id}/tag`)).status).toBe(422);
  });

  it('guesses from the same names as the phone app', () => {
    const names = JSON.parse(readFileSync('../shared/document-names.json', 'utf8')) as [string, string | null][];
    for (const [name, tag] of names) expect([name, guessTag(name)]).toEqual([name, tag]);
  });

  it('offers a HEIC photo only as a download where the converter is missing', async () => {
    const plain = await TestServer.start();
    try {
      const browser = await signedIn(plain);
      await upload(browser, 'IMG_2.heic', 'image/heic', 'photo');
      const id = plain.context.engine().data.attachments[0]?.id;
      expect((await browser.get(`/attachments/${id}`)).body).toContain('No preview for this type');
      expect((await browser.get(`/attachments/${id}/preview`)).status).toBe(404);
    } finally {
      await plain.stop();
    }
  });
});
