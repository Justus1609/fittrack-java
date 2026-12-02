/**
 * Ladeanzeigen mit Charakter:
 *
 *  - raceTrack(): Fortschrittsbalken als Rennstrecke. Ein Läufer, Radfahrer oder Schwimmer bewegt sich mit dem
 *    Fortschritt von links nach rechts – auf der Straße zur Zielflagge, über die Straße zur Ziellinie oder durchs
 *    Wasser zur Boje. setRaceProgress() setzt den Stand.
 *  - miniRunner(): minimalistischer Läufer für einfache Ladezustände (Seitenwechsel, Karten, Start der App).
 *
 * Bewegung: Jeder Sportler ist ein kleines Skelett (Hüfte, Knie, Knöchel, Schulter, Ellbogen, Hand). Für jedes Bild
 * berechnet der Animator die Gelenke neu (Vorwärtskinematik; beim Radfahrer stehen die Füße per 2-Gelenk-Kinematik
 * exakt auf den Pedalen) und setzt nur Pfade und SVG-Attribute. Bewusst keine CSS-Transformationen auf SVG-Gruppen:
 * Deren Drehpunkte setzen Browser unterschiedlich um (Safari), Attribute dagegen überall gleich.
 *
 * Bei „Bewegung reduzieren“ im System bleibt jede Figur in einer Pose stehen. Alles ist fest im Code stehendes SVG.
 */
import { html, raw } from '../lib/dom.js';

// ------------------------------------------------------------------ Farben
const SKIN = '#f1bf96';
const SKIN_FAR = '#d6a17b';
const KIT = '#ceff00'; // Trikot, Helm, Badekappe in der Markenfarbe
const KIT_EDGE = '#86ab00';
const DARK = '#253048'; // Hose, Schuhe, Haare
const INK = 'currentColor'; // Rad, Fahnenstangen: schwarz im hellen, hell im dunklen Modus

// ------------------------------------------------------------------ Mathe
const TAU = Math.PI * 2;
const rad = (deg) => (deg * Math.PI) / 180;
/** Richtung für einen Winkel „von senkrecht nach unten, positiv nach vorn (rechts)“. */
const down = (deg) => [Math.sin(rad(deg)), Math.cos(rad(deg))];
/** Richtung für einen Bildschirmwinkel (0 = nach rechts, 90 = nach unten). */
const screen = (deg) => [Math.cos(rad(deg)), Math.sin(rad(deg))];
const add = (p, v, len = 1) => [p[0] + v[0] * len, p[1] + v[1] * len];
const smooth = (u) => 0.5 - 0.5 * Math.cos(Math.PI * Math.min(1, Math.max(0, u)));
const n2 = (x) => Math.round(x * 100) / 100;
const pathOf = (...pts) => `M${pts.map((p) => `${n2(p[0])} ${n2(p[1])}`).join(' L')}`;

/** Periodische Catmull-Rom-Kurve durch gleichmäßig verteilte Stützwerte (für weiche Bewegungsabläufe). */
function loop(keys, t) {
  const n = keys.length;
  const x = (((t % 1) + 1) % 1) * n;
  const i = Math.floor(x);
  const u = x - i;
  const p0 = keys[(i - 1 + n) % n]; const p1 = keys[i % n]; const p2 = keys[(i + 1) % n]; const p3 = keys[(i + 2) % n];
  return 0.5 * ((2 * p1) + (-p0 + p2) * u + (2 * p0 - 5 * p1 + 4 * p2 - p3) * u * u + (-p0 + 3 * p1 - 3 * p2 + p3) * u * u * u);
}

// ------------------------------------------------------------------ Gerüst für animierte Figuren
let uid = 0;
const FRAMES = new Map();

/**
 * Eine Figur besteht aus Ebenen (SVG-Elementen mit Namen) und einer Funktion frame(t), die für einen Zeitpunkt
 * im Zyklus (0–1) die veränderlichen Attribute jeder Ebene liefert. Das Markup enthält bereits eine Pose,
 * sodass die Figur auch ohne Animation (oder vor dem ersten Bild) vollständig ist.
 */
