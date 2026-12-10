/**
 * Gespräch mit dem KI-Coach – geteilt von der Seite „KI-Coach“ und dem Chat-Fenster unten rechts.
 *
 * Verlauf, laufende Antwort und angefangene Frage liegen hier und nicht in einer Ansicht: So setzt
 * „Vergrößern“ das Gespräch auf der Seite nahtlos fort, auch wenn gerade eine Antwort hereinkommt.
 * Alles bleibt nur im Arbeitsspeicher (kein localStorage), weil es Gesundheitsdaten enthält,
 * und wird beim Abmelden gelöscht (resetCoachChat).
 */
import { $, escapeHtml, html, raw, render } from '../lib/dom.js';
import { api, streamPost } from '../lib/api.js';
import { state } from '../lib/state.js';
import { todayISO } from '../../shared/dates.js';
import { busy, toast, toastError } from './feedback.js';
import { status } from './components.js';
import { icon } from './icons.js';

export const SUGGESTIONS = [
  'Wie viel kann ich heute trainieren?',
  'Kann ich mein nächstes Training um einen Tag verschieben?',
  'Wie hat sich mein Gewicht im letzten Monat entwickelt?',
  'Habe ich diese Woche genug Eiweiß gegessen?',
  'Wie läuft mein Trainingsplan?',
  'Wie ist mein Fitnessalter entstanden?',
];

export const ACCESS = {
  pending: ['warning', 'Dein KI-Zugang wartet auf Freigabe', 'Ein Admin muss den KI-Coach für dich freischalten. Danach kannst du hier Fragen zu deinen Daten stellen.'],
  rejected: ['critical', 'KI-Zugang nicht freigegeben', 'Der Admin hat deinen KI-Zugang nicht freigegeben. Wende dich bei Fragen an den Admin.'],
  revoked: ['critical', 'KI-Zugang entzogen', 'Dein KI-Zugang wurde vom Admin entzogen.'],
};
const ACCESS_BADGE = { pending: 'Wartet auf Freigabe', rejected: 'Abgelehnt', revoked: 'Entzogen' };

/** Hinweis für Nutzer ohne KI-Freigabe. */
export function accessNotice(ai) {
  const [level, title, text] = ACCESS[ai.status] ?? ACCESS.pending;
  return html`<div class="empty">${icon('lock')}<h3>${title}</h3><p>${text}</p>${status(level, ACCESS_BADGE[ai.status] ?? ACCESS_BADGE.pending)}</div>`;
}

// ------------------------------------------------------------------ gemeinsamer Zustand

const chat = {
  messages: [],
  /** AbortController der laufenden Antwort (null, wenn keine läuft) */
  controller: null,
  /** Laufende Antwort: bisheriger Text und Statuszeile („Liest Trainingsdaten …“) */
  pending: null,
  /** Angefangene Frage, die beim Wechsel zwischen Fenster und Seite mitwandert */
  draft: '',
  /** Spricht der Coach gerade (Antworttext kommt herein)? */
  talking: false,
};

const listeners = new Set();
const emit = (what, detail) => listeners.forEach((fn) => fn(what, detail));

/** Benachrichtigung bei Änderungen: 'log' · 'delta' · 'status' · 'busy' · 'talk' · 'tokens'. */
export function subscribeCoach(fn) {
  listeners.add(fn);
  return () => listeners.delete(fn);
}

export const coachBusy = () => Boolean(chat.controller);

function setTalking(talking) {
  if (chat.talking === talking) return;
  chat.talking = talking;
  document.querySelectorAll('[data-coach-face]').forEach((el) => el.classList.toggle('is-talking', talking));
  emit('talk');
}

/** Gespräch verwerfen (Neues Gespräch, Abmelden). */
export function resetCoachChat() {
  chat.controller?.abort();
  chat.messages = [];
  chat.draft = '';
  emit('log');
}

/** Gesicht des Coaches; bewegt den Mund, solange eine Antwort hereinkommt. */
export function coachFace(size = 'md') {
  return html`<span class="coach-face coach-face-${size}${chat.talking ? ' is-talking' : ''}" data-coach-face aria-hidden="true">
    <img src="coach/coach-head.png" alt="" width="192" height="192" decoding="async">
    <img class="coach-face-talk" src="coach/coach-head-talk.png" alt="" width="192" height="192" decoding="async">
  </span>`;
}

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

