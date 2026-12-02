/**
 * Connect: Freunde per Einladungslink, Freigaben pro Person, geteilte Daten ansehen und gemeinsam trainieren.
 * Gemeinsame Trainings landen nach der Zusage bei beiden im Plan „Gemeinsame Trainings“ (und im Kalender-Abo).
 */
import { $, formValues, html, render } from '../lib/dom.js';
import { del, get, post, put, query } from '../lib/api.js';
import { dateLong, dateMedium, dateShort, num, relativeDay, weekdayShort } from '../lib/format.js';
import { setQuery } from '../lib/router.js';
import { flip } from '../lib/motion.js';
import { mountPage, pageHeader } from '../ui/layout.js';
import { emptyState, loadingBlock, meter, sportDot, status } from '../ui/components.js';
import { busy, confirmDialog, openModal, showFormError, toast, toastError } from '../ui/feedback.js';
import { icon } from '../ui/icons.js';
import { avatarView } from '../ui/avatar.js';
import { qrSvg } from '../ui/qr.js';
import { INTENSITIES, SPORTS } from '../../shared/constants.js';
import { todayISO } from '../../shared/dates.js';

const JOINT_SPORTS = ['run', 'bike', 'swim', 'walk', 'strength', 'mobility'];
const asUser = (p) => ({ avatar: p.avatar, profile: { name: p.name } });
const shareLabels = (keys, cats) => keys.map((k) => cats.find((c) => c.key === k)?.label).filter(Boolean);
const whenLabel = (j) => `${relativeDay(j.date) === dateLong(j.date) ? `${weekdayShort(j.date)}, ${dateShort(j.date)}` : relativeDay(j.date)} · ${j.time} Uhr`;

// ------------------------------------------------------------------ Gemeinsame Trainings

function jointRow(j) {
  const who = j.with?.name ?? 'Jemand';
  const meta = `${SPORTS[j.sport] ?? j.sport} · ${j.durationMin} min · ${INTENSITIES[j.intensity]?.label ?? ''}${j.place ? ` · ${j.place}` : ''}`;
  let state;
  let actions = '';
  if (j.status === 'pending' && j.role === 'partner') {
    state = status('warning', `${who} lädt dich ein`);
    actions = html`<button type="button" class="btn btn-primary btn-sm" data-joint-accept="${j.id}">Zusagen</button>
      <button type="button" class="btn btn-sm" data-joint-decline="${j.id}">Absagen</button>`;
  } else if (j.status === 'pending') {
    state = html`<span class="small muted">Wartet auf ${who}</span>`;
    actions = html`<button type="button" class="btn btn-ghost btn-sm" data-joint-cancel="${j.id}">Zurückziehen</button>`;
  } else if (j.status === 'accepted') {
    state = status('good', `Mit ${who} vereinbart`);
    actions = html`<button type="button" class="btn btn-ghost btn-sm" data-joint-cancel="${j.id}">Absagen</button>`;
  } else {
    state = html`<span class="small muted">${j.status === 'declined' ? `${who} hat abgesagt` : 'Abgesagt'}</span>`;
  }
  return html`<li class="joint-row ${j.status === 'pending' && j.role === 'partner' ? 'is-incoming' : ''} ${['declined', 'cancelled'].includes(j.status) ? 'is-off' : ''}" data-key="j${j.id}">
    ${avatarView(asUser(j.with ?? { name: '?' }), { size: 'sm' })}
    <div class="joint-main">
      <div class="row wrap" style="gap:8px"><span class="strong">${j.title}</span><span class="small muted tabular">${whenLabel(j)}</span></div>
      <div class="tiny muted">${meta}</div>
      ${j.note ? html`<div class="small mt-4">„${j.note}“</div>` : ''}
    </div>
    <div class="joint-side">${state}<div class="row" style="gap:6px">${actions}</div></div>
  </li>`;
}

