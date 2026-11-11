/**
 * Datumsfunktionen, die Frontend und Backend gemeinsam nutzen.
 *
 * Kalendertage werden überall als Text im Format "YYYY-MM-DD" gespeichert.
 * Gerechnet wird intern in UTC, damit Sommer-/Winterzeit keine Tage verschiebt.
 */

const pad = (n) => String(n).padStart(2, '0');

/** Heutiges Datum in der lokalen Zeitzone als "YYYY-MM-DD". */
export function todayISO(now = new Date()) {
  return `${now.getFullYear()}-${pad(now.getMonth() + 1)}-${pad(now.getDate())}`;
}

export function isISODate(value) {
  if (typeof value !== 'string' || !/^\d{4}-\d{2}-\d{2}$/.test(value)) return false;
  const d = new Date(`${value}T00:00:00Z`);
  return !Number.isNaN(d.getTime()) && d.toISOString().slice(0, 10) === value;
}

function toUTCDate(iso) {
  return new Date(`${iso}T00:00:00Z`);
}

export function addDays(iso, days) {
  const d = toUTCDate(iso);
  d.setUTCDate(d.getUTCDate() + days);
  return d.toISOString().slice(0, 10);
}

/** Anzahl Tage von a nach b (b - a). */
export function diffDays(a, b) {
  return Math.round((toUTCDate(b) - toUTCDate(a)) / 86400000);
}

/** Wochentag mit Montag = 0 … Sonntag = 6. */
export function weekdayIndex(iso) {
  return (toUTCDate(iso).getUTCDay() + 6) % 7;
}

/** Montag der Woche, in der das Datum liegt. */
export function startOfWeek(iso) {
  return addDays(iso, -weekdayIndex(iso));
}

export function startOfMonth(iso) {
  return `${iso.slice(0, 7)}-01`;
}

export function daysInMonth(iso) {
  const [y, m] = iso.split('-').map(Number);
  return new Date(Date.UTC(y, m, 0)).getUTCDate();
}

export function addMonths(iso, months) {
  const [y, m] = iso.split('-').map(Number);
  const d = new Date(Date.UTC(y, m - 1 + months, 1));
  return d.toISOString().slice(0, 10);
}

/** Liste aller Tage von "from" bis einschließlich "to". */
export function dateRange(from, to) {
  const out = [];
  for (let d = from; d <= to; d = addDays(d, 1)) out.push(d);
  return out;
}

/** Alter in vollen Jahren an einem bestimmten Tag. */
export function ageOn(birthDate, onDate = todayISO()) {
  const [by, bm, bd] = birthDate.split('-').map(Number);
  const [y, m, d] = onDate.split('-').map(Number);
  let age = y - by;
  if (m < bm || (m === bm && d < bd)) age -= 1;
  return age;
}
