/** Profil: persönliche Daten, Konto, Datenschutz (Export & Löschen), Darstellung. */
import { $, downloadBlob, formValues, html, render } from '../lib/dom.js';
import { apiUrl, del, get, post, put } from '../lib/api.js';
import { dateMedium, num, relativeDay } from '../lib/format.js';
import { loadAiStatus, resetState, state } from '../lib/state.js';
import { navigate, resolve as renderCurrentPage } from '../lib/router.js';
import { currentTheme, toggleTheme } from '../lib/theme.js';
import { logout, mountPage, pageHeader, resetShell } from '../ui/layout.js';
import { busy, confirmDialog, openModal, showFormError, toast, toastError } from '../ui/feedback.js';
import { showRecoveryCodes } from '../ui/security.js';
import { qrSvg } from '../ui/qr.js';
import { startTour } from '../ui/tour.js';
import { clearOffline } from '../lib/offline.js';
import { loadingBlock, meter, status } from '../ui/components.js';
import { icon } from '../ui/icons.js';
import { avatarView } from '../ui/avatar.js';
import { daysText, loadRewards, nextItem, weeksText } from '../ui/rewards.js';
import { renderTelegram } from './profile-telegram.js';
import { reduceMotion } from '../lib/motion.js';
import { ageOn } from '../../shared/dates.js';
import { ACTIVITY_LEVELS, CALC_BASES, NUTRITION_GOALS, SEXES } from '../../shared/constants.js';

const AI_STATUS = {
  pending: ['warning', 'Wartet auf Freigabe', 'Ein Admin muss deinen KI-Zugang noch freigeben. Bis dahin erstellt der Vorlagen-Generator deine Pläne.'],
  approved: ['good', 'Freigegeben', ''],
  rejected: ['critical', 'Nicht freigegeben', 'Wende dich bei Fragen an den Admin.'],
  revoked: ['critical', 'Entzogen', 'Wende dich bei Fragen an den Admin.'],
};

function aiCard(ai) {
  const [level, label, text] = AI_STATUS[ai.status] ?? AI_STATUS.pending;
  const t = ai.tokens;
  let modeText = 'Pläne: Vorlagen-Generator (ohne KI) · KI-Coach gesperrt';
  if (ai.mode === 'claude') modeText = `Pläne und KI-Coach mit ${ai.modelLabel} (Effort ${ai.effort})`;
  if (ai.mode === 'demo') modeText = 'Kein API-Key auf dem Server: Vorlagen-Generator und Demo-Coach';
  return html`<section class="card">
    <div class="card-header"><div><h2>KI-Zugang</h2><div class="sub">${modeText}</div></div>${status(level, label)}</div>
    ${text ? html`<p class="small muted">${text}</p>` : ''}
    ${ai.canUseAi ? html`
      <div class="row-between small mt-8"><span>Tokens diesen Monat</span><span class="tabular">${num(t.used)} / ${num(t.limit)}</span></div>
      <div class="mt-4">${meter(t.limit ? (t.used / t.limit) * 100 : 0, { thin: true, level: t.remaining < t.limit * 0.1 ? 'warning' : '', label: 'Tokenverbrauch' })}</div>
      <p class="tiny muted mt-8">Das Limit gilt für Pläne und KI-Coach zusammen und wird am ${dateMedium(t.resetsOn)} zurückgesetzt.</p>` : ''}
    ${ai.isAdmin ? html`<a class="btn btn-sm mt-12" href="#/admin">${icon('shield', 'icon icon-sm')} Zum Admin-Bereich</a>` : ''}
  </section>`;
}

/** Nächstes Objekt einer Serie mit Fortschritt – oder der Hinweis, dass alles freigeschaltet ist. */
function nextUnlock(rewards, track, current) {
  const item = nextItem(rewards, track);
  if (!item) return html`<span class="tiny muted">${rewards.allUnlocked ? 'Als Admin hast du alle Objekte.' : 'Alle Objekte dieser Serie freigeschaltet.'}</span>`;
  const goal = track === 'nutrition' ? daysText(item.threshold) : weeksText(item.threshold);
  return html`<div class="mt-4">${meter((current / item.threshold) * 100, { thin: true, label: `${current} von ${item.threshold}` })}</div>
    <span class="tiny muted">Nächstes Objekt: <strong>${item.label}</strong> bei ${goal}</span>`;
}

