/** Dialoge rund um Training: Einheit ansehen/abhaken/bearbeiten, eigener Plan, Training eintragen, Export. */
import { $, formValues, html, render } from '../lib/dom.js';
import { apiUrl, del, get, patch, post, query } from '../lib/api.js';
import { state } from '../lib/state.js';
import { dateLong, dateShort, duration, num, weekdayShort } from '../lib/format.js';
import { navigate } from '../lib/router.js';
import { busy, confirmDialog, openModal, showFormError, toast, toastError } from '../ui/feedback.js';
import { sessionMeta, sportLabel, status } from '../ui/components.js';
import { icon } from '../ui/icons.js';
import { addDays, todayISO } from '../../shared/dates.js';
import { INTENSITIES, SESSION_STATUS, SPORTS } from '../../shared/constants.js';
import { exercisesList, exercisesSummary, loadStrength } from './strength-text.js';
import { indoorLabel, OUTDOOR_SPORTS, WEATHER_STATUS, weatherFacts } from '../ui/weather.js';

const FEELINGS = ['Sehr schwer', 'Schwer', 'Okay', 'Gut', 'Sehr gut'];

function sessionFormFields(s = {}, { minDate, maxDate } = {}) {
  return html`
    <div class="form-row">
      <div class="field"><label for="sf-date">Datum</label>
        <input class="input" id="sf-date" name="date" type="date" value="${s.date ?? todayISO()}" ${minDate ? html`min="${minDate}"` : ''} ${maxDate ? html`max="${maxDate}"` : ''} required></div>
      <div class="field"><label for="sf-sport">Sportart</label>
        <select class="select" id="sf-sport" name="sport">${Object.entries(SPORTS).map(([k, v]) => html`<option value="${k}" ${k === (s.sport ?? 'run') ? 'selected' : ''}>${v}</option>`)}</select></div>
    </div>
    <div class="field"><label for="sf-title">Titel</label>
      <input class="input" id="sf-title" name="title" maxlength="100" value="${s.title ?? ''}" placeholder="z. B. Lockerer Dauerlauf" required></div>
    <div class="form-row form-row-3">
      <div class="field"><label for="sf-dur">Dauer</label>
        <div class="input-group"><input class="input" id="sf-dur" name="durationMin" type="number" min="5" max="600" value="${s.durationMin ?? 45}" required><span class="unit">min</span></div></div>
      <div class="field"><label for="sf-dist">Distanz</label>
        <div class="input-group"><input class="input" id="sf-dist" name="distanceKm" type="number" min="0" max="400" step="0.1" value="${s.distanceKm ?? ''}"><span class="unit">km</span></div></div>
      <div class="field"><label for="sf-int">Intensität</label>
        <select class="select" id="sf-int" name="intensity">${Object.entries(INTENSITIES).map(([k, v]) => html`<option value="${k}" ${k === (s.intensity ?? 'locker') ? 'selected' : ''}>${v.label} (${v.zone})</option>`)}</select></div>
    </div>
    <div class="field" data-place-field ${OUTDOOR_SPORTS.includes(s.sport ?? 'run') ? '' : 'hidden'}><label for="sf-place">Ort</label>
      <select class="select" id="sf-place" name="place">
        <option value="">Keine Angabe</option>
        <option value="outdoor" ${s.place === 'outdoor' ? 'selected' : ''}>Draußen</option>
        <option value="indoor" ${s.place === 'indoor' ? 'selected' : ''}>Drinnen (${indoorLabel(s.sport ?? 'run')})</option>
      </select>
      <span class="hint">Von Hand gewählt: Das Wetter ändert diese Einheit dann nicht mehr automatisch.</span></div>
    <div class="field"><label for="sf-desc">Beschreibung</label>
      <textarea class="textarea" id="sf-desc" name="description" maxlength="1000">${s.description ?? ''}</textarea></div>`;
}

