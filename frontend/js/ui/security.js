/** Gemeinsame Dialoge der Kontosicherheit (F17/F18): Wiederherstellungscodes anzeigen. */
import { downloadBlob, html } from '../lib/dom.js';
import { openModal, toast } from './feedback.js';
import { icon } from './icons.js';

/** Zeigt neue Wiederherstellungscodes genau einmal an (Kopieren, Herunterladen, Drucken). */
export function showRecoveryCodes(codes, { onClose } = {}) {
  const text = [
    'FitTrack – Wiederherstellungscodes',
    `Erstellt am ${new Date().toLocaleDateString('de-DE')}`,
    '',
    'Jeder Code gilt genau einmal: für „Passwort vergessen“ oder statt des Codes aus der Authenticator-App.',
    '',
    ...codes,
  ].join('\n');
  const { dialog } = openModal({
    title: 'Deine Wiederherstellungscodes',
    subtitle: 'Bewahre sie sicher auf, z. B. ausgedruckt oder im Passwort-Manager. Sie werden nur jetzt angezeigt.',
    content: html`
      <ol class="recovery-codes">${codes.map((c) => html`<li><code>${c}</code></li>`)}</ol>
      <p class="small muted mt-12">Mit einem Code setzt du dein Passwort zurück, ohne dass Daten verloren gehen: Die Verschlüsselung hängt am Schlüssel des Servers, nicht an deinem Passwort.</p>`,
    actions: html`
      <button type="button" class="btn" data-copy-codes>${icon('copy', 'icon icon-sm')} Kopieren</button>
      <button type="button" class="btn" data-download-codes>${icon('download', 'icon icon-sm')} Als Datei</button>
      <button type="button" class="btn btn-primary" data-close>Ich habe sie gespeichert</button>`,
    onClose,
  });
  dialog.querySelector('[data-copy-codes]').addEventListener('click', async () => {
    try {
      await navigator.clipboard.writeText(text);
      toast('Codes kopiert.', 'success');
    } catch {
      toast('Kopieren nicht möglich – bitte als Datei speichern.', 'error');
    }
  });
  dialog.querySelector('[data-download-codes]').addEventListener('click', () => {
    downloadBlob(new Blob([text], { type: 'text/plain' }), 'fittrack-wiederherstellungscodes.txt');
  });
}
