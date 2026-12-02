/**
 * Trinken und Koffein: Karte im Ernährungstagebuch (schnelles Antippen, Tagesziel, Koffein-Hinweis am Abend)
 * und Helfer für das Dashboard-Widget.
 */
import { $, formValues, html, render } from '../lib/dom.js';
import { del, get, post, query } from '../lib/api.js';
import { num } from '../lib/format.js';
import { icon } from '../ui/icons.js';
import { meter, status } from '../ui/components.js';
import { busy, openModal, showFormError, toast, toastError } from '../ui/feedback.js';
import { todayISO } from '../../shared/dates.js';

/** Kurze Namen für die Knöpfe. */
const SHORT = { water: 'Wasser', coffee: 'Kaffee', espresso: 'Espresso', tea: 'Tee', herbal: 'Kräutertee', cola: 'Cola', energy: 'Energydrink', other: 'Anderes' };
export const DRINK_ICON = { water: 'droplet', herbal: 'droplet', cola: 'droplet', other: 'droplet', coffee: 'coffee', espresso: 'coffee', tea: 'coffee', energy: 'zap' };
/** Schnellknöpfe: [Getränk, Menge in ml oder null = übliche Portion]. */
const QUICK = [['water', 250], ['water', 500], ['coffee', null], ['espresso', null], ['tea', null], ['herbal', null]];

/** 1.250 ml → „1,25 l“, 300 ml → „300 ml“. */
export const liters = (ml) => (ml >= 1000 ? `${num(ml / 1000, ml % 100 ? 2 : 1)} l` : `${num(ml)} ml`);
export const nowTime = () => new Date().toTimeString().slice(0, 5);

/** Neues Getränk eintragen; Uhrzeit = jetzt (nur heute), danach Hinweis bei Koffein am Abend. */
export async function addDrink({ date, kind, ml, caffeineMg, time }) {
  const body = { date, kind, ml: ml ?? undefined, caffeineMg: caffeineMg ?? undefined, time: time ?? (date === todayISO() ? nowTime() : undefined) };
  const day = await post('/nutrition/drinks', body);
  const added = day.entries.find((e) => e.id === day.addedId);
  const late = day.hints.find((h) => h.level === 'warning');
  if (added?.caffeineMg > 0 && late && (added.time ?? '') >= '15:00') toast(late.text, 'info');
  else toast(`${SHORT[kind] ?? 'Getränk'} eingetragen (${liters(added?.ml ?? ml ?? 0)}).`, 'success');
  return day;
}

function card(d) {
  const kinds = Object.fromEntries(d.kinds.map((k) => [k.id, k]));
  const g = d.goal;
  const over = d.caffeineMg > d.caffeineLimitMg;
  return html`
    <div class="card-header">
      <div><h2>Trinken</h2><div class="sub">Ziel ${liters(d.goalMl)}: ${num(g.mlPerKg)} ml je kg${g.trainingMl ? ` + ${liters(g.trainingMl)} für ${num(g.trainingMin)} min Training` : ''}</div></div>
      ${icon('droplet')}
    </div>
    <div class="row wrap" style="gap:28px;align-items:flex-end;margin-bottom:12px">
      <div><div class="stat-label">Getrunken</div><div class="stat-value">${liters(d.totalMl)}<span class="unit">von ${liters(d.goalMl)}</span></div></div>
      <div><div class="stat-label">Koffein</div><div class="stat-value">${num(d.caffeineMg)}<span class="unit">mg</span></div>
        <div class="tiny muted">Grenze ${num(d.caffeineLimitMg)} mg am Tag</div></div>
    </div>
    ${meter(d.percent, { label: `${liters(d.totalMl)} von ${liters(d.goalMl)} getrunken`, level: d.percent >= 100 ? 'good' : '' })}
    <div class="drink-quick mt-12" role="group" aria-label="Getränk eintragen">
      ${QUICK.map(([kind, ml]) => {
        const k = kinds[kind];
        const amount = ml ?? k.ml;
        return html`<button type="button" class="btn btn-sm" data-drink="${kind}" data-ml="${amount}">
          ${icon(DRINK_ICON[kind], 'icon icon-sm')}<span>${kind === 'water' ? `+${amount} ml` : SHORT[kind]}</span>
          ${kind !== 'water' ? html`<span class="tiny muted">${amount} ml${k.caffeineMg ? ` · ${k.caffeineMg} mg` : ''}</span>` : ''}</button>`;
      })}
      <button type="button" class="btn btn-ghost btn-sm" data-drink-custom>${icon('plus', 'icon icon-sm')} Anderes …</button>
    </div>
    ${d.hints.length ? html`<div class="stack mt-12" style="gap:6px">${d.hints.map((h) => status(h.level, h.text))}</div>` : ''}
    ${d.caffeineMg > 0 && !d.hints.some((h) => h.level === 'warning') && !over
      ? html`<p class="tiny muted mt-8">Um ${d.bedtime} Uhr sind von heute noch etwa ${num(d.caffeineAtBedtimeMg)} mg Koffein im Körper.</p>` : ''}
    ${d.entries.length ? html`<details class="mt-12 small">
      <summary class="muted" style="cursor:pointer">${d.entries.length} ${d.entries.length === 1 ? 'Eintrag' : 'Einträge'} heute</summary>
      <ul class="drink-list">${d.entries.map((e) => html`<li>
        <span class="tabular muted">${e.time ?? '–'}</span>
        <span>${icon(DRINK_ICON[e.kind] ?? 'droplet', 'icon icon-sm')} ${e.label}</span>
        <span class="tabular">${num(e.ml)} ml${e.caffeineMg ? ` · ${e.caffeineMg} mg` : ''}</span>
        <button type="button" class="btn btn-ghost btn-icon btn-sm" data-drink-remove="${e.id}" aria-label="${e.label} ${e.time ?? ''} entfernen">${icon('x', 'icon icon-sm')}</button>
      </li>`)}</ul></details>` : ''}`;
}