function jointSection(data) {
  const list = [...data.joint].sort((a, b) => (a.status === 'pending' && a.role === 'partner' ? -1 : 0) - (b.status === 'pending' && b.role === 'partner' ? -1 : 0)
    || a.date.localeCompare(b.date));
  return html`<section class="card">
    <div class="card-header"><div><h2>Gemeinsame Trainings</h2><div class="sub">Nach der Zusage steht das Training bei euch beiden im Plan und im Kalender-Abo</div></div></div>
    ${list.length ? html`<ul class="joint-list">${list.map(jointRow)}</ul>`
      : html`<p class="small muted">${data.friends.length ? 'Noch nichts geplant. Wähle bei einem Freund „Gemeinsam trainieren“ – FitTrack schlägt Tage vor, an denen ihr beide könnt.'
        : 'Sobald du mit jemandem verbunden bist, könnt ihr hier Trainings verabreden.'}</p>`}
  </section>`;
}

// ------------------------------------------------------------------ Freunde

function friendCard(f, cats) {
  const shared = shareLabels(f.theyShare, cats);
  return html`<article class="card friend-card" data-key="f${f.id}">
    <div class="friend-head">
      ${avatarView(asUser(f), { size: 'md' })}
      <div class="grow"><h3>${f.name}</h3><div class="tiny muted">Verbunden seit ${dateMedium(f.since.slice(0, 10))}</div></div>
    </div>
    ${f.week ? html`<div class="friend-week"><span class="stat-value">${f.week.workouts}</span><span class="small muted">${f.week.workouts === 1 ? 'Training' : 'Trainings'} diese Woche · ${num(f.week.minutes)} min</span></div>` : ''}
    <div class="small muted">${shared.length ? `Teilt mit dir: ${shared.join(', ')}` : 'Teilt noch nichts mit dir'}</div>
    <div class="friend-actions">
      <button type="button" class="btn btn-primary btn-sm" data-joint-new="${f.id}">${icon('calendar', 'icon icon-sm')} Gemeinsam trainieren</button>
      <button type="button" class="btn btn-sm" data-friend-view="${f.id}">Ansehen</button>
      <button type="button" class="btn btn-ghost btn-sm" data-friend-share="${f.id}">${icon('lock', 'icon icon-sm')} Freigaben</button>
    </div>
  </article>`;
}

// ------------------------------------------------------------------ Dialoge

function inviteDialog(invite) {
  const url = `${window.location.origin}${window.location.pathname}#/connect?code=${encodeURIComponent(invite.code)}`;
  const { dialog } = openModal({
    title: 'Freund einladen',
    subtitle: `Der Link gilt ${invite.validDays} Tage und für eine Person`,
    content: html`<div class="invite-box">
      <div class="qr-box">${qrSvg(url, { size: 168, label: 'QR-Code mit dem Einladungslink' })}</div>
      <div class="stack" style="gap:12px;min-width:0">
        <p class="small">Schick den Link an jemanden, mit dem du trainierst – oder lass den QR-Code scannen. Ihr seid verbunden,
          sobald die Person ihn öffnet und zustimmt. Was du teilst, legst du danach für jede Person einzeln fest.</p>
        <div class="input-group"><input class="input mono small" readonly value="${url}" aria-label="Einladungslink" data-invite-url></div>
        <div class="row wrap">
          <button type="button" class="btn btn-primary" data-copy-invite>${icon('copy', 'icon icon-sm')} Link kopieren</button>
          ${navigator.share ? html`<button type="button" class="btn" data-share-invite>${icon('send', 'icon icon-sm')} Teilen</button>` : ''}
        </div>
      </div>
    </div>`,
    actions: html`<button type="button" class="btn btn-ghost btn-danger" data-revoke-invite>Link zurückziehen</button><span style="margin-left:auto"></span>
      <button type="button" class="btn" data-close>Fertig</button>`,
    wide: true,
  });
  dialog.addEventListener('click', async (e) => {
    if (e.target.closest('[data-copy-invite]')) {
      try {
        await navigator.clipboard.writeText(url);
        toast('Link kopiert.', 'success');
      } catch {
        $('[data-invite-url]', dialog).select();
      }
    }
    if (e.target.closest('[data-share-invite]')) navigator.share({ title: 'FitTrack Connect', text: 'Lass uns zusammen trainieren:', url }).catch(() => {});
    if (e.target.closest('[data-revoke-invite]')) {
      try {
        await del('/connect/invite');
        toast('Link zurückgezogen. Er funktioniert nicht mehr.');
        dialog.close();
      } catch (err) { toastError(err); }
    }
  });
}

