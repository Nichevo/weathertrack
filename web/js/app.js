// WeatherTrack web page: reads the phone's "Sync to web" files from your Dropbox and draws them here.
// Nothing is sent anywhere else: the page code comes from the host, the data only from Dropbox.
import * as dbx from './dropbox.js';
import { getNow, getManifest, refreshAll, clearCache, NotFound } from './store.js';
import { esc, ago } from './format.js';

const PAGES = {
  today: () => import('./pages/today.js'),
  places: () => import('./pages/places.js'),
  history: () => import('./pages/history.js'),
  check: () => import('./pages/check.js'),
  sources: () => import('./pages/sources.js'),
  climate: () => import('./pages/climate.js'),
  data: () => import('./pages/data.js'),
};

const main = document.getElementById('main');
const nav = document.getElementById('nav');
const topRight = document.getElementById('topRight');
const foot = document.getElementById('foot');
let renderSeq = 0;

/** The place shown on single-place pages: the one picked here, else the phone's selected place. */
export function placeId(now) {
  const saved = Number(localStorage.getItem('wt.place'));
  if (now.places.some((p) => p.id === saved)) return saved;
  return now.places.some((p) => p.id === now.selectedPlaceId) ? now.selectedPlaceId : now.places[0]?.id;
}

export function setPlace(id) {
  localStorage.setItem('wt.place', String(id));
  route();
}

/** A place picker for page headers. */
export function placePicker(now, current) {
  const opts = [...now.places].sort((a, b) => a.sortOrder - b.sortOrder)
    .map((p) => `<option value="${p.id}" ${p.id === current ? 'selected' : ''}>${esc(p.name)}${p.isDevice ? ' (phone location)' : ''}</option>`).join('');
  return `<select data-place-picker aria-label="Place">${opts}</select>`;
}

document.addEventListener('change', (e) => {
  if (e.target.matches?.('[data-place-picker]')) setPlace(Number(e.target.value));
});

function signInPage(error) {
  nav.hidden = true;
  topRight.innerHTML = '';
  main.innerHTML = `
    <div class="card signin">
      <h1>Sign in with Dropbox</h1>
      <p>This page shows the weather data your phone puts in Dropbox (Settings › Sync to web in the app).
      It reads it straight from Dropbox in this browser; nothing passes through any other server.</p>
      ${error ? `<p class="err">${esc(error)}</p>` : ''}
      <ol class="small">
        <li>Use the same Dropbox app key as the phone (Dropbox App Console › your app › App key).</li>
        <li>That app needs <code>${esc(location.origin + location.pathname)}</code> under OAuth 2 › Redirect URIs.</li>
      </ol>
      <form id="signin" class="row">
        <input id="key" placeholder="Dropbox app key" value="${esc(dbx.appKey())}" autocomplete="off" spellcheck="false" size="24" required>
        <button class="primary" type="submit">Sign in with Dropbox</button>
      </form>
      <p class="small muted">The key and sign-in are kept in this browser only. Use Sign out on a shared computer.</p>
    </div>`;
  document.getElementById('signin').addEventListener('submit', (e) => {
    e.preventDefault();
    const key = document.getElementById('key').value.trim();
    if (key) dbx.startSignIn(key);
  });
}

function header(now, manifest) {
  const nowAt = now?.generatedAt;
  const dataAt = manifest?.generatedAt;
  topRight.innerHTML = `
    <span title="When the phone last sent today's summary and the data files">Phone: ${ago(nowAt)}${dataAt ? ` · data ${ago(dataAt)}` : ''}</span>
    <button id="refresh" title="Fetch the latest from Dropbox">Refresh</button>`;
  document.getElementById('refresh').onclick = () => { refreshAll(); route(); };
  foot.innerHTML = `
    Data from your phone via your Dropbox. Weather: Open-Meteo and the sources named on each page; radar: RainViewer; map © OpenStreetMap contributors.
    <br><button id="signout">Sign out</button> <button id="clear">Clear this browser's copy</button>`;
  document.getElementById('signout').onclick = async () => { dbx.signOut(); await clearCache(); location.reload(); };
  document.getElementById('clear').onclick = async () => { await clearCache(); refreshAll(); route(); };
}

async function route() {
  const seq = ++renderSeq;
  if (!dbx.signedIn()) return signInPage();
  nav.hidden = false;
  const name = (location.hash.slice(1).split('?')[0] || 'today');
  const key = PAGES[name] ? name : 'today';
  for (const a of nav.querySelectorAll('a')) a.classList.toggle('on', a.getAttribute('href') === '#' + key);
  main.innerHTML = '<p class="muted">Loading…</p>';
  try {
    const [now, manifest] = await Promise.all([getNow(), getManifest().catch(() => null)]);
    if (seq !== renderSeq) return;
    header(now, manifest);
    if (!now.places?.length) { main.innerHTML = '<div class="card">No places in the phone\'s data yet.</div>'; return; }
    const page = await PAGES[key]();
    if (seq !== renderSeq) return;
    const id = placeId(now);
    await page.render(main, { now, manifest, placeId: id, place: now.places.find((p) => p.id === id), isCurrent: () => seq === renderSeq });
  } catch (e) {
    if (seq !== renderSeq) return;
    console.error(e);
    if (!dbx.signedIn()) return signInPage(e.message);
    main.innerHTML = e instanceof NotFound
      ? `<div class="card"><h2>Nothing from the phone yet</h2><p>Turn on <b>Settings › Sync to web</b> in the WeatherTrack app (Dropbox must be connected), then tap <b>Sync now</b>. This page reads <code>${esc(dbx.ROOT)}/${esc(e.message)}</code> in the app's Dropbox folder.</p></div>`
      : `<div class="card"><h2>Couldn't load</h2><p class="err">${esc(e.message)}</p><p class="small muted">If you're on a work network, check that dropbox.com opens.</p></div>`;
  }
}

/** Shows an error inside one card without breaking the rest of the page. */
export function cardError(el, e) {
  console.error(e);
  el.innerHTML = e instanceof NotFound
    ? '<p class="muted small">Not in Dropbox yet: the phone sends this with its daily data sync (Settings › Sync to web › Sync now).</p>'
    : `<p class="err small">${esc(e.message || e)}</p>`;
}

window.addEventListener('hashchange', route);
(async () => {
  const err = await dbx.finishSignIn().catch((e) => e.message);
  if (err) return signInPage(err);
  route();
})();
