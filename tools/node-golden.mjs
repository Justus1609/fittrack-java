// Referenzdaten aus dem Original (nur reine Module ohne Datenbank).
import crypto from 'node:crypto';
const root = process.argv[2];
const tg = await import(`${root}/server/services/ai/trainingGenerator.js`);
const mg = await import(`${root}/server/services/ai/mealGenerator.js`);
const val = await import(`${root}/server/services/ai/validators.js`);
const calc = await import(`${root}/server/services/calculations.js`);
const ics = await import(`${root}/server/lib/ics.js`);
const { mockFoodProvider } = await import(`${root}/server/services/food/mockProvider.js`);
const { addDays } = await import(`${root}/shared/dates.js`);
const { LEVELS, TRAINING_GOALS, SPORTS, INTENSITIES } = await import(`${root}/shared/constants.js`);
const sha = (v) => crypto.createHash('sha256').update(JSON.stringify(v)).digest('hex');
const START = '2026-11-02';

// 1. Trainingspläne (wie generators.test.js) + Prüfergebnis
const training = {};
for (const goal of Object.keys(TRAINING_GOALS)) for (const level of Object.keys(LEVELS)) for (const n of [3, 4, 5, 6]) {
  const plan = tg.generateTrainingPlan({ goal, level, startDate: START, days: tg.DEFAULT_DAYS[n] });
  training[`${goal}/${level}/${n}`] = { plan: sha(plan), validation: sha(val.validateTrainingPlan(plan)), withExpectations: sha(val.validateTrainingPlan(plan, { weeks: plan.weeks.length, days: tg.DEFAULT_DAYS[n] })) };
}
for (const goal of Object.keys(TRAINING_GOALS).filter((g) => ['run', 'tri'].includes(TRAINING_GOALS[g].family))) for (const level of Object.keys(LEVELS)) for (const n of [3, 4, 5, 6]) for (const offset of [24, 40, 59, 83, 115, 150, 205]) {
  const eventDate = addDays(START, offset);
  const plan = tg.generateTrainingPlan({ goal, level, startDate: START, eventDate, days: tg.DEFAULT_DAYS[n] });
  training[`${goal}/${level}/${n}/${eventDate}`] = { plan: sha(plan), validation: sha(val.validateTrainingPlan(plan)) };
}
// Ein Plan im Klartext zur Fehlersuche
const samplePlan = tg.generateTrainingPlan({ goal: 'half', level: 'intermediate', startDate: START, eventDate: '2027-02-07', days: [1, 3, 5, 6] });

// 2. Essenspläne mit festem Zufall
const lcg = (seed) => () => { seed = (seed * 1664525 + 1013904223) % 4294967296; return seed / 4294967296; };
const catalog = mockFoodProvider.catalog();
const meals = {};
const byRef = new Map(catalog.foods.map((f) => [f.ref, f]));
const enrich = (raw) => ({ ...raw, days: raw.days.map((d) => { const ms = d.meals.map((m) => ({ ...m, items: m.items.map((it) => { const food = byRef.get(it.foodId); return { ...it, food, kcal: (food.per100.kcal * it.grams) / 100, protein: (food.per100.protein * it.grams) / 100 }; }) })); const all = ms.flatMap((m) => m.items); return { ...d, meals: ms, totals: { kcal: all.reduce((s, i) => s + i.kcal, 0), protein: all.reduce((s, i) => s + i.protein, 0) } }; }) });
for (const [diet, exclude] of [['vegan', ['soy']], ['vegetarian', ['nuts', 'lactose']], ['all', []], ['all', ['gluten', 'fish']], ['vegan', []]]) for (const mealsPerDay of [3, 4, 5]) for (const seed of [1, 7, 42]) {
  const days = Array.from({ length: 7 }, (_, i) => ({ date: addDays(START, i), kcal: 1800 + i * 150, protein: 90 + i * 8 }));
  const key = `${diet}/${exclude.join('+')}/${mealsPerDay}/${seed}`;
  try {
    const raw = mg.generateMealPlan({ days, diet, mealsPerDay, exclude }, catalog, lcg(seed));
    meals[key] = { plan: sha(raw), validation: sha(val.validateMealPlan(enrich(raw), { dayTargets: days, diet, exclude })) };
  } catch (e) { meals[key] = { error: e.code ?? e.message }; }
}