function shareForm(cats, selected) {
  return html`<div class="share-list">${cats.map((c) => html`<label class="choice-card">
    <input type="checkbox" name="share" value="${c.key}" ${selected.includes(c.key) ? 'checked' : ''}>
    <span><span class="title">${c.label}</span><br><span class="desc">${c.description}</span></span></label>`)}</div>`;
}

function shareDialog(friend, cats, onSaved) {
  const { dialog, close } = openModal({
    title: `Was ${friend.name} sieht`,
    subtitle: 'Gilt nur für diese Person. Nicht Freigegebenes verlässt den Server nicht.',
    content: html`<form class="form" id="share-form">${shareForm(cats, friend.iShare)}<div data-error></div></form>`,
    actions: html`<button type="button" class="btn btn-ghost btn-danger" data-disconnect>Verbindung trennen</button><span style="margin-left:auto"></span>
      <button type="button" class="btn" data-close>Abbrechen</button><button type="submit" class="btn btn-primary" form="share-form">Speichern</button>`,
  });
  const form = $('#share-form', dialog);
  form.addEventListener('submit', async (e) => {
    e.preventDefault();
    const share = [].concat(formValues(form).share ?? []);
    await busy(dialog.querySelector('[form=share-form]'), async () => {
      try {
        await put(`/connect/friends/${friend.id}/share`, { share });
        toast('Freigaben gespeichert.', 'success');
        close();
        onSaved();
      } catch (err) { showFormError($('[data-error]', form), err); }
    });
  });
  dialog.querySelector('[data-disconnect]').addEventListener('click', async () => {
    if (!(await confirmDialog({ title: `Verbindung mit ${friend.name} trennen?`, text: 'Ihr seht dann nichts mehr voneinander. Offene Einladungen werden zurückgezogen; vereinbarte Trainings bleiben in euren Plänen.', confirmLabel: 'Trennen', danger: true }))) return;
    try {
      await del(`/connect/friends/${friend.id}`);
      toast(`Verbindung mit ${friend.name} getrennt.`);
      close();
      onSaved();
    } catch (err) { toastError(err); }
  });
}