/** Kopf der Profilseite: Profilbild, Name und die beiden Serien. */
function heroCard(user, rewards) {
  const n = rewards.streaks.nutrition;
  const t = rewards.streaks.training;
  const unlocked = rewards.items.filter((i) => i.unlocked).length;
  let foodHint = 'Trag heute etwas ein und starte deine Serie.';
  if (n.doneToday) foodHint = 'Heute schon eingetragen.';
  else if (n.current) foodHint = 'Heute noch eintragen, damit die Serie hält.';
  return html`<section class="card profile-hero">
    <button type="button" class="avatar-edit" data-act="avatar" aria-label="Profilbild anpassen">
      ${avatarView(user, { size: 'xl' })}<span class="avatar-edit-badge">${icon('edit', 'icon icon-sm')}</span>
    </button>
    <div class="profile-hero-main">
      <div class="row-between wrap">
        <div><h2 class="profile-hero-name">${user.profile.name}</h2>
          <div class="small muted">${unlocked} von ${rewards.items.length} Avatar-Objekten freigeschaltet</div></div>
        <button type="button" class="btn" data-act="avatar">${icon('edit', 'icon icon-sm')} Profilbild anpassen</button>
      </div>
      <div class="streak-tiles">
        <div class="streak-tile ${n.current ? 'on' : ''}">
          <span class="streak-tile-head">${icon('utensils', 'icon icon-sm')} Ernährungstagebuch</span>
          <span class="streak-tile-value tabular">${daysText(n.current)} <small>in Folge</small></span>
          <span class="small muted">${foodHint} Rekord: ${daysText(n.best)}.</span>
          ${nextUnlock(rewards, 'nutrition', n.current)}
        </div>
        <div class="streak-tile ${t.current ? 'on' : ''}">
          <span class="streak-tile-head">${icon('dumbbell', 'icon icon-sm')} Training</span>
          <span class="streak-tile-value tabular">${weeksText(t.current)} <small>in Folge</small></span>
          <span class="small muted">Diese Woche ${t.daysThisWeek} von ${t.daysPerWeek} Trainingstagen. Rekord: ${weeksText(t.best)}.</span>
          ${nextUnlock(rewards, 'training', t.current)}
        </div>
      </div>
    </div>
  </section>`;
}

