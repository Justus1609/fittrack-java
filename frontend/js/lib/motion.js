/**
 * Bewegung nach Apples „Designing Fluid Interfaces“ (WWDC 2018), ohne Bibliothek.
 *
 * - spring(): Feder mit Apples zwei Parametern statt Masse/Steifigkeit/Dämpfung:
 *   dampingRatio (1 = keine Überschwinger, < 1 = federt nach) und response (wie schnell, in Sekunden).
 *   Eine Feder hat keine feste Dauer und lässt sich jederzeit umlenken: retarget() startet vom
 *   aktuellen Wert mit der aktuellen Geschwindigkeit – kein Sprung, keine „Wand“.
 * - project(): Wo landet ein Wisch? (Apples Formel aus dem Beispielcode, wie beim Scrollen)
 * - rubberband(): weicher Widerstand an Grenzen statt hartem Stopp.
 * - VelocityTracker: Geschwindigkeit aus den letzten Zeigerbewegungen (für die Übergabe Finger → Feder).
 * - flip(): Elemente gleiten nach einem Neuaufbau von ihrer alten an die neue Position.
 */

export const reduceMotion = () => typeof matchMedia === 'function' && matchMedia('(prefers-reduced-motion: reduce)').matches;

/** Dieselben Kurven wie --spring / --spring-snappy in style.css (dort mit Herleitung). */
export const SPRING_EASING = 'linear(0, 0.041, 0.134, 0.243, 0.354, 0.459, 0.556, 0.638, 0.707, 0.767, 0.814, 0.853, 0.884, 0.909, 0.929, 0.944, 0.957, 0.967, 0.974, 0.98, 0.985, 0.988, 0.991, 0.993, 0.995, 0.996, 0.997, 0.998, 1)';
export const SPRING_DURATION = 480;

const supportsLinear = typeof CSS !== 'undefined' && CSS.supports?.('transition-timing-function', 'linear(0, 1)');
export const springEasing = () => (supportsLinear ? SPRING_EASING : 'cubic-bezier(0.22, 1, 0.36, 1)');

/**
 * Animiert einen Zahlenwert mit einer Feder.
 *   const s = spring({ from: 0, to: 300, velocity: 1200, onUpdate: (y) => … });
 *   s.retarget(0, { velocity });   // umlenken, ohne anzuhalten
 *   s.stop();                       // anhalten, s.value ist der Wert auf dem Bildschirm
 */
export function spring({ from, to, velocity = 0, dampingRatio = 1, response = 0.35, onUpdate, onComplete }) {
  let x = from;
  let v = velocity;
  let target = to;
  let zeta = dampingRatio;
  let omega = (2 * Math.PI) / response;
  let frame = 0;
  let last = 0;
  const done = { resolve: null };
  const finished = new Promise((r) => { done.resolve = r; });

  const settle = () => {
    x = target;
    v = 0;
    onUpdate?.(x);
    frame = 0;
    onComplete?.();
    done.resolve();
  };

  const tick = (now) => {
    // Höchstens 64 ms pro Bild verrechnen (Tab im Hintergrund), in 1-ms-Schritten integriert
    let dt = Math.min(64, now - last) / 1000;
    last = now;
    const k = omega * omega;
    const c = 2 * zeta * omega;
    while (dt > 0) {
      const h = Math.min(dt, 0.001);
      v += (-k * (x - target) - c * v) * h;
      x += v * h;
      dt -= h;
    }
    if (Math.abs(x - target) < 0.3 && Math.abs(v) < 8) settle();
    else {
      onUpdate?.(x);
      frame = requestAnimationFrame(tick);
    }
  };

  const start = () => {
    cancelAnimationFrame(frame);
    if (reduceMotion()) { settle(); return; }
    last = performance.now();
    frame = requestAnimationFrame(tick);
  };
  start();

  return {
    get value() { return x; },
    get velocity() { return v; },
    finished,
    retarget(next, opts = {}) {
      target = next;
      if (opts.velocity !== undefined) v = opts.velocity;
      if (opts.dampingRatio !== undefined) zeta = opts.dampingRatio;
      if (opts.response !== undefined) omega = (2 * Math.PI) / opts.response;
      if (!frame) start();
    },
    stop() {
      cancelAnimationFrame(frame);
      frame = 0;
    },
  };
}

/** Ruheposition eines Wischs; decelerationRate 0.998 ≈ normales Scrollen, 0.99 ≈ kürzer. */
export function project(velocity, decelerationRate = 0.998) {
  return ((velocity / 1000) * decelerationRate) / (1 - decelerationRate);
}

/** Je weiter über die Grenze gezogen wird, desto weniger folgt das Element. */
export function rubberband(overshoot, dimension, constant = 0.55) {
  return (overshoot * dimension * constant) / (dimension + constant * Math.abs(overshoot));
}

/** Geschwindigkeit (px/s) aus den Zeigerbewegungen der letzten ~100 ms. */
export class VelocityTracker {
  constructor() { this.points = []; }

  add(value, time = performance.now()) {
    this.points.push({ value, time });
    while (this.points.length > 2 && time - this.points[0].time > 100) this.points.shift();
  }

  get velocity() {
    const p = this.points;
    if (p.length < 2) return 0;
    const first = p[0];
    const lastPoint = p[p.length - 1];
    // Finger lag zuletzt still: keine Restgeschwindigkeit
    if (performance.now() - lastPoint.time > 80) return 0;
    const dt = (lastPoint.time - first.time) / 1000;
    return dt > 0 ? (lastPoint.value - first.value) / dt : 0;
  }
}

/**
 * FLIP: Positionen merken, DOM ändern (mutate), dann jedes Element von seiner alten Position
 * an die neue gleiten lassen. Gemessen wird der Wert auf dem Bildschirm – läuft gerade noch
 * eine Bewegung, geht es nahtlos von dort weiter. Neue Elemente blenden sich ein.
 */
export function flip(container, selector, keyOf, mutate) {
  if (!container || reduceMotion() || typeof Element.prototype.animate !== 'function') {
    mutate();
    return;
  }
  const before = new Map();
  for (const el of container.querySelectorAll(selector)) before.set(keyOf(el), el.getBoundingClientRect());
  mutate();
  const easing = springEasing();
  for (const el of container.querySelectorAll(selector)) {
    const old = before.get(keyOf(el));
    if (!old) {
      el.animate([{ opacity: 0, scale: 0.96 }, { opacity: 1, scale: 1 }], { duration: SPRING_DURATION, easing });
      continue;
    }
    const now = el.getBoundingClientRect();
    const dx = old.left - now.left;
    const dy = old.top - now.top;
    if (Math.abs(dx) < 1 && Math.abs(dy) < 1) continue;
    el.animate([{ translate: `${dx}px ${dy}px` }, { translate: '0 0' }], { duration: SPRING_DURATION, easing });
  }
}
