/**
 * Favoriten: Lebensmittel und ganze Mahlzeiten merken und mit einem Tipp ins Tagebuch eintragen.
 * Im Essensplan baut FitTrack sie mit Abwechslung ein (Rotation im Backend, FavoriteService).
 */
import { $, formValues, html, render } from '../lib/dom.js';
import { del, get, post } from '../lib/api.js';
import { num } from '../lib/format.js';
import { flip } from '../lib/motion.js';
import { busy, openModal, showFormError, toast, toastError } from '../ui/feedback.js';
import { icon } from '../ui/icons.js';
import { MEALS } from '../../shared/constants.js';
import { todayISO } from '../../shared/dates.js';

let cache = null;

/** Favoriten laden (einmal pro Seitenaufbau, force = neu holen). */
export async function loadFavorites(force = false) {
  if (!cache || force) cache = await get('/nutrition/favorites');
  return cache;
}

export const isFavoriteFood = (ref) => Boolean(cache?.foods.some((f) => f.foodRef === ref));
export const favoriteFoodId = (ref) => cache?.foods.find((f) => f.foodRef === ref)?.id ?? null;

/** Mahlzeit nach Uhrzeit (wie beim Telegram-Bot). */
export function mealForNow(date = todayISO()) {
  if (date !== todayISO()) return 'snack';
  const h = new Date().getHours() + new Date().getMinutes() / 60;
  if (h < 4) return 'snack';
  if (h < 10.5) return 'breakfast';
  if (h < 14.5) return 'lunch';
  if (h < 17) return 'snack';
  if (h < 21.5) return 'dinner';
  return 'snack';
}

/** Stern-Knopf: gefüllt, wenn gemerkt. data = [Attributname, Wert], z. B. ['data-fav-meal', 'lunch']. */
export function starButton(on, [attr, value], label) {
  return html`<button type="button" class="btn btn-ghost btn-sm fav-star ${on ? 'is-on' : ''}" ${attr}="${value}" aria-pressed="${String(Boolean(on))}"
    aria-label="${label ?? (on ? 'Aus den Favoriten entfernen' : 'Als Favorit merken')}">${icon('star', 'icon icon-sm')}${label ? html`<span>${label}</span>` : ''}</button>`;
}

/** Lebensmittel merken bzw. wieder entfernen; liefert den neuen Zustand. */
export async function toggleFoodFavorite(foodRef, grams, name) {
  const id = favoriteFoodId(foodRef);
  if (id) {
    await del(`/nutrition/favorites/${id}`);
    await loadFavorites(true);
    toast(`${name} ist kein Favorit mehr.`);
    return false;
  }
  await post('/nutrition/favorites/foods', { foodRef, grams: grams ? Math.round(grams) : undefined });
  await loadFavorites(true);
  toast(`${name} gemerkt – mit einem Tipp unter „Favoriten“ eintragen.`, 'success');
  return true;
}

/** Dialog: Mahlzeit als Lieblingsgericht merken. body: { fromLog } oder { items }. */
export function rememberMealDialog({ suggestedTitle, meal, body }) {
  return new Promise((resolve) => {
    const { dialog, close } = openModal({
      title: 'Als Lieblingsgericht merken',
      subtitle: 'FitTrack baut es in deine Essenspläne ein – mal an diesem, mal an jenem Tag',
      content: html`<form class="form" id="fav-meal-form">
        <div class="field"><label for="fm-title">Name</label>
          <input class="input" id="fm-title" name="title" maxlength="60" required value="${suggestedTitle ?? ''}"></div>
        <div class="field"><label for="fm-meal">Passt am besten zu</label>
          <select class="select" id="fm-meal" name="meal">${Object.entries(MEALS).map(([k, v]) => html`<option value="${k}" ${k === meal ? 'selected' : ''}>${v}</option>`)}</select></div>
        <div data-error></div></form>`,
      actions: html`<button class="btn" type="button" data-close>Abbrechen</button><button class="btn btn-primary" type="submit" form="fav-meal-form">Merken</button>`,
      onClose: () => resolve(null),
    });
    const form = $('#fav-meal-form', dialog);
    form.title.select();
    form.addEventListener('submit', async (e) => {
      e.preventDefault();
      const v = formValues(form);
      await busy(dialog.querySelector('[form=fav-meal-form]'), async () => {
        try {
          const { favorite } = await post('/nutrition/favorites/meals', { ...body, title: v.title, meal: v.meal });
          await loadFavorites(true);
          toast(`„${favorite.title}“ gemerkt.`, 'success');
          resolve(favorite);
          close();
        } catch (err) { showFormError($('[data-error]', form), err); }
      });
    });
  });
}