export async function profilePage({ query: q } = {}) {
  const [{ user }, ai, rewards] = await Promise.all([get('/profile'), loadAiStatus(), loadRewards()]);
  state.user = user;
  const p = user.profile;

  const page = mountPage('profile', html`
    ${pageHeader({ title: 'Profil', lead: 'Deine Angaben bestimmen Kalorienbedarf, Fitnessalter und Trainingsempfehlungen.' })}
    ${heroCard(user, rewards)}
    <div class="grid grid-2" style="align-items:start">
      <section class="card">
        <div class="card-header"><div><h2>Persönliche Daten</h2><div class="sub">Gewicht trägst du unter Körperdaten ein, damit ein Verlauf entsteht.</div></div></div>
        <form class="form" id="profile-form">
          <div class="field"><label for="pf-name">Name</label><input class="input" id="pf-name" name="name" maxlength="80" value="${p.name}" required></div>
          <div class="form-row">
            <div class="field"><label for="pf-birth">Geburtsdatum</label><input class="input" id="pf-birth" name="birthDate" type="date" value="${p.birthDate}" required>
              <span class="hint">${ageOn(p.birthDate)} Jahre</span></div>
            <div class="field"><label for="pf-height">Größe</label><div class="input-group"><input class="input" id="pf-height" name="heightCm" type="number" min="120" max="230" value="${p.heightCm}" required><span class="unit">cm</span></div></div>
          </div>
          <div class="form-row">
            <div class="field"><label for="pf-sex">Geschlecht</label><select class="select" id="pf-sex" name="sex">${Object.entries(SEXES).map(([k, v]) => html`<option value="${k}" ${k === p.sex ? 'selected' : ''}>${v}</option>`)}</select></div>
            <div class="field" data-calc ${p.sex === 'diverse' ? '' : 'hidden'}><label for="pf-calc">Berechnungsgrundlage</label><select class="select" id="pf-calc" name="calcBasis">${Object.entries(CALC_BASES).map(([k, v]) => html`<option value="${k}" ${k === (p.calcBasis ?? 'average') ? 'selected' : ''}>${v}</option>`)}</select></div>
          </div>
          <div class="field"><label for="pf-activity">Alltagsaktivität (ohne Sport)</label><select class="select" id="pf-activity" name="activityLevel">${Object.entries(ACTIVITY_LEVELS).map(([k, a]) => html`<option value="${k}" ${k === p.activityLevel ? 'selected' : ''}>${a.label} – ${a.description}</option>`)}</select>
            <span class="hint">Sport zählt FitTrack separat über deine Trainings, damit nichts doppelt gerechnet wird.</span></div>
          <div class="field"><label for="pf-target">Zielgewicht (optional)</label>
            <div class="input-group"><input class="input" id="pf-target" name="targetWeightKg" type="number" min="30" max="300" step="0.1" value="${p.targetWeightKg ?? ''}"><span class="unit">kg</span></div>
            <span class="hint">Daraus rechnet FitTrack, wann du es beim aktuellen Trend erreichst.</span></div>
          <div class="field"><label for="pf-goal">Ernährungsziel</label><select class="select" id="pf-goal" name="nutritionGoal">${Object.entries(NUTRITION_GOALS).map(([k, g]) => html`<option value="${k}" ${k === p.nutritionGoal ? 'selected' : ''}>${g.label}${g.delta ? ` (${g.delta > 0 ? '+' : '−'}${Math.abs(g.delta)} kcal/Tag)` : ''}</option>`)}</select></div>
          <div data-error></div>
          <div class="row" style="justify-content:flex-end"><button class="btn btn-primary" type="submit">Speichern</button></div>
        </form>
      </section>

      <div class="stack" style="gap:16px">
        ${aiCard(ai)}
        <section class="card">
          <div class="card-header"><div><h2>Konto</h2><div class="sub">Registriert seit ${dateMedium(user.createdAt.slice(0, 10))}</div></div></div>
          <div class="stack">
            <div class="row-between"><span>${user.email}</span><button type="button" class="btn btn-sm" data-act="email">E-Mail ändern</button></div>
            <div class="row-between"><span class="muted">Passwort</span><button type="button" class="btn btn-sm" data-act="password">Passwort ändern</button></div>
            <div class="row-between"><span class="muted">Darstellung</span><button type="button" class="btn btn-sm" data-act="theme">${icon(currentTheme() === 'dark' ? 'sun' : 'moon', 'icon icon-sm')} ${currentTheme() === 'dark' ? 'Hell' : 'Dunkel'}</button></div>
            <div class="row-between"><span class="muted">Sitzung</span><button type="button" class="btn btn-sm" data-act="logout">${icon('logout', 'icon icon-sm')} Abmelden</button></div>
          </div>
        </section>

        <section class="card" data-security>${loadingSmall()}</section>
        <section class="card" data-calendar>${loadingSmall()}</section>
        <section class="card" data-calendar-import>${loadingSmall()}</section>
        <section class="card" data-telegram>${loadingSmall()}</section>
        <section class="card" data-demo>${loadingSmall()}</section>

        <section class="card">
          <div class="card-header"><div><h2>Datenschutz</h2><div class="sub">Einwilligung erteilt am ${dateMedium(user.consentAt.slice(0, 10))}</div></div>${icon('shield')}</div>
          <ul class="checks">
            <li class="status-good">${icon('lock')}<div>Gesundheitsdaten liegen verschlüsselt in der Datenbank (AES-256-GCM).</div></li>
            <li class="status-good">${icon('lock')}<div>Dein Passwort ist nur als scrypt-Hash gespeichert, niemand kann es auslesen.</div></li>
            <li class="status-good">${icon('lock')}<div>Apple-Health-Dateien werden im Browser ausgewertet, nur Tageswerte gehen an den Server.</div></li>
          </ul>
          <div class="row wrap mt-16">
            <button type="button" class="btn" data-act="export">${icon('download', 'icon icon-sm')} Alle Daten exportieren</button>
            <button type="button" class="btn btn-danger" data-act="delete">${icon('trash', 'icon icon-sm')} Konto löschen</button>
          </div>
          <p class="tiny muted mt-8">Export als JSON (Art. 15 und 20 DSGVO). Löschen entfernt das Konto und alle Daten endgültig (Art. 17 DSGVO).</p>
        </section>
      </div>
    </div>`);

  const form = $('#profile-form', page);
  form.sex.addEventListener('change', () => { $('[data-calc]', form).hidden = form.sex.value !== 'diverse'; });
  form.addEventListener('submit', async (e) => {
    e.preventDefault();
    const v = formValues(form);
    await busy(form.querySelector('[type=submit]'), async () => {
      try {
        const res = await put('/profile', {
          name: v.name, birthDate: v.birthDate, heightCm: Number(v.heightCm), sex: v.sex,
          calcBasis: v.calcBasis, activityLevel: v.activityLevel, nutritionGoal: v.nutritionGoal,
          targetWeightKg: v.targetWeightKg === '' ? null : Number(v.targetWeightKg),
        });
        state.user = res.user;
        resetShell(); // Name in der Seitenleiste aktualisieren
        toast('Profil gespeichert. Kalorienziele sind aktualisiert.', 'success');
        navigate('/profile', { replace: true });
      } catch (err) { showFormError($('[data-error]', form), err); }
    });
  });

  const securityBox = $('[data-security]', page);
  const calendarBox = $('[data-calendar]', page);
  const demoBox = $('[data-demo]', page);
  renderSecurity(securityBox);
  renderCalendar(calendarBox);
  // Kalender verbinden (Feature 4): eigener Chunk, lädt erst hier
  const importBox = $('[data-calendar-import]', page);
  import('./calendar-import.js').then((m) => m.renderCalendarImport(importBox)).then(() => {
    if (q?.get('section') === 'calendar') importBox.scrollIntoView({ block: 'start', behavior: reduceMotion() ? 'auto' : 'smooth' });
  }).catch(() => {});
  const telegramBox = $('[data-telegram]', page);
  // Sprung aus Insights („Erinnerung per Telegram einrichten“): Karte zeigen, sobald sie gezeichnet ist
  renderTelegram(telegramBox, user).then(() => {
    if (q?.get('section') === 'telegram') telegramBox.scrollIntoView({ block: 'start', behavior: reduceMotion() ? 'auto' : 'smooth' });
  });
  renderDemo(demoBox, user);

  page.addEventListener('click', async (e) => {
    const act = e.target.closest('[data-act]')?.dataset.act;
    if (act === 'avatar') {
      // Der Editor wird erst bei Bedarf nachgeladen
      const { openAvatarEditor } = await import('./avatar-editor.js');
      openAvatarEditor({
        user: state.user,
        rewards: state.rewards ?? rewards,
        onChange: () => {
          resetShell(); // Profilbild in der Seitenleiste aktualisieren
          renderCurrentPage(); // die Seite neu aufbauen, auf der man gerade ist (wie nach einem Theme-Wechsel)
        },
      });
      return;
    }
    if (act === 'theme') toggleTheme();
    if (act === 'logout') logout();
    if (act === 'email') openEmailModal();
    if (act === 'password') openPasswordModal();
    if (act === 'delete') openDeleteModal();
    if (act === 'export') {
      try {
        const data = await get('/profile/export');
        downloadBlob(new Blob([JSON.stringify(data, null, 2)], { type: 'application/json' }), 'fittrack-export.json');
        toast('Export heruntergeladen.', 'success');
      } catch (err) { toastError(err); }
    }
  });
}