function friendDetail(v) {
  const d = v.data;
  const blocks = [];
  if (d.activity) {
    const a = d.activity;
    const maxWeek = Math.max(1, ...a.weeklyMinutes);
    blocks.push(html`<section class="share-block"><h3>Trainings, letzte 4 Wochen</h3>
      <div class="row wrap" style="gap:24px">
        <div><div class="stat-value">${a.workouts}</div><div class="tiny muted">Trainings</div></div>
        <div><div class="stat-value">${num(a.minutes)}<span class="unit">min</span></div><div class="tiny muted">Zeit</div></div>
        ${a.km ? html`<div><div class="stat-value">${num(a.km, 1)}<span class="unit">km</span></div><div class="tiny muted">Strecke</div></div>` : ''}
        <div><div class="stat-value">${a.streakWeeks}<span class="unit">Wo.</span></div><div class="tiny muted">Serie (Rekord ${a.bestStreakWeeks})</div></div>
      </div>
      <div class="week-bars mt-12" role="img" aria-label="Trainingsminuten der letzten vier Wochen: ${a.weeklyMinutes.join(', ')}">
        ${a.weeklyMinutes.map((m, i) => html`<div><span style="height:${Math.round((m / maxWeek) * 100)}%"></span><span class="tiny muted">${['vor 3 Wo.', 'vor 2 Wo.', 'Vorwoche', 'diese Woche'][i]}</span></div>`)}
      </div>
      ${a.recent.length ? html`<ul class="steps-list mt-12">${a.recent.map((w) => html`<li><span>${sportDot(w.sport)} ${w.title ?? SPORTS[w.sport]} <span class="tiny muted">${dateShort(w.date)}</span></span>
        <span class="dur">${w.durationMin ? `${num(w.durationMin)} min` : ''}${w.distanceKm ? ` · ${num(w.distanceKm, 1)} km` : ''}</span></li>`)}</ul>` : ''}
    </section>`);
  }
  if (d.plan) {
    blocks.push(html`<section class="share-block"><h3>Geplant, nächste zwei Wochen</h3>
      ${d.plan.length ? html`<ul class="steps-list">${d.plan.map((s) => html`<li><span>${sportDot(s.sport)} ${s.title} <span class="tiny muted">${weekdayShort(s.date)} ${dateShort(s.date)}${s.time ? ` · ${s.time}` : ''}</span></span>
        <span class="dur">${num(s.durationMin)} min · ${INTENSITIES[s.intensity]?.label ?? ''}</span></li>`)}</ul>` : html`<p class="small muted">Nichts geplant.</p>`}
    </section>`);
  }
  if (d.energy) {
    blocks.push(html`<section class="share-block"><h3>Energielevel heute</h3>
      <div class="row" style="gap:16px"><span class="stat-value">${d.energy.current}<span class="unit">/100</span></span><span class="small muted">${d.energy.label}</span></div>
      <div class="mt-8">${meter(d.energy.current, { label: `Energielevel ${d.energy.current} von 100` })}</div></section>`);
  }
  if (d.body) {
    const b = d.body;
    blocks.push(html`<section class="share-block"><h3>Körperwerte</h3><table class="table"><tbody>
      ${b.weight ? html`<tr><td class="muted">Gewicht</td><td class="num">${num(b.weight.value, 1)} kg <span class="tiny muted">${dateShort(b.weight.date)}</span></td></tr>` : ''}
      ${b.resting_hr ? html`<tr><td class="muted">Ruhepuls</td><td class="num">${num(b.resting_hr.value)} bpm</td></tr>` : ''}
      ${b.vo2max ? html`<tr><td class="muted">VO2max</td><td class="num">${num(b.vo2max.value, 1)}</td></tr>` : ''}
      ${b.fitnessAge ? html`<tr><td class="muted">Fitnessalter</td><td class="num">${b.fitnessAge.value} (tatsächlich ${b.fitnessAge.actualAge})</td></tr>` : ''}
    </tbody></table>${!b.weight && !b.resting_hr && !b.vo2max ? html`<p class="small muted">Noch keine Werte.</p>` : ''}</section>`);
  }
  if (d.nutrition) {
    const n = d.nutrition.battery;
    blocks.push(html`<section class="share-block"><h3>Ernährung</h3>
      <p class="small">Heute ${num(n.intake)} von ${num(n.target)} kcal · diese Woche an ${d.nutrition.loggedDays} von 7 Tagen erfasst</p>
      ${meter(n.target ? (n.intake / n.target) * 100 : 0, { thin: true, label: `${num(n.intake)} von ${num(n.target)} kcal` })}</section>`);
  }
  return html`
    <div class="friend-head" style="margin-bottom:16px">${avatarView(asUser(v), { size: 'lg' })}
      <div><h2>${v.name}</h2><div class="small muted">Verbunden seit ${dateMedium(v.since.slice(0, 10))}</div></div></div>
    ${blocks.length ? html`<div class="stack" style="gap:20px">${blocks}</div>`
      : emptyState({ iconName: 'lock', title: 'Noch nichts geteilt', text: `${v.name} teilt im Moment keine Daten mit dir.` })}`;
}

