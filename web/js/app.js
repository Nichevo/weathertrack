// WeatherTrack web page: reads the phone's "Sync to web" files from your Dropbox and draws them here.
// Nothing is sent anywhere else: the page code comes from the host, the data only from Dropbox.
import * as dbx from './dropbox.js';
import { getNow, getManifest, refreshAll, clearCache, NotFound } from './store.js';
import { esc, ago } from './format.js';
import * as desktop from './desktop.js';

const PAGES = {
  today: () => import('./pages/today.js'),
  places: () => import('./pages/places.js'),
  history: () => import('./pages/history.js'),
  check: () => import('./pages/check.js'),
  sources: () => import('./pages/sources.js'),
  climate: () => import('./pages/climate.js'),
  data: () => import('./pages/data.js'),
  ...(desktop.inApp && { settings: () => import('./pages/settings.js') }),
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

/** Safari on an iPad or iPhone, as a tab rather than a home-screen app. */
function safariTab() {
  const ios = /iPad|iPhone/.test(navigator.userAgent) || (navigator.platform === 'MacIntel' && navigator.maxTouchPoints > 1);
  return ios && !navigator.standalone && !matchMedia('(display-mode: standalone)').matches;
}

const HOME_SCREEN_TIP = `On an iPad, use Share › <b>Add to Home Screen</b> and sign in from that icon. In a Safari tab the
  sign-in can be forgotten if you don't open this page for about a week; from the icon it stays.`;

function signInPage(error) {
  nav.hidden = true;
  topRight.innerHTML = '';
  foot.innerHTML = '';
  if (desktop.inApp) return appSignInPage(error);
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
      <details ${dbx.waitingForCode() ? 'open' : ''}>
        <summary class="small">Trouble signing in? Use a code instead</summary>
        <p class="small">Dropbox shows a code to copy, and no redirect address is needed.</p>
        <p class="row"><button id="getCode" type="button">1. Get a link to Dropbox</button> <span id="codeLink"></span></p>
        <form id="codeForm" class="row">
          <input id="code" placeholder="Code from Dropbox" autocomplete="off" spellcheck="false" size="24" required>
          <button type="submit">3. Finish</button>
        </form>
        <p id="codeError" class="err small"></p>
      </details>
      ${safariTab() ? `<p class="small">${HOME_SCREEN_TIP}</p>` : ''}
      <p class="small muted">The key and sign-in are kept in this browser only, until you sign out. Use Sign out on a shared computer.</p>
    </div>`;
  document.getElementById('signin').addEventListener('submit', (e) => {
    e.preventDefault();
    const key = document.getElementById('key').value.trim();
    if (key) dbx.startSignIn(key);
  });
  bindCodeSignIn();
}

/** The Windows app: Dropbox opens in the normal browser and can't come back here, so it's always a code. */
function appSignInPage(error) {
  main.innerHTML = `
    <div class="card signin">
      <h1>Sign in with Dropbox</h1>
      <p>This app shows the weather data your phone puts in Dropbox (Settings › Sync to web on the phone).
      It reads it straight from Dropbox; nothing passes through any other server.</p>
      ${error ? `<p class="err">${esc(error)}</p>` : ''}
      <p class="small">Use the same Dropbox app key as the phone (Dropbox App Console › your app › App key).</p>
      <p class="row"><input id="key" placeholder="Dropbox app key" value="${esc(dbx.appKey())}" autocomplete="off" spellcheck="false" size="24" required>
        <button class="primary" id="getCode" type="button">1. Get a link to Dropbox</button></p>
      <p id="codeLink"></p>
      <form id="codeForm" class="row">
        <input id="code" placeholder="Code from Dropbox" autocomplete="off" spellcheck="false" size="24" required>
        <button type="submit">3. Finish</button>
      </form>
      <p id="codeError" class="err small"></p>
      <p class="small muted">You only do this once. The key and sign-in are kept in this app on this PC, until you sign out.</p>
      <p class="small"><a href="#settings">Settings and updates</a></p>
    </div>`;
  bindCodeSignIn();
}

function bindCodeSignIn() {
  // A real link, not a pop-up, so it opens on an iPad too.
  document.getElementById('getCode').addEventListener('click', async () => {
    const input = document.getElementById('key');
    if (!input.reportValidity()) return;
    const url = await dbx.codeSignInUrl(input.value.trim());
    document.getElementById('codeLink').innerHTML = `<a href="${esc(url)}" target="_blank" rel="noopener">2. Open Dropbox and copy the code</a>`;
  });
  document.getElementById('codeForm').addEventListener('submit', async (e) => {
    e.preventDefault();
    const err = await dbx.finishWithCode(document.getElementById('code').value);
    if (err) document.getElementById('codeError').textContent = err;
    else route();
  });
}

function header(now, manifest) {
  const nowAt = now?.generatedAt;
  const dataAt = manifest?.generatedAt;
  topRight.innerHTML = `
    <span title="When the phone last sent today's summary and the data files, and when the PC last sent its record">Phone: ${ago(nowAt)}${dataAt ? ` · data ${ago(dataAt)}` : ''}${manifest?.pcAt ? ` · PC ${ago(manifest.pcAt)}` : ''}</span>
    <button id="refresh" title="Fetch the latest from Dropbox">Refresh</button>`;
  document.getElementById('refresh').onclick = () => { refreshAll(); route(); };
  foot.innerHTML = `
    Data from your phone via your Dropbox. Weather: Open-Meteo and the sources named on each page; radar: RainViewer; map © OpenStreetMap contributors.
    ${safariTab() ? `<br>${HOME_SCREEN_TIP}` : ''}
    <br><button id="signout">Sign out</button> <button id="clear">Clear this browser's copy</button>`;
  document.getElementById('signout').onclick = signOut;
  document.getElementById('clear').onclick = async () => { await clearCache(); refreshAll(); route(); };
}

async function signOut() {
  desktop.shareSignIn(null);
  await dbx.signOut();
  await clearCache();
  location.reload();
}

let shownAt = 0; // generatedAt of the now.json on screen
let checkedAt = 0;
let listAt = 0; // when the lists of data files were last fetched

/**
 * Keeps a page that stays open up to date: every few minutes while it shows, and when its tab or window
 * comes back. Fetches the phone's latest and redraws if there is something newer.
 */
async function keepCurrent() {
  if (document.visibilityState !== 'visible' || !checkedAt || !dbx.signedIn() || Date.now() - checkedAt < 5 * 60_000) return;
  checkedAt = Date.now();
  try {
    const now = await getNow(true);
    const newer = now.generatedAt !== shownAt;
    // The lists of data files change less often: the phone's once a day, a recording PC's every hour.
    const lists = Date.now() - listAt >= 60 * 60_000;
    if (lists) listAt = Date.now();
    const manifest = await getManifest(lists).catch(() => null);
    if (!dbx.signedIn() || document.querySelector('.signin')) return;
    // Only pages made from now.json are redrawn, so a query or chart you're in the middle of stays put.
    if (newer && ['', 'today', 'places'].includes(location.hash.slice(1).split('?')[0])) {
      const y = window.scrollY;
      await route();
      window.scrollTo(0, y); // stay where the reader was
    }
    // Elsewhere, and when nothing is newer, only the "Phone: 20 min ago" line, which would otherwise stand still.
    else if (nav.hidden === false && location.hash !== '#settings') header(now, manifest);
  } catch (e) {
    if (!dbx.signedIn()) signInPage(e.message);
    else console.warn('Update check failed', e);
  }
}

async function route() {
  const seq = ++renderSeq;
  desktop.shareSignIn(dbx.credentials());
  // Settings needs nothing from Dropbox, so updating works even when signed out or when Dropbox doesn't answer.
  if (desktop.inApp && location.hash === '#settings') return showSettings(seq);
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
    shownAt = now.generatedAt;
    checkedAt = Date.now();
    listAt ||= checkedAt;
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
      : `<div class="card"><h2>Couldn't load</h2><p class="err">${esc(e.message)}</p><p class="small muted">If you're on a work network, check that dropbox.com opens.</p>
        <p class="row"><button id="retry">Try again</button> <button id="errSignOut">Sign out</button></p></div>`;
    const retry = document.getElementById('retry');
    if (retry) retry.onclick = () => { refreshAll(); route(); };
    const out = document.getElementById('errSignOut');
    if (out) out.onclick = signOut;
  }
}

