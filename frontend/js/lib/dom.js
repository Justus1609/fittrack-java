/**
 * Kleine DOM-Hilfen.
 *
 * html`...` ist ein „Tagged Template“: Alle eingesetzten Werte werden automatisch
 * HTML-maskiert. Nutzereingaben (Namen, Lebensmittel, Plan-Titel) können so
 * kein HTML oder JavaScript einschleusen (Schutz vor XSS).
 * Nur Werte, die selbst mit html`` erzeugt wurden, werden unverändert eingefügt.
 */

const ESCAPES = { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' };
export const escapeHtml = (value) => String(value).replace(/[&<>"']/g, (c) => ESCAPES[c]);

class SafeHtml {
  constructor(value) { this.value = value; }
  toString() { return this.value; }
}

/** Nur für fest im Code stehendes Markup (z. B. SVG-Icons), nie für Nutzerdaten. */
export const raw = (markup) => new SafeHtml(String(markup));

function serialize(value) {
  if (value == null || value === false || value === true) return '';
  if (value instanceof SafeHtml) return value.value;
  if (Array.isArray(value)) return value.map(serialize).join('');
  return escapeHtml(value);
}

export function html(strings, ...values) {
  let out = strings[0];
  for (let i = 0; i < values.length; i += 1) out += serialize(values[i]) + strings[i + 1];
  return new SafeHtml(out);
}

export function render(target, content) {
  target.innerHTML = serialize(content);
}

export const $ = (selector, root = document) => root.querySelector(selector);
export const $$ = (selector, root = document) => [...root.querySelectorAll(selector)];

/** Ereignis-Delegation: ein Listener für alle passenden Kind-Elemente. */
export function on(root, event, selector, handler) {
  const listener = (e) => {
    const target = e.target.closest(selector);
    if (target && root.contains(target)) handler(e, target);
  };
  root.addEventListener(event, listener);
  return () => root.removeEventListener(event, listener);
}

/** Formularwerte als Objekt (Mehrfachauswahl als Array). */
export function formValues(form) {
  const data = {};
  for (const [key, value] of new FormData(form)) {
    if (key in data) data[key] = [].concat(data[key], value);
    else data[key] = value;
  }
  return data;
}

export function debounce(fn, ms = 250) {
  let timer;
  return (...args) => {
    clearTimeout(timer);
    timer = setTimeout(() => fn(...args), ms);
  };
}

/** Datei herunterladen, die im Browser erzeugt wurde. */
export function downloadBlob(blob, filename) {
  const url = URL.createObjectURL(blob);
  const a = Object.assign(document.createElement('a'), { href: url, download: filename });
  document.body.append(a);
  a.click();
  a.remove();
  setTimeout(() => URL.revokeObjectURL(url), 1000);
}
