/**
 * Wetter an Trainingseinheiten (klein, im Haupt-Bundle): Ort drinnen/draußen, Wettersymbol und kurze Texte.
 * Die große Wetteransicht des Plans liegt in pages/training-weather.js und wird erst bei Bedarf geladen.
 */
import { html } from '../lib/dom.js';
import { icon } from './icons.js';

/** Sportarten, die draußen stattfinden können (wie PlanWeatherService.OUTDOOR_SPORTS). */
export const OUTDOOR_SPORTS = ['run', 'bike', 'walk', 'brick'];

const INDOOR = { run: 'Laufband', bike: 'Rolle oder Spinning', walk: 'Laufband mit Steigung', brick: 'Rolle und Laufband' };
export const indoorLabel = (sport) => INDOOR[sport] ?? 'drinnen';

export const WEATHER_STATUS = {
  good: { level: 'good', label: 'Gutes Wetter für draußen' },
  fair: { level: 'warning', label: 'Draußen machbar' },
  bad: { level: 'critical', label: 'Schlechtes Wetter für draußen' },
};

/** „15° / 7° · 2 mm (60 %) · Böen 40 km/h“ */
export function weatherFacts(w) {
  return [
    w.tMax != null ? `${w.tMax}° / ${w.tMin ?? '–'}°` : null,
    w.precipMm ? `${String(w.precipMm).replace('.', ',')} mm${w.precipProb != null ? ` (${w.precipProb} %)` : ''}` : null,
    w.gustKmh >= 30 ? `Böen ${w.gustKmh} km/h` : null,
  ].filter(Boolean).join(' · ');
}

/** Kleines Symbol für Karten im Plan: drinnen (Haus) oder Wetter des Tages (rot umrandet bei schlechtem Wetter). */
export function sessionWeatherMark(s) {
  if (s.place === 'indoor') {
    return html`<span class="wx-mark indoor" title="Drinnen: ${indoorLabel(s.sport)}${s.weatherNote ? ` – ${s.weatherNote}` : ''}">${icon('home', 'icon icon-xs')}</span>`;
  }
  if (!s.weather || s.status !== 'planned') return '';
  const st = WEATHER_STATUS[s.weather.status];
  return html`<span class="wx-mark wx-${s.weather.status}" title="${s.weather.label} · ${weatherFacts(s.weather)}${st ? ` – ${st.label}` : ''}">${icon(s.weather.icon, 'icon icon-xs')}</span>`;
}
