/**
 * Wetter in der Trainingsplanung (wird erst bei Bedarf geladen):
 * Ort wählen (Suche oder eigener Standort), Wetterkarte des Plans (16 Tage), Wetter je Tag und
 * Erfahrungswerte für Wochen nach der Vorhersage. Daten: Open-Meteo.com (CC BY 4.0).
 */
import { $, debounce, html, render } from '../lib/dom.js';
import { del, get, put } from '../lib/api.js';
import { dateShort, weekdayShort } from '../lib/format.js';
import { status } from '../ui/components.js';
import { busy, openModal, toastError } from '../ui/feedback.js';
import { icon } from '../ui/icons.js';
import { WEATHER_STATUS, weatherFacts } from '../ui/weather.js';
import { addDays } from '../../shared/dates.js';
import { TRAINING_PLACES } from '../../shared/constants.js';

export const PLACE_HINTS = {
  both: 'Bei schlechtem Wetter wechseln Lauf- und Radeinheiten nach drinnen (Laufband, Rolle).',
  outdoor: 'Bei schlechtem Wetter verschiebt FitTrack Einheiten auf einen besseren freien Tag derselben Woche.',
  indoor: 'Ohne Wetter-Check. Läufe sind fürs Laufband gedacht, Radeinheiten für die Rolle.',
};

export const HORIZON_TEXT = 'Eine Vorhersage gibt es nur für 16 Tage. Deshalb passt FitTrack die nächsten 7 Tage automatisch an, '
  + 'Tag 8–16 siehst du als Tendenz, und für spätere Wochen zeigt FitTrack Erfahrungswerte der letzten drei Jahre. '
  + 'Geprüft wird alle 3 Stunden, die Tage rücken also laufend nach.';

const ATTRIBUTION = html`<a href="https://open-meteo.com/" target="_blank" rel="noopener">Open-Meteo.com</a> (CC BY 4.0)`;

// ------------------------------------------------------------------ Ort wählen

/**
 * Ortsauswahl: zeigt den gespeicherten Ort oder eine Suche. Der Ort wird sofort im Profil gespeichert
 * (verschlüsselt); onChange bekommt ihn (oder null).
 */
export async function mountLocationField(box, { onChange } = {}) {
  let info;
  try {
    info = await get('/weather/location');
  } catch (err) {
    render(box, status('warning', err.message));
    return;
  }
  if (!info.enabled) {
    render(box, status('warning', 'Die Wetterabfrage ist auf diesem Server ausgeschaltet. Der Plan entsteht ohne Wetter-Check.'));
    return;
  }
  let location = info.location;

  function showChosen() {
    render(box, html`<div class="wx-place">
      <span class="row">${icon('map-pin', 'icon icon-sm')}<strong>${location.name}</strong></span>
      <button type="button" class="btn btn-sm btn-ghost" data-loc="change">Ändern</button></div>`);
  }

  function showSearch() {
    const geo = 'geolocation' in navigator && window.isSecureContext;
    render(box, html`<div class="stack" style="gap:8px">
      <label for="wx-q" class="label">Dein Trainingsort</label>
      <div class="row wrap">
        <input class="input grow" id="wx-q" placeholder="Stadt oder Ort, z. B. Leipzig" autocomplete="off" maxlength="80">
        ${geo ? html`<button type="button" class="btn" data-loc="geo">${icon('map-pin', 'icon icon-sm')} Mein Standort</button>` : ''}
        ${location ? html`<button type="button" class="btn btn-ghost" data-loc="cancel">Abbrechen</button>` : ''}
      </div>
      <ul class="food-results" data-results></ul>
      <span class="hint">An den Wetterdienst gehen nur auf rund 10 km gerundete Koordinaten, kein Name und kein Konto.</span>
    </div>`);
    const input = $('#wx-q', box);
    const results = $('[data-results]', box);
    let places = [];
    const search = debounce(async () => {
      const q = input.value.trim();
      if (q.length < 2) { render(results, ''); return; }
      try {
        places = (await get(`/weather/places?q=${encodeURIComponent(q)}`)).places;
        render(results, places.length ? places.map((p, i) => html`<li><button type="button" data-place="${i}">
          <span>${icon('map-pin', 'icon icon-sm')} ${p.label}</span></button></li>`) : html`<li class="small muted" style="padding:8px">Kein Ort gefunden.</li>`);
      } catch (err) { render(results, html`<li>${status('warning', err.message)}</li>`); }
    }, 300);
    input.addEventListener('input', search);
    results.addEventListener('click', (e) => {
      const pick = e.target.closest('[data-place]');
      if (pick) save(places[Number(pick.dataset.place)]);
    });
    input.focus();
  }

  async function save(place) {
    try {
      location = (await put('/weather/location', { name: place.name, lat: place.lat, lon: place.lon })).location;
      window.dispatchEvent(new CustomEvent('fittrack:weather-location'));
      onChange?.(location);
      showChosen();
    } catch (err) { toastError(err); }
  }

  box.addEventListener('click', async (e) => {
    const act = e.target.closest('[data-loc]')?.dataset.loc;
    if (act === 'change') showSearch();
    if (act === 'cancel') showChosen();
    if (act === 'geo') {
      const btn = e.target.closest('[data-loc]');
      await busy(btn, () => new Promise((resolve) => {
        navigator.geolocation.getCurrentPosition(
          (pos) => { save({ name: 'Mein Standort', lat: pos.coords.latitude, lon: pos.coords.longitude }).finally(resolve); },
          (err) => { toastError(new Error(err.code === 1 ? 'Standort nicht erlaubt. Such deinen Ort bitte über das Feld.' : 'Standort nicht verfügbar.')); resolve(); },
          { enableHighAccuracy: false, timeout: 10000, maximumAge: 3600000 },
        );
      }));
    }
  });

  if (location) showChosen(); else showSearch();
  onChange?.(location);
}

