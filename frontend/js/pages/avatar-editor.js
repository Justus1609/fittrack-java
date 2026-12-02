/**
 * Dialog „Profilbild anpassen“: Avatar gestalten (Haut, Frisur, Haarfarbe, Augenpartie, Hintergrund, Objekte),
 * eigenes Foto hochladen oder bei den Anfangsbuchstaben bleiben.
 *
 * Avatar-Einstellungen werden mit „Speichern“ übernommen. Ein Foto wird sofort hochgeladen bzw. gelöscht:
 * Es wird im Browser quadratisch zugeschnitten und auf 320 × 320 Pixel verkleinert – das Original
 * (samt Aufnahmeort und anderen Metadaten) verlässt das Gerät nie.
 */
import { $, html, render } from '../lib/dom.js';
import { del, put } from '../lib/api.js';
import { state } from '../lib/state.js';
import { busy, confirmDialog, openModal, showFormError, toast } from '../ui/feedback.js';
import { meter } from '../ui/components.js';
import { icon } from '../ui/icons.js';
import {
  AVATAR_MODES, BACKGROUND_ITEMS, BACKGROUNDS, EYES, HAIR_COLORS, HAIR_STYLES, ITEM_SLOTS, SKIN_TONES, VIEW,
  avatarSvg, avatarView, normalizeAvatar,
} from '../ui/avatar.js';
import { daysText, requirementText, weeksText } from '../ui/rewards.js';

const PHOTO_SIZE = 320; // Kantenlänge des gespeicherten Fotos in Pixel
const CROP_SIZE = 480; // interne Auflösung der Zuschnitt-Vorschau
const MAX_FILE_BYTES = 25 * 1024 * 1024;
const MAX_WORK_SIDE = 1600; // größere Bilder werden für den Zuschnitt einmal verkleinert

const MODE_HINTS = {
  avatar: 'Dein gezeichneter Avatar – mit Objekten, die du dir verdienst.',
  photo: 'Ein eigenes Foto. Nur du siehst es.',
  initials: 'Die Anfangsbuchstaben deines Namens.',
};

// ------------------------------------------------------------------ Foto: Datei lesen und zuschneiden

/** Liest eine Bilddatei (richtig herum gedreht) und verkleinert sehr große Bilder für den Zuschnitt. */
async function readImage(file) {
  if (file.size > MAX_FILE_BYTES) throw new Error('Das Bild ist größer als 25 MB. Bitte wähle ein kleineres.');
  let source;
  try {
    source = await createImageBitmap(file, { imageOrientation: 'from-image' });
  } catch {
    // Ältere Browser: über eine Data-URL (die Content-Security-Policy erlaubt data:, aber keine blob:-Bilder)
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
      throw new Error('Dieses Bild kann dein Browser nicht lesen. Bitte nimm ein JPEG oder PNG.');
    }
  }
  const width = source.naturalWidth || source.width;
  const height = source.naturalHeight || source.height;
  if (Math.min(width, height) < 64) throw new Error('Das Bild ist zu klein (mindestens 64 × 64 Pixel).');
  const scale = Math.min(1, MAX_WORK_SIDE / Math.max(width, height));
  const canvas = document.createElement('canvas');
  canvas.width = Math.round(width * scale);
  canvas.height = Math.round(height * scale);
  canvas.getContext('2d').drawImage(source, 0, 0, canvas.width, canvas.height);
  source.close?.();
  return canvas;
}

/**
 * Quadratischer Bildausschnitt: Ziehen verschiebt, der Regler zoomt.
 * (cx, cy) ist der Bildpunkt in der Mitte des Ausschnitts; der Ausschnitt verlässt das Bild nie.
 */
