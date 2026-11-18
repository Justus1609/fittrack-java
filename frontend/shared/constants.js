/**
 * Fachliche Konstanten, die Frontend und Backend gemeinsam nutzen
 * (Bezeichnungen, erlaubte Werte, Grenzwerte für die Validierung).
 */

export const SEXES = {
  male: 'Männlich',
  female: 'Weiblich',
  diverse: 'Divers',
};

/** Für Formeln, die nur männlich/weiblich kennen (z. B. Grundumsatz). */
export const CALC_BASES = {
  average: 'Mittelwert aus beiden Formeln',
  male: 'Männliche Formel',
  female: 'Weibliche Formel',
};

/** Alltagsaktivität OHNE Sport (Sport wird separat über Trainings gezählt). */
export const ACTIVITY_LEVELS = {
  sedentary: { label: 'Überwiegend sitzend', description: 'Bürojob, wenig Bewegung im Alltag', factor: 1.2 },
  light: { label: 'Leicht aktiv', description: 'Viel Stehen oder Gehen, z. B. Verkauf, Lehre', factor: 1.375 },
  moderate: { label: 'Aktiv', description: 'Körperliche Arbeit, z. B. Handwerk, Pflege', factor: 1.55 },
  very: { label: 'Sehr aktiv', description: 'Schwere körperliche Arbeit, z. B. Bau', factor: 1.725 },
};

export const NUTRITION_GOALS = {
  lose: { label: 'Abnehmen', delta: -500, proteinPerKg: 2.0 },
  lose_slow: { label: 'Langsam abnehmen', delta: -250, proteinPerKg: 1.8 },
  maintain: { label: 'Gewicht halten', delta: 0, proteinPerKg: 1.6 },
  gain: { label: 'Muskelaufbau', delta: 300, proteinPerKg: 1.8 },
};

export const METRIC_TYPES = {
  weight: { label: 'Gewicht', unit: 'kg', min: 25, max: 350, decimals: 1 },
  body_fat: { label: 'Körperfett', unit: '%', min: 2, max: 70, decimals: 1 },
  resting_hr: { label: 'Ruhepuls', unit: 'bpm', min: 25, max: 150, decimals: 0 },
  hrv: { label: 'HRV', unit: 'ms', min: 5, max: 300, decimals: 0 },
  vo2max: { label: 'VO2max', unit: 'ml/kg/min', min: 10, max: 95, decimals: 1 },
  sleep_hours: { label: 'Schlaf', unit: 'h', min: 0, max: 16, decimals: 1 },
  steps: { label: 'Schritte', unit: '', min: 0, max: 150000, decimals: 0 },
  active_kcal: { label: 'Aktive Kalorien', unit: 'kcal', min: 0, max: 10000, decimals: 0 },
};

export const SPORTS = {
  run: 'Laufen',
  bike: 'Radfahren',
  swim: 'Schwimmen',
  brick: 'Koppeltraining',
  strength: 'Krafttraining',
  mobility: 'Mobilität',
  walk: 'Gehen & Wandern',
  triathlon: 'Triathlon',
  other: 'Sonstiges',
};

export const INTENSITIES = {
  locker: { label: 'Locker', zone: 'Z1–Z2', loadFactor: 1.0 },
  mittel: { label: 'Mittel', zone: 'Z3', loadFactor: 1.5 },
  hart: { label: 'Hart', zone: 'Z4–Z5', loadFactor: 2.0 },
  wettkampf: { label: 'Wettkampf', zone: 'Z4–Z5', loadFactor: 2.2 },
};

export const SESSION_STATUS = {
  planned: 'Geplant',
  done: 'Erledigt',
  skipped: 'Ausgelassen',
};

/** Wo trainiert wird (Trainingsplan): bei „draußen“ prüft FitTrack das Wetter. */
export const TRAINING_PLACES = {
  both: 'Drinnen & draußen',
  outdoor: 'Nur draußen',
  indoor: 'Nur drinnen',
};