/** Frage senden und die Antwort streamen. Läuft unabhängig von der Ansicht weiter. */
async function ask(question) {
  const q = question.trim();
  if (!q || chat.controller) return;
  chat.messages.push({ role: 'user', content: q });
  chat.pending = { answer: '', status: 'Denkt nach …' };
  chat.controller = new AbortController();
  emit('log', { fresh: true });
  emit('busy');
  const proposals = [];
  const { pending } = chat;
  try {
    const history = chat.messages.slice(-12).map((m) => ({ role: m.role, content: m.content }));
    await streamPost('/ai/chat', { today: todayISO(), messages: history }, (e) => {
      if (e.type === 'proposal') {
        proposals.push(e.proposal);
      } else if (e.type === 'status') {
        // kann nach Zwischentext erneut erscheinen (weitere Daten werden gelesen)
        pending.status = e.text;
        setTalking(false);
        emit('status');
      } else if (e.type === 'delta') {
        pending.answer += e.text;
        pending.status = null;
        setTalking(true);
        emit('delta');
      } else if (e.type === 'done' && e.tokens) {
        if (state.aiStatus) state.aiStatus.tokens = e.tokens;
        emit('tokens', e.tokens);
      }
    }, { signal: chat.controller.signal });
    chat.messages.push({ role: 'assistant', content: pending.answer || 'Ich habe darauf keine Antwort gefunden.', proposals });
  } catch (err) {
    if (err.name === 'AbortError') {
      // Nach „Neues Gespräch“ ist der Verlauf schon leer – dann nichts mehr anhängen
      if (chat.messages.length) chat.messages.push({ role: 'assistant', content: pending.answer ? `${pending.answer} …` : '(abgebrochen)' });
    } else {
      chat.messages.pop(); // Frage zurücknehmen, damit sie erneut gestellt werden kann
      chat.draft = q;
      toastError(err);
    }
  } finally {
    chat.controller = null;
    chat.pending = null;
    setTalking(false);
    emit('busy');
    emit('log');
  }
}

// ------------------------------------------------------------------ Ansicht

/** Bestätigungskarte für einen Vorschlag des Coaches (F11). Ausgeführt wird erst nach dem Klick. */
const proposalCard = (p, msgIndex, i) => html`<div class="proposal ${p.state ? `proposal-${p.state}` : ''}">
  <div class="row" style="gap:8px">${icon(p.state === 'done' ? 'check-circle' : 'arrow-right', 'icon icon-sm')}<strong>${p.title}</strong></div>
  ${p.reason ? html`<p class="small muted">${p.reason}</p>` : ''}
  ${p.state === 'done' ? html`<span class="small text-good">Erledigt</span>`
    : p.state === 'dismissed' ? html`<span class="small muted">Verworfen</span>`
    : html`<div class="row"><button type="button" class="btn btn-sm btn-primary" data-confirm-proposal="${msgIndex}:${i}">${p.confirmLabel ?? 'Bestätigen'}</button>
      <button type="button" class="btn btn-sm btn-ghost" data-dismiss-proposal="${msgIndex}:${i}">Nein, danke</button></div>`}
</div>`;

let viewCount = 0;

/**
 * Verlauf, Eingabefeld und Hinweis in `root` aufbauen.
 * @param compact kleines Fenster: Begrüßung mit Bild, weniger Vorschläge, kürzerer Hinweis
 * @returns Aufräumfunktion (merkt sich die angefangene Frage; eine laufende Antwort läuft weiter)
 */
