/**
 * Profilbild: gezeichneter Avatar (SVG), eigenes Foto oder Anfangsbuchstaben.
 *
 * Der Avatar entsteht aus festen Bausteinen (Haut, Frisur, Augenpartie, Hintergrund) und den Objekten,
 * die Nutzer per Serie freischalten. Welche Schlüssel es gibt und wer welches Objekt tragen darf,
 * bestimmt das Backend (AvatarCatalog.java); hier steht nur, wie sie aussehen.
 *
 * Sicherheit: In das SVG kommen ausschließlich Werte aus den Tabellen dieser Datei. Unbekannte Schlüssel
 * fallen auf den Standard zurück, Nutzereingaben landen nie im Markup.
 */
import { html, raw } from '../lib/dom.js';
import { apiUrl } from '../lib/api.js';
import { initials } from '../lib/format.js';

export const AVATAR_MODES = { avatar: 'Avatar', photo: 'Foto', initials: 'Initialen' };

/** color: Haut · shade: Hals und Ohren · line: Nase und Mund */
export const SKIN_TONES = {
  s1: { label: 'Sehr hell', color: '#fbe0cd', shade: '#eec4a9', line: '#b47f68' },
  s2: { label: 'Hell', color: '#f3cba8', shade: '#e2b08a', line: '#a56d4c' },
  s3: { label: 'Mittel', color: '#e2ac84', shade: '#cf9367', line: '#8d5838' },
  s4: { label: 'Gebräunt', color: '#c68b5f', shade: '#b07447', line: '#6f4128' },
  s5: { label: 'Braun', color: '#9c6540', shade: '#85522f', line: '#4f2c18' },
  s6: { label: 'Dunkelbraun', color: '#6f4529', shade: '#5b361e', line: '#331c0f' },
};

/** color: Haare · brow: Augenbrauen (etwas dunkler, damit sie auf jeder Haut zu sehen sind) */
export const HAIR_COLORS = {
  black: { label: 'Schwarz', color: '#1f1b1a', brow: '#171413' },
  darkbrown: { label: 'Dunkelbraun', color: '#3d2a1f', brow: '#2c1d15' },
  brown: { label: 'Braun', color: '#6f4a2d', brow: '#4f331e' },
  blond: { label: 'Blond', color: '#d8b162', brow: '#9c7836' },
  red: { label: 'Rot', color: '#b64a2a', brow: '#863318' },
  gray: { label: 'Grau', color: '#9b9a97', brow: '#6a6966' },
  white: { label: 'Weiß', color: '#ecebe6', brow: '#a3a29d' },
  blue: { label: 'Blau', color: '#2f6fd0', brow: '#1f4f9c' },
  pink: { label: 'Pink', color: '#e36aa2', brow: '#b04379' },
};

/** color: Hintergrund · shirt: Oberteil des Avatars und Schriftfarbe der Initialen */
export const BACKGROUNDS = {
  sky: { label: 'Himmelblau', color: '#a9d0f7', shirt: '#22262b' },
  mint: { label: 'Mint', color: '#a8e2c8', shirt: '#22262b' },
  sun: { label: 'Sonnengelb', color: '#f8d57e', shirt: '#22262b' },
  peach: { label: 'Pfirsich', color: '#f7b89a', shirt: '#22262b' },
  rose: { label: 'Rosé', color: '#f4b3cb', shirt: '#22262b' },
  lilac: { label: 'Flieder', color: '#c3bbf2', shirt: '#22262b' },
  coral: { label: 'Koralle', color: '#f09a94', shirt: '#22262b' },
  teal: { label: 'Türkis', color: '#8fd6d6', shirt: '#22262b' },
  sand: { label: 'Sand', color: '#e3ddd0', shirt: '#22262b' },
  ink: { label: 'Tinte', color: '#22262b', shirt: '#f0efec' },
  lime: { label: 'Neon-Lime', color: '#ceff00', shirt: '#22262b' },
};

/** Hintergründe, die erst freigeschaltet werden müssen: Objekt-Schlüssel → Hintergrund (Regeln in AvatarCatalog.java). */
export const BACKGROUND_ITEMS = { bg_lime: 'lime' };