function figure({ name, cls, viewBox, period, defs = '', layers, frame }) {
  const id = `fig${uid += 1}`;
  const pose = frame(0.15);
  const attrs = (o) => Object.entries(o ?? {}).map(([k, v]) => `${k}="${v}"`).join(' ');
  const body = layers(id).map(([tag, part, fixed, inner = '']) => `<${tag} data-p="${part}" ${attrs(fixed)} ${attrs(pose[part])}>${inner}</${tag}>`).join('');
  FRAMES.set(name, { frame, period });
  return `<svg class="${cls}" viewBox="${viewBox}" data-figure="${name}" aria-hidden="true" focusable="false" overflow="visible">${defs ? `<defs>${defs.replaceAll('{id}', id)}</defs>` : ''}${body}</svg>`;
}

const limbPath = (color, width, extra = {}) => ({ fill: 'none', stroke: color, 'stroke-width': width, 'stroke-linecap': 'round', 'stroke-linejoin': 'round', ...extra });

// ------------------------------------------------------------------ Läufer
// Laufzyklus eines Beins (Phase 0 = Aufsetzen vorn), Winkel in Grad. Oberschenkel: positiv = nach vorn.
const RUN_THIGH = [24, 8, -14, -30, -24, 6, 32, 34];
const RUN_KNEE = [10, 30, 18, 34, 92, 104, 62, 18];
const RUN_ANKLE = [-4, 0, 12, 32, 18, 2, -6, -8]; // positiv = Zehen nach unten (Abdruck)

/** Gelenke eines Läufers zum Zeitpunkt t; Maße im Raster des großen Läufers (Boden bei y = 62). */
function runnerPose(t) {
  const leg = (phase) => {
    const thigh = loop(RUN_THIGH, phase);
    const shin = thigh - loop(RUN_KNEE, phase);
    const foot = shin + 90 - loop(RUN_ANKLE, phase);
    const knee = add([0, 0], down(thigh), 12);
    const ankle = add(knee, down(shin), 12);
    const toe = add(ankle, down(foot), 4.4);
    const heel = add(ankle, down(foot), -1.2);
    return { thigh, knee, ankle, toe, heel };
  };
  const near = leg(t);
  const far = leg(t + 0.5);
  // Der tiefste Fuß steht auf dem Boden: daraus ergibt sich das natürliche Auf und Ab des Körpers
  const lowest = Math.max(near.toe[1], near.heel[1], far.toe[1], far.heel[1]);
  const hip = [30, 62 - lowest];
  const at = (p) => [p[0] + hip[0], p[1] + hip[1]];
  const lean = 11 + 2 * Math.sin(TAU * 2 * t);
  const neck = add(hip, down(180 - lean), 15.5);
  const shoulder = add(neck, down(180 - lean), -2.4);
  const arm = (legPhase) => {
    const swing = -0.85 * loop(RUN_THIGH, legPhase); // Arm schwingt gegen das Bein derselben Seite
    const elbow = add(shoulder, down(swing), 8.4);
    const hand = add(elbow, down(swing + 92 + 0.35 * Math.max(0, swing)), 7.4);
    return { elbow, hand };
  };
  const legOut = (l) => ({ knee: at(l.knee), ankle: at(l.ankle), toe: at(l.toe), heel: at(l.heel), thigh: l.thigh });
  return {
    hip, neck, shoulder, lean,
    head: add(neck, down(180 - lean - 6), 6.2),
    near: legOut(near), far: legOut(far),
    armNear: arm(t), armFar: arm(t + 0.5),
  };
}

