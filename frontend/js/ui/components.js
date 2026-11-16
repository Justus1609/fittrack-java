/** Wiederverwendbare Darstellungs-Bausteine (geben html``-Fragmente zurück). */
import { html } from '../lib/dom.js';
import { duration, num } from '../lib/format.js';
import { icon, SPORT_ICONS } from './icons.js';
import { miniRunner, raceTrack, setRaceProgress } from './race.js';
import { INTENSITIES, SPORTS } from '../../shared/constants.js';
import { indoorLabel, sessionWeatherMark } from './weather.js';

const STATUS_ICONS = { good: 'check-circle', warning: 'alert-triangle', serious: 'alert-circle', critical: 'x-circle' };

/** Statusanzeige: Farbe nie allein, immer mit Symbol und Text. */
export function status(level, text) {
  return html`<span class="status status-${level}">${icon(STATUS_ICONS[level] ?? 'info')}<span>${text}</span></span>`;
}

export function energyStatus(score) {
  if (score >= 50) return 'good';
  if (score >= 25) return 'warning';
  return 'critical';
}

/** Füllstand mit Spur in hellerer Stufe derselben Farbe. */
export function meter(percent, { level, label, thin = false, neutral = false } = {}) {
  const p = Math.max(0, Math.min(100, Math.round(percent)));
  const cls = ['meter', thin ? 'thin' : '', level ? `status-${level}` : '', neutral ? 'meter-neutral' : ''].join(' ');
  return html`<div class="${cls}" role="meter" aria-valuemin="0" aria-valuemax="100" aria-valuenow="${p}" aria-label="${label ?? `${p} %`}"><span style="width:${p}%"></span></div>`;
}

/** KCAL Battery: voll = Kalorienziel noch offen, leer = Ziel erreicht, rot = darüber. */
export function batteryVisual(b, { small = false } = {}) {
  const over = b.remaining < 0;
  const pct = Math.max(0, Math.min(100, b.percent));
  const level = over ? 'critical' : pct < 10 ? 'warning' : '';
  const label = over
    ? `${num(-b.remaining)} kcal über dem Ziel`
    : `${num(b.remaining)} von ${num(b.target)} kcal übrig`;
  return html`
    <div class="battery ${small ? 'battery-sm' : ''} ${level ? `status-${level}` : ''}" role="meter"
         aria-valuemin="0" aria-valuemax="100" aria-valuenow="${over ? 0 : pct}" aria-label="${label}">
      <div class="battery-body"><div class="battery-fill" style="width:${over ? 100 : pct}%"></div></div>
      <div class="battery-cap"></div>
    </div>`;
}

export function batteryStatus(b) {
  if (b.remaining < 0) return status('critical', `${num(-b.remaining)} kcal über Ziel`);
  if (b.percent < 10) return status('good', 'Ziel fast erreicht');
  return html`<span class="muted small">${num(b.intake)} von ${num(b.target)} kcal gegessen</span>`;
}

export const sportClass = (sport) => `sport-${SPORTS[sport] ? sport : 'other'}`;

export function sportDot(sport) {
  return html`<span class="dot sport-dot ${sportClass(sport)}" aria-hidden="true"></span>`;
}

export function sportLabel(sport) {
  return html`<span class="row" style="gap:6px">${sportDot(sport)}<span>${SPORTS[sport] ?? sport}</span></span>`;
}

export function sessionMeta(s) {
  return [
    s.time ? `${s.time} Uhr` : null,
    duration(s.durationMin),
    s.distanceKm ? `${num(s.distanceKm, 1)} km` : null,
    INTENSITIES[s.intensity]?.label,
  ].filter(Boolean).join(' · ');
}

export function sessionCard(s) {
  return html`
    <button type="button" class="session-card ${sportClass(s.sport)} ${s.status}" data-session="${s.id}"
            aria-label="${s.title}, ${SPORTS[s.sport] ?? ''}, ${sessionMeta(s)}${s.status === 'done' ? ', erledigt' : ''}">
      <span class="title">${s.title}</span>
      <span class="meta">${sessionWeatherMark(s)}${sessionMeta(s)}</span>
    </button>`;
}

