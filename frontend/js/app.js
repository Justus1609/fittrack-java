/**
 * FitTrack – Einstiegspunkt des Frontends.
 * Lädt die Sitzung, registriert die Seiten und startet den Router.
 */
import { $, html, render } from './lib/dom.js';
import { get, onUnauthorized } from './lib/api.js';
import { state, resetState } from './lib/state.js';
import { navigate, resolve, route, setGuard, startRouter } from './lib/router.js';
import { initTheme } from './lib/theme.js';
import { resetShell } from './ui/layout.js';
import { resetCoachChat } from './ui/coach-chat.js';
import { loginPage, registerPage } from './pages/auth.js';
import { dashboardPage } from './pages/dashboard.js';
import { trainingPage, planPage } from './pages/training.js';
import { bodyPage } from './pages/body.js';
import { nutritionPage } from './pages/nutrition.js';
import { profilePage } from './pages/profile.js';
import { coachPage } from './pages/coach.js';
import { adminPage } from './pages/admin.js';
import { clearOffline, loadOfflinePlan, registerServiceWorker } from './lib/offline.js';
import { offlinePage } from './pages/offline.js';

route('/login', loginPage, { public: true });
route('/register', registerPage, { public: true });
route('/dashboard', dashboardPage);
route('/training', trainingPage);
route('/training/new', async (ctx) => (await import('./pages/training-generator.js')).generatorPage(ctx));
route('/training/plan/:id', planPage);
route('/body', bodyPage);
route('/connect', async (ctx) => (await import('./pages/connect.js')).connectPage(ctx));
route('/insights', async (ctx) => (await import('./pages/insights.js')).insightsPage(ctx));
route('/nutrition', nutritionPage);
route('/profile', profilePage);
route('/coach', coachPage);
route('/admin', adminPage);

// Nur angemeldete Nutzer sehen die App; angemeldete Nutzer brauchen keine Login-Seite.
setGuard((options) => {
  if (options.public && state.user) {
    navigate('/dashboard', { replace: true });
    return false;
  }
  if (!options.public && !state.user) {
    navigate('/login', { replace: true });
    return false;
  }
  return true;
});

onUnauthorized(() => {
  clearOffline();
  resetCoachChat();
  resetState();
  resetShell();
  navigate('/login');
});

async function main() {
  initTheme();
  window.addEventListener('themechange', (e) => {
    if (state.user) resetShell();
    e.detail.waitUntil(resolve());
  });
  try {
    state.user = (await get('/auth/me')).user;
  } catch (err) {
    // Offline (F9): zuletzt geöffneten Plan zeigen, falls gespeichert
    const saved = await loadOfflinePlan();
    if (saved) {
      offlinePage(saved);
      window.addEventListener('online', () => window.location.reload(), { once: true });
      return;
    }
    render($('#app'), html`<div class="boot"><p><strong>Keine Verbindung zum Server.</strong></p><p class="muted small">${err.message}</p></div>`);
    return;
  }
  startRouter();
}

registerServiceWorker();
main();
