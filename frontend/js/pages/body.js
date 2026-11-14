/**
 * Körperdaten: Messwerte mit Verlauf, Analysen (Energielevel mit Trainingsempfehlung,
 * Fitnessalter, BMI) und Apple-Health-Import.
 */
import { $, formValues, html, render } from '../lib/dom.js';
import { del, get, post, query } from '../lib/api.js';
import { dateMedium, dateShort, dayMonth, num, signed } from '../lib/format.js';
import { setQuery } from '../lib/router.js';
import { state as appState } from '../lib/state.js';
import { mountPage, pageHeader } from '../ui/layout.js';
import { destroyCharts, lineChart, tokens } from '../ui/charts.js';
import {
  bindChartTables, chartCard, emptyState, energyStatus, loadingBlock, meter, status,
} from '../ui/components.js';
import { busy, confirmDialog, openModal, showFormError, toast, toastError } from '../ui/feedback.js';
import { icon } from '../ui/icons.js';
import { parseHealthFile, uploadHealthData } from '../health/importer.js';
import { parseGpxFiles, routeSvg, uploadGpxWorkouts } from '../health/gpx.js';
import { bindExplain, explainButton } from '../ui/explain.js';
import { addDays, todayISO } from '../../shared/dates.js';
import { INTENSITIES, METRIC_TYPES, SPORTS } from '../../shared/constants.js';

const TABS = [
  { key: 'uebersicht', label: 'Übersicht' },
  { key: 'analysen', label: 'Analysen' },
  { key: 'import', label: 'Import' },
];
const RANGES = [30, 90, 365];
const METRIC_ICONS = {
  weight: 'scale', body_fat: 'activity', resting_hr: 'pulse', hrv: 'heart', vo2max: 'zap', sleep_hours: 'moon', steps: 'footprints', active_kcal: 'flame',
};

/** Ob ein steigender Wert gut ist (für die Farbe des Trends). null = neutral. */
const UP_IS_GOOD = { hrv: true, vo2max: true, sleep_hours: true, steps: true, active_kcal: true, resting_hr: false, body_fat: false, weight: null };

function trendClass(type, trend) {
  const upGood = UP_IS_GOOD[type];
  if (trend == null || trend === 0 || upGood == null) return '';
  return (trend > 0) === upGood ? 'good' : 'bad';
}

/** Dialog: Messwert manuell eintragen. */
function openMetricModal(type, onSaved) {
  const { dialog, close } = openModal({
    title: 'Wert eintragen',
    subtitle: 'Ein Wert pro Messgröße und Tag. Ein neuer Eintrag ersetzt den alten.',
    content: html`<form class="form" id="metric-form">
      <div class="form-row">
        <div class="field"><label for="m-type">Messgröße</label>
          <select class="select" id="m-type" name="type">${Object.entries(METRIC_TYPES).map(([k, d]) => html`<option value="${k}" ${k === type ? 'selected' : ''}>${d.label}${d.unit ? ` (${d.unit})` : ''}</option>`)}</select></div>
        <div class="field"><label for="m-date">Datum</label>
          <input class="input" id="m-date" name="date" type="date" value="${todayISO()}" max="${todayISO()}" required></div>
      </div>
      <div class="field"><label for="m-value">Wert</label>
        <input class="input" id="m-value" name="value" type="number" step="any" required inputmode="decimal">
        <span class="hint" data-range></span></div>
      <details class="small muted"><summary>Kein Messgerät für VO2max?</summary>
        <p class="mt-8">Cooper-Test: 12 Minuten so weit wie möglich laufen. VO2max ≈ (Meter − 504,9) ÷ 44,73. Ohne Wert schätzt FitTrack die VO2max aus deinem Ruhepuls.</p></details>
      <div data-error></div></form>`,
    actions: html`<button class="btn" type="button" data-close>Abbrechen</button><button class="btn btn-primary" type="submit" form="metric-form">Speichern</button>`,
  });
  const form = $('#metric-form', dialog);
  const updateHint = () => {
    const d = METRIC_TYPES[form.type.value];
    $('[data-range]', form).textContent = `Erlaubt: ${num(d.min)} bis ${num(d.max)} ${d.unit}`;
    form.value.min = d.min;
    form.value.max = d.max;
  };
  form.type.addEventListener('change', updateHint);
  updateHint();
  form.value.focus();
  form.addEventListener('submit', async (e) => {
    e.preventDefault();
    const v = formValues(form);
    await busy(dialog.querySelector('[form=metric-form]'), async () => {
      try {
        await post('/metrics', { type: v.type, date: v.date, value: Number(v.value) });
        toast('Wert gespeichert.', 'success');
        if (v.type === 'resting_hr') appState.zones = null; // Pulszonen neu berechnen
        close();
        onSaved(v.type);
      } catch (err) { showFormError($('[data-error]', form), err); }
    });
  });
}

