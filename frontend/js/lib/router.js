/**
 * Minimaler Hash-Router: #/training/plan/12 → Seite „Plan“ mit params.id = "12".
 * Hash-Routing braucht keine Server-Konfiguration und funktioniert lokal überall.
 */
const routes = [];
let beforeEach = () => true;
let currentCleanup = null;
let renderToken = 0;

export function route(pattern, handler, options = {}) {
  const regex = new RegExp(`^${pattern.replace(/:(\w+)/g, '(?<$1>[^/]+)')}$`);
  routes.push({ regex, handler, options });
}

export function setGuard(fn) {
  beforeEach = fn;
}

export function currentPath() {
  return window.location.hash.slice(1) || '/';
}

export function navigate(path, { replace = false } = {}) {
  const target = `#${path}`;
  if (window.location.hash === target) {
    resolve();
  } else if (replace) {
    window.history.replaceState(null, '', target);
    resolve();
  } else {
    window.location.hash = target;
  }
}

/** Aktualisiert nur den Query-Teil, ohne die Seite neu aufzubauen. */
export function setQuery(params) {
  const [path] = currentPath().split('?');
  const q = new URLSearchParams(params).toString();
  window.history.replaceState(null, '', `#${path}${q ? `?${q}` : ''}`);
}

export async function resolve() {
  const [path, queryString = ''] = currentPath().split('?');
  const match = routes.find((r) => r.regex.test(path));
  if (!match) {
    navigate('/dashboard', { replace: true });
    return;
  }
  if (!beforeEach(match.options, path)) return;

  const token = ++renderToken;
  if (typeof currentCleanup === 'function') currentCleanup();
  currentCleanup = null;

  const params = path.match(match.regex).groups ?? {};
  const result = await match.handler({ params, query: new URLSearchParams(queryString), path });
  // Wurde inzwischen schon wieder navigiert, sofort aufräumen
  if (token !== renderToken) {
    if (typeof result === 'function') result();
    return;
  }
  currentCleanup = result;
}

export function startRouter() {
  window.addEventListener('hashchange', resolve);
  resolve();
}
