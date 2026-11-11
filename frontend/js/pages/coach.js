/**
 * KI-Coach: Chat über die eigenen FitTrack-Daten.
 * Der Verlauf liegt nur im Arbeitsspeicher (kein localStorage), weil er Gesundheitsdaten enthält.
 */
import { $, escapeHtml, html, raw, render } from '../lib/dom.js';
import { streamPost } from '../lib/api.js';
import { num } from '../lib/format.js';
import { loadAiStatus } from '../lib/state.js';
import { mountPage, pageHeader } from '../ui/layout.js';
import { loadingBlock, meter, status } from '../ui/components.js';
import { toastError } from '../ui/feedback.js';
import { icon } from '../ui/icons.js';
import { todayISO } from '../../shared/dates.js';

const SUGGESTIONS = [
  'Wie viel kann ich heute trainieren?',
  'Wie hat sich mein Gewicht im letzten Monat entwickelt?',
  'Habe ich diese Woche genug Eiweiß gegessen?',
  'Wie läuft mein Trainingsplan?',
  'Wie ist mein Fitnessalter entstanden?',
];

// Gesprächsverlauf bleibt beim Seitenwechsel erhalten, aber nicht nach dem Neuladen
let conversation = [];

/**
 * Sehr kleines, sicheres Markdown: Text wird ZUERST maskiert,
 * danach nur **fett** und Aufzählungen mit „- “ umgewandelt.
 */
function renderMarkdown(text) {
  const inline = (s) => s.replace(/\*\*(.+?)\*\*/g, '<strong>$1</strong>');
  let out = '';
  let inList = false;
  for (const line of escapeHtml(text).split('\n')) {
    const item = line.match(/^\s*[-•]\s+(.*)$/);
    if (item) {
      if (!inList) { out += '<ul>'; inList = true; }
      out += `<li>${inline(item[1])}</li>`;
      continue;
    }
    if (inList) { out += '</ul>'; inList = false; }
    if (line.trim()) out += `<p>${inline(line)}</p>`;
  }
  if (inList) out += '</ul>';
  return raw(out);
}