const loadingSmall = () => loadingBlock('Lädt …', { size: 'sm' });

/** Passwort abfragen (für sicherheitsrelevante Aktionen). Liefert das Passwort oder null. */
function askPassword({ title, subtitle, confirmLabel = 'Weiter', danger = false }) {
  return new Promise((resolve) => {
    let result = null;
    const { dialog, close } = openModal({
      title,
      subtitle,
      content: html`<form class="form" id="pw-confirm"><div class="field"><label for="pwc">Dein Passwort</label>
        <input class="input" id="pwc" name="password" type="password" autocomplete="current-password" required></div></form>`,
      actions: html`<button class="btn" type="button" data-close>Abbrechen</button>
        <button class="btn ${danger ? 'btn-danger-solid' : 'btn-primary'}" type="submit" form="pw-confirm">${confirmLabel}</button>`,
      onClose: () => resolve(result),
    });
    const form = $('#pw-confirm', dialog);
    form.password.focus();
    form.addEventListener('submit', (e) => {
      e.preventDefault();
      result = form.password.value;
      close();
    });
  });
}

// ---------------------------------------------------------------- Sicherheit (F17/F18)
async function renderSecurity(box) {
  let data;
  try {
    data = await get('/profile/security');
  } catch (err) {
    render(box, html`<p class="small muted">${err.message}</p>`);
    return;
  }
  const rc = data.recoveryCodes;
  render(box, html`
    <div class="card-header"><div><h2>Anmeldung & Geräte</h2><div class="sub">Zwei-Faktor-Anmeldung, Wiederherstellungscodes und wo du angemeldet bist</div></div>${icon('lock')}</div>
    <div class="stack">
      <div class="row-between wrap">
        <div><div class="strong">Zwei-Faktor-Anmeldung</div>
          <div class="small muted">${data.totp.enabled ? 'Aktiv: Beim Login fragt FitTrack zusätzlich nach einem Code aus deiner Authenticator-App.' : 'Zusätzlich zum Passwort ein Code aus Google Authenticator, 1Password & Co.'}</div></div>
        ${data.totp.enabled
          ? html`<div class="row">${status('good', 'Aktiv')}<button type="button" class="btn btn-sm" data-sec="totp-off">Ausschalten</button></div>`
          : html`<button type="button" class="btn btn-sm btn-primary" data-sec="totp-on">${icon('shield', 'icon icon-sm')} Einrichten</button>`}
      </div>
      <div class="row-between wrap">
        <div><div class="strong">Wiederherstellungscodes</div>
          <div class="small muted">${rc.total ? `${rc.remaining} von ${rc.total} noch gültig – für „Passwort vergessen“ oder statt des Codes aus der App.` : 'Noch keine Codes erzeugt.'}</div></div>
        <div class="row">${rc.total && rc.remaining <= 2 ? status('warning', 'Fast aufgebraucht') : ''}
          <button type="button" class="btn btn-sm" data-sec="codes">${rc.total ? 'Neue Codes' : 'Codes erzeugen'}</button></div>
      </div>
      <div>
        <div class="row-between"><span class="strong">Angemeldete Geräte</span>
          ${data.sessions.length > 1 ? html`<button type="button" class="btn btn-ghost btn-sm" data-sec="others">Alle anderen abmelden</button>` : ''}</div>
        <ul class="device-list mt-8">${data.sessions.map((s) => html`<li>
          <span>${icon(/iPhone|Android|iPad/.test(s.device) ? 'footprints' : 'columns', 'icon icon-sm')}</span>
          <span class="grow"><span class="strong">${s.device}</span>${s.current ? html` <span class="badge">Dieses Gerät</span>` : ''}
            <span class="tiny muted" style="display:block">Zuletzt aktiv ${s.lastUsedAt ? relativeDay(s.lastUsedAt.slice(0, 10)) : '–'} · angemeldet seit ${dateMedium(s.createdAt.slice(0, 10))}</span></span>
          ${s.current ? '' : html`<button type="button" class="btn btn-ghost btn-sm" data-revoke="${s.id}">Abmelden</button>`}
        </li>`)}</ul>
      </div>
    </div>`);

  box.onclick = async (e) => {
    const revoke = e.target.closest('[data-revoke]');
    if (revoke) {
      try {
        await del(`/profile/sessions/${revoke.dataset.revoke}`);
        toast('Gerät abgemeldet.', 'success');
        renderSecurity(box);
      } catch (err) { toastError(err); }
      return;
    }
    const act = e.target.closest('[data-sec]')?.dataset.sec;
    if (!act) return;
    if (act === 'others') {
      try {
        await post('/profile/sessions/logout-others');
        toast('Alle anderen Geräte sind abgemeldet.', 'success');
        renderSecurity(box);
      } catch (err) { toastError(err); }
    }
    if (act === 'codes') {
      const password = await askPassword({ title: 'Neue Wiederherstellungscodes', subtitle: 'Die bisherigen Codes werden dabei ungültig.', confirmLabel: 'Codes erzeugen' });
      if (password == null) return;
      try {
        const res = await post('/profile/recovery-codes', { password });
        showRecoveryCodes(res.recoveryCodes, { onClose: () => renderSecurity(box) });
      } catch (err) { toastError(err); }
    }
    if (act === 'totp-off') {
      const password = await askPassword({ title: 'Zwei-Faktor-Anmeldung ausschalten?', subtitle: 'Danach reicht wieder das Passwort.', confirmLabel: 'Ausschalten', danger: true });
      if (password == null) return;
      try {
        await post('/profile/totp/disable', { password });
        toast('Zwei-Faktor-Anmeldung ausgeschaltet.');
        renderSecurity(box);
      } catch (err) { toastError(err); }
    }
    if (act === 'totp-on') openTotpSetup(box);
  };
}

