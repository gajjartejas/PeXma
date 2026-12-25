// Everything works without this script. It saves a page load when a form changes shape, and blocks double sends.
(() => {
  const main = () => document.querySelector('main');
  const named = (root, name) => root.querySelector(`[name="${CSS.escape(name)}"]`);
  const isText = (field) => field.name && !['file', 'hidden', 'radio', 'checkbox', 'submit'].includes(field.type);

  /** Sends the form the ordinary way, as if this script did not exist. */
  function sendNormally(form, action) {
    const field = Object.assign(document.createElement('input'), { type: 'hidden', name: 'action', value: action });
    form.append(field);
    HTMLFormElement.prototype.submit.call(form);
  }

  /** Asks the server to redraw the form with what has been typed so far. Nothing is saved. */
  async function redraw(form, action) {
    const data = new URLSearchParams();
    for (const [name, value] of new FormData(form)) if (typeof value === 'string') data.append(name, value);
    data.set('action', action);
    main().setAttribute('aria-busy', 'true');
    let next;
    try {
      // A button named "action" hides form.action, so read the attribute.
      const response = await fetch(form.getAttribute('action'), { method: 'POST', body: data });
      const page =
        response.ok && !response.redirected ? new DOMParser().parseFromString(await response.text(), 'text/html') : null;
      next = page?.querySelector('main');
    } catch {
      next = null;
    }
    if (!next) return sendNormally(form, action);

    // Keep what was typed while the answer was on its way, and the chosen files.
    for (const field of form.elements) {
      const fresh = isText(field) && named(next, field.name);
      if (fresh && data.get(field.name) !== field.value) fresh.value = field.value;
    }
    const files = [...form.querySelectorAll('input[type=file]')];
    const { name: focus, selectionStart, selectionEnd } = document.activeElement;
    const open = [...form.querySelectorAll('details')].map((details) => details.open);
    main().replaceChildren(...next.childNodes);
    main().removeAttribute('aria-busy');
    for (const old of files) named(main(), old.name)?.replaceWith(old);
    if (action === 'refresh') {
      for (const [index, details] of main().querySelectorAll('form details').entries())
        details.open = open[index] ?? details.open;
    }
    const again = focus && named(main(), focus);
    if (!again) return;
    again.focus({ preventScroll: true });
    if (selectionStart != null && 'setSelectionRange' in again) again.setSelectionRange(selectionStart, selectionEnd);
  }

  /** Makes an icon of a picture before it is sent. One that is much wider than high stays whole, with space around it. */
  async function shrink(input) {
    const [file] = input.files;
    const picture = file && (await createImageBitmap(file).catch(() => null));
    if (!picture) return;
    const [short, long] = [picture.width, picture.height].sort((a, b) => a - b);
    const shown = long > short * 1.5 ? long : short;
    const canvas = document.createElement('canvas');
    canvas.width = canvas.height = Math.min(shown, 256);
    const scale = canvas.width / shown;
    const [width, height] = [picture.width * scale, picture.height * scale];
    canvas.getContext('2d').drawImage(picture, (canvas.width - width) / 2, (canvas.height - height) / 2, width, height);
    const small = await new Promise((done) => canvas.toBlob(done, 'image/png'));
    if (!small || input.files[0] !== file) return;
    const files = new DataTransfer();
    files.items.add(new File([small], 'icon.png', { type: 'image/png' }));
    input.files = files.files;
  }

  document.addEventListener('change', ({ target }) => {
    if (target.matches('[data-icon]')) shrink(target);
    if (target.matches('[data-redraw]')) redraw(target.closest('form'), 'refresh');
    if (target.matches('[data-submit]')) target.closest('form').requestSubmit();
  });

  document.addEventListener('submit', (event) => {
    const form = event.target;
    const button = event.submitter;
    if (button?.name === 'action' && 'redraw' in button.dataset) {
      event.preventDefault();
      redraw(form, button.value);
    } else if (form.dataset.confirm && !confirm(form.dataset.confirm)) {
      event.preventDefault();
    } else if (form.getAttribute('method') === 'post') {
      if (form.dataset.sent) event.preventDefault();
      form.dataset.sent = '1';
    }
  });

  // Coming back with the Back button must not leave a form blocked.
  addEventListener('pageshow', () => {
    for (const form of document.querySelectorAll('form[data-sent]')) delete form.dataset.sent;
  });
})();
