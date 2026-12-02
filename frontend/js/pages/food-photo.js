/**
 * Mahlzeit per Foto (wird erst beim Öffnen des Reiters geladen): Foto aufnehmen oder auswählen,
 * im Browser verkleinern und an den Server schicken. Claude erkennt Gericht und Mengen, der Server
 * rechnet die Nährwerte. Das Foto wird nirgends gespeichert.
 */
import { $, html, render } from '../lib/dom.js';
import { post } from '../lib/api.js';
import { loadingBlock, status } from '../ui/components.js';
import { busy, showFormError } from '../ui/feedback.js';
import { icon } from '../ui/icons.js';

/** Längste Seite nach dem Verkleinern: reicht der KI für Mengen, bleibt aber klein (meist 150–400 KB). */
const MAX_SIDE = 1280;
const MAX_FILE_BYTES = 25 * 1024 * 1024;
/** Der Server nimmt höchstens 1 MB; als Data-URL sind das rund 1,37 Mio. Zeichen. */
const MAX_DATA_URL = 1_350_000;

/** Liest eine Bilddatei (richtig herum gedreht) und verkleinert sie auf MAX_SIDE. */
async function readPhoto(file) {
  if (!file.type.startsWith('image/')) throw new Error('Bitte wähle ein Foto aus.');
  if (file.size > MAX_FILE_BYTES) throw new Error('Das Foto ist größer als 25 MB. Bitte wähle ein kleineres.');
  let source;
  try {
    source = await createImageBitmap(file, { imageOrientation: 'from-image' });
  } catch {
    // Ältere Browser (und HEIC ohne Unterstützung): über eine Data-URL
    try {
      const url = await new Promise((resolve, reject) => {
        const reader = new FileReader();
        reader.onload = () => resolve(reader.result);
        reader.onerror = () => reject(reader.error);
        reader.readAsDataURL(file);
      });
      source = new Image();
      source.src = url;
      await source.decode();
    } catch {
      throw new Error('Dieses Foto kann dein Browser nicht lesen. Bitte nimm ein JPEG oder PNG.');
    }
  }
  const width = source.naturalWidth || source.width;
  const height = source.naturalHeight || source.height;
  if (Math.min(width, height) < 200) throw new Error('Das Foto ist zu klein (mindestens 200 × 200 Pixel).');
  const scale = Math.min(1, MAX_SIDE / Math.max(width, height));
  const canvas = document.createElement('canvas');
  canvas.width = Math.round(width * scale);
  canvas.height = Math.round(height * scale);
  const ctx = canvas.getContext('2d');
  // Transparente PNGs bekommen einen weißen Hintergrund (JPEG kennt keine Transparenz)
  ctx.fillStyle = '#fff';
  ctx.fillRect(0, 0, canvas.width, canvas.height);
  ctx.drawImage(source, 0, 0, canvas.width, canvas.height);
  source.close?.();
  for (const quality of [0.85, 0.72, 0.6]) {
    const url = canvas.toDataURL('image/jpeg', quality);
    if (url.length <= MAX_DATA_URL) return url;
  }
  throw new Error('Das Foto ist zu groß. Bitte wähle ein anderes.');
}

function unavailable(ai) {
  if (ai?.canUseAi && ai.mode === 'demo') {
    return status('warning', 'Für die Fotoerkennung braucht der Server einen Claude-API-Key. Trag dein Essen bitte über Suche oder Freitext ein.');
  }
  return html`<div class="notice">${status('warning', 'Die Fotoerkennung nutzt die KI')}
    <p class="small muted mt-4">Dafür braucht dein Konto die KI-Freigabe. Du kannst sie im <a href="#/profile">Profil</a> anfragen. Bis dahin klappt es über Suche, Freitext oder Barcode.</p></div>`;
}

/**
 * Baut den Reiter „Foto“ in box. onResult bekommt die Vorschau vom Server
 * ({ dish, confidence, items, unmatched, notice }), parsedBox zeigt während der Erkennung einen Hinweis.
 */