function runner() {
  return figure({
    name: 'run', cls: 'race-figure runner', viewBox: '0 0 64 64', period: 680,
    layers: () => [
      ['path', 'armFar', limbPath(SKIN_FAR, 3.4)],
      ['path', 'legFar', limbPath(SKIN_FAR, 4.2)],
      ['path', 'shoeFar', limbPath(DARK, 2.8)],
      ['path', 'shortsFar', limbPath(DARK, 5.4)],
      ['path', 'torsoEdge', limbPath(KIT_EDGE, 10)],
      ['path', 'torso', limbPath(KIT, 8.4)],
      ['path', 'legNear', limbPath(SKIN, 4.4)],
      ['path', 'shoeNear', limbPath(DARK, 3)],
      ['path', 'shortsNear', limbPath(DARK, 5.8)],
      ['g', 'head', {}, `<circle r="5.6" fill="${SKIN}"/>
        <path d="M-5.6 0.6 C-6.2 -5 -1.8 -7.6 2.4 -6.6 C4.6 -6 5.8 -4.4 5.2 -3.2 L1 -3.6 C-0.6 -3.4 -2 -1.2 -3 1.6 Z" fill="${DARK}"/>
        <path d="M-5.4 -1.4 L5.4 -2.2" stroke="${KIT}" stroke-width="1.8" stroke-linecap="round"/>
        <circle cx="3" cy="0.4" r="0.85" fill="${DARK}"/>
        <path d="M2.2 3.2 Q3.4 3.8 4.4 3" fill="none" stroke="#a4664a" stroke-width="0.9" stroke-linecap="round"/>`],
      ['path', 'armNear', limbPath(SKIN, 3.6)],
    ],
    frame: (t) => {
      const p = runnerPose(t);
      const shorts = (leg) => pathOf(add(p.hip, down(180 - p.lean), 1.4), add(p.hip, down(leg.thigh), 3.6));
      const torso = pathOf(add(p.hip, down(180 - p.lean), 1), p.neck);
      return {
        armFar: { d: pathOf(p.shoulder, p.armFar.elbow, p.armFar.hand) },
        legFar: { d: pathOf(p.hip, p.far.knee, p.far.ankle) },
        shoeFar: { d: pathOf(p.far.heel, p.far.toe) },
        shortsFar: { d: shorts(p.far) },
        torsoEdge: { d: torso },
        torso: { d: torso },
        legNear: { d: pathOf(p.hip, p.near.knee, p.near.ankle) },
        shoeNear: { d: pathOf(p.near.heel, p.near.toe) },
        shortsNear: { d: shorts(p.near) },
        head: { transform: `translate(${n2(p.head[0])} ${n2(p.head[1])}) rotate(${n2(p.lean * 0.4)})` },
        armNear: { d: pathOf(p.shoulder, p.armNear.elbow, p.armNear.hand) },
      };
    },
  });
}

// ------------------------------------------------------------------ Radfahrer
const BIKE = { rear: [16, 47], front: [61, 47], wheel: 11.5, bb: [35, 48], crank: 5.4, hip: [30.5, 25.2], thigh: 14.2, shin: 14.2 };

/** 2-Gelenk-Kinematik: Knie so, dass der Fuß genau auf dem Pedal steht (Knie nach vorn). */
function pedalLeg(hip, pedal) {
  const dx = pedal[0] - hip[0];
  const dy = pedal[1] - hip[1];
  const d = Math.min(Math.hypot(dx, dy), BIKE.thigh + BIKE.shin - 0.01);
  const a = Math.atan2(dy, dx);
  const h = Math.acos((BIKE.thigh ** 2 + d * d - BIKE.shin ** 2) / (2 * BIKE.thigh * d));
  const k = a - h; // Lösung mit dem Knie vorn
  return { knee: [hip[0] + BIKE.thigh * Math.cos(k), hip[1] + BIKE.thigh * Math.sin(k)], ankle: pedal };
}