/** Ortsfeld nur bei Sportarten, die draußen stattfinden können. */
function bindPlaceField(form) {
  form.addEventListener('change', (e) => {
    if (e.target.name !== 'sport') return;
    const field = form.querySelector('[data-place-field]');
    field.hidden = !OUTDOOR_SPORTS.includes(e.target.value);
    if (field.hidden) form.place.value = '';
  });
}

function readSessionForm(form) {
  const v = formValues(form);
  return {
    date: v.date,
    sport: v.sport,
    title: v.title,
    durationMin: Number(v.durationMin),
    distanceKm: v.distanceKm === '' ? null : Number(v.distanceKm),
    intensity: v.intensity,
    description: v.description,
    place: v.place || undefined,
  };
}

/** Wetter einer Einheit für den Detail-Dialog. */
function sessionWeatherDetails(s) {
  if (!s.weather && s.place !== 'indoor' && !s.weatherMove) return '';
  const w = s.weather;
  const st = w ? WEATHER_STATUS[w.status] : null;
  return html`<div class="wx-detail">
    ${w ? html`<div class="row wrap" style="gap:8px">${icon(w.icon)}<strong>${w.label}</strong><span class="small muted">${weatherFacts(w)}</span>${st ? status(st.level, st.label) : ''}</div>
      ${w.reasons?.length ? html`<div class="small muted mt-4">${w.reasons.join(' · ')}</div>` : ''}` : ''}
    ${s.weatherNote ? html`<div class="small mt-4 with-icon">${icon('info', 'icon icon-sm')} ${s.weatherNote}</div>` : ''}
    ${s.calendarNote ? html`<div class="small mt-4 with-icon">${icon('calendar', 'icon icon-sm')} ${s.calendarNote}</div>` : ''}
    ${s.place === 'indoor' && !s.weatherNote ? html`<div class="small mt-4 with-icon">${icon('home', 'icon icon-sm')} Drinnen geplant</div>` : ''}
    ${s.weatherMove ? html`<div class="tiny muted mt-4">Ursprünglich am ${weekdayShort(s.weatherMove.from)} ${dateShort(s.weatherMove.from)} geplant.</div>` : ''}
  </div>`;
}

/** Neue Einheit in einem Plan anlegen. */
export function openAddSessionModal(plan, { date, onSaved } = {}) {
  const { dialog, close } = openModal({
    title: 'Einheit hinzufügen',
    subtitle: plan.title,
    content: html`<form class="form" id="session-form">${sessionFormFields({ date: date ?? todayISO() })}<div data-error></div></form>`,
    actions: html`<button class="btn" type="button" data-close>Abbrechen</button><button class="btn btn-primary" type="submit" form="session-form">Speichern</button>`,
  });
  const form = $('#session-form', dialog);
  bindPlaceField(form);
  form.addEventListener('submit', async (e) => {
    e.preventDefault();
    await busy(dialog.querySelector('[form=session-form]'), async () => {
      try {
        await post(`/training/plans/${plan.id}/sessions`, readSessionForm(form));
        toast('Einheit hinzugefügt.', 'success');
        close();
        onSaved?.();
      } catch (err) { showFormError($('[data-error]', form), err); }
    });
  });
}

/** Detailansicht einer Einheit mit Abhaken, Bearbeiten und Löschen. */
/** Persönliche Pulszonen (F6) einmal pro Anmeldung laden (state.zones wird beim Abmelden geleert). */
export function loadZones() {
  state.zones ??= get('/analytics/zones').catch(() => null);
  return state.zones;
}
export function zoneRange(zones, label) {
  if (!zones || !label) return null;
  const nums = [...String(label).matchAll(/Z([1-5])/g)].map((m) => Number(m[1]));
  if (!nums.length) return null;
  const from = zones.zones[Math.min(...nums) - 1].from;
  const to = zones.zones[Math.max(...nums) - 1].to;
  return `${from}–${to} bpm`;
}

