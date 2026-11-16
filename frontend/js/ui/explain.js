/**
 * „Wie wird das berechnet?“ (Erweiterung F14): Erklärkarten mit Formel und Quelle,
 * erreichbar über ein kleines Info-Symbol neben Energielevel, Fitnessalter, Kalorienziel und KCAL Battery.
 */
import { html } from '../lib/dom.js';
import { openModal } from './feedback.js';
import { icon } from './icons.js';

const TOPICS = {
  energy: {
    title: 'Energielevel',
    lead: 'Wie erholt du heute bist und wie viel Trainingslast möglich ist (Prinzip „Body Battery“).',
    rows: [
      ['Morgenwert', '20 + Schlaf (0–35) + HRV (0–30) + Ruhepuls (0–20) − Belastung von gestern'],
      ['Vergleich', 'HRV und Ruhepuls zählen relativ zu deinem eigenen 28-Tage-Durchschnitt, nicht zu Normwerten'],
      ['Fehlende Werte', 'Fehlt ein Wert, gilt ein neutraler Standard; dann zeigt FitTrack „x von 3 Erholungswerten“'],
      ['Im Tagesverlauf', 'Jedes Training zieht Punkte ab: 1 min locker = 1, mittel = 1,5, hart = 2 Belastungspunkte'],
      ['Empfehlung', 'Tagesbudget = Morgenwert × 1,8 Belastungspunkte; die höchste erlaubte Intensität hängt vom Energielevel ab'],
    ],
    source: 'Eigene Heuristik in Anlehnung an HRV-gesteuertes Training (Plews et al. 2013). „Body Battery“ ist ein Markenbegriff von Garmin.',
  },
  'fitness-age': {
    title: 'Fitnessalter',
    lead: 'Das Alter, in dem deine VO2max genau dem Durchschnitt entspricht.',
    rows: [
      ['Grundlage', 'VO2max (gemessen, z. B. von der Apple Watch) – sonst aus dem Ruhepuls geschätzt'],
      ['Schätzung', 'VO2max ≈ 15,3 × HFmax / HFruhe (Uth et al. 2004), HFmax = 208 − 0,7 × Alter (Tanaka 2001)'],
      ['Vergleich', 'Median-Werte nach Alter und Geschlecht aus dem FRIEND-Register (Kaminsky et al. 2015), dazwischen linear interpoliert'],
      ['Divers', 'Mittelwert der beiden Kurven oder die gewählte Berechnungsgrundlage'],
    ],
    source: 'Kaminsky et al., Mayo Clinic Proceedings 2015; Uth et al., Eur J Appl Physiol 2004.',
  },
  'kcal-target': {
    title: 'Kalorienziel',
    lead: 'Wie viel du heute essen solltest, um dein Ziel zu erreichen.',
    rows: [
      ['Grundumsatz', 'Mifflin-St Jeor: 10 × kg + 6,25 × cm − 5 × Alter + 5 (Männer) bzw. − 161 (Frauen)'],
      ['Alltag', '× Faktor der Alltagsaktivität ohne Sport (1,2 sitzend bis 1,725 sehr aktiv)'],
      ['Training', '+ Trainingskalorien nach MET-Werten, netto (MET − 1), damit der Ruheumsatz nicht doppelt zählt'],
      ['Ziel', '± Zuschlag oder Abzug je nach Ernährungsziel (z. B. −250 kcal „langsam abnehmen“)'],
      ['Sicherheit', 'Nie unter dem Grundumsatz und nie unter 1.200 kcal'],
      ['Makros', 'Eiweiß 1,6–2,0 g pro kg je nach Ziel, Fett ca. 28 % der Kalorien, Rest Kohlenhydrate'],
    ],
    source: 'Mifflin et al., Am J Clin Nutr 1990; Compendium of Physical Activities (Ainsworth et al. 2011).',
  },
  battery: {
    title: 'KCAL Battery',
    lead: 'Zeigt, wie viel von deinem Tagesziel noch offen ist.',
    rows: [
      ['Voll', 'Zu Tagesbeginn: das ganze Kalorienziel ist offen'],
      ['Entladen', 'Jeder Eintrag im Tagebuch zieht seine Kalorien ab'],
      ['Leer', 'Ziel erreicht; darunter zeigt die Battery rot, wie viel du darüber liegst'],
      ['Woche', 'Bilanz nur über erfasste Tage, geschätzte Gewichtsänderung mit 7.700 kcal ≈ 1 kg'],
    ],
    source: 'Faustregel 7.700 kcal pro kg Körperfett (Hall 2008: grobe Näherung, der Körper passt sich an).',
  },
  load: {
    title: 'Trainingslast (akut : chronisch)',
    lead: 'Vergleicht die Belastung der letzten 7 Tage mit dem Durchschnitt der letzten 28 Tage.',
    rows: [
      ['Belastung', 'Minuten × Intensitätsfaktor (locker 1, mittel 1,5, hart 2, Wettkampf 2,2)'],
      ['Verhältnis', 'Ø der letzten 7 Tage ÷ Ø der letzten 28 Tage'],
      ['0,8–1,3', 'Optimaler Bereich: Belastung passt zum Gewohnten'],
      ['> 1,5', 'Deutlich mehr als gewohnt: erhöhtes Verletzungsrisiko'],
    ],
    source: 'Gabbett, Br J Sports Med 2016 („acute:chronic workload ratio“).',
  },
  zones: {
    title: 'Pulszonen',
    lead: 'Persönliche Herzfrequenzbereiche für die Zonen Z1–Z5 der Trainingspläne.',
    rows: [
      ['HFmax', '208 − 0,7 × Alter (Tanaka 2001)'],
      ['Mit Ruhepuls', 'Karvonen: Ruhepuls + Anteil × (HFmax − Ruhepuls)'],
      ['Ohne Ruhepuls', 'Anteil der HFmax'],
      ['Zonen', 'Z1 50–60 %, Z2 60–70 %, Z3 70–80 %, Z4 80–90 %, Z5 90–100 %'],
    ],
    source: 'Karvonen et al. 1957; Tanaka et al., J Am Coll Cardiol 2001.',
  },
  race: {
    title: 'Zielzeit-Prognose',
    lead: 'Schätzt deine Wettkampfzeit aus deinem besten Lauf der letzten 90 Tage.',
    rows: [
      ['Formel', 'T2 = T1 × (D2 / D1)^1,06 (Riegel)'],
      ['Grundlage', 'Läufe ab 3 km mit Dauer und Distanz; die schnellste Prognose zählt'],
      ['Grenzen', 'Je weiter die Wettkampfstrecke vom Bezugslauf entfernt ist, desto gröber die Schätzung'],
    ],
    source: 'Riegel, American Scientist 1981.',
  },
  insights: {
    title: 'Insights',
    lead: 'Wie FitTrack aus deinen Antworten und Körperdaten Muster findet – und warum nicht jeder Unterschied zählt.',
    rows: [
      ['Gruppen', 'Ja/Nein-Fragen teilen die Tage in „Ja“ und „Nein“, Skalen am Median in „hoch“ und „niedrig“'],
      ['Zielwerte', 'Erholung (Energielevel am Morgen), Schlaf, HRV und Ruhepuls am nächsten Morgen – dazu deine Skalenfragen am selben Tag'],
      ['Prozent', 'Unterschied der Mittelwerte im Verhältnis zur Vergleichsgruppe: (Ø Ja − Ø Nein) ÷ Ø Nein'],
      ['Zufall?', 'Permutationstest: Die Antworten werden 2.000-mal zufällig gemischt. Nur wenn der echte Unterschied fast nie zufällig entsteht, zählt er'],
      ['Viele Tests', 'Benjamini-Hochberg-Korrektur über alle Vergleiche (q ≤ 0,1), sonst wären bei vielen Fragen immer ein paar Zufallstreffer dabei'],
      ['Mindestmaß', 'Ab 14 Tagen je Frage, mindestens 5 Tage je Gruppe und einem Effekt von mindestens 0,3 Standardabweichungen (Cohens d)'],
      ['Sicherheit', 'Drei Punkte: q ≤ 0,01 deutlich, ≤ 0,05 wahrscheinlich, ≤ 0,1 erster Hinweis'],
    ],
    source: 'Good, Permutation Tests (2005); Benjamini & Hochberg, J. R. Stat. Soc. B 1995. Ein Zusammenhang ist kein Beweis für Ursache und Wirkung.',
  },
  weight: {
    title: 'Gewichtsprognose',
    lead: 'Wann du dein Zielgewicht beim aktuellen Trend erreichst.',
    rows: [
      ['Trend', 'Ausgleichsgerade (lineare Regression) durch die Gewichtswerte der letzten 28 Tage'],
      ['Prognose', 'Tage bis zum Ziel = (Ziel − Trendwert heute) ÷ Steigung pro Tag'],
      ['Voraussetzung', 'Mindestens vier Werte über eine Woche; das Zielgewicht legst du im Profil fest'],
    ],
    source: 'Einfache Regression; Tagesschwankungen von 1–2 kg durch Wasser sind normal.',
  },
};