async function openTotpSetup(box) {
  const password = await askPassword({ title: 'Zwei-Faktor-Anmeldung einrichten', subtitle: 'Zur Sicherheit zuerst dein Passwort.' });
  if (password == null) return;
  let setup;
  try {
    setup = await post('/profile/totp/setup', { password });
  } catch (err) {
    toastError(err);
    return;
  }
  const grouped = setup.secret.replace(/(.{4})/g, '$1 ').trim();
  const { dialog, close } = openModal({
    title: 'Authenticator-App verbinden',
    subtitle: 'Scanne den Code mit Google Authenticator, Microsoft Authenticator, 1Password oder einer anderen TOTP-App.',
    content: html`
      <div class="totp-setup">
        <div class="qr-box">${qrSvg(setup.otpauthUrl, { label: 'QR-Code für die Authenticator-App' })}</div>
        <div class="stack">
          <p class="small">Kein Scan möglich? Gib den Schlüssel von Hand ein (zeitbasiert, 6 Stellen, 30 Sekunden):</p>
          <code class="secret">${grouped}</code>
          <form class="form" id="totp-form">
            <div class="field"><label for="totp-code">Code aus der App</label>
              <input class="input input-code" id="totp-code" name="code" inputmode="numeric" autocomplete="one-time-code" maxlength="7" required placeholder="123456"></div>
            <div data-error></div>
          </form>
        </div>
      </div>`,
    actions: html`<button class="btn" type="button" data-close>Abbrechen</button><button class="btn btn-primary" type="submit" form="totp-form">Aktivieren</button>`,
  });
  const form = $('#totp-form', dialog);
  form.code.focus();
  form.addEventListener('submit', async (e) => {
    e.preventDefault();
    await busy(dialog.querySelector('[form=totp-form]'), async () => {
      try {
        const res = await post('/profile/totp/enable', { code: form.code.value.replace(/\s/g, '') });
        close();
        toast('Zwei-Faktor-Anmeldung ist aktiv.', 'success');
        if (res.recoveryCodes) showRecoveryCodes(res.recoveryCodes, { onClose: () => renderSecurity(box) });
        else renderSecurity(box);
      } catch (err) { showFormError($('[data-error]', form), err); }
    });
  });
}

