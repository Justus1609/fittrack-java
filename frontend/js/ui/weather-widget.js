/**
 * Wetter-Widget oben in der App: Symbol und Gradzahl für den eigenen Ort. Ein Klick öffnet die Vorhersage
 * (jetzt, die nächsten Stunden, sieben Tage). Der Ort ist derselbe wie für die Trainingsplanung.
 *
 * Bewegung: Das Panel wächst aus dem Knopf (transform-origin oben rechts) und geht denselben Weg zurück;
 * bei „Bewegung reduzieren“ blendet es nur über (Variablen in style.css).
 */
import { $, debounce, html, render } from '../lib/dom.js';
import { get, put, query } from '../lib/api.js';
import { relativeDay, weekdayShort } from '../lib/format.js';
import { icon } from './icons.js';
import { toastError } from './feedback.js';

const REFRESH_MS = 15 * 60 * 1000;
const STATUS_TEXT = { good: 'Gut für draußen', fair: 'Draußen machbar', bad: 'Eher drinnen' };

let data = null;
let loadedAt = 0;
let timer = null;
let current = null; // eingehängtes Widget (der App-Rahmen kann neu gezeichnet werden)
let globalListeners = false;

const dayLabel = (iso) => {
  const rel = relativeDay(iso);
  return rel === 'Heute' || rel === 'Morgen' ? rel : weekdayShort(iso);
};

function button() {
  if (!data?.location) {
    return html`<button type="button" class="wxw-button" data-wx-toggle aria-expanded="false" aria-controls="wx-panel" aria-label="Wetter: Ort festlegen">
      ${icon('map-pin', 'icon icon-sm')}<span class="wxw-place">Wetter</span></button>`;
  }
  const c = data.current;
  return html`<button type="button" class="wxw-button" data-wx-toggle aria-expanded="false" aria-controls="wx-panel"
    aria-label="Wetter in ${data.location.name}: ${c.temp} Grad, ${c.label}. Vorhersage öffnen">
    ${icon(c.icon, 'icon icon-sm')}<span class="wxw-temp">${c.temp}°</span><span class="wxw-place">${data.location.name}</span></button>`;
}

/** Temperaturspanne eines Tages auf der gemeinsamen Skala der Woche. */
function rangeBar(d, lo, hi) {
  const span = Math.max(1, hi - lo);
  const left = ((d.tMin - lo) / span) * 100;
  const width = Math.max(4, ((d.tMax - d.tMin) / span) * 100);
  return html`<span class="wxw-range" aria-hidden="true"><span style="left:${left}%;width:${width}%"></span></span>`;
}

function forecastPanel() {
  const c = data.current;
  const days = data.days.filter((d) => d.tMin != null && d.tMax != null);
  const lo = Math.min(...days.map((d) => d.tMin));
  const hi = Math.max(...days.map((d) => d.tMax));
  return html`
    <div class="wxw-head">
      <div><div class="strong">${data.location.name}</div><div class="tiny muted">Vorhersage für deinen Trainingsort</div></div>
      <button type="button" class="btn btn-ghost btn-sm" data-wx-place>Ort ändern</button>
    </div>
    <div class="wxw-now">
      <span class="wxw-now-icon">${icon(c.icon)}</span>
      <div><div class="wxw-now-temp tabular">${c.temp}°</div>
        <div class="small muted">${c.label}${c.feelsLike != null ? ` · gefühlt ${c.feelsLike}°` : ''}${c.windKmh != null ? ` · Wind ${c.windKmh} km/h` : ''}</div></div>
    </div>
    ${data.hours.length ? html`<ol class="wxw-hours" aria-label="Die nächsten Stunden">${data.hours.map((h) => html`<li>
      <span class="tiny muted tabular">${h.time}</span>${icon(h.icon, 'icon icon-sm')}<span class="small tabular">${h.temp}°</span>
      <span class="tiny muted tabular">${h.precipProb >= 30 ? `${h.precipProb} %` : ''}</span></li>`)}</ol>` : ''}
    <ul class="wxw-days" aria-label="Die nächsten sieben Tage">${days.map((d) => html`<li>
      <span class="small">${dayLabel(d.date)}</span>
      <span class="wxw-day-icon" title="${d.label}">${icon(d.icon, 'icon icon-sm')}</span>
      <span class="tiny muted tabular wxw-rain">${d.precipProb >= 30 ? `${d.precipProb} %` : ''}</span>
      <span class="small muted tabular wxw-min">${d.tMin}°</span>
      ${rangeBar(d, lo, hi)}
      <span class="small tabular">${d.tMax}°</span>
      <span class="wxw-dot wxw-${d.status}" role="img" aria-label="Laufen draußen: ${STATUS_TEXT[d.status] ?? ''}"
        title="${STATUS_TEXT[d.status] ?? ''}${d.reasons?.length ? ` – ${d.reasons.join(', ')}` : ''}"></span>
    </li>`)}</ul>
    <div class="row-between tiny muted wxw-legend"><span class="row wrap" style="gap:6px">Laufen draußen:
      <span class="wxw-dot wxw-good"></span>gut <span class="wxw-dot wxw-fair"></span>machbar <span class="wxw-dot wxw-bad"></span>eher drinnen</span>
      <span>Open-Meteo.com</span></div>`;
}

