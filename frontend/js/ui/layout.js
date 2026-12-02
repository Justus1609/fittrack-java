/** App-Rahmen: Seitenleiste (auf dem Handy: Navigation unten) und Hauptbereich. */
import { $, html, render } from '../lib/dom.js';
import { state, resetState } from '../lib/state.js';
import { post } from '../lib/api.js';
import { navigate } from '../lib/router.js';
import { currentTheme, toggleTheme } from '../lib/theme.js';
import { destroyCharts } from './charts.js';
import { icon } from './icons.js';
import { toastError } from './feedback.js';
import { clearOffline } from '../lib/offline.js';
import { avatarView } from './avatar.js';
import { loadRewards, paintStreaks } from './rewards.js';
import { mountWeatherWidget } from './weather-widget.js';
import { destroyCoachWidget, mountCoachWidget, resetCoachWidget, updateCoachWidget } from './coach-widget.js';

const NAV = [
  { key: 'dashboard', href: '#/dashboard', label: 'Dashboard', icon: 'dashboard' },
  { key: 'training', href: '#/training', label: 'Training', icon: 'dumbbell' },
  { key: 'body', href: '#/body', label: 'Körperdaten', short: 'Körper', icon: 'heart' },
  { key: 'insights', href: '#/insights', label: 'Insights', icon: 'scatter' },
  { key: 'nutrition', href: '#/nutrition', label: 'Ernährung', icon: 'utensils' },
  { key: 'connect', href: '#/connect', label: 'Connect', icon: 'users', desktopOnly: true },
  { key: 'coach', href: '#/coach', label: 'KI-Coach', short: 'Coach', icon: 'message' },
];

export async function logout() {
  try {
    await post('/auth/logout');
  } catch (err) {
    toastError(err);
  }
  await clearOffline();
  resetCoachWidget();
  resetState();
  navigate('/login');
}

function shell() {
  const name = state.user?.profile?.name ?? '';
  return html`
    <div class="app">
      <aside class="sidebar">
        <a class="brand" href="#/dashboard"><span class="brand-mark">${icon('pulse')}</span>FitTrack</a>
        <nav class="nav" aria-label="Hauptnavigation">
          ${NAV.map((n) => html`<a href="${n.href}" data-nav="${n.key}" class="${n.desktopOnly ? 'nav-desktop' : ''}">${icon(n.icon)}${n.short
            ? html`<span class="nav-long">${n.label}</span><span class="nav-short" aria-hidden="true">${n.short}</span>`
            : html`<span>${n.label}</span>`}</a>`)}
        </nav>
        <div class="sidebar-footer">
          <a class="sidebar-user" href="#/profile" aria-label="${name} – zum Profil">
            ${avatarView(state.user, { size: 'md' })}
            <span class="sidebar-user-text"><span class="sidebar-user-name">${name}</span><span class="streaks" data-streaks></span></span>
          </a>
          <nav class="nav" aria-label="Konto">
            ${state.user?.role === 'admin' ? html`<a href="#/admin" class="nav-extra" data-nav="admin">${icon('shield')}<span>Admin</span></a>` : ''}
            <a href="#/profile" data-nav="profile"><span class="nav-avatar">${avatarView(state.user, { size: 'xs' })}</span>${icon('user')}<span>Profil</span></a>
            <a href="#" class="nav-extra" data-action="theme">${icon(currentTheme() === 'dark' ? 'sun' : 'moon')}<span>${currentTheme() === 'dark' ? 'Hell' : 'Dunkel'}</span></a>
            <a href="#" class="nav-extra" data-action="logout">${icon('logout')}<span>Abmelden</span></a>
          </nav>
        </div>
      </aside>
      <main id="main" class="main" tabindex="-1">
        <div class="topbar"><div class="wxw" data-weather></div></div>
        <div id="page-slot"></div>
      </main>
    </div>`;
}

function bindShell(root) {
  root.querySelector('.sidebar').addEventListener('click', (e) => {
    const action = e.target.closest('[data-action]')?.dataset.action;
    if (!action) return;
    e.preventDefault();
    if (action === 'theme') toggleTheme();
    if (action === 'logout') logout();
  });
}

/** Rendert die Seite in den Hauptbereich und markiert den aktiven Menüpunkt. */
export function mountPage(navKey, content) {
  let main = $('#page-slot');
  destroyCharts();
  if (!main) {
    render($('#app'), shell());
    bindShell($('#app'));
    main = $('#page-slot');
    mountWeatherWidget($('[data-weather]'));
    mountCoachWidget($('.app'));
    // Serien in der Seitenleiste: sofort aus dem letzten Stand, dann frisch vom Server
    paintStreaks();
    loadRewards().catch(() => { /* ohne Serien weiter */ });
  }
  updateCoachWidget(navKey);
  document.querySelectorAll('[data-nav]').forEach((a) => {
    if (a.dataset.nav === navKey) a.setAttribute('aria-current', 'page');
    else a.removeAttribute('aria-current');
  });
  // Jede Seite bekommt einen frischen Container: Event-Listener der vorherigen Seite
  // verschwinden mit ihm und sammeln sich nicht am dauerhaften <main> an.
  render(main, html`<div class="page" data-page="${navKey}">${content}</div>`);
  window.scrollTo(0, 0);
  return main.firstElementChild;
}

/** Nach Theme-Wechsel oder Profiländerung den Rahmen neu aufbauen. */
export function resetShell() {
  destroyCharts();
  destroyCoachWidget();
  render($('#app'), '');
}

/** Ganzseitige Ansicht ohne Navigation (Anmeldung). */
export function mountFullPage(content) {
  destroyCharts();
  destroyCoachWidget();
  render($('#app'), content);
  window.scrollTo(0, 0);
  return $('#app');
}

export function pageHeader({ eyebrow, title, lead, actions, media }) {
  return html`
    <header class="page-header">
      <div class="page-header-main">
        ${media ?? ''}
        <div>
          ${eyebrow ? html`<div class="eyebrow">${eyebrow}</div>` : ''}
          <h1>${title}</h1>
          ${lead ? html`<p class="lead">${lead}</p>` : ''}
        </div>
      </div>
      ${actions ? html`<div class="page-actions">${actions}</div>` : ''}
    </header>`;
}
