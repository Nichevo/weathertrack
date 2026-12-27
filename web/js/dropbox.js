// Dropbox sign-in (OAuth 2 PKCE, no secret) and file reads from the WeatherTrack app folder.
// The app key and tokens are kept in this browser only (localStorage), never in the code.

const KEY = 'wt.appKey';
const REFRESH = 'wt.refreshToken';
const PENDING = 'wt.signIn';
const TOKEN_URL = 'https://api.dropboxapi.com/oauth2/token';
const PENDING_MS = 60 * 60_000;
export const ROOT = '/web';

let access = null; // { token, expiresAt }

export const appKey = () => localStorage.getItem(KEY) || '';
export const signedIn = () => !!localStorage.getItem(REFRESH);
const redirectUri = () => location.origin + location.pathname;

/** Dropbox has ended this browser's sign-in (unlinked there, or signed out in another tab). */
export class SignedOut extends Error {}

function b64url(bytes) {
  let s = '';
  for (const b of new Uint8Array(bytes)) s += String.fromCharCode(b);
  return btoa(s).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
}

/**
 * The sign-in under way: { verifier, state, at, paste }. In localStorage, not sessionStorage, because
 * an iPad home-screen app can come back from Dropbox in a new session, which would lose it.
 */
function pending() {
  try {
    const p = JSON.parse(localStorage.getItem(PENDING));
    return p && Date.now() - p.at < PENDING_MS ? p : null;
  } catch {
    return null;
  }
}

/** True while a code from Dropbox is still to be pasted. */
export const waitingForCode = () => !!pending()?.paste;

/** Remembers a new sign-in attempt and returns the Dropbox page that approves it. */
async function authorizeUrl(key, paste) {
  localStorage.setItem(KEY, key.trim());
  const verifier = b64url(crypto.getRandomValues(new Uint8Array(48)));
  const challenge = b64url(await crypto.subtle.digest('SHA-256', new TextEncoder().encode(verifier)));
  const state = b64url(crypto.getRandomValues(new Uint8Array(16)));
  localStorage.setItem(PENDING, JSON.stringify({ verifier, state, at: Date.now(), paste }));
  const q = new URLSearchParams({
    client_id: key.trim(), response_type: 'code', code_challenge: challenge, code_challenge_method: 'S256', token_access_type: 'offline',
  });
  // Without a redirect address Dropbox shows a code to copy instead of coming back here.
  if (!paste) { q.set('redirect_uri', redirectUri()); q.set('state', state); }
  return 'https://www.dropbox.com/oauth2/authorize?' + q;
}

/** Sends the browser to Dropbox to approve; it comes back to this page with ?code=. */
export async function startSignIn(key) {
  location.assign(await authorizeUrl(key, false));
}

/** The other way in: a link to a Dropbox page that shows a code to paste into [finishWithCode]. */
export const codeSignInUrl = (key) => authorizeUrl(key, true);

/** Swaps a code for a refresh token, which lasts until it is revoked. Returns an error text or null. */
async function swapCode(code, p) {
  const body = new URLSearchParams({ code, grant_type: 'authorization_code', code_verifier: p.verifier, client_id: appKey() });
  if (!p.paste) body.set('redirect_uri', redirectUri());
  let r;
  try {
    r = await fetch(TOKEN_URL, { method: 'POST', body });
  } catch {
    return "Couldn't reach Dropbox to finish signing in. Check the connection and try again.";
  }
  const j = await r.json().catch(() => ({}));
  if (!r.ok || !j.refresh_token) return 'Dropbox sign-in failed: ' + (j.error_description || j.error || r.status);
  localStorage.removeItem(PENDING);
  localStorage.setItem(REFRESH, j.refresh_token);
  remember(j);
  // Asks the browser not to clear this page's storage when space runs low. Best effort.
  navigator.storage?.persist?.().catch(() => {});
  return null;
}

/** If the page was opened by Dropbox's redirect, finishes the sign-in. Returns an error text or null. */
export async function finishSignIn() {
  const q = new URLSearchParams(location.search);
  if (!q.has('code') && !q.has('error')) return null;
  history.replaceState(null, '', redirectUri() + location.hash);
  if (q.has('error')) return 'Dropbox said: ' + (q.get('error_description') || q.get('error'));
  const p = pending();
  if (!p || p.paste || q.get('state') !== p.state) return 'Sign-in was interrupted. Please try again.';
  return swapCode(q.get('code'), p);
}

