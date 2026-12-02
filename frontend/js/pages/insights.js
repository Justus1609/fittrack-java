/**
 * Insights: Tages-Check-in mit eigenen Fragen (Ja/Nein oder Skala) und die Muster, die FitTrack daraus
 * zusammen mit Schlaf, HRV, Ruhepuls und Energielevel findet.
 *
 * Antworten werden sofort gespeichert (kein Speichern-Knopf). Ein Regler gibt während des Ziehens
 * laufend Rückmeldung und speichert beim Loslassen.
 */
import { $, formValues, html, render } from '../lib/dom.js';
import { del, get, patch, post, put, query } from '../lib/api.js';
import { dateLong, num, relativeDay } from '../lib/format.js';
import { flip } from '../lib/motion.js';
import { mountPage, pageHeader } from '../ui/layout.js';
import { emptyState, loadingBlock, meter, status } from '../ui/components.js';
import { busy, confirmDialog, openModal, showFormError, toast, toastError } from '../ui/feedback.js';
import { icon } from '../ui/icons.js';
import { bindExplain, explainButton } from '../ui/explain.js';
import { addDays, todayISO } from '../../shared/dates.js';

const LEVEL = { good: 'good', warning: 'warning', info: 'neutral' };
/** Symbole: Auslöser (Vorlage der Frage) und Wirkung (Zielwert). */
const FACTOR_ICONS = {
  caffeine: 'coffee', caffeine_late: 'coffee', alcohol: 'wine', stress: 'zap', mood: 'smile', screen: 'smartphone',
  late_meal: 'utensils', outdoors: 'sun', relax: 'leaf', soreness: 'dumbbell',
};
const OUTCOME_ICONS = { recovery: 'battery', sleep: 'bed', hrv: 'heart', restingHr: 'pulse' };
const factorIcon = (p) => FACTOR_ICONS[p.factorTemplate] ?? 'list';
const outcomeIcon = (p) => OUTCOME_ICONS[p.outcome.key] ?? FACTOR_ICONS[p.outcomeTemplate] ?? 'list';

/** Auslöser → Wirkung als zwei Symbole. */
function iconPair(p, size = 'sm') {
  return html`<span class="pattern-icons pattern-${size}" aria-hidden="true">
    <span class="pattern-icon">${icon(factorIcon(p), 'icon icon-sm')}</span>${icon('arrow-right', 'icon icon-xs pattern-arrow')}<span class="pattern-icon">${icon(outcomeIcon(p), 'icon icon-sm')}</span></span>`;
}
const GENERAL_ICONS = new Set(['moon', 'pulse', 'heart', 'utensils', 'calendar', 'activity']);
const STATE_TEXT = {
  collecting: (s) => `Noch ${s.needed - s.days} ${s.needed - s.days === 1 ? 'Tag' : 'Tage'} bis zur ersten Auswertung`,
  one_sided: () => 'Antworten fast immer gleich – für einen Vergleich braucht es beide Seiten',
  no_pattern: () => 'Geprüft: kein klarer Zusammenhang',
  found: (s) => `${s.patterns} ${s.patterns === 1 ? 'Muster' : 'Muster'} gefunden`,
};

/** Drei Punkte für die Sicherheit eines Fundes (1 = erster Hinweis, 3 = deutlich). */
function strengthDots(strength, label) {
  return html`<span class="ci-strength" role="img" aria-label="${label}">${[1, 2, 3].map((i) => html`<span class="${i <= strength ? 'on' : ''}"></span>`)}</span>`;
}

// ------------------------------------------------------------------ Check-in

function yesNo(q) {
  const v = q.answer;
  return html`<div class="ci-toggle" role="radiogroup" aria-label="${q.text}" data-value="${v == null ? '' : v === 1 ? 'yes' : 'no'}">
    <span class="ci-thumb" aria-hidden="true"></span>
    <button type="button" role="radio" aria-checked="${String(v === 1)}" data-answer="1">Ja</button>
    <button type="button" role="radio" aria-checked="${String(v === 0)}" data-answer="0">Nein</button>
  </div>`;
}

