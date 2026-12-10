/**
 * Chat-Fenster mit dem KI-Coach unten rechts, auf jeder Seite außer der Coach-Seite selbst.
 *
 * Ein kleines Overlay für schnelle Fragen; „Vergrößern“ führt zur Seite „KI-Coach“ und nimmt
 * Gespräch, laufende Antwort und angefangene Frage mit (alles liegt in ui/coach-chat.js).
 */
import { $, html, render } from '../lib/dom.js';
import { loadAiStatus, state } from '../lib/state.js';
import { navigate } from '../lib/router.js';
import { icon } from './icons.js';
import { toastError } from './feedback.js';
import { accessNotice, coachBusy, coachFace, mountCoachChat, resetCoachChat, subscribeCoach } from './coach-chat.js';

const EXPAND_ICON = 'maximize';

let widget = null;

/** Baut Knopf und Fenster in den App-Rahmen ein (einmal pro Rahmen, siehe layout.js). */
export function mountCoachWidget(host) {
  const root = document.createElement('div');
  root.className = 'coach-widget';
  host.append(root);
  render(root, html`
    <section class="coach-panel" id="coach-panel" role="dialog" aria-label="KI-Coach" hidden data-panel>
      <header class="coach-panel-head">
        ${coachFace('sm')}
        <div class="coach-panel-title"><strong>Dein Coach</strong><span class="tiny muted" data-sub>KI-Coach</span></div>
        <button type="button" class="btn btn-ghost btn-icon btn-sm" aria-label="Neues Gespräch" title="Neues Gespräch" data-new>${icon('refresh', 'icon icon-sm')}</button>
        <button type="button" class="btn btn-ghost btn-icon btn-sm" aria-label="Im großen Fenster öffnen" title="Im großen Fenster öffnen" data-expand>${icon(EXPAND_ICON, 'icon icon-sm')}</button>
        <button type="button" class="btn btn-ghost btn-icon btn-sm" aria-label="Chat schließen" title="Schließen" data-close>${icon('x', 'icon icon-sm')}</button>
      </header>
      <div class="coach-body" data-body></div>
    </section>
    <button type="button" class="coach-fab" aria-label="Chat mit dem KI-Coach öffnen" aria-expanded="false" aria-controls="coach-panel" data-fab>
      ${coachFace('fab')}
      <span class="coach-fab-close" aria-hidden="true">${icon('x')}</span>
    </button>`);

  const panel = $('[data-panel]', root);
  const fab = $('[data-fab]', root);
  const body = $('[data-body]', root);
  let unmountChat = null;
  let opening = 0;

  const syncNewButton = () => { $('[data-new]', root).disabled = coachBusy(); };
  const unsubscribe = subscribeCoach((what) => { if (what === 'busy') syncNewButton(); });

  async function open() {
    if (!panel.hidden) return;
    panel.hidden = false;
    root.classList.add('is-open');
    fab.setAttribute('aria-expanded', 'true');
    fab.setAttribute('aria-label', 'Chat mit dem KI-Coach schließen');
    syncNewButton();
    const token = ++opening;
    let ai = state.aiStatus;
    if (!ai) {
      render(body, html`<div class="coach-panel-loading"><span class="spinner" aria-hidden="true"></span></div>`);
      try {
        ai = await loadAiStatus();
      } catch (err) {
        toastError(err);
        close();
        return;
      }
      if (token !== opening || panel.hidden) return;
    }
    if (!ai.canUseAi) {
      render(body, html`<div class="coach-panel-locked">${accessNotice(ai)}</div>`);
      $('[data-new]', root).hidden = true;
      return;
    }
    $('[data-new]', root).hidden = false;
    $('[data-sub]', root).textContent = ai.mode === 'claude' ? 'KI-Coach' : 'Demo-Modus';
    unmountChat = mountCoachChat(body, { compact: true });
  }

  function close({ restoreFocus = true } = {}) {
    if (panel.hidden) return;
    opening += 1;
    unmountChat?.();
    unmountChat = null;
    panel.hidden = true;
    root.classList.remove('is-open');
    fab.setAttribute('aria-expanded', 'false');
    fab.setAttribute('aria-label', 'Chat mit dem KI-Coach öffnen');
    if (restoreFocus) fab.focus();
  }

  fab.addEventListener('click', () => (panel.hidden ? open() : close()));
  root.addEventListener('click', (e) => {
    if (e.target.closest('[data-close]')) close();
    if (e.target.closest('[data-expand]')) {
      // Gespräch und angefangene Frage wandern mit (close() merkt sich die Frage)
      close({ restoreFocus: false });
      navigate('/coach');
    }
    if (e.target.closest('[data-new]') && !coachBusy()) {
      resetCoachChat();
      $('[data-q]', body)?.focus();
    }
  });
  root.addEventListener('keydown', (e) => {
    if (e.key === 'Escape' && !panel.hidden) {
      e.stopPropagation();
      close();
    }
  });

  widget = {
    root,
    close,
    destroy() {
      close({ restoreFocus: false });
      unsubscribe();
    },
  };
  return widget;
}

/** Auf der Coach-Seite selbst braucht es kein zweites Chat-Fenster. */
export function updateCoachWidget(navKey) {
  if (!widget) return;
  const onCoachPage = navKey === 'coach';
  if (onCoachPage) widget.close({ restoreFocus: false });
  widget.root.hidden = onCoachPage;
}

/** Rahmen wird neu aufgebaut (Theme-Wechsel, Abmelden). */
export function destroyCoachWidget() {
  widget?.destroy();
  widget = null;
}

/** Beim Abmelden: Fenster schließen und Gespräch löschen. */
export function resetCoachWidget() {
  destroyCoachWidget();
  resetCoachChat();
}
