/**
 * Browser-Smoke-Test (Verbesserung 2): bedient FitTrack in einem echten Chrome wie ein Mensch.
 *
 *   npm run test:browser                                  # http://localhost:8080/fittrack-java/
 *   BASE=http://127.0.0.1:9090/fittrack-java/ npm run test:browser
 *   SHOTS=/tmp/fittrack-shots npm run test:browser        # Screenshots jeder Seite
 *
 * Geprüft wird, was der curl-Test (tools/e2e.sh) nicht sieht: Hash-Routing, Chart.js, Dialoge,
 * Web Worker (GPX), Service Worker und das Nachladen von Chunks unter dem Context-Path.
 * Jeder JavaScript-Fehler und jede Konsolenmeldung „error“ lässt den Test scheitern.
 * Nutzt das installierte Google Chrome (playwright-core lädt keinen eigenen Browser).
 * Legt ein Testkonto an und löscht es am Ende wieder.
 */
import { chromium } from 'playwright-core';
import fs from 'node:fs';
import path from 'node:path';

const BASE = process.env.BASE ?? 'http://localhost:8080/fittrack-java/';
const SHOTS = process.env.SHOTS;
const EMAIL = `browser-${Date.now()}@test.local`;
const PASSWORD = 'Browser-Test-123';

const errors = [];
let passed = 0;
const step = async (name, fn) => {
  try {
    await fn();
    passed += 1;
    console.log(`  ✓ ${name}`);
  } catch (err) {
    errors.push(`${name}: ${err.message.split('\n')[0]}`);
    console.log(`  ✗ ${name}\n      ${err.message.split('\n')[0]}`);
  }
};

const browser = await chromium.launch({ channel: 'chrome', headless: process.env.HEADED !== '1' });
const context = await browser.newContext({ viewport: { width: 1360, height: 900 }, locale: 'de-DE' });
const page = await context.newPage();
page.setDefaultTimeout(15000);
page.on('pageerror', (err) => errors.push(`JavaScript-Fehler: ${err.message}`));
page.on('console', (msg) => {
  // 401 bei /auth/me vor der Anmeldung und abgebrochene Anfragen sind erwartbar
  if (msg.type() === 'error' && !/401|net::ERR_ABORTED|Failed to load resource: the server responded with a status of 4\d\d/.test(msg.text())) {
    errors.push(`Konsole: ${msg.text()}`);
  }
});

const shot = async (name) => {
  if (!SHOTS) return;
  fs.mkdirSync(SHOTS, { recursive: true });
  await page.screenshot({ path: path.join(SHOTS, `${name}.png`), fullPage: true });
};
const go = async (hash) => {
  await page.goto(`${BASE}#${hash}`);
  await page.waitForLoadState('networkidle');
  await page.waitForTimeout(300);
};
const noLoading = () => page.waitForFunction(() => !document.querySelector('.is-loading, .loading-block'), null, { timeout: 20000 });
const closeModal = async () => {
  const close = page.locator('dialog[open] [data-close]').first();
  if (await close.count()) await close.click();
};

console.log(`FitTrack im Browser: ${BASE}`);

await step('Registrierung in zwei Schritten, Wiederherstellungscodes, Rundgang', async () => {
  await go('/register');
  await page.fill('#reg-name', 'Browser Test');
  await page.fill('#reg-email', EMAIL);
  await page.fill('#reg-password', PASSWORD);
  await page.click('[data-submit]');
  await page.fill('#reg-birth', '1992-06-15');
  await page.fill('#reg-height', '178');
  await page.fill('#reg-weight', '74.5');
  await page.check('input[name=sex][value=male]', { force: true });
  await page.check('input[name=consent]', { force: true });
  await page.click('[data-submit]');
  await page.waitForSelector('.recovery-codes li');
  if ((await page.locator('.recovery-codes li').count()) !== 8) throw new Error('nicht 8 Codes');
  await shot('01-wiederherstellungscodes');
  await page.click('dialog[open] .btn-primary[data-close]');
  await page.waitForSelector('.tour-card');
  await shot('02-rundgang');
  for (let i = 0; i < 5; i += 1) await page.click('[data-tour="next"]');
  await page.waitForSelector('.tour', { state: 'detached' });
});

