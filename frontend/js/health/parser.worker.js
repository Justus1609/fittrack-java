/**
 * Web Worker: liest den Apple-Health-Export (export.zip oder export.xml) im Hintergrund.
 *
 * Die export.xml kann mehrere GB groß sein. Sie wird deshalb nie komplett geladen,
 * sondern als Datenstrom entpackt und Zeile für Zeile ausgewertet.
 * Ergebnis sind Tageswerte (z. B. Schritte pro Tag) – nur diese gehen an den Server.
 */
import { Unzip, UnzipInflate } from 'fflate';

const RECORD_TYPES = {
  HKQuantityTypeIdentifierBodyMass: 'weight',
  HKQuantityTypeIdentifierBodyFatPercentage: 'body_fat',
  HKQuantityTypeIdentifierRestingHeartRate: 'resting_hr',
  HKQuantityTypeIdentifierHeartRateVariabilitySDNN: 'hrv',
  HKQuantityTypeIdentifierVO2Max: 'vo2max',
  HKQuantityTypeIdentifierStepCount: 'steps',
  HKQuantityTypeIdentifierActiveEnergyBurned: 'active_kcal',
  HKCategoryTypeIdentifierSleepAnalysis: 'sleep',
};

const WORKOUT_TYPES = {
  HKWorkoutActivityTypeRunning: ['run', 'Lauf'],
  HKWorkoutActivityTypeCycling: ['bike', 'Radfahrt'],
  HKWorkoutActivityTypeSwimming: ['swim', 'Schwimmen'],
  HKWorkoutActivityTypeWalking: ['walk', 'Spaziergang'],
  HKWorkoutActivityTypeHiking: ['walk', 'Wanderung'],
  HKWorkoutActivityTypeTraditionalStrengthTraining: ['strength', 'Krafttraining'],
  HKWorkoutActivityTypeFunctionalStrengthTraining: ['strength', 'Funktionelles Krafttraining'],
  HKWorkoutActivityTypeCoreTraining: ['strength', 'Core-Training'],
  HKWorkoutActivityTypeYoga: ['mobility', 'Yoga'],
  HKWorkoutActivityTypeFlexibility: ['mobility', 'Beweglichkeit'],
  HKWorkoutActivityTypePilates: ['mobility', 'Pilates'],
  HKWorkoutActivityTypeCooldown: ['mobility', 'Cool-down'],
  HKWorkoutActivityTypeSwimBikeRun: ['triathlon', 'Triathlon'],
  HKWorkoutActivityTypeHighIntensityIntervalTraining: ['other', 'HIIT'],
  HKWorkoutActivityTypeRowing: ['other', 'Rudern'],
  HKWorkoutActivityTypeElliptical: ['other', 'Crosstrainer'],
};

const ASLEEP = new Set([
  'HKCategoryValueSleepAnalysisAsleep',
  'HKCategoryValueSleepAnalysisAsleepUnspecified',
  'HKCategoryValueSleepAnalysisAsleepCore',
  'HKCategoryValueSleepAnalysisAsleepDeep',
  'HKCategoryValueSleepAnalysisAsleepREM',
]);

const DISTANCE_TO_KM = { km: 1, m: 0.001, mi: 1.609344, yd: 0.0009144 };
const DURATION_TO_MIN = { min: 1, s: 1 / 60, h: 60 };

function attributes(line) {
  const out = {};
  const re = /(\w+)="([^"]*)"/g;
  let m;
  while ((m = re.exec(line))) out[m[1]] = m[2];
  return out;
}

/** "2024-03-01 07:12:00 +0100" → Millisekunden */
function toTime(value) {
  return Date.parse(`${value.slice(0, 10)}T${value.slice(11, 19)}${value.slice(20, 23)}:${value.slice(23, 25)}`);
}

const round1 = (v) => Math.round(v * 10) / 10;

class HealthAggregator {
  constructor(since) {
    this.since = since;
    this.records = 0;
    this.used = 0;
    this.sums = new Map(); // Summen je Tag und Quelle (Schritte, Kalorien, Schlaf)
    this.averages = new Map(); // Mittelwerte je Tag (Ruhepuls, HRV)
    this.latest = new Map(); // letzter Wert je Tag (Gewicht, Körperfett, VO2max)
    this.workouts = [];
    this.current = null;
    this.firstDate = null;
    this.lastDate = null;
  }

  noteDate(date) {
    if (!this.firstDate || date < this.firstDate) this.firstDate = date;
    if (!this.lastDate || date > this.lastDate) this.lastDate = date;
  }