function scale(q) {
  const empty = q.answer == null;
  const value = empty ? Math.round((q.min + q.max) / 2) : q.answer;
  const pct = ((value - q.min) / (q.max - q.min)) * 100;
  return html`<div class="ci-scale ${empty ? 'is-empty' : ''}" style="--pct:${pct}%">
    <div class="ci-scale-row">
      <input type="range" class="ci-range" min="${q.min}" max="${q.max}" step="1" value="${value}"
        aria-label="${q.text}" aria-valuetext="${empty ? 'nicht beantwortet' : value}">
      <output class="ci-readout mono" aria-hidden="true">${empty ? '–' : value}</output>
    </div>
    <div class="ci-scale-labels tiny muted"><span>${q.min}${q.lowLabel ? ` · ${q.lowLabel}` : ''}</span><span>${q.highLabel ? `${q.highLabel} · ` : ''}${q.max}</span></div>
  </div>`;
}

function questionRow(q) {
  return html`<li class="ci-q" data-q="${q.id}" data-type="${q.type}" data-answered="${String(q.answer != null)}">
    <div class="ci-q-head">
      <span class="ci-q-text">${q.text}</span>
      <button type="button" class="btn btn-ghost btn-icon btn-sm ci-clear" data-clear aria-label="Antwort auf „${q.label}“ entfernen" title="Antwort entfernen">${icon('x', 'icon icon-sm')}</button>
    </div>
    ${q.type === 'scale' ? scale(q) : yesNo(q)}
  </li>`;
}

function dayLabel(day) {
  const rel = relativeDay(day.date, day.today);
  return rel === 'Heute' || rel === 'Gestern' ? `${rel}, ${dateLong(day.date)}` : rel;
}

function checkinCard(day, templates) {
  const canBack = day.date > day.earliest;
  const canForward = day.date < day.today;
  const head = html`
    <div class="card-header">
      <div><h2>Check-in</h2><div class="sub">${dayLabel(day)}</div></div>
      <div class="row" style="gap:4px">
        <button type="button" class="btn btn-ghost btn-icon btn-sm" data-day="-1" ${canBack ? '' : 'disabled'} aria-label="Vorheriger Tag">${icon('chevron-left', 'icon icon-sm')}</button>
        <button type="button" class="btn btn-ghost btn-icon btn-sm" data-day="1" ${canForward ? '' : 'disabled'} aria-label="Nächster Tag">${icon('chevron-right', 'icon icon-sm')}</button>
      </div>
    </div>`;
  if (!day.total) {
    return html`${head}
      <div class="ci-empty">
        <p class="small">Wähle ein paar Fragen, die du jeden Abend kurz beantwortest. Nach zwei Wochen zeigt FitTrack, was davon mit deiner Erholung zusammenhängt.</p>
        <div class="ci-template-chips mt-12">${templates.slice(0, 6).map((t) => html`<button type="button" class="btn btn-sm" data-add-template="${t.id}">${icon('plus', 'icon icon-sm')} ${t.label}</button>`)}</div>
        <button type="button" class="btn btn-ghost btn-sm mt-8" data-add-question>Eigene Frage</button>
      </div>`;
  }
  return html`${head}
    <div class="row-between ci-progress-row">
      <span class="small muted" data-progress-text>${day.answered} von ${day.total} beantwortet</span>
      <span class="tiny muted" data-saved aria-live="polite"></span>
    </div>
    <div data-progress>${meter((day.answered / day.total) * 100, { thin: true, label: `${day.answered} von ${day.total} Fragen beantwortet` })}</div>
    <ol class="ci-list">${day.questions.map(questionRow)}</ol>
    <p class="tiny muted mt-12" data-done-hint>${day.answered === day.total
      ? 'Alles beantwortet. Deine Antworten fließen morgen früh zusammen mit Schlaf und Erholung in die Auswertung ein.'
      : 'Antworten werden sofort gespeichert. Am besten abends, wenn der Tag gelaufen ist.'}</p>
    <p class="tiny muted mt-4">Unterwegs? Der Telegram-Bot fragt dich abends per Knopfdruck, mit /checkin jederzeit.
      <a href="#/profile?section=telegram">Erinnerung einrichten</a></p>`;
}