export function sessionRow(s, { showDate = false, action = true } = {}) {
  return html`
    <div class="session-row ${sportClass(s.sport)}">
      <span class="bar" aria-hidden="true"></span>
      <div class="grow">
        <div class="title">${s.title}${s.status === 'done' ? html` <span class="text-good">✓</span>` : ''}</div>
        <div class="meta">${showDate ? `${showDate} · ` : ''}${SPORTS[s.sport] ?? s.sport} · ${sessionMeta(s)}</div>
        ${s.status === 'planned' && (s.weatherNote || s.place === 'indoor') ? html`<div class="meta wx-note">${sessionWeatherMark(s)}${s.weatherNote ?? `Drinnen: ${indoorLabel(s.sport)}`}</div>` : ''}
      </div>
      ${action && s.status !== 'done' ? html`<button type="button" class="btn btn-sm" data-complete="${s.id}">${icon('check', 'icon icon-sm')} Erledigt</button>` : ''}
    </div>`;
}

export function sportIcon(sport) {
  return icon(SPORT_ICONS[sport] ?? 'activity');
}

/** Ergebnis der Sicherheitsprüfung eines KI-Plans. */
export function checksList(checks = []) {
  return html`<ul class="checks">${checks.map((c) => {
    let level = 'good';
    if (!c.passed) level = c.severity === 'error' ? 'critical' : 'warning';
    const iconName = { good: 'check-circle', warning: 'alert-triangle', critical: 'x-circle' }[level];
    return html`<li class="status-${level}">${icon(iconName)}<div>
      <div>${c.label}</div>
      ${!c.passed && c.problems?.length ? html`<div class="problems">${c.problems.join(' ')}</div>` : ''}
    </div></li>`;
  })}</ul>`;
}

export function emptyState({ iconName = 'info', title, text, action }) {
  return html`<div class="empty">${icon(iconName)}<h3>${title}</h3>${text ? html`<p>${text}</p>` : ''}${action ?? ''}</div>`;
}

/** Einfacher Ladezustand: minimalistischer Läufer mit Text. */
export function loadingBlock(text = 'Lädt …', { size = 'md' } = {}) {
  return html`<div class="loading-block" role="status">${miniRunner({ size })}<span>${text}</span></div>`;
}

export function legend(items) {
  return html`<div class="legend">${items.map((it) => html`<span><span class="${it.shape === 'line' ? 'key-line' : 'key-rect'}" style="background:${it.color}"></span>${it.label}</span>`)}</div>`;
}

/**
 * Karte mit Diagramm und umschaltbarer Tabellenansicht (barrierefreie Alternative).
 * @param table { head: [...], rows: [[...], ...] }
 */
export function chartCard({ id, title, sub, height = 'md', table, legendItems, actions }) {
  return html`
    <section class="card chart-card" data-chart-card="${id}">
      <div class="card-header">
        <div><h3>${title}</h3>${sub ? html`<div class="sub">${sub}</div>` : ''}</div>
        <div class="row">
          ${actions ?? ''}
          ${table ? html`<button type="button" class="btn btn-ghost btn-sm" data-toggle-table aria-pressed="false">${icon('table', 'icon icon-sm')} Tabelle</button>` : ''}
        </div>
      </div>
      ${legendItems ? legend(legendItems) : ''}
      <div class="chart-box chart-h-${height}"><canvas id="${id}" role="img" aria-label="${title}"></canvas></div>
      ${table ? html`<div class="chart-table table-wrap"><table class="table">
        <thead><tr>${table.head.map((h, i) => html`<th class="${i > 0 ? 'num' : ''}">${h}</th>`)}</tr></thead>
        <tbody>${table.rows.map((r) => html`<tr>${r.map((c, i) => html`<td class="${i > 0 ? 'num' : ''}">${c}</td>`)}</tr>`)}</tbody>
      </table></div>` : ''}
    </section>`;
}