await step('Beispieldaten per Knopf laden', async () => {
  await go('/profile');
  await page.waitForSelector('[data-demo="load"]');
  await page.click('[data-demo="load"]');
  await page.waitForURL(/#\/dashboard/, { timeout: 30000 });
  await noLoading();
});

await step('Dashboard mit Kurzmeldung, Trainingslast und Diagrammen', async () => {
  await go('/dashboard');
  await noLoading();
  await page.waitForSelector('.widget[data-id="briefing"] .briefing-parts li');
  await page.waitForSelector('.widget[data-id="load"]');
  await page.waitForSelector('.widget[data-id="kcal-week"] canvas');
  await shot('03-dashboard');
  await page.click('.widget[data-id="load"] [data-explain]');
  await page.waitForSelector('dialog[open] table');
  await closeModal();
});

await step('Training: Plan in vier Ansichten, Einheit mit Pulszonen, Druckansicht vorhanden', async () => {
  await go('/training');
  await noLoading();
  await page.click('.plan-card');
  await page.waitForSelector('.week-columns');
  for (const view of ['month', 'list', 'overview', 'week']) {
    await page.click(`[data-view="${view}"]`);
    await page.waitForTimeout(250);
  }
  await page.waitForSelector('.print-plan table', { state: 'attached' });
  await shot('04-plan-woche');
  await page.locator('.session-card').first().click();
  await page.waitForSelector('dialog[open] .badge');
  await page.waitForFunction(() => /bpm/.test(document.querySelector('dialog[open]')?.textContent ?? ''));
  await shot('05-einheit-pulszonen');
  await closeModal();
  if (!(await page.locator('[data-act="replan"]').count())) throw new Error('Knopf „Anpassen“ fehlt');
});

await step('Körperdaten: Gewicht mit Trend, Analysen mit Zonen, Trainingslast und Zusammenhängen', async () => {
  await go('/body?metric=weight');
  await noLoading();
  await page.waitForSelector('#metric-chart');
  await shot('06-gewicht');
  await page.click('[data-tab="analysen"]');
  await noLoading();
  await page.waitForSelector('#load-chart');
  await page.waitForSelector('.insights .insight, .card p.small.muted');
  await shot('07-analysen');
  await page.click('[data-tab="import"]');
  await page.waitForSelector('[data-gpx-drop]');
});

await step('GPX-Import im Web Worker mit Streckenskizze', async () => {
  const points = Array.from({ length: 60 }, (_, i) => {
    const t = new Date(Date.UTC(2026, 10, 1, 7, 0, i * 30)).toISOString();
    return `<trkpt lat="${(52.52 + i * 0.0004).toFixed(5)}" lon="${(13.40 + Math.sin(i / 8) * 0.002).toFixed(5)}"><ele>${40 + (i % 7)}</ele><time>${t}</time><extensions><gpxtpx:TrackPointExtension><gpxtpx:hr>${140 + (i % 10)}</gpxtpx:hr></gpxtpx:TrackPointExtension></extensions></trkpt>`;
  }).join('');
  const gpx = `<?xml version="1.0"?><gpx version="1.1" creator="Test"><trk><name>Morgenlauf</name><type>running</type><trkseg>${points}</trkseg></trk></gpx>`;
  await page.setInputFiles('[data-gpx-file]', { name: 'morgenlauf.gpx', mimeType: 'application/gpx+xml', buffer: Buffer.from(gpx) });
  await page.waitForSelector('.gpx-item svg.route');
  await shot('08-gpx');
  await page.click('[data-gpx-upload]');
  await page.waitForFunction(() => /Import abgeschlossen/.test(document.querySelector('[data-gpx-state]')?.textContent ?? ''));
});

await step('Ernährung: Freitext erkennen und übernehmen, zuletzt verwendet, Barcode-Eingabe', async () => {
  await go('/nutrition');
  await noLoading();
  await page.locator('[data-add]').first().click();
  await page.waitForSelector('dialog[open] [data-search]');
  await page.waitForSelector('dialog[open] [data-recent-pick]');
  await page.click('dialog[open] [data-mode="text"]');
  await page.fill('#tf-text', 'Zwei Eier, eine Scheibe Vollkornbrot und 200 g Skyr');
  await page.click('#text-form [type=submit]');
  await page.waitForSelector('.parsed-list li');
  if ((await page.locator('.parsed-list li').count()) !== 3) throw new Error('nicht 3 Lebensmittel erkannt');
  await shot('09-freitext');
  await page.click('[data-save-parsed]');
  await page.waitForSelector('dialog[open]', { state: 'detached' });
  await page.locator('[data-add]').first().click();
  await page.click('dialog[open] [data-mode="barcode"]');
  await page.waitForSelector('#bc-code');
  await closeModal();
});

await step('Essensplan mit Einkaufsliste', async () => {
  await go('/nutrition?tab=essensplan');
  await noLoading();
  await page.click('[data-shopping]');
  await page.waitForSelector('dialog[open] .shopping li');
  await shot('10-einkaufsliste');
  await closeModal();
});

await step('Trinken: Wasser antippen, Ziel und Einträge', async () => {
  await go('/nutrition');
  await noLoading();
  await page.waitForSelector('[data-drinks-box] [data-drink="water"]');
  const before = await page.locator('[data-drinks-box] .stat-value').first().textContent();
  await page.locator('[data-drinks-box] [data-drink="water"]').first().click();
  await page.waitForFunction((old) => document.querySelector('[data-drinks-box] .stat-value')?.textContent !== old, before);
  await shot('10b-trinken');
});

await step('Insights: Muster aus Beispieldaten, Frage hinzufügen, Ja/Nein und Regler beantworten', async () => {
  await go('/insights');
  await page.waitForSelector('[data-checkin] .ci-toggle');
  await page.waitForSelector('[data-hero] .strip-dot');
  const total = await page.locator('[data-checkin] .ci-q').count();
  // Frage über den Dialog mit einer Vorlage ergänzen
  await page.locator('[data-questions] [data-add-question]').click();
  await page.locator('dialog[open] [data-template]').first().click();
  await page.waitForFunction((n) => document.querySelectorAll('[data-checkin] .ci-q').length === n + 1, total);
  await page.locator('.ci-q[data-type="yes_no"] [data-answer="1"]').first().click();
  await page.locator('.ci-range').first().focus();
  await page.keyboard.press('ArrowRight');
  await page.waitForFunction(() => document.querySelector('[data-progress-text]')?.textContent.startsWith('2 von'));
  await page.waitForTimeout(500);
  await go('/insights');
  await page.waitForFunction(() => document.querySelector('[data-progress-text]')?.textContent.startsWith('2 von'));
  if (await page.locator('.ci-toggle[data-value="yes"]').count() !== 1) throw new Error('Ja-Antwort nicht gespeichert');
  await shot('10c-insights');
});

await step('Connect: Einladungslink mit QR-Code, Wetter-Widget oben', async () => {
  await go('/connect');
  await page.waitForSelector('[data-invite]');
  await page.locator('[data-invite]').first().click();
  await page.waitForSelector('dialog[open] [data-invite-url]');
  const url = await page.inputValue('dialog[open] [data-invite-url]');
  if (!/#\/connect\?code=[A-Za-z0-9_-]{12}$/.test(url)) throw new Error(`Einladungslink unerwartet: ${url}`);
  if (!(await page.locator('dialog[open] svg.qr').count())) throw new Error('QR-Code fehlt');
  await page.locator('dialog[open] [data-revoke-invite]').click();
  await page.waitForTimeout(300);
  await page.waitForSelector('.topbar [data-weather]', { state: 'attached' });
  await shot('10d-connect');
});

await step('Kalender verbinden: .ics hochladen, Sporttermin erkannt', async () => {
  await go('/profile?section=calendar');
  await page.waitForSelector('[data-calendar-import] [data-cal-file]', { state: 'attached' });
  const d = new Date(Date.now() + 2 * 86400000);
  const day = `${d.getFullYear()}${String(d.getMonth() + 1).padStart(2, '0')}${String(d.getDate()).padStart(2, '0')}`;
  const ics = `BEGIN:VCALENDAR\r\nVERSION:2.0\r\nBEGIN:VEVENT\r\nUID:s\r\nSUMMARY:Fußballtraining\r\nDTSTART:${day}T190000\r\nDTEND:${day}T203000\r\nRRULE:FREQ=WEEKLY;COUNT=4\r\nEND:VEVENT\r\nEND:VCALENDAR\r\n`;
  await page.setInputFiles('[data-cal-file]', { name: 'smoke.ics', mimeType: 'text/calendar', buffer: Buffer.from(ics) });
  await page.waitForSelector('[data-calendar-import] .cal-sources');
  if (!(await page.locator('[data-calendar-import]').innerText()).includes('Fußballtraining')) throw new Error('Sporttermin nicht erkannt');
  await shot('10e-kalender');
});

await step('Kühlschrank: Zutaten wählen, Rezepte nach offenen Nährwerten, ins Tagebuch', async () => {
  await go('/nutrition?tab=kuehlschrank');
  await page.waitForSelector('[data-fridge-toggle="haehnchenbrust"]');
  for (const id of ['haehnchenbrust', 'reis', 'brokkoli', 'paprika']) {
    const chip = page.locator(`[data-fridge-picker] [data-fridge-toggle="${id}"]`);
    if ((await chip.getAttribute('aria-pressed')) !== 'true') await chip.click();
  }
  // Mahlzeit fest wählen: Vorausgewählt ist die nächste nach Uhrzeit, morgens also das Frühstück
  await page.check('#fridge-form input[name=meal][value=dinner]', { force: true });
  await page.click('#fridge-form [type=submit]');
  await page.waitForSelector('.fridge-recipe');
  await shot('10c-kuehlschrank');
  await page.click('[data-fridge-apply="0"]');
  await page.waitForSelector('.toast-success');
});

await step('Krafttraining mit Sätzen eintragen, Kraft-Fortschritt mit Diagramm', async () => {
  await go('/training');
  await noLoading();
  await page.click('[data-action="workout"]');
  await page.selectOption('#wf-sport', 'strength');
  await page.waitForSelector('[data-ex-name="0"]');
  await page.fill('[data-ex-name="0"]', 'Kniebeuge');
  for (let j = 0; j < 3; j += 1) await page.fill(`[data-set-kg="0:${j}"]`, '60');
  await page.click('[form=workout-form]');
  await page.waitForSelector('dialog[open]', { state: 'detached' });
  await page.waitForSelector('[data-strength] #strength-chart');
  await shot('10d-kraft');
});

await step('Mahlzeit per Foto: ohne KI der Hinweis, mit KI Vorschau und Übernehmen', async () => {
  await go('/nutrition');
  await noLoading();
  await page.locator('[data-add]').first().click();
  await page.click('dialog[open] [data-mode="photo"]');
  await page.waitForSelector('dialog[open] [data-photo] .notice, dialog[open] [data-photo] .status');
  await closeModal();
  // Mit KI-Freigabe (nachgestellt, der Testserver hat keinen API-Key): Foto verkleinern, schicken, Vorschau übernehmen
  let sent = null;
  await page.route('**/api/ai/status', (route) => route.fulfill({ json: { canUseAi: true, mode: 'claude', status: 'approved', tokens: { remaining: 100000 } } }));
  await page.route('**/api/nutrition/photo', (route) => {
    sent = route.request().postDataJSON();
    route.fulfill({ json: { source: 'ai', isFood: true, dish: 'Reis mit Gemüse', confidence: 'mittel', notice: null, unmatched: ['Soße'], items: [
      { text: 'Reis, gut 1 Tasse', foodRef: 'mock:reis', name: 'Reis', grams: 180, per100: { kcal: 130, protein: 2.7, carbs: 28, fat: 0.3 } },
      { text: 'Brokkoli', foodRef: 'mock:brokkoli', name: 'Brokkoli', grams: 120, per100: { kcal: 34, protein: 2.8, carbs: 7, fat: 0.4 } },
    ] } });
  });
  try {
    await page.locator('[data-add]').first().click();
    await page.click('dialog[open] [data-mode="photo"]');
    await page.waitForSelector('#photo-form');
    const picture = await page.screenshot();
    await page.setInputFiles('#photo-form [data-file="gallery"]', { name: 'teller.png', mimeType: 'image/png', buffer: picture });
    await page.waitForSelector('#photo-form [data-preview]:not([hidden])');
    await page.fill('#ph-note', 'halbe Portion');
    await page.click('#photo-form [type=submit]');
    await page.waitForSelector('dialog[open] .parsed-list li');
    if (!sent?.image?.startsWith('data:image/jpeg;base64,')) throw new Error('Foto nicht als JPEG verschickt');
    if (sent.image.length > 1_400_000) throw new Error('Foto nicht verkleinert');
    if (sent.note !== 'halbe Portion') throw new Error('Hinweis fehlt');
    if (!(await page.locator('dialog[open] h3', { hasText: 'Reis mit Gemüse' }).count())) throw new Error('Gericht fehlt');
    await shot('10e-foto');
    await page.click('[data-save-parsed]');
    await page.waitForSelector('dialog[open]', { state: 'detached' });
  } finally {
    await page.unroute('**/api/ai/status');
    await page.unroute('**/api/nutrition/photo');
  }
});

await step('Trainingsplan mit Ort und Wetter: drinnen & draußen, Wetterkarte', async () => {
  // Ortssuche nachgestellt (unabhängig vom Internet); die Vorhersage holt der Server
  await page.route('**/api/weather/places*', (route) => route.fulfill({ json: { places: [
    { name: 'Berlin', region: 'Berlin', country: 'Deutschland', lat: 52.52, lon: 13.41, label: 'Berlin, Deutschland' }] } }));
  try {
    await go('/training/new');
    await page.waitForSelector('#wx-q');
    await page.fill('#wx-q', 'Berlin');
    await page.click('[data-location] [data-place="0"]');
    await page.waitForSelector('.wx-place');
    if (!(await page.locator('input[name=environment][value=both]').isChecked())) throw new Error('„Drinnen & draußen“ nicht vorausgewählt');
    await page.click('input[name=goal][value="10k"]', { force: true });
    await shot('10f-plan-wetter-formular');
    await page.click('#gen-form [type=submit]');
    await page.waitForURL(/#\/training\/plan\//, { timeout: 30000 });
    await page.waitForSelector('.wx-card');
    const days = await page.locator('.wx-strip .wx-day').count();
    if (days && days !== 16) throw new Error(`${days} statt 16 Tage`);
    await shot('10g-plan-wetter');
    await page.click('[data-act="weather-refresh"]');
    await page.waitForSelector('.toast');
  } finally {
    await page.unroute('**/api/weather/places*');
  }
});

await step('Profil: Sicherheit, QR-Code für die Zwei-Faktor-Einrichtung, Kalender-Abo', async () => {
  await go('/profile');
  await page.waitForSelector('[data-sec="totp-on"]');
  await page.click('[data-sec="totp-on"]');
  await page.fill('#pwc', PASSWORD);
  await page.click('dialog[open] [form=pw-confirm]');
  await page.waitForSelector('dialog[open] svg.qr');
  await shot('11-totp-qr');
  await closeModal();
  await page.click('[data-cal="new"]');
  await page.waitForSelector('[data-calendar] .copy-field input');
  // Telegram-Karte: ohne Bot der Hinweis, mit Bot der Knopf zum Verbinden oder das Formular
  await page.waitForSelector('[data-telegram] .notice, [data-telegram] [data-tg="connect"], [data-telegram] #tg-form');
  await shot('12-profil');
});

await step('Profilbild: Avatar gestalten, verdientes Objekt anlegen, Foto zuschneiden, hochladen und löschen', async () => {
  // Speichern schließt den Dialog; danach baut die App Rahmen und Profilseite neu auf (erst dann geht es weiter)
  const saveAndWaitForRebuild = async () => {
    await page.evaluate(() => { document.querySelector('.page').dataset.stale = 'true'; });
    await page.click('dialog[open] [data-save]');
    await page.waitForSelector('.page[data-page="profile"]:not([data-stale]) .profile-hero .avatar-svg');
    if (await page.locator('dialog[open]').count()) throw new Error('Dialog noch offen');
  };
  await go('/profile');
  await page.waitForSelector('.profile-hero .streak-tile');
  await page.click('.profile-hero .btn[data-act="avatar"]');
  await page.waitForSelector('dialog[open] .avatar-editor');
  await page.click('dialog[open] [data-set="hair"][data-value="curly"]');
  await page.click('dialog[open] [data-set="background"][data-value="mint"]');
  // Die Beispieldaten enthalten 14 Tage Tagebuch: Die Cap (7 Tage) ist freigeschaltet, die Krone (26 Wochen Training) nicht
  await page.click('dialog[open] [data-item="cap"]');
  if (!(await page.locator('dialog[open] [data-item="crown"].locked').count())) throw new Error('Krone sollte gesperrt sein');
  await shot('13-avatar-editor');
  await saveAndWaitForRebuild();
  await page.waitForSelector('.sidebar-user .avatar-svg');

  await page.click('.profile-hero .btn[data-act="avatar"]');
  await page.click('dialog[open] [data-mode="photo"]');
  const picture = await page.screenshot(); // irgendein echtes Bild
  await page.setInputFiles('dialog[open] [data-file]', { name: 'foto.png', mimeType: 'image/png', buffer: picture });
  await page.waitForSelector('dialog[open] canvas[data-crop]');
  await page.click('dialog[open] [data-crop-save]');
  await page.waitForFunction(() => document.querySelector('dialog[open] [data-preview] img')?.naturalWidth === 320);
  await shot('14-profilfoto');
  await page.click('dialog[open] [data-photo-delete]');
  await page.click('dialog[open] [data-confirm]');
  await page.waitForFunction(() => !document.querySelector('dialog[open] [data-photo-delete]'));
  await saveAndWaitForRebuild();
});

await step('KI-Coach ohne Freigabe zeigt den gesperrten Zustand', async () => {
  await go('/coach');
  await page.waitForSelector('.empty');
});

await step('Service Worker registriert (App-Hülle offline verfügbar)', async () => {
  await go('/dashboard');
  const ok = await page.evaluate(async () => {
    if (!('serviceWorker' in navigator)) return 'nicht unterstützt';
    const reg = await Promise.race([navigator.serviceWorker.ready, new Promise((r) => setTimeout(() => r(null), 8000))]);
    return reg ? 'ok' : 'nicht bereit';
  });
  if (ok !== 'ok') throw new Error(ok);
});

await step('Testkonto löschen', async () => {
  const status = await page.evaluate(async (password) => (await fetch('api/profile/delete', {
    method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ password }),
  })).status, PASSWORD);
  if (status !== 200) throw new Error(`Status ${status}`);
});

await browser.close();
console.log(`\n${passed} Schritte bestanden, ${errors.length} Fehler`);
for (const e of errors) console.log(`  – ${e}`);
process.exit(errors.length ? 1 : 0);
