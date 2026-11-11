/** GPX-Import (F16): Dateien im Worker auswerten, als Training hochladen, Strecke als SVG zeichnen. */
import { post } from '../lib/api.js';
import { raw } from '../lib/dom.js';

export function parseGpxFiles(files) {
  return new Promise((resolve, reject) => {
    const worker = new Worker(new URL('./gpx.worker.js', import.meta.url));
    worker.onmessage = ({ data }) => {
      worker.terminate();
      resolve(data);
    };
    worker.onerror = (e) => {
      worker.terminate();
      reject(new Error(e.message || 'Die Datei konnte nicht gelesen werden.'));
    };
    worker.postMessage({ files: [...files] });
  });
}

/** Lädt die erkannten Trainings hoch; passende Plan-Einheiten werden dabei abgehakt. */
export async function uploadGpxWorkouts(results) {
  const { result } = await post('/health/import', { source: 'gpx', metrics: [], workouts: results.map((r) => r.workout) });
  return result;
}

/** Strecke als kleine SVG-Skizze (ohne Kartenkacheln, daher ohne externe Anfragen). */
export function routeSvg(route, { width = 160, height = 110 } = {}) {
  if (!route?.length) return '';
  const lats = route.map((p) => p[0]);
  const lons = route.map((p) => p[1]);
  const midLat = (Math.min(...lats) + Math.max(...lats)) / 2;
  const kx = Math.cos((midLat * Math.PI) / 180); // Längengrade werden zum Pol hin schmaler
  const xs = lons.map((l) => l * kx);
  const minX = Math.min(...xs);
  const maxX = Math.max(...xs);
  const minY = Math.min(...lats);
  const maxY = Math.max(...lats);
  const pad = 6;
  const scale = Math.min((width - 2 * pad) / (maxX - minX || 1), (height - 2 * pad) / (maxY - minY || 1));
  const pts = route.map((p, i) => `${(pad + (xs[i] - minX) * scale).toFixed(1)},${(height - pad - (p[0] - minY) * scale).toFixed(1)}`);
  const [sx, sy] = pts[0].split(',');
  const [ex, ey] = pts[pts.length - 1].split(',');
  return raw(`<svg class="route" viewBox="0 0 ${width} ${height}" width="${width}" height="${height}" role="img" aria-label="Streckenverlauf">
    <polyline points="${pts.join(' ')}" fill="none" stroke="var(--series-1)" stroke-width="2.5" stroke-linejoin="round" stroke-linecap="round"/>
    <circle cx="${sx}" cy="${sy}" r="4" fill="var(--status-good)"/><circle cx="${ex}" cy="${ey}" r="4" fill="var(--text-primary)"/></svg>`);
}