// ------------------------------------------------------------------ Frisuren
// back: hinter Kopf und Schultern · top: über der Stirn. H steht für die Haarfarbe.
const CAP_TOP = 'M35.5 54 C33 36 45 26 60 26 C75 26 87 36 84.5 54 C81 44 72 37 60 37 C48 37 39 44 35.5 54 Z';
const BUZZ = 'M36.6 52 C35 36 46 28.5 60 28.5 C74 28.5 85 36 83.4 52 C80 44 72 38 60 38 C48 38 40 44 36.6 52 Z';

export const HAIR_STYLES = {
  none: { label: 'Glatze' },
  buzz: { label: 'Raspelkurz', top: (H) => `<path d="${BUZZ}" fill="${H}" opacity=".55"/>` },
  short: {
    label: 'Kurz',
    top: (H) => `<path d="M35.5 55 C32 35 45 25 60 25 C75 25 88 35 84.5 55 C82 46 77 41 60 41 C43 41 38 46 35.5 55 Z" fill="${H}"/>`,
  },
  side: {
    label: 'Seitenscheitel',
    top: (H) => `<path d="M35 56 C31 34 46 24 62 24 C77 24 89 35 85 56 C83 49 80 45 74 42 C63 47 49 46 41 39 C38 44 36 50 35 56 Z" fill="${H}"/>`,
  },
  curly: {
    label: 'Locken',
    top: (H) => `<g fill="${H}"><circle cx="35.5" cy="54" r="5.5"/><circle cx="84.5" cy="54" r="5.5"/><circle cx="39" cy="45" r="7.5"/><circle cx="81" cy="45" r="7.5"/><circle cx="43" cy="36" r="8.5"/><circle cx="77" cy="36" r="8.5"/><circle cx="51" cy="29" r="9"/><circle cx="69" cy="29" r="9"/><circle cx="60" cy="26.5" r="9.5"/></g>`,
  },
  mohawk: {
    label: 'Irokese',
    top: (H) => `<path d="${BUZZ}" fill="${H}" opacity=".35"/><path d="M53 43 C50 30 53 17 60 13 C67 17 70 30 67 43 C63 40 57 40 53 43 Z" fill="${H}"/>`,
  },
  bun: {
    label: 'Dutt',
    back: (H) => `<circle cx="60" cy="21" r="9.5" fill="${H}"/>`,
    top: (H) => `<path d="${CAP_TOP}" fill="${H}"/>`,
  },
  ponytail: {
    label: 'Pferdeschwanz',
    back: (H) => `<path d="M80 34 C97 34 104 52 97 76 C95 83 87 81 89 74 C92 62 90 50 80 46 Z" fill="${H}"/>`,
    top: (H) => `<path d="${CAP_TOP}" fill="${H}"/>`,
  },
  bob: {
    label: 'Bob',
    back: (H) => `<path d="M30 64 C26 36 43 21 60 21 C77 21 94 36 90 64 L89 80 C83 85 76 82 76 76 L76 60 L44 60 L44 76 C44 82 37 85 31 80 Z" fill="${H}"/>`,
    top: (H) => `<path d="M35.5 53 C34 35 46 25.5 60 25.5 C74 25.5 86 35 84.5 53 C77 46.5 68 44.5 60 44.5 C52 44.5 43 46.5 35.5 53 Z" fill="${H}"/>`,
  },
  long: {
    label: 'Lang',
    back: (H) => `<path d="M29 66 C24 36 42 20 60 20 C78 20 96 36 91 66 L93 100 C86 105 78 101 77 94 L76 62 L44 62 L43 94 C42 101 34 105 27 100 Z" fill="${H}"/>`,
    top: (H) => `<path d="M35.5 56 C32 35 45 24.5 60 24.5 C75 24.5 88 35 84.5 56 C81 46 72 39 60 37 C48 39 39 46 35.5 56 Z" fill="${H}"/>`,
  },
  afro: {
    label: 'Afro',
    back: (H) => `<circle cx="60" cy="45" r="33" fill="${H}"/>`,
    top: (H) => `<path d="M36 53 C34 36 46 26 60 26 C74 26 86 36 84 53 C79 45 71 41 60 41 C49 41 41 45 36 53 Z" fill="${H}"/>`,
  },
};