// ---------------------------------------------------------------- Kalender-Abo (F4)
function calendarUrls(token) {
  const https = new URL(apiUrl(`/calendar/${token}.ics`), window.location.href).href;
  return { https, webcal: https.replace(/^https?:/, 'webcal:') };
}

async function renderCalendar(box, freshToken = null) {
  let data;
  try {
    data = await get('/profile/calendar');
  } catch (err) {
    render(box, html`<p class="small muted">${err.message}</p>`);
    return;
  }
  const urls = freshToken ? calendarUrls(freshToken) : null;
  render(box, html`
    <div class="card-header"><div><h2>Kalender-Abo</h2><div class="sub">Deine Trainingspläne im Kalender auf Handy und Mac – Änderungen kommen automatisch an</div></div>${icon('calendar')}</div>
    ${data.enabled ? html`
      <div class="stack">
        <div class="row-between wrap"><span class="small">${status('good', 'Aktiv')} seit ${dateMedium(data.createdAt.slice(0, 10))}</span>
          <div class="row"><button type="button" class="btn btn-sm" data-cal="new">Neuen Link erzeugen</button>
          <button type="button" class="btn btn-sm btn-danger" data-cal="off">Abschalten</button></div></div>
        ${urls ? html`
          <div class="notice"><p class="small"><strong>Dein geheimer Link</strong> – wird nur jetzt angezeigt. Wer ihn kennt, sieht deine Trainings.</p>
            <div class="copy-field mt-8"><input class="input" readonly value="${urls.https}" aria-label="Abo-Adresse"><button type="button" class="btn btn-sm" data-copy="${urls.https}">${icon('copy', 'icon icon-sm')} Kopieren</button></div>
            <div class="row wrap mt-8"><a class="btn btn-sm btn-primary" href="${urls.webcal}">${icon('calendar', 'icon icon-sm')} In Apple Kalender öffnen</a></div>
            <p class="tiny muted mt-8">Google Kalender: „Weitere Kalender → Per URL“ und den Link einfügen. Google braucht dafür einen öffentlich erreichbaren Server; Apple Kalender auf diesem Mac funktioniert auch mit localhost.</p></div>`
          : html`<p class="small muted">Den Link siehst du nur direkt nach dem Erzeugen. Hast du ihn verloren, erzeuge einen neuen – der alte wird dann ungültig.</p>`}
      </div>`
      : html`<p class="small muted">Statt eine Datei zu exportieren, abonniert dein Kalender eine geheime Adresse. Sie enthält alle Einheiten deiner aktiven Pläne.</p>
        <button type="button" class="btn btn-primary mt-12" data-cal="new">${icon('plus', 'icon icon-sm')} Abo-Link erzeugen</button>`}`);

  box.onclick = async (e) => {
    const copy = e.target.closest('[data-copy]');
    if (copy) {
      try {
        await navigator.clipboard.writeText(copy.dataset.copy);
        toast('Link kopiert.', 'success');
      } catch { toast('Kopieren nicht möglich – bitte markieren und kopieren.', 'error'); }
      return;
    }
    const act = e.target.closest('[data-cal]')?.dataset.cal;
    if (act === 'new') {
      if (data.enabled && !(await confirmDialog({ title: 'Neuen Link erzeugen?', text: 'Kalender, die den alten Link abonniert haben, bekommen dann keine Einheiten mehr.', confirmLabel: 'Neuen Link erzeugen' }))) return;
      try {
        const res = await post('/profile/calendar');
        renderCalendar(box, res.token);
      } catch (err) { toastError(err); }
    }
    if (act === 'off') {
      if (!(await confirmDialog({ title: 'Kalender-Abo abschalten?', text: 'Der Link wird ungültig, abonnierte Kalender zeigen keine neuen Einheiten mehr.', confirmLabel: 'Abschalten', danger: true }))) return;
      try {
        await del('/profile/calendar');
        toast('Kalender-Abo abgeschaltet.');
        renderCalendar(box);
      } catch (err) { toastError(err); }
    }
  };
}

