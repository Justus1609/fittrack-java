/**
 * Krafttraining: Übungen mit Sätzen, Wiederholungen und Gewicht erfassen („letztes Mal“ als Vorgabe)
 * und den Fortschritt je Übung zeigen (geschätztes Maximalgewicht nach Epley).
 */
import { $, html, render } from '../lib/dom.js';
import { dateMedium, dateShort, num } from '../lib/format.js';
import { exerciseKey, kg, setsText } from './strength-text.js';
import { icon } from '../ui/icons.js';
import { destroyCharts, lineChart, tokens } from '../ui/charts.js';
import { chartCard } from '../ui/components.js';

const DEFAULT_SETS = 3;
const DEFAULT_REPS = 8;
const BUMP_KG = 2.5;

/**
 * Übungen aus dem Ablauf einer Plan-Einheit vorschlagen, z. B. „Kniebeugen 3 × 12“ → 3 Sätze à 12.
 * Zeitangaben („3 × 40 s“) bleiben außen vor. Gewichte kommen vom letzten Mal, sonst bleibt das Feld leer.
 */
export function exercisesFromSteps(steps = [], overview = { exercises: [] }) {
  const byKey = new Map(overview.exercises.map((e) => [exerciseKey(e.name), e]));
  const out = [];
  for (const st of steps) {
    const m = /^(.+?)\s+(\d{1,2})\s*[×x]\s*(\d{1,3})(?!\s*(?:s\b|sek|min|m\b))/i.exec(st.label ?? '');
    if (!m) continue;
    const name = m[1].trim();
    const last = byKey.get(exerciseKey(name));
    const weight = last?.lastSets?.length ? Math.max(...last.lastSets.map((s) => s.weightKg)) : '';
    out.push({ name, sets: Array.from({ length: Number(m[2]) }, () => ({ reps: Number(m[3]), weightKg: weight })), touched: true });
  }
  return out;
}

const blankExercise = () => ({ name: '', sets: Array.from({ length: DEFAULT_SETS }, () => ({ reps: DEFAULT_REPS, weightKg: '' })), touched: false });

/**
 * Eingabe der Übungen in box. Sobald eine bekannte Übung gewählt wird, stehen die Sätze vom letzten Mal drin.
 * @returns {{ value: () => Array<{name, sets}> }}
 */
