/**
 * Kalender verbinden (Feature 4): eigenen Kalender lesen, damit FitTrack freie Zeiten findet und feste Termine
 * wie Fußballtraining berücksichtigt. Dazu: Abgleich eines Plans mit Vorschau und Hinweise im Plan-Generator.
 */
import { $, formValues, html, render } from '../lib/dom.js';
import { del, get, post, put } from '../lib/api.js';
import { dateMedium, dateShort, weekdayShort } from '../lib/format.js';
import { busy, confirmDialog, openModal, showFormError, toast, toastError } from '../ui/feedback.js';
import { icon } from '../ui/icons.js';
import { loadingBlock, status } from '../ui/components.js';
import { SPORTS } from '../../shared/constants.js';

const GUIDES = {
  google: {
    label: 'Google',
    steps: ['Google Kalender im Browser öffnen, oben rechts auf das Zahnrad → Einstellungen.',
      'Links unter „Meine Kalender“ deinen Kalender wählen und zu „Kalender integrieren“ scrollen.',
      '„Privatadresse im iCal-Format“ kopieren und hier einfügen.'],
  },
  apple: {
    label: 'Apple/iCloud',
    steps: ['Auf icloud.com den Kalender öffnen und beim gewünschten Kalender auf das Teilen-Symbol tippen.',
      '„Öffentlicher Kalender“ einschalten und den Link (webcal://…) kopieren.',
      'Hier einfügen. Hinweis: Wer den Link kennt, kann den Kalender lesen – teile ihn sonst mit niemandem.'],
  },
  outlook: {
    label: 'Outlook',
    steps: ['Outlook im Web öffnen → Einstellungen → Kalender → „Freigegebene Kalender“.',
      'Unter „Kalender veröffentlichen“ den Kalender und „Kann alle Details anzeigen“ wählen, dann „Veröffentlichen“.',
      'Den ICS-Link kopieren und hier einfügen.'],
  },
};

const ago = (iso) => {
  if (!iso) return 'noch nicht abgerufen';
  const min = Math.round((Date.now() - new Date(iso).getTime()) / 60000);
  if (min < 2) return 'gerade aktualisiert';
  if (min < 60) return `vor ${min} min aktualisiert`;
  return `aktualisiert ${dateMedium(iso.slice(0, 10))}`;
};

function connectForm(guide) {
  return html`
    <div class="segmented cal-guides" role="tablist" aria-label="Anleitung">${Object.entries(GUIDES).map(([k, g]) => html`<button type="button" role="tab"
      data-cal-guide="${k}" aria-selected="${String(k === guide)}">${g.label}</button>`)}</div>
    <ol class="howto mt-12">${GUIDES[guide].steps.map((s) => html`<li><span>${s}</span></li>`)}</ol>
    <form class="form mt-16" id="cal-form">
      <div class="field"><label for="cal-url">Kalender-Link (iCal)</label>
        <input class="input" id="cal-url" name="url" type="url" inputmode="url" placeholder="https://… oder webcal://…" autocomplete="off" required></div>
      <div data-error></div>
      <div class="row wrap">
        <button type="submit" class="btn btn-primary">${icon('calendar', 'icon icon-sm')} Verbinden</button>
        <label class="btn btn-ghost cal-file">${icon('upload', 'icon icon-sm')} .ics-Datei hochladen<input type="file" accept=".ics,text/calendar" data-cal-file hidden></label>
      </div>
    </form>`;
}

function connected(d) {
  return html`
    <ul class="cal-sources">${d.sources.map((s) => html`<li>
      <span class="cal-source-icon">${icon(s.kind === 'file' ? 'file' : 'calendar', 'icon icon-sm')}</span>
      <span class="grow"><span class="strong">${s.name}</span><br>
        ${s.lastError ? html`<span class="tiny text-critical">${s.lastError}</span>` : html`<span class="tiny muted">${s.kind === 'file' ? 'Hochgeladene Datei' : ago(s.lastSyncAt)}</span>`}</span>
      <button type="button" class="btn btn-ghost btn-icon btn-sm" data-cal-remove="${s.id}" aria-label="${s.name} trennen">${icon('trash', 'icon icon-sm')}</button></li>`)}</ul>
    ${d.sources.length < d.maxSources ? html`<button type="button" class="btn btn-ghost btn-sm mt-8" data-cal-add>${icon('plus', 'icon icon-sm')} Weiteren Kalender</button>` : ''}

    <form class="form-row mt-16" id="cal-window">
      <div class="field"><label for="cal-from">Trainieren frühestens</label><input class="input" id="cal-from" type="time" name="start" value="${d.window.start}"></div>
      <div class="field"><label for="cal-to">spätestens bis</label><input class="input" id="cal-to" type="time" name="end" value="${d.window.end}"></div>
    </form>

    ${d.sport?.length ? html`<h3 class="small muted mt-16" style="margin-bottom:8px">Erkannte Sporttermine – zählen als Training</h3>
      <ul class="steps-list">${d.sport.map((s) => html`<li><span>${s.weekdayLabel}${s.recurring ? 's' : ''} ${s.start}–${s.end} · ${s.title}</span>
        <span class="dur">${s.sport === 'other' ? 'Sport' : SPORTS[s.sport] ?? 'Sport'}</span></li>`)}</ul>` : ''}
    ${d.upcoming?.length ? html`<details class="mt-12 small"><summary class="muted" style="cursor:pointer">Termine der nächsten 7 Tage (${d.upcoming.length})</summary>
      <ul class="steps-list mt-8">${d.upcoming.map((e) => html`<li><span>${weekdayShort(e.date)} ${dateShort(e.date)} · ${e.title}</span>
        <span class="dur">${e.allDay ? 'ganztägig' : `${e.start}–${e.end}`}</span></li>`)}</ul></details>` : ''}
    <p class="tiny muted mt-12">Diese Woche hast du an ${d.freeDaysThisWeek ?? 0} von 7 Tagen mindestens eine freie Stunde.
      Neue Trainingspläne legt FitTrack automatisch in freie Zeiten; bestehende gleichst du auf der Planseite mit „Kalender abgleichen“ ab.</p>`;
}

