/**
 * Dashboard: frei anpassbar (Widgets ein-/ausblenden, Größe, Reihenfolge per Drag & Drop
 * oder Pfeiltasten). Das Layout wird pro Nutzer im Backend gespeichert.
 */
import { $, $$, html, render } from '../lib/dom.js';
import { get, patch, post, put, query } from '../lib/api.js';
import { dateLong } from '../lib/format.js';
import { state } from '../lib/state.js';
import { navigate } from '../lib/router.js';
import { mountPage, pageHeader } from '../ui/layout.js';
import { destroyCharts } from '../ui/charts.js';
import { loadingBlock } from '../ui/components.js';
import { busy, toast, toastError } from '../ui/feedback.js';
import { icon } from '../ui/icons.js';
import { WIDGET_DEFS } from '../widgets/index.js';
import { bindExplain } from '../ui/explain.js';
import { startTour, tourSeen } from '../ui/tour.js';
import { avatarView } from '../ui/avatar.js';
import { paintStreaks } from '../ui/rewards.js';
import { todayISO } from '../../shared/dates.js';
import { addDrink } from './drinks.js';
import { flip } from '../lib/motion.js';
import { DEFAULT_DASHBOARD, WIDGETS } from '../../shared/constants.js';

const SIZE_LABEL = { s: 'S', m: 'M', l: 'L' };
const SIZE_NAME = { s: 'klein', m: 'mittel', l: 'breit' };

