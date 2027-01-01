// Formatting in the place's own time zone.
export const esc = (s) => String(s ?? '').replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' })[c]);
export const temp = (v) => (v == null || Number.isNaN(v) ? '–' : `${Math.round(v)}°`);
export const temp1 = (v) => (v == null || Number.isNaN(v) ? '–' : `${v.toFixed(1)}°`);
export const pct = (v) => (v == null || Number.isNaN(v) ? '–' : `${Math.round(v)}%`);
export const mm = (v) => (v == null ? '–' : v < 0.05 ? '0 mm' : v < 1 ? `${v.toFixed(1)} mm` : `${Math.round(v)} mm`);
export const kmh = (v) => (v == null ? '–' : `${Math.round(v)} km/h`);
export const num = (v, d = 1) => (v == null || Number.isNaN(v) ? '–' : Number(v).toFixed(d));

const fmts = new Map();
function fmt(zone, opts) {
  const k = zone + JSON.stringify(opts);
  if (!fmts.has(k)) {
    try { fmts.set(k, new Intl.DateTimeFormat('en-NZ', { timeZone: zone, ...opts })); }
    catch { fmts.set(k, new Intl.DateTimeFormat('en-NZ', opts)); }
  }
  return fmts.get(k);
}
/** Epoch seconds to "3:15 pm" at the place. */
export const time = (t, zone) => (t == null ? '–' : fmt(zone, { hour: 'numeric', minute: '2-digit' }).format(t * 1000).replace(' ', ' '));
export const hour = (t, zone) => (t == null ? '–' : fmt(zone, { hour: 'numeric' }).format(t * 1000));
export const dayTime = (t, zone) => (t == null ? '–' : fmt(zone, { weekday: 'short', hour: 'numeric', minute: '2-digit' }).format(t * 1000));
export const weekday = (t, zone) => fmt(zone, { weekday: 'short', day: 'numeric', month: 'short' }).format(t * 1000);
/** yyyy-mm-dd to "Wed 10 Dec". */
export function dateLabel(iso, opts = { weekday: 'short', day: 'numeric', month: 'short' }) {
  const [y, m, d] = iso.split('-').map(Number);
  return new Intl.DateTimeFormat('en-NZ', { timeZone: 'UTC', ...opts }).format(Date.UTC(y, m - 1, d || 1));
}
/** The hour under way at a place, or the next one stored. */
export const hourNow = (p, nowS = Date.now() / 1000) => (p.hourly || []).find((h) => h.t + 3600 > nowS);
/** Today's date (yyyy-mm-dd) at the place. */
export function today(zone) {
  const p = Object.fromEntries(fmt(zone, { year: 'numeric', month: '2-digit', day: '2-digit' }).formatToParts(Date.now()).map((x) => [x.type, x.value]));
  return `${p.year}-${p.month}-${p.day}`;
}
export function ago(ms) {
  if (!ms) return 'never';
  const m = Math.round((Date.now() - ms) / 60000);
  if (m < 1) return 'just now';
  if (m < 60) return `${m} min ago`;
  const h = Math.round(m / 60);
  if (h < 36) return `${h} h ago`;
  return `${Math.round(h / 24)} days ago`;
}
export const cssVar = (name) => getComputedStyle(document.documentElement).getPropertyValue(`--${name}`).trim();