/** Karte „Kalender verbinden“ im Profil. */
export async function renderCalendarImport(box) {
  let data;
  let guide = 'google';
  let adding = false;
  const draw = () => render(box, html`
    <div class="card-header"><div><h2>Kalender verbinden</h2>
      <div class="sub">Freie Zeiten finden und feste Termine wie Fußballtraining im Trainingsplan berücksichtigen</div></div>${icon('calendar')}</div>
    ${data.sources.length && !adding ? connected(data) : connectForm(guide)}
    ${adding ? html`<button type="button" class="btn btn-ghost btn-sm mt-8" data-cal-cancel>Abbrechen</button>` : ''}
    <p class="tiny muted mt-12">Der Link ist geheim: Wer ihn kennt, sieht deine Termine. FitTrack speichert ihn verschlüsselt, liest die Termine nur zum
      Planen und gibt sie an niemanden weiter – auch nicht an Freunde in Connect (die sehen höchstens „frei“ oder „belegt“).</p>`);
  try {
    data = await get('/calendar-import');
  } catch (err) {
    render(box, html`<p class="small muted">${err.message}</p>`);
    return;
  }
  draw();

  const save = async (body, button) => {
    await busy(button, async () => {
      try {
        data = await post('/calendar-import', body);
        adding = false;
        toast('Kalender verbunden.', 'success');
        draw();
      } catch (err) { showFormError($('[data-error]', box), err); }
    });
  };

  box.addEventListener('submit', (e) => {
    if (e.target.id !== 'cal-form') return;
    e.preventDefault();
    save({ url: formValues(e.target).url }, e.target.querySelector('[type=submit]'));
  });
  box.addEventListener('change', async (e) => {
    if (e.target.matches('[data-cal-file]')) {
      const file = e.target.files[0];
      if (!file) return;
      if (file.size > 2 * 1024 * 1024) { showFormError($('[data-error]', box), new Error('Die Datei ist zu groß (höchstens 2 MB).')); return; }
      save({ ics: await file.text(), name: file.name.replace(/\.ics$/i, '') }, e.target.closest('label'));
    }
    if (e.target.closest('#cal-window')) {
      const v = formValues($('#cal-window', box));
      try {
        data = await put('/calendar-import/window', v);
        toast(`Trainingszeiten: ${v.start}–${v.end} Uhr.`, 'success');
      } catch (err) { toastError(err); }
    }
  });
  box.addEventListener('click', async (e) => {
    const g = e.target.closest('[data-cal-guide]');
    if (g) {
      guide = g.dataset.calGuide;
      const url = $('#cal-url', box)?.value;
      draw();
      if (url) $('#cal-url', box).value = url;
      return;
    }
    if (e.target.closest('[data-cal-add]')) { adding = true; draw(); return; }
    if (e.target.closest('[data-cal-cancel]')) { adding = false; draw(); return; }
    const remove = e.target.closest('[data-cal-remove]');
    if (remove) {
      if (!(await confirmDialog({ title: 'Kalender trennen?', text: 'FitTrack liest diesen Kalender dann nicht mehr. Bereits angepasste Pläne bleiben, wie sie sind.', confirmLabel: 'Trennen', danger: true }))) return;
      try {
        data = await del(`/calendar-import/${remove.dataset.calRemove}`);
        draw();
      } catch (err) { toastError(err); }
    }
  });
}

const KIND = {
  time: { icon: 'clock', label: 'Uhrzeit' },
  move: { icon: 'arrow-right', label: 'Verschoben' },
  skip: { icon: 'x-circle', label: 'Entfällt' },
  conflict: { icon: 'alert-triangle', label: 'Bitte prüfen' },
};

function changeRow(c) {
  const k = KIND[c.kind];
  let text;
  if (c.kind === 'time') text = `${weekdayShort(c.date)} ${dateShort(c.date)}: ${c.time} Uhr${c.from ? ` (vorher ${c.from})` : ''}`;
  else text = c.reason;
  return html`<li class="fit-row fit-${c.kind}"><span class="fit-icon">${icon(k.icon, 'icon icon-sm')}</span>
    <span><span class="strong">${c.title}</span> <span class="tiny muted">${k.label}</span><br><span class="small">${text}</span></span></li>`;
}