// ------------------------------------------------------------------ Muster

/**
 * Jeder Tag ein Punkt: oben die Tage mit „Ja“ bzw. hohem Wert, unten die Vergleichstage, dazu die Mittelwerte.
 * Die Streuung zeigt ehrlich, wie sicher ein Unterschied ist – mehr als zwei Balken es könnten.
 */
function stripPlot(p) {
  const all = p.groups.flatMap((g) => g.values);
  let lo = Math.min(...all);
  let hi = Math.max(...all);
  const pad = (hi - lo) * 0.06 || 1;
  lo -= pad;
  hi += pad;
  const x = (v) => ((v - lo) / (hi - lo)) * 100;
  const decimals = p.outcome.unit === 'h' || p.outcome.unit === 'bpm' || p.outcome.key === 'question' ? 1 : 0;
  // Gleiche Werte stapeln sich abwechselnd über und unter der Linie (Punktdiagramm), statt sich zu verdecken
  const offsets = (values) => {
    const seen = new Map();
    const raw = values.map((v) => {
      const bin = Math.round(x(v) / 1.4);
      const k = seen.get(bin) ?? 0;
      seen.set(bin, k + 1);
      return k === 0 ? 0 : (k % 2 ? -1 : 1) * Math.ceil(k / 2);
    });
    const most = Math.max(1, ...raw.map(Math.abs));
    const step = Math.min(9, 22 / most);
    return raw.map((o) => o * step);
  };
  return html`<div class="strip" role="img" aria-label="${p.groups.map((g) => `${g.label}: Durchschnitt ${num(g.mean, decimals)} ${p.outcome.unit}, ${g.n} Tage`).join('; ')}">
    ${p.groups.map((g, gi) => html`<div class="strip-lane ${gi === 0 ? 'is-focus' : ''}">
      <span class="strip-label small">${p.compare?.[gi]?.label ?? g.label}<span class="tiny muted"> · ${g.n} Tage</span></span>
      <div class="strip-track">
        ${((ys) => g.values.map((v, i) => html`<span class="strip-dot" style="left:${x(v)}%;--y:${ys[i]}px"></span>`))(offsets(g.values))}
        <span class="strip-mean" style="left:${x(g.mean)}%"><span class="mono">Ø ${num(g.mean, decimals)}</span></span>
      </div>
    </div>`)}
    <div class="strip-axis tiny muted mono"><span>${num(lo + pad, decimals)}</span><span>${p.outcome.label}${p.outcome.unit ? ` (${p.outcome.unit})` : ''}${p.outcome.nextDay ? ', am nächsten Morgen' : ''}</span><span>${num(hi - pad, decimals)}</span></div>
  </div>`;
}

function heroCard(p) {
  return html`<section class="card ci-hero">
    <div class="card-header">
      <div class="row" style="gap:12px;align-items:flex-start">${iconPair(p, 'md')}<div><h2>${p.title}</h2><div class="sub">Stärkster Zusammenhang der letzten 90 Tage</div></div></div>
      ${explainButton('insights')}
    </div>
    <div class="ci-hero-figure">
      <span class="stat-hero">${p.value}<span class="unit">${p.unit}</span></span>
      ${status(p.level === 'info' ? 'good' : p.level, p.level === 'good' ? 'Hilft dir' : p.level === 'warning' ? 'Kostet Erholung' : 'Auffällig')}
    </div>
    <p class="ci-hero-text">${p.text}</p>
    ${stripPlot(p)}
    <div class="row mt-12 tiny muted" style="gap:8px">${strengthDots(p.strength, p.confidence)}<span>${p.confidence}</span></div>
  </section>`;
}