function cyclist() {
  const spokes = { fill: 'none', stroke: INK, 'stroke-width': 0.9, 'stroke-linecap': 'round', opacity: 0.85 };
  const frameD = `${pathOf(BIKE.rear, [30.5, 30], BIKE.bb, BIKE.rear)} ${pathOf([30.5, 30], [53, 29.5], BIKE.bb)} ${pathOf([53, 29.5], [54.5, 34], BIKE.front)}`;
  return figure({
    name: 'bike', cls: 'race-figure cyclist', viewBox: '0 0 78 60', period: 860,
    layers: () => [
      ['circle', 'wheelR', { cx: BIKE.rear[0], cy: BIKE.rear[1], r: BIKE.wheel, fill: 'none', stroke: INK, 'stroke-width': 2.8 }],
      ['circle', 'wheelF', { cx: BIKE.front[0], cy: BIKE.front[1], r: BIKE.wheel, fill: 'none', stroke: INK, 'stroke-width': 2.8 }],
      ['path', 'spokesR', spokes],
      ['path', 'spokesF', spokes],
      ['path', 'legFar', limbPath(SKIN_FAR, 4.2)],
      ['path', 'shoeFar', limbPath(DARK, 3.2)],
      ['path', 'crankFar', limbPath(INK, 2)],
      ['path', 'frame', limbPath(INK, 2.6, { d: frameD })],
      ['path', 'cockpit', limbPath(INK, 2.4, { d: `${pathOf([26.5, 27.6], [33.5, 27.6])} ${pathOf([53, 29.5], [53.6, 26.4], [58.6, 26.4], [59.6, 30])}` })],
      ['circle', 'ring', { cx: BIKE.bb[0], cy: BIKE.bb[1], r: 3.6, fill: 'none', stroke: INK, 'stroke-width': 1.6 }],
      ['path', 'crankNear', limbPath(INK, 2.4)],
      ['path', 'torsoEdge', limbPath(KIT_EDGE, 9.4)],
      ['path', 'torso', limbPath(KIT, 7.8)],
      ['path', 'shorts', limbPath(DARK, 7)],
      ['path', 'legNear', limbPath(SKIN, 4.4)],
      ['path', 'shoeNear', limbPath(DARK, 3.4)],
      ['path', 'arm', limbPath(SKIN, 3.4)],
      ['g', 'head', {}, `<circle r="5.2" fill="${SKIN}"/>
        <path d="M-6 1 C-6.4 -5.2 -1 -8.4 4.4 -6.2 C6.4 -5.4 7.4 -3.4 6.6 -2.2 L-1 -1.6 C-3 -1.2 -4.4 0 -6 1 Z" fill="${KIT}" stroke="${KIT_EDGE}" stroke-width="0.9" stroke-linejoin="round"/>
        <path d="M1.8 -0.4 L6 -0.6" stroke="${DARK}" stroke-width="1.7" stroke-linecap="round"/>`],
    ],
    frame: (t) => {
      const angle = TAU * t;
      const pedal = (off) => [BIKE.bb[0] + BIKE.crank * Math.cos(angle + off), BIKE.bb[1] + BIKE.crank * Math.sin(angle + off)];
      const pn = pedal(0);
      const pf = pedal(Math.PI);
      const bob = 0.35 * Math.sin(2 * angle);
      const hip = [BIKE.hip[0], BIKE.hip[1] + bob];
      const ln = pedalLeg(hip, pn);
      const lf = pedalLeg(hip, pf);
      const shoulder = [47.6, 18.2 + 0.7 * bob];
      const spokePath = (c, a0) => [0, 1, 2, 3, 4, 5].map((k) => {
        const a = a0 + (k * Math.PI) / 6;
        const v = [Math.cos(a), Math.sin(a)];
        return pathOf(add(c, v, -BIKE.wheel), add(c, v, BIKE.wheel));
      }).join(' ');
      const wheelAngle = angle * 1.7;
      const shoe = (p) => pathOf([p[0] - 1.6, p[1] - 0.4], [p[0] + 3.2, p[1] - 0.4]);
      return {
        spokesR: { d: spokePath(BIKE.rear, wheelAngle) },
        spokesF: { d: spokePath(BIKE.front, wheelAngle) },
        legFar: { d: pathOf(hip, lf.knee, lf.ankle) },
        shoeFar: { d: shoe(pf) },
        crankFar: { d: pathOf(BIKE.bb, pf) },
        crankNear: { d: pathOf(BIKE.bb, pn) },
        torsoEdge: { d: pathOf(hip, shoulder) },
        torso: { d: pathOf(hip, shoulder) },
        shorts: { d: pathOf([hip[0] - 1, hip[1] + 0.6], add(hip, [ln.knee[0] - hip[0], ln.knee[1] - hip[1]], 0.38)) },
        legNear: { d: pathOf(hip, ln.knee, ln.ankle) },
        shoeNear: { d: shoe(pn) },
        arm: { d: pathOf(shoulder, [52.6, 23.6 + 0.5 * bob], [57.6, 26.6]) },
        head: { transform: `translate(53.2 ${n2(12.8 + 0.7 * bob)})` },
      };
    },
  });
}

