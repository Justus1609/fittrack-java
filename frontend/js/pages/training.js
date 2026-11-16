/**
 * Training: Übersicht und Plan-Detail mit vier Ansichten (Woche, Monat, Liste, Übersicht) und Kalender-Export.
 * Der KI-Planassistent liegt in training-generator.js (wird erst beim Öffnen geladen).
 */
import { $, html, render } from '../lib/dom.js';
import { del, get, patch, post, query, streamPost } from '../lib/api.js';
import { dateMedium, dateShort, duration, monthYear, num, relativeDay, weekdayShort } from '../lib/format.js';
import { loadAiStatus, loadTrainingMeta } from '../lib/state.js';
import { navigate, setQuery } from '../lib/router.js';
import { saveOfflinePlan } from '../lib/offline.js';
import { mountPage, pageHeader } from '../ui/layout.js';
import { barChart, destroyCharts, tokens } from '../ui/charts.js';
import {
  bindChartTables, chartCard, checksList, emptyState, loadingBlock, meter, planSourceBadge, progressPanel,
  sessionCard, sessionRow, sportClass, sportDot, sportLabel, status, updateProgress,
} from '../ui/components.js';
import { busy, confirmDialog, toast, toastError } from '../ui/feedback.js';
import { GOAL_ICONS, icon } from '../ui/icons.js';
import {
  openAddSessionModal, openExportModal, openManualPlanModal, openSessionModal, openWorkoutModal,
} from './training-modals.js';
import { exercisesSummary, loadStrength } from './strength-text.js';
import {
  addDays, addMonths, dateRange, daysInMonth, diffDays, startOfMonth, startOfWeek, todayISO,
} from '../../shared/dates.js';
import { INTENSITIES, SPORTS, TRAINING_PLACES, WEEKDAYS } from '../../shared/constants.js';

const SOURCE_LABEL = { manual: 'Manuell', plan: 'Plan', apple_health: 'Apple Health' };

/** Stapelreihenfolge und Farben je Sportart (mit dem Farb-Validator geprüft, siehe README). */
const SPORT_STACK = ['mobility', 'strength', 'run', 'bike', 'swim', 'brick', 'walk', 'other'];
const SPORT_VARS = {
  run: '--series-1', bike: '--series-2', swim: '--series-3', brick: '--series-4', strength: '--series-5',
  walk: '--series-6', mobility: '--series-7', triathlon: '--series-8', other: '--series-other',
};

function planCard(p, meta, today) {
  const goal = meta.goals[p.goalType];
  const progress = p.sessionCount ? p.doneCount / p.sessionCount : 0;
  const daysLeft = p.eventDate ? diffDays(today, p.eventDate) : null;
  return html`
    <a class="card card-link plan-card" href="#/training/plan/${p.id}">
      <div class="row-between">
        <span class="badge">${icon(GOAL_ICONS[p.goalType] ?? 'edit', 'icon icon-sm')}${goal?.label ?? 'Eigener Plan'}</span>
        ${p.provider === 'claude' ? html`<span class="badge">KI</span>` : p.origin === 'ai' ? html`<span class="badge">Vorlage</span>` : ''}
      </div>
      <div>
        <div class="title">${p.title}</div>
        <div class="small muted">${dateMedium(p.startDate)} – ${dateMedium(p.endDate)}</div>
      </div>
      ${daysLeft != null && daysLeft >= 0 ? html`<div class="small row">${icon('flag', 'icon icon-sm')}<span>Noch <strong>${daysLeft}</strong> ${daysLeft === 1 ? 'Tag' : 'Tage'} bis zum Wettkampf</span></div>` : ''}
      <div>
        <div class="row-between tiny muted"><span>${p.doneCount} von ${p.sessionCount} Einheiten erledigt</span><span>${Math.round(progress * 100)} %</span></div>
        <div class="mt-4">${meter(progress * 100, { thin: true, label: `Fortschritt ${Math.round(progress * 100)} %` })}</div>
      </div>
    </a>`;
}

function workoutsTable(workouts) {
  const rows = [...workouts].sort((a, b) => b.date.localeCompare(a.date));
  return html`<div class="table-wrap"><table class="table">
    <thead><tr><th>Datum</th><th>Sport</th><th>Titel</th><th class="num">Dauer</th><th class="num">Distanz</th><th class="num">kcal</th><th>Quelle</th><th><span class="visually-hidden">Aktionen</span></th></tr></thead>
    <tbody>${rows.map((w) => html`<tr>
      <td class="nowrap">${weekdayShort(w.date)} ${dateShort(w.date)}</td>
      <td>${sportLabel(w.sport)}</td>
      <td>${w.title}${w.exercises?.length ? html`<div class="tiny muted">${exercisesSummary(w.exercises)}</div>` : ''}</td>
      <td class="num">${duration(w.durationMin)}</td>
      <td class="num">${w.distanceKm ? `${num(w.distanceKm, 1)} km` : '–'}</td>
      <td class="num">${w.kcal ? num(w.kcal) : '–'}</td>
      <td><span class="badge">${SOURCE_LABEL[w.source] ?? w.source}</span></td>
      <td class="num">${w.source !== 'plan' ? html`<button type="button" class="btn btn-ghost btn-icon btn-sm" data-delete-workout="${w.id}" aria-label="Training löschen">${icon('trash', 'icon icon-sm')}</button>` : ''}</td>
    </tr>`)}</tbody></table></div>`;
}