// ------------------------------------------------------------------ Augenpartie (Augen und Brauen)
const INK = '#1d1d1f';
const stroke = (d, color, width) => `<path d="${d}" stroke="${color}" stroke-width="${width}" fill="none" stroke-linecap="round" stroke-linejoin="round"/>`;
const dot = (x, r = 2.7) => `<circle cx="${x}" cy="57" r="${r}" fill="${INK}"/>`;
const arc = (x) => stroke(`M${x - 4} 58.4 q4 -5.2 8 0`, INK, 2.4);
const BROWS = 'M45 50 q5 -3 10 0 M65 50 q5 -3 10 0';

export const EYES = {
  round: { label: 'Rund', draw: (B) => dot(50) + dot(70) + stroke(BROWS, B, 2.2) },
  big: {
    label: 'Groß',
    draw: (B) => [50, 70].map((x) => `<circle cx="${x}" cy="57" r="4.7" fill="#fff"/><circle cx="${x}" cy="57.3" r="2.7" fill="${INK}"/><circle cx="${x + 0.9}" cy="56.2" r=".9" fill="#fff"/>`).join('')
      + stroke('M45 48.6 q5 -3 10 0 M65 48.6 q5 -3 10 0', B, 2.2),
  },
  smile: { label: 'Lachend', draw: (B) => arc(50) + arc(70) + stroke('M45 49.6 q5 -2.6 10 0 M65 49.6 q5 -2.6 10 0', B, 2.2) },
  almond: {
    label: 'Mandelförmig',
    draw: (B) => [50, 70].map((x) => `<path d="M${x - 5.2} 57 q5.2 -4.8 10.4 0 q-5.2 4.8 -10.4 0 Z" fill="#fff"/><circle cx="${x}" cy="57" r="2.2" fill="${INK}"/>`).join('')
      + stroke('M45 50.4 l10 -1 M65 49.4 l10 1', B, 2.2),
  },
  relaxed: {
    label: 'Entspannt',
    draw: (B) => [50, 70].map((x) => `<path d="M${x - 3.1} 57 a3.1 3.1 0 0 0 6.2 0 Z" fill="${INK}"/>${stroke(`M${x - 4.2} 56.6 h8.4`, INK, 2)}`).join('')
      + stroke('M45 50.2 h10 M65 50.2 h10', B, 2.2),
  },
  wink: { label: 'Zwinkernd', draw: (B) => dot(50) + arc(70) + stroke('M45 50 q5 -3 10 0 M65 48.4 q5 -3 10 0', B, 2.2) },
  lashes: {
    label: 'Mit Wimpern',
    draw: (B) => dot(50, 2.9) + dot(70, 2.9)
      + stroke('M46.8 55 l-2.4 -2 M48.6 53.8 l-1 -2.6 M73.2 55 l2.4 -2 M71.4 53.8 l1 -2.6', INK, 1.3)
      + stroke('M45 49.4 q5 -3.6 10 -0.6 M65 48.8 q5 -3 10 0.6', B, 1.7),
  },
  focused: { label: 'Entschlossen', draw: (B) => dot(50) + dot(70) + stroke('M45 47.8 l10 3 M75 47.8 l-10 3', B, 2.6) },
};

// ------------------------------------------------------------------ Objekte
// hairAbove: Haare oberhalb dieser Höhe verschwinden unter der Kopfbedeckung. id: eindeutig je SVG (für Verläufe).
const DARK = '#22262b';
const GOLD = '#f2b417';
const GOLD_DARK = '#c98500';