// ------------------------------------------------------------------ Schwimmer
const WATER = 29; // Wasserlinie im Raster des Schwimmers (Rücken und Kopf liegen knapp darüber)

/** Kraularm: Zug unter Wasser (62 % des Zyklus), Zurückführen über Wasser mit hohem Ellbogen. */
function strokeArm(shoulder, t) {
  const p = ((t % 1) + 1) % 1;
  let upper;
  let fore;
  if (p < 0.62) {
    const u = p / 0.62;
    upper = 4 + 176 * smooth(u); // von vorn (Eintauchen) über unten nach hinten
    fore = upper + 34 * Math.sin(Math.PI * u); // früh senkrechter Unterarm
  } else {
    const u = (p - 0.62) / 0.38;
    upper = 180 + 184 * smooth(u); // über oben zurück nach vorn
    fore = upper + 150 * Math.sin(Math.PI * u) ** 0.8; // Ellbogen hoch, Unterarm hängt locker
  }
  const elbow = add(shoulder, screen(upper), 9);
  const hand = add(elbow, screen(fore), 8.2);
  return { elbow, hand, p };
}

function swimmer() {
  // Unter Wasser: Das Wasser liegt halb durchsichtig darüber (CSS), die Arme bleiben dahinter gut erkennbar
  const under = { opacity: 0.9 };
  return figure({
    name: 'swim', cls: 'race-figure swimmer', viewBox: '0 0 84 44', period: 1400,
    defs: `<clipPath id="{id}-a"><rect x="-20" y="-40" width="140" height="${WATER + 40}"/></clipPath>
      <clipPath id="{id}-u"><rect x="-20" y="${WATER}" width="140" height="40"/></clipPath>`,
    layers: (id) => [
      ['path', 'armFarU', { ...limbPath(SKIN_FAR, 3.4), ...under, 'clip-path': `url(#${id}-u)` }],
      ['path', 'armFarA', { ...limbPath(SKIN_FAR, 3.4), 'clip-path': `url(#${id}-a)` }],
      ['path', 'legFar', limbPath(SKIN_FAR, 3.8)],
      ['path', 'body', limbPath(SKIN, 7.6)],
      ['path', 'trunks', limbPath(DARK, 7.8)],
      ['path', 'legNear', limbPath(SKIN, 4)],
      ['g', 'head', {}, `<circle r="5.4" fill="${SKIN}"/>
        <path d="M-5.6 0.8 C-6 -5 -1 -7.4 3.4 -5.8 C5.4 -5 6.2 -3.4 5.6 -2.4 L-0.6 -1.6 C-2.6 -1.2 -4 -0.2 -5.6 0.8 Z" fill="${KIT}" stroke="${KIT_EDGE}" stroke-width="0.9" stroke-linejoin="round"/>
        <ellipse cx="3.6" cy="0.2" rx="1.9" ry="1.25" fill="${DARK}"/>`],
      ['path', 'armNearU', { ...limbPath(SKIN, 3.6), ...under, 'clip-path': `url(#${id}-u)` }],
      ['path', 'armNearA', { ...limbPath(SKIN, 3.6), 'clip-path': `url(#${id}-a)` }],
      ['path', 'splash', { fill: 'none', stroke: '#ffffff', 'stroke-width': 1.3, 'stroke-linecap': 'round' }],
      ['g', 'bubbles', { fill: 'none', stroke: '#d6ebff', 'stroke-width': 0.8 }, '<circle r="1"/><circle cx="1.6" cy="-2.6" r="0.7"/><circle cx="0.4" cy="-4.8" r="0.5"/>'],
    ],
    frame: (t) => {
      const roll = Math.sin(TAU * t);
      const shoulder = [47, 25.6 - 0.5 * roll];
      const farShoulder = [46.2, 26.2 - 0.5 * roll];
      const hip = [25, 27.4];
      const near = strokeArm(shoulder, t);
      const far = strokeArm(farShoulder, t + 0.5);
      const kick = (off) => {
        const w = TAU * 3 * t + off;
        const thigh = 180 + 7 * Math.sin(w);
        const knee = add(hip, screen(thigh), 10.5);
        const ankle = add(knee, screen(thigh - 10 - 8 * Math.max(0, Math.sin(w + 0.6))), 9.6);
        const toe = add(ankle, screen(thigh - 4), 3.4);
        return pathOf(hip, knee, ankle, toe);
      };
      // Atmen: jeden zweiten Zug dreht sich der Kopf kurz nach oben (zur Seite)
      const c2 = (((t / 2) % 1) + 1) % 1;
      const breathe = c2 > 0.3 && c2 < 0.56 ? Math.sin(Math.PI * ((c2 - 0.3) / 0.26)) : 0;
      const head = [52.6, 24.8 - 1.4 * breathe];
      // Spritzer, wenn die Hand vorn eintaucht
      const entry = near.p < 0.16 ? near.p / 0.16 : null;
      const lift = entry == null ? 0 : Math.sin(Math.PI * entry);
      const x = shoulder[0] + 16;
      const splash = entry == null ? 'M0 0'
        : `M${n2(x - 2 - 3 * entry)} ${n2(WATER - 0.5 - 2.4 * lift)} l-1.2 -1.4 M${n2(x + 2 + 2 * entry)} ${n2(WATER - 0.5 - 2.8 * lift)} l1.3 -1.6 M${n2(x)} ${n2(WATER - 1 - 3.6 * lift)} l0 -1.4`;
      // Luftblasen steigen auf, solange nicht geatmet wird
      const u = (t * 1.25) % 1;
      return {
        armFarU: { d: pathOf(farShoulder, far.elbow, far.hand) },
        armFarA: { d: pathOf(farShoulder, far.elbow, far.hand) },
        legFar: { d: kick(Math.PI) },
        body: { d: pathOf(hip, shoulder) },
        trunks: { d: pathOf([hip[0] - 1.6, hip[1] + 0.1], [hip[0] + 4.6, hip[1] - 0.25]) },
        legNear: { d: kick(0) },
        head: { transform: `translate(${n2(head[0])} ${n2(head[1])}) rotate(${n2(-16 * breathe)})` },
        armNearU: { d: pathOf(shoulder, near.elbow, near.hand) },
        armNearA: { d: pathOf(shoulder, near.elbow, near.hand) },
        splash: { d: splash, opacity: entry == null ? 0 : n2(1 - entry) },
        bubbles: { opacity: n2(0.85 * (1 - breathe) * (1 - u)), transform: `translate(${n2(head[0] + 5 + 2 * u)} ${n2(WATER + 4 - 5 * u)})` },
      };
    },
  });
}