/** Dialog für ein anderes Getränk, eine andere Menge oder eine andere Uhrzeit. */
function customDialog(d, date) {
  return new Promise((resolve) => {
    const isToday = date === todayISO();
    const { dialog, close } = openModal({
      title: 'Getränk eintragen',
      subtitle: 'Menge und Koffein anpassen',
      content: html`<form class="form" id="drink-form">
        <div class="field"><label for="dr-kind">Getränk</label>
          <select class="select" id="dr-kind" name="kind">${d.kinds.map((k) => html`<option value="${k.id}" data-ml="${k.ml}" data-caffeine="${k.caffeineMg}">${k.label}</option>`)}</select></div>
        <div class="form-row form-row-3">
          <div class="field"><label for="dr-ml">Menge</label><div class="input-group"><input class="input" id="dr-ml" name="ml" type="number" min="10" max="2000" step="10" value="${d.kinds[0].ml}" required><span class="unit">ml</span></div></div>
          <div class="field"><label for="dr-caf">Koffein</label><div class="input-group"><input class="input" id="dr-caf" name="caffeineMg" type="number" min="0" max="1000" value="${d.kinds[0].caffeineMg}"><span class="unit">mg</span></div></div>
          <div class="field"><label for="dr-time">Uhrzeit</label><input class="input" id="dr-time" name="time" type="time" value="${isToday ? nowTime() : ''}" ${isToday ? 'required' : ''}></div>
        </div>
        <p class="tiny muted">Koffein-Richtwerte: Kaffee ca. 90 mg je Tasse, Espresso ca. 80 mg, schwarzer Tee ca. 50 mg, Energydrink 80 mg je 250 ml.</p>
        <div data-error></div></form>`,
      actions: html`<button class="btn" type="button" data-close>Abbrechen</button><button class="btn btn-primary" type="submit" form="drink-form">Eintragen</button>`,
      onClose: () => resolve(null),
    });
    const form = $('#drink-form', dialog);
    const perMl = () => {
      const opt = form.kind.selectedOptions[0];
      return Number(opt.dataset.caffeine) / Number(opt.dataset.ml);
    };
    form.kind.addEventListener('change', () => {
      form.ml.value = form.kind.selectedOptions[0].dataset.ml;
      form.caffeineMg.value = form.kind.selectedOptions[0].dataset.caffeine;
    });
    form.ml.addEventListener('input', () => { form.caffeineMg.value = Math.round(perMl() * Number(form.ml.value || 0)); });
    form.addEventListener('submit', async (e) => {
      e.preventDefault();
      const v = formValues(form);
      await busy(dialog.querySelector('[form=drink-form]'), async () => {
        try {
          const day = await addDrink({ date, kind: v.kind, ml: Number(v.ml), caffeineMg: v.caffeineMg === '' ? null : Number(v.caffeineMg), time: v.time || undefined });
          resolve(day);
          close();
        } catch (err) { showFormError($('[data-error]', form), err); }
      });
    });
  });
}

/** Karte „Trinken“ in box laden und bedienbar machen. onChange: nach jeder Änderung (z. B. für andere Anzeigen). */
export async function mountDrinks(box, date, { onChange } = {}) {
  let d;
  const draw = () => render(box, card(d));
  try {
    d = await get(`/nutrition/drinks${query({ date })}`);
  } catch (err) {
    render(box, html`<p class="small muted">${err.message}</p>`);
    return;
  }
  draw();
  box.onclick = async (e) => {
    const quick = e.target.closest('[data-drink]');
    if (quick) {
      await busy(quick, async () => {
        try {
          d = await addDrink({ date, kind: quick.dataset.drink, ml: Number(quick.dataset.ml) });
          draw();
          onChange?.(d);
        } catch (err) { toastError(err); }
      });
      return;
    }
    if (e.target.closest('[data-drink-custom]')) {
      const day = await customDialog(d, date);
      if (day) {
        d = day;
        draw();
        onChange?.(d);
      }
      return;
    }
    const remove = e.target.closest('[data-drink-remove]');
    if (remove) {
      try {
        await del(`/nutrition/drinks/${remove.dataset.drinkRemove}`);
        d = await get(`/nutrition/drinks${query({ date })}`);
        draw();
        $('details', box)?.setAttribute('open', '');
        onChange?.(d);
      } catch (err) { toastError(err); }
    }
  };
}
