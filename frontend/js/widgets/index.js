/**
 * Dashboard-Widgets: schlicht als Übersicht, ein Klick führt zur datenreichen Detailseite.
 * Jedes Widget hat render() (HTML) und optional mount() (Diagramme nach dem Einfügen).
 */
import { html } from '../lib/dom.js';
import { dateMedium, dayMonth, duration, num, relativeDay, signed, weekdayShort } from '../lib/format.js';
import { state } from '../lib/state.js';
import { barChart, sparkline, tokens } from '../ui/charts.js';
import {
  batteryStatus, batteryVisual, energyStatus, legend, meter, sessionRow, sportClass, status,
} from '../ui/components.js';
import { icon } from '../ui/icons.js';
import { explainButton } from '../ui/explain.js';
import { addDays, dateRange } from '../../shared/dates.js';
import { METRIC_TYPES, WEEKDAYS } from '../../shared/constants.js';

const noData = (text = 'Noch keine Daten.', hint = 'Werte eintragen oder Apple Health importieren') => html`
  <div class="stack" style="gap:4px"><span class="stat-value" aria-hidden="true">–</span><span class="small muted">${text}</span><span class="tiny muted">${hint}</span></div>`;

/** Messwert-Widget: aktueller Wert, Trend zur Vorwoche, Verlauf als Sparkline. */
function metricWidget(type, { downIsGood = null, extra } = {}) {
  return {
    render(d) {
      const m = d.body.metrics[type];
      const def = METRIC_TYPES[type];
      if (!m?.latest) return noData();
      const good = typeof downIsGood === 'function' ? downIsGood() : downIsGood;
      const trendClass = m.trend == null || good == null || m.trend === 0
        ? '' : (m.trend < 0) === good ? 'good' : 'bad';
      return html`
        <div>
          <div class="stat-value">${num(m.latest.value, def.decimals)}<span class="unit">${def.unit}</span></div>
          <div class="delta ${trendClass}">${m.trend != null ? `${signed(m.trend, def.decimals)} ${def.unit} zur Vorwoche` : `Stand ${dateMedium(m.latest.date)}`}</div>
          ${extra ? extra(d) : ''}
        </div>
        ${m.series.length > 1 ? html`<div class="sparkline"><canvas data-spark="${type}" role="img" aria-label="Verlauf ${def.label}, 30 Tage"></canvas></div>` : ''}`;
    },
    mount(el, d) {
      const canvas = el.querySelector(`[data-spark="${type}"]`);
      const m = d.body.metrics[type];
      if (canvas) {
        sparkline(canvas, {
          labels: m.series.map((p) => dayMonth(p.date)),
          data: m.series.map((p) => p.value),
          unit: METRIC_TYPES[type].unit,
          decimals: METRIC_TYPES[type].decimals,
        });
      }
    },
  };
}

const BRIEFING_LEVEL = { good: 'check-circle', info: 'info', warning: 'alert-triangle' };
const LOAD_LEVEL = { good: 'good', info: 'warning', warning: 'warning', critical: 'critical' };

