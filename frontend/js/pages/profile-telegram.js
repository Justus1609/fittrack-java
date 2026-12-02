/**
 * Karte „Telegram“ im Profil: Telegram mit dem Bot des Servers verbinden, Essenszeiten festlegen,
 * Nachrichten ein- und ausschalten, Testnachricht schicken, Erinnerung an den Tages-Check-in.
 *
 * Verbinden läuft über einen Link (https://t.me/<Bot>?start=<Code>): Der Nutzer öffnet ihn in Telegram und tippt
 * auf „Start“. Solange der Dialog offen ist, fragt die Seite alle paar Sekunden nach, ob die Verbindung steht.
 */
import { $, html, render } from '../lib/dom.js';
import { del, get, post, put } from '../lib/api.js';
import { dateMedium } from '../lib/format.js';
import { busy, confirmDialog, openModal, showFormError, toast, toastError } from '../ui/feedback.js';
import { status } from '../ui/components.js';
import { icon } from '../ui/icons.js';
import { qrSvg } from '../ui/qr.js';

const MEALS = [
  ['breakfast', 'Frühstück'],
  ['lunch', 'Mittagessen'],
  ['snack', 'Snack'],
  ['dinner', 'Abendessen'],
];
const FALLBACK_TIMES = { breakfast: '07:30', lunch: '12:30', snack: '15:30', dinner: '19:00' };
const POLL_MS = 3000;

const header = (sub) => html`<div class="card-header"><div><h2>Telegram</h2><div class="sub">${sub}</div></div>${icon('send')}</div>`;

/** Hinweis auf den KI-Coach im Chat (Fragen zu Training und Ernährung). */
function coachHint(data) {
  return html`<div class="tg-coach">
    ${icon('message', 'icon icon-sm')}
    <p class="small"><strong>Fragen an den KI-Coach:</strong> Schreib dem Bot ${data.botName ? html`<strong>@${data.botName}</strong>` : ''} einfach deine Frage zu Training
      oder Ernährung – er antwortet mit deinen Daten aus FitTrack. Es gelten dieselbe Freigabe und dasselbe Tokenlimit wie im KI-Coach der App.
      <span class="muted">/neu beginnt ein neues Gespräch.</span></p>
  </div>
  <div class="tg-coach">
    ${icon('camera', 'icon icon-sm')}
    <p class="small"><strong>Essen eintragen:</strong> Schick dem Bot ein Foto deines Tellers oder schreib, was du gegessen hast
      (z. B. „2 Brötchen mit Käse“). Er trägt es ins Tagebuch ein und sagt dir, wie viele kcal heute noch offen sind –
      mit Knöpfen für Rückgängig, andere Mahlzeit und „Als Favorit“. <span class="muted">Fotos brauchen die KI-Freigabe und werden nicht gespeichert.</span></p>
  </div>`;
}

function notConfigured(isAdmin) {
  return html`
    ${header('Dein Essensplan als Nachricht – pünktlich zu deinen Essenszeiten')}
    <div class="notice">${status('warning', 'Noch kein Telegram-Bot eingerichtet')}
      <p class="small muted">${isAdmin
        ? 'Als Admin richtest du den Bot einmal für alle ein:'
        : 'Der Betreiber dieser FitTrack-Installation muss zuerst einen Telegram-Bot einrichten.'}</p>
      ${isAdmin ? html`<ol class="howto mt-12">
        <li><span>Schreibe in Telegram <strong>@BotFather</strong> an, sende <code>/newbot</code> und folge den Fragen (Name und Benutzername des Bots).</span></li>
        <li><span>BotFather nennt dir einen <strong>Token</strong> (Form <code>123456789:ABC…</code>).</span></li>
        <li><span>Trage ihn in <code>~/.fittrack/fittrack.properties</code> als Zeile <code>TELEGRAM_BOT_TOKEN=…</code> ein.</span></li>
        <li><span>Starte Tomcat neu. Danach erscheint hier „Mit Telegram verbinden“.</span></li>
      </ol>` : ''}
    </div>`;
}

function disconnected(data) {
  return html`
    ${header('Essensplan zu deinen Essenszeiten und Fragen an den KI-Coach – direkt in Telegram')}
    ${data.botError ? html`<div class="notice notice-critical">${status('critical', 'Telegram nicht erreichbar')}<p class="small muted">${data.botError}</p></div>` : html`
      <p class="small muted">Verbinde dein Telegram mit dem Bot <strong>@${data.botName}</strong>. Danach legst du fest, wann du isst,
        und bekommst zu diesen Zeiten die passende Mahlzeit aus deinem Essensplan geschickt. Außerdem kannst du dem Bot
        Fragen zu Training und Ernährung stellen – der KI-Coach antwortet direkt im Chat.</p>
      <button type="button" class="btn btn-primary mt-12" data-tg="connect">${icon('send', 'icon icon-sm')} Mit Telegram verbinden</button>`}`;
}

