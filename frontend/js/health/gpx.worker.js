/**
 * GPX-Dateien von Sportuhren (Garmin, Polar, Suunto, Strava) im Browser auswerten (Erweiterung F16).
 * Wie beim Apple-Health-Import bleibt die Datei im Browser; an den Server geht nur das fertige Training.
 *
 * Gelesen werden Trackpunkte (lat, lon, Zeit, Höhe, Puls aus den Garmin-/Polar-Erweiterungen),
 * daraus Distanz (Haversine), Dauer, Ø-Puls, Höhenmeter und eine vereinfachte Strecke für die Vorschau.
 */

const EARTH_RADIUS_M = 6371008.8;
const toRad = (deg) => (deg * Math.PI) / 180;

/** Abstand zweier Punkte auf der Kugel in Metern (Haversine-Formel). */
export function haversine(a, b) {
  const dLat = toRad(b.lat - a.lat);
  const dLon = toRad(b.lon - a.lon);
  const h = Math.sin(dLat / 2) ** 2 + Math.cos(toRad(a.lat)) * Math.cos(toRad(b.lat)) * Math.sin(dLon / 2) ** 2;
  return 2 * EARTH_RADIUS_M * Math.asin(Math.min(1, Math.sqrt(h)));
}

/** GPX-Typen (frei wählbar je Hersteller) → Sportarten von FitTrack. */
function sportOf(type = '', name = '') {
  const t = `${type} ${name}`.toLowerCase();
  if (/run|lauf|jog|trail/.test(t)) return 'run';
  if (/bik|cycl|rad|ride/.test(t)) return 'bike';
  if (/swim|schwimm/.test(t)) return 'swim';
  if (/walk|hik|wander|geh/.test(t)) return 'walk';
  return null;
}

const tag = (text, name) => {
  const m = text.match(new RegExp(`<(?:\\w+:)?${name}[^>]*>([^<]*)</(?:\\w+:)?${name}>`));
  return m ? m[1].trim() : null;
};

/** Reduziert die Strecke für die Vorschau auf höchstens maxPoints Punkte. */
function simplify(points, maxPoints = 300) {
  if (points.length <= maxPoints) return points.map((p) => [p.lat, p.lon]);
  const step = points.length / maxPoints;
  const out = [];
  for (let i = 0; i < maxPoints; i += 1) out.push([points[Math.floor(i * step)].lat, points[Math.floor(i * step)].lon]);
  const last = points[points.length - 1];
  out.push([last.lat, last.lon]);
  return out;
}

export function parseGpx(text, fileName = 'Datei') {
  if (!/<gpx[\s>]/i.test(text)) throw new Error(`${fileName} ist keine GPX-Datei.`);
  const head = text.slice(0, text.search(/<trkpt/i) > 0 ? text.search(/<trkpt/i) : 4000);
  const name = tag(head, 'name');
  const type = tag(head, 'type');
  const points = [];
  const re = /<trkpt\b([^>]*)>([\s\S]*?)<\/trkpt>|<trkpt\b([^>]*)\/>/gi;
  let m;
  while ((m = re.exec(text))) {
    const attrs = m[1] ?? m[3] ?? '';
    const body = m[2] ?? '';
    const lat = Number(attrs.match(/lat\s*=\s*["']([^"']+)/)?.[1]);
    const lon = Number(attrs.match(/lon\s*=\s*["']([^"']+)/)?.[1]);
    if (!Number.isFinite(lat) || !Number.isFinite(lon)) continue;
    const time = tag(body, 'time');
    const ele = Number(tag(body, 'ele'));
    const hr = Number(tag(body, 'hr') ?? tag(body, 'heartrate'));
    points.push({ lat, lon, time: time ? Date.parse(time) : null, ele: Number.isFinite(ele) ? ele : null, hr: Number.isFinite(hr) && hr > 0 ? hr : null });
  }
  if (points.length < 2) throw new Error(`${fileName} enthält keine Strecke (Trackpunkte).`);

  let distance = 0;
  let ascent = 0;
  for (let i = 1; i < points.length; i += 1) {
    distance += haversine(points[i - 1], points[i]);
    const a = points[i - 1].ele;
    const b = points[i].ele;
    if (a != null && b != null && b > a) ascent += b - a;
  }
  const times = points.map((p) => p.time).filter(Number.isFinite);
  if (times.length < 2) throw new Error(`${fileName} enthält keine Zeitangaben – ohne Dauer lässt sich das Training nicht eintragen.`);
  const start = Math.min(...times);
  const end = Math.max(...times);
  const durationMin = (end - start) / 60000;
  const hrs = points.map((p) => p.hr).filter((h) => h != null);
  const km = distance / 1000;
  // Ohne Typ-Angabe aus der Geschwindigkeit raten
  let sport = sportOf(type, name);
  if (!sport) {
    const kmh = km / (durationMin / 60);
    sport = kmh > 15 ? 'bike' : kmh > 7 ? 'run' : 'walk';
  }
  const startIso = new Date(start).toISOString();
  return {
    file: fileName,
    workout: {
      date: startIso.slice(0, 10),
      start: startIso,
      sport,
      name: name ? name.slice(0, 80) : null,
      durationMin: Math.round(durationMin),
      distanceKm: Math.round(km * 10) / 10,
      kcal: null,
      avgHr: hrs.length ? Math.round(hrs.reduce((s, h) => s + h, 0) / hrs.length) : null,
    },
    stats: { points: points.length, ascentM: Math.round(ascent), maxHr: hrs.length ? Math.max(...hrs) : null },
    route: simplify(points),
  };
}

self.onmessage = async ({ data }) => {
  const results = [];
  const errors = [];
  for (const file of data.files) {
    try {
      if (file.size > 50 * 1024 * 1024) throw new Error(`${file.name} ist größer als 50 MB.`);
      results.push(parseGpx(await file.text(), file.name));
    } catch (err) {
      errors.push(err.message ?? String(err));
    }
  }
  self.postMessage({ type: 'done', results, errors });
};