export function openSessionModal(session, { onChanged } = {}) {
  let current = session;
  let zones = null;
  const modal = openModal({ title: session.title, subtitle: dateLong(session.date), content: '', wide: true });
  const { body, close } = modal;

  const statusLevel = { done: ['good', 'Erledigt'], skipped: ['warning', 'Ausgelassen'], planned: null };

  function showDetails() {
    const s = current;
    const st = statusLevel[s.status];
    render(body, html`
      <div class="stack" style="gap:16px">
        <div class="row wrap" style="gap:8px">
          <span class="badge">${sportLabel(s.sport)}</span>
          <span class="badge">${icon('clock', 'icon icon-sm')}${sessionMeta(s)}</span>
          ${INTENSITIES[s.intensity] ? html`<span class="badge" title="Persönliche Pulszone">${icon('heart', 'icon icon-sm')}${INTENSITIES[s.intensity].zone}${zoneRange(zones, INTENSITIES[s.intensity].zone) ? ` = ${zoneRange(zones, INTENSITIES[s.intensity].zone)}` : ''}</span>` : ''}
          ${s.kcalEstimate ? html`<span class="badge">${icon('flame', 'icon icon-sm')}ca. ${num(s.kcalEstimate)} kcal</span>` : ''}
          ${st ? status(st[0], st[1]) : ''}
        </div>
        ${sessionWeatherDetails(s)}
        ${s.description ? html`<p>${s.description}</p>` : ''}
        ${s.steps?.length ? html`<div><h3 class="small muted" style="margin-bottom:8px">Ablauf</h3>
          <ol class="steps-list">${s.steps.map((st2) => html`<li><span>${st2.label}${st2.intensity ? html` <span class="muted">· ${st2.intensity}${zoneRange(zones, st2.intensity) ? ` (${zoneRange(zones, st2.intensity)})` : ''}</span>` : ''}</span><span class="dur">${st2.durationMin ? duration(st2.durationMin) : ''}</span></li>`)}</ol></div>` : ''}
        ${s.status === 'done' && s.actual ? html`<div class="card" style="padding:16px;background:var(--surface-2)">
          <div class="small"><strong>Absolviert:</strong> ${s.actual.durationMin ? duration(s.actual.durationMin) : duration(s.durationMin)}
          ${s.actual.distanceKm ? ` · ${num(s.actual.distanceKm, 1)} km` : ''}${s.actual.feeling ? ` · Gefühl ${FEELINGS[s.actual.feeling - 1]}` : ''}${s.actual.source ? ` · aus ${s.actual.source}` : ''}</div>
          ${s.actual.notes ? html`<div class="small muted mt-4">${s.actual.notes}</div>` : ''}
          ${s.actual.exercises?.length ? html`<div class="mt-12"><div class="tiny muted">${exercisesSummary(s.actual.exercises)}</div>${exercisesList(s.actual.exercises)}</div>` : ''}</div>` : ''}
        <div class="row-between wrap" style="border-top:1px solid var(--border);padding-top:16px">
          <div class="row wrap">
            ${s.status !== 'done' ? html`<button type="button" class="btn btn-primary" data-act="done">${icon('check', 'icon icon-sm')} Erledigt</button>` : ''}
            ${s.status === 'planned' ? html`<button type="button" class="btn" data-act="skip">Auslassen</button>` : ''}
            ${s.status !== 'planned' ? html`<button type="button" class="btn" data-act="reset">Wieder auf „${SESSION_STATUS.planned}“</button>` : ''}
          </div>
          <div class="row">
            <button type="button" class="btn btn-ghost btn-sm" data-act="edit">${icon('edit', 'icon icon-sm')} Bearbeiten</button>
            <button type="button" class="btn btn-ghost btn-sm btn-danger" data-act="delete">${icon('trash', 'icon icon-sm')} Löschen</button>
          </div>
        </div>
      </div>`);
  }

  function showDoneForm() {
    const s = current;
    render(body, html`
      <form class="form" id="done-form">
        <p class="muted small">Optional: Wie lief es? Die Angaben fließen in Energielevel und Kalorienbilanz ein.</p>
        <div class="form-row">
          <div class="field"><label for="df-dur">Tatsächliche Dauer</label>
            <div class="input-group"><input class="input" id="df-dur" name="durationMin" type="number" min="1" max="600" value="${s.durationMin}"><span class="unit">min</span></div></div>
          <div class="field"><label for="df-dist">Distanz</label>
            <div class="input-group"><input class="input" id="df-dist" name="distanceKm" type="number" step="0.1" min="0" max="400" value="${s.distanceKm ?? ''}"><span class="unit">km</span></div></div>
        </div>
        <div class="field"><span class="label">Wie hat es sich angefühlt?</span>
          <div class="feeling">${FEELINGS.map((f, i) => html`<label><input type="radio" name="feeling" value="${i + 1}" ${i === 3 ? 'checked' : ''}><span>${f}</span></label>`)}</div></div>
        ${s.sport === 'strength' ? html`<div class="field"><span class="label">Übungen und Sätze</span><div data-exercises>${icon('clock', 'icon icon-sm')} <span class="small muted">Lädt deine letzten Werte …</span></div></div>` : ''}
        <div class="field"><label for="df-notes">Notiz</label><textarea class="textarea" id="df-notes" name="notes" maxlength="500"></textarea></div>
        <div data-error></div>
        <div class="row" style="justify-content:flex-end">
          <button type="button" class="btn" data-act="back">Zurück</button>
          <button type="submit" class="btn btn-primary">${icon('check', 'icon icon-sm')} Als erledigt speichern</button>
        </div>
      </form>`);
    const form = $('#done-form', body);
    let editor = null;
    if (s.sport === 'strength') {
      Promise.all([loadStrength(), import('./strength.js')]).then(([overview, { exercisesFromSteps, mountExerciseEditor }]) => {
        const box = $('[data-exercises]', form);
        if (box) editor = mountExerciseEditor(box, { overview, initial: exercisesFromSteps(s.steps, overview) });
      });
    }
    form.addEventListener('submit', async (e) => {
      e.preventDefault();
      const v = formValues(form);
      await busy(form.querySelector('[type=submit]'), async () => {
        try {
          const res = await patch(`/training/sessions/${s.id}`, {
            status: 'done',
            actual: {
              durationMin: v.durationMin ? Number(v.durationMin) : null,
              distanceKm: v.distanceKm ? Number(v.distanceKm) : null,
              feeling: v.feeling ? Number(v.feeling) : null,
              notes: v.notes || null,
              exercises: editor ? editor.value() : undefined,
            },
          });
          current = res.session;
          toast('Einheit als erledigt gespeichert', 'success');
          onChanged?.();
          showDetails();
        } catch (err) { showFormError($('[data-error]', form), err); }
      });
    });
  }

  function showEditForm() {
    render(body, html`<form class="form" id="edit-form">${sessionFormFields(current)}<div data-error></div>
      <div class="row" style="justify-content:flex-end"><button type="button" class="btn" data-act="back">Abbrechen</button>
      <button type="submit" class="btn btn-primary">Speichern</button></div></form>`);
    const form = $('#edit-form', body);
    bindPlaceField(form);
    form.addEventListener('submit', async (e) => {
      e.preventDefault();
      await busy(form.querySelector('[type=submit]'), async () => {
        try {
          const res = await patch(`/training/sessions/${current.id}`, readSessionForm(form));
          current = res.session;
          toast('Einheit gespeichert.', 'success');
          onChanged?.();
          showDetails();
        } catch (err) { showFormError($('[data-error]', form), err); }
      });
    });
  }

  body.addEventListener('click', async (e) => {
    const act = e.target.closest('[data-act]')?.dataset.act;
    if (!act) return;
    if (act === 'done') return showDoneForm();
    if (act === 'edit') return showEditForm();
    if (act === 'back') return showDetails();
    if (act === 'delete') {
      if (!(await confirmDialog({ title: 'Einheit löschen?', text: `„${current.title}“ wird aus dem Plan entfernt.`, confirmLabel: 'Löschen', danger: true }))) return undefined;
      try {
        await del(`/training/sessions/${current.id}`);
        toast('Einheit gelöscht.');
        close();
        onChanged?.();
      } catch (err) { toastError(err); }
      return undefined;
    }
    const newStatus = act === 'skip' ? 'skipped' : 'planned';
    try {
      current = (await patch(`/training/sessions/${current.id}`, { status: newStatus })).session;
      onChanged?.();
      showDetails();
    } catch (err) { toastError(err); }
    return undefined;
  });

  showDetails();
  loadZones().then((z) => {
    zones = z;
    if (body.isConnected && !body.querySelector('form')) showDetails();
  });
}

