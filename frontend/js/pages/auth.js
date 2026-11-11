/** Anmeldung und Registrierung (zweistufig: Konto → Körperdaten). */
import { $, $$, formValues, html } from '../lib/dom.js';
import { post } from '../lib/api.js';
import { state } from '../lib/state.js';
import { navigate } from '../lib/router.js';
import { mountFullPage } from '../ui/layout.js';
import { busy, showFormError, toast } from '../ui/feedback.js';
import { icon } from '../ui/icons.js';
import { ageOn, isISODate, todayISO } from '../../shared/dates.js';
import { ACTIVITY_LEVELS, CALC_BASES, NUTRITION_GOALS, SEXES } from '../../shared/constants.js';

function authLayout(content) {
  return html`
    <div class="auth">
      <aside class="auth-aside">
        <a class="brand" href="#/login"><span class="brand-mark">${icon('pulse')}</span>FitTrack</a>
        <div>
          <h1>Training, Körper und Ernährung an einem Ort.</h1>
          <p>Plane dein Training, behalte deine Körperdaten im Blick und erreiche deine Ziele – vom ersten 5-km-Lauf bis zum Triathlon.</p>
          <ul class="auth-features">
            <li>${icon('sparkles')}<span>Trainings- und Essenspläne per KI, automatisch auf Sicherheit geprüft</span></li>
            <li>${icon('battery')}<span>KCAL Battery und Energielevel zeigen dir, wo du heute stehst</span></li>
            <li>${icon('lock')}<span>Gesundheitsdaten werden verschlüsselt gespeichert</span></li>
          </ul>
        </div>
        <p class="small">Projekt Webtechnologien · Lokale Demo</p>
      </aside>
      <div class="auth-main">${content}</div>
    </div>`;
}

export function loginPage() {
  const root = mountFullPage(authLayout(html`
    <div class="auth-card">
      <h2>Willkommen zurück</h2>
      <p class="muted mt-4">Melde dich an, um dein Dashboard zu sehen.</p>
      <form class="form mt-24" id="login-form" novalidate>
        <div class="field">
          <label for="login-email">E-Mail</label>
          <input class="input" id="login-email" name="email" type="email" autocomplete="email" required>
        </div>
        <div class="field">
          <label for="login-password">Passwort</label>
          <input class="input" id="login-password" name="password" type="password" autocomplete="current-password" required>
        </div>
        <div data-error></div>
        <button class="btn btn-primary btn-block" type="submit">Anmelden</button>
      </form>
      <p class="auth-switch">Noch kein Konto? <a href="#/register">Jetzt registrieren</a></p>
      <p class="auth-switch small">Demo-Zugang nach <code>npm run seed</code>: demo@fittrack.local / Demo1234!</p>
    </div>`));

  const form = $('#login-form', root);
  $('#login-email', root).focus();
  form.addEventListener('submit', async (e) => {
    e.preventDefault();
    const values = formValues(form);
    if (!values.email || !values.password) {
      showFormError($('[data-error]', form), new Error('Bitte E-Mail und Passwort eingeben.'));
      return;
    }
    await busy(form.querySelector('[type=submit]'), async () => {
      try {
        const { user } = await post('/auth/login', values);
        state.user = user;
        navigate('/dashboard');
      } catch (err) {
        showFormError($('[data-error]', form), err);
      }
    });
  });
}