async function showSettings(seq) {
  nav.hidden = !dbx.signedIn();
  for (const a of nav.querySelectorAll('a')) a.classList.toggle('on', a.getAttribute('href') === '#settings');
  const page = await PAGES.settings();
  if (seq !== renderSeq) return;
  page.render(main, { isCurrent: () => seq === renderSeq });
  if (nav.hidden) main.insertAdjacentHTML('beforeend', '<p><a href="#today">Back to signing in</a></p>');
}

/** Shows an error inside one card without breaking the rest of the page. */
export function cardError(el, e) {
  console.error(e);
  el.innerHTML = e instanceof NotFound
    ? '<p class="muted small">Not in Dropbox yet: the phone sends this with its daily data sync (Settings › Sync to web › Sync now).</p>'
    : `<p class="err small">${esc(e.message || e)}</p>`;
}

window.addEventListener('hashchange', route);
document.addEventListener('visibilitychange', keepCurrent);
// A window that was only behind another one, or closed to the icon by the clock, comes back without that event.
window.addEventListener('focus', keepCurrent);
setInterval(keepCurrent, 60_000);
dbx.onSignInChange(() => { refreshAll(); route(); });
desktop.start();
(async () => {
  const err = await dbx.finishSignIn().catch((e) => e.message);
  // A failed or repeated return from Dropbox doesn't matter if this browser is already signed in.
  if (err && !dbx.signedIn()) return signInPage(err);
  route();
})();
