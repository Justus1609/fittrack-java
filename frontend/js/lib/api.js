/**
 * Zugriff auf die REST-API des Backends.
 * Die Anmeldung läuft über ein HttpOnly-Cookie, das der Browser automatisch mitschickt.
 *
 * Alle Adressen sind relativ zur Seite ("api/..." statt "/api/..."), weil die App im Tomcat
 * unter einem Context-Path läuft (z. B. http://localhost:8080/fittrack-java/).
 */

/** Adresse eines API-Endpunkts relativ zur aktuellen Seite, z. B. apiUrl('/auth/me') → "api/auth/me". */
export const apiUrl = (path) => `api${path}`;

export class ApiError extends Error {
  constructor(status, message, details) {
    super(message);
    this.status = status;
    this.details = details;
  }
}

let unauthorizedHandler = () => {};
export function onUnauthorized(handler) {
  unauthorizedHandler = handler;
}

/** Wird nach jeder erfolgreichen ändernden Anfrage aufgerufen (z. B. um Serien neu zu laden). */
let mutationHandler = () => {};
export function onMutation(handler) {
  mutationHandler = handler;
}

export async function api(path, { method = 'GET', body, signal } = {}) {
  let response;
  try {
    response = await fetch(apiUrl(path), {
      method,
      credentials: 'same-origin',
      headers: body !== undefined ? { 'Content-Type': 'application/json' } : {},
      body: body !== undefined ? JSON.stringify(body) : undefined,
      signal,
    });
  } catch (err) {
    if (err.name === 'AbortError') throw err;
    throw new ApiError(0, 'Der Server ist nicht erreichbar. Läuft Tomcat mit FitTrack?');
  }

  const isJson = (response.headers.get('content-type') ?? '').includes('application/json');
  const data = isJson ? await response.json() : null;

  if (!response.ok) {
    if (response.status === 401 && !path.startsWith('/auth/')) unauthorizedHandler();
    throw new ApiError(response.status, data?.error ?? `Fehler ${response.status}`, data?.details);
  }
  if (method !== 'GET') mutationHandler(path, method);
  return data;
}

export const get = (path, options) => api(path, options);
export const post = (path, body = {}) => api(path, { method: 'POST', body });
export const put = (path, body = {}) => api(path, { method: 'PUT', body });
export const patch = (path, body = {}) => api(path, { method: 'PATCH', body });
export const del = (path) => api(path, { method: 'DELETE' });

/**
 * POST mit Streaming-Antwort (NDJSON: eine JSON-Zeile pro Ereignis), z. B. für KI-Funktionen.
 * onEvent bekommt jedes Ereignis; ein { type: 'error' }-Ereignis wird als ApiError geworfen.
 * @returns das letzte Ereignis
 */
export async function streamPost(path, body, onEvent, { signal } = {}) {
  let response;
  try {
    response = await fetch(apiUrl(path), {
      method: 'POST',
      credentials: 'same-origin',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(body),
      signal,
    });
  } catch (err) {
    if (err.name === 'AbortError') throw err;
    throw new ApiError(0, 'Der Server ist nicht erreichbar. Läuft Tomcat mit FitTrack?');
  }

  const type = response.headers.get('content-type') ?? '';
  if (!response.ok || !type.includes('ndjson')) {
    const data = type.includes('application/json') ? await response.json() : null;
    if (response.status === 401) unauthorizedHandler();
    throw new ApiError(response.status, data?.error ?? `Fehler ${response.status}`, data?.details);
  }

  const reader = response.body.pipeThrough(new TextDecoderStream()).getReader();
  let buffer = '';
  let last = null;
  const handle = (line) => {
    if (!line.trim()) return;
    const event = JSON.parse(line);
    if (event.type === 'error') throw new ApiError(event.status ?? 500, event.message, event.details);
    onEvent?.(event);
    last = event;
  };
  for (;;) {
    const { done, value } = await reader.read();
    if (done) break;
    buffer += value;
    const lines = buffer.split('\n');
    buffer = lines.pop();
    lines.forEach(handle);
  }
  handle(buffer);
  return last;
}

/** Baut Query-Strings ohne leere Werte. */
export function query(params) {
  const q = new URLSearchParams();
  for (const [k, v] of Object.entries(params)) if (v != null && v !== '') q.set(k, v);
  const s = q.toString();
  return s ? `?${s}` : '';
}
