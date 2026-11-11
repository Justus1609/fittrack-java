/**
 * Kurzer Rundgang beim ersten Login (Erweiterung F12), ohne Bibliothek:
 * fünf Hinweise, jeweils an einem Menüpunkt verankert. Gemerkt wird nur „gesehen“ (kein Gesundheitsbezug).
 */
import { $, html, render } from '../lib/dom.js';
import { navigate } from '../lib/router.js';
import { icon } from './icons.js';

const STEPS = [
  { nav: 'dashboard', title: 'Dashboard', text: 'Dein Tag auf einen Blick: Kurzmeldung des Coaches, Energielevel, KCAL Battery und Training. Über „Anpassen“ ordnest du die Widgets selbst an.' },
  { nav: 'training', title: 'Training', text: 'Lass dir einen Plan für dein Ziel erstellen – vom 5-km-Lauf bis zum Triathlon. Jeder Plan wird auf Sicherheit geprüft und lässt sich als Kalender abonnieren.' },
  { nav: 'body', title: 'Körperdaten', text: 'Gewicht, Schlaf, Puls und VO2max mit Verlauf, Pulszonen, Trainingslast und Zusammenhängen. Import aus Apple Health oder GPX-Dateien deiner Sportuhr.' },
  { nav: 'nutrition', title: 'Ernährung', text: 'Tagebuch mit Suche, Barcode-Scanner und Freitext („2 Eier und ein Brot“). Dazu Essenspläne mit Einkaufsliste.' },
  { nav: 'coach', title: 'KI-Coach', text: 'Stell Fragen zu deinen eigenen Daten. Der Coach kann Änderungen vorschlagen – ausgeführt wird erst, wenn du bestätigst.' },
];

const key = (userId) => `fittrack.tour.${userId}`;

export function tourSeen(userId) {
  try {
    return localStorage.getItem(key(userId)) === 'done';
  } catch {
    return true;
  }
}

function markSeen(userId) {
  try {
    localStorage.setItem(key(userId), 'done');
  } catch {
    // privater Modus: dann eben jedes Mal
  }
}

export function startTour(userId) {
  let step = 0;
  document.querySelector('.tour')?.remove();
  const box = document.createElement('div');
  box.className = 'tour';
  box.setAttribute('role', 'dialog');
  box.setAttribute('aria-modal', 'false');
  box.setAttribute('aria-labelledby', 'tour-title');
  document.body.append(box);

  const highlight = (navKey) => {
    document.querySelectorAll('.tour-target').forEach((el) => el.classList.remove('tour-target'));
    const target = document.querySelector(`.sidebar [data-nav="${navKey}"]`);
    target?.classList.add('tour-target');
    return target;
  };

  const finish = () => {
    markSeen(userId);
    document.querySelectorAll('.tour-target').forEach((el) => el.classList.remove('tour-target'));
    box.remove();
    document.removeEventListener('keydown', onKey);
  };

  function show() {
    const s = STEPS[step];
    const target = highlight(s.nav);
    render(box, html`
      <div class="tour-card">
        <div class="row-between"><span class="tiny muted">${step + 1} von ${STEPS.length}</span>
          <button type="button" class="btn btn-ghost btn-icon btn-sm" data-tour="close" aria-label="Rundgang beenden">${icon('x', 'icon icon-sm')}</button></div>
        <h3 id="tour-title">${s.title}</h3>
        <p class="small">${s.text}</p>
        <div class="row-between mt-12">
          <button type="button" class="btn btn-sm" data-tour="prev" ${step === 0 ? 'disabled' : ''}>Zurück</button>
          <div class="tour-dots" aria-hidden="true">${STEPS.map((_, i) => html`<span class="${i === step ? 'on' : ''}"></span>`)}</div>
          <button type="button" class="btn btn-primary btn-sm" data-tour="next">${step === STEPS.length - 1 ? 'Los geht’s' : 'Weiter'}</button>
        </div>
      </div>`);
    // Neben dem Menüpunkt anzeigen (auf dem Handy unten mittig, per CSS)
    if (target && window.matchMedia('(min-width: 900px)').matches) {
      const r = target.getBoundingClientRect();
      box.style.top = `${Math.max(16, Math.min(window.innerHeight - 260, r.top - 12))}px`;
      box.style.left = `${r.right + 16}px`;
    } else {
      box.style.top = '';
      box.style.left = '';
    }
    $('[data-tour="next"]', box).focus();
  }

  function onKey(e) {
    if (e.key === 'Escape') finish();
  }

  box.addEventListener('click', (e) => {
    const act = e.target.closest('[data-tour]')?.dataset.tour;
    if (act === 'close') finish();
    if (act === 'prev' && step > 0) { step -= 1; show(); }
    if (act === 'next') {
      if (step === STEPS.length - 1) {
        finish();
        navigate('/dashboard');
      } else {
        step += 1;
        show();
      }
    }
  });
  document.addEventListener('keydown', onKey);
  show();
}