// 3. Berechnungen
const calcOut = { bmr: [], targets: [], workoutKcal: [], fitnessAge: [], reference: [], vo2est: [], category: [], energy: [], recommendation: [], planned: [], bmi: [] };
for (const sex of ['male', 'female', 'diverse']) for (const calcBasis of ['average', 'male', 'female', undefined]) for (const [w, h, a] of [[80, 180, 30], [60, 165, 25], [45, 150, 60], [95.5, 191, 47], [70, 175, 17]]) {
  calcOut.bmr.push(calc.basalMetabolicRate({ weightKg: w, heightCm: h, age: a, sex, calcBasis }));
  for (const activityLevel of ['sedentary', 'light', 'moderate', 'very', 'unknown']) for (const goal of ['lose', 'lose_slow', 'maintain', 'gain', 'x']) for (const trainingKcal of [0, 333, 812.4]) {
    calcOut.targets.push(calc.nutritionTargets({ weightKg: w, heightCm: h, age: a, sex, calcBasis, activityLevel, goal, trainingKcal }));
  }
}
for (const sport of [...Object.keys(SPORTS), 'quidditch']) for (const intensity of [...Object.keys(INTENSITIES), undefined, null, 'x']) for (const durationMin of [0, 25, 60, 137]) for (const weightKg of [55, 70, 88.8]) {
  calcOut.workoutKcal.push(calc.estimateWorkoutKcal({ sport, intensity, durationMin, weightKg }));
}
for (const sex of ['male', 'female', 'diverse']) for (const calcBasis of ['average', 'male', 'female']) {
  for (let v = 10; v <= 75; v += 0.7) calcOut.fitnessAge.push(calc.fitnessAge({ vo2max: v, sex, calcBasis }));
  for (let age = 16; age <= 99; age += 1) { calcOut.reference.push(calc.referenceVo2max(age, sex, calcBasis)); calcOut.category.push(calc.fitnessCategory(20 + (age % 40), age, sex, calcBasis)); }
}
for (let age = 16; age <= 90; age += 3) for (const rhr of [38, 50, 61, 75, 99]) calcOut.vo2est.push(calc.estimateVo2maxFromRestingHr(age, rhr));
const opt = [null, 3.5, 6.2, 8, 10.1];
for (const sleepHours of opt) for (const [hrv, hrvBaseline] of [[null, null], [70, 60], [40, 60], [55, null], [62, 61.5]]) for (const [restingHr, restingHrBaseline] of [[null, null], [50, 53], [62, 53], [55, 55.3]]) for (const [loadYesterday, loadToday] of [[0, 0], [90, 0], [200, 150], [45.5, 30]]) {
  calcOut.energy.push(calc.energyLevel({ sleepHours, hrv, hrvBaseline, restingHr, restingHrBaseline, loadYesterday, loadToday }));
}
for (let morning = 0; morning <= 100; morning += 1) for (const loadToday of [0, 37.5, 100, 400]) calcOut.recommendation.push(calc.trainingRecommendation({ morning, loadToday }));
const plannedSets = [[], [{ intensity: 'hart', durationMin: 50 }], [{ intensity: 'locker', durationMin: 40 }, { intensity: 'mittel', durationMin: 30 }], [{ intensity: 'wettkampf', durationMin: 90 }], [{ intensity: 'mittel', durationMin: '45' }]];
for (const p of plannedSets) for (const morning of [5, 25, 50, 75, 95]) calcOut.planned.push(calc.checkPlannedAgainstRecommendation(p, calc.trainingRecommendation({ morning })));
for (const [w, h] of [[80, 180], [64, 170], [101.3, 188]]) calcOut.bmi.push(calc.bmi(w, h));

// 4. Kalenderdatei (DTSTAMP wird im Test maskiert)
const icsText = ics.buildCalendar({ name: 'Halbmarathon, Plan; Test – Ümlaut', events: [
  { uid: 'a@x', date: '2026-11-03', summary: 'Intervalle: 6 × 3 min', description: 'Zeile 1\nZeile 2, mit Komma; und Semikolon. '.repeat(5), category: 'Laufen' },
  { uid: 'b@x', date: '2026-11-05', time: '18:30', durationMin: 45, summary: 'Lockerer Lauf ✓' },
  { uid: 'c@x', date: '2026-12-31', time: '23:50', durationMin: 5, summary: 'Silvester', description: 'ÄÖÜäöüß€ '.repeat(12) },
]}).replace(/DTSTAMP:\d{8}T\d{6}Z/g, 'DTSTAMP:MASKED');

// 5. Lebensmittelsuche
const searches = {};
for (const q of ['hafer', 'Haferflocken', 'milch', 'Käse', 'kase', 'reis gekocht', 'apfel', 'Ei', 'brot', 'xyz', 'tofu', 'nuss', 'Gemüse', '  Joghurt  ']) {
  searches[q] = (await mockFoodProvider.search(q)).map((f) => f.ref);
}

process.stdout.write(JSON.stringify({ training, samplePlan, meals, calc: calcOut, ics: icsText, searches, catalogHash: sha(catalog) }));
