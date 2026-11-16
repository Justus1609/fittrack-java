/**
 * Ernährung: Tagebuch mit KCAL Battery, Wochenübersicht (Soll/Ist) und KI-Essensplan.
 * Nährwerte rechnet immer der Server aus der Lebensmitteldatenbank; der Browser zeigt nur eine Vorschau.
 */
import { $, debounce, downloadBlob, formValues, html, render } from '../lib/dom.js';
import { del, get, patch, post, query, streamPost } from '../lib/api.js';
import { dateLong, dateMedium, dateShort, num, relativeDay, signed, weekdayShort } from '../lib/format.js';
import { loadAiStatus, loadNutritionMeta, state } from '../lib/state.js';
import { setQuery } from '../lib/router.js';
import { mountPage, pageHeader } from '../ui/layout.js';
import { barChart, destroyCharts, tokens } from '../ui/charts.js';
import {
  aiAccessNotice, batteryStatus, batteryVisual, bindChartTables, chartCard, checksList, loadingBlock, meter, planSourceBadge,
  progressPanel, status, updateProgress,
} from '../ui/components.js';
import { busy, confirmDialog, openModal, showFormError, toast, toastError } from '../ui/feedback.js';
import { icon } from '../ui/icons.js';
import { bindExplain, explainButton } from '../ui/explain.js';
import { addDays, startOfWeek, todayISO } from '../../shared/dates.js';
import { ACTIVITY_LEVELS, MEALS, NUTRITION_GOALS } from '../../shared/constants.js';
import { mountDrinks } from './drinks.js';
import {
  bindFavoritesCard, favoritesCard, isFavoriteFood, loadFavorites, rememberMealDialog, starButton, toggleFoodFavorite,
} from './favorites.js';

const TABS = [
  { key: 'tagebuch', label: 'Tagebuch' },
  { key: 'woche', label: 'Woche' },
  { key: 'essensplan', label: 'Essensplan' },
  { key: 'kuehlschrank', label: 'Kühlschrank' },
];

const round1 = (v) => Math.round(v * 10) / 10;
const preview = (per100, grams) => ({
  kcal: Math.round((per100.kcal * grams) / 100),
  protein: round1((per100.protein * grams) / 100),
  carbs: round1((per100.carbs * grams) / 100),
  fat: round1((per100.fat * grams) / 100),
});