// ------------------------------------------------------------------ Minimalistischer Läufer
function mini() {
  const s = 0.62;
  const map = (p) => [3 + p[0] * s, p[1] * s + 2.5];
  return figure({
    name: 'mini', cls: 'mini-runner-art', viewBox: '0 0 44 44', period: 680,
    layers: () => [
      ['path', 'far', { ...limbPath('currentColor', 2.5), opacity: 0.4 }],
      ['path', 'torso', limbPath('currentColor', 3)],
      ['path', 'near', limbPath('currentColor', 2.7)],
      ['circle', 'head', { r: 3.7, fill: 'currentColor' }],
      ['path', 'ground', { fill: 'none', 'stroke-width': 2, 'stroke-linecap': 'round', class: 'ground', d: 'M2 42.5 L42 42.5' }],
    ],
    frame: (t) => {
      const p = runnerPose(t);
      const limbs = (leg, arm) => `${pathOf(map(p.hip), map(leg.knee), map(leg.ankle), map(leg.toe))} ${pathOf(map(p.shoulder), map(arm.elbow), map(arm.hand))}`;
      const head = map(p.head);
      return {
        far: { d: limbs(p.far, p.armFar) },
        torso: { d: pathOf(map(p.hip), map(p.neck)) },
        near: { d: limbs(p.near, p.armNear) },
        head: { cx: n2(head[0]), cy: n2(head[1]) },
      };
    },
  });
}

