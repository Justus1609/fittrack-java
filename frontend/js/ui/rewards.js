/**
 * Serien (Streaks) und freigeschaltete Avatar-Objekte.
 *
 * Der Stand kommt von GET /avatar. Das Backend prüft dabei, ob neue Objekte verdient sind, und nennt sie
 * genau einmal ("newlyUnlocked") – dann erscheint hier ein Hinweis. Nach jeder Änderung an Tagebuch oder
 * Training wird der Stand kurz darauf neu geladen, damit Serien und Hinweis ohne Seitenwechsel stimmen.
 */
import { html, render } from '../lib/dom.js';
import { get, onMutation } from '../lib/api.js';
import { state } from '../lib/state.js';
import { toast } from './feedback.js';
import { icon } from './icons.js';

const plural = (n, one, many) => `${n} ${n === 1 ? one : many}`;
export const daysText = (n) => plural(n, 'Tag', 'Tage');
export const weeksText = (n) => plural(n, 'Woche', 'Wochen');

/** Wofür es ein Objekt gibt, z. B. „7 Tage Ernährungstagebuch in Folge“. */
export function requirementText(item) {
  return item.track === 'nutrition'
    ? `${daysText(item.threshold)} Ernährungstagebuch in Folge`
    : `${weeksText(item.threshold)} Training in Folge`;
}

/** Das nächste Objekt einer Serie, das noch nicht freigeschaltet ist (oder null). */
export function nextItem(rewards, track) {
  return rewards.items.filter((i) => i.track === track && !i.unlocked).sort((a, b) => a.threshold - b.threshold)[0] ?? null;
}

/** Zwei kleine Zähler: Tage Ernährung und Wochen Training in Folge. */
export function streakChips(rewards) {
  if (!rewards) return '';
  const n = rewards.streaks.nutrition;
  const t = rewards.streaks.training;
  return html`
    <span class="streak ${n.current ? 'on' : ''}" title="Ernährungstagebuch: ${daysText(n.current)} in Folge">
      ${icon('utensils', 'icon icon-sm')}<span class="tabular">${n.current}</span><span class="visually-hidden"> Tage Ernährungstagebuch in Folge</span></span>
    <span class="streak ${t.current ? 'on' : ''}" title="Training: ${weeksText(t.current)} in Folge">
      ${icon('dumbbell', 'icon icon-sm')}<span class="tabular">${t.current}</span><span class="visually-hidden"> Wochen Training in Folge</span></span>`;
}

/** Füllt alle Platzhalter <span data-streaks> auf der Seite mit dem aktuellen Stand. */
export function paintStreaks() {
  for (const el of document.querySelectorAll('[data-streaks]')) render(el, streakChips(state.rewards));
}

function announce(items) {
  if (!items.length) return;
  const names = items.map((i) => i.label).join(', ');
  toast(items.length === 1
    ? `Neu freigeschaltet: ${names}. Du findest das Objekt im Profil bei deinem Avatar.`
    : `${items.length} neue Objekte freigeschaltet: ${names}. Du findest sie im Profil bei deinem Avatar.`, 'success');
}

/** Lädt Serien und Objekte neu, meldet neue Objekte und aktualisiert die Zähler auf der Seite. */
export async function loadRewards() {
  const data = await get('/avatar');
  state.rewards = data;
  announce(data.newlyUnlocked);
  paintStreaks();
  return data;
}

// Tagebuch, Trainings und Importe verändern die Serien: kurz danach neu laden (mehrere Änderungen zusammengefasst)
let timer;
onMutation((path) => {
  if (!state.user || !/^\/(nutrition|training|health|profile\/demo-data)/.test(path)) return;
  clearTimeout(timer);
  timer = setTimeout(() => {
    if (state.user) loadRewards().catch(() => { /* beim nächsten Seitenaufruf wieder */ });
  }, 700);
});
