/**
 * Krafttraining – kleine Helfer für Anzeige und Laden (im Haupt-Bundle).
 * Eingabe und Fortschrittsdiagramm liegen in strength.js und werden erst bei Bedarf geladen.
 */
import { html } from '../lib/dom.js';
import { get } from '../lib/api.js';
import { num } from '../lib/format.js';

export const exerciseKey = (name) => String(name ?? '').trim().toLowerCase().replace(/\s+/g, ' ');

/** Fortschritt und Vorgaben laden (Fehler → leere Übersicht, die Eingabe funktioniert trotzdem). */
export function loadStrength() {
  return get('/training/strength').catch(() => ({ exercises: [], suggestions: [] }));
}

export const kg = (v) => `${num(v, v % 1 ? 1 : 0)} kg`;

/** Sätze kurz: „3 × 8 × 60 kg“ oder „8 × 60 kg, 8 × 60 kg, 6 × 60 kg“; ohne Gewicht „3 × 10 Wdh.“. */
export function setsText(sets = []) {
  if (!sets.length) return '';
  const one = (s) => (s.weightKg > 0 ? `${s.reps} × ${kg(s.weightKg)}` : `${s.reps} Wdh.`);
  const uniform = sets.every((s) => s.reps === sets[0].reps && s.weightKg === sets[0].weightKg);
  if (uniform && sets.length > 1) return `${sets.length} × ${one(sets[0])}`;
  return sets.map(one).join(', ');
}

/** Übungen, Sätze und Volumen (Wiederholungen × Gewicht) eines Trainings. */
export function exercisesSummary(exercises = []) {
  const sets = exercises.reduce((n, e) => n + e.sets.length, 0);
  const volume = exercises.reduce((v, e) => v + e.sets.reduce((s, x) => s + x.reps * x.weightKg, 0), 0);
  const parts = [`${exercises.length} ${exercises.length === 1 ? 'Übung' : 'Übungen'}`, `${sets} Sätze`];
  if (volume > 0) parts.push(`${num(Math.round(volume))} kg Volumen`);
  return parts.join(' · ');
}

/** Liste der Übungen zum Ansehen (Detail einer erledigten Einheit). */
export function exercisesList(exercises = []) {
  return html`<ul class="ex-list">${exercises.map((e) => html`<li><span class="strong">${e.name}</span><span class="muted tabular">${setsText(e.sets)}</span></li>`)}</ul>`;
}
