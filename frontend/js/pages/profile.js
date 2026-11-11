/** Profil: persönliche Daten, Konto, Datenschutz (Export & Löschen), Darstellung. */
import { $, downloadBlob, formValues, html } from '../lib/dom.js';
import { get, post, put } from '../lib/api.js';
import { dateMedium, num } from '../lib/format.js';
import { loadAiStatus, resetState, state } from '../lib/state.js';
import { navigate } from '../lib/router.js';
import { currentTheme, toggleTheme } from '../lib/theme.js';
import { logout, mountPage, pageHeader, resetShell } from '../ui/layout.js';
import { busy, openModal, showFormError, toast, toastError } from '../ui/feedback.js';
import { meter, status } from '../ui/components.js';
import { icon } from '../ui/icons.js';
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

export async function profilePage() {
  const [{ user }, ai] = await Promise.all([get('/profile'), loadAiStatus()]);
  state.user = user;
  const p = user.profile;

  const page = mountPage('profile', html`
    ${pageHeader({ title: 'Profil', lead: 'Deine Angaben bestimmen Kalorienbedarf, Fitnessalter und Trainingsempfehlungen.' })}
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
        });
        state.user = res.user;
        resetShell(); // Name in der Seitenleiste aktualisieren
        toast('Profil gespeichert. Kalorienziele sind aktualisiert.', 'success');
        navigate('/profile', { replace: true });
      } catch (err) { showFormError($('[data-error]', form), err); }
    });
  });

  page.addEventListener('click', async (e) => {
    const act = e.target.closest('[data-act]')?.dataset.act;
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
      close();
      resetState();
      resetShell();
      toast('Dein Konto wurde gelöscht.');
      navigate('/login');
    } catch (err) { showFormError($('[data-error]', form), err); }
  });
}
