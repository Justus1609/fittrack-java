/**
 * Admin: KI-Zugänge freigeben/entziehen und Tokenlimits pro Nutzer setzen.
 * Gesundheitsdaten sind hier bewusst nicht sichtbar.
 */
import { $, html, render } from '../lib/dom.js';
import { get, patch } from '../lib/api.js';
import { dateMedium, dayMonth, num } from '../lib/format.js';
import { state } from '../lib/state.js';
import { mountPage, pageHeader } from '../ui/layout.js';
import { bindChartTables, chartCard, emptyState, loadingBlock, meter, status } from '../ui/components.js';
import { barChart, destroyCharts, tokens } from '../ui/charts.js';
import { busy, confirmDialog, toast, toastError } from '../ui/feedback.js';
import { icon } from '../ui/icons.js';

const STATUS = {
  pending: ['warning', 'Wartet'],
  approved: ['good', 'Freigegeben'],
  rejected: ['critical', 'Abgelehnt'],
  revoked: ['critical', 'Entzogen'],
};
const KIND_LABEL = { training_plan: 'Trainingspläne', meal_plan: 'Essenspläne', chat: 'KI-Coach', briefing: 'Kurzmeldung', food_parse: 'Freitext-Tagebuch', fridge: 'Kühlschrank-Rezepte', food_photo: 'Foto-Erkennung', telegram_food: 'Essen per Telegram' };

function uptime(seconds) {
  const d = Math.floor(seconds / 86400);
  const h = Math.floor((seconds % 86400) / 3600);
  const m = Math.floor((seconds % 3600) / 60);
  return d ? `${d} T ${h} h` : h ? `${h} h ${m} min` : `${m} min`;
}

const mb = (bytes) => `${num(bytes / (1024 * 1024), 1)} MB`;

function systemCard(sys) {
  return html`<section class="card">
    <div class="card-header"><div><h2>Systemstatus</h2><div class="sub">${sys.server} · Java ${sys.java}</div></div>
      ${sys.warnings.length ? status('warning', `${sys.warnings.length} Hinweis${sys.warnings.length === 1 ? '' : 'e'}`) : status('good', 'Läuft')}</div>
    <table class="table"><tbody>
      <tr><td class="muted">Version</td><td class="num">${sys.version}${sys.commit ? html` · <code>${sys.commit}</code>` : ''}</td></tr>
      ${sys.buildTime ? html`<tr><td class="muted">Gebaut</td><td class="num">${new Date(sys.buildTime).toLocaleString('de-DE')}</td></tr>` : ''}
      <tr><td class="muted">Laufzeit</td><td class="num">${uptime(sys.uptimeSeconds)} (seit ${new Date(sys.startedAt).toLocaleString('de-DE')})</td></tr>
      <tr><td class="muted">Datenbank</td><td class="num">${mb(sys.databaseBytes)}</td></tr>
      <tr><td class="muted">Arbeitsspeicher</td><td class="num">${num(sys.memoryUsedMb)} von ${num(sys.memoryMaxMb)} MB</td></tr>
      <tr><td class="muted">Aktive Sitzungen</td><td class="num">${num(sys.activeSessions)}</td></tr>
      <tr><td class="muted">Zugriff</td><td class="num">${sys.localOnly ? 'nur dieser Rechner' : 'Netzwerk'} · Cookies ${sys.secureCookies ? 'nur HTTPS' : 'auch HTTP'} · Log ${sys.logLevel}</td></tr>
    </tbody></table>
    ${sys.warnings.length ? html`<ul class="checks mt-12">${sys.warnings.map((w) => html`<li class="status-warning">${icon('alert-triangle')}<div class="small">${w}</div></li>`)}</ul>` : ''}
  </section>`;
}

const FILTERS = [
  { key: 'all', label: 'Alle' },
  { key: 'pending', label: 'Wartend' },
  { key: 'approved', label: 'Freigegeben' },
  { key: 'blocked', label: 'Abgelehnt/Entzogen' },
];

