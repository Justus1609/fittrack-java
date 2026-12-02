/**
 * Tab „Kühlschrank“: vorhandene Zutaten wählen → Rezepte, die zu den heute noch offenen Nährwerten passen.
 * Der Kühlschrank wird (verschlüsselt im Profil) gespeichert und ist beim nächsten Mal wieder da.
 */
import { $, debounce, html, render } from '../lib/dom.js';
import { get, post, put, query } from '../lib/api.js';
import { num } from '../lib/format.js';
import { icon } from '../ui/icons.js';
import { loadingBlock, status } from '../ui/components.js';
import { busy, showFormError, toast, toastError } from '../ui/feedback.js';
import { todayISO } from '../../shared/dates.js';
import { MEALS } from '../../shared/constants.js';

const NUTRIENTS = [['kcal', 'Kalorien', 'kcal'], ['protein', 'Eiweiß', 'g'], ['carbs', 'Kohlenhydrate', 'g'], ['fat', 'Fett', 'g']];
const STATUS_LABEL = { fridge: 'vorhanden', pantry: 'Vorrat', missing: 'fehlt' };

/** Mahlzeit passend zur Uhrzeit vorschlagen. */
export function mealForNow(date = new Date()) {
  const m = date.getHours() * 60 + date.getMinutes();
  if (m < 10 * 60 + 30) return 'breakfast';
  if (m < 14 * 60 + 30) return 'lunch';
  if (m < 17 * 60 + 30) return 'snack';
  return 'dinner';
}

function remainingTable(remaining, target) {
  return html`<table class="table fridge-targets"><thead><tr><th></th><th class="num">Heute offen</th><th class="num">Diese Mahlzeit</th></tr></thead>
    <tbody>${NUTRIENTS.map(([k, label, unit]) => html`<tr><td>${label}</td><td class="num">${num(remaining[k])} ${unit}</td><td class="num">${target ? `${num(target[k])} ${unit}` : '–'}</td></tr>`)}</tbody></table>`;
}

function sourceBadge(recipe, source) {
  if (recipe.recipeId === 'ai') return html`<span class="badge">KI</span>`;
  if (recipe.recipeId === 'leftovers') return html`<span class="badge">${icon('fridge', 'icon icon-sm')}Resteküche</span>`;
  return html`<span class="badge">${icon('layers', 'icon icon-sm')}${source === 'ai' ? 'Rezept' : 'Rezeptdatenbank'}</span>`;
}

const SHORT = { kcal: 'Kalorien', protein: 'Eiweiß', carbs: 'Kohlenh.', fat: 'Fett' };

function fitLine(recipe) {
  return html`<div class="fridge-fit" title="Prozent: Anteil am Ziel dieser Mahlzeit">${NUTRIENTS.map(([k, , unit]) => {
    const pct = recipe.fit[k];
    const level = pct == null ? '' : (k === 'protein' ? (pct >= 85 ? 'good' : 'warning') : (pct > 120 ? 'warning' : 'good'));
    return html`<div><span class="tiny muted">${SHORT[k]}</span><span class="tabular strong">${num(recipe.totals[k])} ${unit}</span>
      <span class="tiny tabular ${level ? `fit-${level}` : 'muted'}">${pct == null ? '' : `${pct} %`}</span></div>`;
  })}</div>`;
}

function recipeCard(r, i, res) {
  return html`<section class="card fridge-recipe">
    <div class="row-between wrap" style="gap:8px">${sourceBadge(r, res.source)}
      ${r.minutes ? html`<span class="badge">${icon('clock', 'icon icon-sm')}${r.minutes} min</span>` : ''}</div>
    <h3>${r.title}</h3>
    ${r.why ? html`<p class="small muted">${r.why}</p>` : ''}
    ${fitLine(r)}
    <ul class="fridge-items">${r.items.map((it) => html`<li class="is-${it.status}">
      <span class="fridge-mark" title="${STATUS_LABEL[it.status]}">${it.status === 'fridge' ? icon('check', 'icon icon-sm') : it.status === 'pantry' ? icon('archive', 'icon icon-sm') : icon('plus', 'icon icon-sm')}</span>
      <span>${it.name}${it.status !== 'fridge' ? html` <span class="tiny muted">(${STATUS_LABEL[it.status]})</span>` : ''}</span>
      <span class="tabular muted">${num(it.grams)} g · ${num(it.kcal)} kcal</span></li>`)}</ul>
    ${r.missing.length ? html`<p class="tiny muted">${icon('alert-triangle', 'icon icon-sm')} Einkaufen: ${r.missing.join(', ')}</p>` : ''}
    ${r.steps?.length ? html`<details class="small"><summary style="cursor:pointer" class="muted">Zubereitung</summary>
      <ol class="fridge-steps">${r.steps.map((s) => html`<li>${s}</li>`)}</ol></details>` : ''}
    <div class="row-between wrap mt-8">
      <span class="tiny muted">E ${num(r.totals.protein)} g · K ${num(r.totals.carbs)} g · F ${num(r.totals.fat)} g</span>
      <button type="button" class="btn btn-sm btn-primary" data-fridge-apply="${i}">${icon('plus', 'icon icon-sm')} Ins Tagebuch</button>
    </div>
  </section>`;
}