function patternCard(p) {
  return html`<article class="pattern-card pattern-${LEVEL[p.level] ?? 'neutral'}" data-pattern="${p.id}">
    <div class="pattern-head">${iconPair(p, 'md')}<span class="small strong">${p.title}</span></div>
    <div class="pattern-figure"><span class="pattern-value">${p.value}<span class="unit">${p.unit}</span></span>
      <span class="small muted">${p.caption}</span></div>
    <details class="pattern-details">
      <summary class="btn btn-sm btn-ghost">Details ${icon('chevron-down', 'icon icon-sm')}</summary>
      <p class="small">${p.text}</p>
      <div class="row tiny muted mt-8" style="gap:6px">${strengthDots(p.strength, p.confidence)}${p.confidence}</div>
    </details>
  </article>`;
}

function noPatternCard(overview) {
  const ready = overview.questions.filter((s) => s.state !== 'collecting').length;
  return html`<section class="card ci-hero">
    <div class="card-header"><div><h2>Muster</h2><div class="sub">Aus deinen Antworten und deinen Körperdaten</div></div>${explainButton('insights')}</div>
    ${emptyState({
      iconName: 'scatter',
      title: ready ? 'Noch kein klarer Zusammenhang' : 'Noch zu wenige Tage',
      text: ready
        ? 'Deine Antworten unterscheiden sich bisher nicht deutlich genug in Schlaf, HRV oder Erholung. Mit jedem Tag wird die Auswertung genauer.'
        : `Ab ${overview.method.minDays} beantworteten Tagen je Frage sucht FitTrack nach Mustern. Schlaf-, HRV- oder Pulswerte braucht es dafür auch.`,
    })}
  </section>`;
}

function questionsCard(qs, overview) {
  const byId = new Map(overview.questions.map((s) => [s.questionId, s]));
  return html`<section class="card">
    <div class="card-header">
      <div><h2>Deine Fragen</h2><div class="sub">${qs.questions.length} von höchstens ${qs.maxQuestions} · pausierte Fragen erscheinen nicht im Check-in</div></div>
      <button type="button" class="btn btn-sm" data-add-question ${qs.questions.length >= qs.maxQuestions ? 'disabled' : ''}>${icon('plus', 'icon icon-sm')} Frage</button>
    </div>
    ${qs.questions.length ? html`<ul class="ci-manage">${qs.questions.map((q, i) => {
      const s = byId.get(q.id);
      const progress = s ? Math.min(100, (s.days / s.needed) * 100) : 0;
      return html`<li data-manage="${q.id}" class="${q.active ? '' : 'is-paused'}">
        <div class="ci-manage-main">
          <div class="row" style="gap:8px"><span class="strong">${q.label}</span><span class="badge">${q.type === 'scale' ? `Skala ${q.min}–${q.max}` : 'Ja/Nein'}</span>${q.active ? '' : html`<span class="badge">Pausiert</span>`}</div>
          <div class="tiny muted">${q.text}</div>
          ${s ? html`<div class="ci-manage-state tiny ${s.state === 'found' ? 'strong' : 'muted'}">
            ${s.state === 'collecting' ? meter(progress, { thin: true, neutral: true, label: `${s.days} von ${s.needed} Tagen` }) : ''}
            <span>${STATE_TEXT[s.state]?.(s) ?? ''}${s.state !== 'collecting' ? ` · ${s.days} Tage beantwortet` : ''}</span></div>` : ''}
        </div>
        <div class="ci-manage-actions">
          <button type="button" class="btn btn-ghost btn-icon btn-sm" data-move="-1" ${i === 0 ? 'disabled' : ''} aria-label="„${q.label}“ nach oben">${icon('chevron-up', 'icon icon-sm')}</button>
          <button type="button" class="btn btn-ghost btn-icon btn-sm" data-move="1" ${i === qs.questions.length - 1 ? 'disabled' : ''} aria-label="„${q.label}“ nach unten">${icon('chevron-down', 'icon icon-sm')}</button>
          <button type="button" class="btn btn-ghost btn-icon btn-sm" data-edit aria-label="„${q.label}“ bearbeiten">${icon('edit', 'icon icon-sm')}</button>
          <button type="button" class="btn btn-ghost btn-icon btn-sm" data-toggle-active aria-label="„${q.label}“ ${q.active ? 'pausieren' : 'fortsetzen'}">${icon(q.active ? 'pause' : 'play', 'icon icon-sm')}</button>
          <button type="button" class="btn btn-ghost btn-icon btn-sm" data-delete aria-label="„${q.label}“ löschen">${icon('trash', 'icon icon-sm')}</button>
        </div>
      </li>`;
    })}</ul>` : html`<p class="small muted">Noch keine Fragen. Starte mit einer Vorlage oder einer eigenen Frage.</p>`}
  </section>`;
}