/** Eigenen, leeren Plan anlegen. */
export function openManualPlanModal() {
  const start = todayISO();
  const { dialog, close } = openModal({
    title: 'Eigenen Plan anlegen',
    subtitle: 'Danach fügst du die Einheiten selbst hinzu.',
    content: html`<form class="form" id="manual-plan">
      <div class="field"><label for="mp-title">Titel</label><input class="input" id="mp-title" name="title" maxlength="100" required placeholder="z. B. Sommerform 2027"></div>
      <div class="field"><label for="mp-desc">Beschreibung</label><textarea class="textarea" id="mp-desc" name="description" maxlength="1000"></textarea></div>
      <div class="form-row form-row-3">
        <div class="field"><label for="mp-start">Start</label><input class="input" id="mp-start" name="startDate" type="date" value="${start}" required></div>
        <div class="field"><label for="mp-end">Ende</label><input class="input" id="mp-end" name="endDate" type="date" value="${addDays(start, 55)}" required></div>
        <div class="field"><label for="mp-event">Wettkampf (optional)</label><input class="input" id="mp-event" name="eventDate" type="date"></div>
      </div>
      <div data-error></div></form>`,
    actions: html`<button class="btn" type="button" data-close>Abbrechen</button><button class="btn btn-primary" type="submit" form="manual-plan">Plan anlegen</button>`,
  });
  const form = $('#manual-plan', dialog);
  form.addEventListener('submit', async (e) => {
    e.preventDefault();
    const v = formValues(form);
    await busy(dialog.querySelector('[form=manual-plan]'), async () => {
      try {
        const { plan } = await post('/training/plans', { ...v, eventDate: v.eventDate || undefined, description: v.description || undefined });
        close();
        navigate(`/training/plan/${plan.id}`);
      } catch (err) { showFormError($('[data-error]', form), err); }
    });
  });
}