function connected(data) {
  return html`
    ${header(`Verbunden mit ${data.chatName ?? 'deinem Telegram'}${data.connectedAt ? ` seit ${dateMedium(data.connectedAt.slice(0, 10))}` : ''}`)}
    ${data.lastError ? html`<div class="notice notice-critical">${status('critical', 'Zustellung fehlgeschlagen')}<p class="small muted">${data.lastError}</p></div>` : ''}
    ${coachHint(data)}
    <form class="form mt-16" id="tg-form">
      <label class="checkbox tg-switch"><input type="checkbox" name="enabled" ${data.enabled ? 'checked' : ''}>
        <span><span class="strong">Essensplan per Telegram schicken</span><br>
          Zu jeder Essenszeit bekommst du die Mahlzeit aus deinem aktuellen Essensplan – mit Zutaten, Mengen und Nährwerten.</span></label>
      <fieldset class="tg-times">
        <legend class="label">Wann isst du?</legend>
        ${MEALS.map(([key, label]) => html`
          <div class="tg-time">
            <label class="checkbox"><input type="checkbox" data-meal-on="${key}" ${data.times[key] ? 'checked' : ''}><span>${label}</span></label>
            <input class="input" type="time" name="${key}" value="${data.times[key] ?? FALLBACK_TIMES[key]}" aria-label="Uhrzeit ${label}" ${data.times[key] ? '' : 'disabled'}>
          </div>`)}
      </fieldset>
      <div class="tg-checkin">
        <label class="checkbox tg-switch"><input type="checkbox" name="checkinEnabled" ${data.checkin.enabled ? 'checked' : ''}>
          <span><span class="strong">Abends an den Check-in erinnern</span><br>
            Der Bot schickt die erste offene Frage aus deinem Tages-Check-in (Insights), du antwortest per Knopf. Ist schon alles beantwortet, kommt nichts.
            ${data.checkin.questions ? '' : html`<span class="muted">Lege zuerst unter <a href="#/insights">Insights</a> deine Fragen an.</span>`}</span></label>
        <div class="tg-time"><span class="small">Uhrzeit</span>
          <input class="input" type="time" name="checkinTime" value="${data.checkin.time}" aria-label="Uhrzeit der Check-in-Erinnerung"></div>
        <p class="tiny muted">Mit /checkin startest du den Fragebogen im Chat jederzeit. Antworten bis 4 Uhr nachts zählen noch zum Vortag.</p>
      </div>
      <p class="tiny muted">Uhrzeiten gelten in der Zeitzone des Servers (${data.timezone}, dort ist es jetzt ${data.serverTime} Uhr).
        Nachrichten kommen nur, solange FitTrack läuft; war es zur Essenszeit aus, wird bis zu ${data.graceMinutes} Minuten nachgeholt.
        Telegram-Nachrichten laufen über die Server von Telegram und sind dort nicht Ende-zu-Ende-verschlüsselt.</p>
      <div data-error></div>
      <div class="row wrap">
        <button class="btn btn-primary" type="submit">Speichern</button>
        <button class="btn" type="button" data-tg="test">${icon('send', 'icon icon-sm')} Testnachricht schicken</button>
        <button class="btn btn-ghost btn-danger" type="button" data-tg="disconnect">Trennen</button>
      </div>
    </form>`;
}

