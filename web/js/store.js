// Reads the phone's files from Dropbox, keeping data files in this browser (IndexedDB) so that only
// files whose fingerprint changed in manifest.json are downloaded again.
import { download, NotFound } from './dropbox.js';

const DB_NAME = 'weathertrack-cache';
let dbp = null;

function idb() {
  if (!dbp) {
    dbp = new Promise((ok, fail) => {
      const req = indexedDB.open(DB_NAME, 1);
      req.onupgradeneeded = () => req.result.createObjectStore('files');
      req.onsuccess = () => ok(req.result);
      req.onerror = () => fail(req.error);
    }).catch(() => null); // private browsing: carry on without the cache
  }
  return dbp;
}

async function cacheGet(key) {
  const db = await idb();
  if (!db) return null;
  return new Promise((ok) => {
    const req = db.transaction('files').objectStore('files').get(key);
    req.onsuccess = () => ok(req.result || null);
    req.onerror = () => ok(null);
  });
}

async function cachePut(key, value) {
  const db = await idb();
  if (!db) return;
  await new Promise((ok) => {
    const tx = db.transaction('files', 'readwrite');
    tx.objectStore('files').put(value, key);
    tx.oncomplete = ok;
    tx.onerror = ok;
  });
}

export async function clearCache() {
  const db = await idb();
  if (!db) return;
  await new Promise((ok) => {
    const tx = db.transaction('files', 'readwrite');
    tx.objectStore('files').clear();
    tx.oncomplete = ok;
    tx.onerror = ok;
  });
}

export async function gunzip(buf) {
  const stream = new Blob([buf]).stream().pipeThrough(new DecompressionStream('gzip'));
  return new Uint8Array(await new Response(stream).arrayBuffer());
}

const json = async (path) => JSON.parse(new TextDecoder().decode(await download(path)));

let nowP = null;
let manifestP = null;

/** now.json: what Today shows for every place. Fetched once per page view (Refresh fetches again). */
export function getNow(fresh = false) {
  if (fresh || !nowP) nowP = json('now.json').catch((e) => { nowP = null; throw e; });
  return nowP;
}

export function getManifest(fresh = false) {
  if (fresh || !manifestP) manifestP = json('manifest.json').catch((e) => { manifestP = null; throw e; });
  return manifestP;
}

export function refreshAll() {
  nowP = null;
  manifestP = null;
}

/** A data file (gzipped CSV), unzipped. Uses the browser's copy when its fingerprint still matches. */
export async function getFile(path, fp) {
  const hit = await cacheGet(path);
  if (hit && hit.fp === fp) return gunzip(hit.gz);
  const gz = await download(path);
  await cachePut(path, { fp, gz, at: Date.now() });
  return gunzip(gz);
}

export { NotFound };