/** Karte im Tagebuch: Lieblingsgerichte und -lebensmittel zum Antippen. */
export function favoritesCard(favs) {
  const empty = !favs.meals.length && !favs.foods.length;
  return html`
    <div class="card-header">
      <div><h2>Favoriten</h2><div class="sub">${empty ? 'Mit dem Stern merkst du dir Lebensmittel und ganze Mahlzeiten'
        : 'Antippen trägt ein – Lieblingsgerichte in ihre Mahlzeit, Lebensmittel passend zur Uhrzeit'}</div></div>
      ${empty ? icon('star') : html`<button type="button" class="btn btn-ghost btn-sm" data-fav-manage>Verwalten</button>`}
    </div>
    ${empty ? html`<p class="small muted">Tipp: Den Stern findest du bei der Suche, an jeder Mahlzeit im Tagebuch und an den Gerichten im Essensplan.
        Per Telegram geht es auch: Schick dem Bot ein Foto deines Essens und tippe auf „Als Favorit“.</p>`
      : html`<div class="fav-chips" data-fav-chips>
        ${favs.meals.map((m) => html`<button type="button" class="fav-chip" data-fav-log="${m.id}" data-key="m${m.id}">
          ${icon('star', 'icon icon-sm')}<span class="t">${m.title}</span><span class="tiny muted tabular">${num(m.totals.kcal)} kcal</span></button>`)}
        ${favs.foods.map((f) => html`<button type="button" class="fav-chip" data-fav-log="${f.id}" data-key="f${f.id}">
          <span class="t">${f.name}</span><span class="tiny muted tabular">${num(f.grams)} g · ${num(f.kcal)} kcal</span></button>`)}
      </div>`}`;
}

/** Dialog „Favoriten verwalten“: ansehen und entfernen. */
function manageDialog(onChange) {
  const { body } = openModal({ title: 'Favoriten verwalten', subtitle: 'Entfernte Favoriten kommen in neuen Essensplänen nicht mehr vor', content: '' });
  const draw = () => {
    const favs = cache;
    render(body, html`
      ${favs.meals.length ? html`<h3 class="small muted" style="margin-bottom:8px">Lieblingsgerichte</h3>
        <ul class="steps-list fav-manage">${favs.meals.map((m) => html`<li data-key="m${m.id}"><span><span class="strong">${m.title}</span>
          <span class="tiny muted"> · ${MEALS[m.meal] ?? 'jede Mahlzeit'} · ${m.items.map((it) => it.name).join(', ')}</span></span>
          <button type="button" class="btn btn-ghost btn-icon btn-sm" data-fav-delete="${m.id}" aria-label="${m.title} entfernen">${icon('trash', 'icon icon-sm')}</button></li>`)}</ul>` : ''}
      ${favs.foods.length ? html`<h3 class="small muted mt-16" style="margin-bottom:8px">Lieblingslebensmittel</h3>
        <ul class="steps-list fav-manage">${favs.foods.map((f) => html`<li data-key="f${f.id}"><span><span class="strong">${f.name}</span>
          <span class="tiny muted"> · ${num(f.grams)} g</span></span>
          <button type="button" class="btn btn-ghost btn-icon btn-sm" data-fav-delete="${f.id}" aria-label="${f.name} entfernen">${icon('trash', 'icon icon-sm')}</button></li>`)}</ul>` : ''}
      ${!favs.meals.length && !favs.foods.length ? html`<p class="small muted">Keine Favoriten mehr.</p>` : ''}`);
  };
  draw();
  body.addEventListener('click', async (e) => {
    const btn = e.target.closest('[data-fav-delete]');
    if (!btn) return;
    try {
      await del(`/nutrition/favorites/${btn.dataset.favDelete}`);
      await loadFavorites(true);
      flip(body, '[data-key]', (el) => el.dataset.key, draw);
      onChange();
    } catch (err) { toastError(err); }
  });
}

/** Karte bedienbar machen. onChange: Tagebuch neu laden. */
export function bindFavoritesCard(box, { date, onChange }) {
  box.addEventListener('click', async (e) => {
    if (e.target.closest('[data-fav-manage]')) {
      manageDialog(onChange);
      return;
    }
    const chip = e.target.closest('[data-fav-log]');
    if (!chip) return;
    const id = Number(chip.dataset.favLog);
    const fav = cache.meals.find((m) => m.id === id) ?? cache.foods.find((f) => f.id === id);
    const meal = fav.kind === 'meal' && fav.meal ? fav.meal : mealForNow(date);
    chip.disabled = true;
    try {
      const res = await post(`/nutrition/favorites/${id}/log`, { date, meal });
      const left = res.battery.remaining;
      toast(`${fav.title ?? fav.name} → ${MEALS[meal]}. ${left >= 0 ? `Noch ${num(left)} kcal offen.` : `${num(-left)} kcal über dem Ziel.`}`, 'success');
      onChange();
    } catch (err) {
      toastError(err);
      chip.disabled = false;
    }
  });
}
