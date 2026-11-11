/** Offline-Ansicht (F9): zuletzt geöffneter Trainingsplan, nur lesend. */
import { html } from '../lib/dom.js';
import { dateMedium, dateShort, duration, num, relativeDay, weekdayShort } from '../lib/format.js';
import { mountFullPage } from '../ui/layout.js';
import { sportLabel } from '../ui/components.js';
import { icon } from '../ui/icons.js';
import { addDays, todayISO } from '../../shared/dates.js';
import { INTENSITIES } from '../../shared/constants.js';

export function offlinePage({ plan, savedAt }) {
  const today = todayISO();
  const upcoming = plan.sessions.filter((s) => s.date >= today && s.date <= addDays(today, 13));
  mountFullPage(html`
    <div class="offline">
      <header class="row-between wrap">
        <a class="brand" href="./"><span class="brand-mark">${icon('pulse')}</span>FitTrack</a>
        <span class="badge">${icon('wifi-off', 'icon icon-sm')} Offline · Stand ${dateMedium(savedAt.slice(0, 10))}</span>
      </header>
      <h1 class="mt-24">${plan.title}</h1>
      <p class="muted">${dateMedium(plan.startDate)} – ${dateMedium(plan.endDate)}. Ohne Verbindung siehst du den zuletzt geöffneten Plan; Abhaken geht wieder, sobald du online bist.</p>
      <section class="card mt-16">
        <h2>Die nächsten 14 Tage</h2>
        ${upcoming.length ? html`<ul class="offline-list">${upcoming.map((s) => html`<li>
          <span class="nowrap strong">${relativeDay(s.date, today) === undefined ? '' : relativeDay(s.date, today)}</span>
          <span class="small muted nowrap">${weekdayShort(s.date)} ${dateShort(s.date)}</span>
          <span class="grow"><span class="strong">${s.title}</span>${s.status === 'done' ? ' ✓' : ''}<br><span class="small muted">${sportLabel(s.sport)} · ${duration(s.durationMin)}${s.distanceKm ? ` · ${num(s.distanceKm, 1)} km` : ''} · ${INTENSITIES[s.intensity]?.label ?? ''} ${INTENSITIES[s.intensity]?.zone ?? ''}</span>
            ${s.steps?.length ? html`<span class="tiny muted" style="display:block">${s.steps.map((st) => `${st.label}${st.durationMin ? ` (${st.durationMin} min)` : ''}`).join(' · ')}</span>` : ''}</span>
        </li>`)}</ul>` : html`<p class="small muted">In den nächsten 14 Tagen steht nichts im Plan.</p>`}
      </section>
      <p class="small muted mt-16">Sobald die Verbindung zurück ist, lädt FitTrack automatisch neu.</p>
    </div>`);
}