function resultsView(res) {
  return html`
    ${res.notice ? html`<div class="notice notice-warning mb-12">${status('warning', 'Ohne KI erstellt')}<p class="small muted">${res.notice}</p></div>` : ''}
    ${res.light ? html`<div class="notice mb-12">${status('good', 'Kalorienziel für heute fast erreicht')}<p class="small muted">Deshalb nur leichte, eiweißreiche Ideen um ${num(res.target.kcal)} kcal.</p></div>` : ''}
    <div class="row-between wrap" style="margin-bottom:12px">
      <h2>Vorschläge für ${MEALS[res.meal]}</h2>
      <span class="small muted">${res.source === 'ai' ? 'Von der KI erfunden, Nährwerte vom Server nachgerechnet' : 'Aus der Rezeptdatenbank, Portionen auf dein Ziel skaliert'}</span>
    </div>
    ${res.recipes.length
      ? html`<div class="grid grid-3" style="align-items:start">${res.recipes.map((r, i) => recipeCard(r, i, res))}</div>`
      : html`<div class="card"><p class="small muted">Mit diesen Zutaten passt kein Rezept aus der Datenbank. Wähle mehr Zutaten (z. B. eine Eiweißquelle und eine Beilage) oder lass die KI ran, sobald ein Admin sie freigibt.</p></div>`}
    <p class="tiny muted mt-12">Prozent = Anteil am Ziel dieser Mahlzeit. Die Mahlzeit bekommt ihren Anteil an dem, was heute noch offen ist (${res.share} %, verteilt auf die Mahlzeiten ohne Eintrag: ${res.openMeals.map((m) => MEALS[m]).join(', ')}).</p>`;
}

