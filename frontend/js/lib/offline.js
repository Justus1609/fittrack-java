/**
 * Offline-Ansicht (Erweiterung F9): Der zuletzt geöffnete Trainingsplan wird im Cache Storage des Browsers
 * abgelegt, damit er ohne Netz lesbar ist. Nur dieser eine Plan, keine anderen Gesundheitsdaten; beim
 * Abmelden und beim Löschen des Kontos wird er entfernt. API-Antworten selbst speichert der Service Worker nie.
 */
const CACHE = 'fittrack-offline';
const KEY = 'offline/last-plan.json';

const supported = () => typeof caches !== 'undefined' && window.isSecureContext;

export async function saveOfflinePlan(plan) {
  if (!supported()) return;
  try {
    const cache = await caches.open(CACHE);
    const body = JSON.stringify({ savedAt: new Date().toISOString(), plan });
    await cache.put(KEY, new Response(body, { headers: { 'Content-Type': 'application/json' } }));
  } catch {
    // Speicher voll oder privater Modus: dann eben ohne Offline-Ansicht
  }
}

export async function loadOfflinePlan() {
  if (!supported()) return null;
  try {
    const res = await (await caches.open(CACHE)).match(KEY);
    return res ? await res.json() : null;
  } catch {
    return null;
  }
}

export async function clearOffline() {
  if (!supported()) return;
  try {
    await caches.delete(CACHE);
  } catch {
    // nichts zu löschen
  }
}

/** Service Worker nur im gebauten Frontend (Tomcat), nicht im Dev-Server mit Auto-Reload. */
export function registerServiceWorker() {
  if (!('serviceWorker' in navigator) || !window.isSecureContext || process.env.NODE_ENV !== 'production') return;
  window.addEventListener('load', () => {
    navigator.serviceWorker.register('sw.js').catch(() => { /* ohne Offline-Hülle weiter */ });
  });
}