/** Ein absolviertes Training ohne Plan eintragen. */
export function openWorkoutModal({ onSaved, sport = 'run' } = {}) {
  const { dialog, close } = openModal({
    title: 'Training eintragen',
    subtitle: 'Zählt für Energielevel und Kalorienbilanz.',
    content: html`<form class="form" id="workout-form">
      <div class="form-row">
        <div class="field"><label for="wf-date">Datum</label><input class="input" id="wf-date" name="date" type="date" value="${todayISO()}" max="${todayISO()}" required></div>
        <div class="field"><label for="wf-sport">Sportart</label><select class="select" id="wf-sport" name="sport">${Object.entries(SPORTS).map(([k, v]) => html`<option value="${k}" ${k === sport ? 'selected' : ''}>${v}</option>`)}</select></div>
      </div>
      <div class="field"><label for="wf-title">Titel (optional)</label><input class="input" id="wf-title" name="title" maxlength="100"></div>
      <div class="form-row form-row-3">
        <div class="field"><label for="wf-dur">Dauer</label><div class="input-group"><input class="input" id="wf-dur" name="durationMin" type="number" min="1" max="1440" value="45" required><span class="unit">min</span></div></div>
        <div class="field"><label for="wf-dist">Distanz</label><div class="input-group"><input class="input" id="wf-dist" name="distanceKm" type="number" step="0.1" min="0"><span class="unit">km</span></div></div>
        <div class="field"><label for="wf-int">Intensität</label><select class="select" id="wf-int" name="intensity">${Object.entries(INTENSITIES).map(([k, v]) => html`<option value="${k}" ${k === 'mittel' ? 'selected' : ''}>${v.label}</option>`)}</select></div>
      </div>
      <div class="field" data-strength-field hidden><span class="label">Übungen und Sätze</span><div data-exercises></div></div>
      <div class="field"><label for="wf-kcal">Kalorien (optional)</label><div class="input-group"><input class="input" id="wf-kcal" name="kcal" type="number" min="0" max="10000"><span class="unit">kcal</span></div>
        <span class="hint">Leer lassen, dann schätzen wir den Verbrauch über MET-Werte.</span></div>
      <div data-error></div></form>`,
    actions: html`<button class="btn" type="button" data-close>Abbrechen</button><button class="btn btn-primary" type="submit" form="workout-form">Speichern</button>`,
  });
  const form = $('#workout-form', dialog);
  // Krafttraining: Übungen mit Sätzen, „letztes Mal“ als Vorgabe
  let editor = null;
  const strengthField = $('[data-strength-field]', form);
  const toggleStrength = async () => {
    const on = form.sport.value === 'strength';
    strengthField.hidden = !on;
    if (on && !editor) {
      editor = { value: () => [] };
      const [overview, { mountExerciseEditor }] = await Promise.all([loadStrength(), import('./strength.js')]);
      editor = mountExerciseEditor($('[data-exercises]', form), { overview });
    }
  };
  form.sport.addEventListener('change', toggleStrength);
  toggleStrength();
  form.addEventListener('submit', async (e) => {
    e.preventDefault();
    const v = formValues(form);
    await busy(dialog.querySelector('[form=workout-form]'), async () => {
      try {
        await post('/training/workouts', {
          date: v.date, sport: v.sport, title: v.title || undefined, intensity: v.intensity,
          durationMin: Number(v.durationMin),
          distanceKm: v.distanceKm ? Number(v.distanceKm) : undefined,
          kcal: v.kcal ? Number(v.kcal) : undefined,
          exercises: v.sport === 'strength' && editor ? editor.value() : undefined,
        });
        toast('Training gespeichert.', 'success');
        close();
        onSaved?.();
      } catch (err) { showFormError($('[data-error]', form), err); }
    });
  });
}

