/**
 * Zwei kleine Webpack-Plugins für den Produktions-Build (ohne zusätzliche Abhängigkeiten):
 *
 * ServiceWorkerPlugin (Erweiterung F9): erzeugt sw.js mit der Liste aller gebauten Dateien
 *   (inkl. Inhalts-Hash). Der Service Worker speichert nur die App-Hülle (HTML, CSS, JS, Icons),
 *   nie API-Antworten. Die Version ändert sich mit jedem Build, alte Caches werden gelöscht.
 *
 * PrecompressPlugin (Verbesserung 6): legt neben jede Text-Datei eine .br- und .gz-Fassung.
 *   Tomcats DefaultServlet liefert sie mit precompressed=true aus – Kompression ohne CPU-Last pro Anfrage.
 */
import crypto from 'node:crypto';
import zlib from 'node:zlib';

const SHELL = /\.(js|css|html|svg|png|ico|webmanifest)$/;
const SKIP = /(\.LICENSE\.txt|\.map|\.gz|\.br|^sw\.js|^404\.html)$/;

export class ServiceWorkerPlugin {
  apply(compiler) {
    const { Compilation, sources } = compiler.webpack;
    compiler.hooks.thisCompilation.tap('ServiceWorkerPlugin', (compilation) => {
      compilation.hooks.processAssets.tap({ name: 'ServiceWorkerPlugin', stage: Compilation.PROCESS_ASSETS_STAGE_SUMMARIZE }, (assets) => {
        const files = Object.keys(assets).filter((f) => SHELL.test(f) && !SKIP.test(f)).sort();
        const hash = crypto.createHash('sha256');
        for (const f of files) hash.update(f).update(assets[f].source());
        const version = hash.digest('hex').slice(0, 12);
        const code = `/* FitTrack Service Worker – automatisch beim Bauen erzeugt (webpack/build/pwa-plugins.js). */
const VERSION = ${JSON.stringify(version)};
const CACHE = 'fittrack-shell-' + VERSION;
const FILES = ${JSON.stringify(['./', ...files])};

self.addEventListener('install', (event) => {
  event.waitUntil(caches.open(CACHE).then((c) => c.addAll(FILES)).then(() => self.skipWaiting()));
});

self.addEventListener('activate', (event) => {
  event.waitUntil(caches.keys()
    .then((keys) => Promise.all(keys.filter((k) => k.startsWith('fittrack-shell-') && k !== CACHE).map((k) => caches.delete(k))))
    .then(() => self.clients.claim()));
});

self.addEventListener('fetch', (event) => {
  const req = event.request;
  const url = new URL(req.url);
  // Nur die App-Hülle: API-Anfragen (Gesundheitsdaten) gehen immer direkt ans Netz und werden nie gespeichert
  if (req.method !== 'GET' || url.origin !== self.location.origin || url.pathname.includes('/api/')) return;
  // Seitenaufruf: erst das Netz (neue Version), offline die gespeicherte App-Hülle
  if (req.mode === 'navigate') {
    event.respondWith(fetch(req).catch(() => caches.match('./', { ignoreSearch: true })));
    return;
  }
  // Dateien mit Hash im Namen ändern sich nie: zuerst aus dem Cache
  if (/\\.[0-9a-f]{8}\\.js$/.test(url.pathname)) {
    event.respondWith(caches.match(req).then((hit) => hit ?? fetch(req)));
    return;
  }
  // Alles andere (style.css, Icons, Manifest) kann sich mit jedem Update ändern: erst das Netz, offline der Cache.
  // Sonst zeigte der erste Aufruf nach einem Update die neue Seite mit dem alten Stylesheet.
  event.respondWith(fetch(req).catch(() => caches.match(req)));
});
`;
        compilation.emitAsset('sw.js', new sources.RawSource(code));
      });
    });
  }
}

export class PrecompressPlugin {
  apply(compiler) {
    const { Compilation, sources } = compiler.webpack;
    compiler.hooks.thisCompilation.tap('PrecompressPlugin', (compilation) => {
      compilation.hooks.processAssets.tap({ name: 'PrecompressPlugin', stage: Compilation.PROCESS_ASSETS_STAGE_OPTIMIZE_TRANSFER }, (assets) => {
        for (const [name, asset] of Object.entries(assets)) {
          if (!/\.(js|css|html|svg|json|webmanifest|txt|ico)$/.test(name) || /\.LICENSE\.txt$/.test(name)) continue;
          const buffer = Buffer.from(asset.source());
          if (buffer.length < 1024) continue;
          const br = zlib.brotliCompressSync(buffer, { params: { [zlib.constants.BROTLI_PARAM_QUALITY]: 11 } });
          const gz = zlib.gzipSync(buffer, { level: 9 });
          if (br.length < buffer.length) compilation.emitAsset(`${name}.br`, new sources.RawSource(br));
          if (gz.length < buffer.length) compilation.emitAsset(`${name}.gz`, new sources.RawSource(gz));
        }
      });
    });
  }
}