/** Plan mit dem Kalender abgleichen: Vorschau, dann übernehmen. */
export function openCalendarFit(planId, onApplied) {
  const { dialog, body, close } = openModal({
    title: 'Mit Kalender abgleichen',
    subtitle: 'Die nächsten vier Wochen: Uhrzeiten in freien Fenstern, Einheiten an vollen Tagen oder neben Sportterminen verschieben',
    content: loadingBlock('Liest deinen Kalender …', { size: 'sm' }),
    actions: html`<button type="button" class="btn" data-close>Abbrechen</button><button type="button" class="btn btn-primary" data-fit-apply disabled>Übernehmen</button>`,
    wide: true,
  });
  const applyBtn = dialog.querySelector('[data-fit-apply]');
  post(`/calendar-import/fit/${planId}`, { weeks: 4 }).then((r) => {
    const s = r.summary;
    const important = r.changes.filter((c) => c.kind !== 'time');
    const timed = r.changes.filter((c) => c.kind === 'time');
    render(body, html`
      <div class="row wrap" style="gap:24px;margin-bottom:12px">
        <div><div class="stat-value">${s.moved}</div><div class="tiny muted">verschoben</div></div>
        <div><div class="stat-value">${s.skipped}</div><div class="tiny muted">entfallen</div></div>
        <div><div class="stat-value">${s.timed}</div><div class="tiny muted">mit Uhrzeit</div></div>
        ${s.conflicts ? html`<div><div class="stat-value">${s.conflicts}</div><div class="tiny muted">zu prüfen</div></div>` : ''}
      </div>
      ${r.sportEvents.length ? html`<p class="small muted">Sporttermine im Kalender: ${r.sportEvents.join(' · ')}</p>` : ''}
      ${r.changes.length ? html`<ul class="fit-list">${important.map(changeRow)}${timed.map(changeRow)}</ul>`
        : html`<p class="small">${status('good', 'Alles passt')} Dein Plan passt schon zu deinem Kalender.</p>`}`);
    applyBtn.disabled = !r.changes.length;
  }).catch((err) => {
    render(body, html`<div class="notice notice-warning">${status('warning', 'Abgleich nicht möglich')}<p class="small muted">${err.message}</p>
      ${err.status === 400 ? html`<a class="btn btn-sm mt-8" href="#/profile?section=calendar" data-close>Kalender verbinden</a>` : ''}</div>`);
  });
  applyBtn.addEventListener('click', async () => {
    await busy(applyBtn, async () => {
      try {
        const r = await post(`/calendar-import/fit/${planId}`, { weeks: 4, apply: true });
        toast(`Plan angepasst: ${r.summary.moved} verschoben, ${r.summary.skipped} entfallen, ${r.summary.timed} mit Uhrzeit.`, 'success');
        close();
        onApplied();
      } catch (err) { toastError(err); }
    });
  });
}

/** Hinweis im Plan-Generator: Sporttermine und meist freie Tage aus dem Kalender. onApply(days) setzt die Trainingstage. */
export async function renderGeneratorHint(box, { selectedCount, onApply }) {
  let h;
  try {
    h = await get('/calendar-import/weekdays');
  } catch {
    return;
  }
  if (!h.connected) {
    render(box, html`<p class="tiny muted">${icon('calendar', 'icon icon-sm')} Tipp: <a href="#/profile?section=calendar">Verbinde deinen Kalender</a>,
      dann plant FitTrack um Termine wie Fußballtraining herum und legt jede Einheit in ein freies Zeitfenster.</p>`);
    return;
  }
  const sportDays = new Set(h.sport.map((s) => s.weekday));
  const ranked = h.days.filter((d) => !sportDays.has(d.weekday)).sort((a, b) => b.freeShare - a.freeShare);
  const free = ranked.filter((d) => d.freeShare >= 50);
  render(box, html`<div class="notice cal-hint">
    <div class="small"><span class="strong">Aus deinem Kalender:</span>
      ${h.sport.length ? html` ${h.sport.map((s) => `${s.weekdayLabel} ${s.start} ${s.title}`).join(' · ')} (zählt als Training).` : ''}
      ${free.length ? ` Meist frei: ${free.map((d) => d.label).join(', ')}.` : ' Die nächsten Wochen sind ziemlich voll.'}</div>
    <div class="row wrap mt-8"><button type="button" class="btn btn-sm" data-cal-days>Freie Tage übernehmen</button>
      <span class="tiny muted">Danach legt FitTrack jede Einheit in ein freies Zeitfenster.</span></div></div>`);
  $('[data-cal-days]', box).addEventListener('click', () => {
    const n = Math.max(3, selectedCount());
    const days = ranked.slice(0, n).map((d) => d.weekday).sort((a, b) => a - b);
    onApply(days);
  });
}
