// Reads the phone's files from Dropbox, keeping data files in this browser (IndexedDB) so that only
// files whose fingerprint changed in manifest.json are downloaded again.
import { download, NotFound } from './dropbox.js';

const DB_NAME = 'weathertrack-cache';
let dbp = null;

function idb() {
  if (!dbp) {
    const open = new Promise((ok, fail) => {
      const req = indexedDB.open(DB_NAME, 1);
      req.onupgradeneeded = () => req.result.createObjectStore('files');
      req.onsuccess = () => {
        // The browser can close the store by itself (Safari does in the background): open it again next time.
        req.result.onclose = () => { dbp = null; };
        ok(req.result);
      };
      req.onerror = () => fail(req.error);
    }).catch(() => null); // private browsing: carry on without the cache
    // Never let a stuck store hold up the page.
    dbp = Promise.race([open, new Promise((ok) => setTimeout(() => ok(null), 4000))]);
  }
  return dbp;
}

/** Runs one step on the store and gives its result, or null if the store can't do it (full, closed, private browsing). */
async function withStore(mode, step) {
  const db = await idb();
  if (!db) return null;
  return new Promise((ok) => {
    try {
      const tx = db.transaction('files', mode);
      const req = step(tx.objectStore('files'));
      tx.oncomplete = () => ok(req.result ?? null);
      tx.onerror = tx.onabort = () => ok(null);
    } catch {
      dbp = null;
      ok(null);
    }
  });
}

const cacheGet = (key) => withStore('readonly', (s) => s.get(key));
const cachePut = (key, value) => withStore('readwrite', (s) => s.put(value, key));
export const clearCache = () => withStore('readwrite', (s) => s.clear());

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