export function mountCoachChat(root, { compact = false, autofocus = true } = {}) {
  const id = `coach-q-${viewCount += 1}`;
  render(root, html`
    <div class="coach-log" data-log aria-live="polite"></div>
    <form class="coach-input" data-form>
      <label for="${id}" class="visually-hidden">Deine Frage</label>
      <textarea id="${id}" class="textarea" rows="1" maxlength="2000" placeholder="${compact ? 'Frag deinen Coach …' : 'Frag etwas zu deinen Daten …'}" data-q></textarea>
      <button type="submit" class="btn btn-primary btn-icon" aria-label="Senden" data-send>${icon('arrow-right')}</button>
      <button type="button" class="btn btn-icon" aria-label="Antwort stoppen" data-stop hidden>${icon('x')}</button>
    </form>
    <p class="tiny muted coach-foot">${compact
      ? 'Liest nur deine Daten, ändert nichts selbst. Kein Ersatz für ärztliche Beratung.'
      : 'Der Coach liest nur deine eigenen Daten und ändert nichts selbst – Vorschläge führst du per Klick aus. Er ersetzt keine ärztliche Beratung.'}</p>`);

  const log = $('[data-log]', root);
  const input = $('[data-q]', root);
  const answerEl = () => $('[data-answer]', log);
  const statusEl = () => $('[data-status]', log);

  function emptyState() {
    const suggestions = compact ? SUGGESTIONS.slice(0, 3) : SUGGESTIONS;
    const buttons = html`<div class="coach-suggestions">${suggestions.map((q) => html`<button type="button" class="btn btn-sm" data-suggest="${q}">${q}</button>`)}</div>`;
    if (compact) {
      return html`<div class="coach-empty coach-hello">
        <img class="coach-hello-art" src="coach/coach-wave.png" alt="" width="320" height="292" decoding="async">
        <p><strong>Hi, ich bin dein Coach!</strong><br><span class="muted">Frag mich zu Training, Körperdaten und Ernährung.</span></p>
        ${buttons}
      </div>`;
    }
    return html`<div class="coach-empty">${icon('message', 'icon icon-lg')}<p class="muted">Zum Beispiel:</p>${buttons}</div>`;
  }

  function renderLog({ fresh = false } = {}) {
    const { messages, pending } = chat;
    if (!messages.length) {
      render(log, emptyState());
      return;
    }
    // Nur die gerade gesendete Frage und die Antwortblase erscheinen mit Bewegung, nicht der ganze Verlauf
    const freshIndex = fresh ? messages.length - 1 : -1;
    render(log, html`${messages.map((m, mi) => html`
      <div class="msg msg-${m.role}${mi === freshIndex ? ' msg-enter' : ''}">${m.role === 'assistant' ? renderMarkdown(m.content) : html`<p>${m.content}</p>`}
        ${m.proposals?.length ? html`<div class="proposals">${m.proposals.map((p, i) => proposalCard(p, mi, i))}</div>` : ''}</div>`)}
      ${pending ? html`<div class="msg msg-assistant${fresh ? ' msg-enter' : ''}" data-pending>
        <div data-answer>${pending.answer ? renderMarkdown(pending.answer) : ''}</div>
        <div class="msg-status" data-status ${pending.status ? '' : raw('hidden')}><span class="spinner" aria-hidden="true"></span><span>${pending.status ?? ''}</span></div>
      </div>` : ''}`);
    log.scrollTop = log.scrollHeight;
  }

  function renderBusy() {
    const isBusy = coachBusy();
    input.disabled = isBusy;
    $('[data-send]', root).hidden = isBusy;
    $('[data-stop]', root).hidden = !isBusy;
    if (!isBusy && chat.draft && !input.value) {
      input.value = chat.draft; // fehlgeschlagene Frage zurück ins Feld
      chat.draft = '';
    }
  }

  const unsubscribe = subscribeCoach((what, detail) => {
    if (what === 'log') renderLog(detail);
    if (what === 'busy') {
      renderBusy();
      if (!coachBusy() && root.contains(document.activeElement)) input.focus();
    }
    if (what === 'delta' && chat.pending) {
      const el = answerEl();
      if (el) render(el, renderMarkdown(chat.pending.answer));
      statusEl()?.setAttribute('hidden', '');
      log.scrollTop = log.scrollHeight;
    }
    if (what === 'status' && chat.pending) {
      const el = statusEl();
      if (el) {
        el.hidden = false;
        el.lastElementChild.textContent = chat.pending.status;
      }
    }
  });

  function send() {
    const q = input.value;
    if (!q.trim() || coachBusy()) return;
    input.value = '';
    input.style.height = '';
    ask(q);
  }

  root.addEventListener('submit', (e) => {
    e.preventDefault();
    send();
  });
  input.addEventListener('keydown', (e) => {
    if (e.key === 'Enter' && !e.shiftKey) {
      e.preventDefault();
      send();
    }
  });
  input.addEventListener('input', () => {
    input.style.height = '';
    input.style.height = `${Math.min(160, input.scrollHeight)}px`;
  });
  root.addEventListener('click', async (e) => {
    const confirmBtn = e.target.closest('[data-confirm-proposal]');
    const dismissBtn = e.target.closest('[data-dismiss-proposal]');
    if (confirmBtn || dismissBtn) {
      const [mi, i] = (confirmBtn ?? dismissBtn).dataset[confirmBtn ? 'confirmProposal' : 'dismissProposal'].split(':').map(Number);
      const proposal = chat.messages[mi]?.proposals?.[i];
      if (!proposal) return;
      if (dismissBtn) {
        proposal.state = 'dismissed';
        emit('log');
        return;
      }
      await busy(confirmBtn, async () => {
        try {
          // Die normale API mit der normalen Prüfung – der Coach selbst schreibt nie in die Datenbank
          const { method, path, body } = proposal.request;
          await api(path, { method, body });
          proposal.state = 'done';
          state.zones = null; // z. B. neuer Ruhepuls
          toast('Erledigt.', 'success');
        } catch (err) { toastError(err); }
      });
      emit('log');
      return;
    }
    const suggestion = e.target.closest('[data-suggest]');
    if (suggestion) ask(suggestion.dataset.suggest);
    if (e.target.closest('[data-stop]')) chat.controller?.abort();
  });

  // Angefangene Frage aus der anderen Ansicht übernehmen
  input.value = chat.draft;
  chat.draft = '';
  renderLog();
  renderBusy();
  if (autofocus) input.focus();

  return () => {
    unsubscribe();
    if (input.value.trim()) chat.draft = input.value;
  };
}