// ====================================================================== Übersicht
export async function trainingPage() {
  const today = todayISO();
  const main = mountPage('training', html`
    ${pageHeader({
      title: 'Training',
      lead: 'Deine Pläne, die anstehenden Einheiten und alle absolvierten Trainings.',
      actions: html`
        <button type="button" class="btn" data-action="workout">${icon('plus', 'icon icon-sm')} Training eintragen</button>
        <button type="button" class="btn" data-action="manual">${icon('edit', 'icon icon-sm')} Eigener Plan</button>
        <a class="btn btn-primary" href="#/training/new">Plan generieren</a>`,
    })}
    <div data-content>${loadingBlock()}</div>`);
  const content = $('[data-content]', main);
  bindChartTables(main);
  let upcoming = [];

  async function load() {
    try {
      const [{ plans }, { sessions }, { workouts }, meta, strength] = await Promise.all([
        get('/training/plans'),
        get(`/training/sessions${query({ from: today, to: addDays(today, 6) })}`),
        get(`/training/workouts${query({ from: addDays(today, -30), to: today })}`),
        loadTrainingMeta(),
        loadStrength(),
      ]);
      destroyCharts(content);
      const active = plans.filter((p) => p.status === 'active');
      const archived = plans.filter((p) => p.status !== 'active');
      render(content, html`
        <section>
          <div class="section-title"><h2>Aktive Pläne</h2></div>
          ${active.length
            ? html`<div class="grid grid-2">${active.map((p) => planCard(p, meta, today))}</div>`
            : html`<div class="card">${emptyState({
              iconName: 'calendar',
              title: 'Noch kein Trainingsplan',
              text: 'Lass dir einen Plan für dein Ziel erstellen, z. B. Halbmarathon oder Triathlon, oder lege einen eigenen an.',
              action: html`<a class="btn btn-primary" href="#/training/new">Plan generieren</a>`,
            })}</div>`}
        </section>
        <section class="section">
          <div class="section-title"><h2>Die nächsten 7 Tage</h2></div>
          <div class="card">${sessions.length
            ? html`<div class="stack" style="gap:8px">${sessions.map((s) => html`<div data-open-session="${s.id}" style="cursor:pointer">${sessionRow(s, { showDate: relativeDay(s.date, today) })}</div>`)}</div>`
            : html`<p class="muted small">In den nächsten 7 Tagen ist nichts geplant.</p>`}</div>
        </section>
        <section class="section">
          <div class="section-title"><h2>Absolvierte Trainings</h2><span class="small muted">Letzte 30 Tage</span></div>
          <div class="card card-flush">${workouts.length
            ? workoutsTable(workouts)
            : emptyState({ iconName: 'activity', title: 'Noch keine Trainings', text: 'Hake Einheiten im Plan ab, trage ein Training ein oder importiere Apple-Health-Daten unter Körperdaten.' })}</div>
        </section>
        <section class="section" ${strength.exercises.length ? '' : 'hidden'}>
          <div class="section-title"><h2>Kraft-Fortschritt</h2><span class="small muted">Je Übung, letzte 12 Monate</span></div>
          <div data-strength></div>
        </section>
        ${archived.length ? html`<section class="section"><details>
          <summary class="strong" style="cursor:pointer">Archivierte Pläne (${archived.length})</summary>
          <div class="grid grid-2 mt-12">${archived.map((p) => planCard(p, meta, today))}</div></details></section>` : ''}`);
      if (strength.exercises.length) {
        const { mountStrengthSection } = await import('./strength.js');
        mountStrengthSection($('[data-strength]', content), strength);
      }
      upcoming = sessions;
    } catch (err) {
      toastError(err);
    }
  }

  main.addEventListener('click', async (e) => {
    const action = e.target.closest('[data-action]')?.dataset.action;
    if (action === 'workout') return openWorkoutModal({ onSaved: load });
    if (action === 'strength') return openWorkoutModal({ onSaved: load, sport: 'strength' });
    if (action === 'manual') return openManualPlanModal();

    const complete = e.target.closest('[data-complete]');
    if (complete) {
      e.stopPropagation();
      await busy(complete, async () => {
        try {
          await patch(`/training/sessions/${complete.dataset.complete}`, { status: 'done' });
          toast('Einheit erledigt.', 'success');
          await load();
        } catch (err) { toastError(err); }
      });
      return undefined;
    }
    const open = e.target.closest('[data-open-session]');
    if (open) {
      const session = upcoming.find((s) => s.id === Number(open.dataset.openSession));
      if (session) openSessionModal(session, { onChanged: load });
      return undefined;
    }
    const delBtn = e.target.closest('[data-delete-workout]');
    if (delBtn && await confirmDialog({ title: 'Training löschen?', text: 'Das Training wird aus deiner Historie entfernt.', confirmLabel: 'Löschen', danger: true })) {
      try {
        await del(`/training/workouts/${delBtn.dataset.deleteWorkout}`);
        toast('Training gelöscht.');
        await load();
      } catch (err) { toastError(err); }
    }
    return undefined;
  });

  await load();
  return () => destroyCharts(main);
}

