// Only for the installed Windows app (desktop/), which shows this same page in its own window.
// On the web nothing here runs: inApp is false. The app's Rust side does all the update requests;
// this draws the state, and saves what is on the page before the app closes.
import { esc } from './format.js';

const invoke = window.__TAURI__?.core?.invoke;
export const inApp = !!invoke;

let view = null;
let working = ''; // '', 'look', 'fetch' or 'save'
let error = '';
let timer = 0;
const listeners = new Set();
const savers = new Set();

/** What the update box shows: { view, working, error }. The view is null until the app has answered. */
export const updateState = () => ({ view, working, error });
/** Calls [fn] whenever the update state changes. Returns a function that stops it. */
export function onUpdateState(fn) {
  listeners.add(fn);
  return () => listeners.delete(fn);
}
/** Registers something to save before an update closes the app. It should throw if it can't. */
export const beforeUpdate = (fn) => savers.add(fn);

function changed() {
  const box = document.getElementById('update');
  const newest = view?.newer[0];
  box.hidden = !newest;
  box.innerHTML = newest ? `<a class="button" href="#settings">New version ${esc(newest.version)}</a>` : '';
  for (const fn of listeners) fn();
}

async function poll() {
  clearTimeout(timer);
  try {
    view = await invoke('update_view');
    changed();
  } catch (e) {
    console.warn('No update state', e);
  }
  clearTimeout(timer);
  timer = setTimeout(poll, working ? 400 : 60_000);
}

async function during(what, fn) {
  if (working) return;
  working = what;
  error = '';
  poll();
  try {
    await fn();
  } catch (e) {
    error = e?.message || String(e);
  }
  working = '';
  await poll();
}

export const lookNow = () => during('look', () => invoke('update_look'));

export async function setAuto(on) {
  await invoke('update_auto', { on });
  await poll();
}

/** Saves this page's state, and checks that it was really kept (a full disk makes this fail). */
function save() {
  for (const fn of savers) fn();
  const mark = String(Date.now());
  localStorage.setItem('wt.saved', mark);
  if (localStorage.getItem('wt.saved') !== mark) throw new Error('not kept');
}

export const updateAndRestart = () => during('fetch', async () => {
  if (!await invoke('update_fetch')) return;
  working = 'save';
  changed();
  try {
    save();
  } catch (e) {
    await invoke('update_cancel');
    throw new Error(`Saving failed (${e?.message || e}), so nothing was installed.`);
  }
  await invoke('update_restart');
  await new Promise((ok) => setTimeout(ok, 30_000)); // the app closes during this
});

// ---- Recording other places on this PC (desktop/recorder) ----

let shared; // the sign-in the app has now
/** Gives the app this page's Dropbox sign-in, or null when signed out. It keeps it only while it runs. */
export function shareSignIn(c) {
  const next = JSON.stringify(c);
  if (!inApp || next === shared) return;
  shared = next;
  invoke('record_sign_in', { key: c?.key ?? null, refresh: c?.refresh ?? null }).catch((e) => { shared = undefined; console.warn('Recording', e); });
}
/**
 * How sure each hour is at [p], worked out by the app itself from every forecast source: { hours, sources, at,
 * trouble }, with hours as in now.json's `sources.blend`. The app fetches only what is due, so asking often is fine.
 */
export const confidence = (p) => invoke('confidence', { lat: p.lat, lon: p.lon, weights: p.sources?.weights || [] });
export const recordView = () => invoke('record_view');
export const setRecording = (on) => invoke('record_set', { on });

function toast(text) {
  const el = document.createElement('div');
  el.className = 'toast';
  el.setAttribute('role', 'status');
  el.textContent = text;
  document.body.append(el);
  setTimeout(() => el.remove(), 8000);
}

export async function start() {
  if (!inApp) return;
  for (const a of document.querySelectorAll('[data-app-only]')) a.hidden = false;
  await poll();
  if (view?.justUpdated) {
    toast(`This is now version ${view.version}.`);
    invoke('update_seen');
  }
}