// ====================================================================== Dialog: Lebensmittel hinzufügen
function openFoodModal({ date, meal, sources, onSaved }) {
  const modal = openModal({ title: `${MEALS[meal]} hinzufügen`, subtitle: relativeDay(date), content: '', wide: true, onClose: () => stopCamera() });
  const { body } = modal;
  loadFavorites().catch(() => {});
  let mode = 'search';
  let selected = null;

  const modeTabs = () => html`<div class="segmented" role="tablist" style="margin-bottom:16px">
    ${[['search', 'Suchen'], ['text', 'Freitext'], ['photo', 'Foto'], ['barcode', 'Barcode'], ['quick', 'Schnelleintrag'], ['custom', 'Eigenes']].map(([k, l]) => html`<button type="button" role="tab" data-mode="${k}" aria-selected="${String(k === mode)}">${l}</button>`)}
  </div>`;

  const mealSelect = (id) => html`<div class="field"><label for="${id}">Mahlzeit</label><select class="select" id="${id}" name="meal">${Object.entries(MEALS).map(([k, v]) => html`<option value="${k}" ${k === meal ? 'selected' : ''}>${v}</option>`)}</select></div>`;

  function showSearch(initial = '') {
    mode = 'search';
    selected = null;
    render(body, html`${modeTabs()}
      <div class="search-wrap">${icon('search')}<input class="input input-search" type="search" data-search placeholder="z. B. Haferflocken, Banane, Skyr" value="${initial}" aria-label="Lebensmittel suchen" autocomplete="off"></div>
      <ul class="food-results" data-results hidden></ul>
      <div data-recent></div>
      <p class="tiny muted mt-8">Nährwerte pro 100 g. Quelle: ${sources?.usda?.configured
        ? 'FitTrack-Lebensmitteldatenbank (deutsch) und USDA FoodData Central (englisch, gemeinfrei).'
        : 'FitTrack-Lebensmitteldatenbank.'}</p>`);
    const input = $('[data-search]', body);
    const results = $('[data-results]', body);
    let foods = [];
    let latest = 0;
    const item = (f, i) => html`<li><button type="button" data-pick="${i}">
      <span><span class="strong">${f.name}</span><br><span class="cat">${f.category}${f.provider === 'custom' ? ' · eigenes' : ''}</span></span>
      <span class="small tabular">${num(f.per100.kcal)} kcal</span></button></li>`;
    const usdaHeading = (external) => html`<li class="food-group">${icon('globe', 'icon icon-sm')}
      <span>USDA FoodData Central · englische Namen${external.translated ? html` · gesucht nach „${external.query}“` : ''}</span></li>`;
    const search = debounce(async () => {
      const q = input.value.trim();
      if (q.length < 2) { results.hidden = true; return; }
      const requestId = ++latest;
      try {
        const data = await get(`/nutrition/foods/search${query({ q })}`);
        if (requestId !== latest) return; // ältere Antwort, inzwischen wurde weitergetippt
        foods = data.foods;
        const { external } = data;
        const localCount = foods.filter((f) => f.provider !== 'usda').length;
        results.hidden = false;
        render(results, html`
          ${foods.slice(0, localCount).map((f, i) => item(f, i))}
          ${localCount < foods.length ? html`${usdaHeading(external)}${foods.slice(localCount).map((f, i) => item(f, localCount + i))}` : ''}
          ${external.status === 'error' ? html`<li class="food-note">${icon('alert-triangle', 'icon icon-sm')} ${external.message} Es werden nur eigene Treffer angezeigt.</li>` : ''}
          ${foods.length ? '' : html`<li class="small muted" style="padding:12px 16px">Nichts gefunden${external.status === 'ok' && !external.translated ? ' – auch nicht bei USDA. Tipp: Englische Begriffe probieren (z. B. „oats“)' : ''}. Lege ein eigenes Lebensmittel an oder nutze den Schnelleintrag.</li>`}`);
      } catch (err) { toastError(err); }
    }, 300);
    input.addEventListener('input', () => {
      $('[data-recent]', body).hidden = input.value.trim().length >= 2;
      search();
    });
    results.addEventListener('click', (e) => {
      const pick = e.target.closest('[data-pick]');
      if (pick) showAmount(foods[Number(pick.dataset.pick)]);
    });
    // Zuletzt verwendet (F13): die häufigsten Lebensmittel der letzten 30 Tage, ein Klick + Bestätigen
    const recentBox = $('[data-recent]', body);
    let recent = [];
    get('/nutrition/foods/recent').then(({ foods: list }) => {
      recent = list;
      if (!recent.length || !recentBox.isConnected) return;
      render(recentBox, html`<div class="food-group mt-8">${icon('clock', 'icon icon-sm')}<span>Zuletzt verwendet</span></div>
        <ul class="food-results">${recent.map((f, i) => html`<li><button type="button" data-recent-pick="${i}">
          <span><span class="strong">${f.name}</span><br><span class="cat">${f.usage.count}× in 30 Tagen · zuletzt ${num(f.usage.lastGrams)} g</span></span>
          <span class="small tabular">${num(preview(f.per100, f.usage.lastGrams).kcal)} kcal</span></button></li>`)}</ul>`);
    }).catch(() => {});
    recentBox.addEventListener('click', (e) => {
      const pick = e.target.closest('[data-recent-pick]');
      if (pick) showAmount(recent[Number(pick.dataset.recentPick)]);
    });
    input.focus();
    if (initial) search();
  }

  // ---------------------------------------------------------- Freitext, optional gesprochen (F2)
  function showText() {
    mode = 'text';
    const Speech = window.SpeechRecognition ?? window.webkitSpeechRecognition;
    render(body, html`${modeTabs()}
      <form class="form" id="text-form">
        <div class="field"><label for="tf-text">Was hast du gegessen?</label>
          <div class="textarea-mic">
            <textarea class="textarea" id="tf-text" name="text" rows="3" maxlength="500" required placeholder="z. B. Zwei Eier, eine Scheibe Vollkornbrot und 200 g Skyr"></textarea>
            ${Speech ? html`<button type="button" class="btn btn-icon btn-sm" data-mic aria-label="Spracheingabe" title="Spracheingabe">${icon('mic', 'icon icon-sm')}</button>` : ''}
          </div>
          <span class="hint">FitTrack ordnet die Lebensmittel zu und zeigt dir eine Vorschau. Gespeichert wird erst nach deiner Bestätigung.</span></div>
        <div data-error></div>
        <div class="row" style="justify-content:flex-end"><button type="submit" class="btn btn-primary">Erkennen</button></div>
      </form>
      <div data-parsed class="mt-16"></div>`);
    const form = $('#text-form', body);
    form.text.focus();
    if (Speech) {
      const mic = $('[data-mic]', body);
      let recognition = null;
      mic.addEventListener('click', () => {
        if (recognition) { recognition.stop(); return; }
        recognition = new Speech();
        recognition.lang = 'de-DE';
        recognition.interimResults = true;
        mic.classList.add('recording');
        const start = form.text.value ? `${form.text.value.trim()} ` : '';
        recognition.onresult = (ev) => {
          form.text.value = start + [...ev.results].map((r) => r[0].transcript).join(' ');
        };
        recognition.onerror = (ev) => { if (ev.error !== 'aborted') toast(ev.error === 'not-allowed' ? 'Mikrofon nicht erlaubt.' : 'Spracheingabe nicht verfügbar.', 'error'); };
        recognition.onend = () => { mic.classList.remove('recording'); recognition = null; };
        recognition.start();
      });
    }
    form.addEventListener('submit', async (e) => {
      e.preventDefault();
      await busy(form.querySelector('[type=submit]'), async () => {
        try {
          const res = await post('/nutrition/parse', { text: form.text.value });
          showParsed(res);
        } catch (err) { showFormError($('[data-error]', form), err); }
      });
    });
  }

  // ---------------------------------------------------------- Foto: die KI erkennt Gericht und Mengen
  async function showPhoto() {
    mode = 'photo';
    render(body, html`${modeTabs()}<div data-photo>${loadingBlock('Lädt …', { size: 'sm' })}</div><div data-parsed class="mt-16"></div>`);
    const [{ mountFoodPhoto }, ai] = await Promise.all([import('./food-photo.js'), loadAiStatus().catch(() => null)]);
    const box = $('[data-photo]', body);
    if (mode !== 'photo' || !box) return;
    mountFoodPhoto(box, { ai, parsedBox: $('[data-parsed]', body), onResult: (res) => showParsed({ ...res, photo: true }) });
  }

  function showParsed(res) {
    const box = $('[data-parsed]', body);
    const items = res.items.map((it) => ({ ...it, keep: true }));
    const draw = () => {
      const total = items.filter((i) => i.keep).reduce((sum, i) => sum + preview(i.per100, i.grams).kcal, 0);
      render(box, html`
        ${res.notice ? html`<div class="mt-4">${status('warning', res.notice)}</div>` : ''}
        ${res.dish ? html`<h3 class="mt-4">${res.dish}</h3>` : ''}
        <div class="row-between"><span class="small muted with-icon">${res.photo ? html`Auf dem Foto erkannt · Mengen geschätzt (Sicherheit: ${res.confidence ?? 'mittel'})`
          : res.source === 'ai' ? 'Von der KI zugeordnet' : 'Per Stichwort zugeordnet (ohne KI)'}</span>
          <span class="small tabular"><strong>${num(total)} kcal</strong></span></div>
        ${items.length ? html`<ul class="parsed-list mt-8">${items.map((it, i) => html`<li>
          <label class="checkbox"><input type="checkbox" data-keep="${i}" ${it.keep ? 'checked' : ''}><span class="visually-hidden">${it.name} übernehmen</span></label>
          <span class="grow"><span class="strong">${it.name}</span><span class="tiny muted" style="display:block">„${it.text}“</span></span>
          <span class="input-group" style="width:110px"><input class="input" type="number" min="1" max="3000" value="${it.grams}" data-grams="${i}" aria-label="Menge ${it.name}"><span class="unit">g</span></span>
          <span class="small tabular" style="width:70px;text-align:right">${num(preview(it.per100, it.grams).kcal)} kcal</span>
        </li>`)}</ul>` : html`<p class="small muted mt-8">${res.photo ? 'Nichts erkannt. Versuch es mit einem anderen Foto oder einem Hinweis.' : 'Nichts erkannt. Versuch es mit konkreteren Begriffen, z. B. „200 g Nudeln“.'}</p>`}
        ${res.unmatched.length ? html`<p class="small muted mt-8">${icon('alert-triangle', 'icon icon-sm')} Nicht erkannt: ${res.unmatched.join(', ')} – über die Suche oder den Schnelleintrag ergänzen.</p>` : ''}
        ${items.length ? html`<div class="row mt-12" style="justify-content:flex-end">${mealSelect('tf-meal')}<button type="button" class="btn btn-primary" data-save-parsed style="align-self:flex-end">${icon('plus', 'icon icon-sm')} Übernehmen</button></div>` : ''}`);
    };
    draw();
    if (res.photo) box.scrollIntoView({ behavior: 'smooth', block: 'start' });
    box.onchange = (e) => {
      const keep = e.target.closest('[data-keep]');
      if (keep) items[Number(keep.dataset.keep)].keep = keep.checked;
      const grams = e.target.closest('[data-grams]');
      if (grams) items[Number(grams.dataset.grams)].grams = Math.max(1, Math.min(3000, Number(grams.value) || 1));
      draw();
    };
    box.onclick = async (e) => {
      const btn = e.target.closest('[data-save-parsed]');
      if (!btn) return;
      const chosen = items.filter((i) => i.keep);
      if (!chosen.length) return;
      const mealValue = $('#tf-meal', box).value;
      await busy(btn, async () => {
        try {
          for (const it of chosen) await post('/nutrition/log', { date, meal: mealValue, foodRef: it.foodRef, grams: it.grams });
          toast(`${chosen.length} ${chosen.length === 1 ? 'Eintrag' : 'Einträge'} übernommen.`, 'success');
          onSaved();
          modal.close();
        } catch (err) { toastError(err); }
      });
    };
  }

  // ---------------------------------------------------------- Barcode mit Open Food Facts (F1)
  let stopCamera = () => {};
  function showBarcode() {
    mode = 'barcode';
    const canScan = 'BarcodeDetector' in window && navigator.mediaDevices?.getUserMedia;
    render(body, html`${modeTabs()}
      <div class="stack">
        ${canScan ? html`<div class="scanner"><video data-video playsinline muted aria-label="Kamerabild"></video><div class="scanner-frame" aria-hidden="true"></div>
          <button type="button" class="btn btn-primary" data-start-cam>${icon('camera', 'icon icon-sm')} Kamera starten</button></div>`
          : html`<p class="small muted">Dein Browser kann Barcodes nicht direkt mit der Kamera lesen (unterstützt z. B. Chrome und Edge). Gib die Ziffern unter dem Strichcode ein.</p>`}
        <form class="form" id="barcode-form">
          <div class="field"><label for="bc-code">Barcode (EAN)</label>
            <div class="row"><input class="input input-code" id="bc-code" name="code" inputmode="numeric" pattern="[0-9]{8,14}" maxlength="14" required placeholder="4000417025005">
            <button type="submit" class="btn">Suchen</button></div></div>
          <div data-error></div>
        </form>
        <p class="tiny muted">Produktdaten: Open Food Facts (Open Database License). Die Kamera braucht HTTPS oder localhost.</p>
      </div>`);
    const form = $('#barcode-form', body);
    const lookup = async (code) => {
      stopCamera();
      showFormError($('[data-error]', form), null);
      try {
        const { food } = await get(`/nutrition/foods/barcode/${encodeURIComponent(code)}`);
        showAmount(food);
      } catch (err) {
        if (form.isConnected) showFormError($('[data-error]', form), err);
        else toastError(err);
      }
    };
    form.addEventListener('submit', (e) => {
      e.preventDefault();
      const code = form.code.value.replace(/\D/g, '');
      if (code.length < 8) { showFormError($('[data-error]', form), new Error('Ein Barcode hat 8 bis 14 Ziffern.')); return; }
      lookup(code);
    });
    if (!canScan) { form.code.focus(); return; }
    $('[data-start-cam]', body).addEventListener('click', async (e) => {
      const video = $('[data-video]', body);
      e.target.closest('button').hidden = true;
      try {
        const stream = await navigator.mediaDevices.getUserMedia({ video: { facingMode: 'environment' }, audio: false });
        video.srcObject = stream;
        await video.play();
        const detector = new window.BarcodeDetector({ formats: ['ean_13', 'ean_8', 'upc_a', 'upc_e'] });
        let running = true;
        stopCamera = () => {
          running = false;
          stream.getTracks().forEach((t) => t.stop());
          stopCamera = () => {};
        };
        const tick = async () => {
          if (!running || !video.isConnected) { stopCamera(); return; }
          try {
            const codes = await detector.detect(video);
            if (codes.length) { form.code.value = codes[0].rawValue; lookup(codes[0].rawValue); return; }
          } catch { /* nächstes Bild */ }
          setTimeout(tick, 250);
        };
        tick();
      } catch (err) {
        e.target.closest('button').hidden = false;
        showFormError($('[data-error]', form), new Error(err.name === 'NotAllowedError' ? 'Kamerazugriff wurde nicht erlaubt. Gib den Barcode von Hand ein.' : 'Kamera nicht verfügbar. Gib den Barcode von Hand ein.'));
      }
    });
  }

  function showAmount(food) {
    selected = food;
    const defaultGrams = food.portions?.[0]?.grams ?? 100;
    render(body, html`
      <button type="button" class="btn btn-ghost btn-sm" data-mode="search" style="margin-bottom:12px">${icon('chevron-left', 'icon icon-sm')} Zurück zur Suche</button>
      <form class="form" id="amount-form">
        <div class="row-between" style="align-items:flex-start"><div><h3>${food.name}</h3><div class="small muted">${food.category} · ${num(food.per100.kcal)} kcal pro 100 g${food.provider === 'usda' ? ' · Quelle: USDA FoodData Central' : ''}${food.provider === 'off' ? ` · Quelle: Open Food Facts${food.quantity ? ` · Packung ${food.quantity}` : ''}` : ''}</div></div>
          ${starButton(isFavoriteFood(food.ref), ['data-food-fav', '1'], isFavoriteFood(food.ref) ? 'Favorit' : 'Merken')}</div>
        <div class="form-row">
          <div class="field"><label for="af-grams">Menge</label>
            <div class="input-group"><input class="input" id="af-grams" name="grams" type="number" min="1" max="3000" step="1" value="${defaultGrams}" required><span class="unit">g</span></div></div>
          ${mealSelect('af-meal')}
        </div>
        ${food.portions?.length ? html`<div class="portion-chips">${food.portions.map((p) => html`<button type="button" class="btn btn-sm" data-portion="${p.grams}">${p.label} (${p.grams} g)</button>`)}
          <button type="button" class="btn btn-sm" data-portion="100">100 g</button></div>` : ''}
        <div class="nutri-preview" data-preview aria-live="polite"></div>
        <div data-error></div>
        <div class="row" style="justify-content:flex-end"><button type="submit" class="btn btn-primary">${icon('plus', 'icon icon-sm')} Hinzufügen</button></div>
      </form>`);
    const form = $('#amount-form', body);
    const update = () => {
      const p = preview(food.per100, Number(form.grams.value) || 0);
      render($('[data-preview]', form), html`
        <div><div class="v">${num(p.kcal)}</div><div class="l">kcal</div></div>
        <div><div class="v">${num(p.protein, 1)}</div><div class="l">Eiweiß g</div></div>
        <div><div class="v">${num(p.carbs, 1)}</div><div class="l">Kohlenh. g</div></div>
        <div><div class="v">${num(p.fat, 1)}</div><div class="l">Fett g</div></div>`);
    };
    form.addEventListener('input', update);
    form.addEventListener('click', async (e) => {
      const portion = e.target.closest('[data-portion]');
      if (portion) { form.grams.value = portion.dataset.portion; update(); }
      const star = e.target.closest('[data-food-fav]');
      if (star) {
        try {
          const on = await toggleFoodFavorite(food.ref, Number(form.grams.value) || null, food.name);
          star.classList.toggle('is-on', on);
          star.setAttribute('aria-pressed', String(on));
          star.querySelector('span').textContent = on ? 'Favorit' : 'Merken';
        } catch (err) { toastError(err); }
      }
    });
    update();
    form.grams.select();
    form.addEventListener('submit', async (e) => {
      e.preventDefault();
      const v = formValues(form);
      await busy(form.querySelector('[type=submit]'), async () => {
        try {
          await post('/nutrition/log', { date, meal: v.meal, foodRef: food.ref, grams: Number(v.grams) });
          toast(`${food.name} hinzugefügt.`, 'success');
          onSaved();
          showSearch();
        } catch (err) { showFormError($('[data-error]', form), err); }
      });
    });
  }

  function showQuick() {
    mode = 'quick';
    render(body, html`${modeTabs()}
      <form class="form" id="quick-form">
        <p class="small muted">Für Restaurant, Kantine oder wenn es schnell gehen soll: nur Kalorien, Makros optional.</p>
        <div class="form-row">
          <div class="field"><label for="qf-name">Bezeichnung</label><input class="input" id="qf-name" name="name" maxlength="80" required placeholder="z. B. Pizza beim Italiener"></div>
          ${mealSelect('qf-meal')}
        </div>
        <div class="form-row" style="grid-template-columns:repeat(4,minmax(0,1fr))">
          <div class="field"><label for="qf-kcal">kcal</label><input class="input" id="qf-kcal" name="kcal" type="number" min="0" max="5000" required></div>
          <div class="field"><label for="qf-p">Eiweiß g</label><input class="input" id="qf-p" name="protein" type="number" min="0" step="0.1"></div>
          <div class="field"><label for="qf-c">Kohlenh. g</label><input class="input" id="qf-c" name="carbs" type="number" min="0" step="0.1"></div>
          <div class="field"><label for="qf-f">Fett g</label><input class="input" id="qf-f" name="fat" type="number" min="0" step="0.1"></div>
        </div>
        <div data-error></div>
        <div class="row" style="justify-content:flex-end"><button type="submit" class="btn btn-primary">Eintragen</button></div>
      </form>`);
    const form = $('#quick-form', body);
    form.name.focus();
    form.addEventListener('submit', async (e) => {
      e.preventDefault();
      const v = formValues(form);
      await busy(form.querySelector('[type=submit]'), async () => {
        try {
          await post('/nutrition/log', {
            date, meal: v.meal,
            quick: { name: v.name, kcal: Number(v.kcal), protein: Number(v.protein || 0), carbs: Number(v.carbs || 0), fat: Number(v.fat || 0) },
          });
          toast('Eingetragen.', 'success');
          onSaved();
          modal.close();
        } catch (err) { showFormError($('[data-error]', form), err); }
      });
    });
  }

  function showCustom() {
    mode = 'custom';
    render(body, html`${modeTabs()}
      <form class="form" id="custom-form">
        <p class="small muted">Nährwerte stehen auf der Verpackung (pro 100 g). Das Lebensmittel taucht danach in deiner Suche auf.</p>
        <div class="form-row">
          <div class="field"><label for="cf-name">Name</label><input class="input" id="cf-name" name="name" maxlength="80" required></div>
          <div class="field"><label for="cf-portion">Portionsgröße (optional)</label><div class="input-group"><input class="input" id="cf-portion" name="portionGrams" type="number" min="1" max="2000"><span class="unit">g</span></div></div>
        </div>
        <div class="form-row" style="grid-template-columns:repeat(4,minmax(0,1fr))">
          <div class="field"><label for="cf-kcal">kcal / 100 g</label><input class="input" id="cf-kcal" name="kcal" type="number" min="0" max="900" required></div>
          <div class="field"><label for="cf-p">Eiweiß</label><input class="input" id="cf-p" name="protein" type="number" min="0" max="100" step="0.1"></div>
          <div class="field"><label for="cf-c">Kohlenh.</label><input class="input" id="cf-c" name="carbs" type="number" min="0" max="100" step="0.1"></div>
          <div class="field"><label for="cf-f">Fett</label><input class="input" id="cf-f" name="fat" type="number" min="0" max="100" step="0.1"></div>
        </div>
        <div data-error></div>
        <div class="row" style="justify-content:flex-end"><button type="submit" class="btn btn-primary">Anlegen</button></div>
      </form>`);
    const form = $('#custom-form', body);
    form.name.focus();
    form.addEventListener('submit', async (e) => {
      e.preventDefault();
      const v = formValues(form);
      await busy(form.querySelector('[type=submit]'), async () => {
        try {
          await post('/nutrition/foods/custom', {
            name: v.name,
            portionGrams: v.portionGrams ? Number(v.portionGrams) : undefined,
            per100: { kcal: Number(v.kcal), protein: Number(v.protein || 0), carbs: Number(v.carbs || 0), fat: Number(v.fat || 0) },
          });
          toast('Lebensmittel angelegt.', 'success');
          showSearch(v.name);
        } catch (err) { showFormError($('[data-error]', form), err); }
      });
    });
  }

  body.addEventListener('click', (e) => {
    const m = e.target.closest('[data-mode]')?.dataset.mode;
    if (!m) return;
    stopCamera();
    if (m === 'text') showText();
    if (m === 'photo') showPhoto();
    if (m === 'barcode') showBarcode();
    if (m === 'search') showSearch();
    if (m === 'quick') showQuick();
    if (m === 'custom') showCustom();
  });

  showSearch();
  return modal;
}