export const WIDGET_DEFS = {
  // Tägliche Kurzmeldung des Coaches (F10): regelbasiert, auf Wunsch von Claude formuliert
  briefing: {
    icon: 'message',
    href: '/coach',
    render(d, size) {
      const b = d.briefing;
      if (!b) return noData();
      const parts = b.parts ?? [];
      return html`
        ${b.source === 'ai'
          ? html`<p class="briefing-text">${b.text}</p>`
          : html`<ul class="briefing-parts">${parts.map((p) => html`<li class="status-${p.level === 'info' ? 'neutral' : p.level}">${icon(BRIEFING_LEVEL[p.level] ?? 'info', 'icon icon-sm')}<span>${p.text}</span></li>`)}</ul>`}
        <div class="row-between wrap tiny muted">
          <span>${b.source === 'ai' ? 'Von der KI formuliert' : 'Aus deinen Daten zusammengestellt'}</span>
          ${b.source !== 'ai' && b.aiAvailable && size !== 's' ? html`<button type="button" class="btn btn-ghost btn-sm" data-briefing-ai>Von der KI formulieren lassen</button>` : ''}
        </div>`;
    },
  },

  // Trainingslast akut : chronisch (F7)
  load: {
    icon: 'activity',
    href: '/body?tab=analysen',
    render(d, size) {
      const l = d.load;
      if (!l || l.ratio == null) return noData('Noch keine Trainingslast.', 'Trainings eintragen oder importieren');
      return html`
        <div class="row-between" style="align-items:flex-start">
          <div><div class="stat-value">${num(l.ratio, 2)}</div><div class="tiny muted">7 Tage zu 28 Tagen</div></div>
          ${explainButton('load')}
        </div>
        ${status(LOAD_LEVEL[l.status.level] ?? 'warning', l.status.label)}
        ${size === 'm' ? html`<div class="sparkline"><canvas data-load-spark role="img" aria-label="Verhältnis der letzten 28 Tage"></canvas></div>` : ''}
        <span class="tiny muted">7 Tage: ${num(l.weekLoad)} Punkte · Vorwoche ${num(l.previousWeekLoad)}</span>`;
    },
    mount(el, d) {
      const canvas = el.querySelector('[data-load-spark]');
      if (!canvas) return;
      const series = d.load.series.filter((p) => p.ratio != null);
      sparkline(canvas, { labels: series.map((p) => dayMonth(p.date)), data: series.map((p) => p.ratio), decimals: 2 });
    },
  },

  energy: {
    icon: 'zap',
    href: '/body?tab=analysen',
    render(d, size) {
      const e = d.energy;
      const level = energyStatus(e.current);
      return html`
        <div class="row-between" style="align-items:flex-end">
          <div class="stat-hero">${e.current}<span class="unit">/100</span></div>
          ${status(level, e.label)}
        </div>
        ${meter(e.current, { level: level === 'good' ? '' : level, label: `Energielevel ${e.current} von 100` })}
        <div>
          <div class="small"><strong>Heute empfohlen:</strong> ${e.recommendation.summary}</div>
          ${e.planCheck.status === 'reduce' ? html`<div class="mt-4">${status('warning', 'Geplantes Training ist heute zu viel')}</div>` : ''}
          ${e.planCheck.status === 'ok' ? html`<div class="mt-4">${status('good', 'Geplantes Training passt')}</div>` : ''}
          ${e.dataPoints < 3 ? html`<div class="tiny muted mt-4">Basis: ${e.dataPoints} von 3 Erholungswerten (Schlaf, HRV, Ruhepuls)</div>` : ''}
        </div>
        ${size === 'm' ? html`<div class="row wrap tiny muted" style="gap:14px">
          ${e.components.map((c) => html`<span>${c.label}: <strong class="tabular">${signed(c.points)}</strong>${c.hasData ? '' : '*'}</span>`)}
        </div>` : ''}`;
    },
  },

  kcal: {
    icon: 'battery',
    href: '/nutrition',
    render(d, size) {
      const b = d.nutrition.today.battery;
      const t = d.nutrition.today.targets;
      return html`
        <div>
          <div class="stat-value">${num(Math.abs(b.remaining))}<span class="unit">kcal</span></div>
          <div class="small muted">${b.remaining >= 0 ? 'noch offen heute' : 'über dem Tagesziel'}</div>
        </div>
        ${batteryVisual(b)}
        <div class="row-between wrap">
          ${batteryStatus(b)}
          ${size === 'm' && t.breakdown.training ? html`<span class="tiny muted">inkl. ${num(t.breakdown.training)} kcal Training</span>` : ''}
        </div>`;
    },
  },

  today: {
    icon: 'calendar',
    href: '/training',
    render(d) {
      const { today, upcoming, activePlans } = d.training;
      if (!activePlans) {
        return html`<div class="stack"><p class="muted">Du hast noch keinen Trainingsplan.</p>
          <a class="btn btn-primary btn-sm" href="#/training/new" style="align-self:flex-start">Plan erstellen</a></div>`;
      }
      if (!today.length) {
        const next = upcoming[0];
        return html`<div class="stack">
          <div><div class="stat-value" style="font-size:22px">Ruhetag</div><p class="small muted">Erholung gehört zum Training.</p></div>
          ${next ? html`<div><div class="tiny muted" style="margin-bottom:6px">Als Nächstes · ${relativeDay(next.date)}</div>${sessionRow(next, { action: false })}</div>` : ''}
        </div>`;
      }
      return html`<div class="stack" style="gap:8px">${today.map((s) => sessionRow(s))}</div>`;
    },
  },

  'kcal-week': {
    icon: 'chart',
    href: '/nutrition?tab=woche',
    render(d) {
      const w = d.nutrition.week;
      const s = w.summary;
      return html`
        ${legend([{ label: 'Gegessen', color: 'var(--chart-brand)' }, { label: 'Ziel', color: 'var(--text-primary)', shape: 'line' }])}
        <div class="chart-box"><canvas data-week-chart role="img" aria-label="Kalorien pro Tag: gegessen und Ziel"></canvas></div>
        <div class="row-between small">
          <span class="muted">${s.loggedDays} von 7 Tagen erfasst</span>
          <span>Bilanz <strong class="tabular">${signed(s.balance)} kcal</strong>${s.loggedDays ? html` <span class="muted">(≈ ${signed(s.estimatedWeightChangeKg, 1)} kg)</span>` : ''}</span>
        </div>`;
    },
    mount(el, d) {
      const w = d.nutrition.week;
      barChart(el.querySelector('[data-week-chart]'), {
        labels: w.days.map((x) => weekdayShort(x.date)),
        series: [{ label: 'Gegessen', data: w.days.map((x) => (x.logged ? x.intake : null)), color: tokens().color('--chart-brand') }],
        target: { label: 'Ziel', data: w.days.map((x) => x.target) },
        unit: 'kcal',
      });
    },
  },

  'training-week': {
    icon: 'activity',
    href: '/training',
    render(d) {
      const w = d.training.week;
      const days = dateRange(w.start, addDays(w.start, 6));
      const pct = w.minutesPlanned ? (w.minutesDone / w.minutesPlanned) * 100 : 0;
      return html`
        <div class="week-dots">
          ${days.map((date, i) => {
            const items = w.sessions.filter((s) => s.date === date);
            return html`<div class="day ${date === d.date ? 'today' : ''}">
              <span>${WEEKDAYS[i]}</span>
              <span class="pips">${items.map((s) => html`<span class="pip ${sportClass(s.sport)} ${s.status}" title="${s.title}"></span>`)}</span>
            </div>`;
          })}
        </div>
        <div>
          <div class="row-between small mt-8"><span><strong>${w.done}</strong> von ${w.planned} Einheiten</span><span class="muted tabular">${duration(w.minutesDone)} / ${duration(w.minutesPlanned)}</span></div>
          <div class="mt-8">${meter(pct, { thin: true, label: `${Math.round(pct)} % des Wochenumfangs erledigt` })}</div>
        </div>`;
    },
  },

  goal: {
    icon: 'flag',
    href: '/training',
    render(d) {
      const g = d.training.goal;
      if (!g) {
        return html`<div class="stack"><p class="muted small">Kein Wettkampf geplant.</p>
          <a class="btn btn-sm" href="#/training/new" style="align-self:flex-start">Ziel festlegen</a></div>`;
      }
      return html`
        <div>
          <div class="stat-value">${g.daysLeft}<span class="unit">${g.daysLeft === 1 ? 'Tag' : 'Tage'}</span></div>
          <div class="small muted">bis ${g.title.split('–')[0].trim()} am ${dateMedium(g.eventDate)}</div>
        </div>
        <div>
          <div class="tiny muted" style="margin-bottom:6px">${g.doneCount} von ${g.sessionCount} Einheiten erledigt</div>
          ${meter(g.progress * 100, { thin: true, label: 'Fortschritt im Plan' })}
        </div>
        ${g.prediction?.available ? html`<div class="small row" style="gap:6px">${icon('clock', 'icon icon-sm')}<span>Prognose <strong class="tabular">${g.prediction.formatted.replace(' h', '').replace(' min', '')}</strong> ${g.prediction.formatted.endsWith('h') ? 'h' : 'min'}</span>${explainButton('race')}</div>` : ''}`;
    },
    hrefFor: (d) => (d.training.goal ? `/training/plan/${d.training.goal.planId}` : '/training'),
  },

  weight: {
    icon: 'scale',
    href: '/body?metric=weight',
    ...metricWidget('weight', {
      extra: (d) => {
        const f = d.body.weightForecast;
        if (!f || !f.targetWeightKg) return '';
        if (f.status === 'on_track') return html`<div class="tiny muted">Ziel ${num(f.targetWeightKg, 1)} kg ≈ ${dateMedium(f.etaDate)}</div>`;
        if (f.status === 'reached') return html`<div class="tiny text-good">Zielgewicht erreicht</div>`;
        return html`<div class="tiny muted">Ziel ${num(f.targetWeightKg, 1)} kg</div>`;
      },
      // Ob ein sinkendes Gewicht „gut“ ist, hängt vom Ziel ab
      downIsGood: () => {
        const goal = state.user?.profile?.nutritionGoal;
        if (goal === 'lose' || goal === 'lose_slow') return true;
        if (goal === 'gain') return false;
        return null;
      },
    }),
  },

  'fitness-age': {
    icon: 'heart',
    href: '/body?tab=analysen',
    render(d) {
      const f = d.fitnessAge;
      if (!f.available) return noData('Fitnessalter nicht berechenbar.', 'VO2max oder Ruhepuls eintragen');
      const younger = f.difference < 0;
      return html`
        <div>
          <div class="stat-value">${f.fitnessAge}<span class="unit">Jahre</span></div>
          <div class="delta ${f.difference === 0 ? '' : younger ? 'good' : 'bad'}">
            ${f.difference === 0 ? 'wie dein Alter' : `${Math.abs(f.difference)} Jahre ${younger ? 'jünger' : 'älter'} als ${f.actualAge}`}
          </div>
        </div>
        <span class="tiny muted">VO2max ${num(f.vo2max, 1)} · ${f.category}</span>`;
    },
  },

  macros: {
    icon: 'utensils',
    href: '/nutrition',
    render(d) {
      const { totals, targets } = d.nutrition.today;
      const rows = [['Eiweiß', totals.protein, targets.protein], ['Kohlenhydrate', totals.carbs, targets.carbs], ['Fett', totals.fat, targets.fat]];
      return html`<div class="stack" style="gap:12px">${rows.map(([label, value, target]) => html`
        <div class="macro-row"><span class="muted">${label}</span>
          ${meter(target ? (value / target) * 100 : 0, { thin: true, level: value > target * 1.1 ? 'warning' : '', label: `${label}: ${num(value)} von ${num(target)} g` })}
          <span class="tabular small">${num(value)} / ${num(target)} g</span></div>`)}</div>`;
    },
  },

  // Tages-Check-in (Insights): wie viele Fragen heute beantwortet sind, dazu der stärkste Fund
  checkin: {
    icon: 'scatter',
    href: '/insights',
    render(d, size) {
      const c = d.checkin;
      if (!c?.total) {
        return html`<div class="stack" style="gap:4px"><span class="stat-value" aria-hidden="true">–</span>
          <span class="small muted">Noch keine Fragen</span><span class="tiny muted">Ein paar Fragen am Abend zeigen, was deine Erholung beeinflusst</span></div>`;
      }
      const done = c.answered === c.total;
      return html`
        <div>
          <div class="stat-value">${c.answered}<span class="unit">von ${c.total}</span></div>
          <div class="small muted">${done ? 'Heute alles beantwortet' : 'Fragen heute beantwortet'}</div>
        </div>
        ${meter((c.answered / c.total) * 100, { thin: true, level: done ? 'good' : '', label: `${c.answered} von ${c.total} Fragen beantwortet` })}
        ${c.top && size === 'm' ? html`<p class="tiny muted" style="margin:0">${c.top.title}: <span class="mono">${c.top.value} ${c.top.unit}</span></p>` : ''}`;
    },
  },

  // Connect: offene Einladungen und das nächste gemeinsame Training (auf dem Handy der Weg zu Connect)
  connect: {
    icon: 'users',
    href: '/connect',
    render(d, size) {
      const c = d.connect;
      if (!c?.friends) {
        return html`<div class="stack" style="gap:4px"><span class="stat-value" aria-hidden="true">–</span>
          <span class="small muted">Noch niemand verbunden</span><span class="tiny muted">Lade Freunde ein und trainiert zusammen</span></div>`;
      }
      if (c.incoming) {
        return html`<div><div class="stat-value">${c.incoming}</div><div class="small muted">${c.incoming === 1 ? 'Einladung wartet' : 'Einladungen warten'} auf dich</div></div>`;
      }
      if (c.next) {
        return html`<div><div class="small muted">Nächstes gemeinsames Training</div>
          <div class="strong mt-4">${c.next.title} mit ${c.next.with.name.split(' ')[0]}</div>
          <div class="small muted tabular">${relativeDay(c.next.date)} · ${c.next.time} Uhr</div></div>`;
      }
      return html`<div><div class="stat-value">${c.friends}</div><div class="small muted">${c.friends === 1 ? 'Freund' : 'Freunde'} verbunden</div>
        ${size === 'm' ? html`<div class="tiny muted mt-4">Plant ein gemeinsames Training</div>` : ''}</div>`;
    },
  },

  // Trinken und Koffein: Stand heute, ein Tipp trägt 250 ml Wasser ein
  drinks: {
    icon: 'droplet',
    href: '/nutrition',
    render(d, size) {
      const x = d.drinks;
      if (!x) return noData();
      const liters = (ml) => (ml >= 1000 ? `${num(ml / 1000, ml % 100 ? 2 : 1)} l` : `${num(ml)} ml`);
      const warn = x.hints.find((h) => h.level === 'critical' || h.level === 'warning');
      return html`
        <div>
          <div class="stat-value">${liters(x.totalMl)}<span class="unit">von ${liters(x.goalMl)}</span></div>
          <div class="small muted">${x.caffeineMg ? `${num(x.caffeineMg)} mg Koffein heute` : 'heute getrunken'}</div>
        </div>
        ${meter(x.percent, { level: x.percent >= 100 ? 'good' : '', label: `${liters(x.totalMl)} von ${liters(x.goalMl)} getrunken` })}
        ${warn && size === 'm' ? status(warn.level, warn.level === 'warning' ? `Koffein um ${x.bedtime} Uhr: ca. ${num(x.caffeineAtBedtimeMg)} mg` : 'Über 400 mg Koffein') : ''}
        <button type="button" class="btn btn-sm" data-drink-quick style="align-self:flex-start">${icon('droplet', 'icon icon-sm')} +250 ml Wasser</button>`;
    },
  },

  sleep: {
    icon: 'moon',
    href: '/body?metric=sleep_hours',
    ...metricWidget('sleep_hours', {
      extra: (d) => (d.body.metrics.sleep_hours.average7 ? html`<div class="tiny muted">Ø 7 Tage: ${num(d.body.metrics.sleep_hours.average7, 1)} h</div>` : ''),
    }),
  },

  'resting-hr': {
    icon: 'pulse',
    href: '/body?metric=resting_hr',
    ...metricWidget('resting_hr', {
      downIsGood: true,
      extra: (d) => (d.body.metrics.hrv.latest ? html`<div class="tiny muted">HRV ${num(d.body.metrics.hrv.latest.value)} ms</div>` : ''),
    }),
  },

  steps: {
    icon: 'footprints',
    href: '/body?metric=steps',
    ...metricWidget('steps', {
      extra: (d) => (d.body.metrics.steps.average7 ? html`<div class="tiny muted">Ø 7 Tage: ${num(d.body.metrics.steps.average7)}</div>` : ''),
    }),
  },
};