const ACCESS = {
  pending: ['warning', 'Dein KI-Zugang wartet auf Freigabe', 'Ein Admin muss den KI-Coach für dich freischalten. Danach kannst du hier Fragen zu deinen Daten stellen.'],
  rejected: ['critical', 'KI-Zugang nicht freigegeben', 'Der Admin hat deinen KI-Zugang nicht freigegeben. Wende dich bei Fragen an den Admin.'],
  revoked: ['critical', 'KI-Zugang entzogen', 'Dein KI-Zugang wurde vom Admin entzogen.'],
};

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
    const [level, title, text] = ACCESS[ai.status] ?? ACCESS.pending;
    render(page, html`
      ${pageHeader({ title: 'KI-Coach', lead: 'Fragen zu deinem Training, deinen Körperdaten und deiner Ernährung – beantwortet aus deinen eigenen Daten.' })}
      <div class="card"><div class="empty">${icon('lock')}<h3>${title}</h3><p>${text}</p>${status(level, { pending: 'Wartet auf Freigabe', rejected: 'Abgelehnt', revoked: 'Entzogen' }[ai.status] ?? 'Wartet auf Freigabe')}</div></div>`);
    return undefined;
  }

  let controller = null;

  const tokenInfo = (t) => html`<div class="coach-tokens" title="Tokens in diesem Monat">
    <span class="tiny muted">${num(t.used)} / ${num(t.limit)} Tokens</span>
    ${meter(t.limit ? (t.used / t.limit) * 100 : 0, { thin: true, level: t.remaining < t.limit * 0.1 ? 'warning' : '', label: 'Tokenverbrauch diesen Monat' })}
  </div>`;

  render(page, html`
    ${pageHeader({
      title: 'KI-Coach',
      lead: 'Frag mich zu deinem Training, deinen Körperdaten und deiner Ernährung. Ich antworte nur auf Basis deiner FitTrack-Daten.',
      actions: html`<button type="button" class="btn" data-new>${icon('refresh', 'icon icon-sm')} Neues Gespräch</button>`,
    })}
    <section class="card coach">
      <div class="coach-head">
        <span class="badge ${ai.mode === 'claude' ? 'badge-ai' : ''}">${icon(ai.mode === 'claude' ? 'sparkles' : 'layers', 'icon icon-sm')}
          ${ai.mode === 'claude' ? `${ai.modelLabel} · Effort ${ai.effort}` : 'Demo-Modus (ohne KI, kein API-Key)'}</span>
        <div data-tokens>${ai.mode === 'claude' ? tokenInfo(ai.tokens) : ''}</div>
      </div>
      <div class="coach-log" data-log aria-live="polite"></div>
      <form class="coach-input" data-form>
        <label for="coach-q" class="visually-hidden">Deine Frage</label>
        <textarea id="coach-q" class="textarea" rows="1" maxlength="2000" placeholder="Frag etwas zu deinen Daten …" data-q></textarea>
        <button type="submit" class="btn btn-primary btn-icon" aria-label="Senden" data-send>${icon('arrow-right')}</button>
        <button type="button" class="btn btn-icon" aria-label="Antwort stoppen" data-stop hidden>${icon('x')}</button>
      </form>
      <p class="tiny muted coach-foot">Der Coach liest nur deine eigenen Daten, kann nichts ändern und ersetzt keine ärztliche Beratung.</p>
    </section>`);

  const log = $('[data-log]', page);
  const form = $('[data-form]', page);
  const input = $('[data-q]', page);

  function renderLog(pending) {
    if (!conversation.length) {
      render(log, html`<div class="coach-empty">
        ${icon('sparkles', 'icon icon-lg')}
        <p class="muted">Zum Beispiel:</p>
        <div class="coach-suggestions">${SUGGESTIONS.map((q) => html`<button type="button" class="btn btn-sm" data-suggest="${q}">${q}</button>`)}</div>
      </div>`);
      return;
    }
    render(log, html`${conversation.map((m) => html`
      <div class="msg msg-${m.role}">${m.role === 'assistant' ? renderMarkdown(m.content) : html`<p>${m.content}</p>`}</div>`)}
      ${pending ? html`<div class="msg msg-assistant" data-pending>
        <div data-answer></div>
        <div class="msg-status" data-status><span class="spinner" aria-hidden="true"></span><span>Denkt nach …</span></div>
      </div>` : ''}`);
    log.scrollTop = log.scrollHeight;
  }

  function setBusy(busy) {
    input.disabled = busy;
    $('[data-send]', page).hidden = busy;
    $('[data-stop]', page).hidden = !busy;
  }

  async function ask(question) {
    const q = question.trim();
    if (!q || controller) return;
    conversation.push({ role: 'user', content: q });
    input.value = '';
    input.style.height = '';
    renderLog(true);
    setBusy(true);
    controller = new AbortController();
    let answer = '';
    const answerEl = () => $('[data-answer]', log);
    const statusEl = () => $('[data-status]', log);
    try {
      await streamPost('/ai/chat', { today: todayISO(), messages: conversation.slice(-12) }, (e) => {
        if (e.type === 'status') {
          const el = statusEl();
          if (el) {
            el.hidden = false; // kann nach Zwischentext erneut erscheinen (weitere Daten werden gelesen)
            el.lastElementChild.textContent = e.text;
          }
        } else if (e.type === 'delta') {
          answer += e.text;
          render(answerEl(), renderMarkdown(answer));
          statusEl()?.setAttribute('hidden', '');
          log.scrollTop = log.scrollHeight;
        } else if (e.type === 'done' && ai.mode === 'claude') {
          render($('[data-tokens]', page), tokenInfo(e.tokens));
        }
      }, { signal: controller.signal });
      conversation.push({ role: 'assistant', content: answer || 'Ich habe darauf keine Antwort gefunden.' });
    } catch (err) {
      if (err.name === 'AbortError') {
        conversation.push({ role: 'assistant', content: answer ? `${answer} …` : '(abgebrochen)' });
      } else {
        conversation.pop(); // Frage zurücknehmen, damit sie erneut gestellt werden kann
        input.value = q;
        toastError(err);
      }
    } finally {
      controller = null;
      setBusy(false);
      renderLog(false);
      input.focus();
    }
  }

  form.addEventListener('submit', (e) => {
    e.preventDefault();
    ask(input.value);
  });
  input.addEventListener('keydown', (e) => {
    if (e.key === 'Enter' && !e.shiftKey) {
      e.preventDefault();
      ask(input.value);
    }
  });
  input.addEventListener('input', () => {
    input.style.height = '';
    input.style.height = `${Math.min(160, input.scrollHeight)}px`;
  });
  page.addEventListener('click', (e) => {
    const suggestion = e.target.closest('[data-suggest]');
    if (suggestion) ask(suggestion.dataset.suggest);
    if (e.target.closest('[data-stop]')) controller?.abort();
    if (e.target.closest('[data-new]') && !controller) {
      conversation = [];
      renderLog(false);
      input.focus();
    }
  });

  renderLog(false);
  input.focus();
  // Beim Verlassen der Seite eine laufende Antwort abbrechen (spart Tokens)
  return () => controller?.abort();
}