/** Kleiner Knopf, der die Erklärkarte öffnet (Ereignis-Delegation über bindExplain). */
export function explainButton(topic, label = 'Wie wird das berechnet?') {
  return html`<button type="button" class="btn btn-ghost btn-icon btn-sm explain-btn" data-explain="${topic}" aria-label="${label}" title="${label}">${icon('info', 'icon icon-sm')}</button>`;
}

export function openExplain(topic) {
  const t = TOPICS[topic];
  if (!t) return;
  openModal({
    title: `Wie wird das berechnet? – ${t.title}`,
    subtitle: t.lead,
    content: html`<table class="table"><tbody>${t.rows.map(([k, v]) => html`<tr><td class="muted nowrap">${k}</td><td>${v}</td></tr>`)}</tbody></table>
      <p class="tiny muted mt-12">${icon('file', 'icon icon-sm')} Quelle: ${t.source}</p>
      <p class="tiny muted">Alle Werte sind Schätzungen und keine medizinische Beratung.</p>`,
    actions: html`<button type="button" class="btn btn-primary" data-close>Verstanden</button>`,
  });
}

/** Einmal pro Seite: Klicks auf [data-explain] öffnen die passende Karte. */
export function bindExplain(root) {
  root.addEventListener('click', (e) => {
    const btn = e.target.closest('[data-explain]');
    if (!btn) return;
    e.preventDefault();
    e.stopPropagation();
    openExplain(btn.dataset.explain);
  });
}