/** Dialog „Ort ändern“ auf der Planseite. onSaved läuft beim Schließen, wenn sich der Ort geändert hat. */
export function openLocationModal({ onSaved } = {}) {
  let changed = false;
  let initial = true;
  const modal = openModal({
    title: 'Trainingsort für das Wetter',
    content: html`<div data-loc-box></div>
      <p class="small muted mt-12">${HORIZON_TEXT}</p>
      <div class="row-between mt-16"><button type="button" class="btn btn-ghost btn-sm btn-danger" data-loc-remove>Ort entfernen</button>
        <button type="button" class="btn btn-primary" data-close>Fertig</button></div>`,
    onClose: () => { if (changed) onSaved?.(); },
  });
  mountLocationField($('[data-loc-box]', modal.body), {
    onChange: () => { if (!initial) changed = true; initial = false; },
  });
  modal.body.addEventListener('click', async (e) => {
    if (!e.target.closest('[data-loc-remove]')) return;
    try {
      await del('/weather/location');
      window.dispatchEvent(new CustomEvent('fittrack:weather-location'));
      changed = true;
      modal.close();
    } catch (err) { toastError(err); }
  });
  return modal;
}

// ------------------------------------------------------------------ Wetter im Plan

const ago = (iso) => {
  const min = Math.round((Date.now() - new Date(iso).getTime()) / 60000);
  if (min < 2) return 'gerade eben';
  if (min < 60) return `vor ${min} Min.`;
  const h = Math.round(min / 60);
  return h < 24 ? `vor ${h} Std.` : `am ${dateShort(iso.slice(0, 10))}`;
};

export const usesWeather = (plan) => ['outdoor', 'both'].includes(plan.params?.environment);

/** Wetter eines Tages aus der gespeicherten Vorhersage des Plans. */
export function dayWeather(plan, date) {
  return plan.weather?.days?.find((d) => d.date === date) ?? null;
}

/** Kleines Wetter im Tageskopf der Wochenansicht. */
export function dayHead(plan, date) {
  const w = usesWeather(plan) ? dayWeather(plan, date) : null;
  if (!w) return '';
  return html`<span class="wx-head wx-${w.status}" title="${w.label} · ${weatherFacts(w)}">${icon(w.icon, 'icon icon-xs')}${w.tMax}°</span>`;
}

/** Erfahrungswerte für eine Woche nach dem Ende der Vorhersage (oder ''). */
export function climateLine(plan, weekStart) {
  if (!usesWeather(plan)) return '';
  const last = plan.weather?.days?.at(-1)?.date;
  if (last && addDays(weekStart, 6) <= last) return '';
  const c = plan.weather?.climate?.find((x) => x.from === weekStart);
  if (!c) return '';
  const days = Math.round(c.outdoorShare * 7);
  const good = c.goodShare != null ? Math.min(days, Math.round(c.goodShare * 7)) : null;
  return html`<span class="small muted wx-climate" title="Aus dem Wetter dieser Kalenderwoche in den letzten drei Jahren. Nicht möglich: kräftiger Regen, Sturm, Gewitter, Glätte, strenger Frost oder Hitze.">${icon('cloud-sun', 'icon icon-sm')}
    Erfahrungsgemäß an ${days} von 7 Tagen draußen möglich${good != null && good < days ? `, an ${good} ohne Regen, Wind oder Frost` : ''} · Ø ${c.tMaxAvg} °C</span>`;
}

