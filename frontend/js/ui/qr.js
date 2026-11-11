/** QR-Code als SVG für die Zwei-Faktor-Einrichtung (F18). Erzeugt im Browser, das Geheimnis verlässt die Seite nicht. */
import { qrcode } from 'qrcode-generator';
import { raw } from '../lib/dom.js';

export function qrSvg(text, { size = 200, label = 'QR-Code' } = {}) {
  const qr = qrcode(0, 'M');
  qr.addData(text);
  qr.make();
  const n = qr.getModuleCount();
  const margin = 4;
  const total = n + margin * 2;
  let path = '';
  for (let r = 0; r < n; r += 1) {
    for (let c = 0; c < n; c += 1) if (qr.isDark(r, c)) path += `M${c + margin},${r + margin}h1v1h-1z`;
  }
  // Nur fest erzeugtes Markup (Pfad aus Zahlen) – Text des Nutzers wird nicht eingefügt
  return raw(`<svg class="qr" viewBox="0 0 ${total} ${total}" width="${size}" height="${size}" role="img" aria-label="${label.replace(/[<>"&]/g, '')}" shape-rendering="crispEdges"><rect width="100%" height="100%" fill="#fff"/><path d="${path}" fill="#000"/></svg>`);
}