export async function bodyPage({ query: q }) {
  let tab = TABS.some((t) => t.key === q.get('tab')) ? q.get('tab') : 'uebersicht';
  let metric = METRIC_TYPES[q.get('metric')] ? q.get('metric') : 'weight';
  let range = 90;
  const today = todayISO();

  const page = mountPage('body', html`
    ${pageHeader({
      title: 'Körperdaten',
      lead: 'Messwerte, Erholung und Fitness im Verlauf. Werte kommen aus deinen Einträgen oder aus Apple Health.',
      actions: html`<button type="button" class="btn btn-primary" data-add-metric>${icon('plus', 'icon icon-sm')} Wert eintragen</button>`,
    })}
    <nav class="tabs" role="tablist" aria-label="Bereiche">
      ${TABS.map((t) => html`<button type="button" role="tab" data-tab="${t.key}" aria-selected="${t.key === tab}">${t.label}</button>`)}
    </nav>
    <div data-content>${loadingBlock()}</div>`);
  const content = $('[data-content]', page);
  bindChartTables(page);
  bindExplain(page);

  // ------------------------------------------------------------ Übersicht
  async function renderOverview() {
    const [data, forecast] = await Promise.all([
      get(`/analytics/body${query({ date: today, days: range })}`),
      metric === 'weight' ? get(`/analytics/weight-forecast${query({ date: today })}`) : Promise.resolve(null),
    ]);
    const m = data.metrics[metric];
    const def = METRIC_TYPES[metric];
    render(content, html`
      <div class="metric-tiles">
        ${Object.entries(METRIC_TYPES).map(([type, d]) => {
          const mm = data.metrics[type];
          return html`<button type="button" class="metric-tile" data-metric="${type}" aria-pressed="${type === metric}">
            <span class="row stat-label" style="gap:6px">${icon(METRIC_ICONS[type], 'icon icon-sm')}${d.label}</span>
            <span class="stat-value">${mm.latest ? num(mm.latest.value, d.decimals) : '–'}<span class="unit">${mm.latest ? d.unit : ''}</span></span>
            <span class="delta ${trendClass(type, mm.trend)}">${mm.trend != null ? `${signed(mm.trend, d.decimals)} ${d.unit} / Woche` : mm.latest ? dateMedium(mm.latest.date) : 'keine Daten'}</span>
          </button>`;
        })}
      </div>

      <div class="row-between wrap mt-24" style="margin-bottom:12px">
        <h2>${def.label}</h2>
        <div class="segmented" role="group" aria-label="Zeitraum">
          ${RANGES.map((r) => html`<button type="button" data-range="${r}" aria-pressed="${r === range}">${r === 365 ? '1 Jahr' : `${r} Tage`}</button>`)}
        </div>
      </div>
      ${m.series.length ? html`
        <div class="grid grid-3">
          <div class="span-2">${chartCard({
            id: 'metric-chart',
            title: `${def.label} im Verlauf`,
            sub: `${m.series.length} Messungen${def.unit ? ` · ${def.unit}` : ''}`,
            height: 'lg',
            table: {
              head: ['Datum', def.label, 'Quelle'],
              rows: [...m.series].reverse().map((p) => [dateMedium(p.date), `${num(p.value, def.decimals)} ${def.unit}`, p.source === 'apple_health' ? 'Apple Health' : 'Manuell']),
            },
          })}</div>
          <section class="card">
            <div class="card-header"><div><h3>Kennzahlen</h3><div class="sub">Letzte ${range} Tage</div></div></div>
            <table class="table"><tbody>
              <tr><td class="muted">Aktuell</td><td class="num">${num(m.latest.value, def.decimals)} ${def.unit}</td></tr>
              <tr><td class="muted">Ø 7 Tage</td><td class="num">${m.average7 != null ? `${num(m.average7, def.decimals)} ${def.unit}` : '–'}</td></tr>
              <tr><td class="muted">Minimum</td><td class="num">${num(Math.min(...m.series.map((p) => p.value)), def.decimals)} ${def.unit}</td></tr>
              <tr><td class="muted">Maximum</td><td class="num">${num(Math.max(...m.series.map((p) => p.value)), def.decimals)} ${def.unit}</td></tr>
              <tr><td class="muted">Veränderung</td><td class="num">${signed(m.latest.value - m.series[0].value, def.decimals)} ${def.unit}</td></tr>
              ${metric === 'weight' ? html`<tr><td class="muted">BMI</td><td class="num">${num(data.bmi, 1)}</td></tr>` : ''}
              ${forecast?.available ? html`<tr><td class="muted">Trend (28 Tage)</td><td class="num">${signed(forecast.slopePerWeek, 1)} kg/Woche</td></tr>` : ''}
              ${forecast?.targetWeightKg ? html`<tr><td class="muted">Zielgewicht</td><td class="num">${num(forecast.targetWeightKg, 1)} kg</td></tr>` : ''}
            </tbody></table>
            ${forecast ? html`<div class="notice mt-12"><div class="row-between"><span class="strong small">Prognose</span>${explainButton('weight')}</div>
              <p class="small mt-4">${forecast.text}</p>
              ${forecast.status === 'no_target' ? html`<a class="btn btn-sm mt-8" href="#/profile">Zielgewicht festlegen</a>` : ''}</div>` : ''}
            <h3 class="small muted mt-16" style="margin-bottom:8px">Letzte Einträge</h3>
            <ul class="steps-list">${[...m.series].reverse().slice(0, 5).map((p) => html`<li style="align-items:center">
              <span>${dateShort(p.date)} · ${num(p.value, def.decimals)} ${def.unit} <span class="muted tiny">${p.source === 'apple_health' ? 'Health' : 'manuell'}</span></span>
              <button type="button" class="btn btn-ghost btn-icon btn-sm" data-delete-metric="${p.id}" aria-label="Wert vom ${dateShort(p.date)} löschen">${icon('trash', 'icon icon-sm')}</button></li>`)}</ul>
          </section>
        </div>`
        : html`<div class="card">${emptyState({
          iconName: METRIC_ICONS[metric],
          title: `Noch keine Werte für ${def.label}`,
          text: 'Trage einen Wert ein oder importiere deine Apple-Health-Daten.',
          action: html`<div class="row"><button type="button" class="btn btn-primary" data-add-metric>${icon('plus', 'icon icon-sm')} Wert eintragen</button>
            <button type="button" class="btn" data-tab="import">${icon('upload', 'icon icon-sm')} Importieren</button></div>`,
        })}</div>`}`);

    if (m.series.length) {
      const t = tokens();
      const series = [{ label: def.label, data: m.series.map((p) => p.value), color: t.color('--chart-brand'), fill: true }];
      // Gewicht: Trendlinie der letzten 28 Tage und Zielgewicht als gestrichelte Linien (F8)
      if (forecast?.available) {
        const trend = new Map(forecast.points.map((p) => [p.date, p.trend]));
        series.push({ label: 'Trend', data: m.series.map((p) => trend.get(p.date) ?? null), color: t.series(2), dash: true });
      }
      if (forecast?.targetWeightKg) series.push({ label: 'Ziel', data: m.series.map(() => forecast.targetWeightKg), color: t.muted, dash: true });
      lineChart($('#metric-chart', content), {
        labels: m.series.map((p) => dayMonth(p.date)),
        series,
        unit: def.unit,
        decimals: def.decimals,
        beginAtZero: ['steps', 'active_kcal', 'sleep_hours'].includes(metric),
      });
    }
  }

  // ------------------------------------------------------------ Analysen
  async function renderAnalytics() {
    const [energy, fitness, body, load, insights, zones] = await Promise.all([
      get(`/analytics/energy${query({ date: today, days: 14 })}`),
      get(`/analytics/fitness-age${query({ date: today })}`),
      get(`/analytics/body${query({ date: today, days: 30 })}`),
      get(`/analytics/load${query({ date: today, days: 42 })}`),
      get(`/analytics/insights${query({ date: today })}`),
      get(`/analytics/zones${query({ date: today })}`),
    ]);
    const loadLevel = { good: 'good', info: 'warning', warning: 'warning', critical: 'critical' }[load.status.level] ?? 'warning';
    const insightLevel = { good: 'good', info: 'neutral', warning: 'warning' };
    const e = energy.today;
    const level = energyStatus(e.current);
    const rec = e.recommendation;
    const bmiCat = body.bmi < 18.5 ? 'Untergewicht' : body.bmi < 25 ? 'Normalgewicht' : body.bmi < 30 ? 'Übergewicht' : 'Adipositas';

    render(content, html`
      <div class="grid grid-2">
        <section class="card span-2">
          <div class="card-header">
            <div><h2>Energielevel & Trainingsempfehlung</h2><div class="sub">Wie viel Trainingslast heute möglich ist (Prinzip „Body Battery“)</div></div>
            <div class="row">${status(level, e.label)}${explainButton('energy')}</div>
          </div>
          <div class="grid grid-3" style="align-items:start">
            <div class="stack">
              <div class="stat-hero">${e.current}<span class="unit">/100</span></div>
              ${meter(e.current, { level: level === 'good' ? '' : level, label: `Energielevel ${e.current} von 100` })}
              <p class="small muted">Morgens: ${e.morning}. ${e.advice}</p>
            </div>
            <div class="stack">
              <h3>${rec.label}</h3>
              <p class="small">${rec.summary}</p>
              <table class="table"><thead><tr><th>Intensität</th><th class="num">Heute möglich</th></tr></thead><tbody>
                ${['locker', 'mittel', 'hart'].map((k) => html`<tr><td>${INTENSITIES[k].label} <span class="muted tiny">${INTENSITIES[k].zone}</span></td>
                  <td class="num">${rec.minutes[k] ? `bis ${rec.minutes[k]} min` : html`<span class="muted">nicht empfohlen</span>`}</td></tr>`)}
              </tbody></table>
              <p class="tiny muted">Tagesbudget ${rec.budget} Belastungspunkte, davon ${rec.remaining} noch offen.</p>
            </div>
            <div class="stack">
              <h3>Abgleich mit deinem Plan</h3>
              ${e.planCheck.status === 'ok' ? status('good', 'Passt') : ''}
              ${e.planCheck.status === 'reduce' ? status('warning', 'Heute anpassen') : ''}
              <p class="small">${e.planCheck.text}</p>
              ${e.planCheck.sessions.map((s) => html`<div class="small muted">• ${s.title} · ${s.durationMin} min · ${INTENSITIES[s.intensity]?.label ?? ''}</div>`)}
            </div>
          </div>
        </section>

        <section class="card">
          <div class="card-header"><div><h3>Woraus sich der Wert ergibt</h3><div class="sub">Grundwert 20 Punkte, dazu Erholung minus Belastung</div></div></div>
          <div class="breakdown">
            ${e.components.map((c) => {
              const width = Math.min(100, (Math.abs(c.points) / 35) * 100);
              return html`<div class="breakdown-row">
                <span>${c.label}${c.hasData ? '' : html` <span class="tiny muted">(Standard)</span>`}</span>
                <span class="bipolar" aria-hidden="true"><span class="${c.points >= 0 ? 'pos' : 'neg'}" style="left:0;width:${width}%"></span></span>
                <span class="val">${signed(c.points)}</span></div>`;
            })}
          </div>
          <p class="tiny muted mt-12">Schlaf, HRV und Ruhepuls werden mit deinem persönlichen 28-Tage-Durchschnitt verglichen. Fehlt ein Wert, gilt ein neutraler Standardwert. ${e.dataPoints} von 3 Erholungswerten liegen heute vor.</p>
        </section>

        ${chartCard({
          id: 'energy-chart',
          title: 'Energielevel der letzten 14 Tage',
          sub: 'Wert am Ende des Tages',
          table: { head: ['Tag', 'Energielevel', 'Morgens'], rows: [...energy.history].reverse().map((h) => [dateMedium(h.date), h.value, h.morning]) },
        })}

        <section class="card">
          <div class="card-header"><div><h3>Fitnessalter</h3><div class="sub">Körperalter laut VO2max vs. tatsächliches Alter</div></div>${explainButton('fitness-age')}</div>
          ${fitness.available ? html`
            <div class="age-compare">
              <div><div class="stat-label">Fitnessalter</div><div class="stat-hero">${fitness.fitnessAge}</div></div>
              <div><div class="stat-label">Tatsächlich</div><div class="stat-value">${fitness.actualAge}</div></div>
            </div>
            <div class="mt-12">${fitness.difference === 0
              ? html`<span class="small">Genau wie dein tatsächliches Alter.</span>`
              : status(fitness.difference < 0 ? 'good' : 'warning', `${Math.abs(fitness.difference)} Jahre ${fitness.difference < 0 ? 'jünger' : 'älter'} als du bist`)}</div>
            <table class="table mt-12"><tbody>
              <tr><td class="muted">Deine VO2max</td><td class="num">${num(fitness.vo2max, 1)} ml/kg/min</td></tr>
              <tr><td class="muted">Durchschnitt deines Alters</td><td class="num">${num(fitness.referenceVo2max, 1)} ml/kg/min</td></tr>
              <tr><td class="muted">Einstufung</td><td class="num">${fitness.category}</td></tr>
              <tr><td class="muted">Quelle</td><td class="num">${fitness.source}, ${dateMedium(fitness.measuredOn)}</td></tr>
            </tbody></table>
            <p class="tiny muted mt-8">Fitnessalter = das Alter, in dem deine VO2max dem Durchschnitt entspricht. Referenz: FRIEND-Register (Kaminsky et al., 2015). Eine Schätzung, keine medizinische Diagnose.</p>`
            : emptyState({ iconName: 'heart', title: 'Noch nicht berechenbar', text: fitness.hint, action: html`<button type="button" class="btn btn-primary" data-add-metric="vo2max">${icon('plus', 'icon icon-sm')} VO2max eintragen</button>` })}
        </section>

        <section class="card">
          <div class="card-header"><div><h3>Body-Mass-Index</h3><div class="sub">Gewicht im Verhältnis zur Größe</div></div></div>
          <div class="stat-value">${num(body.bmi, 1)}</div>
          <div class="small muted mt-4">${bmiCat} (WHO) · ${num(body.weightKg, 1)} kg bei ${body.heightCm} cm</div>
          <p class="tiny muted mt-12">Der BMI unterscheidet nicht zwischen Muskeln und Fett. Bei viel Muskelmasse ist der Körperfettanteil aussagekräftiger.</p>
        </section>

        <section class="card span-2">
          <div class="card-header"><div><h2>Zusammenhänge in deinen Daten</h2><div class="sub">Automatisch gefunden in den letzten ${insights.days} Tagen – nur mit genug Datenpunkten</div></div>${icon('trending-up')}</div>
          ${insights.insights.length ? html`<div class="insights">${insights.insights.map((i) => html`
            <article class="insight status-${insightLevel[i.level] ?? 'neutral'}">
              <div class="row" style="gap:8px">${icon(i.icon in { moon: 1, pulse: 1, heart: 1, utensils: 1, calendar: 1, activity: 1 } ? i.icon : 'info', 'icon icon-sm')}<strong>${i.title}</strong></div>
              <p class="small">${i.text}</p>
              <span class="tiny muted">${i.dataPoints} Datenpunkte</span>
            </article>`)}</div>`
            : html`<p class="small muted">${insights.hint}</p>`}
        </section>

        <div class="span-2">${chartCard({
          id: 'load-chart',
          title: 'Trainingslast: akut zu chronisch',
          sub: 'Ø Belastungspunkte pro Tag – letzte 7 Tage gegen letzte 28 Tage',
          height: 'md',
          actions: html`${status(loadLevel, load.ratio != null ? `${num(load.ratio, 2)} · ${load.status.label}` : load.status.label)}${explainButton('load')}`,
          legendItems: [{ label: 'Akut (7 Tage)', color: 'var(--series-1)', shape: 'line' }, { label: 'Chronisch (28 Tage)', color: 'var(--series-2)', shape: 'line' }],
          table: { head: ['Tag', 'Akut', 'Chronisch', 'Verhältnis'], rows: [...load.series].reverse().map((p) => [dateMedium(p.date), num(p.acute, 1), num(p.chronic, 1), p.ratio != null ? num(p.ratio, 2) : '–']) },
        })}
        <p class="small muted mt-8">${load.status.text}</p></div>

        <section class="card span-2">
          <div class="card-header"><div><h3>Deine Pulszonen</h3><div class="sub">${zones.method === 'karvonen' ? `Karvonen mit Ruhepuls ${zones.restingHr} bpm` : 'Anteil der maximalen Herzfrequenz (kein Ruhepuls)'} · HFmax ${zones.hrMax} bpm</div></div>${explainButton('zones')}</div>
          <table class="table"><thead><tr><th>Zone</th><th>Bereich</th><th class="num">Puls</th></tr></thead><tbody>
            ${zones.zones.map((z) => html`<tr><td><strong>${z.zone}</strong></td><td>${z.name}</td><td class="num tabular">${z.from}–${z.to} bpm</td></tr>`)}
          </tbody></table>
          <p class="tiny muted mt-8">Die Zonen stehen auch an jeder Einheit deines Trainingsplans. HFmax ist eine Schätzung nach Alter (${zones.age} Jahre); ein Leistungstest ist genauer.</p>
        </section>


      </div>`);

    const tk = tokens();
    if (load.series.length) {
      lineChart($('#load-chart', content), {
        labels: load.series.map((p) => dayMonth(p.date)),
        series: [
          { label: 'Akut', data: load.series.map((p) => p.acute), color: tk.series(1), fill: false },
          { label: 'Chronisch', data: load.series.map((p) => p.chronic), color: tk.series(2), fill: false },
        ],
        unit: 'Punkte',
        decimals: 1,
        beginAtZero: true,
      });
    }
    lineChart($('#energy-chart', content), {
      labels: energy.history.map((h) => dayMonth(h.date)),
      series: [{ label: 'Energielevel', data: energy.history.map((h) => h.value), color: tokens().color('--chart-brand') }],
      suggestedMin: 0,
      suggestedMax: 100,
    });
  }

  // ------------------------------------------------------------ Import
  function renderImport() {
    render(content, html`
      <div class="grid grid-2" style="align-items:start">
        <section class="card">
          <div class="card-header"><div><h2>Apple Health importieren</h2><div class="sub">Apple bietet keine Web-Schnittstelle. Der Weg führt über den Export der Health-App.</div></div></div>
          <ol class="howto">
            <li><span>Öffne auf dem iPhone die App <strong>Health</strong> und tippe oben rechts auf dein Profilbild.</span></li>
            <li><span>Ganz unten: <strong>Alle Gesundheitsdaten exportieren</strong>. Das kann einige Minuten dauern.</span></li>
            <li><span>Schicke die Datei <strong>export.zip</strong> an deinen Computer (z. B. AirDrop) und wähle sie hier aus.</span></li>
          </ol>
          <p class="small muted mt-16">Die Datei wird direkt in deinem Browser ausgewertet. An den Server gehen nur Tageswerte (z. B. Schritte pro Tag), nicht die Rohdaten. Doppelte Importe sind kein Problem: Werte werden pro Tag ersetzt, Trainings erkannt. Manuell eingetragene Werte bleiben erhalten.</p>
          <p class="small muted mt-8">Keine Apple Watch zur Hand? <code>npm run sample:health</code> erzeugt eine Beispieldatei im Ordner <code>beispieldaten</code>.</p>
        </section>
        <section class="card span-2" data-gpx>
          <div class="card-header"><div><h2>GPX von Sportuhren</h2><div class="sub">Garmin, Polar, Suunto, Coros oder Strava: Aktivität als GPX exportieren und hier ablegen</div></div>${icon('footprints')}</div>
          <div class="grid grid-2" style="align-items:start">
            <label class="dropzone" data-gpx-drop>
              ${icon('upload')}
              <strong>.gpx-Dateien hierher ziehen</strong>
              <span class="small">oder klicken (mehrere Dateien möglich)</span>
              <input type="file" accept=".gpx,application/gpx+xml" multiple class="visually-hidden" data-gpx-file>
            </label>
            <div class="small muted">Distanz, Dauer, Ø-Puls und Höhenmeter werden im Browser berechnet. FitTrack legt daraus ein Training an und hakt eine passende Plan-Einheit am selben Tag automatisch ab. Doppelte Dateien werden erkannt.</div>
          </div>
          <div data-gpx-state class="mt-16"></div>
        </section>
        <section class="card" data-import>
          <div class="field" style="margin-bottom:14px">
            <label for="imp-range">Zeitraum</label>
            <select class="select" id="imp-range" name="since">
              <option value="365">Letzte 12 Monate</option>
              <option value="730">Letzte 2 Jahre</option>
              <option value="all">Alles</option>
            </select>
          </div>
          <label class="dropzone" data-dropzone>
            ${icon('upload')}
            <strong>export.zip hierher ziehen</strong>
            <span class="small">oder klicken, um die Datei auszuwählen (.zip oder .xml)</span>
            <input type="file" accept=".zip,.xml,application/zip,text/xml" class="visually-hidden" data-file>
          </label>
          <div data-import-state class="mt-16"></div>
        </section>
      </div>`);

    // ---------------------------------------------------------- GPX (F16)
    const gpxState = $('[data-gpx-state]', content);
    const gpxDrop = $('[data-gpx-drop]', content);
    let gpxResults = null;
    const handleGpx = async (files) => {
      if (!files?.length) return;
      gpxDrop.classList.add('is-loading');
      try {
        const { results, errors } = await parseGpxFiles(files);
        gpxResults = results;
        render(gpxState, html`
          ${errors.map((m) => html`<div class="mt-4">${status('warning', m)}</div>`)}
          ${results.length ? html`<div class="gpx-list">${results.map((r) => html`<div class="gpx-item">
            ${routeSvg(r.route)}
            <div class="stack" style="gap:4px">
              <strong>${r.workout.name ?? SPORTS[r.workout.sport]}</strong>
              <span class="small">${dateMedium(r.workout.date)} · ${SPORTS[r.workout.sport]}</span>
              <span class="small tabular">${num(r.workout.distanceKm, 1)} km · ${r.workout.durationMin} min${r.workout.avgHr ? ` · Ø ${r.workout.avgHr} bpm` : ''}${r.stats.ascentM ? ` · ${num(r.stats.ascentM)} hm` : ''}</span>
            </div></div>`)}</div>
            <button type="button" class="btn btn-primary mt-12" data-gpx-upload>${icon('upload', 'icon icon-sm')} ${results.length === 1 ? 'Training importieren' : `${results.length} Trainings importieren`}</button>` : ''}`);
      } catch (err) {
        render(gpxState, status('critical', err.message));
      } finally {
        gpxDrop.classList.remove('is-loading');
      }
    };
    gpxDrop.addEventListener('dragover', (e) => { e.preventDefault(); gpxDrop.classList.add('over'); });
    gpxDrop.addEventListener('dragleave', () => gpxDrop.classList.remove('over'));
    gpxDrop.addEventListener('drop', (e) => { e.preventDefault(); gpxDrop.classList.remove('over'); handleGpx(e.dataTransfer.files); });
    $('[data-gpx-file]', content).addEventListener('change', (e) => handleGpx(e.target.files));
    gpxState.addEventListener('click', async (e) => {
      const btn = e.target.closest('[data-gpx-upload]');
      if (!btn || !gpxResults) return;
      await busy(btn, async () => {
        try {
          const r = await uploadGpxWorkouts(gpxResults);
          render(gpxState, html`${status('good', 'Import abgeschlossen')}
            <p class="small mt-8">${r.workouts.inserted} neu, ${r.workouts.duplicates} schon vorhanden${r.sessionsCompleted ? `, ${r.sessionsCompleted} Plan-Einheit(en) abgehakt` : ''}.</p>`);
          gpxResults = null;
        } catch (err) { toastError(err); }
      });
    });

    const state = $('[data-import-state]', content);
    const dropzone = $('[data-dropzone]', content);
    const fileInput = $('[data-file]', content);
    let parsed = null;

    const handleFile = async (file) => {
      if (!file) return;
      if (!/\.(zip|xml)$/i.test(file.name)) {
        render(state, status('critical', 'Bitte die export.zip (oder export.xml) auswählen.'));
        return;
      }
      const rangeValue = $('#imp-range', content).value;
      const since = rangeValue === 'all' ? '0000-00-00' : addDays(today, -Number(rangeValue));
      dropzone.classList.add('is-loading');
      render(state, html`<div class="stack"><div class="small" data-read-label>Lese ${file.name} …</div>${meter(0, { label: 'Fortschritt beim Lesen' })}</div>`);
      try {
        parsed = await parseHealthFile(file, {
          since,
          onProgress: (fraction, records) => {
            const bar = state.querySelector('.meter > span');
            if (bar) bar.style.width = `${Math.round(fraction * 100)}%`;
            const label = state.querySelector('[data-read-label]');
            if (label) label.textContent = `Lese ${file.name} … ${Math.round(fraction * 100)} % · ${num(records)} Einträge`;
          },
        });
        showSummary();
      } catch (err) {
        render(state, status('critical', err.message));
      } finally {
        dropzone.classList.remove('is-loading');
      }
    };

    function showSummary() {
      const { stats } = parsed;
      if (!parsed.metrics.length && !parsed.workouts.length) {
        render(state, status('warning', 'In diesem Zeitraum wurden keine passenden Daten gefunden.'));
        return;
      }
      render(state, html`
        <div class="stack">
          ${status('good', `${num(stats.records)} Einträge gelesen`)}
          <table class="table"><thead><tr><th>Daten</th><th class="num">Tage</th></tr></thead><tbody>
            ${Object.entries(stats.counts).map(([type, n]) => html`<tr><td>${METRIC_TYPES[type]?.label ?? type}</td><td class="num">${num(n)}</td></tr>`)}
            <tr><td>Trainings</td><td class="num">${num(stats.workouts)}</td></tr>
          </tbody></table>
          ${stats.from ? html`<p class="small muted">Zeitraum: ${dateMedium(stats.from)} – ${dateMedium(stats.to)}</p>` : ''}
          <button type="button" class="btn btn-primary" data-upload>${icon('upload', 'icon icon-sm')} Jetzt importieren</button>
        </div>`);
    }

    dropzone.addEventListener('dragover', (e) => { e.preventDefault(); dropzone.classList.add('over'); });
    dropzone.addEventListener('dragleave', () => dropzone.classList.remove('over'));
    dropzone.addEventListener('drop', (e) => {
      e.preventDefault();
      dropzone.classList.remove('over');
      handleFile(e.dataTransfer.files[0]);
    });
    fileInput.addEventListener('change', () => handleFile(fileInput.files[0]));

    state.addEventListener('click', async (e) => {
      const btn = e.target.closest('[data-upload]');
      if (!btn || !parsed) return;
      await busy(btn, async () => {
        try {
          const result = await uploadHealthData(parsed, {
            onProgress: (f) => { btn.querySelector('span:last-child').textContent = `Importiere … ${Math.round(f * 100)} %`; },
          });
          render(state, html`<div class="stack">
            ${status('good', 'Import abgeschlossen')}
            <table class="table"><tbody>
              <tr><td>Neue Tageswerte</td><td class="num">${num(result.metrics.inserted)}</td></tr>
              <tr><td>Aktualisierte Tageswerte</td><td class="num">${num(result.metrics.updated)}</td></tr>
              <tr><td>Übersprungen (manuelle Werte bleiben)</td><td class="num">${num(result.metrics.skipped)}</td></tr>
              <tr><td>Neue Trainings</td><td class="num">${num(result.workouts.inserted)}</td></tr>
              <tr><td>Bereits vorhandene Trainings</td><td class="num">${num(result.workouts.duplicates)}</td></tr>
              <tr><td>Automatisch abgehakte Plan-Einheiten</td><td class="num">${num(result.sessionsCompleted)}</td></tr>
            </tbody></table>
            <button type="button" class="btn" data-tab="uebersicht">Zur Übersicht</button>
          </div>`);
          parsed = null;
        } catch (err) { toastError(err); }
      });
    });
  }

  async function renderTab() {
    destroyCharts(content);
    page.querySelectorAll('[data-tab]').forEach((b) => b.setAttribute('aria-selected', String(b.dataset.tab === tab)));
    content.classList.add('is-loading');
    try {
      if (tab === 'uebersicht') await renderOverview();
      else if (tab === 'analysen') await renderAnalytics();
      else renderImport();
    } catch (err) {
      toastError(err);
    } finally {
      content.classList.remove('is-loading');
    }
  }

  page.addEventListener('click', async (e) => {
    const tabBtn = e.target.closest('[data-tab]');
    if (tabBtn) {
      tab = tabBtn.dataset.tab;
      setQuery({ tab });
      await renderTab();
      return;
    }
    const tile = e.target.closest('[data-metric]');
    if (tile) {
      metric = tile.dataset.metric;
      setQuery({ tab, metric });
      await renderTab();
      return;
    }
    const rangeBtn = e.target.closest('[data-range]');
    if (rangeBtn) {
      range = Number(rangeBtn.dataset.range);
      await renderTab();
      return;
    }
    const delBtn = e.target.closest('[data-delete-metric]');
    if (delBtn) {
      if (!(await confirmDialog({ title: 'Wert löschen?', text: 'Der Messwert wird endgültig entfernt.', confirmLabel: 'Löschen', danger: true }))) return;
      try {
        await del(`/metrics/${delBtn.dataset.deleteMetric}`);
        toast('Wert gelöscht.');
        await renderTab();
      } catch (err) { toastError(err); }
      return;
    }
    const add = e.target.closest('[data-add-metric]');
    if (add) {
      openMetricModal(add.dataset.addMetric || metric, async (type) => {
        if (tab === 'uebersicht') metric = type;
        await renderTab();
      });
    }
  });

  await renderTab();
  return () => destroyCharts(page);
}