  handleLine(raw) {
    const line = raw.trimStart();
    if (line.startsWith('<Record ')) this.record(line);
    else if (line.startsWith('<Workout ')) this.startWorkout(line);
    else if (line.startsWith('<WorkoutStatistics ')) this.workoutStatistic(line);
    else if (line.startsWith('</Workout>')) this.finishWorkout();
  }

  record(line) {
    this.records += 1;
    const typeStart = line.indexOf('type="') + 6;
    const type = RECORD_TYPES[line.slice(typeStart, line.indexOf('"', typeStart))];
    if (!type) return;
    const a = attributes(line);
    if (type === 'sleep') {
      if (!ASLEEP.has(a.value)) return;
      const date = a.endDate.slice(0, 10); // Schlaf zählt zum Tag des Aufwachens
      if (date < this.since) return;
      const minutes = (toTime(a.endDate) - toTime(a.startDate)) / 60000;
      this.addSum('sleep', date, a.sourceName, minutes);
      return;
    }
    const date = a.startDate.slice(0, 10);
    if (date < this.since) return;
    let value = Number(a.value);
    if (!Number.isFinite(value)) return;

    if (type === 'weight' && a.unit === 'lb') value *= 0.45359237;
    if (type === 'body_fat' && value <= 1) value *= 100; // Anteil 0,18 → 18 %
    if (type === 'active_kcal' && a.unit === 'kJ') value /= 4.184;

    if (type === 'steps' || type === 'active_kcal') this.addSum(type, date, a.sourceName, value);
    else if (type === 'resting_hr' || type === 'hrv') this.addAverage(type, date, value);
    else this.setLatest(type, date, toTime(a.startDate), value);
  }

  addSum(type, date, source, value) {
    const key = `${type}|${date}|${source}`;
    this.sums.set(key, (this.sums.get(key) ?? 0) + value);
    this.used += 1;
    this.noteDate(date);
  }

  addAverage(type, date, value) {
    const key = `${type}|${date}`;
    const entry = this.averages.get(key) ?? { sum: 0, n: 0 };
    entry.sum += value;
    entry.n += 1;
    this.averages.set(key, entry);
    this.used += 1;
    this.noteDate(date);
  }

  setLatest(type, date, time, value) {
    const key = `${type}|${date}`;
    const entry = this.latest.get(key);
    if (!entry || time >= entry.time) this.latest.set(key, { time, value });
    this.used += 1;
    this.noteDate(date);
  }

  startWorkout(line) {
    const a = attributes(line);
    const mapped = WORKOUT_TYPES[a.workoutActivityType] ?? ['other', 'Training'];
    const date = a.startDate?.slice(0, 10);
    const workout = {
      date,
      start: a.startDate,
      sport: mapped[0],
      name: mapped[1],
      durationMin: Number(a.duration) * (DURATION_TO_MIN[a.durationUnit] ?? 1),
      distanceKm: a.totalDistance ? Number(a.totalDistance) * (DISTANCE_TO_KM[a.totalDistanceUnit] ?? 1) : null,
      kcal: a.totalEnergyBurned ? Number(a.totalEnergyBurned) / (a.totalEnergyBurnedUnit === 'kJ' ? 4.184 : 1) : null,
      avgHr: null,
    };
    this.current = date && date >= this.since ? workout : null;
    if (line.trimEnd().endsWith('/>')) this.finishWorkout();
  }

  /** Neuere iOS-Versionen liefern Distanz, Energie und Puls als Unterelemente. */
  workoutStatistic(line) {
    if (!this.current) return;
    const a = attributes(line);
    if (a.type === 'HKQuantityTypeIdentifierActiveEnergyBurned' && a.sum && this.current.kcal == null) {
      this.current.kcal = Number(a.sum) / (a.unit === 'kJ' ? 4.184 : 1);
    } else if (a.type?.startsWith('HKQuantityTypeIdentifierDistance') && a.sum && this.current.distanceKm == null) {
      this.current.distanceKm = Number(a.sum) * (DISTANCE_TO_KM[a.unit] ?? 1);
    } else if (a.type === 'HKQuantityTypeIdentifierHeartRate' && a.average) {
      this.current.avgHr = Number(a.average);
    }
  }

  finishWorkout() {
    const w = this.current;
    this.current = null;
    if (!w || !Number.isFinite(w.durationMin) || w.durationMin <= 0) return;
    this.workouts.push({
      ...w,
      durationMin: Math.round(w.durationMin),
      distanceKm: w.distanceKm != null ? round1(w.distanceKm) : null,
      kcal: w.kcal != null ? Math.round(w.kcal) : null,
      avgHr: w.avgHr != null ? Math.round(w.avgHr) : null,
    });
    this.noteDate(w.date);
  }