export async function dashboardPage() {
  const today = todayISO();
  const main = mountPage('dashboard', html`
    ${pageHeader({
      title: dateLong(today),
      media: html`<a class="avatar-link" href="#/profile" aria-label="Zum Profil">${avatarView(state.user, { size: 'lg' })}</a>`,
      actions: html`<a class="streaks streaks-pill" href="#/profile" aria-label="Deine Serien – zum Profil" data-streaks></a>
        <button type="button" class="btn" data-edit>${icon('sliders', 'icon icon-sm')} Anpassen</button>`,
    })}
    <div data-edit-bar></div>
    <div class="dashboard-grid" data-grid>${loadingBlock('Dashboard wird geladen …')}</div>`);

  paintStreaks();
  const grid = $('[data-grid]', main);
  let data;
  let layout = [];
  let editing = false;
  let dragIndex = null;

  const widgetHref = (id) => WIDGET_DEFS[id].hrefFor?.(data) ?? WIDGET_DEFS[id].href;

  function renderGrid() {
    destroyCharts(grid);
    grid.classList.toggle('editing', editing);
    if (!layout.length) {
      render(grid, html`<div class="card" style="grid-column:1/-1"><div class="empty">${icon('dashboard')}
        <h3>Dein Dashboard ist leer</h3><p>Füge über „Anpassen“ Widgets hinzu.</p></div></div>`);
      return;
    }
    render(grid, layout.map((item, index) => {
      const def = WIDGET_DEFS[item.id];
      const meta = WIDGETS[item.id];
      return html`
        <article class="card widget" data-size="${item.size}" data-index="${index}" data-id="${item.id}"
                 tabindex="0" role="link" aria-label="${meta.title} – Details öffnen" draggable="${editing ? 'true' : 'false'}">
          <div class="widget-tools" role="toolbar" aria-label="${meta.title} anpassen">
            <button type="button" data-move="-1" aria-label="Nach vorne">${icon('chevron-left', 'icon icon-sm')}</button>
            <button type="button" data-move="1" aria-label="Nach hinten">${icon('chevron-right', 'icon icon-sm')}</button>
            ${meta.sizes.map((s) => html`<button type="button" data-resize="${s}" aria-pressed="${String(s === item.size)}" aria-label="Größe ${SIZE_NAME[s]}">${SIZE_LABEL[s]}</button>`)}
            <button type="button" data-remove aria-label="Ausblenden">${icon('x', 'icon icon-sm')}</button>
          </div>
          <div class="widget-head">
            <span class="widget-title">${icon(def.icon)}${meta.title}</span>
            <span class="widget-more">${icon('arrow-up-right', 'icon icon-sm')}</span>
          </div>
          <div class="widget-body">${def.render(data, item.size)}</div>
        </article>`;
    }));
    for (const el of $$('.widget', grid)) {
      const def = WIDGET_DEFS[el.dataset.id];
      def.mount?.(el, data, el.dataset.size);
    }
  }

  function renderEditBar() {
    const bar = $('[data-edit-bar]', main);
    $('[data-edit]', main).innerHTML = editing
      ? `${icon('check', 'icon icon-sm')} Fertig`
      : `${icon('sliders', 'icon icon-sm')} Anpassen`;
    if (!editing) {
      render(bar, '');
      return;
    }
    const hidden = Object.keys(WIDGETS).filter((id) => !layout.some((l) => l.id === id));
    render(bar, html`
      <div class="edit-bar">
        <div class="stack" style="gap:8px">
          <span class="small muted">Ziehe Widgets an eine neue Position oder nutze die Pfeile. S, M und L ändern die Größe.</span>
          ${hidden.length ? html`<div class="widget-add-list">${hidden.map((id) => html`
            <button type="button" class="btn btn-sm" data-add="${id}">${icon('plus', 'icon icon-sm')} ${WIDGETS[id].title}</button>`)}</div>` : ''}
        </div>
        <button type="button" class="btn btn-ghost btn-sm" data-reset>${icon('refresh', 'icon icon-sm')} Standard</button>
      </div>`);
  }

  async function load() {
    grid.classList.add('is-loading');
    try {
      data = await get(`/dashboard${query({ date: today })}`);
      if (!editing) layout = data.layout;
      renderGrid();
    } catch (err) {
      toastError(err);
    } finally {
      grid.classList.remove('is-loading');
    }
  }

  async function saveLayout() {
    try {
      const res = await put('/profile/dashboard', { layout });
      layout = res.layout;
      toast('Dashboard gespeichert.', 'success');
    } catch (err) {
      toastError(err);
    }
  }

  // Änderungen am Layout: Widgets gleiten von ihrer alten an die neue Stelle, statt zu springen
  const relayout = () => flip(grid, '.widget', (el) => el.dataset.id, renderGrid);

  function moveWidget(from, to) {
    if (to < 0 || to >= layout.length || from === to) return;
    const [item] = layout.splice(from, 1);
    layout.splice(to, 0, item);
    relayout();
    $(`.widget[data-index="${to}"]`, grid)?.focus();
  }

  // ---------------------------------------------------------------- Ereignisse
  $('[data-edit]', main).addEventListener('click', async () => {
    if (editing) await saveLayout();
    editing = !editing;
    renderEditBar();
    renderGrid();
  });

  $('[data-edit-bar]', main).addEventListener('click', (e) => {
    const add = e.target.closest('[data-add]');
    if (add) {
      const id = add.dataset.add;
      layout.push({ id, size: WIDGETS[id].sizes.includes('m') ? 'm' : WIDGETS[id].sizes[0] });
      renderEditBar();
      relayout();
    }
    if (e.target.closest('[data-reset]')) {
      layout = structuredClone(DEFAULT_DASHBOARD);
      renderEditBar();
      relayout();
    }
  });

  grid.addEventListener('click', async (e) => {
    const widget = e.target.closest('.widget');
    if (!widget) return;
    const index = Number(widget.dataset.index);

    if (editing) {
      const move = e.target.closest('[data-move]');
      const resize = e.target.closest('[data-resize]');
      if (move) moveWidget(index, index + Number(move.dataset.move));
      if (resize) { layout[index].size = resize.dataset.resize; relayout(); }
      if (e.target.closest('[data-remove]')) { layout.splice(index, 1); renderEditBar(); relayout(); }
      return;
    }

    // Kurzmeldung von der KI formulieren lassen (F10)
    const aiBtn = e.target.closest('[data-briefing-ai]');
    if (aiBtn) {
      e.stopPropagation();
      await busy(aiBtn, async () => {
        try {
          const res = await post('/ai/briefing', { date: today });
          data.briefing = res.briefing;
          renderGrid();
        } catch (err) { toastError(err); }
      });
      return;
    }

    // Trinken: ein Tipp = 250 ml Wasser
    const drinkBtn = e.target.closest('[data-drink-quick]');
    if (drinkBtn) {
      e.stopPropagation();
      await busy(drinkBtn, async () => {
        try {
          const day = await addDrink({ date: today, kind: 'water', ml: 250 });
          data.drinks = { ...data.drinks, ...day };
          renderGrid();
        } catch (err) { toastError(err); }
      });
      return;
    }

    // Einheit direkt im Widget abhaken
    const complete = e.target.closest('[data-complete]');
    if (complete) {
      e.stopPropagation();
      await busy(complete, async () => {
        try {
          await patch(`/training/sessions/${complete.dataset.complete}`, { status: 'done' });
          toast('Training als erledigt markiert.', 'success');
          await load();
        } catch (err) { toastError(err); }
      });
      return;
    }
    if (e.target.closest('a, button')) return;
    navigate(widgetHref(widget.dataset.id));
  });

  grid.addEventListener('keydown', (e) => {
    const widget = e.target.closest('.widget');
    if (!widget || e.target !== widget) return;
    const index = Number(widget.dataset.index);
    if (editing && (e.key === 'ArrowLeft' || e.key === 'ArrowRight')) {
      e.preventDefault();
      moveWidget(index, index + (e.key === 'ArrowLeft' ? -1 : 1));
    } else if (!editing && e.key === 'Enter') {
      navigate(widgetHref(widget.dataset.id));
    }
  });

  // Drag & Drop (Desktop)
  grid.addEventListener('dragstart', (e) => {
    const widget = e.target.closest('.widget');
    if (!editing || !widget) return;
    dragIndex = Number(widget.dataset.index);
    widget.classList.add('dragging');
    e.dataTransfer.effectAllowed = 'move';
    e.dataTransfer.setData('text/plain', widget.dataset.id);
  });
  grid.addEventListener('dragover', (e) => {
    if (!editing || dragIndex == null) return;
    const widget = e.target.closest('.widget');
    if (!widget) return;
    e.preventDefault();
    $$('.drop-target', grid).forEach((w) => w.classList.remove('drop-target'));
    widget.classList.add('drop-target');
  });
  grid.addEventListener('drop', (e) => {
    const widget = e.target.closest('.widget');
    if (!editing || dragIndex == null || !widget) return;
    e.preventDefault();
    moveWidget(dragIndex, Number(widget.dataset.index));
    dragIndex = null;
  });
  grid.addEventListener('dragend', () => {
    dragIndex = null;
    $$('.dragging, .drop-target', grid).forEach((w) => w.classList.remove('dragging', 'drop-target'));
  });

  bindExplain(grid);
  await load();
  // Rundgang beim ersten Login (F12); danach jederzeit im Profil startbar
  if (state.user && !tourSeen(state.user.id)) startTour(state.user.id);
  return () => destroyCharts(grid);
}