export async function adminPage() {
  const page = mountPage('admin', loadingBlock());
  if (state.user?.role !== 'admin') {
    render(page, html`<div class="card">${emptyState({ iconName: 'lock', title: 'Kein Zugriff', text: 'Dieser Bereich ist nur für Admins.' })}</div>`);
    return;
  }
  let data;
  let filter = 'all';
  bindChartTables(page);

  function userActions(u) {
    if (u.role === 'admin') return html`<span class="tiny muted">Admin</span>`;
    const buttons = [];
    if (u.aiStatus !== 'approved') buttons.push(html`<button type="button" class="btn btn-sm btn-primary" data-set="approved" data-id="${u.id}">${icon('check', 'icon icon-sm')} Freigeben</button>`);
    if (u.aiStatus === 'pending') buttons.push(html`<button type="button" class="btn btn-sm" data-set="rejected" data-id="${u.id}">Ablehnen</button>`);
    if (u.aiStatus === 'approved') buttons.push(html`<button type="button" class="btn btn-sm btn-danger" data-set="revoked" data-id="${u.id}">Entziehen</button>`);
    return html`<div class="row" style="gap:6px;justify-content:flex-end">${buttons}</div>`;
  }

  function usageCell(u) {
    const pct = u.effectiveLimit ? (u.tokensMonth / u.effectiveLimit) * 100 : 0;
    return html`<div style="min-width:150px">
      <div class="tiny tabular">${num(u.tokensMonth)} / ${num(u.effectiveLimit)}</div>
      <div class="mt-4">${meter(pct, { thin: true, level: pct >= 90 ? 'warning' : '', label: `${Math.round(pct)} % des Limits` })}</div>
    </div>`;
  }

  function renderPage() {
    const { totals, ai } = data;
    const pending = data.users.filter((u) => u.aiStatus === 'pending');
    const visible = data.users.filter((u) => filter === 'all'
      || (filter === 'blocked' ? ['rejected', 'revoked'].includes(u.aiStatus) : u.aiStatus === filter));
    const globalPct = totals.globalLimit ? (totals.tokensMonth / totals.globalLimit) * 100 : 0;

    render(page, html`
      ${pageHeader({
        title: 'Admin',
        lead: 'KI-Zugänge freigeben und Tokenlimits verwalten. Gesundheitsdaten der Nutzer sind hier bewusst nicht sichtbar.',
        actions: html`<button type="button" class="btn" data-reload>${icon('refresh', 'icon icon-sm')} Aktualisieren</button>`,
      })}

      <div class="grid grid-4">
        <div class="card"><div class="stat-label">Offene Anfragen</div><div class="stat-value">${totals.pending}</div>
          <div class="small muted">von ${totals.users} Konten</div></div>
        <div class="card"><div class="stat-label">KI freigegeben</div><div class="stat-value">${totals.approved}</div></div>
        <div class="card"><div class="stat-label">Tokens im ${data.month.split('-').reverse().join('/')}</div>
          <div class="stat-value">${num(totals.tokensMonth)}</div>
          <div class="mt-8">${meter(globalPct, { thin: true, level: globalPct >= 90 ? 'warning' : '', label: 'Anteil am Gesamtlimit' })}</div>
          <div class="tiny muted mt-4">Gesamtlimit ${num(totals.globalLimit)}</div></div>
        <div class="card"><div class="stat-label">Geschätzte Kosten</div><div class="stat-value">${num(totals.costUsd, 2)}<span class="unit">$</span></div>
          <div class="tiny muted">diesen Monat, nach Listenpreis</div></div>
      </div>

      <div class="grid grid-2 mt-16">
        <section class="card">
          <div class="card-header"><div><h2>KI-Anbindung</h2></div>
            ${ai.configured ? status('good', 'API-Key hinterlegt') : status('warning', 'Kein API-Key')}</div>
          ${ai.configured
            ? html`<p class="small">Modell <strong>${ai.modelLabel}</strong> (${ai.model}), Effort <strong>${ai.effort}</strong>. Standardlimit pro Nutzer: ${num(ai.defaultMonthlyLimit)} Tokens/Monat, höchstens ${ai.dailyPlanLimit} Plan-Generierungen pro Tag.</p>`
            : html`<p class="small">Trage <code>ANTHROPIC_API_KEY</code> in <code>~/.fittrack/fittrack.properties</code> ein und starte Tomcat neu. Bis dahin nutzen freigegebene Nutzer den Vorlagen-Generator und den Demo-Coach.</p>`}
        </section>
        <section class="card">
          <div class="card-header"><div><h2>Lebensmittel-API</h2></div>
            ${data.food.usda.configured ? status('good', 'API-Key hinterlegt') : status('warning', 'Kein API-Key')}</div>
          ${data.food.usda.configured
            ? html`<p class="small"><strong>${data.food.usda.label}</strong> ergänzt die Suche um englische Einträge (gemeinfrei, 1.000 Anfragen pro Stunde). Deutsche Suchbegriffe werden automatisch übersetzt.</p>`
            : html`<p class="small">Trage <code>USDA_API_KEY</code> in <code>~/.fittrack/fittrack.properties</code> ein und starte Tomcat neu. Bis dahin sucht FitTrack nur in der eigenen Lebensmitteldatenbank.</p>`}
        </section>
      </div>

      <div class="grid grid-3 mt-16" style="align-items:start">
        <div class="span-2">${chartCard({
          id: 'usage-chart',
          title: 'Tokenverbrauch pro Tag',
          sub: 'Letzte 30 Tage, Eingabe + Ausgabe, nach Modell',
          height: 'md',
          legendItems: data.byDay.models.map((m, i) => ({ label: m.label, color: `var(--series-${i + 1})` })),
          table: {
            head: ['Tag', ...data.byDay.models.map((m) => m.label), 'Anfragen'],
            rows: [...data.byDay.days].reverse().filter((d) => d.requests).map((d) => [dateMedium(d.date), ...data.byDay.models.map((m) => num(d.tokens[m.id] ?? 0)), num(d.requests)]),
          },
        })}
        <section class="card mt-16">
          <div class="card-header"><div><h3>Nach Funktion</h3><div class="sub">Diesen Monat</div></div></div>
          ${data.byKind.length ? html`<table class="table"><thead><tr><th>Funktion</th><th class="num">Anfragen</th><th class="num">Tokens</th></tr></thead><tbody>
            ${data.byKind.map((k) => html`<tr><td>${KIND_LABEL[k.kind] ?? k.kind}</td><td class="num">${num(k.requests)}</td><td class="num">${num(k.input + k.output)}</td></tr>`)}
          </tbody></table>` : html`<p class="small muted">Noch keine Nutzung in diesem Monat.</p>`}
        </section></div>
        ${systemCard(data.system)}
      </div>

      <section class="section">
        <div class="section-title"><h2>Offene Anfragen</h2></div>
        <div class="card">${pending.length
          ? html`<div class="stack" style="gap:8px">${pending.map((u) => html`
            <div class="session-row">
              <div class="grow"><div class="title">${u.name}</div><div class="meta">${u.email} · registriert am ${dateMedium(u.createdAt.slice(0, 10))}</div></div>
              ${userActions(u)}
            </div>`)}</div>`
          : html`<p class="small muted">Keine offenen Anfragen.</p>`}</div>
      </section>

      <section class="section">
        <div class="section-title">
          <h2>Alle Nutzer</h2>
          <div class="segmented" role="group" aria-label="Filter">${FILTERS.map((f) => html`<button type="button" data-filter="${f.key}" aria-pressed="${String(f.key === filter)}">${f.label}</button>`)}</div>
        </div>
        <div class="card card-flush"><div class="table-wrap"><table class="table">
          <thead><tr><th>Name</th><th>E-Mail</th><th>Registriert</th><th>KI-Status</th><th>Tokens diesen Monat</th><th>Eigenes Limit</th><th><span class="visually-hidden">Aktionen</span></th></tr></thead>
          <tbody>${visible.map((u) => {
            const [level, label] = STATUS[u.aiStatus] ?? STATUS.pending;
            return html`<tr>
              <td class="nowrap"><strong>${u.name}</strong>${u.role === 'admin' ? html` <span class="badge">Admin</span>` : ''}</td>
              <td class="small">${u.email}</td>
              <td class="small nowrap">${dateMedium(u.createdAt.slice(0, 10))}</td>
              <td>${status(level, label)}</td>
              <td>${usageCell(u)}</td>
              <td><form class="row" style="gap:6px" data-limit-form="${u.id}">
                <label class="visually-hidden" for="limit-${u.id}">Tokenlimit für ${u.name}</label>
                <input class="input" id="limit-${u.id}" name="limit" type="number" min="0" step="1000" style="width:130px;min-height:32px"
                  value="${u.tokenLimit ?? ''}" placeholder="Standard" title="Standard: ${num(ai.defaultMonthlyLimit)} Tokens">
                <button type="submit" class="btn btn-sm btn-ghost" aria-label="Limit speichern">${icon('check', 'icon icon-sm')}</button>
              </form></td>
              <td>${userActions(u)}</td>
            </tr>`;
          })}</tbody>
        </table></div></div>
        <p class="tiny muted mt-8">Leeres Limit = Standardwert aus fittrack.properties (${num(ai.defaultMonthlyLimit)} Tokens). Das Limit gilt pro Kalendermonat und umfasst alle KI-Funktionen (Pläne und Coach).</p>
      </section>`);
  }

  function mountChart() {
    const canvas = $('#usage-chart', page);
    if (!canvas) return;
    const t = tokens();
    const days = data.byDay.days;
    barChart(canvas, {
      labels: days.map((d) => dayMonth(d.date)),
      series: data.byDay.models.map((m, i) => ({ label: m.label, data: days.map((d) => d.tokens[m.id] ?? 0), color: t.series(i + 1) })),
      unit: 'Tokens',
      stacked: true,
    });
  }

  async function load() {
    try {
      data = await get('/admin/overview');
      destroyCharts(page);
      renderPage();
      mountChart();
    } catch (err) {
      toastError(err);
    }
  }

  page.addEventListener('click', async (e) => {
    if (e.target.closest('[data-reload]')) return load();
    const filterBtn = e.target.closest('[data-filter]');
    if (filterBtn) {
      filter = filterBtn.dataset.filter;
      destroyCharts(page);
      renderPage();
      mountChart();
      return undefined;
    }
    const setBtn = e.target.closest('[data-set]');
    if (setBtn) {
      const next = setBtn.dataset.set;
      const user = data.users.find((u) => u.id === Number(setBtn.dataset.id));
      if (next === 'revoked' && !(await confirmDialog({ title: 'KI-Zugang entziehen?', text: `${user.name} kann danach den KI-Coach nicht mehr nutzen; Pläne entstehen wieder ohne KI.`, confirmLabel: 'Entziehen', danger: true }))) return undefined;
      await busy(setBtn, async () => {
        try {
          await patch(`/admin/users/${user.id}`, { aiStatus: next });
          toast(`${user.name}: ${STATUS[next][1]}.`, 'success');
          await load();
        } catch (err) { toastError(err); }
      });
    }
    return undefined;
  });

  page.addEventListener('submit', async (e) => {
    const form = e.target.closest('[data-limit-form]');
    if (!form) return;
    e.preventDefault();
    const value = $('input', form).value.trim();
    try {
      await patch(`/admin/users/${form.dataset.limitForm}`, { tokenLimit: value === '' ? null : Number(value) });
      toast(value === '' ? 'Standardlimit gilt wieder.' : `Limit auf ${num(Number(value))} Tokens gesetzt.`, 'success');
      await load();
    } catch (err) { toastError(err); }
  });

  await load();
  return () => destroyCharts(page);
}
