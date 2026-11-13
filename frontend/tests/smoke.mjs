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