function createCropper(canvas, image) {
  const ctx = canvas.getContext('2d');
  const cover = CROP_SIZE / Math.min(image.width, image.height);
  let zoom = 1;
  let cx = image.width / 2;
  let cy = image.height / 2;

  const paint = (target, size) => {
    const scale = cover * zoom * (size / CROP_SIZE);
    target.fillStyle = '#ffffff'; // durchsichtige PNGs bekommen einen weißen Hintergrund
    target.fillRect(0, 0, size, size);
    target.imageSmoothingQuality = 'high';
    target.drawImage(image, size / 2 - cx * scale, size / 2 - cy * scale, image.width * scale, image.height * scale);
  };
  const clamp = () => {
    const half = CROP_SIZE / (2 * cover * zoom);
    cx = Math.min(Math.max(cx, half), image.width - half);
    cy = Math.min(Math.max(cy, half), image.height - half);
  };
  const draw = () => {
    clamp();
    paint(ctx, CROP_SIZE);
  };
  /** Verschiebt den Ausschnitt um (dx, dy) Bildschirmpixel. */
  const move = (dx, dy) => {
    const perPixel = (CROP_SIZE / canvas.getBoundingClientRect().width) / (cover * zoom);
    cx -= dx * perPixel;
    cy -= dy * perPixel;
    draw();
  };

  let last = null;
  canvas.addEventListener('pointerdown', (e) => {
    last = { x: e.clientX, y: e.clientY };
    canvas.setPointerCapture(e.pointerId);
  });
  canvas.addEventListener('pointermove', (e) => {
    if (!last) return;
    move(e.clientX - last.x, e.clientY - last.y);
    last = { x: e.clientX, y: e.clientY };
  });
  const end = () => { last = null; };
  canvas.addEventListener('pointerup', end);
  canvas.addEventListener('pointercancel', end);
  canvas.addEventListener('keydown', (e) => {
    const step = { ArrowLeft: [12, 0], ArrowRight: [-12, 0], ArrowUp: [0, 12], ArrowDown: [0, -12] }[e.key];
    if (!step) return;
    e.preventDefault();
    move(step[0], step[1]);
  });
  draw();

  return {
    setZoom(value) {
      zoom = Math.min(4, Math.max(1, value));
      draw();
    },
    /** Der Ausschnitt als JPEG-Data-URL in der Speichergröße. */
    toDataUrl() {
      const out = document.createElement('canvas');
      out.width = PHOTO_SIZE;
      out.height = PHOTO_SIZE;
      paint(out.getContext('2d'), PHOTO_SIZE);
      return out.toDataURL('image/jpeg', 0.86);
    },
  };
}

// ------------------------------------------------------------------ Dialog

/**
 * @param user     der angemeldete Nutzer (mit avatar)
 * @param rewards  Antwort von GET /avatar (Serien und Objekte)
 * @param onChange wird nach dem Schließen aufgerufen, wenn sich am Profilbild etwas geändert hat
 */