  result() {
    const metrics = [];
    // Schritte/Kalorien/Schlaf: pro Tag die Quelle mit dem höchsten Wert nehmen.
    // iPhone und Apple Watch zählen oft dieselben Schritte – Addieren würde doppelt zählen.
    const best = new Map();
    for (const [key, value] of this.sums) {
      const [type, date] = key.split('|');
      const k = `${type}|${date}`;
      best.set(k, Math.max(best.get(k) ?? 0, value));
    }
    for (const [key, value] of best) {
      const [type, date] = key.split('|');
      if (type === 'sleep') metrics.push({ date, type: 'sleep_hours', value: round1(value / 60) });
      else metrics.push({ date, type, value: Math.round(value) });
    }
    for (const [key, { sum, n }] of this.averages) {
      const [type, date] = key.split('|');
      metrics.push({ date, type, value: Math.round(sum / n) });
    }
    for (const [key, { value }] of this.latest) {
      const [type, date] = key.split('|');
      metrics.push({ date, type, value: round1(value) });
    }
    metrics.sort((a, b) => a.date.localeCompare(b.date));

    const counts = {};
    for (const m of metrics) counts[m.type] = (counts[m.type] ?? 0) + 1;
    return {
      metrics,
      workouts: this.workouts,
      stats: { records: this.records, used: this.used, from: this.firstDate, to: this.lastDate, counts, workouts: this.workouts.length },
    };
  }
}

/** Teilt einen Textstrom in Zeilen. */
function lineSplitter(onLine) {
  let rest = '';
  return {
    push(text) {
      const parts = (rest + text).split('\n');
      rest = parts.pop();
      for (const p of parts) onLine(p);
    },
    flush() {
      if (rest) onLine(rest);
      rest = '';
    },
  };
}

async function readXml(file, lines, progress) {
  const reader = file.stream().pipeThrough(new TextDecoderStream()).getReader();
  let read = 0;
  for (;;) {
    const { done, value } = await reader.read();
    if (done) break;
    read += value.length;
    lines.push(value);
    progress(Math.min(1, read / file.size));
  }
}

function readZip(file, lines, progress) {
  return new Promise((resolve, reject) => {
    let found = false;
    let finished = false;
    const decoder = new TextDecoder();
    const unzip = new Unzip((entry) => {
      // Nur die Haupt-Datei lesen (nicht export_cda.xml, Routen oder EKG-Dateien)
      if (found || !/(^|\/)export\.xml$/i.test(entry.name)) return;
      found = true;
      entry.ondata = (err, chunk, final) => {
        if (err) {
          reject(err);
          return;
        }
        lines.push(decoder.decode(chunk, { stream: !final }));
        if (final) finished = true;
      };
      entry.start();
    });
    unzip.register(UnzipInflate);

    (async () => {
      const reader = file.stream().getReader();
      let read = 0;
      for (;;) {
        const { done, value } = await reader.read();
        if (done) break;
        read += value.length;
        unzip.push(value);
        progress(Math.min(1, read / file.size));
        if (finished) break; // Rest des Archivs wird nicht gebraucht
      }
      if (!finished) unzip.push(new Uint8Array(0), true);
      if (!found) reject(new Error('In der ZIP-Datei wurde keine export.xml gefunden. Ist es der Export aus der Health-App?'));
      else if (!finished) reject(new Error('Die export.xml in der ZIP-Datei ist unvollständig.'));
      else resolve();
    })().catch(reject);
  });
}

self.onmessage = async (event) => {
  const { file, since } = event.data;
  const aggregator = new HealthAggregator(since ?? '0000-00-00');
  const lines = lineSplitter((line) => aggregator.handleLine(line));
  let lastPost = 0;
  const progress = (fraction) => {
    const now = Date.now();
    if (now - lastPost > 150 || fraction === 1) {
      lastPost = now;
      self.postMessage({ type: 'progress', progress: fraction, records: aggregator.records });
    }
  };
  try {
    if (/\.xml$/i.test(file.name)) await readXml(file, lines, progress);
    else await readZip(file, lines, progress);
    lines.flush();
    self.postMessage({ type: 'done', result: aggregator.result() });
  } catch (err) {
    self.postMessage({ type: 'error', message: err?.message ?? String(err) });
  }
};