// ------------------------------------------------------------------ Animation aller sichtbaren Figuren

const reduceMotion = () => typeof matchMedia === 'function' && matchMedia('(prefers-reduced-motion: reduce)').matches;
const active = new Map(); // svg → { parts, start }
let running = false;

function step(now) {
  for (const [svg, state] of active) {
    if (!svg.isConnected) {
      active.delete(svg);
      continue;
    }
    const def = FRAMES.get(svg.dataset.figure);
    if (!def) continue;
    const pose = def.frame(((now - state.start) / def.period) % 1);
    for (const [part, values] of Object.entries(pose)) {
      state.parts[part] ??= svg.querySelector(`[data-p="${part}"]`);
      const el = state.parts[part];
      if (el) for (const [k, v] of Object.entries(values)) el.setAttribute(k, v);
    }
  }
  running = active.size > 0;
  if (running) requestAnimationFrame(step);
}

function collect(root) {
  if (reduceMotion()) return;
  const found = root.matches?.('svg[data-figure]') ? [root] : root.querySelectorAll?.('svg[data-figure]') ?? [];
  for (const svg of found) {
    // Zufälliger Startpunkt, damit mehrere Figuren nicht im Gleichschritt laufen
    if (!active.has(svg)) active.set(svg, { parts: {}, start: performance.now() - Math.random() * 1000 });
  }
  if (active.size && !running) {
    running = true;
    requestAnimationFrame(step);
  }
}

if (typeof document !== 'undefined' && typeof MutationObserver !== 'undefined') {
  const start = () => {
    collect(document);
    new MutationObserver((records) => {
      for (const r of records) for (const node of r.addedNodes) if (node.nodeType === 1) collect(node);
    }).observe(document.body, { childList: true, subtree: true });
  };
  if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', start, { once: true });
  else start();
}

// ------------------------------------------------------------------ Strecke, Ziele, Hindernisse

const svgArt = (cls, viewBox, body) => `<svg class="${cls}" viewBox="${viewBox}" aria-hidden="true" focusable="false" overflow="visible">${body}</svg>`;
const line = (d, color, width, extra = '') => `<path d="${d}" fill="none" stroke="${color}" stroke-width="${width}" stroke-linecap="round" stroke-linejoin="round" ${extra}/>`;

const checker = (x, y, w, h, n) => {
  let out = '';
  const cw = w / n;
  const ch = h / Math.round((h / w) * n);
  for (let i = 0; i < n; i += 1) for (let j = 0; j * ch < h; j += 1) if ((i + j) % 2 === 0) out += `<rect x="${x + i * cw}" y="${y + j * ch}" width="${cw}" height="${ch}"/>`;
  return out;
};