/** Wetterkarte des Plans: Ort, 16 Tage, letzte Anpassungen, Hinweise. */
export function weatherCard(plan, today) {
  if (!usesWeather(plan)) return '';
  const w = plan.weather ?? {};
  const env = TRAINING_PLACES[plan.params.environment];
  const head = html`<div class="card-header"><div><h3>${icon('cloud-sun', 'icon icon-sm')} Wetter${w.location ? ` in ${w.location}` : ''}</h3>
      <div class="sub">${env} · ${w.checkedAt ? `geprüft ${ago(w.checkedAt)}` : 'noch nicht geprüft'}</div></div>
    <div class="row">
      <button type="button" class="btn btn-sm" data-act="weather-refresh">${icon('refresh', 'icon icon-sm')} Jetzt prüfen</button>
      <button type="button" class="btn btn-sm btn-ghost" data-act="weather-place">${icon('map-pin', 'icon icon-sm')} Ort</button>
    </div></div>`;
  if (w.status !== 'ok') {
    const text = w.status === 'no-location' ? 'Lege deinen Trainingsort fest, dann prüft FitTrack das Wetter für diesen Plan.'
      : w.message ?? 'Das Wetter wurde noch nicht geprüft.';
    return html`<section class="card wx-card mt-16">${head}${status('warning', text)}
      ${w.status === 'no-location' ? html`<div class="mt-12"><button type="button" class="btn btn-primary btn-sm" data-act="weather-place">${icon('map-pin', 'icon icon-sm')} Ort festlegen</button></div>` : ''}</section>`;
  }
  const log = (w.log ?? []).slice(0, 3);
  return html`<section class="card wx-card mt-16">${head}
    <div class="wx-strip" role="list">${w.days.map((d) => html`<div role="listitem" class="wx-day wx-${d.status} ${d.date <= w.adjustUntil ? 'adjust' : 'trend'} ${d.date === today ? 'today' : ''}"
        title="${d.label} · ${weatherFacts(d)}${d.reasons?.length ? ` · ${d.reasons.join(', ')}` : ''}">
      <span class="wd">${d.date === today ? 'Heute' : weekdayShort(d.date)}</span><span class="dd">${dateShort(d.date)}</span>
      ${icon(d.icon)}<span class="t">${d.tMax}°<span class="muted"> ${d.tMin}°</span></span>
      <span class="bar" aria-label="${WEATHER_STATUS[d.status]?.label ?? ''}"></span></div>`)}</div>
    <div class="row-between wrap mt-8">
      <div class="legend"><span><span class="key-rect wx-key-good"></span>Gut</span><span><span class="key-rect wx-key-fair"></span>Machbar</span><span><span class="key-rect wx-key-bad"></span>Schlecht für draußen</span></div>
      <span class="tiny muted">Bis ${weekdayShort(w.adjustUntil)} ${dateShort(w.adjustUntil)} passt FitTrack den Plan an, danach Tendenz.</span>
    </div>
    ${log.length ? html`<ul class="wx-log mt-12">${log.map((c) => html`<li>${icon(c.type === 'moved' ? 'calendar' : c.type === 'indoor' ? 'home' : 'sun', 'icon icon-sm')}
      <span><strong>${c.title}</strong>: ${c.type === 'moved' ? `wegen ${c.reason} von ${weekdayShort(c.from)} ${dateShort(c.from)} auf ${weekdayShort(c.to)} ${dateShort(c.to)} verschoben`
        : c.type === 'indoor' ? `${weekdayShort(c.from)} ${dateShort(c.from)} wegen ${c.reason} drinnen (${c.to})` : `${weekdayShort(c.from)} ${dateShort(c.from)} wieder draußen`}
      <span class="muted">· ${ago(c.at)}</span></span></li>`)}</ul>` : ''}
    ${w.climateHint ? html`<div class="notice notice-warning mt-12">${status('warning', 'Viele Wochen mit wechselhaftem Wetter')}<p class="small muted">${w.climateHint}</p></div>` : ''}
    <p class="tiny muted mt-8">${HORIZON_TEXT} Wetterdaten: ${ATTRIBUTION}</p>
  </section>`;
}

export { ATTRIBUTION };
