/** Gemeinsamer Zustand im Browser (nur Laufzeit, nichts Sensibles im localStorage). */
import { get } from './api.js';

export const state = {
  user: null,
  trainingMeta: null,
  nutritionMeta: null,
  aiStatus: null,
  /** Promise der persönlichen Pulszonen (Training) */
  zones: null,
  /** Serien und Avatar-Objekte (ui/rewards.js) */
  rewards: null,
};

/** KI-Freigabe, Modus und Tokenverbrauch (bei jedem Aufruf frisch, weil sich das Budget ändert). */
export async function loadAiStatus() {
  state.aiStatus = await get('/ai/status');
  return state.aiStatus;
}

export async function loadTrainingMeta() {
  state.trainingMeta ??= await get('/training/meta');
  return state.trainingMeta;
}

export async function loadNutritionMeta() {
  state.nutritionMeta ??= await get('/nutrition/meta');
  return state.nutritionMeta;
}

export function resetState() {
  state.user = null;
  state.trainingMeta = null;
  state.nutritionMeta = null;
  state.aiStatus = null;
  state.zones = null;
  state.rewards = null;
}