// ====================================================================== Einkaufsliste (F3)
const checkedItems = new Map(); // planId → Set(ref), nur im Arbeitsspeicher

async function openShoppingList(plan) {
  let data;
  try {
    data = await get(`/nutrition/meal-plans/${plan.id}/shopping-list`);
  } catch (err) {
    toastError(err);
    return;
  }
  if (!checkedItems.has(plan.id)) checkedItems.set(plan.id, new Set());
  const checked = checkedItems.get(plan.id);
  const asText = () => [`Einkaufsliste: ${data.title}`, `${dateShort(data.startDate)}–${dateShort(data.endDate)}`, '',
    ...data.groups.flatMap((g) => [g.category, ...g.items.filter((it) => !checked.has(it.ref)).map((it) => `- ${it.name}: ${num(it.grams)} g${it.hint ? ` (${it.hint})` : ''}`), ''])].join('\n');
  const { dialog } = openModal({
    title: 'Einkaufsliste',
    subtitle: `${data.itemCount} Zutaten für ${data.days} Tage · ${dateShort(data.startDate)} – ${dateShort(data.endDate)}`,
    wide: true,
    content: html`<div class="shopping">${data.groups.map((g) => html`<section>
        <h3 class="stat-label">${g.category}</h3>
        <ul>${g.items.map((it) => html`<li><label class="checkbox"><input type="checkbox" data-ref="${it.ref}" ${checked.has(it.ref) ? 'checked' : ''}>
          <span><span class="strong">${it.name}</span> <span class="muted">${num(it.grams)} g${it.hint ? ` · ${it.hint}` : ''}</span></span></label></li>`)}</ul>
      </section>`)}</div>
      <p class="tiny muted mt-12">Mengen auf 5 bzw. 10 g aufgerundet. Abgehakte Zutaten fehlen beim Kopieren und Teilen.</p>`,
    actions: html`
      <button type="button" class="btn" data-print>${icon('file', 'icon icon-sm')} Drucken</button>
      <button type="button" class="btn" data-copy-list>${icon('copy', 'icon icon-sm')} Als Text kopieren</button>
      ${navigator.share ? html`<button type="button" class="btn" data-share-list>${icon('arrow-up-right', 'icon icon-sm')} Teilen</button>` : ''}
      <button type="button" class="btn btn-primary" data-close>Fertig</button>`,
  });
  dialog.addEventListener('change', (e) => {
    const box = e.target.closest('[data-ref]');
    if (!box) return;
    if (box.checked) checked.add(box.dataset.ref);
    else checked.delete(box.dataset.ref);
  });
  dialog.querySelector('[data-copy-list]').addEventListener('click', async () => {
    try {
      await navigator.clipboard.writeText(asText());
      toast('Einkaufsliste kopiert.', 'success');
    } catch {
      downloadBlob(new Blob([asText()], { type: 'text/plain' }), 'einkaufsliste.txt');
    }
  });
  dialog.querySelector('[data-share-list]')?.addEventListener('click', async () => {
    try {
      await navigator.share({ title: 'Einkaufsliste', text: asText() });
    } catch (err) {
      if (err.name !== 'AbortError') toastError(err);
    }
  });
  dialog.querySelector('[data-print]').addEventListener('click', () => {
    document.body.classList.add('print-dialog');
    window.print();
    document.body.classList.remove('print-dialog');
  });
}