/** Finishes a sign-in with the code Dropbox showed. Returns an error text or null. */
export async function finishWithCode(code) {
  const p = pending();
  if (!p?.paste) return 'That code has timed out. Get a new one and try again.';
  return swapCode(code.trim(), p);
}

/** Signs this browser out, and revokes its sign-in at Dropbox so it can't be reused (best effort). */
export async function signOut() {
  const t = signedIn() ? await Promise.race([token().catch(() => null), new Promise((ok) => setTimeout(ok, 4000))]) : null;
  localStorage.removeItem(REFRESH);
  localStorage.removeItem(PENDING);
  access = null;
  if (t) {
    fetch('https://api.dropboxapi.com/2/auth/token/revoke', { method: 'POST', keepalive: true, headers: { Authorization: 'Bearer ' + t } }).catch(() => {});
  }
}

/** Calls [fn] when another tab of this page signs in or out. */
export function onSignInChange(fn) {
  window.addEventListener('storage', (e) => {
    if (e.key !== null && e.key !== REFRESH) return;
    access = null;
    fn();
  });
}

function remember(j) {
  access = { token: j.access_token, expiresAt: Date.now() + (j.expires_in || 3600) * 1000 - 60_000 };
}

let refreshing = null;

/** A short-lived access token. Several files load at once, so they share one request for a new one. */
async function token() {
  if (access && Date.now() < access.expiresAt) return access.token;
  refreshing ??= refresh().finally(() => { refreshing = null; });
  return refreshing;
}

async function refresh() {
  const saved = localStorage.getItem(REFRESH);
  if (!saved) throw new SignedOut('Signed out of Dropbox. Please sign in again.');
  const body = new URLSearchParams({ grant_type: 'refresh_token', refresh_token: saved, client_id: appKey() });
  const r = await reach(() => fetch(TOKEN_URL, { method: 'POST', body }));
  const j = await r.json().catch(() => ({}));
  if (r.ok && j.access_token) {
    remember(j);
    return access.token;
  }
  // Only "invalid_grant" means the sign-in is over. After anything else (Dropbox busy, a work network
  // answering for it) it still works, so it is kept.
  if (j.error === 'invalid_grant') {
    if (localStorage.getItem(REFRESH) === saved) localStorage.removeItem(REFRESH);
    throw new SignedOut('Dropbox has ended this sign-in. Please sign in again.');
  }
  throw new Error(`Dropbox didn't answer properly (${j.error_description || j.error || r.status}). You're still signed in; try again in a minute.`);
}

/** Runs a request, with a plain message if it can't get through. */
async function reach(request) {
  try {
    return await request();
  } catch {
    throw new Error("Couldn't reach Dropbox. You're still signed in; check the connection and try again.");
  }
}

export class NotFound extends Error {}

/** What another part of the Windows app needs to use the same sign-in, or null when signed out. */
export const credentials = () => (signedIn() ? { key: appKey(), refresh: localStorage.getItem(REFRESH) } : null);

/** Downloads a file from the app folder (path relative to /web, or from the top with a leading /) as an ArrayBuffer. */
export async function download(path) {
  for (let attempt = 0; ; attempt++) {
    const headers = { Authorization: 'Bearer ' + (await token()), 'Dropbox-API-Arg': JSON.stringify({ path: path.startsWith('/') ? path : `${ROOT}/${path}` }) };
    const r = await reach(() => fetch('https://content.dropboxapi.com/2/files/download', { method: 'POST', headers }));
    if (r.ok) return reach(() => r.arrayBuffer());
    if (r.status === 409) throw new NotFound(path);
    if (r.status === 401 && attempt === 0) { access = null; continue; }
    if ((r.status === 429 || r.status >= 500) && attempt < 3) { await new Promise((ok) => setTimeout(ok, 2000 * (attempt + 1))); continue; }
    throw new Error(`Dropbox ${r.status} reading ${path}`);
  }
}

/** A link that downloads the file directly for 4 hours (for latest.db.gz). */
export async function temporaryLink(path) {
  const headers = { Authorization: 'Bearer ' + (await token()), 'Content-Type': 'application/json' };
  const body = JSON.stringify({ path: `${ROOT}/${path}` });
  const r = await reach(() => fetch('https://api.dropboxapi.com/2/files/get_temporary_link', { method: 'POST', headers, body }));
  if (!r.ok) throw new Error(`Dropbox ${r.status}`);
  return (await r.json()).link;
}
