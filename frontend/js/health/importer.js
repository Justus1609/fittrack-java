/** Steuert den Apple-Health-Import: Datei im Worker auswerten, dann in Paketen hochladen. */
import { post } from '../lib/api.js';

/**
 * @param {File} file export.zip oder export.xml
 * @param {object} options { since: 'YYYY-MM-DD', onProgress(fraction, records) }
 */
export function parseHealthFile(file, { since, onProgress } = {}) {
  return new Promise((resolve, reject) => {
    const worker = new Worker(new URL('./parser.worker.js', import.meta.url));
    worker.onmessage = ({ data }) => {
      if (data.type === 'progress') onProgress?.(data.progress, data.records);
      if (data.type === 'done') { worker.terminate(); resolve(data.result); }
      if (data.type === 'error') { worker.terminate(); reject(new Error(data.message)); }
    };
    worker.onerror = (e) => {
      worker.terminate();
      reject(new Error(e.message || 'Die Datei konnte nicht gelesen werden.'));
    };
    worker.postMessage({ file, since });
  });
}

const chunk = (items, size) => Array.from({ length: Math.ceil(items.length / size) }, (_, i) => items.slice(i * size, (i + 1) * size));

/** Lädt die zusammengefassten Daten in Paketen hoch (kleine Anfragen, Fortschritt sichtbar). */
export async function uploadHealthData({ metrics, workouts }, { onProgress } = {}) {
  const batches = [
    ...chunk(metrics, 4000).map((m) => ({ metrics: m, workouts: [] })),
    ...chunk(workouts, 1000).map((w) => ({ metrics: [], workouts: w })),
  ];
  const total = {
    metrics: { inserted: 0, updated: 0, skipped: 0, invalid: 0 },
    workouts: { inserted: 0, duplicates: 0, invalid: 0 },
    sessionsCompleted: 0,
  };
  for (let i = 0; i < batches.length; i += 1) {
    const { result } = await post('/health/import', batches[i]);
    for (const k of Object.keys(total.metrics)) total.metrics[k] += result.metrics[k];
    for (const k of Object.keys(total.workouts)) total.workouts[k] += result.workouts[k];
    total.sessionsCompleted += result.sessionsCompleted;
    onProgress?.((i + 1) / batches.length);
  }
  return total;
}