// ---------------------------------------------------------------- Beispieldaten und Rundgang (F12)
async function renderDemo(box, user) {
  let data;
  try {
    data = await get('/profile/demo-data');
  } catch (err) {
    render(box, html`<p class="small muted">${err.message}</p>`);
    return;
  }
  render(box, html`
    <div class="card-header"><div><h2>Ausprobieren</h2><div class="sub">Beispieldaten und Rundgang durch die App</div></div>${icon('layers')}</div>
    <p class="small muted">90 Tage Körperdaten, ein laufender Halbmarathon-Plan, zwei Wochen Ernährungstagebuch und ein Essensplan – erzeugt ohne KI, also ohne Kosten.</p>
    <div class="row wrap mt-12">
      <button type="button" class="btn ${data.hasData ? '' : 'btn-primary'}" data-demo="load">${icon('download', 'icon icon-sm')} Beispieldaten laden</button>
      ${data.hasData ? html`<button type="button" class="btn btn-danger" data-demo="clear">${icon('trash', 'icon icon-sm')} Alle Daten zurücksetzen</button>` : ''}
      <button type="button" class="btn btn-ghost" data-demo="tour">${icon('info', 'icon icon-sm')} Rundgang starten</button>
    </div>`);
  box.onclick = async (e) => {
    const btn = e.target.closest('[data-demo]');
    const act = btn?.dataset.demo;
    if (act === 'tour') return startTour(user.id);
    if (act === 'load') {
      if (data.hasData && !(await confirmDialog({ title: 'Daten ersetzen?', text: 'In deinem Konto sind schon Daten. Die Beispieldaten ersetzen alle Pläne, Trainings, Körperdaten und Tagebucheinträge.', confirmLabel: 'Ersetzen', danger: true }))) return undefined;
      await busy(btn, async () => {
        try {
          const res = await post('/profile/demo-data', { replace: data.hasData });
          toast(`Beispieldaten geladen: ${num(res.metrics)} Messwerte, ${res.plan.sessions} Einheiten, ${res.foodLogEntries} Tagebucheinträge.`, 'success');
          navigate('/dashboard');
        } catch (err) { toastError(err); }
      });
    }
    if (act === 'clear') {
      const password = await askPassword({ title: 'Alle Daten zurücksetzen?', subtitle: 'Pläne, Trainings, Körperdaten, Tagebuch und Essenspläne werden gelöscht. Dein Konto bleibt bestehen.', confirmLabel: 'Endgültig zurücksetzen', danger: true });
      if (password == null) return undefined;
      try {
        await post('/profile/demo-data/clear', { password });
        toast('Alle Daten wurden zurückgesetzt.');
        renderDemo(box, user);
      } catch (err) { toastError(err); }
    }
    return undefined;
  };
}