export function registerPage() {
  const maxBirth = `${Number(todayISO().slice(0, 4)) - 16}${todayISO().slice(4)}`;
  const root = mountFullPage(authLayout(html`
    <div class="auth-card">
      <h2>Konto erstellen</h2>
      <p class="muted mt-4" data-step-label>Schritt 1 von 2: Zugangsdaten</p>
      <div class="steps-indicator" aria-hidden="true"><span class="active"></span><span data-step-bar></span></div>

      <form class="form" id="register-form" novalidate>
        <fieldset class="form" data-step="1" style="border:0;padding:0;margin:0">
          <legend class="visually-hidden">Zugangsdaten</legend>
          <div class="field">
            <label for="reg-name">Name</label>
            <input class="input" id="reg-name" name="name" autocomplete="name" required maxlength="80">
          </div>
          <div class="field">
            <label for="reg-email">E-Mail</label>
            <input class="input" id="reg-email" name="email" type="email" autocomplete="email" required>
          </div>
          <div class="field">
            <label for="reg-password">Passwort</label>
            <input class="input" id="reg-password" name="password" type="password" autocomplete="new-password" minlength="8" required>
            <span class="hint">Mindestens 8 Zeichen. Länger ist sicherer als kompliziert.</span>
          </div>
        </fieldset>

        <fieldset class="form" data-step="2" hidden style="border:0;padding:0;margin:0">
          <legend class="visually-hidden">Körperdaten</legend>
          <div class="form-row form-row-3">
            <div class="field">
              <label for="reg-birth">Geburtsdatum</label>
              <input class="input" id="reg-birth" name="birthDate" type="date" max="${maxBirth}" required>
            </div>
            <div class="field">
              <label for="reg-height">Größe</label>
              <div class="input-group"><input class="input" id="reg-height" name="heightCm" type="number" inputmode="numeric" min="120" max="230" required><span class="unit">cm</span></div>
            </div>
            <div class="field">
              <label for="reg-weight">Gewicht</label>
              <div class="input-group"><input class="input" id="reg-weight" name="weightKg" type="number" inputmode="decimal" step="0.1" min="30" max="300" required><span class="unit">kg</span></div>
            </div>
          </div>
          <span class="hint" data-age style="margin-top:-8px">Wir speichern das Geburtsdatum statt des Alters, damit es immer aktuell bleibt.</span>
          <div class="field">
            <span class="label" id="sex-label">Geschlecht</span>
            <div class="segmented" role="radiogroup" aria-labelledby="sex-label" style="align-self:flex-start">
              ${Object.entries(SEXES).map(([k, v], i) => html`<label><input type="radio" name="sex" value="${k}" ${i === 0 ? 'required' : ''}>${v}</label>`)}
            </div>
          </div>
          <div class="field" data-calc-basis hidden>
            <label for="reg-calc">Grundlage für Kalorienberechnung</label>
            <select class="select" id="reg-calc" name="calcBasis">
              ${Object.entries(CALC_BASES).map(([k, v]) => html`<option value="${k}">${v}</option>`)}
            </select>
            <span class="hint">Die Formel für den Grundumsatz kennt nur männlich/weiblich. Du entscheidest, was gerechnet wird.</span>
          </div>
          <div class="field">
            <span class="label">Alltagsaktivität (ohne Sport)</span>
            <div class="choice-cards">
              ${Object.entries(ACTIVITY_LEVELS).map(([k, a], i) => html`
                <label class="choice-card"><input type="radio" name="activityLevel" value="${k}" ${i === 0 ? 'checked' : ''}>
                  <span><span class="title">${a.label}</span><br><span class="desc">${a.description}</span></span></label>`)}
            </div>
          </div>
          <div class="field">
            <label for="reg-goal">Ernährungsziel</label>
            <select class="select" id="reg-goal" name="nutritionGoal">
              ${Object.entries(NUTRITION_GOALS).map(([k, g]) => html`<option value="${k}" ${k === 'maintain' ? 'selected' : ''}>${g.label}</option>`)}
            </select>
          </div>
          <label class="checkbox"><input type="checkbox" name="consent" value="yes" required>
            <span>Ich willige ein, dass FitTrack meine Gesundheitsdaten (z. B. Gewicht, Puls, Trainings) zur Auswertung verarbeitet (Art. 9 DSGVO). Die Daten werden verschlüsselt gespeichert und können jederzeit exportiert oder gelöscht werden.</span></label>
        </fieldset>

        <div data-error></div>
        <div class="row">
          <button class="btn" type="button" data-back hidden>${icon('chevron-left', 'icon icon-sm')} Zurück</button>
          <button class="btn btn-primary grow" type="submit" data-submit>Weiter</button>
        </div>
      </form>
      <p class="auth-switch">Schon registriert? <a href="#/login">Anmelden</a></p>
    </div>`));

  const form = $('#register-form', root);
  const errorBox = $('[data-error]', form);
  let step = 1;

  const showStep = (n) => {
    step = n;
    $$('[data-step]', form).forEach((fs) => { fs.hidden = Number(fs.dataset.step) !== n; });
    $('[data-back]', form).hidden = n === 1;
    $('[data-submit]', form).textContent = n === 1 ? 'Weiter' : 'Konto erstellen';
    $('[data-step-bar]', root).classList.toggle('active', n === 2);
    $('[data-step-label]', root).textContent = n === 1 ? 'Schritt 1 von 2: Zugangsdaten' : 'Schritt 2 von 2: Körperdaten';
    showFormError(errorBox, null);
    $(`[data-step="${n}"] input`, form)?.focus();
  };

  // Browser-Validierung nur für die Felder des aktuellen Schritts
  const stepValid = (n) => {
    const fields = $$(`[data-step="${n}"] input, [data-step="${n}"] select`, form);
    const invalid = fields.find((f) => !f.checkValidity());
    if (invalid) {
      invalid.reportValidity();
      return false;
    }
    return true;
  };

  $('#reg-birth', form).addEventListener('input', (e) => {
    const v = e.target.value;
    $('[data-age]', form).textContent = isISODate(v) ? `Du bist ${ageOn(v)} Jahre alt.` : 'Wir speichern das Geburtsdatum statt des Alters, damit es immer aktuell bleibt.';
  });
  form.addEventListener('change', (e) => {
    if (e.target.name === 'sex') $('[data-calc-basis]', form).hidden = e.target.value !== 'diverse';
  });
  $('[data-back]', form).addEventListener('click', () => showStep(1));

  form.addEventListener('submit', async (e) => {
    e.preventDefault();
    if (!stepValid(step)) return;
    if (step === 1) {
      showStep(2);
      return;
    }
    const v = formValues(form);
    const body = {
      name: v.name,
      email: v.email,
      password: v.password,
      birthDate: v.birthDate,
      sex: v.sex,
      calcBasis: v.sex === 'diverse' ? v.calcBasis : undefined,
      heightCm: Number(v.heightCm),
      weightKg: Number(v.weightKg),
      activityLevel: v.activityLevel,
      nutritionGoal: v.nutritionGoal,
      consent: v.consent === 'yes',
    };
    await busy($('[data-submit]', form), async () => {
      try {
        const { user } = await post('/auth/register', body);
        state.user = user;
        navigate('/dashboard');
        if (user.aiStatus !== 'approved') toast('Willkommen! Dein KI-Zugang wird von einem Admin freigegeben. Bis dahin entstehen Pläne ohne KI.', 'info');
      } catch (err) {
        showFormError(errorBox, err);
      }
    });
  });

  showStep(1);
}
