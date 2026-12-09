// Dropbox sign-in (OAuth 2 PKCE, no secret) and file reads from the WeatherTrack app folder.
// The app key and tokens are kept in this browser only (localStorage), never in the code.

const KEY = 'wt.appKey';
const REFRESH = 'wt.refreshToken';
const VERIFIER = 'wt.pkceVerifier';
const STATE = 'wt.pkceState';
const TOKEN_URL = 'https://api.dropboxapi.com/oauth2/token';
export const ROOT = '/web';

let access = null; // { token, expiresAt }

export const appKey = () => localStorage.getItem(KEY) || '';
export const signedIn = () => !!localStorage.getItem(REFRESH);
const redirectUri = () => location.origin + location.pathname;

function b64url(bytes) {
  let s = '';
  for (const b of new Uint8Array(bytes)) s += String.fromCharCode(b);
  return btoa(s).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
}

/** Sends the browser to Dropbox to approve; it comes back to this page with ?code=. */
export async function startSignIn(key) {
  localStorage.setItem(KEY, key.trim());
  const verifier = b64url(crypto.getRandomValues(new Uint8Array(48)));
  const challenge = b64url(await crypto.subtle.digest('SHA-256', new TextEncoder().encode(verifier)));
  const state = b64url(crypto.getRandomValues(new Uint8Array(16)));
  sessionStorage.setItem(VERIFIER, verifier);
  sessionStorage.setItem(STATE, state);
  const q = new URLSearchParams({
    client_id: key.trim(), response_type: 'code', code_challenge: challenge, code_challenge_method: 'S256',
    token_access_type: 'offline', redirect_uri: redirectUri(), state,
  });
  location.assign('https://www.dropbox.com/oauth2/authorize?' + q);
}

/** If the page was opened by Dropbox's redirect, swaps the code for a refresh token. Returns an error text or null. */
export async function finishSignIn() {
  const q = new URLSearchParams(location.search);
  if (!q.has('code') && !q.has('error')) return null;
  history.replaceState(null, '', redirectUri() + location.hash);
  if (q.has('error')) return 'Dropbox said: ' + (q.get('error_description') || q.get('error'));
  if (q.get('state') !== sessionStorage.getItem(STATE)) return 'Sign-in was interrupted. Please try again.';
  const body = new URLSearchParams({
    code: q.get('code'), grant_type: 'authorization_code', code_verifier: sessionStorage.getItem(VERIFIER) || '',
    client_id: appKey(), redirect_uri: redirectUri(),
  });
  const r = await fetch(TOKEN_URL, { method: 'POST', body });
  const j = await r.json().catch(() => ({}));
  sessionStorage.removeItem(VERIFIER);
  sessionStorage.removeItem(STATE);
  if (!r.ok || !j.refresh_token) return 'Dropbox sign-in failed: ' + (j.error_description || j.error || r.status);
  localStorage.setItem(REFRESH, j.refresh_token);
  access = { token: j.access_token, expiresAt: Date.now() + (j.expires_in || 3600) * 1000 - 60_000 };
  return null;
}

export function signOut() {
  const refresh = localStorage.getItem(REFRESH);
  if (refresh && access) {
    // Best effort: revoke the token so this browser's sign-in can't be reused.
    fetch('https://api.dropboxapi.com/2/auth/token/revoke', { method: 'POST', headers: { Authorization: 'Bearer ' + access.token } }).catch(() => {});
  }
  localStorage.removeItem(REFRESH);
  access = null;
}

async function token() {
  if (access && Date.now() < access.expiresAt) return access.token;
  const body = new URLSearchParams({ grant_type: 'refresh_token', refresh_token: localStorage.getItem(REFRESH) || '', client_id: appKey() });
  const r = await fetch(TOKEN_URL, { method: 'POST', body });
  const j = await r.json().catch(() => ({}));
  if (!r.ok || !j.access_token) {
    if (r.status === 400 || r.status === 401) localStorage.removeItem(REFRESH);
    throw new Error('Dropbox sign-in has expired. Please sign in again.');
  }
  access = { token: j.access_token, expiresAt: Date.now() + (j.expires_in || 3600) * 1000 - 60_000 };
  return access.token;
}

export class NotFound extends Error {}

/** Downloads a file from the app folder (path relative to /web) as an ArrayBuffer. */
export async function download(path) {
  for (let attempt = 0; ; attempt++) {
    const r = await fetch('https://content.dropboxapi.com/2/files/download', {
      method: 'POST',
      headers: { Authorization: 'Bearer ' + (await token()), 'Dropbox-API-Arg': JSON.stringify({ path: `${ROOT}/${path}` }) },
    });
    if (r.ok) return r.arrayBuffer();
    if (r.status === 409) throw new NotFound(path);
    if (r.status === 401 && attempt === 0) { access = null; continue; }
    if (r.status === 429 && attempt < 3) { await new Promise((ok) => setTimeout(ok, 2000 * (attempt + 1))); continue; }
    throw new Error(`Dropbox ${r.status} reading ${path}`);
  }
}

/** A link that downloads the file directly for 4 hours (for latest.db.gz). */
export async function temporaryLink(path) {
  const r = await fetch('https://api.dropboxapi.com/2/files/get_temporary_link', {
    method: 'POST',
    headers: { Authorization: 'Bearer ' + (await token()), 'Content-Type': 'application/json' },
    body: JSON.stringify({ path: `${ROOT}/${path}` }),
  });
  if (!r.ok) throw new Error(`Dropbox ${r.status}`);
  return (await r.json()).link;
}
