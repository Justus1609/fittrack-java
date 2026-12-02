/**
 * KI-Planassistent: Ziel, Rahmen und Trainingsort wählen, Plan generieren (Fortschritt als Stream).
 * Wird erst beim Öffnen geladen, damit das Haupt-Bundle klein bleibt.
 */
import { $, formValues, html, render } from '../lib/dom.js';
import { streamPost } from '../lib/api.js';
import { loadAiStatus, loadTrainingMeta } from '../lib/state.js';
import { navigate } from '../lib/router.js';
import { mountPage, pageHeader } from '../ui/layout.js';
import { aiAccessNotice, checksList, loadingBlock, progressPanel, status, updateProgress } from '../ui/components.js';
import { showFormError, toast } from '../ui/feedback.js';
import { GOAL_ICONS, icon } from '../ui/icons.js';
import { addDays, diffDays, isISODate, todayISO, weekdayIndex } from '../../shared/dates.js';
import { TRAINING_PLACES, WEEKDAYS, WEEKDAYS_LONG } from '../../shared/constants.js';

const GOAL_DESC = {
  '5k': 'Erste 5 km oder neue Bestzeit',
  '10k': 'Schneller und länger laufen',
  half: '21,1 km – der Klassiker',
  marathon: '42,2 km mit langem Aufbau',
  tri_sprint: '750 m Schwimmen, 20 km Rad, 5 km Laufen',
  tri_olympic: '1,5 km Schwimmen, 40 km Rad, 10 km Laufen',
  fitness: 'Kraft, Ausdauer und Beweglichkeit',
  strength: 'Muskelaufbau mit Progression',
  mix: 'Deine eigene Kombination, z. B. Kraft, Laufen und Rad',
};
/** Sportarten zur Auswahl beim individuellen Plan (Reihenfolge wie im Backend, PlanProvider.Mix.ORDER). */
const MIX_SPORTS = [
  ['strength', 'Krafttraining', 'dumbbell'], ['run', 'Laufen', 'footprints'], ['bike', 'Radfahren', 'activity'],
  ['swim', 'Schwimmen', 'waves'], ['walk', 'Gehen & Wandern', 'footprints'], ['mobility', 'Mobilität', 'heart'],
];
const LEVEL_HINTS = {
  beginner: 'Du trainierst bisher selten oder unregelmäßig.',
  intermediate: 'Du trainierst seit einigen Monaten 2–4× pro Woche.',
  advanced: 'Du trainierst regelmäßig und strukturiert, auch mit Intervallen.',
};
export async function generatorPage() {
  const [meta, aiStatus] = await Promise.all([loadTrainingMeta(), loadAiStatus()]);
  const today = todayISO();
  const main = mountPage('training', html`
    ${pageHeader({
      eyebrow: html`<a href="#/training" class="muted">← Training</a>`,
      title: 'Trainingsplan generieren',
      lead: 'Wähle dein Ziel und deinen Rahmen. Daraus entsteht ein Plan mit Phasen und Entlastungswochen, danach prüft der Server ihn auf Sicherheit.',
    })}
    <div style="margin-bottom:16px">${aiAccessNotice(aiStatus)}</div>
    <div data-content></div>`);
  const content = $('[data-content]', main);
  let controller = null;

  const weatherUi = import('./training-weather.js');

  function showForm(previous = {}, error = null) {
    const goal = previous.goal ?? 'half';
    const environment = previous.environment ?? 'both';
    const days = previous.days ?? meta.defaultDays[4];
    render(content, html`
      <form id="gen-form" class="stack" style="gap:20px" novalidate>
        <section class="card">
          <div class="card-header"><div><h2>1. Dein Ziel</h2><div class="sub">Wofür möchtest du trainieren?</div></div></div>
          <div class="goal-grid" role="radiogroup" aria-label="Ziel">
            ${Object.entries(meta.goals).map(([k, g]) => html`
              <label class="goal-card"><input type="radio" name="goal" value="${k}" ${k === goal ? 'checked' : ''}>
                ${icon(GOAL_ICONS[k])}<span class="title">${g.label}</span><span class="desc">${GOAL_DESC[k]}</span></label>`)}
          </div>
          <div class="mix-fields" data-mix-fields ${goal === 'mix' ? '' : 'hidden'}>
            <div class="field mt-16"><span class="label" id="mix-label">Welche Sportarten?</span>
              <div class="mix-sports" role="group" aria-labelledby="mix-label">${MIX_SPORTS.map(([k, label, ic]) => html`
                <label class="mix-chip"><input type="checkbox" name="sports" value="${k}" ${(previous.sports ?? ['strength', 'run']).includes(k) ? 'checked' : ''}>
                  ${icon(ic, 'icon icon-sm')}<span>${label}</span></label>`)}</div>
              <span class="hint" data-mix-hint></span></div>
            <div class="form-row mt-12">
              <div class="field"><label for="g-other">Andere Sportart <span class="muted">(optional)</span></label>
                <input class="input" id="g-other" name="other" maxlength="40" value="${previous.other ?? ''}" placeholder="z. B. Klettern, Tennis, Tanzen"></div>
              <div class="field"><label for="g-wish">Wunsch an den Plan <span class="muted">(optional)</span></label>
                <input class="input" id="g-wish" name="wish" maxlength="300" value="${previous.wish ?? ''}" placeholder="z. B. mehr Ausdauer fürs Fußballspielen"></div>
            </div>
          </div>
        </section>
        <section class="card">
          <div class="card-header"><div><h2>2. Dein Rahmen</h2><div class="sub">Damit der Plan zu deinem Alltag passt.</div></div></div>
          <div class="form">
            <div class="field">
              <span class="label" id="lvl-label">Niveau</span>
              <div class="segmented" role="radiogroup" aria-labelledby="lvl-label">
                ${Object.entries(meta.levels).map(([k, v]) => html`<label><input type="radio" name="level" value="${k}" ${k === (previous.level ?? 'beginner') ? 'checked' : ''}>${v}</label>`)}
              </div>
              <span class="hint" data-level-hint></span>
            </div>
            <div class="form-row form-row-3">
              <div class="field"><label for="g-start">Start</label>
                <input class="input" id="g-start" type="date" name="startDate" value="${previous.startDate ?? meta.nextMonday}" min="${addDays(today, -7)}" required>
                <span class="hint">Pläne beginnen immer an einem Montag.</span></div>
              <div class="field" data-event-field><label for="g-event">Wettkampftag (optional)</label>
                <input class="input" id="g-event" type="date" name="eventDate" value="${previous.eventDate ?? ''}" min="${today}">
                <span class="hint" data-event-hint>Mit Datum endet der Plan genau am Wettkampftag.</span></div>
              <div class="field" data-weeks-field><label for="g-weeks">Dauer</label>
                <select class="select" id="g-weeks" name="weeks">${Array.from({ length: 21 }, (_, i) => i + 4).map((w) => html`<option value="${w}">${w} Wochen</option>`)}</select></div>
            </div>
            <div class="field">
              <span class="label" id="days-label">Trainingstage</span>
              <div class="weekday-toggle" role="group" aria-labelledby="days-label">
                ${WEEKDAYS.map((d, i) => html`<label title="${WEEKDAYS_LONG[i]}"><input type="checkbox" name="days" value="${i}" ${days.includes(i) ? 'checked' : ''}><span>${d}</span></label>`)}
              </div>
              <span class="hint" data-days-hint></span>
              <div data-cal-hint></div>
            </div>
          </div>
        </section>
        <section class="card">
          <div class="card-header"><div><h2>3. Wo trainierst du?</h2><div class="sub">Für draußen prüft FitTrack das Wetter an deinem Ort.</div></div></div>
          <div class="form">
            <div class="field">
              <div class="segmented" role="radiogroup" aria-label="Trainingsort">
                ${Object.entries(TRAINING_PLACES).map(([k, v]) => html`<label><input type="radio" name="environment" value="${k}" ${k === environment ? 'checked' : ''}>${icon(k === 'indoor' ? 'home' : k === 'outdoor' ? 'sun' : 'cloud-sun', 'icon icon-sm')} ${v}</label>`)}
              </div>
              <span class="hint" data-place-hint></span>
            </div>
            <div data-location-wrap>
              <div data-location>${loadingBlock('Lädt …', { size: 'sm' })}</div>
              <p class="small muted mt-8" data-horizon></p>
            </div>
          </div>
        </section>
        <div data-error></div>
        <div class="row" style="justify-content:flex-end">
          <a class="btn" href="#/training">Abbrechen</a>
          <button class="btn btn-primary" type="submit">Plan generieren</button>
        </div>
      </form>`);

    const form = $('#gen-form', content);
    if (error) {
      showFormError($('[data-error]', form), error);
      if (error.details) {
        $('[data-error]', form).insertAdjacentHTML('beforeend', `<div class="card mt-12">${checksList(error.details)}</div>`);
      }
    }

    const update = () => {
      const v = formValues(form);
      const goalDef = meta.goals[v.goal];
      const raceGoal = ['run', 'tri'].includes(goalDef.family);
      $('[data-event-field]', form).hidden = !raceGoal;
      const hasEvent = raceGoal && isISODate(v.eventDate);
      $('[data-weeks-field]', form).hidden = hasEvent;
      if (!hasEvent && !form.dataset.weeksTouched) $('#g-weeks', form).value = String(goalDef.defaultWeeks);
      $('[data-level-hint]', form).textContent = LEVEL_HINTS[v.level] ?? '';
      const isMix = goalDef.family === 'mix';
      $('[data-mix-fields]', form).hidden = !isMix;
      if (isMix) {
        const chosen = [].concat(v.sports ?? []).map((k) => MIX_SPORTS.find((m) => m[0] === k)?.[1]).filter(Boolean);
        if (v.other?.trim()) chosen.push(v.other.trim());
        $('[data-mix-hint]', form).textContent = chosen.length
          ? `Die Trainingstage werden reihum verteilt: ${chosen.join(', ')}.` : 'Wähle mindestens eine Sportart oder trag eine eigene ein.';
      }

      if (hasEvent && isISODate(v.startDate)) {
        const dow = weekdayIndex(v.startDate);
        const start = dow === 0 ? v.startDate : addDays(v.startDate, 7 - dow);
        const weeks = Math.floor(diffDays(start, v.eventDate) / 7) + 1;
        $('[data-event-hint]', form).textContent = weeks >= 4 && weeks <= 30
          ? `Ergibt ${weeks} Wochen Vorbereitung.`
          : 'Zwischen Start und Wettkampf müssen 4 bis 30 Wochen liegen.';
      } else {
        $('[data-event-hint]', form).textContent = 'Mit Datum endet der Plan genau am Wettkampftag.';
      }
      const selected = [].concat(v.days ?? []).map(Number).sort((a, b) => a - b);
      $('[data-days-hint]', form).textContent = selected.length < 3 || selected.length > 6
        ? 'Bitte 3 bis 6 Tage wählen (mindestens ein Ruhetag).'
        : `${selected.length} Tage pro Woche · lange Einheit am ${WEEKDAYS_LONG[selected.at(-1)]}`;
      weatherUi.then(({ PLACE_HINTS }) => { $('[data-place-hint]', form).textContent = PLACE_HINTS[v.environment] ?? ''; });
      $('[data-location-wrap]', form).hidden = v.environment === 'indoor';
    };
    weatherUi.then(({ HORIZON_TEXT, mountLocationField }) => {
      if (!form.isConnected) return;
      $('[data-horizon]', form).textContent = HORIZON_TEXT;
      mountLocationField($('[data-location]', form));
    }).catch(() => render($('[data-location]', form), status('warning', 'Die Ortsauswahl konnte nicht geladen werden.')));
    form.addEventListener('change', (e) => {
      if (e.target.name === 'weeks') form.dataset.weeksTouched = '1';
      if (e.target.name === 'goal') delete form.dataset.weeksTouched;
      update();
    });
    form.addEventListener('input', update);
    if (previous.weeks) { $('#g-weeks', form).value = String(previous.weeks); form.dataset.weeksTouched = '1'; }
    update();
    // Kalender (Feature 4): Sporttermine und meist freie Tage, auf Wunsch als Trainingstage übernehmen
    import('./calendar-import.js').then((m) => m.renderGeneratorHint($('[data-cal-hint]', form), {
      selectedCount: () => form.querySelectorAll('[name=days]:checked').length,
      onApply: (days) => {
        form.querySelectorAll('[name=days]').forEach((c) => { c.checked = days.includes(Number(c.value)); });
        update();
      },
    })).catch(() => {});

    form.addEventListener('submit', async (e) => {
      e.preventDefault();
      const v = formValues(form);
      const goalDef = meta.goals[v.goal];
      const selected = [].concat(v.days ?? []).map(Number);
      const useEvent = ['run', 'tri'].includes(goalDef.family) && isISODate(v.eventDate);
      const body = {
        goal: v.goal,
        level: v.level,
        startDate: v.startDate,
        eventDate: useEvent ? v.eventDate : undefined,
        weeks: useEvent ? undefined : Number(v.weeks),
        days: selected,
        environment: v.environment,
      };
      if (goalDef.family === 'mix') {
        body.sports = [].concat(v.sports ?? []);
        body.other = v.other?.trim() || undefined;
        body.wish = v.wish?.trim() || undefined;
        if (!body.sports.length && !body.other) {
          showFormError($('[data-error]', form), new Error('Wähle mindestens eine Sportart für deinen individuellen Plan.'));
          return;
        }
      }
      if (selected.length < 3 || selected.length > 6) {
        showFormError($('[data-error]', form), new Error('Bitte wähle 3 bis 6 Trainingstage.'));
        return;
      }
      const usesAi = aiStatus.mode === 'claude';
      render(content, progressPanel('Dein Plan wird erstellt …', usesAi
        ? 'Die KI plant die Wochen, danach prüft der Server Umfang, Intensität und Ruhetage. Das kann 1–3 Minuten dauern.'
        : 'Der Vorlagen-Generator stellt deinen Plan zusammen …', { sport: goalDef.family === 'tri' ? 'swim' : goalDef.family === 'run' ? 'run' : undefined }));
      const startedAt = Date.now();
      const timer = setInterval(() => updateProgress(content, {}, startedAt), 1000);
      controller = new AbortController();
      content.querySelector('[data-cancel]').addEventListener('click', () => controller?.abort());
      try {
        const last = await streamPost('/training/plans/generate', body, (ev) => {
          if (ev.type === 'progress') updateProgress(content, ev, startedAt);
        }, { signal: controller.signal });
        const plan = last?.plan;
        if (!plan) throw new Error('Keine Antwort vom Server erhalten.');
        if (plan.fallbackReason) toast(`Hinweis: ${plan.fallbackReason} Der Plan stammt vom Vorlagen-Generator.`, 'info');
        else toast('Plan erstellt und geprüft.', 'success');
        navigate(`/training/plan/${plan.id}`);
      } catch (err) {
        showForm(body, err.name === 'AbortError' ? null : err);
        if (err.name === 'AbortError') toast('Generierung abgebrochen.');
      } finally {
        clearInterval(timer);
        controller = null;
      }
    });
  }

  showForm();
  return () => controller?.abort();
}
