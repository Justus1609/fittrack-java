/**
 * Diagramme mit Chart.js nach den Data-Viz-Regeln:
 *  - Farben kommen aus den CSS-Tokens (Hell/Dunkel getrennt validiert)
 *  - 2-px-Linien, Fläche als 10-%-Schleier, Balken max. 24 px mit 4-px-Rundung oben
 *  - Haarfeine, ruhige Gitterlinien; Text nie in Datenfarbe
 *  - Fadenkreuz + Tooltip mit allen Werten am Zeitpunkt; Tabellenansicht als Alternative
 */
import {
  BarController, BarElement, CategoryScale, Chart, Filler, LinearScale, LineController, LineElement, PointElement, Tooltip,
} from 'chart.js';
import { num } from '../lib/format.js';

Chart.register(BarController, BarElement, CategoryScale, Filler, LinearScale, LineController, LineElement, PointElement, Tooltip);

const active = new Set();

/** Alle Diagramme (oder nur die in einem Bereich) freigeben, z. B. beim Seitenwechsel. */
export function destroyCharts(root) {
  for (const chart of active) {
    if (!root || !chart.canvas.isConnected || root.contains(chart.canvas)) {
      chart.destroy();
      active.delete(chart);
    }
  }
}

function track(chart) {
  active.add(chart);
  return chart;
}

export function tokens() {
  const style = getComputedStyle(document.documentElement);
  const v = (name) => style.getPropertyValue(name).trim();
  return {
    surface: v('--surface-1'),
    text: v('--text-primary'),
    text2: v('--text-secondary'),
    muted: v('--text-muted'),
    grid: v('--grid'),
    axis: v('--axis'),
    border: v('--border-strong'),
    accent: v('--accent'),
    series: (n) => v(`--series-${n}`),
    color: (name) => v(name),
  };
}

export function withAlpha(color, alpha) {
  const hex = color.replace('#', '');
  if (hex.length !== 6) return color;
  const n = parseInt(hex, 16);
  return `rgba(${(n >> 16) & 255}, ${(n >> 8) & 255}, ${n & 255}, ${alpha})`;
}

/** Senkrechte Haarlinie am aktiven Zeitpunkt („das Fadenkreuz findet das X“). */
const crosshair = {
  id: 'crosshair',
  afterDatasetsDraw(chart, args, options) {
    const activeEls = chart.tooltip?.getActiveElements?.() ?? [];
    if (!activeEls.length || !options.color) return;
    const { ctx, chartArea } = chart;
    const x = activeEls[0].element.x;
    ctx.save();
    ctx.strokeStyle = options.color;
    ctx.lineWidth = 1;
    ctx.beginPath();
    ctx.moveTo(x, chartArea.top);
    ctx.lineTo(x, chartArea.bottom);
    ctx.stroke();
    ctx.restore();
  },
};

function tooltipStyle(t) {
  return {
    backgroundColor: t.surface,
    titleColor: t.text2,
    bodyColor: t.text,
    borderColor: t.border,
    borderWidth: 1,
    padding: 10,
    cornerRadius: 10,
    caretSize: 0,
    titleFont: { size: 12, weight: '500' },
    bodyFont: { size: 13, weight: '600' },
    usePointStyle: true,
    boxPadding: 6,
  };
}

function axes(t, { unit = '', beginAtZero = false, stacked = false, suggestedMin, suggestedMax } = {}) {
  return {
    x: {
      stacked,
      grid: { display: false },
      border: { color: t.axis },
      ticks: { color: t.muted, font: { size: 11 }, maxRotation: 0, autoSkipPadding: 14 },
    },
    y: {
      stacked,
      beginAtZero,
      suggestedMin,
      suggestedMax,
      grid: { color: t.grid, drawTicks: false },
      border: { display: false },
      ticks: {
        color: t.muted,
        font: { size: 11 },
        padding: 8,
        maxTicksLimit: 5,
        callback: (value) => `${num(value, Number.isInteger(value) ? 0 : 1)}${unit && unit !== '%' ? '' : unit}`,
      },
    },
  };
}

const fmt = (value, decimals) => num(value, decimals);

/**
 * Liniendiagramm (eine oder mehrere Reihen). Eine Reihe: kein Legendenkasten nötig,
 * der Titel der Karte benennt sie.
 * @param series [{ label, data, color, fill, dash }] – dash: gestrichelt (z. B. Trend oder Zielwert), ohne Fläche und Endpunkt
 */
export function lineChart(canvas, { labels, series, unit = '', decimals = 0, beginAtZero = false, suggestedMin, suggestedMax }) {
  const t = tokens();
  return track(new Chart(canvas, {
    type: 'line',
    data: {
      labels,
      datasets: series.map((s) => ({
        label: s.label,
        data: s.data,
        borderColor: s.color,
        backgroundColor: withAlpha(s.color, 0.1),
        fill: s.dash ? false : (s.fill ?? series.length === 1),
        borderDash: s.dash ? [6, 4] : [],
        borderWidth: 2,
        borderCapStyle: 'round',
        borderJoinStyle: 'round',
        tension: 0.3,
        spanGaps: true,
        pointRadius: (ctx) => (!s.dash && ctx.dataIndex === s.data.length - 1 ? 4 : 0),
        pointHoverRadius: 5,
        pointBackgroundColor: s.color,
        pointBorderColor: t.surface,
        pointBorderWidth: 2,
        pointHitRadius: 12,
      })),
    },
    options: {
      responsive: true,
      maintainAspectRatio: false,
      // Keine Startanimation: Chart.js zeichnet sonst nach einer Größenänderung
      // (z. B. in CSS-Grid-Zellen) das letzte Bild mit veralteten Positionen.
      animation: false,
      interaction: { mode: 'index', intersect: false },
      plugins: {
        legend: { display: false },
        crosshair: { color: t.axis },
        tooltip: {
          ...tooltipStyle(t),
          callbacks: {
            label: (ctx) => ` ${fmt(ctx.parsed.y, decimals)} ${unit}${series.length > 1 ? `  ${ctx.dataset.label}` : ''}`,
            labelPointStyle: () => ({ pointStyle: 'line', rotation: 0 }),
          },
        },
      },
      scales: axes(t, { unit, beginAtZero, suggestedMin, suggestedMax }),
    },
    plugins: [crosshair],
  }));
}