/** Dialog mit Link und QR-Code; fragt nach, bis die Verbindung steht. Liefert true, wenn verbunden. */
function connectDialog(link) {
  return new Promise((resolve) => {
    let done = false;
    let timer = null;
    const { dialog, close } = openModal({
      title: 'Mit Telegram verbinden',
      subtitle: `Der Link gilt ${link.validMinutes} Minuten und nur für dein Konto.`,
      content: html`
        <div class="totp-setup">
          <div class="qr-box">${qrSvg(link.url, { label: 'QR-Code: Link zum Telegram-Bot' })}</div>
          <ol class="howto">
            <li><span>Öffne den Bot <strong>@${link.botName}</strong> in Telegram: am Handy den QR-Code mit der Kamera scannen, an diesem Gerät den Knopf nutzen.</span></li>
            <li><span>Tippe in Telegram unten auf <strong>Start</strong>.</span></li>
            <li><span>Fertig – diese Seite erkennt die Verbindung von selbst.</span></li>
          </ol>
        </div>
        <div class="row wrap mt-16">
          <a class="btn btn-primary" href="${link.url}" target="_blank" rel="noopener noreferrer">${icon('send', 'icon icon-sm')} In Telegram öffnen</a>
          <span class="row small muted" role="status"><span class="spinner" aria-hidden="true"></span><span data-wait>Warte auf „Start“ in Telegram …</span></span>
        </div>
        <div class="mt-12" data-error></div>`,
      actions: html`<button class="btn" type="button" data-close>Abbrechen</button>`,
      onClose: () => {
        clearTimeout(timer);
        resolve(done);
      },
    });
    const poll = async () => {
      if (!dialog.isConnected) return;
      try {
        const state = await post('/telegram/link/check');
        if (state.connected) {
          done = true;
          close();
          return;
        }
        if (!state.linkPending) {
          showFormError($('[data-error]', dialog), new Error('Der Link ist abgelaufen. Schließe den Dialog und starte die Verbindung noch einmal.'));
          return;
        }
      } catch (err) {
        showFormError($('[data-error]', dialog), err);
      }
      timer = setTimeout(poll, POLL_MS);
    };
    timer = setTimeout(poll, POLL_MS);
  });
}

/** Zeichnet die Karte in box und hängt die Ereignisse an. */
export async function renderTelegram(box, user) {
  let data;
  try {
    data = await get('/telegram');
  } catch (err) {
    render(box, html`<p class="small muted">${err.message}</p>`);
    return;
  }
  if (!data.available) render(box, notConfigured(user.role === 'admin'));
  else if (!data.connected) render(box, disconnected(data));
  else render(box, connected(data));

  const form = $('#tg-form', box);
  const errorBox = $('[data-error]', box);

  /** Werte des Formulars: eingeschaltet und Uhrzeit je Mahlzeit (null = keine Nachricht). */
  const values = () => ({
    enabled: form.enabled.checked,
    checkin: { enabled: form.checkinEnabled.checked, time: form.checkinTime.value || '21:30' },
    times: Object.fromEntries(MEALS.map(([key]) => [key, $(`[data-meal-on="${key}"]`, form).checked ? form[key].value || null : null])),
  });

  box.onchange = (e) => {
    const toggle = e.target.closest('[data-meal-on]');
    if (toggle) form[toggle.dataset.mealOn].disabled = !toggle.checked;
  };

  box.onsubmit = async (e) => {
    e.preventDefault();
    await busy(form.querySelector('[type=submit]'), async () => {
      try {
        const saved = await put('/telegram', values());
        const parts = [saved.enabled ? 'Dein Essensplan kommt zu den eingestellten Zeiten.' : 'Essensplan-Nachrichten sind aus.'];
        if (saved.checkin.enabled) parts.push(`Check-in-Erinnerung um ${saved.checkin.time} Uhr.`);
        toast(`Gespeichert. ${parts.join(' ')}`, 'success');
        renderTelegram(box, user);
      } catch (err) { showFormError(errorBox, err); }
    });
  };

  box.onclick = async (e) => {
    const btn = e.target.closest('[data-tg]');
    const act = btn?.dataset.tg;
    if (act === 'connect') {
      await busy(btn, async () => {
        try {
          const link = await post('/telegram/link');
          if (await connectDialog(link)) toast('Telegram ist verbunden. Lege jetzt deine Essenszeiten fest.', 'success');
          renderTelegram(box, user);
        } catch (err) { toastError(err); }
      });
    }
    if (act === 'test') {
      await busy(btn, async () => {
        try {
          // Erst speichern, damit die Testnachricht zu den Zeiten passt, die gerade im Formular stehen
          await put('/telegram', { times: values().times });
          const res = await post('/telegram/test');
          toast(res.hasPlan ? 'Testnachricht geschickt – schau in Telegram nach.' : 'Testnachricht geschickt. Für heute gibt es keinen Essensplan, deshalb nur ein Hinweis.', 'success');
        } catch (err) { showFormError(errorBox, err); }
      });
    }
    if (act === 'disconnect') {
      if (!(await confirmDialog({ title: 'Telegram trennen?', text: 'Du bekommst keine Nachrichten mehr. Deine Essenszeiten bleiben gespeichert.', confirmLabel: 'Trennen', danger: true }))) return;
      try {
        await del('/telegram/link');
        toast('Telegram wurde getrennt.');
        renderTelegram(box, user);
      } catch (err) { toastError(err); }
    }
  };
}
