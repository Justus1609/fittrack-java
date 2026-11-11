/** Formatierung von Zahlen, Daten und Dauern (deutsch). */
import { diffDays, todayISO } from '../../shared/dates.js';

const numberFormats = new Map();
function nf(decimals) {
  if (!numberFormats.has(decimals)) {
    numberFormats.set(decimals, new Intl.NumberFormat('de-DE', { minimumFractionDigits: decimals, maximumFractionDigits: decimals }));
  }
  return numberFormats.get(decimals);
}

export const num = (value, decimals = 0) => (value == null || Number.isNaN(value) ? '–' : nf(decimals).format(value));

/** Mit Vorzeichen, echtes Minuszeichen (−) statt Bindestrich. */
export function signed(value, decimals = 0) {
  if (value == null) return '–';
  const s = nf(decimals).format(Math.abs(value));
  if (Math.round(value * 10 ** decimals) === 0) return s;
  return value > 0 ? `+${s}` : `−${s}`;
}

const asDate = (iso) => new Date(`${iso}T12:00:00`);
const fmt = (options) => new Intl.DateTimeFormat('de-DE', options);
const longFmt = fmt({ weekday: 'long', day: 'numeric', month: 'long' });
const mediumFmt = fmt({ day: 'numeric', month: 'short', year: 'numeric' });
const shortFmt = fmt({ day: '2-digit', month: '2-digit' });
const dayMonthFmt = fmt({ day: 'numeric', month: 'short' });
const monthFmt = fmt({ month: 'long', year: 'numeric' });
const weekdayFmt = fmt({ weekday: 'short' });

export const dateLong = (iso) => longFmt.format(asDate(iso));
export const dateMedium = (iso) => mediumFmt.format(asDate(iso));
export const dateShort = (iso) => shortFmt.format(asDate(iso));
export const dayMonth = (iso) => dayMonthFmt.format(asDate(iso));
export const monthYear = (iso) => monthFmt.format(asDate(iso));
export const weekdayShort = (iso) => weekdayFmt.format(asDate(iso)).replace('.', '');

export function relativeDay(iso, today = todayISO()) {
  const d = diffDays(today, iso);
  if (d === 0) return 'Heute';
  if (d === 1) return 'Morgen';
  if (d === -1) return 'Gestern';
  if (d > 1 && d < 7) return `In ${d} Tagen`;
  return dateLong(iso);
}

export function duration(minutes) {
  if (minutes == null) return '–';
  const m = Math.round(minutes);
  if (m < 60) return `${m} min`;
  const h = Math.floor(m / 60);
  const rest = m % 60;
  return rest ? `${h}:${String(rest).padStart(2, '0')} h` : `${h} h`;
}

export const km = (value) => (value ? `${num(value, value < 10 ? 1 : 1)} km` : '');

export function firstName(name = '') {
  return name.trim().split(/\s+/)[0] ?? '';
}

export function greeting(date = new Date()) {
  const h = date.getHours();
  if (h < 11) return 'Guten Morgen';
  if (h < 18) return 'Hallo';
  return 'Guten Abend';
}

export function initials(name = '') {
  return name.trim().split(/\s+/).slice(0, 2).map((p) => p[0]?.toUpperCase() ?? '').join('');
}
