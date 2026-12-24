/** Server-rendered HTML with automatic escaping. Only markup built here is ever sent unescaped. */

export class Html {
  constructor(readonly value: string) {}
  toString(): string {
    return this.value;
  }
}

export type Content = Html | string | number | null | undefined | false | readonly Content[];

const ENTITIES: Readonly<Record<string, string>> = { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' };
export const escapeText = (text: string): string => text.replace(/[&<>"']/g, (char) => ENTITIES[char] ?? char);

function render(content: Content): string {
  if (content instanceof Html) return content.value;
  if (Array.isArray(content)) return content.map(render).join('');
  if (content === null || content === undefined || content === false) return '';
  return escapeText(String(content));
}

/** html`<b>${text}</b>` escapes every value, including those in quoted attributes. */
export const html = (strings: TemplateStringsArray, ...values: readonly Content[]): Html =>
  new Html(strings.reduce((out, part, index) => out + render(values[index - 1]) + part));

export type Attributes = Readonly<Record<string, string | number | boolean | null | undefined>>;

/** Attributes from an object. False, null and undefined are left out; true writes the bare name. */
export const attrs = (values: Attributes): Html =>
  new Html(
    Object.entries(values)
      .filter(([, value]) => value !== false && value !== null && value !== undefined)
      .map(([name, value]) => (value === true ? ` ${name}` : ` ${name}="${escapeText(String(value))}"`))
      .join(''),
  );