const GOALS = {
  // Zielflagge
  run: svgArt('race-goal-art', '0 0 30 42', `${line('M24 40 L23 4', INK, 3)}
    <path d="M5 4.5 Q14 2 23 3.5 L23.5 17 Q14 15.6 6 18 Z" fill="#fff" stroke="${INK}" stroke-width="2" stroke-linejoin="round"/>
    <g fill="#1d1d1f">${checker(5.5, 4, 17.5, 13.5, 4)}</g>`),
  // Absperrung mit rot-weißen Streifen (die Ziellinie liegt auf der Straße)
  bike: svgArt('race-goal-art', '0 0 46 38', `${line('M8 12 L8 37 M38 12 L38 37', '#e8504c', 3.4)}
    <rect x="3" y="3" width="40" height="15" rx="3" fill="#f05a5a" stroke="#d63c3c" stroke-width="1.4"/>
    ${line('M10 17 L15.5 4 M18 17 L23.5 4 M26 17 L31.5 4 M34 17 L39 5', '#fff', 2.6)}`),
  // Boje mit Fähnchen in der Markenfarbe
  swim: svgArt('race-goal-art', '0 0 30 36', `${line('M16 16 L15.5 2.5', INK, 2.2)}
    <path d="M15.5 2.5 C19 1.6 22 2.4 24 3.4 C22.6 5.6 19 6.6 15.6 6.2 Z" fill="${KIT}" stroke="${KIT_EDGE}" stroke-width="0.8"/>
    <path d="M5 34 C2.6 26 8 15 15.5 15 C23 15 28 26 25.4 34 Z" fill="#f59a12" stroke="#d47f00" stroke-width="1.4"/>
    ${line('M8 27 Q15.5 29.5 23 27', '#fff', 1.8, 'opacity="0.75"')}`),
};

const SHARK = svgArt('race-shark', '0 0 26 18', `<path d="M3 17 C8 12 12 5 18 1.5 C17.4 7 18.4 12.4 22 17 Z" fill="#8f97a1" stroke="#6c737c" stroke-width="1.2" stroke-linejoin="round"/>
  ${line('M0 17.2 q3 -2 6 0 M19 17.2 q3 -2 6 0', '#e7f3ff', 1.4)}`);

const FIGURES = { run: runner, bike: cyclist, swim: swimmer };
export const RACE_SPORTS = Object.keys(FIGURES);

/**
 * Fortschrittsbalken als Rennstrecke.
 * @param sport run (Straße, Zielflagge), bike (Straße, Absperrung mit Ziellinie) oder swim (Wasser, Hai, Boje)
 * @param progress 0 bis 1
 */
export function raceTrack({ sport = 'run', progress = 0, label = 'Fortschritt' } = {}) {
  const s = FIGURES[sport] ? sport : 'run';
  const p = Math.max(0, Math.min(1, progress));
  return html`<div class="race race-${s}" role="progressbar" aria-label="${label}" aria-valuemin="0" aria-valuemax="100"
      aria-valuenow="${Math.round(p * 100)}" style="--p:${p}">
    <div class="race-stage">
      ${s === 'swim' ? raw(`<span class="race-shark-wrap">${SHARK}</span>`) : ''}
      <span class="race-goal">${raw(GOALS[s])}</span>
      <span class="race-athlete">${raw(FIGURES[s]())}</span>
    </div>
    <div class="race-lane">${s === 'bike' ? html`<span class="race-finish"></span>` : ''}</div>
  </div>`;
}

/** Setzt den Fortschritt (0 bis 1) einer Rennstrecke in root. */
export function setRaceProgress(root, progress) {
  const race = root.querySelector('.race');
  if (!race) return;
  const p = Math.max(0, Math.min(1, progress));
  race.style.setProperty('--p', String(p));
  race.setAttribute('aria-valuenow', String(Math.round(p * 100)));
}

/** Minimalistischer Läufer für einfache Ladezustände. */
export function miniRunner({ size = 'md' } = {}) {
  return raw(`<span class="mini-runner mini-runner-${size}" aria-hidden="true">${mini()}</span>`);
}