/** Gemeinsames Training planen: Sportart → Vorschläge (beide Pläne, Wetter) → Details. */
function jointDialog(friend, onSaved) {
  let sport = 'run';
  let suggestions = null;
  const { dialog, close, body } = openModal({
    title: `Mit ${friend.name} trainieren`,
    subtitle: 'FitTrack schlägt Tage vor, an denen ihr beide könnt – bei Sport draußen mit dem Wetter an deinem Ort',
    wide: true,
    content: '',
    actions: html`<button type="button" class="btn" data-close>Abbrechen</button><button type="submit" class="btn btn-primary" form="joint-form">${icon('send', 'icon icon-sm')} Einladung senden</button>`,
  });
  const today = todayISO();

  const suggestionList = () => {
    if (!suggestions) return loadingBlock('Sucht passende Tage …', { size: 'sm' });
    return html`${suggestions.friendSharesPlan ? '' : html`<p class="tiny muted">${friend.name} teilt den Trainingsplan nicht – die Vorschläge berücksichtigen nur deinen Plan.</p>`}
      ${suggestions.calendar ? '' : html`<p class="tiny muted">Tipp: Mit <a href="#/profile?section=calendar">verbundenem Kalender</a> schlägt FitTrack auch eine Uhrzeit vor, zu der ihr frei seid.</p>`}
      <div class="slot-list" role="radiogroup" aria-label="Vorgeschlagene Tage">${suggestions.suggestions.map((s, i) => html`<label class="choice-card slot">
        <input type="radio" name="slot" value="${s.date}" data-time="${s.time}" ${i === 0 ? 'checked' : ''}>
        <span class="slot-date"><span class="strong">${weekdayShort(s.date)}</span><span class="tiny muted">${dateShort(s.date)}</span></span>
        <span class="slot-why small">${s.reasons.join(' · ') || 'Frei'}</span>
        ${s.weather ? html`<span class="slot-wx small tabular" title="${s.weather.label}">${icon(s.weather.icon, 'icon icon-sm')} ${s.weather.tMax}°</span>` : html`<span></span>`}
      </label>`)}
      <label class="choice-card slot"><input type="radio" name="slot" value="other">
        <span class="slot-date"><span class="strong">Anderer</span><span class="tiny muted">Tag</span></span>
        <input class="input" type="date" name="otherDate" min="${today}" aria-label="Anderes Datum"></label></div>`;
  };

  const draw = () => render(body, html`<form class="form" id="joint-form">
    <div class="field"><span class="label">Sportart</span>
      <div class="segmented" role="radiogroup" aria-label="Sportart">${JOINT_SPORTS.map((k) => html`<label><input type="radio" name="sport" value="${k}" ${k === sport ? 'checked' : ''}>${SPORTS[k]}</label>`)}</div></div>
    <div class="field"><span class="label">Wann</span><div data-slots>${suggestionList()}</div></div>
    <div class="form-row form-row-3">
      <div class="field"><label for="jt-time">Uhrzeit</label><input class="input" id="jt-time" type="time" name="time" value="18:30" required></div>
      <div class="field"><label for="jt-dur">Dauer</label><div class="input-group"><input class="input" id="jt-dur" type="number" name="durationMin" min="10" max="300" step="5" value="60" required><span class="unit">min</span></div></div>
      <div class="field"><label for="jt-int">Intensität</label><select class="select" id="jt-int" name="intensity">${['locker', 'mittel', 'hart'].map((k) => html`<option value="${k}" ${k === 'locker' ? 'selected' : ''}>${INTENSITIES[k].label}</option>`)}</select></div>
    </div>
    <div class="form-row">
      <div class="field"><label for="jt-title">Titel <span class="muted">(optional)</span></label><input class="input" id="jt-title" name="title" maxlength="60" placeholder="z. B. Sonntagsrunde"></div>
      <div class="field"><label for="jt-place">Treffpunkt <span class="muted">(optional)</span></label><input class="input" id="jt-place" name="place" maxlength="80" placeholder="z. B. Parkeingang Nord"></div>
    </div>
    <div class="field"><label for="jt-note">Nachricht <span class="muted">(optional)</span></label><input class="input" id="jt-note" name="note" maxlength="200"></div>
    <div data-error></div></form>`);

  const applyTime = () => {
    const slot = $('[name=slot]:checked', body);
    if (slot?.dataset.time) $('[name=time]', body).value = slot.dataset.time;
  };
  const load = async () => {
    suggestions = null;
    render($('[data-slots]', body), suggestionList());
    try {
      suggestions = await get(`/connect/friends/${friend.id}/suggestions${query({ sport })}`);
      render($('[data-slots]', body), suggestionList());
      applyTime();
    } catch (err) { showFormError($('[data-error]', body), err); }
  };
  draw();
  load();
  body.addEventListener('change', (e) => {
    if (e.target.name === 'sport') {
      sport = e.target.value;
      load();
    }
    if (e.target.name === 'slot') applyTime();
    if (e.target.name === 'otherDate') $('[name=slot][value=other]', body).checked = true;
  });
  body.addEventListener('submit', async (e) => {
    e.preventDefault();
    const form = $('#joint-form', body);
    const v = formValues(form);
    const date = v.slot === 'other' ? v.otherDate : v.slot;
    if (!date) { showFormError($('[data-error]', form), new Error('Bitte einen Tag wählen.')); return; }
    await busy(dialog.querySelector('[form=joint-form]'), async () => {
      try {
        await post('/connect/joint', {
          friendshipId: friend.id, date, time: v.time, sport: v.sport, durationMin: Number(v.durationMin), intensity: v.intensity,
          title: v.title || undefined, place: v.place || undefined, note: v.note || undefined,
        });
        toast(`Einladung an ${friend.name} gesendet.`, 'success');
        close();
        onSaved();
      } catch (err) { showFormError($('[data-error]', form), err); }
    });
  });
}

