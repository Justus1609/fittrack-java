/** Rückmeldungen: Toasts, Dialoge, Ladezustände von Buttons. */
import { $, html, render } from '../lib/dom.js';
import { icon } from './icons.js';

export function toast(message, type = 'info') {
  const el = document.createElement('div');
  el.className = `toast toast-${type}`;
  const name = type === 'error' ? 'alert-circle' : type === 'success' ? 'check-circle' : 'info';
  render(el, html`${icon(name)}<span>${message}</span>`);
  $('#toasts').append(el);
  setTimeout(() => el.remove(), type === 'error' ? 6000 : 3500);
}

export const toastError = (err) => toast(err?.message ?? 'Unbekannter Fehler', 'error');

/**
 * Öffnet einen modalen Dialog (<dialog>). Formular-Buttons im Fußbereich
 * verweisen per form="…" auf das Formular im Inhalt.
 */
export function openModal({ title, subtitle, content, actions, wide = false, onClose }) {
  const dialog = document.createElement('dialog');
  dialog.className = `modal${wide ? ' wide' : ''}`;
  render(dialog, html`
    <div class="modal-inner">
      <div class="modal-head">
        <div>
          <h2>${title}</h2>
          ${subtitle ? html`<p>${subtitle}</p>` : ''}
        </div>
        <button type="button" class="btn btn-ghost btn-icon btn-sm" data-close aria-label="Schließen">${icon('x')}</button>
      </div>
      <div class="modal-body">${content}</div>
      ${actions ? html`<div class="modal-foot">${actions}</div>` : ''}
    </div>`);
  document.body.append(dialog);

  const close = () => { if (dialog.open) dialog.close(); };
  dialog.addEventListener('click', (e) => {
    if (e.target === dialog || e.target.closest('[data-close]')) close();
  });
  dialog.addEventListener('close', () => {
    dialog.remove();
    onClose?.();
  });
  dialog.showModal();
  return { dialog, close, body: dialog.querySelector('.modal-body'), foot: dialog.querySelector('.modal-foot') };
}

export function confirmDialog({ title, text, confirmLabel = 'Bestätigen', danger = false }) {
  return new Promise((resolve) => {
    let result = false;
    const { dialog, close } = openModal({
      title,
      content: html`<p class="muted">${text}</p>`,
      actions: html`
        <button type="button" class="btn" data-close>Abbrechen</button>
        <button type="button" class="btn ${danger ? 'btn-danger-solid' : 'btn-primary'}" data-confirm>${confirmLabel}</button>`,
      onClose: () => resolve(result),
    });
    dialog.querySelector('[data-confirm]').addEventListener('click', () => {
      result = true;
      close();
    });
  });
}

/** Button während einer Aktion sperren und Spinner zeigen. */
export async function busy(button, task) {
  if (!button) return task();
  const original = button.innerHTML;
  button.disabled = true;
  button.innerHTML = '<span class="spinner" aria-hidden="true"></span><span>Bitte warten …</span>';
  try {
    return await task();
  } finally {
    if (button.isConnected) {
      button.disabled = false;
      button.innerHTML = original;
    }
  }
}

/** Fehlermeldung im Formular anzeigen (statt nur als Toast). */
export function showFormError(container, err) {
  if (!container) return toastError(err);
  render(container, err ? html`<div class="form-error" role="alert">${icon('alert-circle')}<span>${err.message ?? err}</span></div>` : '');
  return undefined;
}