export const ITEM_ART = {
  headband: {
    draw: () => `<path d="M35.6 47.5 C44 41.5 76 41.5 84.4 47.5 L84.6 53 C76 47 44 47 35.4 53 Z" fill="#e34948"/>${stroke('M36.4 50.2 C44.6 44.4 75.4 44.4 83.6 50.2', '#ffffff', 1.1)}`,
  },
  cap: {
    hairAbove: 45,
    draw: () => `<path d="M34.2 45 C32 27 45 19 60 19 C75 19 88 27 85.8 45 Z" fill="#2a78d6"/>`
      + `<path d="M60 19 C55.5 27 54.5 37 54.5 44" stroke="#1f5fae" stroke-width="1" fill="none" opacity=".7"/>`
      + `<path d="M34.2 45 C50 41.5 72 41.5 85.8 45 C97 45.5 104.5 48.6 107 53 C97 50 80 48 60 48 C50 48 41 48.6 34.2 49.8 Z" fill="#1f5fae"/>`
      + `<circle cx="60" cy="19.6" r="2.2" fill="#1f5fae"/>`,
  },
  beanie: {
    hairAbove: 44,
    draw: () => `<circle cx="60" cy="14.5" r="6" fill="#f4f3ef"/>`
      + `<path d="M33.5 44 C31 25 45 17.5 60 17.5 C75 17.5 89 25 86.5 44 Z" fill="#1baf7a"/>`
      + `<rect x="30.5" y="36.5" width="59" height="10" rx="4" fill="#128a5f"/>`
      + `<path d="M40 38 v7 M50 37.5 v8 M60 37.5 v8 M70 37.5 v8 M80 38 v7" stroke="#0d6d4b" stroke-width="1.2" opacity=".7"/>`,
  },
  chef: {
    hairAbove: 43,
    draw: () => `<g fill="#fbfaf7" stroke="#cfcdc5" stroke-width="1"><circle cx="46.5" cy="22" r="10"/><circle cx="73.5" cy="22" r="10"/><circle cx="60" cy="17" r="11.5"/><rect x="41" y="26.5" width="38" height="17" rx="2.5"/></g>`
      + `<rect x="42" y="20" width="36" height="12" fill="#fbfaf7"/>`
      + `<path d="M50 30 v10 M60 30 v10 M70 30 v10" stroke="#cfcdc5" stroke-width="1"/>`,
  },
  headphones: {
    draw: () => `<path d="M33 57 C31 17 89 17 87 57" stroke="${DARK}" stroke-width="4.5" fill="none" stroke-linecap="round"/>`
      + `<rect x="27" y="48.5" width="11" height="21" rx="5.5" fill="${DARK}"/><rect x="82" y="48.5" width="11" height="21" rx="5.5" fill="${DARK}"/>`
      + `<rect x="29.4" y="54" width="2.6" height="10" rx="1.3" fill="#2a78d6"/><rect x="88" y="54" width="2.6" height="10" rx="1.3" fill="#2a78d6"/>`,
  },
  crown: {
    draw: () => `<path d="M40 41 L37.5 22 L49 31.5 L60 15.5 L71 31.5 L82.5 22 L80 41 Z" fill="${GOLD}" stroke="${GOLD_DARK}" stroke-width="1.2" stroke-linejoin="round"/>`
      + `<rect x="40" y="36.2" width="40" height="5.6" rx="1.5" fill="${GOLD_DARK}"/>`
      + `<circle cx="49" cy="39" r="1.6" fill="#2a78d6"/><circle cx="60" cy="39" r="1.8" fill="#e34948"/><circle cx="71" cy="39" r="1.6" fill="#1baf7a"/>`
      + `<circle cx="37.5" cy="22" r="2" fill="${GOLD}"/><circle cx="60" cy="15.5" r="2.2" fill="${GOLD}"/><circle cx="82.5" cy="22" r="2" fill="${GOLD}"/>`,
  },
  glasses_round: {
    draw: () => `<g fill="#ffffff" fill-opacity=".18" stroke="${DARK}" stroke-width="2"><circle cx="50" cy="57" r="7.6"/><circle cx="70" cy="57" r="7.6"/></g>`
      + stroke('M57.6 56 q2.4 -1.6 4.8 0 M42.4 55.4 L36.5 53.6 M77.6 55.4 L83.5 53.6', DARK, 2),
  },
  sunglasses_fast: {
    draw: (id) => `<defs><linearGradient id="${id}-fast" x1="0" y1="0" x2="1" y2="1"><stop offset="0" stop-color="#ffd23f"/><stop offset=".45" stop-color="#ff6b35"/><stop offset=".75" stop-color="#d62f8b"/><stop offset="1" stop-color="#5b3fd6"/></linearGradient></defs>`
      + `<path d="M37.5 52.5 C45 49.3 75 49.3 82.5 52.5 C84 58.5 80 64 73 64 C67 64 63.5 60.5 60 59 C56.5 60.5 53 64 47 64 C40 64 36 58.5 37.5 52.5 Z" fill="url(#${id}-fast)"/>`
      + `<path d="M42 54.6 C48 52.8 56 52.5 62 52.8" stroke="#ffffff" stroke-width="1.6" opacity=".75" fill="none" stroke-linecap="round"/>`
      + stroke('M37.5 52.5 C45 49.3 75 49.3 82.5 52.5', DARK, 2.4)
      + stroke('M37.5 52.8 L34 54 M82.5 52.8 L86 54', DARK, 3),
  },
  aviator: {
    draw: () => `<g fill="#2e3a34" fill-opacity=".9" stroke="#c9a227" stroke-width="1.6" stroke-linejoin="round"><path d="M42 52.5 h15.5 c1.2 8.5 -2.2 13 -7.6 13 s-9 -4.5 -7.9 -13 Z"/><path d="M62.5 52.5 h15.5 c1.1 8.5 -2.5 13 -7.9 13 s-8.8 -4.5 -7.6 -13 Z"/></g>`
      + stroke('M57.5 53 h5 M57.5 56.2 q2.5 -1.4 5 0 M42 53 L36 53.6 M78 53 L84 53.6', '#c9a227', 1.5)
      + `<path d="M45 55.5 l4 -1.4 M65.5 55.5 l4 -1.4" stroke="#ffffff" stroke-width="1.2" opacity=".4" stroke-linecap="round"/>`,
  },
  towel: {
    draw: () => `<path d="M41 86 C47 80 54 84 60 88 C66 84 73 80 79 86 L84.5 111 L74 113.5 L71.5 97 C67 100.5 53 100.5 48.5 97 L46 113.5 L35.5 111 Z" fill="#f6f5f1" stroke="#cfcdc5" stroke-width="1" stroke-linejoin="round"/>`
      + `<path d="M37 106 l10 2.3 M73 108.3 l10 -2.3" stroke="#2a78d6" stroke-width="2.2"/>`,
  },
  medal: {
    draw: () => stroke('M49 89 L60 105 L71 89', '#e34948', 5) + stroke('M49 89 L60 105 L71 89', '#ffffff', 1.1)
      + `<circle cx="60" cy="108" r="7.5" fill="${GOLD}" stroke="${GOLD_DARK}" stroke-width="1.4"/>`
      + `<path d="M60 103.6 l1.3 2.8 3.1 .4 -2.3 2.1 .6 3 -2.7 -1.5 -2.7 1.5 .6 -3 -2.3 -2.1 3.1 -.4 Z" fill="#fff6d6"/>`,
  },
  chain: {
    draw: () => `<path d="M46 89.5 C49 106.5 71 106.5 74 89.5" stroke="${GOLD}" stroke-width="2.8" fill="none" stroke-linecap="round" stroke-dasharray=".1 3.7"/>`
      + `<circle cx="60" cy="103.6" r="3.2" fill="${GOLD}" stroke="${GOLD_DARK}" stroke-width=".9"/>`,
  },
};