function generalCard(general) {
  return html`<section class="card">
    <div class="card-header"><div><h2>Ohne Fragebogen</h2><div class="sub">Zusammenhänge aus Schlaf, Puls, Training und Ernährung der letzten ${general.days} Tage</div></div></div>
    ${general.insights.length ? html`<div class="stack" style="gap:12px">${general.insights.map((i) => html`
      <article class="ci-general">
        <span class="ci-general-icon">${icon(GENERAL_ICONS.has(i.icon) ? i.icon : 'info', 'icon icon-sm')}</span>
        <div><strong class="small">${i.title}</strong><p class="small muted">${i.text}</p></div>
      </article>`)}</div>`
      : html`<p class="small muted">${general.hint}</p>`}
  </section>`;
}

// ------------------------------------------------------------------ Frage anlegen / bearbeiten

function questionDialog({ templates, question }) {
  return new Promise((resolve) => {
    const editing = Boolean(question);
    const isScale = question?.type === 'scale';
    const { dialog, close } = openModal({
      title: editing ? 'Frage bearbeiten' : 'Frage hinzufügen',
      subtitle: editing ? 'Die Art der Frage bleibt, damit die bisherigen Antworten weiter passen.' : 'Eine Vorlage antippen oder eine eigene Frage formulieren',
      content: html`<form class="form" id="question-form">
        ${!editing && templates.length ? html`<div class="field"><span class="label">Vorlagen</span>
          <div class="ci-template-chips">${templates.map((t) => html`<button type="button" class="btn btn-sm" data-template="${t.id}">${t.label}<span class="tiny muted">${t.type === 'scale' ? `${t.min}–${t.max}` : 'Ja/Nein'}</span></button>`)}</div></div>
          <div class="ci-divider tiny muted"><span>oder eigene Frage</span></div>` : ''}
        <div class="field"><label for="cq-text">Frage</label>
          <input class="input" id="cq-text" name="text" maxlength="120" required value="${question?.text ?? ''}" placeholder="z. B. Hast du heute Koffein getrunken?"></div>
        <div class="field"><label for="cq-label">Kurzname</label>
          <input class="input" id="cq-label" name="label" maxlength="28" required value="${question?.label ?? ''}" placeholder="z. B. Koffein">
          <span class="hint">So heißt die Frage in den Auswertungen</span></div>
        ${editing ? '' : html`<div class="field"><span class="label">Art</span>
          <div class="segmented" role="radiogroup" aria-label="Art der Frage">
            <label><input type="radio" name="type" value="yes_no" checked>Ja / Nein</label>
            <label><input type="radio" name="type" value="scale">Skala</label>
          </div></div>`}
        <div class="ci-scale-fields" ${editing ? (isScale ? '' : 'hidden') : 'hidden'}>
          ${editing ? '' : html`<div class="form-row">
            <div class="field"><label for="cq-min">Von</label><input class="input" id="cq-min" name="min" type="number" min="0" max="9" value="1"></div>
            <div class="field"><label for="cq-max">Bis</label><input class="input" id="cq-max" name="max" type="number" min="2" max="10" value="10"></div>
          </div>`}
          <div class="form-row mt-12">
            <div class="field"><label for="cq-low">Beschriftung links</label><input class="input" id="cq-low" name="lowLabel" maxlength="20" value="${question?.lowLabel ?? ''}" placeholder="z. B. kaum"></div>
            <div class="field"><label for="cq-high">Beschriftung rechts</label><input class="input" id="cq-high" name="highLabel" maxlength="20" value="${question?.highLabel ?? ''}" placeholder="z. B. sehr viel"></div>
          </div>
        </div>
        <div data-error></div></form>`,
      actions: html`<button class="btn" type="button" data-close>Abbrechen</button><button class="btn btn-primary" type="submit" form="question-form">${editing ? 'Speichern' : 'Hinzufügen'}</button>`,
      onClose: () => resolve(null),
    });
    const form = $('#question-form', dialog);
    const scaleFields = $('.ci-scale-fields', form);
    form.addEventListener('change', (e) => {
      if (e.target.name === 'type') scaleFields.hidden = e.target.value !== 'scale';
    });
    const submit = async (body, button) => {
      await busy(button, async () => {
        try {
          const res = editing ? await patch(`/insights/questions/${question.id}`, body) : await post('/insights/questions', body);
          resolve(res.question);
          close();
        } catch (err) { showFormError($('[data-error]', form), err); }
      });
    };
    form.addEventListener('click', (e) => {
      const t = e.target.closest('[data-template]');
      if (t) submit({ template: t.dataset.template }, t);
    });
    form.addEventListener('submit', (e) => {
      e.preventDefault();
      const v = formValues(form);
      const body = { text: v.text, label: v.label };
      if (!editing) body.type = v.type;
      if (editing ? isScale : v.type === 'scale') {
        if (!editing) {
          body.min = Number(v.min);
          body.max = Number(v.max);
        }
        body.lowLabel = v.lowLabel || null;
        body.highLabel = v.highLabel || null;
      }
      submit(body, dialog.querySelector('[form=question-form]'));
    });
    (editing ? form.text : form.querySelector('[data-template]') ?? form.text).focus();
  });
}