export function mountExerciseEditor(box, { overview = { exercises: [], suggestions: [] }, initial = [] } = {}) {
  const rows = initial.length ? initial.map((e) => ({ ...e, sets: e.sets.map((s) => ({ ...s })) })) : [blankExercise()];
  const byKey = new Map(overview.exercises.map((e) => [exerciseKey(e.name), e]));
  const names = [...new Set([...overview.exercises.map((e) => e.name), ...(overview.suggestions ?? [])])];
  const listId = `ex-names-${Math.random().toString(36).slice(2, 8)}`;

  const lastHint = (row) => {
    const last = byKey.get(exerciseKey(row.name));
    if (!last) return '';
    return html`<div class="tiny muted ex-last">${icon('clock', 'icon icon-sm')}<span>Letztes Mal (${dateShort(last.lastDate)}): ${setsText(last.lastSets)}${last.best.e1rmKg > 0 ? ` · Bestwert ca. ${kg(last.best.e1rmKg)} (1RM)` : ''}</span></div>`;
  };

  function draw() {
    render(box, html`
      <datalist id="${listId}">${names.map((n) => html`<option value="${n}"></option>`)}</datalist>
      <div class="ex-editor">
        ${rows.map((row, i) => html`
          <div class="ex-card">
            <div class="ex-head">
              <input class="input" list="${listId}" data-ex-name="${i}" value="${row.name}" maxlength="60" placeholder="Übung, z. B. Kniebeuge" aria-label="Übung ${i + 1}" autocomplete="off">
              <button type="button" class="btn btn-ghost btn-icon btn-sm" data-ex-remove="${i}" aria-label="Übung ${i + 1} entfernen">${icon('trash', 'icon icon-sm')}</button>
            </div>
            <div data-ex-last="${i}">${lastHint(row)}</div>
            <div class="ex-sets" role="group" aria-label="Sätze ${row.name || `Übung ${i + 1}`}">
              <span class="tiny muted">Satz</span><span class="tiny muted">Wdh.</span><span class="tiny muted">Gewicht</span><span></span>
              ${row.sets.map((s, j) => html`
                <span class="ex-n tabular">${j + 1}</span>
                <input class="input" type="number" inputmode="numeric" min="1" max="100" step="1" value="${s.reps}" data-set-reps="${i}:${j}" aria-label="Satz ${j + 1}: Wiederholungen">
                <div class="input-group"><input class="input" type="number" inputmode="decimal" min="0" max="500" step="0.5" value="${s.weightKg}" placeholder="0" data-set-kg="${i}:${j}" aria-label="Satz ${j + 1}: Gewicht in kg"><span class="unit">kg</span></div>
                <button type="button" class="btn btn-ghost btn-icon btn-sm" data-set-remove="${i}:${j}" aria-label="Satz ${j + 1} entfernen" ${row.sets.length === 1 ? 'disabled' : ''}>${icon('x', 'icon icon-sm')}</button>`)}
            </div>
            <div class="row wrap ex-actions">
              <button type="button" class="btn btn-sm" data-set-add="${i}">${icon('plus', 'icon icon-sm')} Satz</button>
              <button type="button" class="btn btn-ghost btn-sm" data-ex-bump="${i}" title="Alle Sätze um ${num(BUMP_KG, 1)} kg schwerer">${icon('trending-up', 'icon icon-sm')} +${num(BUMP_KG, 1)} kg</button>
            </div>
          </div>`)}
        <button type="button" class="btn btn-sm" data-ex-add ${rows.length >= 15 ? 'disabled' : ''}>${icon('plus', 'icon icon-sm')} Übung hinzufügen</button>
        <p class="tiny muted">Gewicht 0 = mit Körpergewicht. Ein leerer Name lässt die Übung weg.</p>
      </div>`);
  }

  const pair = (v) => v.split(':').map(Number);

  box.addEventListener('input', (e) => {
    const t = e.target;
    if (t.dataset.exName != null) {
      const i = Number(t.dataset.exName);
      rows[i].name = t.value;
      // Bekannte Übung (getippt oder aus der Liste gewählt): Sätze vom letzten Mal übernehmen, solange nichts
      // eingetragen wurde. Sofort beim Tippen, nicht erst beim Verlassen des Feldes – sonst ersetzt das Neuzeichnen
      // die Felder genau dann, wenn schon das nächste Feld bearbeitet wird.
      const last = byKey.get(exerciseKey(t.value));
      if (last && !rows[i].touched) {
        rows[i].sets = last.lastSets.map((x) => ({ ...x }));
        draw();
        const input = $(`[data-ex-name="${i}"]`, box);
        input.focus();
        input.setSelectionRange(input.value.length, input.value.length);
      } else {
        render($(`[data-ex-last="${i}"]`, box), lastHint(rows[i]));
      }
    } else if (t.dataset.setReps != null) {
      const [i, j] = pair(t.dataset.setReps);
      rows[i].sets[j].reps = t.value === '' ? '' : Number(t.value);
      rows[i].touched = true;
    } else if (t.dataset.setKg != null) {
      const [i, j] = pair(t.dataset.setKg);
      rows[i].sets[j].weightKg = t.value === '' ? '' : Number(t.value);
      rows[i].touched = true;
    }
  });

  // Zahlenfelder beim Betreten markieren: Tippen ersetzt den Vorschlag, statt ihn zu verlängern
  box.addEventListener('focusin', (e) => {
    if (e.target.matches('input[type=number]')) e.target.select();
  });

  box.addEventListener('click', (e) => {
    const btn = e.target.closest('button');
    if (!btn || !box.contains(btn)) return;
    const d = btn.dataset;
    if (d.exAdd != null) {
      rows.push(blankExercise());
      draw();
      $(`[data-ex-name="${rows.length - 1}"]`, box)?.focus();
    } else if (d.exRemove != null) {
      rows.splice(Number(d.exRemove), 1);
      if (!rows.length) rows.push(blankExercise());
      draw();
    } else if (d.setAdd != null) {
      const row = rows[Number(d.setAdd)];
      const prev = row.sets[row.sets.length - 1] ?? { reps: DEFAULT_REPS, weightKg: '' };
      if (row.sets.length < 20) row.sets.push({ ...prev });
      draw();
    } else if (d.setRemove != null) {
      const [i, j] = pair(d.setRemove);
      if (rows[i].sets.length > 1) rows[i].sets.splice(j, 1);
      draw();
    } else if (d.exBump != null) {
      const row = rows[Number(d.exBump)];
      row.sets = row.sets.map((s) => ({ ...s, weightKg: Math.round(((Number(s.weightKg) || 0) + BUMP_KG) * 100) / 100 }));
      row.touched = true;
      draw();
    }
  });

  draw();
  return {
    value: () => rows
      .filter((r) => r.name.trim())
      .map((r) => ({
        name: r.name.trim(),
        sets: r.sets.filter((s) => Number(s.reps) > 0).map((s) => ({ reps: Number(s.reps), weightKg: Number(s.weightKg) || 0 })),
      }))
      .filter((r) => r.sets.length),
  };
}