export const ITEM_SLOTS = { headwear: 'Kopf', eyewear: 'Brille', extra: 'Accessoire' };

export const DEFAULT_AVATAR = {
  mode: 'initials', skin: 's2', hair: 'short', hairColor: 'brown', eyes: 'round', background: 'sand',
  items: { headwear: null, eyewear: null, extra: null }, photo: null,
};

const known = (table, key, fallback) => (Object.hasOwn(table, key) ? key : fallback);

/** Vollständige Einstellungen mit bekannten Schlüsseln (alles andere fällt auf den Standard zurück). */
export function normalizeAvatar(avatar) {
  const a = avatar ?? {};
  const items = {};
  for (const slot of Object.keys(ITEM_SLOTS)) {
    const id = a.items?.[slot];
    items[slot] = typeof id === 'string' && Object.hasOwn(ITEM_ART, id) ? id : null;
  }
  const photo = typeof a.photo === 'string' && a.photo ? a.photo : null;
  let mode = known(AVATAR_MODES, a.mode, DEFAULT_AVATAR.mode);
  if (mode === 'photo' && !photo) mode = 'initials';
  return {
    mode,
    skin: known(SKIN_TONES, a.skin, DEFAULT_AVATAR.skin),
    hair: known(HAIR_STYLES, a.hair, DEFAULT_AVATAR.hair),
    hairColor: known(HAIR_COLORS, a.hairColor, DEFAULT_AVATAR.hairColor),
    eyes: known(EYES, a.eyes, DEFAULT_AVATAR.eyes),
    background: known(BACKGROUNDS, a.background, DEFAULT_AVATAR.background),
    items,
    photo,
  };
}