// ------------------------------------------------------------------ Seite

export async function connectPage({ query: q }) {
  const page = mountPage('connect', html`
    ${pageHeader({
      title: 'Connect',
      lead: 'Trainiere mit Freunden und zeig, was du teilen willst – die Freigaben legst du für jede Person einzeln fest.',
      actions: html`<button type="button" class="btn btn-primary" data-invite>${icon('plus', 'icon icon-sm')} Freund einladen</button>`,
    })}
    <div data-accept></div>
    <div class="connect-grid">
      <div data-joint>${loadingBlock()}</div>
      <div data-friends></div>
    </div>`);
  let data;
  const draw = () => {
    render($('[data-joint]', page), jointSection(data));
    render($('[data-friends]', page), html`<section class="section" style="margin-top:0">
      <div class="section-title"><h2>Freunde</h2><span class="tiny muted">${data.friends.length ? `${data.friends.length} verbunden` : ''}</span></div>
      ${data.friends.length ? html`<div class="friend-grid">${data.friends.map((f) => friendCard(f, data.categories))}</div>`
        : html`<div class="card">${emptyState({
          iconName: 'users',
          title: 'Noch niemand verbunden',
          text: 'Lade jemanden mit einem Link ein. Ihr seht nur, was jeder von euch freigibt – Standard: Trainings und Trainingsplan.',
          action: html`<button type="button" class="btn btn-primary" data-invite>${icon('plus', 'icon icon-sm')} Freund einladen</button>`,
        })}</div>`}
    </section>`);
  };
  const reload = async () => {
    const box = page;
    data = await get('/connect');
    flip(box, '[data-key]', (el) => el.dataset.key, draw);
  };

  // Einladungslink geöffnet?
  const code = q.get('code');
  if (code) {
    try {
      const preview = await get(`/connect/invite/${encodeURIComponent(code)}`);
      render($('[data-accept]', page), html`<section class="card accept-card">
        <div class="friend-head">${avatarView(asUser(preview.inviter), { size: 'lg' })}
          <div><h2>${preview.inviter.name} möchte sich mit dir verbinden</h2>
          <div class="small muted">${preview.alreadyConnected ? 'Ihr seid schon verbunden.' : 'Wähle, was du teilst – das lässt sich jederzeit ändern.'}</div></div></div>
        ${preview.alreadyConnected ? '' : html`<form class="form mt-16" id="accept-form">${shareForm(preview.categories, preview.categories.filter((c) => c.defaultOn).map((c) => c.key))}
          <div data-error></div>
          <div class="row" style="justify-content:flex-end"><button type="button" class="btn" data-accept-later>Nicht jetzt</button>
            <button type="submit" class="btn btn-primary">Verbinden</button></div></form>`}
      </section>`);
      const form = $('#accept-form', page);
      form?.addEventListener('submit', async (e) => {
        e.preventDefault();
        await busy(form.querySelector('[type=submit]'), async () => {
          try {
            await post(`/connect/invite/${encodeURIComponent(code)}/accept`, { share: [].concat(formValues(form).share ?? []) });
            toast(`Du bist jetzt mit ${preview.inviter.name} verbunden.`, 'success');
            render($('[data-accept]', page), '');
            setQuery({});
            await reload();
          } catch (err) { showFormError($('[data-error]', form), err); }
        });
      });
    } catch (err) {
      render($('[data-accept]', page), html`<div class="notice notice-warning" style="margin-bottom:16px">${status('warning', 'Einladung ungültig')}<p class="small muted">${err.message}</p></div>`);
    }
  }

  try {
    data = await get('/connect');
  } catch (err) {
    render($('[data-joint]', page), html`<p class="small muted">${err.message}</p>`);
    return;
  }
  draw();

  page.addEventListener('click', async (e) => {
    const el = (s) => e.target.closest(s);
    const friend = (id) => data.friends.find((f) => f.id === Number(id));
    try {
      if (el('[data-invite]')) {
        const btn = el('[data-invite]');
        await busy(btn, async () => inviteDialog(await post('/connect/invite')));
      } else if (el('[data-accept-later]')) {
        render($('[data-accept]', page), '');
        setQuery({});
      } else if (el('[data-friend-share]')) {
        shareDialog(friend(el('[data-friend-share]').dataset.friendShare), data.categories, reload);
      } else if (el('[data-friend-view]')) {
        const f = friend(el('[data-friend-view]').dataset.friendView);
        const { body } = openModal({ title: f.name, content: loadingBlock(), wide: true });
        render(body, friendDetail(await get(`/connect/friends/${f.id}`)));
      } else if (el('[data-joint-new]')) {
        jointDialog(friend(el('[data-joint-new]').dataset.jointNew), reload);
      } else if (el('[data-joint-accept]')) {
        const btn = el('[data-joint-accept]');
        await busy(btn, async () => {
          await post(`/connect/joint/${btn.dataset.jointAccept}/accept`);
          toast('Zugesagt – das Training steht jetzt in deinem Plan.', 'success');
          await reload();
        });
      } else if (el('[data-joint-decline]')) {
        await post(`/connect/joint/${el('[data-joint-decline]').dataset.jointDecline}/decline`);
        toast('Abgesagt.');
        await reload();
      } else if (el('[data-joint-cancel]')) {
        const id = el('[data-joint-cancel]').dataset.jointCancel;
        if (!(await confirmDialog({ title: 'Training absagen?', text: 'Es verschwindet aus beiden Plänen. Dein Gegenüber bekommt Bescheid.', confirmLabel: 'Absagen', danger: true }))) return;
        await post(`/connect/joint/${id}/cancel`);
        toast('Training abgesagt.');
        await reload();
      }
    } catch (err) { toastError(err); }
  });
  return () => {};
}