export const TRAINING_GOALS = {
  '5k': { label: '5 km Lauf', family: 'run', defaultWeeks: 8, raceKm: 5 },
  '10k': { label: '10 km Lauf', family: 'run', defaultWeeks: 10, raceKm: 10 },
  half: { label: 'Halbmarathon', family: 'run', defaultWeeks: 12, raceKm: 21.1 },
  marathon: { label: 'Marathon', family: 'run', defaultWeeks: 16, raceKm: 42.2 },
  tri_sprint: { label: 'Triathlon Sprint (0,75 / 20 / 5 km)', family: 'tri', defaultWeeks: 12 },
  tri_olympic: { label: 'Triathlon Olympisch (1,5 / 40 / 10 km)', family: 'tri', defaultWeeks: 16 },
  fitness: { label: 'Allgemeine Fitness', family: 'fitness', defaultWeeks: 8 },
  strength: { label: 'Kraftaufbau', family: 'strength', defaultWeeks: 8 },
  mix: { label: 'Individuell', family: 'mix', defaultWeeks: 8 },
};

export const LEVELS = {
  beginner: 'Einsteiger',
  intermediate: 'Fortgeschritten',
  advanced: 'Ambitioniert',
};

export const MEALS = {
  breakfast: 'Frühstück',
  lunch: 'Mittagessen',
  dinner: 'Abendessen',
  snack: 'Snacks',
};

export const DIETS = {
  all: 'Alles',
  vegetarian: 'Vegetarisch',
  vegan: 'Vegan',
};

export const ALLERGENS = {
  lactose: 'Laktose',
  gluten: 'Gluten',
  nuts: 'Nüsse',
  fish: 'Fisch & Meeresfrüchte',
  egg: 'Ei',
  soy: 'Soja',
};

export const WEEKDAYS = ['Mo', 'Di', 'Mi', 'Do', 'Fr', 'Sa', 'So'];
export const WEEKDAYS_LONG = ['Montag', 'Dienstag', 'Mittwoch', 'Donnerstag', 'Freitag', 'Samstag', 'Sonntag'];

/** Verfügbare Dashboard-Widgets und ihre erlaubten Größen. */
export const WIDGETS = {
  briefing: { title: 'Dein Coach heute', sizes: ['m', 'l'] },
  checkin: { title: 'Tages-Check-in', sizes: ['s', 'm'] },
  connect: { title: 'Gemeinsam trainieren', sizes: ['s', 'm'] },
  energy: { title: 'Energielevel', sizes: ['s', 'm'] },
  kcal: { title: 'KCAL Battery', sizes: ['s', 'm'] },
  today: { title: 'Training heute', sizes: ['m', 'l'] },
  'kcal-week': { title: 'Kalorien diese Woche', sizes: ['m', 'l'] },
  'training-week': { title: 'Trainingswoche', sizes: ['m', 'l'] },
  load: { title: 'Trainingslast', sizes: ['s', 'm'] },
  goal: { title: 'Ziel-Countdown', sizes: ['s', 'm'] },
  weight: { title: 'Gewicht', sizes: ['s', 'm', 'l'] },
  'fitness-age': { title: 'Fitnessalter', sizes: ['s', 'm'] },
  macros: { title: 'Makros heute', sizes: ['m', 'l'] },
  drinks: { title: 'Trinken', sizes: ['s', 'm'] },
  sleep: { title: 'Schlaf', sizes: ['s', 'm'] },
  'resting-hr': { title: 'Ruhepuls & HRV', sizes: ['s', 'm'] },
  steps: { title: 'Schritte', sizes: ['s', 'm'] },
};

export const DEFAULT_DASHBOARD = [
  { id: 'briefing', size: 'l' },
  { id: 'energy', size: 'm' },
  { id: 'kcal', size: 'm' },
  { id: 'today', size: 'm' },
  { id: 'checkin', size: 's' },
  { id: 'connect', size: 's' },
  { id: 'kcal-week', size: 'l' },
  { id: 'training-week', size: 'm' },
  { id: 'load', size: 's' },
  { id: 'goal', size: 's' },
  { id: 'weight', size: 'm' },
  { id: 'fitness-age', size: 's' },
  { id: 'macros', size: 'm' },
  { id: 'drinks', size: 's' },
  { id: 'sleep', size: 's' },
  { id: 'resting-hr', size: 's' },
  { id: 'steps', size: 's' },
];