/** Bildausschnitte für Vorschaubilder im Editor. */
export const VIEW = { full: '0 0 120 120', head: '12 4 96 96', face: '34 40 52 32' };

let svgCount = 0;

/**
 * Der gezeichnete Avatar als SVG-Markup.
 * @param view Ausschnitt (VIEW.full, VIEW.head für Frisuren, VIEW.face für die Augenpartie)
 */
export function avatarSvg(avatar, { view = VIEW.full } = {}) {
  const a = normalizeAvatar(avatar);
  const id = `av${svgCount += 1}`;
  const skin = SKIN_TONES[a.skin];
  const hair = HAIR_COLORS[a.hairColor];
  const bg = BACKGROUNDS[a.background];
  const style = HAIR_STYLES[a.hair];
  const art = (slot) => (a.items[slot] ? ITEM_ART[a.items[slot]] : null);
  const headwear = art('headwear');

  // Unter Cap, Mütze und Kochmütze verschwinden die Haare oberhalb des Rands
  const hairAbove = headwear?.hairAbove;
  const clip = hairAbove ? `<defs><clipPath id="${id}-hair"><rect x="0" y="${hairAbove}" width="120" height="${120 - hairAbove}"/></clipPath></defs>` : '';
  const hairGroup = (markup) => (markup && hairAbove ? `<g clip-path="url(#${id}-hair)">${markup}</g>` : markup ?? '');

  const parts = [
    clip,
    `<rect width="120" height="120" fill="${bg.color}"/>`,
    hairGroup(style.back?.(hair.color)),
    `<path d="M18 120 C18 99 37 90 60 90 C83 90 102 99 102 120 Z" fill="${bg.shirt}"/>`,
    `<path d="M50 74 h20 v16 a10 10 0 0 1 -20 0 Z" fill="${skin.shade}"/>`,
    art('extra')?.draw(id) ?? '',
    `<circle cx="36" cy="59" r="5" fill="${skin.shade}"/><circle cx="84" cy="59" r="5" fill="${skin.shade}"/>`,
    `<ellipse cx="60" cy="56" rx="24" ry="27" fill="${skin.color}"/>`,
    '<circle cx="44.5" cy="66.5" r="4.2" fill="#ff7b6b" opacity=".16"/><circle cx="75.5" cy="66.5" r="4.2" fill="#ff7b6b" opacity=".16"/>',
    EYES[a.eyes].draw(hair.brow),
    stroke('M60 60.5 q-2.4 4.8 .6 6.2', skin.line, 1.6),
    stroke('M53 70.5 q7 6 14 0', skin.line, 2.2),
    hairGroup(style.top?.(hair.color)),
    art('eyewear')?.draw(id) ?? '',
    headwear?.draw(id) ?? '',
  ];
  return raw(`<svg class="avatar-svg" viewBox="${view}" aria-hidden="true" focusable="false">${parts.join('')}</svg>`);
}

/** Adresse des hochgeladenen Fotos; die Version ändert sich mit jedem neuen Foto. */
export const photoUrl = (version) => `${apiUrl('/avatar/photo')}?v=${encodeURIComponent(version)}`;

/**
 * Profilbild eines Nutzers (Foto, Avatar oder Anfangsbuchstaben) in einer festen Größe.
 * @param size xs (20 px) · sm (30 px) · md (40 px) · lg (56 px) · xl (128 px)
 * @param label Text für Screenreader; ohne Angabe ist das Bild rein dekorativ
 */
export function avatarView(user, { size = 'sm', label } = {}) {
  const a = normalizeAvatar(user?.avatar);
  const a11y = label ? html`role="img" aria-label="${label}"` : html`aria-hidden="true"`;
  if (a.mode === 'photo') {
    return html`<span class="avatar avatar-${size}" ${a11y}><img src="${photoUrl(a.photo)}" alt="" decoding="async"></span>`;
  }
  if (a.mode === 'avatar') return html`<span class="avatar avatar-${size}" ${a11y}>${avatarSvg(a)}</span>`;
  const bg = BACKGROUNDS[a.background];
  return html`<span class="avatar avatar-${size} avatar-initials" style="background:${bg.color};color:${bg.shirt}" ${a11y}>${initials(user?.profile?.name ?? '')}</span>`;
}