// ====================================================================== Fortschritt auf der Trainingsseite

/** Abschnitt „Kraft-Fortschritt“; selected = Schlüssel der gezeigten Übung. */
function strengthView(overview, selected) {
  const ex = overview.exercises.find((e) => exerciseKey(e.name) === selected) ?? overview.exercises[0];
  const usesWeight = ex.best.e1rmKg > 0;
  const select = html`<select class="select" style="width:auto;min-height:32px" data-strength-select aria-label="Übung wählen">
    ${overview.exercises.map((e) => html`<option value="${exerciseKey(e.name)}" ${e === ex ? 'selected' : ''}>${e.name}</option>`)}</select>`;
  return html`
    <div class="grid grid-3" style="align-items:start">
      <div class="span-2">${chartCard({
        id: 'strength-chart',
        title: ex.name,
        sub: usesWeight
          ? `Geschätztes Maximalgewicht für 1 Wiederholung (Epley, Sätze bis ${overview.e1rmMaxReps} Wdh.)`
          : 'Wiederholungen je Training (mit Körpergewicht)',
        height: 'md',
        actions: select,
        table: {
          head: ['Datum', 'Sätze', 'Schwerster Satz', usesWeight ? '1RM (geschätzt)' : 'Wiederholungen', 'Volumen'],
          rows: [...ex.history].reverse().map((h) => [dateMedium(h.date), String(h.sets), h.topWeightKg > 0 ? kg(h.topWeightKg) : 'Körpergewicht',
            usesWeight ? kg(h.e1rmKg) : String(h.reps), h.volumeKg > 0 ? `${num(h.volumeKg)} kg` : '–']),
        },
      })}</div>
      <section class="card stack" style="gap:14px">
        <div><div class="stat-label">Letztes Training</div><div class="strong">${dateMedium(ex.lastDate)}</div><div class="small muted">${setsText(ex.lastSets)}</div></div>
        ${usesWeight ? html`<div><div class="stat-label">Bestwert (1RM geschätzt)</div><div class="stat-value">${num(ex.best.e1rmKg, 1)}<span class="unit">kg</span></div>
          <div class="tiny muted">am ${dateMedium(ex.best.date)}</div></div>` : ''}
        ${ex.heaviest.weightKg > 0 ? html`<div><div class="stat-label">Schwerster Satz</div><div class="strong">${ex.heaviest.reps} × ${kg(ex.heaviest.weightKg)}</div>
          <div class="tiny muted">am ${dateMedium(ex.heaviest.date)}</div></div>` : ''}
        <div class="tiny muted">${ex.sessions} ${ex.sessions === 1 ? 'Training' : 'Trainings'} in den letzten 12 Monaten</div>
        <button type="button" class="btn btn-sm" data-action="strength">${icon('dumbbell', 'icon icon-sm')} Krafttraining eintragen</button>
      </section>
    </div>`;
}

/** Zeichnet den Abschnitt in box (leer, wenn es noch keine Übungen gibt) und verbindet die Auswahl. */
export function mountStrengthSection(box, overview) {
  if (!overview?.exercises?.length) {
    render(box, '');
    return;
  }
  let selected = exerciseKey(overview.exercises[0].name);
  const draw = () => {
    destroyCharts(box);
    render(box, strengthView(overview, selected));
    const ex = overview.exercises.find((e) => exerciseKey(e.name) === selected);
    const usesWeight = ex.best.e1rmKg > 0;
    const t = tokens();
    lineChart($('#strength-chart', box), {
      labels: ex.history.map((h) => dateShort(h.date)),
      series: [{ label: usesWeight ? '1RM geschätzt' : 'Wiederholungen', data: ex.history.map((h) => (usesWeight ? h.e1rmKg || null : h.reps)), color: t.color('--chart-brand') }],
      unit: usesWeight ? 'kg' : 'Wdh.',
      decimals: usesWeight ? 1 : 0,
    });
  };
  box.onchange = (e) => {
    if (!e.target.matches('[data-strength-select]')) return;
    selected = e.target.value;
    draw();
  };
  draw();
}