export function openAvatarEditor({ user, rewards, onChange }) {
  const draft = normalizeAvatar(user.avatar);
  // Wer noch die Anfangsbuchstaben hat, will hier vermutlich einen Avatar bauen
  if (draft.mode === 'initials') draft.mode = 'avatar';
  const itemById = Object.fromEntries(rewards.items.map((i) => [i.id, i]));
  let cropper = null;
  let changed = false;

  const { dialog, close, body } = openModal({
    title: 'Profilbild anpassen',
    subtitle: 'Gestalte deinen Avatar, lade ein Foto hoch oder bleib bei deinen Initialen.',
    wide: true,
    content: html`
      <div class="avatar-editor">
        <div class="avatar-editor-side">
          <div data-preview></div>
          <div class="segmented" role="group" aria-label="Darstellung">
            ${Object.entries(AVATAR_MODES).map(([key, label]) => html`<button type="button" data-mode="${key}">${label}</button>`)}
          </div>
          <p class="tiny muted" data-mode-hint></p>
        </div>
        <div class="avatar-editor-main" data-panel></div>
      </div>`,
    actions: html`<div class="grow" data-error></div>
      <button class="btn" type="button" data-close>Abbrechen</button>
      <button class="btn btn-primary" type="button" data-save>Speichern</button>`,
    onClose: () => { if (changed) onChange?.(); },
  });
  const panel = $('[data-panel]', dialog);
  const errorBox = $('[data-error]', dialog);
  /** Hinweis in der Fußzeile des Dialogs (Toasts lägen hinter dem geöffneten Dialog). */
  const showHint = (iconName, text) => render(errorBox, html`<div class="form-hint" role="status">${icon(iconName)}<span>${text}</span></div>`);

  // ---------------------------------------------------------------- Bausteine
  /** Objekt, das eine Hintergrundfarbe freischaltet (oder undefined, wenn die Farbe allen offensteht). */
  const backgroundItem = (key) => Object.entries(BACKGROUND_ITEMS).filter(([, bg]) => bg === key).map(([id]) => itemById[id])[0];

  const swatches = (field, table) => html`<div class="swatches">${Object.entries(table).map(([key, v]) => {
    const item = field === 'background' ? backgroundItem(key) : undefined;
    const locked = item && !item.unlocked;
    return html`<button type="button" class="swatch ${locked ? 'locked' : ''} ${item ? 'reward' : ''}" data-set="${field}" data-value="${key}"
            aria-pressed="${String(draft[field] === key)}" ${locked ? html`aria-disabled="true"` : ''}
            aria-label="${v.label}${locked ? `, gesperrt: ${requirementText(item)}, bisher ${item.progress} von ${item.threshold}` : ''}"
            title="${v.label}${item ? ` – ${locked ? 'gesperrt, ' : ''}${requirementText(item)}` : ''}" style="background:${v.color}">${locked ? icon('lock', 'icon icon-sm') : ''}</button>`;
  })}</div>`;

  // without: Objekte, die in der Vorschau fehlen sollen, damit man das Merkmal sieht (z. B. die Frisur ohne Mütze)
  const thumbs = (field, table, { view, face = false, without }) => {
    const items = { ...draft.items };
    for (const slot of without) items[slot] = null;
    return html`<div class="avatar-thumbs">${Object.entries(table).map(([key, v]) => html`
      <button type="button" class="avatar-thumb" data-set="${field}" data-value="${key}" aria-pressed="${String(draft[field] === key)}">
        <span class="avatar-thumb-img ${face ? 'face' : ''}">${avatarSvg({ ...draft, [field]: key, items }, { view })}</span>
        <span>${v.label}</span>
      </button>`)}</div>`;
  };

  function itemButton(item) {
    const worn = draft.items[item.slot] === item.id;
    const preview = avatarSvg({ ...draft, items: { ...draft.items, [item.slot]: item.id } }, { view: item.slot === 'extra' ? VIEW.full : VIEW.head });
    if (item.unlocked) {
      return html`<button type="button" class="avatar-thumb" data-item="${item.id}" aria-pressed="${String(worn)}">
        <span class="avatar-thumb-img">${preview}</span><span>${item.label}</span>
        <span class="avatar-thumb-note">${worn ? html`${icon('check', 'icon icon-sm')} angelegt` : 'freigeschaltet'}</span></button>`;
    }
    const nutrition = item.track === 'nutrition';
    return html`<button type="button" class="avatar-thumb locked" data-item="${item.id}" aria-disabled="true"
                        aria-label="${item.label}, gesperrt: ${requirementText(item)}, bisher ${item.progress} von ${item.threshold}">
      <span class="avatar-thumb-img">${preview}<span class="lock"><span>${icon('lock', 'icon icon-sm')}</span></span></span>
      <span>${item.label}</span>
      <span class="avatar-thumb-note" title="${requirementText(item)}">${icon(nutrition ? 'utensils' : 'dumbbell', 'icon icon-sm')} ${nutrition ? daysText(item.threshold) : weeksText(item.threshold)}</span>
      ${meter((item.progress / item.threshold) * 100, { thin: true, neutral: true, label: `${item.progress} von ${item.threshold}` })}
    </button>`;
  }

  function itemsGroup() {
    const n = rewards.streaks.nutrition;
    const t = rewards.streaks.training;
    return html`<section class="avatar-group">
      <h3>Objekte</h3>
      <p class="small muted">${rewards.allUnlocked
        ? 'Als Admin stehen dir alle Objekte und der Hintergrund Neon-Lime sofort zur Verfügung.'
        : `Objekte und den Hintergrund Neon-Lime schaltest du mit Serien frei und behältst sie dann. Aktuell: ${daysText(n.current)} Ernährungstagebuch und ${weeksText(t.current)} Training in Folge (eine Woche zählt ab ${t.daysPerWeek} Trainingstagen).`}</p>
      ${Object.entries(ITEM_SLOTS).map(([slot, label]) => html`
        <h4>${label}</h4>
        <div class="avatar-thumbs">${rewards.items.filter((i) => i.slot === slot)
          .sort((a, b) => Number(b.unlocked) - Number(a.unlocked) || (b.progress / b.threshold) - (a.progress / a.threshold))
          .map(itemButton)}</div>`)}
    </section>`;
  }

  const avatarPanel = () => html`
    <section class="avatar-group"><h3>Hautfarbe</h3>${swatches('skin', SKIN_TONES)}</section>
    <section class="avatar-group"><h3>Frisur</h3>${thumbs('hair', HAIR_STYLES, { view: VIEW.head, without: ['headwear'] })}</section>
    <section class="avatar-group"><h3>Haarfarbe</h3>${swatches('hairColor', HAIR_COLORS)}</section>
    <section class="avatar-group"><h3>Augenpartie</h3>${thumbs('eyes', EYES, { view: VIEW.face, face: true, without: ['headwear', 'eyewear'] })}</section>
    <section class="avatar-group"><h3>Hintergrund</h3>${swatches('background', BACKGROUNDS)}</section>
    ${itemsGroup()}`;

  const initialsPanel = () => html`
    <section class="avatar-group"><h3>Initialen</h3>
      <p class="small muted">FitTrack zeigt die Anfangsbuchstaben deines Namens. Die Farbe bestimmst du selbst.</p></section>
    <section class="avatar-group"><h3>Hintergrund</h3>${swatches('background', BACKGROUNDS)}</section>`;

  const photoPanel = () => html`
    <section class="avatar-group"><h3>Eigenes Foto</h3>
      <p class="small muted">Wähle ein Bild von deinem Gerät und lege den Ausschnitt fest. Gespeichert wird nur der verkleinerte Ausschnitt, verschlüsselt wie deine übrigen Daten.</p>
      ${cropper ? html`
        <div class="cropper mt-16">
          <canvas width="${CROP_SIZE}" height="${CROP_SIZE}" data-crop tabindex="0" role="img"
                  aria-label="Bildausschnitt. Mit der Maus ziehen oder mit den Pfeiltasten verschieben."></canvas>
          <label class="cropper-zoom small"><span>Zoom</span><input type="range" min="1" max="4" step="0.01" value="1" data-zoom></label>
          <div class="row wrap" style="justify-content:center">
            <button type="button" class="btn" data-crop-cancel>Verwerfen</button>
            <button type="button" class="btn btn-primary" data-crop-save>${icon('check', 'icon icon-sm')} Foto übernehmen</button>
          </div>
        </div>` : html`
        <div class="row wrap mt-16">
          <label class="btn file-btn ${draft.photo ? '' : 'btn-primary'}">${icon('upload', 'icon icon-sm')} ${draft.photo ? 'Anderes Foto wählen' : 'Foto auswählen'}
            <input type="file" accept="image/*" class="visually-hidden" data-file></label>
          ${draft.photo ? html`<button type="button" class="btn btn-danger" data-photo-delete>${icon('trash', 'icon icon-sm')} Foto löschen</button>` : ''}
        </div>`}
    </section>`;

  function paint() {
    render($('[data-preview]', dialog), avatarView({ ...user, avatar: draft }, { size: 'xl', label: 'Vorschau deines Profilbilds' }));
    for (const btn of dialog.querySelectorAll('[data-mode]')) btn.setAttribute('aria-pressed', String(btn.dataset.mode === draft.mode));
    $('[data-mode-hint]', dialog).textContent = MODE_HINTS[draft.mode];
    showFormError(errorBox, null);
    if (draft.mode === 'photo' && cropper) return; // der Zuschnitt bleibt stehen, solange er offen ist
    render(panel, { avatar: avatarPanel, photo: photoPanel, initials: initialsPanel }[draft.mode]());
  }

  async function startCrop(file) {
    try {
      const image = await readImage(file);
      cropper = {}; // Platzhalter, damit photoPanel() die Zuschnitt-Ansicht zeichnet
      render(panel, photoPanel());
      cropper = createCropper($('[data-crop]', panel), image);
      showFormError(errorBox, null);
    } catch (err) {
      cropper = null;
      showFormError(errorBox, err);
    }
  }

  // ---------------------------------------------------------------- Ereignisse
  dialog.addEventListener('click', async (e) => {
    const modeBtn = e.target.closest('[data-mode]');
    if (modeBtn) {
      draft.mode = modeBtn.dataset.mode;
      cropper = null;
      paint();
      return;
    }
    const set = e.target.closest('[data-set]');
    if (set) {
      const reward = set.dataset.set === 'background' ? backgroundItem(set.dataset.value) : undefined;
      if (reward && !reward.unlocked) {
        showHint('lock', `„${reward.label}“ gibt es für ${requirementText(reward)}. Bisher: ${reward.progress} von ${reward.threshold}.`);
        return;
      }
      draft[set.dataset.set] = set.dataset.value;
      paint();
      return;
    }
    const itemBtn = e.target.closest('[data-item]');
    if (itemBtn) {
      const item = itemById[itemBtn.dataset.item];
      if (!item.unlocked) {
        showHint('lock', `„${item.label}“ gibt es für ${requirementText(item)}. Bisher: ${item.progress} von ${item.threshold}.`);
        return;
      }
      draft.items[item.slot] = draft.items[item.slot] === item.id ? null : item.id;
      paint();
      return;
    }
    if (e.target.closest('[data-crop-cancel]')) {
      cropper = null;
      paint();
      return;
    }
    const cropSave = e.target.closest('[data-crop-save]');
    if (cropSave) {
      await busy(cropSave, async () => {
        try {
          const res = await put('/avatar/photo', { image: cropper.toDataUrl() });
          state.user = res.user;
          draft.photo = res.user.avatar.photo;
          draft.mode = 'photo';
          cropper = null;
          changed = true;
          paint();
          showHint('check-circle', 'Foto gespeichert.');
        } catch (err) { showFormError(errorBox, err); }
      });
      return;
    }
    if (e.target.closest('[data-photo-delete]')) {
      if (!(await confirmDialog({ title: 'Foto löschen?', text: 'Das Foto wird vom Server entfernt. Dein Profilbild zeigt danach wieder deinen Avatar oder deine Initialen.', confirmLabel: 'Löschen', danger: true }))) return;
      try {
        const res = await del('/avatar/photo');
        state.user = res.user;
        draft.photo = null;
        draft.mode = 'avatar';
        changed = true;
        paint();
        showHint('check-circle', 'Foto gelöscht.');
      } catch (err) { showFormError(errorBox, err); }
      return;
    }
    const save = e.target.closest('[data-save]');
    if (save) {
      if (draft.mode === 'photo' && !draft.photo) {
        showFormError(errorBox, new Error(cropper ? 'Übernimm zuerst das Foto.' : 'Wähle zuerst ein Foto aus.'));
        return;
      }
      await busy(save, async () => {
        try {
          const { mode, skin, hair, hairColor, eyes, background, items } = draft;
          const res = await put('/avatar', { mode, skin, hair, hairColor, eyes, background, items });
          state.user = res.user;
          changed = true;
          toast('Profilbild gespeichert.', 'success');
          close();
        } catch (err) { showFormError(errorBox, err); }
      });
    }
  });

  dialog.addEventListener('change', (e) => {
    const input = e.target.closest('[data-file]');
    if (input?.files?.[0]) startCrop(input.files[0]);
  });
  dialog.addEventListener('input', (e) => {
    if (e.target.matches('[data-zoom]')) cropper?.setZoom?.(Number(e.target.value));
  });

  paint();
  return { dialog, close, body };
}
