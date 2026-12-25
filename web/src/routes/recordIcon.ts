import type { IconDraft, NewAttachment } from '../ledger/core.js';
import type { RecordIcon } from '../reporting/snapshot.js';
import { type Html, html } from '../views/html.js';
import type { Icon } from '../views/icons.js';
import { RECORD_ICONS, recordIcon } from '../views/recordIcons.js';
import * as ui from '../views/ui.js';
import type { Fields } from '../web/fields.js';
import { listImage } from '../web/uploads.js';

/** True for one emoji or other symbol, but not for letters or digits. The phone app has the same rule. */
export const isEmoji = (text: string): boolean =>
  text.length > 0 && text.length <= 32 && /[^\0-\u2000]/.test(text) && !/\p{L}/u.test(text);

/** The first emoji in a text that someone typed. */
export function emojiIn(text: string): string | null {
  for (const { segment } of new Intl.Segmenter('en', { granularity: 'grapheme' }).segment(text))
    if (isEmoji(segment)) return segment;
  return null;
}

const drawing = (path: string): Html =>
  html`<svg class="i solid" viewBox="0 0 24 24" aria-hidden="true"><path d="${path}"/></svg>`;

/** What a record has for an icon: its picture, emoji or icon, or else the fallback. */
export function recordBadge(icon: RecordIcon | null, fallback: Icon): Html {
  const image = icon?.file ? listImage(icon.file) : null;
  if (image) return html`<img src="${image}" alt="" loading="lazy">`;
  const own = recordIcon(icon?.name ?? null);
  if (own) return drawing(own[3]);
  return icon?.name && isEmoji(icon.name)
    ? html`<span class="emoji" aria-hidden="true">${icon.name}</span>`
    : ui.iconOf(fallback);
}

const KIND = { none: 'None', icon: 'Icon', emoji: 'Emoji', picture: 'Own picture' } as const;

/** The values of {@link iconFields} for a record. */
export const iconValues = (icon: RecordIcon | null): Record<string, string> => {
  const name = icon?.file ? null : (icon?.name ?? null);
  const emoji = name !== null && isEmoji(name);
  return {
    iconKind: icon?.file ? 'picture' : name === null ? 'none' : emoji ? 'emoji' : 'icon',
    icon: emoji ? '' : (name ?? ''),
    emoji: emoji ? name : '',
  };
};

/** Chooses one of the icons, an emoji or a picture. A form with a picture must be able to send files. */
export function iconFields(
  v: Fields,
  current: RecordIcon | null,
  options: { readonly pictures: boolean; readonly none?: string },
): Html {
  const kind = v.text('iconKind');
  const kinds = ui.optionsOf(KIND).filter(([value]) => options.pictures || value !== 'picture');
  return html`${ui.chips(v, 'iconKind', 'Icon', kinds, 'radio', true)}<noscript>${ui.redrawButton('refresh', 'Show the choices')}</noscript>
${(kind === 'none' || kind === '') && options.none && html`<p class="note">${options.none}</p>`}
${v.error?.field === 'icon' && ui.banner(v.error.message, 'error')}
${
  kind === 'icon' &&
  RECORD_ICONS.map(
    ({ group, icons }) =>
      html`<fieldset class="chips icons"><legend>${group}</legend>${icons.map(([name, label, , path]) => html`<label class="chip" title="${label}"><input type="radio" name="icon" value="${name}"${v.has('icon', name) && html` checked`}>${drawing(path)}<span class="sr">${label}</span></label>`)}</fieldset>`,
  )
}
${kind === 'emoji' && ui.field(v, 'emoji', 'Emoji', { hint: 'Type or paste one, for example 🍕', extra: { autocomplete: 'off', maxlength: 32 } })}
${
  kind === 'picture' &&
  html`${current?.file && listImage(current.file) && html`<img class="logo" src="${listImage(current.file)}" alt="The present picture">`}
<label class="f file${v.error?.field === 'files' ? ' bad' : ''}"><span>${current?.file ? 'Replace the picture' : 'Choose a picture'}</span><input type="file" name="files" accept="image/png,image/jpeg,image/webp,image/gif" data-icon><small>${v.error?.field === 'files' ? v.error.message : 'It is made small before it is sent'}</small></label>`
}`;
}

/** The icon that was chosen. */
export function readIcon(fields: Fields, current: RecordIcon | null, picture?: NewAttachment): IconDraft {
  const none = { name: null, attachmentId: null };
  switch (fields.choice('iconKind', KIND)) {
    case 'none':
      return none;
    case 'icon': {
      const name = fields.text('icon');
      if (recordIcon(name)) return { name, attachmentId: null };
      // One that only a newer version of the phone app knows stays, although it cannot be shown here.
      const unknown = current?.name && !recordIcon(current.name) && !isEmoji(current.name) ? current.name : null;
      return name === '' && unknown ? { name: unknown, attachmentId: null } : fields.fail('icon', 'Choose an icon');
    }
    case 'emoji':
      return { name: emojiIn(fields.text('emoji')) ?? fields.fail('emoji', 'Type or paste an emoji'), attachmentId: null };
    case 'picture': {
      if (!picture)
        return current?.file ? { name: null, attachmentId: current.file.id } : fields.fail('files', 'Choose a picture');
      const light = listImage({ id: picture.id, mime_type: picture.mimeType, size_bytes: picture.sizeBytes });
      return light ? { ...none, picture } : fields.fail('files', 'Choose a PNG, JPEG, WebP or GIF picture of up to 300 KB');
    }
  }
}