function openEntryModal(entry, onSaved) {
  const editable = entry.per100 && entry.grams;
  const { dialog, close } = openModal({
    title: entry.name,
    subtitle: `${num(entry.kcal)} kcal · E ${num(entry.protein, 1)} g · K ${num(entry.carbs, 1)} g · F ${num(entry.fat, 1)} g`,
    content: html`<form class="form" id="entry-form">
      <div class="form-row">
        ${editable ? html`<div class="field"><label for="ef-grams">Menge</label><div class="input-group"><input class="input" id="ef-grams" name="grams" type="number" min="1" max="3000" value="${entry.grams}"><span class="unit">g</span></div></div>` : ''}
        <div class="field"><label for="ef-meal">Mahlzeit</label><select class="select" id="ef-meal" name="meal">${Object.entries(MEALS).map(([k, v]) => html`<option value="${k}" ${k === entry.meal ? 'selected' : ''}>${v}</option>`)}</select></div>
      </div>
      <div data-error></div></form>`,
    actions: html`<button type="button" class="btn btn-danger" data-delete>${icon('trash', 'icon icon-sm')} Löschen</button>
      ${entry.foodRef ? starButton(isFavoriteFood(entry.foodRef), ['data-entry-fav', '1'], isFavoriteFood(entry.foodRef) ? 'Favorit' : 'Merken') : ''}
      <span style="margin-right:auto"></span>
      <button type="button" class="btn" data-close>Abbrechen</button><button type="submit" class="btn btn-primary" form="entry-form">Speichern</button>`,
  });
  const form = $('#entry-form', dialog);
  form.addEventListener('submit', async (e) => {
    e.preventDefault();
    const v = formValues(form);
    try {
      await patch(`/nutrition/log/${entry.id}`, { meal: v.meal, grams: editable ? Number(v.grams) : undefined });
      close();
      onSaved();
    } catch (err) { showFormError($('[data-error]', form), err); }
  });
  dialog.querySelector('[data-entry-fav]')?.addEventListener('click', async (e) => {
    const star = e.currentTarget;
    try {
      const on = await toggleFoodFavorite(entry.foodRef, entry.grams, entry.name);
      star.classList.toggle('is-on', on);
      star.setAttribute('aria-pressed', String(on));
      star.querySelector('span').textContent = on ? 'Favorit' : 'Merken';
      onSaved();
    } catch (err) { toastError(err); }
  });
  dialog.querySelector('[data-delete]').addEventListener('click', async () => {
    try {
      await del(`/nutrition/log/${entry.id}`);
      toast('Eintrag gelöscht.');
      close();
      onSaved();
    } catch (err) { toastError(err); }
  });
}