/** Kleine Verlaufslinie in einer Kennzahlen-Kachel: Verlauf zurückhaltend, aktueller Wert betont. */
export function sparkline(canvas, { labels, data, unit = '', decimals = 0 }) {
  const t = tokens();
  return track(new Chart(canvas, {
    type: 'line',
    data: {
      labels,
      datasets: [{
        data,
        borderColor: t.muted,
        borderWidth: 2,
        tension: 0.35,
        spanGaps: true,
        fill: false,
        pointRadius: (ctx) => (ctx.dataIndex === data.length - 1 ? 4 : 0),
        pointBackgroundColor: t.accent,
        pointBorderColor: t.surface,
        pointBorderWidth: 2,
        pointHitRadius: 10,
      }],
    },
    options: {
      responsive: true,
      maintainAspectRatio: false,
      animation: false,
      interaction: { mode: 'index', intersect: false },
      layout: { padding: { top: 6, bottom: 6, left: 2, right: 6 } },
      plugins: {
        legend: { display: false },
        tooltip: {
          ...tooltipStyle(t),
          displayColors: false,
          callbacks: { label: (ctx) => `${fmt(ctx.parsed.y, decimals)} ${unit}` },
        },
      },
      scales: { x: { display: false }, y: { display: false, grace: '10%' } },
    },
  }));
}

/** Rundung nur am oberen Ende des obersten sichtbaren Segments, eckig an der Grundlinie. */
function topRadius(ctx) {
  const { chart, dataIndex, datasetIndex } = ctx;
  const above = chart.data.datasets.some((d, j) => j > datasetIndex && d.type !== 'line'
    && chart.isDatasetVisible(j) && (d.data[dataIndex] ?? 0) > 0);
  return above ? 0 : { topLeft: 4, topRight: 4, bottomLeft: 0, bottomRight: 0 };
}

/** 2-px-Lücke in Hintergrundfarbe zwischen gestapelten Segmenten. */
function gapBorder(ctx) {
  const { chart, dataIndex, datasetIndex } = ctx;
  const above = chart.data.datasets.some((d, j) => j > datasetIndex && d.type !== 'line'
    && chart.isDatasetVisible(j) && (d.data[dataIndex] ?? 0) > 0);
  return { top: above ? 2 : 0, bottom: 0, left: 0, right: 0 };
}

/**
 * Säulendiagramm, optional gestapelt, optional mit Zielmarke je Säule.
 * @param series [{ label, data, color }]
 * @param target { label, data } – kurze waagerechte Marke in Textfarbe
 */
export function barChart(canvas, { labels, series, target, unit = '', decimals = 0, stacked = false }) {
  const t = tokens();
  const datasets = series.map((s) => ({
    type: 'bar',
    label: s.label,
    data: s.data,
    backgroundColor: s.color,
    hoverBackgroundColor: withAlpha(s.color, 0.8),
    borderColor: t.surface,
    borderWidth: stacked ? gapBorder : 0,
    borderRadius: topRadius,
    borderSkipped: false,
    maxBarThickness: 24,
    categoryPercentage: 0.7,
    barPercentage: 0.9,
    order: 2,
  }));
  if (target) {
    datasets.push({
      type: 'line',
      label: target.label,
      data: target.data,
      showLine: false,
      pointStyle: 'line',
      pointRadius: 13,
      pointHoverRadius: 13,
      pointBorderWidth: 2,
      pointHoverBorderWidth: 3,
      borderColor: t.text,
      backgroundColor: t.text,
      order: 1,
    });
  }
  return track(new Chart(canvas, {
    type: 'bar',
    data: { labels, datasets },
    options: {
      responsive: true,
      maintainAspectRatio: false,
      // Keine Startanimation: Chart.js zeichnet sonst nach einer Größenänderung
      // (z. B. in CSS-Grid-Zellen) das letzte Bild mit veralteten Positionen.
      animation: false,
      interaction: { mode: 'index', intersect: false },
      plugins: {
        legend: { display: false },
        tooltip: {
          ...tooltipStyle(t),
          filter: (item) => item.parsed.y != null && (item.dataset.type === 'line' || item.parsed.y !== 0),
          callbacks: {
            label: (ctx) => ` ${fmt(ctx.parsed.y, decimals)} ${unit}  ${ctx.dataset.label}`,
            labelPointStyle: (ctx) => ({ pointStyle: ctx.dataset.type === 'line' ? 'line' : 'rect', rotation: 0 }),
          },
        },
      },
      scales: axes(t, { unit, beginAtZero: true, stacked }),
    },
  }));
}