function placePanel(message) {
  return html`
    <div class="wxw-head"><div><div class="strong">${data?.location ? 'Ort ändern' : 'Wetter für deinen Ort'}</div>
      <div class="tiny muted">${message ?? 'Gilt auch für die Wetterprüfung deiner Trainingspläne'}</div></div>
      ${data?.location ? html`<button type="button" class="btn btn-ghost btn-sm" data-wx-back>Zurück</button>` : ''}</div>
    <div class="search-wrap">${icon('search')}<input class="input input-search" type="search" data-wx-search placeholder="Stadt oder Ort" aria-label="Ort suchen" autocomplete="off"></div>
    <ul class="wxw-places" data-wx-results></ul>
    <p class="tiny muted">An den Wetterdienst gehen nur gerundete Koordinaten, nie dein Name.</p>`;
}

/** Lädt die Wetterdaten; bei Fehlern bleibt das Widget still (die App funktioniert auch ohne Wetter). */
async function load(root) {
  try {
    data = await get('/weather/now');
    loadedAt = Date.now();
  } catch {
    data = data ?? null;
  }
  if (!root.isConnected) return;
  if (!data || data.enabled === false) {
    render(root, '');
    return;
  }
  const open = root.dataset.open === 'true';
  render(root, html`${button()}<div class="wxw-panel" id="wx-panel" role="dialog" aria-label="Wettervorhersage" data-wx-panel></div>`);
  if (open) openPanel(root, false);
}

function openPanel(root, focus = true) {
  const panel = $('[data-wx-panel]', root);
  render(panel, data.location ? forecastPanel() : placePanel());
  root.dataset.open = 'true';
  $('[data-wx-toggle]', root).setAttribute('aria-expanded', 'true');
  if (focus) ($('[data-wx-search]', panel) ?? $('[data-wx-place]', panel) ?? panel).focus({ preventScroll: true });
  if (Date.now() - loadedAt > 5 * 60 * 1000) load(root);
}

function closePanel(root, returnFocus = true) {
  if (root.dataset.open !== 'true') return;
  root.dataset.open = 'false';
  const toggle = $('[data-wx-toggle]', root);
  toggle?.setAttribute('aria-expanded', 'false');
  if (returnFocus) toggle?.focus({ preventScroll: true });
}

function bindSearch(root, panel) {
  const input = $('[data-wx-search]', panel);
  input.dataset.bound = '1';
  const results = $('[data-wx-results]', panel);
  let places = [];
  input.addEventListener('input', debounce(async () => {
    const q = input.value.trim();
    if (q.length < 2) { render(results, ''); return; }
    try {
      places = (await get(`/weather/places${query({ q })}`)).places;
      render(results, places.length
        ? places.map((p, i) => html`<li><button type="button" data-wx-pick="${i}"><span class="strong">${p.name}</span>
            <span class="tiny muted">${[p.region, p.country].filter((x) => x && x !== p.name).join(', ')}</span></button></li>`)
        : html`<li class="small muted">Kein Ort gefunden.</li>`);
    } catch (err) { toastError(err); }
  }, 300));
  results.addEventListener('click', async (e) => {
    const pick = e.target.closest('[data-wx-pick]');
    if (!pick) return;
    const p = places[Number(pick.dataset.wxPick)];
    try {
      await put('/weather/location', { name: p.name, lat: p.lat, lon: p.lon });
      root.dataset.open = 'true';
      await load(root);
    } catch (err) { toastError(err); }
  });
}

/** Widget in root einhängen (einmal pro App-Rahmen). */
export function mountWeatherWidget(root) {
  root.dataset.open = 'false';
  load(root);
  clearInterval(timer);
  timer = setInterval(() => { if (root.isConnected && document.visibilityState === 'visible') load(root); }, REFRESH_MS);

  root.addEventListener('click', (e) => {
    if (e.target.closest('[data-wx-toggle]')) {
      if (root.dataset.open === 'true') closePanel(root);
      else openPanel(root);
      return;
    }
    const panel = $('[data-wx-panel]', root);
    if (e.target.closest('[data-wx-place]')) {
      render(panel, placePanel());
      bindSearch(root, panel);
      $('[data-wx-search]', panel).focus();
      return;
    }
    if (e.target.closest('[data-wx-back]')) render(panel, forecastPanel());
  });
  // Erstes Öffnen ohne Ort: Suche anbinden
  root.addEventListener('focusin', (e) => {
    const input = e.target.closest('[data-wx-search]');
    if (input && !input.dataset.bound) {
      input.dataset.bound = '1';
      bindSearch(root, $('[data-wx-panel]', root));
    }
  });
  current = root;
  if (globalListeners) return;
  globalListeners = true;
  document.addEventListener('click', (e) => {
    if (current?.isConnected && current.dataset.open === 'true' && !current.contains(e.target)) closePanel(current, false);
  });
  document.addEventListener('keydown', (e) => {
    if (e.key === 'Escape' && current?.isConnected && current.dataset.open === 'true') closePanel(current);
  });
  window.addEventListener('fittrack:weather-location', () => { if (current?.isConnected) load(current); });
}
