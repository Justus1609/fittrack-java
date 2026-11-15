/** Rückmeldungen: Toasts, Dialoge, Ladezustände von Buttons. */
import { $, html, render } from '../lib/dom.js';
import { icon } from './icons.js';
import { VelocityTracker, project, rubberband, spring } from '../lib/motion.js';

export function toast(message, type = 'info') {
  const el = document.createElement('div');
  el.className = `toast toast-${type}`;
  const name = type === 'error' ? 'alert-circle' : type === 'success' ? 'check-circle' : 'info';
  render(el, html`${icon(name)}<span>${message}</span>`);
  $('#toasts').append(el);
  // Verlässt den Bildschirm auf demselben Weg, auf dem er gekommen ist (nach unten, ausblenden)
  setTimeout(() => {
    el.classList.add('is-leaving');
    const remove = () => el.remove();
    el.addEventListener('transitionend', remove, { once: true });
    setTimeout(remove, 400);
  }, type === 'error' ? 6000 : 3500);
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
      <div class="modal-grabber" aria-hidden="true"></div>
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
    onClose?.();
    // Erst entfernen, wenn die Ausblende-Bewegung (style.css) fertig ist
    const running = dialog.getAnimations().map((a) => a.finished.catch(() => {}));
    Promise.race([Promise.all(running), new Promise((r) => { setTimeout(r, 500); })]).then(() => dialog.remove());
  });
  const trigger = document.activeElement;
  dialog.showModal();
  anchorToTrigger(dialog, trigger);
  enableSheetDrag(dialog, close);
  return { dialog, close, body: dialog.querySelector('.modal-body'), foot: dialog.querySelector('.modal-foot') };
}

/**
 * Der Dialog wächst aus dem Element, das ihn geöffnet hat, und schrumpft beim Schließen dorthin zurück
 * (räumliche Konsistenz: Inhalt kommt von dort, wo man getippt hat).
 */
function anchorToTrigger(dialog, trigger) {
  if (!(trigger instanceof Element) || trigger === document.body || !trigger.isConnected) return;
  const t = trigger.getBoundingClientRect();
  if (!t.width && !t.height) return;
  const d = dialog.getBoundingClientRect();
  dialog.style.transformOrigin = `${Math.round(t.left + t.width / 2 - d.left)}px ${Math.round(t.top + t.height / 2 - d.top)}px`;
}

const isSheet = () => window.matchMedia('(max-width: 600px)').matches;

/** Aktuelle vertikale Verschiebung, wie sie gerade auf dem Bildschirm steht (auch mitten in einer Bewegung). */
function presentedY(el) {
  const parts = getComputedStyle(el).translate.split(' ');
  return parts.length > 1 ? parseFloat(parts[1]) || 0 : 0;
}

/**
 * Handy: Dialog als Bottom-Sheet, am Griff oder Kopf nach unten wegziehbar.
 * Folgt dem Finger 1:1, federt oben weich zurück, entscheidet beim Loslassen anhand der
 * projizierten Ruheposition (Schwung zählt mit) und übergibt die Fingergeschwindigkeit an die Feder.
 * Lässt sich jederzeit wieder greifen – auch mitten im Zurückfedern.
 */
function enableSheetDrag(dialog, close) {
  let pointerId = null;
  let dragging = false;
  let startY = 0;
  let base = 0;
  let y = 0;
  let tracker = null;
  let anim = null;
  let suppressClick = false;

  const setY = (value) => {
    y = value;
    dialog.style.translate = `0 ${value}px`;
  };
  const grab = () => {
    dragging = true;
    dialog.setPointerCapture(pointerId);
    dialog.style.transition = 'none';
    dialog.classList.add('is-dragging');
  };

  dialog.addEventListener('pointerdown', (e) => {
    if (!isSheet() || e.button !== 0 || !e.target.closest('.modal-grabber, .modal-head')) return;
    pointerId = e.pointerId;
    startY = e.clientY;
    tracker = new VelocityTracker();
    tracker.add(e.clientY);
    dragging = false;
    if (anim) {
      // Mitten in der Bewegung gegriffen: dort weitermachen, wo das Sheet gerade ist
      anim.stop();
      base = anim.value;
      anim = null;
      grab();
      setY(base);
    }
  });

  dialog.addEventListener('pointermove', (e) => {
    if (e.pointerId !== pointerId) return;
    if (!dragging) {
      // Erst ab 10 px Bewegung ziehen, damit Tippen auf „Schließen“ ein Tippen bleibt
      if (Math.abs(e.clientY - startY) < 10) return;
      base = presentedY(dialog);
      startY = e.clientY;
      grab();
    }
    tracker.add(e.clientY);
    const raw = base + (e.clientY - startY);
    setY(raw < 0 ? rubberband(raw, dialog.offsetHeight) : raw);
  });

  const release = (e) => {
    if (e.pointerId !== pointerId) return;
    pointerId = null;
    if (!dragging) return;
    dragging = false;
    suppressClick = true;
    setTimeout(() => { suppressClick = false; }, 0);
    dialog.classList.remove('is-dragging');

    const velocity = tracker.velocity;
    const height = dialog.offsetHeight;
    const dismiss = y + project(velocity) > height / 2;
    anim = spring({
      from: y,
      to: dismiss ? height + 24 : 0,
      velocity,
      // Zurückfedern mit leichtem Nachschwingen (der Wisch hatte Schwung), Wegwischen ohne
      dampingRatio: dismiss ? 1 : 0.8,
      response: 0.3,
      onUpdate: setY,
      onComplete: () => {
        anim = null;
        if (dismiss) {
          close();
        } else {
          dialog.style.translate = '';
          dialog.style.transition = '';
        }
      },
    });
  };
  dialog.addEventListener('pointerup', release);
  dialog.addEventListener('pointercancel', release);
  // Nach einem Zug ist das Loslassen kein Klick (sonst schlösse der Hintergrund-Klick den Dialog)
  dialog.addEventListener('click', (e) => {
    if (!suppressClick) return;
    suppressClick = false;
    e.stopImmediatePropagation();
    e.preventDefault();
  }, true);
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