// ====================================================================== Seite
export async function nutritionPage({ query: q }) {
  const today = todayISO();
  let tab = TABS.some((t) => t.key === q.get('tab')) ? q.get('tab') : 'tagebuch';
  let date = q.get('date') && /^\d{4}-\d{2}-\d{2}$/.test(q.get('date')) ? q.get('date') : today;
  let weekStart = startOfWeek(today);
  let dayData = null;
  let mealPlanDay = 0;
  let showGenerator = false;
  let currentPlan = null;
  let generation = null;
  const meta = await loadNutritionMeta();

  const page = mountPage('nutrition', html`
    ${pageHeader({
      title: 'Ernährung',
      lead: 'Tagebuch, Trinken, KCAL Battery, Essenspläne und Rezepte aus dem Kühlschrank. Dein Kalorienziel passt sich an Training und Ziel an.',
    })}
    <nav class="tabs" role="tablist" aria-label="Bereiche">
      ${TABS.map((t) => html`<button type="button" role="tab" data-tab="${t.key}" aria-selected="${String(t.key === tab)}">${t.label}</button>`)}
    </nav>
    <div data-content>${loadingBlock()}</div>`);
  const content = $('[data-content]', page);
  bindChartTables(page);
  bindExplain(page);

  // ------------------------------------------------------------ Tagebuch
  async function renderDiary() {
    const [day, favs] = await Promise.all([
      get(`/nutrition/day${query({ date })}`),
      loadFavorites(true).catch(() => ({ foods: [], meals: [] })),
    ]);
    dayData = day;
    const { battery: b, targets: t, totals, meals } = dayData;
    const br = t.breakdown;
    const profile = state.user?.profile ?? {};
    render(content, html`
      <div class="row-between wrap" style="margin-bottom:16px">
        <div class="day-nav">
          <button type="button" class="btn btn-icon btn-sm" data-day="-1" aria-label="Vorheriger Tag">${icon('chevron-left', 'icon icon-sm')}</button>
          <span class="label">${relativeDay(date, today) === dateLong(date) ? dateLong(date) : `${relativeDay(date, today)}, ${dateMedium(date)}`}</span>
          <button type="button" class="btn btn-icon btn-sm" data-day="1" aria-label="Nächster Tag" ${date >= today ? 'disabled' : ''}>${icon('chevron-right', 'icon icon-sm')}</button>
          ${date !== today ? html`<button type="button" class="btn btn-sm" data-day="today">Heute</button>` : ''}
        </div>
      </div>

      <div class="grid grid-3">
        <section class="card span-2">
          <div class="card-header"><div><h2>KCAL Battery</h2><div class="sub">Voll zu Tagesbeginn, jede Mahlzeit entlädt sie</div></div>
            <div class="row">${b.remaining < 0 ? status('critical', 'Über dem Ziel') : ''}${explainButton('battery')}</div></div>
          <div class="row wrap" style="gap:28px;align-items:flex-end;margin-bottom:14px">
            <div><div class="stat-label">${b.remaining >= 0 ? 'Noch offen' : 'Darüber'}</div><div class="stat-hero">${num(Math.abs(b.remaining))}<span class="unit">kcal</span></div></div>
            <div><div class="stat-label">Gegessen</div><div class="stat-value">${num(b.intake)}</div></div>
            <div><div class="stat-label">Ziel</div><div class="stat-value">${num(b.target)}</div></div>
          </div>
          ${batteryVisual(b)}
          <div class="mt-8">${batteryStatus(b)}</div>
          <details class="mt-16 small">
            <summary style="cursor:pointer" class="muted">So entsteht dein Tagesziel ${explainButton('kcal-target', 'Formeln und Quellen')}</summary>
            <table class="table mt-8"><tbody>
              <tr><td>Grundumsatz (Mifflin-St Jeor)</td><td class="num">${num(br.bmr)} kcal</td></tr>
              <tr><td>× Alltagsaktivität „${ACTIVITY_LEVELS[profile.activityLevel]?.label ?? '–'}“ (${num(br.pal, 3)})</td><td class="num">${num(br.baseline)} kcal</td></tr>
              <tr><td>+ Training an diesem Tag</td><td class="num">${signed(br.training)} kcal</td></tr>
              <tr><td>+ Ziel „${NUTRITION_GOALS[profile.nutritionGoal]?.label ?? '–'}“</td><td class="num">${signed(br.goalDelta)} kcal</td></tr>
              <tr><td class="strong">= Tagesziel${br.floorApplied ? ' (Mindestgrenze greift)' : ''}</td><td class="num strong">${num(t.kcal)} kcal</td></tr>
            </tbody></table>
            ${br.floorApplied ? html`<p class="tiny muted mt-8">Aus Sicherheitsgründen liegt das Ziel nie unter dem Grundumsatz und nie unter 1.200 kcal.</p>` : ''}
          </details>
        </section>
        <section class="card">
          <div class="card-header"><div><h3>Makronährstoffe</h3><div class="sub">Gegessen / Ziel</div></div></div>
          <div class="stack" style="gap:14px">
            ${[['Eiweiß', totals.protein, t.protein], ['Kohlenhydrate', totals.carbs, t.carbs], ['Fett', totals.fat, t.fat]].map(([label, v, target]) => html`
              <div><div class="row-between small"><span>${label}</span><span class="tabular">${num(v)} / ${num(target)} g</span></div>
              <div class="mt-4">${meter(target ? (v / target) * 100 : 0, { thin: true, level: v > target * 1.1 ? 'warning' : '', label: `${label} ${num(v)} von ${num(target)} g` })}</div></div>`)}
          </div>
          <p class="tiny muted mt-12">Eiweiß richtet sich nach Gewicht und Ziel, Fett ca. 28 % der Kalorien, der Rest Kohlenhydrate.</p>
        </section>
      </div>

      <section class="card mt-16 drinks" data-drinks-box>${loadingBlock('Lädt Getränke …', { size: 'sm' })}</section>

      <section class="card mt-16 fav-card" data-fav-box>${favoritesCard(favs)}</section>

      <div class="grid grid-2 mt-16">
        ${meals.map((m) => html`
          <section class="card meal">
            <div class="meal-head">
              <div><h3>${m.label}</h3><div class="small muted tabular">${num(m.totals.kcal)} kcal · E ${num(m.totals.protein)} g</div></div>
              <div class="row">
                ${m.items.some((it) => it.foodRef) ? starButton(false, ['data-fav-meal', m.key], null) : ''}
                <button type="button" class="btn btn-ghost btn-sm" data-copy="${m.key}" title="Einträge vom Vortag übernehmen">${icon('copy', 'icon icon-sm')} Wie gestern</button>
                <button type="button" class="btn btn-sm" data-add="${m.key}">${icon('plus', 'icon icon-sm')} Hinzufügen</button>
              </div>
            </div>
            ${m.items.length ? html`<ul class="meal-items">${m.items.map((it) => html`
              <li>
                <span class="name"><button type="button" class="btn btn-ghost btn-sm" data-entry="${it.id}" style="padding:0;min-height:0;font-weight:500">${it.name}</button>
                  <div class="sub">${it.grams ? `${num(it.grams)} g · ` : ''}E ${num(it.protein, 1)} · K ${num(it.carbs, 1)} · F ${num(it.fat, 1)}</div></span>
                <span class="kcal">${num(it.kcal)} kcal</span>
                <button type="button" class="btn btn-ghost btn-icon btn-sm" data-remove="${it.id}" aria-label="${it.name} entfernen">${icon('x', 'icon icon-sm')}</button>
              </li>`)}</ul>` : html`<p class="meal-empty">Noch nichts eingetragen.</p>`}
          </section>`)}
      </div>`);
    mountDrinks($('[data-drinks-box]', content), date);
    bindFavoritesCard($('[data-fav-box]', content), { date, onChange: () => renderTab() });
  }

  // ------------------------------------------------------------ Woche
  async function renderWeek() {
    const w = await get(`/nutrition/week${query({ start: weekStart })}`);
    const s = w.summary;
    const t = tokens();
    render(content, html`
      <div class="row-between wrap" style="margin-bottom:16px">
        <div class="day-nav">
          <button type="button" class="btn btn-icon btn-sm" data-week="-1" aria-label="Vorherige Woche">${icon('chevron-left', 'icon icon-sm')}</button>
          <span class="label">${dateShort(w.weekStart)} – ${dateMedium(w.weekEnd)}</span>
          <button type="button" class="btn btn-icon btn-sm" data-week="1" aria-label="Nächste Woche" ${w.weekEnd >= today ? 'disabled' : ''}>${icon('chevron-right', 'icon icon-sm')}</button>
          ${w.weekStart !== startOfWeek(today) ? html`<button type="button" class="btn btn-sm" data-week="today">Diese Woche</button>` : ''}
        </div>
      </div>
      <div class="grid grid-4">
        <div class="card"><div class="stat-label">Wochenbilanz</div><div class="stat-value">${signed(s.balance)}<span class="unit">kcal</span></div>
          <div class="small muted">${s.balance < 0 ? 'Defizit' : s.balance > 0 ? 'Überschuss' : 'ausgeglichen'}</div></div>
        <div class="card"><div class="stat-label">Ø Abweichung pro Tag</div><div class="stat-value">${signed(s.averageDeviation)}<span class="unit">kcal</span></div></div>
        <div class="card"><div class="stat-label">Geschätzte Gewichtsänderung</div><div class="stat-value">${signed(s.estimatedWeightChangeKg, 1)}<span class="unit">kg</span></div>
          <div class="tiny muted">Faustregel: 7.700 kcal ≈ 1 kg</div></div>
        <div class="card"><div class="stat-label">Erfasste Tage</div><div class="stat-value">${s.loggedDays}<span class="unit">von 7</span></div>
          <div class="tiny muted">Nur erfasste Tage zählen zur Bilanz</div></div>
      </div>
      <div class="mt-16">${chartCard({
        id: 'week-chart',
        title: 'Kalorien pro Tag',
        sub: 'Gegessen im Vergleich zum Tagesziel (inkl. Training)',
        height: 'lg',
        legendItems: [{ label: 'Gegessen', color: 'var(--chart-brand)' }, { label: 'Ziel', color: 'var(--text-primary)', shape: 'line' }],
        table: {
          head: ['Tag', 'Gegessen', 'Ziel', 'Abweichung'],
          rows: w.days.map((d) => [`${weekdayShort(d.date)} ${dateShort(d.date)}`, d.logged ? `${num(d.intake)} kcal` : '–', `${num(d.target)} kcal`, d.logged ? `${signed(d.deviation)} kcal` : 'nicht erfasst']),
        },
      })}</div>
      <section class="card mt-16">
        <div class="card-header"><div><h3>KCAL Battery je Tag</h3></div></div>
        <div class="week-rows">${w.days.map((d) => {
          const b = { target: d.target, intake: d.intake, remaining: d.target - d.intake, percent: d.target ? Math.round(((d.target - d.intake) / d.target) * 100) : 0 };
          let st = html`<span class="muted small">nicht erfasst</span>`;
          if (d.future) st = html`<span class="muted small">kommt noch</span>`;
          else if (d.logged && Math.abs(d.deviation) <= d.target * 0.1) st = status('good', `${signed(d.deviation)} kcal`);
          else if (d.logged && d.deviation > 0) st = status('critical', `${signed(d.deviation)} kcal`);
          else if (d.logged) st = status('warning', `${signed(d.deviation)} kcal`);
          return html`<div class="week-row ${d.future ? 'future' : ''}">
            <button type="button" class="btn btn-ghost btn-sm" data-goto-day="${d.date}" style="justify-content:flex-start;padding:0 6px">${weekdayShort(d.date)} ${dateShort(d.date)}</button>
            <div>${d.logged ? batteryVisual(b, { small: true }) : html`<div class="meter meter-neutral thin"></div>`}</div>
            <span class="small tabular">${d.logged ? num(d.intake) : '–'} / ${num(d.target)} kcal</span>
            <span>${st}</span>
          </div>`;
        })}</div>
        <p class="tiny muted mt-12">Grün: höchstens 10 % neben dem Ziel. Gelb: deutlich darunter. Rot: deutlich darüber.</p>
      </section>`);
    barChart($('#week-chart', content), {
      labels: w.days.map((d) => `${weekdayShort(d.date)} ${dateShort(d.date)}`),
      series: [{ label: 'Gegessen', data: w.days.map((d) => (d.logged ? d.intake : null)), color: t.color('--chart-brand') }],
      target: { label: 'Ziel', data: w.days.map((d) => d.target) },
      unit: 'kcal',
    });
  }

  // ------------------------------------------------------------ Essensplan
  function generatorForm(previous = {}, aiStatus = null, favCount = null) {
    return html`<div style="margin-bottom:16px">${aiAccessNotice(aiStatus)}</div>
    <section class="card">
      <div class="card-header"><div><h2>Essensplan generieren</h2><div class="sub">7 Tage, Portionen passend zu deinem Kalorienziel. An Trainingstagen etwas mehr.</div></div></div>
      <form class="form" id="mealplan-form">
        <div class="form-row">
          <div class="field"><label for="mpf-start">Start</label><input class="input" id="mpf-start" type="date" name="startDate" value="${previous.startDate ?? today}" required></div>
          <div class="field"><span class="label" id="mpf-meals">Mahlzeiten pro Tag</span>
            <div class="segmented" role="radiogroup" aria-labelledby="mpf-meals">${[3, 4, 5].map((n) => html`<label><input type="radio" name="mealsPerDay" value="${n}" ${n === (previous.mealsPerDay ?? 4) ? 'checked' : ''}>${n}</label>`)}</div></div>
        </div>
        <div class="field"><span class="label" id="mpf-diet">Ernährungsform</span>
          <div class="segmented" role="radiogroup" aria-labelledby="mpf-diet">${Object.entries(meta.diets).map(([k, v]) => html`<label><input type="radio" name="diet" value="${k}" ${k === (previous.diet ?? 'all') ? 'checked' : ''}>${v}</label>`)}</div></div>
        <div class="field"><span class="label">Ausschließen</span>
          <div class="row wrap" style="gap:14px">${Object.entries(meta.allergens).map(([k, v]) => html`<label class="checkbox"><input type="checkbox" name="exclude" value="${k}" ${(previous.exclude ?? []).includes(k) ? 'checked' : ''}><span>${v}</span></label>`)}</div></div>
        ${favCount ? html`<label class="checkbox"><input type="checkbox" name="favorites" ${previous.favorites === false ? '' : 'checked'}>
          <span><span class="strong">Favoriten einbauen</span><br>${favCount.meals ? `${favCount.meals} Lieblingsgerichte` : ''}${favCount.meals && favCount.foods ? ' und ' : ''}${favCount.foods ? `${favCount.foods} Lieblingslebensmittel` : ''}
            – jede Woche andere, an wechselnden Tagen</span></label>` : ''}
        <div data-error></div>
        <div class="row" style="justify-content:flex-end">
          ${showGenerator ? html`<button type="button" class="btn" data-cancel-generator>Abbrechen</button>` : ''}
          <button type="submit" class="btn btn-primary">Plan generieren</button>
        </div>
      </form>
    </section>`;
  }

  function mealPlanView(plan) {
    const day = plan.days[mealPlanDay] ?? plan.days[0];
    const target = plan.targets.find((x) => x.date === day.date);
    const kcalDiff = day.totals.kcal - target.kcal;
    return html`
      <div class="row-between wrap" style="margin-bottom:16px">
        <div>
          <h2>${plan.title}</h2>
          <div class="small muted">${dateMedium(plan.startDate)} – ${dateMedium(plan.endDate)} · ${meta.diets[plan.params.diet]} · ${plan.params.mealsPerDay} Mahlzeiten
            ${plan.params.exclude.length ? ` · ohne ${plan.params.exclude.map((a) => meta.allergens[a]).join(', ')}` : ''}</div>
        </div>
        <div class="row">${planSourceBadge(plan)}<button type="button" class="btn" data-shopping>${icon('list', 'icon icon-sm')} Einkaufsliste</button>
          <button type="button" class="btn" data-new-plan>${icon('refresh', 'icon icon-sm')} Neu generieren</button></div>
      </div>
      ${plan.fallbackReason ? html`<div class="notice notice-warning" style="margin-bottom:16px">${status('warning', 'Erstellt ohne KI')}<p class="small muted">${plan.fallbackReason} Deshalb hat der Vorlagen-Generator diesen Plan erstellt.</p></div>` : ''}
      <div class="segmented" role="tablist" aria-label="Tag" style="margin-bottom:16px">
        ${plan.days.map((d, i) => html`<button type="button" role="tab" data-plan-day="${i}" aria-selected="${String(i === mealPlanDay)}">${weekdayShort(d.date)} ${dateShort(d.date)}</button>`)}
      </div>
      <div class="grid grid-3" style="align-items:start">
        <div class="span-2 grid grid-2">
          ${day.meals.map((m, i) => html`<section class="card mealplan-meal">
            <div class="row-between"><span class="stat-label">${MEALS[m.meal]}</span><span class="small tabular">${num(m.totals.kcal)} kcal</span></div>
            <div class="row-between" style="align-items:flex-start"><h3>${m.title}</h3>
              ${m.favoriteId ? html`<span class="fav-badge small">${icon('star', 'icon icon-sm')} Lieblingsgericht</span>` : starButton(false, ['data-plan-fav', i], null)}</div>
            <ul class="steps-list">${m.items.map((it) => html`<li><span>${it.name}</span><span class="dur">${num(it.grams)} g · ${num(it.kcal)} kcal</span></li>`)}</ul>
            <div class="row-between">
              <span class="tiny muted">E ${num(m.totals.protein)} g · K ${num(m.totals.carbs)} g · F ${num(m.totals.fat)} g</span>
              <button type="button" class="btn btn-sm" data-apply="${i}" data-apply-date="${day.date}">${icon('plus', 'icon icon-sm')} Ins Tagebuch</button>
            </div>
          </section>`)}
        </div>
        <div class="stack">
          <section class="card">
            <div class="card-header"><div><h3>Tagesziel vs. Plan</h3><div class="sub">${dateLong(day.date)}</div></div></div>
            <table class="table"><tbody>
              <tr><td>Kalorien</td><td class="num">${num(day.totals.kcal)} / ${num(target.kcal)}</td></tr>
              <tr><td>Eiweiß</td><td class="num">${num(day.totals.protein)} / ${num(target.protein)} g</td></tr>
              <tr><td>Kohlenhydrate</td><td class="num">${num(day.totals.carbs)} / ${num(target.carbs)} g</td></tr>
              <tr><td>Fett</td><td class="num">${num(day.totals.fat)} / ${num(target.fat)} g</td></tr>
              ${target.trainingKcal ? html`<tr><td>davon Training</td><td class="num">${num(target.trainingKcal)} kcal</td></tr>` : ''}
            </tbody></table>
            <div class="mt-8">${Math.abs(kcalDiff) <= target.kcal * 0.1 ? status('good', `${signed(kcalDiff)} kcal zum Ziel`) : status('warning', `${signed(kcalDiff)} kcal zum Ziel`)}</div>
          </section>
          <section class="card">
            <div class="card-header"><div><h3>Prüfung</h3><div class="sub">Nährwerte vom Server nachgerechnet</div></div></div>
            ${checksList(plan.validation)}
            <p class="tiny muted mt-12">${plan.notes}</p>
          </section>
        </div>
      </div>`;
  }

  async function renderMealPlan(previous) {
    const { plans } = await get('/nutrition/meal-plans');
    if (!plans.length || showGenerator) {
      const [aiStatus, favs] = await Promise.all([loadAiStatus(), loadFavorites(true).catch(() => ({ foods: [], meals: [] }))]);
      const favCount = favs.meals.length || favs.foods.length ? { meals: favs.meals.length, foods: favs.foods.length } : null;
      render(content, html`${generatorForm(previous, aiStatus, favCount)}
        <p class="small muted mt-12">Die Nährwerte stammen aus der Lebensmitteldatenbank und werden vom Server berechnet – auch wenn die KI die Gerichte auswählt.</p>`);
      bindGenerator(aiStatus);
      return;
    }
    const { plan } = await get(`/nutrition/meal-plans/${plans[0].id}`);
    if (mealPlanDay === 0) {
      const idx = plan.days.findIndex((d) => d.date === today);
      if (idx > 0) mealPlanDay = idx;
    }
    currentPlan = plan;
    render(content, mealPlanView(plan));
  }

  function bindGenerator(aiStatus) {
    const form = $('#mealplan-form', content);
    form.addEventListener('submit', async (e) => {
      e.preventDefault();
      const v = formValues(form);
      const body = {
        startDate: v.startDate,
        diet: v.diet,
        mealsPerDay: Number(v.mealsPerDay),
        exclude: [].concat(v.exclude ?? []),
        favorites: form.favorites ? form.favorites.checked : undefined,
      };
      render(content, progressPanel('Dein Essensplan wird erstellt …', aiStatus?.mode === 'claude'
        ? 'Die KI wählt Mahlzeiten, der Server rechnet die Nährwerte nach und prüft den Plan.'
        : 'Der Vorlagen-Generator wählt Rezepte und skaliert die Portionen …', { sport: 'bike' }));
      const startedAt = Date.now();
      const timer = setInterval(() => updateProgress(content, {}, startedAt), 1000);
      generation = new AbortController();
      content.querySelector('[data-cancel]').addEventListener('click', () => generation?.abort());
      try {
        const last = await streamPost('/nutrition/meal-plans/generate', body, (ev) => {
          if (ev.type === 'progress') updateProgress(content, ev, startedAt);
        }, { signal: generation.signal });
        showGenerator = false;
        mealPlanDay = 0;
        if (last?.plan?.fallbackReason) toast(`Hinweis: ${last.plan.fallbackReason}`, 'info');
        else toast('Essensplan erstellt.', 'success');
        await renderMealPlan();
      } catch (err) {
        await renderMealPlan(body);
        if (err.name === 'AbortError') {
          toast('Generierung abgebrochen.');
        } else {
          showFormError($('[data-error]', content), err);
          if (err.details) $('[data-error]', content).insertAdjacentHTML('beforeend', `<div class="mt-12">${checksList(err.details)}</div>`);
        }
      } finally {
        clearInterval(timer);
        generation = null;
      }
    });
  }

  // ------------------------------------------------------------ Steuerung
  async function renderTab(previous) {
    destroyCharts(content);
    page.querySelectorAll('[data-tab]').forEach((b) => b.setAttribute('aria-selected', String(b.dataset.tab === tab)));
    content.classList.add('is-loading');
    try {
      if (tab === 'tagebuch') await renderDiary();
      else if (tab === 'woche') await renderWeek();
      else if (tab === 'kuehlschrank') {
        // Erst bei Bedarf laden: hält das Haupt-Bundle klein
        const { renderFridge } = await import('./fridge.js');
        await renderFridge(content, { meta });
      }
      else await renderMealPlan(previous);
    } catch (err) {
      toastError(err);
    } finally {
      content.classList.remove('is-loading');
    }
  }

  page.addEventListener('click', async (e) => {
    const el = (sel) => e.target.closest(sel);
    if (el('[data-tab]')) {
      tab = el('[data-tab]').dataset.tab;
      setQuery({ tab });
      return renderTab();
    }
    if (el('[data-day]')) {
      const v = el('[data-day]').dataset.day;
      date = v === 'today' ? today : addDays(date, Number(v));
      if (date > today) date = today;
      setQuery({ tab, date });
      return renderTab();
    }
    if (el('[data-week]')) {
      const v = el('[data-week]').dataset.week;
      weekStart = v === 'today' ? startOfWeek(today) : addDays(weekStart, Number(v) * 7);
      return renderTab();
    }
    if (el('[data-goto-day]')) {
      date = el('[data-goto-day]').dataset.gotoDay;
      tab = 'tagebuch';
      setQuery({ tab, date });
      return renderTab();
    }
    if (el('[data-add]')) {
      openFoodModal({ date, meal: el('[data-add]').dataset.add, sources: meta.foodSources, onSaved: () => renderTab() });
      return undefined;
    }
    if (el('[data-entry]')) {
      const entry = dayData.meals.flatMap((m) => m.items).find((it) => it.id === Number(el('[data-entry]').dataset.entry));
      if (entry) openEntryModal(entry, () => renderTab());
      return undefined;
    }
    if (el('[data-remove]')) {
      try {
        await del(`/nutrition/log/${el('[data-remove]').dataset.remove}`);
        return renderTab();
      } catch (err) { toastError(err); }
      return undefined;
    }
    if (el('[data-copy]')) {
      const meal = el('[data-copy]').dataset.copy;
      try {
        const res = await post('/nutrition/log/copy', { fromDate: addDays(date, -1), toDate: date, meal });
        toast(`${res.added} Einträge vom Vortag übernommen.`, 'success');
        return renderTab();
      } catch (err) { toastError(err); }
      return undefined;
    }
    if (el('[data-fav-meal]')) {
      const meal = el('[data-fav-meal]').dataset.favMeal;
      const items = dayData.meals.find((m) => m.key === meal).items.filter((it) => it.foodRef);
      const saved = await rememberMealDialog({
        suggestedTitle: items.slice(0, 3).map((it) => it.name.split(',')[0]).join(', '),
        meal,
        body: { fromLog: { date, meal } },
      });
      if (saved) renderTab();
      return undefined;
    }
    if (el('[data-plan-fav]')) {
      const day = currentPlan.days[mealPlanDay] ?? currentPlan.days[0];
      const m = day.meals[Number(el('[data-plan-fav]').dataset.planFav)];
      const btn = el('[data-plan-fav]');
      const saved = await rememberMealDialog({
        suggestedTitle: m.title,
        meal: m.meal,
        body: { items: m.items.filter((it) => it.foodRef).map((it) => ({ foodRef: it.foodRef, grams: it.grams })) },
      });
      if (saved) {
        btn.classList.add('is-on');
        btn.setAttribute('aria-pressed', 'true');
      }
      return undefined;
    }
    if (el('[data-plan-day]')) {
      mealPlanDay = Number(el('[data-plan-day]').dataset.planDay);
      render(content, mealPlanView(currentPlan));
      return undefined;
    }
    if (el('[data-apply]')) {
      const btn = el('[data-apply]');
      const plan = currentPlan;
      const planDate = btn.dataset.applyDate;
      const targetDate = planDate <= today ? planDate : today;
      if (planDate > today && !(await confirmDialog({ title: 'Ins heutige Tagebuch?', text: 'Dieser Tag liegt in der Zukunft. Die Mahlzeit wird für heute eingetragen.', confirmLabel: 'Für heute eintragen' }))) return undefined;
      await busy(btn, async () => {
        try {
          const res = await post(`/nutrition/meal-plans/${plan.id}/apply`, { date: planDate, mealIndex: Number(btn.dataset.apply), targetDate });
          toast(`${res.added} Zutaten ins Tagebuch übernommen (${relativeDay(res.date, today)}).`, 'success');
        } catch (err) { toastError(err); }
      });
      return undefined;
    }
    if (el('[data-shopping]')) {
      openShoppingList(currentPlan);
      return undefined;
    }
    if (el('[data-new-plan]')) {
      showGenerator = true;
      return renderTab(currentPlan?.params ? { ...currentPlan.params, startDate: today } : undefined);
    }
    if (el('[data-cancel-generator]')) {
      showGenerator = false;
      return renderTab();
    }
    return undefined;
  });

  await renderTab();
  return () => {
    generation?.abort();
    destroyCharts(page);
  };
}