export function mountFoodPhoto(box, { ai, parsedBox, onResult }) {
  if (!ai?.canUseAi || ai.mode !== 'claude') {
    render(box, unavailable(ai));
    return;
  }
  const touch = window.matchMedia?.('(pointer: coarse)').matches;
  let image = null;

  render(box, html`<form class="form" id="photo-form">
    <input type="file" accept="image/*" capture="environment" data-file="camera" hidden>
    <input type="file" accept="image/*" data-file="gallery" hidden>
    <div class="photo-drop" data-drop tabindex="-1">
      <div class="photo-empty" data-empty>${icon('camera')}<span>Fotografiere deinen Teller schräg von oben, sodass alles zu sehen ist.</span>
        ${touch ? '' : html`<span class="tiny muted">Du kannst ein Bild auch hierher ziehen oder einfügen.</span>`}</div>
      <img data-preview alt="Dein Foto" hidden>
    </div>
    <div class="row wrap">
      ${touch ? html`<button type="button" class="btn" data-pick="camera">${icon('camera', 'icon icon-sm')} Foto aufnehmen</button>` : ''}
      <button type="button" class="btn" data-pick="gallery">${icon('image', 'icon icon-sm')} ${touch ? 'Aus der Galerie' : 'Bild auswählen'}</button>
    </div>
    <div class="field"><label for="ph-note">Hinweis (optional)</label>
      <input class="input" id="ph-note" name="note" maxlength="200" placeholder="z. B. halbe Portion gegessen, mit Sahnesoße">
      <span class="hint">Hilft bei Mengen und Zutaten, die man nicht sieht.</span></div>
    <div data-error></div>
    <div class="row-between wrap">
      <span class="tiny muted with-icon">${icon('lock', 'icon icon-sm')} Das Foto geht nur zur Erkennung an die Claude API und wird nicht gespeichert.</span>
      <button type="submit" class="btn btn-primary" disabled>Erkennen</button>
    </div>
  </form>`);

  const form = $('#photo-form', box);
  const submit = form.querySelector('[type=submit]');
  const errorBox = $('[data-error]', form);

  async function usePhoto(file) {
    if (!file) return;
    showFormError(errorBox, null);
    try {
      image = await readPhoto(file);
      const img = $('[data-preview]', form);
      img.src = image;
      img.hidden = false;
      $('[data-empty]', form).hidden = true;
      submit.disabled = false;
      submit.focus();
    } catch (err) {
      showFormError(errorBox, err);
    }
  }

  form.addEventListener('click', (e) => {
    const pick = e.target.closest('[data-pick]');
    if (pick) form.querySelector(`[data-file="${pick.dataset.pick}"]`).click();
    else if (e.target.closest('[data-drop]') && !touch) form.querySelector('[data-file="gallery"]').click();
  });
  form.addEventListener('change', (e) => {
    const input = e.target.closest('[data-file]');
    if (input) {
      usePhoto(input.files?.[0]);
      input.value = '';
    }
  });
  const drop = $('[data-drop]', form);
  drop.addEventListener('dragover', (e) => { e.preventDefault(); drop.classList.add('dragging'); });
  drop.addEventListener('dragleave', () => drop.classList.remove('dragging'));
  drop.addEventListener('drop', (e) => {
    e.preventDefault();
    drop.classList.remove('dragging');
    usePhoto(e.dataTransfer?.files?.[0]);
  });
  form.addEventListener('paste', (e) => {
    const file = [...(e.clipboardData?.files ?? [])].find((f) => f.type.startsWith('image/'));
    if (file) usePhoto(file);
  });
  box.closest('.modal')?.addEventListener('paste', (e) => {
    if (form.contains(e.target)) return;
    const file = [...(e.clipboardData?.files ?? [])].find((f) => f.type.startsWith('image/'));
    if (file && form.isConnected) usePhoto(file);
  });

  form.addEventListener('submit', async (e) => {
    e.preventDefault();
    if (!image) return;
    showFormError(errorBox, null);
    await busy(submit, async () => {
      render(parsedBox, loadingBlock('Die KI sieht sich dein Foto an …'));
      try {
        const res = await post('/nutrition/photo', { image, note: form.note.value.trim() || undefined });
        onResult(res);
      } catch (err) {
        render(parsedBox, '');
        showFormError(errorBox, err);
      }
    });
  });
}
