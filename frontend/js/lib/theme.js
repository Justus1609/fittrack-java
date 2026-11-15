/**
 * Hell/Dunkel: folgt standardmäßig dem Betriebssystem, kann aber umgeschaltet werden.
 * Die Wahl wird in localStorage gespeichert (keine personenbezogenen Daten).
 */
const KEY = 'fittrack-theme';
const media = window.matchMedia('(prefers-color-scheme: dark)');

export function currentTheme() {
  return document.documentElement.dataset.theme || (media.matches ? 'dark' : 'light');
}

/**
 * Meldet den Wechsel. Zuhörer können per waitUntil(promise) mitteilen, wann ihre Ansicht neu
 * aufgebaut ist – erst dann wird überblendet (höchstens 600 ms warten).
 */
function announce() {
  const pending = [];
  window.dispatchEvent(new CustomEvent('themechange', {
    detail: { theme: currentTheme(), waitUntil: (promise) => pending.push(promise) },
  }));
  const settled = Promise.allSettled(pending);
  return Promise.race([settled, new Promise((r) => { setTimeout(r, 600); })]);
}

const reduceMotion = () => window.matchMedia('(prefers-reduced-motion: reduce)').matches;

export function toggleTheme() {
  const next = currentTheme() === 'dark' ? 'light' : 'dark';
  const apply = () => {
    document.documentElement.dataset.theme = next;
    try { localStorage.setItem(KEY, next); } catch { /* ignorieren */ }
    return announce();
  };
  // Kein harter Helligkeitssprung: alte und neue Ansicht weich überblenden (style.css: ::view-transition)
  if (typeof document.startViewTransition !== 'function' || reduceMotion()) {
    apply();
    return;
  }
  // Während der Überblendung keine zusätzliche Einblend-Bewegung der Seite
  const root = document.documentElement;
  root.classList.add('theme-switching');
  const transition = document.startViewTransition(apply);
  transition.ready.catch(() => { /* übersprungen, Wechsel ist trotzdem erfolgt */ });
  transition.finished.catch(() => {}).finally(() => root.classList.remove('theme-switching'));
}

export function initTheme() {
  media.addEventListener('change', () => {
    if (!document.documentElement.dataset.theme) announce();
  });
}