/** Kalender-Export (.ics) – ganztägig oder mit fester Uhrzeit. */
export function openExportModal(plan) {
  const { dialog, close } = openModal({
    title: 'Als Kalender exportieren',
    subtitle: 'Die .ics-Datei lässt sich in Apple Kalender, Google Kalender oder Outlook importieren.',
    content: html`<form class="form" id="export-form">
      <div class="choice-cards">
        <label class="choice-card"><input type="radio" name="mode" value="allday" checked><span><span class="title">Ganztägige Termine</span><br><span class="desc">Ohne feste Uhrzeit, du trainierst, wann es passt.</span></span></label>
        <label class="choice-card"><input type="radio" name="mode" value="time"><span><span class="title">Mit Uhrzeit</span><br><span class="desc">Alle Einheiten zur selben Zeit, Dauer laut Plan.</span></span></label>
      </div>
      <div class="field"><label for="ex-time">Uhrzeit</label><input class="input" id="ex-time" name="time" type="time" value="18:00" style="max-width:160px"></div>
      <div class="notice small">${icon('refresh', 'icon icon-sm')} Lieber automatisch aktuell? Im <a href="#/profile" data-close>Profil</a> gibt es ein <strong>Kalender-Abo</strong>: Dein Kalender übernimmt Änderungen am Plan dann von selbst.</div>
    </form>`,
    actions: html`<button class="btn" type="button" data-close>Abbrechen</button><button class="btn btn-primary" type="submit" form="export-form">${icon('download', 'icon icon-sm')} Herunterladen</button>`,
  });
  $('#export-form', dialog).addEventListener('submit', (e) => {
    e.preventDefault();
    const v = formValues(e.target);
    const a = document.createElement('a');
    a.href = apiUrl(`/training/plans/${plan.id}/calendar.ics${query({ time: v.mode === 'time' ? v.time : null })}`);
    a.download = `trainingsplan-${plan.id}.ics`;
    document.body.append(a);
    a.click();
    a.remove();
    close();
    toast('Kalenderdatei wird heruntergeladen.', 'success');
  });
}