/** Schaltet zwischen Diagramm und Tabelle (Ereignis-Delegation, einmal pro Seite). */
export function bindChartTables(root) {
  root.addEventListener('click', (e) => {
    const btn = e.target.closest('[data-toggle-table]');
    if (!btn) return;
    const card = btn.closest('.chart-card');
    const on = card.classList.toggle('show-table');
    btn.setAttribute('aria-pressed', String(on));
    btn.lastChild.textContent = on ? ' Diagramm' : ' Tabelle';
  });
}

/** Wer hat den Plan erstellt: KI (Claude) oder Vorlagen-Generator. */
export function aiBadge({ label, isAi }) {
  if (!label) return '';
  return html`<span class="badge">${label}</span>`;
}

/** Badge für einen gespeicherten Plan (Trainings- oder Essensplan). */
export function planSourceBadge(plan) {
  if (plan.provider === 'claude') return aiBadge({ label: plan.providerLabel ?? 'KI', isAi: true });
  if (plan.origin === 'ai') return aiBadge({ label: plan.providerLabel ?? 'Vorlagen-Generator (ohne KI)', isAi: false });
  return '';
}

const ACCESS_TEXT = {
  pending: ['warning', 'KI-Zugang wartet auf Freigabe', 'Ein Admin muss deinen KI-Zugang noch freigeben. Bis dahin erstellt der Vorlagen-Generator deine Pläne (regelbasiert, ohne KI).'],
  rejected: ['critical', 'KI-Zugang nicht freigegeben', 'Der Admin hat deinen KI-Zugang nicht freigegeben. Pläne erstellt der Vorlagen-Generator (ohne KI).'],
  revoked: ['critical', 'KI-Zugang entzogen', 'Dein KI-Zugang wurde vom Admin entzogen. Pläne erstellt der Vorlagen-Generator (ohne KI).'],
};

/** Hinweis über KI-Zugang und Generator (für Plan-Assistenten). */
export function aiAccessNotice(aiStatus) {
  if (!aiStatus) return '';
  if (!aiStatus.canUseAi) {
    const [level, title, text] = ACCESS_TEXT[aiStatus.status] ?? ACCESS_TEXT.pending;
    return html`<div class="notice notice-${level}">${status(level, title)}<p class="small muted">${text}</p></div>`;
  }
  if (aiStatus.mode === 'demo') {
    return html`<div class="notice">${status('warning', 'Kein API-Key hinterlegt')}<p class="small muted">Dein KI-Zugang ist freigegeben, aber auf dem Server ist noch kein API-Key eingetragen. Bis dahin arbeitet der Vorlagen-Generator.</p></div>`;
  }
  const t = aiStatus.tokens;
  return html`<div class="notice">${status('good', `${aiStatus.modelLabel} erstellt deinen Plan`)}
    <p class="small muted">Noch ${num(t.remaining)} von ${num(t.limit)} Tokens in diesem Monat.</p></div>`;
}

/**
 * Fortschrittsanzeige für KI-Generierungen: Text, Rennstrecke mit Sportler (statt eines Balkens) und vergangene Zeit.
 * @param sport run, bike oder swim (ohne Angabe zufällig)
 */
export function progressPanel(title, text, { sport } = {}) {
  const pick = sport ?? ['run', 'bike', 'swim'][Math.floor(Math.random() * 3)];
  return html`<div class="card"><div class="generating">
    <h2>${title}</h2>
    <p class="muted" data-progress-text aria-live="polite">${text}</p>
    ${raceTrack({ sport: pick, progress: 0.02, label: 'Fortschritt' })}
    <p class="tiny muted" data-progress-time></p>
    <button type="button" class="btn btn-sm" data-cancel>Abbrechen</button>
  </div></div>`;
}

/** Aktualisiert ein progressPanel ohne Neuaufbau. */
export function updateProgress(root, { message, progress }, startedAt) {
  const text = root.querySelector('[data-progress-text]');
  const time = root.querySelector('[data-progress-time]');
  if (message && text) text.textContent = message;
  if (progress != null) setRaceProgress(root, Math.max(0.02, progress));
  if (time) time.textContent = `${Math.round((Date.now() - startedAt) / 1000)} s`;
}