function openEmailModal() {
  const { dialog, close } = openModal({
    title: 'E-Mail ändern',
    content: html`<form class="form" id="email-form">
      <div class="field"><label for="ef-email">Neue E-Mail</label><input class="input" id="ef-email" name="email" type="email" autocomplete="email" required></div>
      <div class="field"><label for="ef-pass">Aktuelles Passwort</label><input class="input" id="ef-pass" name="password" type="password" autocomplete="current-password" required></div>
      <div data-error></div></form>`,
    actions: html`<button class="btn" type="button" data-close>Abbrechen</button><button class="btn btn-primary" type="submit" form="email-form">Ändern</button>`,
  });
  const form = $('#email-form', dialog);
  form.addEventListener('submit', async (e) => {
    e.preventDefault();
    try {
      const res = await put('/profile/email', formValues(form));
      state.user = res.user;
      close();
      toast('E-Mail geändert.', 'success');
      navigate('/profile', { replace: true });
    } catch (err) { showFormError($('[data-error]', form), err); }
  });
}

function openPasswordModal() {
  const { dialog, close } = openModal({
    title: 'Passwort ändern',
    subtitle: 'Andere Geräte werden danach abgemeldet.',
    content: html`<form class="form" id="pw-form">
      <div class="field"><label for="pw-current">Aktuelles Passwort</label><input class="input" id="pw-current" name="currentPassword" type="password" autocomplete="current-password" required></div>
      <div class="field"><label for="pw-new">Neues Passwort</label><input class="input" id="pw-new" name="newPassword" type="password" autocomplete="new-password" minlength="8" required>
        <span class="hint">Mindestens 8 Zeichen.</span></div>
      <div data-error></div></form>`,
    actions: html`<button class="btn" type="button" data-close>Abbrechen</button><button class="btn btn-primary" type="submit" form="pw-form">Ändern</button>`,
  });
  const form = $('#pw-form', dialog);
  form.addEventListener('submit', async (e) => {
    e.preventDefault();
    try {
      await put('/profile/password', formValues(form));
      close();
      toast('Passwort geändert.', 'success');
    } catch (err) { showFormError($('[data-error]', form), err); }
  });
}

function openDeleteModal() {
  const { dialog, close } = openModal({
    title: 'Konto endgültig löschen?',
    subtitle: 'Alle Pläne, Körperdaten, Trainings und Einträge werden gelöscht. Das lässt sich nicht rückgängig machen.',
    content: html`<form class="form" id="del-form">
      <div class="field"><label for="del-pass">Zur Bestätigung dein Passwort</label><input class="input" id="del-pass" name="password" type="password" autocomplete="current-password" required></div>
      <div data-error></div></form>`,
    actions: html`<button class="btn" type="button" data-close>Abbrechen</button><button class="btn btn-danger-solid" type="submit" form="del-form">Endgültig löschen</button>`,
  });
  const form = $('#del-form', dialog);
  form.addEventListener('submit', async (e) => {
    e.preventDefault();
    try {
      await post('/profile/delete', formValues(form));
      await clearOffline();
      close();
      resetState();
      resetShell();
      toast('Dein Konto wurde gelöscht.');
      navigate('/login');
    } catch (err) { showFormError($('[data-error]', form), err); }
  });
}