// ------------------------------------------------------------------ Seite

export async function insightsPage({ query: q }) {
  const today = todayISO();
  let date = q.get('date') && q.get('date') <= today ? q.get('date') : today;
  let day;
  let overview;
  let qs;

  const page = mountPage('insights', html`
    ${pageHeader({
      title: 'Insights',
      lead: 'Ein paar Fragen am Abend, und FitTrack findet heraus, was deinen Schlaf, deine HRV und deine Erholung am nächsten Morgen beeinflusst.',
    })}
    <div class="ci-top">
      <section class="card ci-card" data-checkin>${loadingBlock()}</section>
      <div class="stack" style="gap:16px;min-width:0"><div data-hero></div><div data-general></div></div>
    </div>
    <div data-patterns></div>
    <div class="section" data-questions></div>`);
  bindExplain(page);
  const box = {
    checkin: $('[data-checkin]', page),
    hero: $('[data-hero]', page),
    patterns: $('[data-patterns]', page),
    questions: $('[data-questions]', page),
    general: $('[data-general]', page),
  };

  const drawCheckin = () => render(box.checkin, checkinCard(day, qs.templates));
  const drawResults = () => {
    const [top, ...rest] = overview.patterns;
    render(box.hero, top ? heroCard(top) : noPatternCard(overview));
    render(box.patterns, rest.length ? html`<section class="section">
      <div class="section-title"><h2>Weitere Muster</h2><span class="tiny muted">${overview.tested} Vergleiche geprüft, ${overview.patterns.length} auffällig</span></div>
      <div class="pattern-grid">${rest.map(patternCard)}</div></section>` : '');
    render(box.questions, questionsCard(qs, overview));
    render(box.general, generalCard(overview.general));
  };

  async function loadDay() {
    day = await get(`/insights/checkin${query({ date })}`);
    drawCheckin();
  }
  async function loadResults() {
    [overview, qs] = await Promise.all([get(`/insights${query({ date: today })}`), get('/insights/questions')]);
    drawResults();
  }

  try {
    [day, overview, qs] = await Promise.all([
      get(`/insights/checkin${query({ date })}`),
      get(`/insights${query({ date: today })}`),
      get('/insights/questions'),
    ]);
  } catch (err) {
    render(box.checkin, html`<p class="small muted">${err.message}</p>`);
    return;
  }
  drawCheckin();
  drawResults();

  // ---------------------------------------------------------- Antworten speichern
  let savedTimer;
  const paintProgress = () => {
    day.answered = day.questions.filter((x) => x.answer != null).length;
    const text = $('[data-progress-text]', box.checkin);
    if (!text) return;
    text.textContent = `${day.answered} von ${day.total} beantwortet`;
    const bar = $('[data-progress] .meter', box.checkin);
    bar.setAttribute('aria-valuenow', Math.round((day.answered / day.total) * 100));
    bar.firstElementChild.style.width = `${(day.answered / day.total) * 100}%`;
    $('[data-done-hint]', box.checkin).textContent = day.answered === day.total
      ? 'Alles beantwortet. Deine Antworten fließen morgen früh zusammen mit Schlaf und Erholung in die Auswertung ein.'
      : 'Antworten werden sofort gespeichert. Am besten abends, wenn der Tag gelaufen ist.';
  };
  const showSaved = (text) => {
    const el = $('[data-saved]', box.checkin);
    if (!el) return;
    el.textContent = text;
    clearTimeout(savedTimer);
    savedTimer = setTimeout(() => { el.textContent = ''; }, 1600);
  };

  async function answer(questionId, value) {
    const qq = day.questions.find((x) => x.id === questionId);
    const before = qq.answer;
    qq.answer = value;
    paintProgress();
    try {
      await put('/insights/checkin', { date, answers: [{ questionId, value }] });
      showSaved(value == null ? 'Entfernt' : 'Gespeichert');
    } catch (err) {
      qq.answer = before;
      drawCheckin();
      toastError(err);
    }
  }

  const setToggle = (row, value) => {
    const t = $('.ci-toggle', row);
    t.dataset.value = value == null ? '' : value === 1 ? 'yes' : 'no';
    t.querySelectorAll('[role=radio]').forEach((b) => b.setAttribute('aria-checked', String(Number(b.dataset.answer) === value)));
    row.dataset.answered = String(value != null);
  };
  const setScale = (row, value, q) => {
    const wrap = $('.ci-scale', row);
    const input = $('.ci-range', row);
    wrap.classList.toggle('is-empty', value == null);
    const shown = value ?? Math.round((q.min + q.max) / 2);
    input.value = shown;
    wrap.style.setProperty('--pct', `${((shown - q.min) / (q.max - q.min)) * 100}%`);
    $('.ci-readout', row).textContent = value == null ? '–' : value;
    input.setAttribute('aria-valuetext', value == null ? 'nicht beantwortet' : String(value));
    row.dataset.answered = String(value != null);
  };

  box.checkin.addEventListener('click', async (e) => {
    const nav = e.target.closest('[data-day]');
    if (nav) {
      const next = addDays(date, Number(nav.dataset.day));
      if (next > day.today || next < day.earliest) return;
      date = next;
      await loadDay().catch(toastError);
      return;
    }
    const tpl = e.target.closest('[data-add-template]');
    if (tpl) {
      await busy(tpl, async () => {
        try {
          await post('/insights/questions', { template: tpl.dataset.addTemplate });
          await Promise.all([loadDay(), loadResults()]);
        } catch (err) { toastError(err); }
      });
      return;
    }
    if (e.target.closest('[data-add-question]')) {
      addQuestion();
      return;
    }
    const row = e.target.closest('[data-q]');
    if (!row) return;
    const id = Number(row.dataset.q);
    const qq = day.questions.find((x) => x.id === id);
    const yes = e.target.closest('[data-answer]');
    if (yes) {
      const value = Number(yes.dataset.answer);
      if (qq.answer === value) return;
      setToggle(row, value);
      answer(id, value);
      return;
    }
    if (e.target.closest('[data-clear]')) {
      if (qq.type === 'scale') setScale(row, null, qq);
      else setToggle(row, null);
      answer(id, null);
    }
  });
  // Regler: Anzeige folgt dem Finger, gespeichert wird beim Loslassen (change)
  box.checkin.addEventListener('input', (e) => {
    if (!e.target.matches('.ci-range')) return;
    const row = e.target.closest('[data-q]');
    const qq = day.questions.find((x) => x.id === Number(row.dataset.q));
    const value = Number(e.target.value);
    const wrap = $('.ci-scale', row);
    wrap.classList.remove('is-empty');
    wrap.style.setProperty('--pct', `${((value - qq.min) / (qq.max - qq.min)) * 100}%`);
    $('.ci-readout', row).textContent = value;
    e.target.setAttribute('aria-valuetext', String(value));
    row.dataset.answered = 'true';
  });
  box.checkin.addEventListener('change', (e) => {
    if (!e.target.matches('.ci-range')) return;
    const row = e.target.closest('[data-q]');
    const id = Number(row.dataset.q);
    const value = Number(e.target.value);
    if (day.questions.find((x) => x.id === id).answer === value) return;
    answer(id, value);
  });

  // ---------------------------------------------------------- Fragen verwalten
  async function addQuestion() {
    const created = await questionDialog({ templates: qs.templates });
    if (!created) return;
    toast(`„${created.label}“ steht ab jetzt im Check-in.`, 'success');
    await Promise.all([loadDay(), loadResults()]).catch(toastError);
  }

  box.questions.addEventListener('click', async (e) => {
    if (e.target.closest('[data-add-question]')) {
      addQuestion();
      return;
    }
    const item = e.target.closest('[data-manage]');
    if (!item) return;
    const id = Number(item.dataset.manage);
    const qq = qs.questions.find((x) => x.id === id);
    const move = e.target.closest('[data-move]');
    try {
      if (move) {
        const ids = qs.questions.map((x) => x.id);
        const from = ids.indexOf(id);
        const to = from + Number(move.dataset.move);
        [ids[from], ids[to]] = [ids[to], ids[from]];
        const list = $('.ci-manage', box.questions);
        const updated = await put('/insights/questions/order', { ids });
        qs = { ...qs, ...updated };
        flip(list, '[data-manage]', (el) => el.dataset.manage, () => render(box.questions, questionsCard(qs, overview)));
        $(`[data-manage="${id}"] [data-move="${move.dataset.move}"]`, box.questions)?.focus();
        await loadDay();
      } else if (e.target.closest('[data-edit]')) {
        const saved = await questionDialog({ question: qq });
        if (saved) await Promise.all([loadDay(), loadResults()]);
      } else if (e.target.closest('[data-toggle-active]')) {
        await patch(`/insights/questions/${id}`, { active: !qq.active });
        toast(qq.active ? `„${qq.label}“ pausiert. Die bisherigen Antworten bleiben in der Auswertung.` : `„${qq.label}“ ist wieder im Check-in.`, 'success');
        await Promise.all([loadDay(), loadResults()]);
      } else if (e.target.closest('[data-delete]')) {
        const okDelete = await confirmDialog({
          title: `„${qq.label}“ löschen?`,
          text: 'Die Frage und alle Antworten darauf werden gelöscht. Wenn du sie nur eine Weile nicht beantworten willst, pausiere sie stattdessen.',
          confirmLabel: 'Löschen',
          danger: true,
        });
        if (!okDelete) return;
        await del(`/insights/questions/${id}`);
        toast('Frage gelöscht.', 'success');
        await Promise.all([loadDay(), loadResults()]);
      }
    } catch (err) { toastError(err); }
  });
}
