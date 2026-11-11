/**
 * Hell/Dunkel: folgt standardmäßig dem Betriebssystem, kann aber umgeschaltet werden.
 * Die Wahl wird in localStorage gespeichert (keine personenbezogenen Daten).
 */
const KEY = 'fittrack-theme';
const media = window.matchMedia('(prefers-color-scheme: dark)');

export function currentTheme() {
  return document.documentElement.dataset.theme || (media.matches ? 'dark' : 'light');
}

function announce() {
  window.dispatchEvent(new CustomEvent('themechange', { detail: currentTheme() }));
}

export function toggleTheme() {
  const next = currentTheme() === 'dark' ? 'light' : 'dark';
  document.documentElement.dataset.theme = next;
  try { localStorage.setItem(KEY, next); } catch { /* ignorieren */ }
  announce();
}

export function initTheme() {
  media.addEventListener('change', () => {
    if (!document.documentElement.dataset.theme) announce();
  });
}