// ====================================================================== KI-Assistent
// ====================================================================== Plan-Detail
const VIEWS = [
  { key: 'week', label: 'Woche', icon: 'columns' },
  { key: 'month', label: 'Monat', icon: 'calendar' },
  { key: 'list', label: 'Liste', icon: 'list' },
  { key: 'overview', label: 'Übersicht', icon: 'layers' },
];

export async function planPage({ params, query: q }) {
  const id = Number(params.id);
  const today = todayISO();
  const main = mountPage('training', loadingBlock('Plan wird geladen …'));
  bindChartTables(main);
  const meta = await loadTrainingMeta();
  let plan;

  try {
    plan = (await get(`/training/plans/${id}`)).plan;
    saveOfflinePlan(plan);
  } catch (err) {
    render(main, html`<div class="card">${emptyState({ iconName: 'alert-circle', title: 'Plan nicht gefunden', text: err.message, action: html`<a class="btn" href="#/training">Zur Übersicht</a>` })}</div>`);
    return undefined;
  }

  // Wetter-Ansicht nur laden, wenn der Plan draußen stattfindet
  let wx = null;
  const loadWeatherUi = async () => {
    if (!wx && ['outdoor', 'both'].includes(plan.params?.environment)) wx = await import('./training-weather.js');
    return wx;
  };
  await loadWeatherUi().catch(() => null);

  let view = VIEWS.some((v) => v.key === q.get('view')) ? q.get('view') : 'week';
  const firstMonday = () => startOfWeek(plan.startDate);
  const weekCount = () => Math.floor(diffDays(firstMonday(), plan.endDate) / 7) + 1;
  const inPlan = today >= plan.startDate && today <= plan.endDate;
  let weekIndex = inPlan ? Math.floor(diffDays(firstMonday(), today) / 7) : 0;
  let month = startOfMonth(inPlan ? today : plan.startDate);

  async function reload() {
    plan = (await get(`/training/plans/${id}`)).plan;
    saveOfflinePlan(plan);
    renderPage();
  }

  const canReplan = () => plan.origin === 'ai' && plan.status === 'active' && plan.params?.goal && (plan.eventDate ?? plan.endDate) >= today;

  /** Hinweis, wenn der Plan zuletzt angepasst wurde oder viel ausgefallen ist (F5). */
  function replanNotice() {
    const last = plan.replans?.[plan.replans.length - 1];
    const recent = plan.sessions.filter((s) => s.date < today && s.date >= addDays(today, -14));
    const missed = recent.filter((s) => s.status !== 'done').length;
    if (last && diffDays(last.at.slice(0, 10), today) <= 14) {
      return html`<div class="notice mt-12">${status('good', `Am ${dateMedium(last.at.slice(0, 10))} an deinen Stand angepasst`)}<p class="small muted">${last.summary}</p></div>`;
    }
    if (canReplan() && recent.length >= 3 && missed / recent.length >= 0.5) {
      return html`<div class="notice notice-warning mt-12 row-between wrap">${status('warning', `${missed} von ${recent.length} Einheiten der letzten zwei Wochen sind ausgefallen`)}
        <button type="button" class="btn btn-sm btn-primary" data-act="replan">${icon('refresh', 'icon icon-sm')} Plan an den aktuellen Stand anpassen</button></div>`;
    }
    return '';
  }

  /** Druckansicht (F15): alle Wochen als kompakte Tabelle, Browser → Drucken / Als PDF sichern. */
  function printView() {
    const weeks = weekCount();
    return html`<div class="print-plan" aria-hidden="true">
      <h1>${plan.title}</h1>
      <p>${dateMedium(plan.startDate)} – ${dateMedium(plan.endDate)}${plan.eventDate ? ` · Wettkampf ${dateMedium(plan.eventDate)}` : ''}</p>
      <table><thead><tr><th>Woche</th>${WEEKDAYS.map((d) => html`<th>${d}</th>`)}</tr></thead>
        <tbody>${Array.from({ length: weeks }, (_, w) => {
          const ws = addDays(firstMonday(), w * 7);
          const wm = plan.weeks?.find((x) => x.week === w + 1);
          return html`<tr><th>${w + 1}<br><small>${dateShort(ws)}</small>${wm ? html`<br><small>${wm.phase}${wm.kind === 'recovery' ? ' · E' : ''}</small>` : ''}</th>
            ${dateRange(ws, addDays(ws, 6)).map((d) => html`<td>${plan.sessions.filter((s) => s.date === d).map((s) => html`<div class="p-session">
              <span class="p-box">${s.status === 'done' ? '✓' : ''}</span><strong>${s.title}</strong><br>${duration(s.durationMin)}${s.distanceKm ? ` · ${num(s.distanceKm, 1)} km` : ''} · ${INTENSITIES[s.intensity]?.zone ?? ''}</div>`)}</td>`)}</tr>`;
        })}</tbody></table>
      <p class="p-foot">FitTrack · Zonen: Z1–Z2 locker, Z3 mittel, Z4–Z5 hart · E = Entlastungswoche</p>
    </div>`;
  }

  async function runReplan() {
    const ok = await confirmDialog({
      title: 'Plan an den aktuellen Stand anpassen?',
      text: `Erledigte und ausgelassene Einheiten bleiben. Alle offenen Einheiten ab heute werden ersetzt: Die restlichen Wochen bis ${plan.eventDate ? 'zum Wettkampf' : 'zum Planende'} werden neu geplant – mit vorsichtigem Wiedereinstieg und, wenn zuletzt viel ausgefallen ist, eine Stufe leichter. Die Sicherheitsprüfung läuft wie bei einem neuen Plan.`,
      confirmLabel: 'Neu planen',
    });
    if (!ok) return;
    const ai = await loadAiStatus().catch(() => null);
    render(main, progressPanel('Dein Plan wird angepasst …', ai?.mode === 'claude' ? 'Die KI plant die restlichen Wochen mit deinem bisherigen Verlauf.' : 'Der Vorlagen-Generator plant die restlichen Wochen.', { sport: 'bike' }));
    const startedAt = Date.now();
    const timer = setInterval(() => updateProgress(main, {}, startedAt), 1000);
    const controller = new AbortController();
    main.querySelector('[data-cancel]').addEventListener('click', () => controller.abort());
    try {
      const last = await streamPost(`/training/plans/${id}/replan`, {}, (ev) => {
        if (ev.type === 'progress') updateProgress(main, ev, startedAt);
      }, { signal: controller.signal });
      plan = last.plan;
      toast(plan.fallbackReason ? `Plan angepasst (ohne KI): ${plan.fallbackReason}` : 'Plan an deinen aktuellen Stand angepasst.', 'success');
      view = 'week';
      weekIndex = Math.max(0, Math.floor(diffDays(firstMonday(), today) / 7));
    } catch (err) {
      if (err.name !== 'AbortError') toastError(err);
      else toast('Anpassung abgebrochen.');
      plan = (await get(`/training/plans/${id}`)).plan;
    } finally {
      clearInterval(timer);
      renderPage();
    }
  }

  function header() {
    const goal = meta.goals[plan.goalType];
    const done = plan.sessions.filter((s) => s.status === 'done').length;
    const daysLeft = plan.eventDate ? diffDays(today, plan.eventDate) : null;
    return html`
      ${pageHeader({
        eyebrow: html`<a href="#/training" class="muted">← Training</a>`,
        title: plan.title,
        lead: plan.summary,
        actions: html`
          <button type="button" class="btn" data-act="add">${icon('plus', 'icon icon-sm')} Einheit</button>
          ${canReplan() ? html`<button type="button" class="btn" data-act="replan" title="Nach Krankheit oder Pause: restliche Wochen neu planen">${icon('refresh', 'icon icon-sm')} Anpassen</button>` : ''}
          ${plan.status === 'active' ? html`<button type="button" class="btn" data-act="calendar-fit" title="Termine aus deinem Kalender berücksichtigen">${icon('calendar', 'icon icon-sm')} Kalender abgleichen</button>` : ''}
          <button type="button" class="btn" data-act="export">${icon('download', 'icon icon-sm')} Export</button>
          <button type="button" class="btn btn-ghost btn-icon" data-act="print" aria-label="Plan drucken" title="Drucken / als PDF">${icon('printer')}</button>
          <button type="button" class="btn btn-ghost btn-icon" data-act="archive" aria-label="${plan.status === 'active' ? 'Plan archivieren' : 'Plan wieder aktivieren'}" title="${plan.status === 'active' ? 'Archivieren' : 'Wieder aktivieren'}">${icon(plan.status === 'active' ? 'archive' : 'refresh')}</button>
          <button type="button" class="btn btn-ghost btn-icon btn-danger" data-act="delete" aria-label="Plan löschen" title="Plan löschen">${icon('trash')}</button>`,
      })}
      <div class="plan-meta">
        <span class="badge">${icon(GOAL_ICONS[plan.goalType] ?? 'edit', 'icon icon-sm')}${goal?.label ?? 'Eigener Plan'}</span>
        <span class="badge">${icon('calendar', 'icon icon-sm')}${dateMedium(plan.startDate)} – ${dateMedium(plan.endDate)}</span>
        ${plan.eventDate ? html`<span class="badge">${icon('flag', 'icon icon-sm')}Wettkampf ${dateMedium(plan.eventDate)}${daysLeft >= 0 ? ` · noch ${daysLeft} Tage` : ''}</span>` : ''}
        <span class="badge">${done} von ${plan.sessions.length} erledigt</span>
        ${plan.params?.environment ? html`<span class="badge">${icon(plan.params.environment === 'indoor' ? 'home' : 'cloud-sun', 'icon icon-sm')}${TRAINING_PLACES[plan.params.environment]}${plan.params.environment !== 'indoor' && plan.weather?.location ? ` · ${plan.weather.location}` : ''}</span>` : ''}
        ${planSourceBadge(plan)}
        ${plan.status !== 'active' ? html`<span class="badge">Archiviert</span>` : ''}
      </div>
      ${plan.fallbackReason ? html`<div class="notice notice-warning mt-12">${status('warning', 'Erstellt ohne KI')}<p class="small muted">${plan.fallbackReason} Deshalb hat der Vorlagen-Generator diesen Plan erstellt.</p></div>` : ''}
      ${replanNotice()}`;
  }

  function weekView() {
    const ws = addDays(firstMonday(), weekIndex * 7);
    const days = dateRange(ws, addDays(ws, 6));
    const weekMeta = plan.weeks?.find((w) => w.week === weekIndex + 1);
    const sessions = plan.sessions.filter((s) => s.date >= ws && s.date <= days[6]);
    const minutes = sessions.filter((s) => s.intensity !== 'wettkampf').reduce((sum, s) => sum + s.durationMin, 0);
    const km = sessions.filter((s) => ['run', 'walk'].includes(s.sport)).reduce((sum, s) => sum + (s.distanceKm ?? 0), 0);
    const nav = html`<div class="week-nav">
      <button type="button" class="btn btn-icon btn-sm" data-week="-1" aria-label="Vorherige Woche" ${weekIndex === 0 ? 'disabled' : ''}>${icon('chevron-left', 'icon icon-sm')}</button>
      <span class="label">Woche ${weekIndex + 1} von ${weekCount()}</span>
      <button type="button" class="btn btn-icon btn-sm" data-week="1" aria-label="Nächste Woche" ${weekIndex >= weekCount() - 1 ? 'disabled' : ''}>${icon('chevron-right', 'icon icon-sm')}</button>
      ${inPlan ? html`<button type="button" class="btn btn-sm" data-week="today">Heute</button>` : ''}
    </div>`;
    const body = html`
      <div class="row-between wrap" style="margin-bottom:14px">
        <div class="row wrap">
          ${weekMeta ? html`<span class="badge"><span class="key-rect phase-${weekMeta.phase}"></span>${weekMeta.phase}${weekMeta.kind === 'recovery' ? ' · Entlastung' : ''}</span>
            <span class="small muted">${weekMeta.focus}</span>` : html`<span class="small muted">${dateMedium(ws)} – ${dateMedium(days[6])}</span>`}
          ${wx ? wx.climateLine(plan, ws) : ''}
        </div>
        <span class="small muted tabular">${duration(minutes)}${km ? ` · ${num(km, 1)} km Laufen` : ''} · ${sessions.filter((s) => s.status === 'done').length}/${sessions.length} erledigt</span>
      </div>
      <div class="week-columns">${days.map((d, i) => {
        const items = sessions.filter((s) => s.date === d);
        const outside = d < plan.startDate || d > plan.endDate;
        return html`<div class="day-col ${d === today ? 'today' : ''}">
          <div class="day-head"><span>${WEEKDAYS[i]} ${dateShort(d)}</span>${wx ? wx.dayHead(plan, d) : ''}${d === today ? html`<span>Heute</span>` : ''}</div>
          ${items.length ? items.map(sessionCard) : html`<div class="rest">${outside ? '–' : 'Ruhetag'}</div>`}
        </div>`;
      })}</div>`;
    return { nav, body };
  }

  function monthView() {
    const last = addDays(month, daysInMonth(month) - 1);
    const cells = dateRange(startOfWeek(month), addDays(startOfWeek(last), 6));
    const nav = html`<div class="week-nav">
      <button type="button" class="btn btn-icon btn-sm" data-month="-1" aria-label="Vorheriger Monat">${icon('chevron-left', 'icon icon-sm')}</button>
      <span class="label">${monthYear(month)}</span>
      <button type="button" class="btn btn-icon btn-sm" data-month="1" aria-label="Nächster Monat">${icon('chevron-right', 'icon icon-sm')}</button>
    </div>`;
    const body = html`<div class="month-grid">
      ${WEEKDAYS.map((d) => html`<div class="head">${d}</div>`)}
      ${cells.map((d) => {
        const items = plan.sessions.filter((s) => s.date === d);
        return html`<div class="month-cell ${d.slice(0, 7) !== month.slice(0, 7) ? 'outside' : ''} ${d === today ? 'today' : ''}">
          <span class="num">${Number(d.slice(8))}</span>
          ${items.map((s) => html`<button type="button" class="chip ${sportClass(s.sport)} ${s.status}" data-session="${s.id}" title="${s.title} · ${duration(s.durationMin)}">${sportDot(s.sport)}<span class="t">${s.title}</span></button>`)}
        </div>`;
      })}
    </div>`;
    return { nav, body };
  }

  function listView() {
    const byWeek = new Map();
    for (const s of plan.sessions) {
      const w = Math.floor(diffDays(firstMonday(), s.date) / 7) + 1;
      if (!byWeek.has(w)) byWeek.set(w, []);
      byWeek.get(w).push(s);
    }
    const body = html`<div class="card card-flush"><div class="table-wrap"><table class="table">
      <thead><tr><th>Datum</th><th>Sport</th><th>Einheit</th><th class="num">Dauer</th><th class="num">Distanz</th><th>Intensität</th><th>Erledigt</th></tr></thead>
      <tbody>${[...byWeek.entries()].map(([w, items]) => {
        const wm = plan.weeks?.find((x) => x.week === w);
        return html`<tr><th colspan="7" style="background:var(--surface-2)">Woche ${w}${wm ? ` · ${wm.phase}${wm.kind === 'recovery' ? ' (Entlastung)' : ''}` : ''}</th></tr>
          ${items.map((s) => html`<tr>
            <td class="nowrap">${weekdayShort(s.date)} ${dateShort(s.date)}</td>
            <td>${sportLabel(s.sport)}</td>
            <td><button type="button" class="btn btn-ghost btn-sm" data-session="${s.id}" style="padding:0 6px">${s.title}</button></td>
            <td class="num">${duration(s.durationMin)}</td>
            <td class="num">${s.distanceKm ? `${num(s.distanceKm, 1)} km` : '–'}</td>
            <td>${INTENSITIES[s.intensity]?.label ?? '–'}</td>
            <td><label class="checkbox"><input type="checkbox" data-toggle-done="${s.id}" ${s.status === 'done' ? 'checked' : ''}><span class="visually-hidden">${s.title} erledigt</span></label></td>
          </tr>`)}`;
      })}</tbody></table></div></div>`;
    return { nav: '', body: plan.sessions.length ? body : emptyHint() };
  }

  function weeklyVolume() {
    const weeks = weekCount();
    const sports = SPORT_STACK.filter((sp) => plan.sessions.some((s) => (SPORTS[s.sport] ? s.sport : 'other') === sp && s.intensity !== 'wettkampf'));
    const data = sports.map((sp) => Array.from({ length: weeks }, (_, w) => {
      const from = addDays(firstMonday(), w * 7);
      return plan.sessions
        .filter((s) => s.date >= from && s.date <= addDays(from, 6) && s.intensity !== 'wettkampf' && (SPORTS[s.sport] ? s.sport : 'other') === sp)
        .reduce((sum, s) => sum + s.durationMin, 0);
    }));
    return { sports, data, labels: Array.from({ length: weeks }, (_, w) => `W${w + 1}`) };
  }

  function overviewView() {
    const vol = weeklyVolume();
    const t = tokens();
    const body = html`
      <div class="grid grid-2">
        ${plan.weeks?.length ? html`<section class="card span-2">
          <div class="card-header"><div><h3>Phasen</h3><div class="sub">Periodisierung über ${plan.weeks.length} Wochen</div></div></div>
          ${legendPhases()}
          <div class="phase-strip mt-8">${plan.weeks.map((w) => html`<div title="Woche ${w.week}: ${w.phase}${w.kind === 'recovery' ? ' (Entlastung)' : ''}">
            <span class="seg phase-${w.phase}" style="${w.kind === 'recovery' ? 'opacity:0.45' : ''}"></span><span>${w.week}</span></div>`)}</div>
          <p class="tiny muted mt-8">Blassere Wochen sind Entlastungswochen.</p>
        </section>` : ''}
        <div class="span-2">${chartCard({
          id: 'volume-chart',
          title: 'Trainingsumfang pro Woche',
          sub: 'Minuten nach Sportart, ohne Wettkampf',
          height: 'lg',
          legendItems: vol.sports.map((sp) => ({ label: SPORTS[sp] ?? 'Sonstiges', color: `var(${SPORT_VARS[sp]})` })),
          table: {
            head: ['Woche', ...vol.sports.map((sp) => SPORTS[sp] ?? 'Sonstiges'), 'Gesamt'],
            rows: vol.labels.map((l, w) => [l, ...vol.data.map((d) => `${d[w]} min`), `${vol.data.reduce((s, d) => s + d[w], 0)} min`]),
          },
        })}</div>
        <section class="card">
          <div class="card-header"><div><h3>Sicherheitsprüfung</h3><div class="sub">Jeder KI-Plan wird vor dem Speichern geprüft.</div></div></div>
          ${plan.validation?.length ? checksList(plan.validation) : html`<p class="small muted">Eigener Plan, keine automatische Prüfung.</p>`}
        </section>
        <section class="card">
          <div class="card-header"><div><h3>Plandaten</h3></div></div>
          <table class="table"><tbody>
            <tr><td class="muted">Ziel</td><td>${meta.goals[plan.goalType]?.label ?? 'Eigener Plan'}</td></tr>
            ${plan.params?.level ? html`<tr><td class="muted">Niveau</td><td>${meta.levels[plan.params.level]}</td></tr>` : ''}
            ${plan.params?.days ? html`<tr><td class="muted">Trainingstage</td><td>${plan.params.days.map((d) => WEEKDAYS[d]).join(', ')}</td></tr>` : ''}
            <tr><td class="muted"><label for="plan-env">Trainingsort</label></td><td><select class="select select-sm" id="plan-env" data-plan-env>
              ${plan.params?.environment ? '' : html`<option value="" selected>Keine Angabe</option>`}
              ${Object.entries(TRAINING_PLACES).map(([k, v]) => html`<option value="${k}" ${k === plan.params?.environment ? 'selected' : ''}>${v}</option>`)}</select></td></tr>
            <tr><td class="muted">Einheiten</td><td>${plan.sessions.length}</td></tr>
            <tr><td class="muted">Gesamtumfang</td><td>${duration(plan.sessions.reduce((s, x) => s + x.durationMin, 0))}</td></tr>
            ${plan.generatedAt ? html`<tr><td class="muted">Erstellt</td><td>${dateMedium(plan.generatedAt.slice(0, 10))}</td></tr>` : ''}
          </tbody></table>
        </section>
      </div>`;
    return {
      nav: '',
      body,
      mount: () => {
        if (!vol.sports.length) return;
        barChart($('#volume-chart', main), {
          labels: vol.labels,
          series: vol.sports.map((sp, i) => ({ label: SPORTS[sp] ?? 'Sonstiges', data: vol.data[i], color: t.color(SPORT_VARS[sp]) })),
          unit: 'min',
          stacked: true,
        });
      },
    };
  }

  function legendPhases() {
    return html`<div class="legend">${['Grundlage', 'Aufbau', 'Spezifisch', 'Tapering']
      .filter((p) => plan.weeks.some((w) => w.phase === p))
      .map((p) => html`<span><span class="key-rect phase-${p}"></span>${p}</span>`)}</div>`;
  }

  function emptyHint() {
    return html`<div class="card">${emptyState({
      iconName: 'calendar', title: 'Noch keine Einheiten', text: 'Füge die erste Einheit hinzu.',
      action: html`<button type="button" class="btn btn-primary" data-act="add">${icon('plus', 'icon icon-sm')} Einheit hinzufügen</button>`,
    })}</div>`;
  }

  function renderPage() {
    destroyCharts(main);
    const builder = { week: weekView, month: monthView, list: listView, overview: overviewView }[view];
    const part = builder();
    render(main, html`
      ${header()}
      <div class="row-between wrap mt-24" style="margin-bottom:16px">
        <div class="segmented" role="tablist" aria-label="Ansicht">
          ${VIEWS.map((v) => html`<button type="button" role="tab" data-view="${v.key}" aria-selected="${String(v.key === view)}">${v.label}</button>`)}
        </div>
        ${part.nav}
      </div>
      ${view === 'week' && wx ? wx.weatherCard(plan, today) : ''}
      ${part.body}
      ${printView()}`);
    part.mount?.();
  }

  const findSession = (sid) => plan.sessions.find((s) => s.id === Number(sid));

  main.addEventListener('click', async (e) => {
    const viewBtn = e.target.closest('[data-view]');
    if (viewBtn) {
      view = viewBtn.dataset.view;
      setQuery({ view });
      renderPage();
      return;
    }
    const weekBtn = e.target.closest('[data-week]');
    if (weekBtn) {
      const v = weekBtn.dataset.week;
      weekIndex = v === 'today' ? Math.floor(diffDays(firstMonday(), today) / 7) : Math.max(0, Math.min(weekCount() - 1, weekIndex + Number(v)));
      renderPage();
      return;
    }
    const monthBtn = e.target.closest('[data-month]');
    if (monthBtn) {
      month = addMonths(month, Number(monthBtn.dataset.month));
      renderPage();
      return;
    }
    const sessionEl = e.target.closest('[data-session]');
    if (sessionEl) {
      const s = findSession(sessionEl.dataset.session);
      if (s) openSessionModal(s, { onChanged: reload });
      return;
    }
    const act = e.target.closest('[data-act]')?.dataset.act;
    if (act === 'add') {
      const suggested = view === 'week' ? addDays(firstMonday(), weekIndex * 7) : today;
      openAddSessionModal(plan, { date: suggested < plan.startDate ? plan.startDate : suggested, onSaved: reload });
    } else if (act === 'weather-refresh') {
      const btn = e.target.closest('[data-act]');
      await busy(btn, async () => {
        try {
          const res = await post(`/training/plans/${id}/weather`, {});
          plan = res.plan;
          saveOfflinePlan(plan);
          toast(res.changes.length ? `${res.changes.length} ${res.changes.length === 1 ? 'Einheit' : 'Einheiten'} ans Wetter angepasst.` : 'Wetter geprüft, keine Änderung nötig.', 'success');
          renderPage();
        } catch (err) { toastError(err); }
      });
    } else if (act === 'weather-place') {
      wx.openLocationModal({
        onSaved: async () => {
          try {
            plan = (await post(`/training/plans/${id}/weather`, {})).plan;
            renderPage();
          } catch (err) { toastError(err); }
        },
      });
    } else if (act === 'calendar-fit') {
      (await import('./calendar-import.js')).openCalendarFit(id, () => reload());
    } else if (act === 'export') {
      openExportModal(plan);
    } else if (act === 'replan') {
      await runReplan();
    } else if (act === 'print') {
      document.body.classList.add('printing-plan');
      window.print();
      document.body.classList.remove('printing-plan');
    } else if (act === 'archive') {
      try {
        await patch(`/training/plans/${id}`, { status: plan.status === 'active' ? 'archived' : 'active' });
        toast(plan.status === 'active' ? 'Plan archiviert.' : 'Plan wieder aktiv.', 'success');
        await reload();
      } catch (err) { toastError(err); }
    } else if (act === 'delete') {
      const ok = await confirmDialog({
        title: 'Plan löschen?',
        text: `„${plan.title}“ und alle geplanten Einheiten werden gelöscht. Bereits absolvierte Trainings bleiben in deiner Historie.`,
        confirmLabel: 'Endgültig löschen',
        danger: true,
      });
      if (!ok) return;
      try {
        await del(`/training/plans/${id}`);
        toast('Plan gelöscht.');
        navigate('/training');
      } catch (err) { toastError(err); }
    }
  });

  main.addEventListener('change', async (e) => {
    const env = e.target.closest('[data-plan-env]');
    if (env && env.value) {
      try {
        plan = (await patch(`/training/plans/${id}`, { environment: env.value })).plan;
        await loadWeatherUi();
        toast(env.value === 'indoor' ? 'Plan auf drinnen umgestellt.' : 'Trainingsort geändert, das Wetter wird berücksichtigt.', 'success');
        renderPage();
      } catch (err) { toastError(err); }
      return;
    }
    const toggle = e.target.closest('[data-toggle-done]');
    if (!toggle) return;
    try {
      await patch(`/training/sessions/${toggle.dataset.toggleDone}`, { status: toggle.checked ? 'done' : 'planned' });
      plan = (await get(`/training/plans/${id}`)).plan;
      toast(toggle.checked ? 'Als erledigt markiert.' : 'Wieder geplant.', 'success');
    } catch (err) {
      toggle.checked = !toggle.checked;
      toastError(err);
    }
  });

  renderPage();
  return () => destroyCharts(main);
}
