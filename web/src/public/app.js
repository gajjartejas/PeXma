// Everything works without this script. It saves a page load when a form changes shape, and blocks double sends.
(() => {
  const form = (el) => el.closest('form');

  /** Asks the server to redraw the form with what has been typed so far. Nothing is saved. */
  async function redraw(f, action) {
    const main = document.querySelector('main');
    const data = new URLSearchParams();
    for (const [name, value] of new FormData(f)) if (typeof value === 'string') data.append(name, value);
    data.set('action', action);
    main.setAttribute('aria-busy', 'true');
    try {
      const response = await fetch(f.action, { method: 'POST', body: data, headers: { accept: 'text/html' } });
      if (response.redirected || !response.headers.get('content-type')?.includes('html')) return f.submit();
      const next = new DOMParser().parseFromString(await response.text(), 'text/html').querySelector('main');
      const files = [...f.querySelectorAll('input[type=file]')];
      // Keep what was typed while the answer was on its way.
      for (const field of f.elements) {
        if (
          !field.name ||
          field.type === 'file' ||
          field.type === 'hidden' ||
          field.type === 'radio' ||
          field.type === 'checkbox'
        )
          continue;
        const now = next.querySelector(`[name="${CSS.escape(field.name)}"]`);
        if (now && data.get(field.name) !== field.value) now.value = field.value;
      }
      const { name: focus, selectionStart, selectionEnd } = document.activeElement ?? {};
      main.replaceChildren(...next.childNodes);
      for (const old of files) document.querySelector(`input[type=file][name="${old.name}"]`)?.replaceWith(old);
      if (focus) document.querySelector(`main [name="${CSS.escape(focus)}"]`)?.focus({ preventScroll: true });
      if (selectionStart != null)
        try {
          document.activeElement.setSelectionRange(selectionStart, selectionEnd);
        } catch {
          /* Not a text field. */
        }
    } finally {
      main.removeAttribute('aria-busy');
    }
  }

  document.addEventListener('change', (event) => {
    if (event.target.matches('[data-redraw]')) redraw(form(event.target), 'refresh');
    if (event.target.matches('[data-submit]')) form(event.target).requestSubmit();
  });

  document.addEventListener('submit', (event) => {
    const f = event.target;
    const button = event.submitter;
    if (button?.name === 'action' && button.dataset.redraw !== undefined) {
      event.preventDefault();
      redraw(f, button.value);
      return;
    }
    if (f.dataset.confirm && !confirm(f.dataset.confirm)) {
      event.preventDefault();
      return;
    }
    if (f.method === 'post')
      setTimeout(() => {
        for (const b of f.querySelectorAll('button')) b.disabled = true;
      });
  });

  // Coming back with the Back button must not leave buttons disabled.
  addEventListener('pageshow', () => {
    for (const b of document.querySelectorAll('button:disabled:not([data-off])')) b.disabled = false;
  });
})();