/** Zeichnet den Tab in content. meta: Ernährungs-Metadaten (Ernährungsformen, Allergene). */
export async function renderFridge(content, { meta, onApplied }) {
  const today = todayISO();
  const [data, day] = await Promise.all([get('/nutrition/fridge'), get(`/nutrition/day${query({ date: today })}`)]);
  const foods = data.foods;
  const byId = Object.fromEntries(foods.map((f) => [f.id, f]));
  const selected = new Set(data.saved.items);
  let diet = data.saved.diet;
  let exclude = new Set(data.saved.exclude);
  let meal = mealForNow();
  let filter = '';
  let result = null;
  const remainingNow = Object.fromEntries(NUTRIENTS.map(([k]) => [k, Math.max(0, day.targets[k] - day.totals[k])]));
  const categories = [...new Set(foods.map((f) => f.category))];

  render(content, html`<div data-fridge-root></div>`);
  const root = $('[data-fridge-root]', content);

  const save = debounce(() => {
    put('/nutrition/fridge', { fridge: [...selected], diet, exclude: [...exclude] }).catch(() => {});
  }, 800);

  const pickerList = () => {
    const q = filter.trim().toLowerCase();
    const match = (f) => !q || f.name.toLowerCase().includes(q) || f.category.toLowerCase().includes(q);
    return categories.map((c) => {
      const list = foods.filter((f) => f.category === c && match(f));
      if (!list.length) return '';
      return html`<div class="fridge-cat"><div class="tiny muted strong">${c}</div><div class="fridge-chips">
        ${list.map((f) => html`<button type="button" class="fridge-chip" data-fridge-toggle="${f.id}" aria-pressed="${String(selected.has(f.id))}">${f.name}${f.pantry ? html` <span class="tiny muted">Vorrat</span>` : ''}</button>`)}</div></div>`;
    });
  };

  const selectedChips = () => (selected.size
    ? html`<div class="fridge-chips">${[...selected].map((id) => html`<button type="button" class="fridge-chip is-selected" data-fridge-toggle="${id}" aria-pressed="true" aria-label="${byId[id].name} entfernen">${byId[id].name} ${icon('x', 'icon icon-sm')}</button>`)}</div>`
    : html`<p class="small muted">Noch leer. Tippe unten an, was du gerade dahast.</p>`);

  function draw() {
    render(root, html`
      <div class="grid grid-3" style="align-items:start">
        <section class="card span-2">
          <div class="card-header"><div><h2>Was hast du da?</h2><div class="sub">${selected.size} ${selected.size === 1 ? 'Zutat' : 'Zutaten'} im Kühlschrank · wird für dich gespeichert</div></div>
            ${selected.size ? html`<button type="button" class="btn btn-ghost btn-sm" data-fridge-clear>Leeren</button>` : icon('fridge')}</div>
          <div data-fridge-selected>${selectedChips()}</div>
          <div class="search-wrap mt-12">${icon('search')}<input class="input input-search" type="search" data-fridge-filter placeholder="Zutat suchen, z. B. Eier, Reis, Paprika" value="${filter}" aria-label="Zutat suchen" autocomplete="off"></div>
          <div class="fridge-picker" data-fridge-picker>${pickerList()}</div>
          <p class="tiny muted mt-8">Salz, Pfeffer, Gewürze und Essig setzt FitTrack voraus; Öl, Brühe und Sojasoße gelten als Vorrat.</p>
        </section>
        <section class="card">
          <div class="card-header"><div><h3>Heute noch offen</h3><div class="sub">Tagesziel minus Gegessenes</div></div></div>
          ${remainingTable(remainingNow, result?.target)}
          <form class="form mt-12" id="fridge-form">
            <div class="field"><span class="label" id="fr-meal">Für welche Mahlzeit?</span>
              <div class="segmented segmented-wrap" role="radiogroup" aria-labelledby="fr-meal">${Object.entries(MEALS).map(([k, v]) => html`<label><input type="radio" name="meal" value="${k}" ${k === meal ? 'checked' : ''}>${v}</label>`)}</div></div>
            <div class="field"><span class="label" id="fr-diet">Ernährungsform</span>
              <div class="segmented" role="radiogroup" aria-labelledby="fr-diet">${Object.entries(meta.diets).map(([k, v]) => html`<label><input type="radio" name="diet" value="${k}" ${k === diet ? 'checked' : ''}>${v}</label>`)}</div></div>
            <details class="small"><summary class="muted" style="cursor:pointer">Ausschließen${exclude.size ? ` (${exclude.size})` : ''}</summary>
              <div class="row wrap mt-8" style="gap:12px">${Object.entries(meta.allergens).map(([k, v]) => html`<label class="checkbox"><input type="checkbox" name="exclude" value="${k}" ${exclude.has(k) ? 'checked' : ''}><span>${v}</span></label>`)}</div></details>
            <div data-error></div>
            <button type="submit" class="btn btn-primary" ${selected.size ? '' : 'disabled'}>Rezepte vorschlagen</button>
          </form>
        </section>
      </div>
      <div class="mt-16" data-fridge-results>${result ? resultsView(result) : ''}</div>`);
  }

  const redrawSelection = () => {
    render($('[data-fridge-selected]', root), selectedChips());
    render($('[data-fridge-picker]', root), pickerList());
    $('.card-header .sub', root).textContent = `${selected.size} ${selected.size === 1 ? 'Zutat' : 'Zutaten'} im Kühlschrank · wird für dich gespeichert`;
    $('#fridge-form [type=submit]', root).disabled = !selected.size;
  };

  root.oninput = (e) => {
    if (!e.target.matches('[data-fridge-filter]')) return;
    filter = e.target.value;
    render($('[data-fridge-picker]', root), pickerList());
  };

  root.onchange = (e) => {
    const t = e.target;
    if (t.name === 'meal') meal = t.value;
    if (t.name === 'diet') { diet = t.value; save(); }
    if (t.name === 'exclude') {
      exclude = new Set([...root.querySelectorAll('[name=exclude]:checked')].map((x) => x.value));
      save();
    }
  };

  root.onclick = async (e) => {
    const toggle = e.target.closest('[data-fridge-toggle]');
    if (toggle) {
      const id = toggle.dataset.fridgeToggle;
      if (selected.has(id)) selected.delete(id);
      else selected.add(id);
      redrawSelection();
      save();
      return;
    }
    if (e.target.closest('[data-fridge-clear]')) {
      selected.clear();
      draw();
      save();
      return;
    }
    const apply = e.target.closest('[data-fridge-apply]');
    if (apply && result) {
      const recipe = result.recipes[Number(apply.dataset.fridgeApply)];
      await busy(apply, async () => {
        try {
          for (const it of recipe.items) await post('/nutrition/log', { date: result.date, meal: result.meal, foodRef: it.ref, grams: it.grams });
          toast(`„${recipe.title}“ steht im Tagebuch (${MEALS[result.meal]}).`, 'success');
          onApplied?.();
        } catch (err) { toastError(err); }
      });
    }
  };

  root.onsubmit = async (e) => {
    e.preventDefault();
    const form = e.target;
    const btn = form.querySelector('[type=submit]');
    const results = $('[data-fridge-results]', root);
    render(results, loadingBlock('Suche Rezepte, die zu deinem Tag passen …'));
    await busy(btn, async () => {
      try {
        result = await post('/nutrition/fridge/suggest', { date: today, meal, fridge: [...selected], diet, exclude: [...exclude] });
        draw();
        $('[data-fridge-results]', root).scrollIntoView({ behavior: 'smooth', block: 'start' });
      } catch (err) {
        render(results, '');
        showFormError($('[data-error]', form), err);
      }
    });
  };

  draw();
}
