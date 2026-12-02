/**
 * KI-Coach: Chat über die eigenen FitTrack-Daten (große Ansicht).
 * Das Gespräch selbst steckt in ui/coach-chat.js und ist dasselbe wie im Chat-Fenster unten rechts.
 */
import { $, html, render } from '../lib/dom.js';
import { num } from '../lib/format.js';
import { loadAiStatus } from '../lib/state.js';
import { mountPage, pageHeader } from '../ui/layout.js';
import { loadingBlock, meter } from '../ui/components.js';
import { toastError } from '../ui/feedback.js';
import { icon } from '../ui/icons.js';
import { accessNotice, coachBusy, coachFace, mountCoachChat, resetCoachChat, subscribeCoach } from '../ui/coach-chat.js';

const LEAD = 'Frag mich zu deinem Training, deinen Körperdaten und deiner Ernährung. Ich antworte nur auf Basis deiner FitTrack-Daten.';

export async function coachPage() {
  const page = mountPage('coach', loadingBlock());
  let ai;
  try {
    ai = await loadAiStatus();
  } catch (err) {
    toastError(err);
    return undefined;
  }

  if (!ai.canUseAi) {
    render(page, html`
      ${pageHeader({ title: 'KI-Coach', lead: 'Fragen zu deinem Training, deinen Körperdaten und deiner Ernährung – beantwortet aus deinen eigenen Daten.', media: coachFace('lg') })}
      <div class="card">${accessNotice(ai)}</div>`);
    return undefined;
  }

  const tokenInfo = (t) => html`<div class="coach-tokens" title="Tokens in diesem Monat">
    <span class="tiny muted">${num(t.used)} / ${num(t.limit)} Tokens</span>
    ${meter(t.limit ? (t.used / t.limit) * 100 : 0, { thin: true, level: t.remaining < t.limit * 0.1 ? 'warning' : '', label: 'Tokenverbrauch diesen Monat' })}
  </div>`;

  render(page, html`
    ${pageHeader({
      title: 'KI-Coach',
      lead: LEAD,
      media: coachFace('lg'),
      actions: html`<button type="button" class="btn" data-new>${icon('refresh', 'icon icon-sm')} Neues Gespräch</button>`,
    })}
    <section class="card coach">
      <div class="coach-head">
        <span class="badge">
          ${ai.mode === 'claude' ? `${ai.modelLabel} · Effort ${ai.effort}` : 'Demo-Modus (ohne KI, kein API-Key)'}</span>
        <div data-tokens>${ai.mode === 'claude' ? tokenInfo(ai.tokens) : ''}</div>
      </div>
      <div class="coach-body" data-chat></div>
    </section>`);

  const unmountChat = mountCoachChat($('[data-chat]', page));
  const unsubscribe = subscribeCoach((what, tokens) => {
    if (what === 'tokens' && ai.mode === 'claude') render($('[data-tokens]', page), tokenInfo(tokens));
    if (what === 'busy') $('[data-new]', page).disabled = coachBusy();
  });
  $('[data-new]', page).disabled = coachBusy();
  $('[data-new]', page).addEventListener('click', () => {
    if (coachBusy()) return;
    resetCoachChat();
    $('[data-q]', page)?.focus();
  });

  // Eine laufende Antwort läuft beim Seitenwechsel weiter und erscheint dann im Chat-Fenster unten rechts
  return () => {
    unsubscribe();
    unmountChat();
  };
}
