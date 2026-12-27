// DuckDB running inside the page (WebAssembly). Tables are loaded from the phone's CSV files on demand.
import { getManifest, getFile } from './store.js';

const DUCKDB = 'https://cdn.jsdelivr.net/npm/@duckdb/duckdb-wasm@1.32.0/+esm';
let ready = null;

export function duck() {
  if (!ready) {
    ready = (async () => {
      const duckdb = await import(DUCKDB);
      const bundle = await duckdb.selectBundle(duckdb.getJsDelivrBundles());
      // A worker can't be started straight from another origin, so a tiny same-origin script loads it.
      const url = URL.createObjectURL(new Blob([`importScripts("${bundle.mainWorker}");`], { type: 'text/javascript' }));
      const db = new duckdb.AsyncDuckDB(new duckdb.VoidLogger(), new Worker(url));
      await db.instantiate(bundle.mainModule, bundle.pthreadWorker);
      URL.revokeObjectURL(url);
      const conn = await db.connect();
      return { db, conn };
    })().catch((e) => { ready = null; throw e; });
  }
  return ready;
}

const plain = (v) => (typeof v === 'bigint' ? Number(v) : v);

function rowsOf(t) {
  const names = t.schema.fields.map((f) => f.name);
  const cols = names.map((n) => t.getChild(n));
  const out = new Array(t.numRows);
  for (let i = 0; i < t.numRows; i++) {
    const r = {};
    for (let c = 0; c < names.length; c++) {
      let v = cols[c].get(i);
      if (v instanceof Date) v = v.getTime();
      r[names[c]] = plain(v);
    }
    out[i] = r;
  }
  return out;
}

/** Runs SQL and returns rows as plain objects (BIGINT as Number). */
export async function q(sql) {
  const { conn } = await duck();
  try {
    return rowsOf(await conn.query(sql));
  } catch (e) {
    console.warn('Query failed:', sql, e);
    throw e;
  }
}

/** Same, but also returns the column names in order (for the Data page grid). */
export async function qWithColumns(sql) {
  const { conn } = await duck();
  const t = await conn.query(sql);
  return { columns: t.schema.fields.map((f) => ({ name: f.name, type: String(f.type) })), rows: rowsOf(t) };
}

const SQL_TYPES = { INTEGER: 'BIGINT', REAL: 'DOUBLE', TEXT: 'VARCHAR', NUMERIC: 'DOUBLE' };
const ident = (s) => '"' + s.replace(/"/g, '""') + '"';
const lit = (s) => "'" + String(s).replace(/'/g, "''") + "'";
const loaded = new Map();

/** Parts of [table] whose key falls in [from, to] (yyyy-mm-dd, inclusive). Tables kept whole have one part. */
export async function partsOf(table, from, to) {
  const m = await getManifest();
  const t = m.tables?.[table];
  if (!t) return { meta: null, parts: [] };
  let parts = Object.entries(t.parts || {});
  if (t.grain !== 'all') {
    // "2026-12", "2026-12-28", or from the PC "2026-12-28_<place>".
    const when = (k) => k.split('_')[0];
    parts = parts.filter(([k]) => (!from || when(k) >= from.slice(0, when(k).length)) && (!to || when(k) <= to.slice(0, when(k).length)));
  }
  return { meta: t, parts };
}

async function fetchAll(items, fn, onProgress, limit = 6) {
  let done = 0;
  const out = new Array(items.length);
  let next = 0;
  async function worker() {
    while (next < items.length) {
      const i = next++;
      out[i] = await fn(items[i]);
      done++;
      onProgress?.(done, items.length);
    }
  }
  await Promise.all(Array.from({ length: Math.min(limit, items.length) }, worker));
  return out;
}

/**
 * Loads a phone table into DuckDB as a table of the same name, from the parts covering [from]..[to]
 * (all parts if not given). Each file is read with the column types the phone's database uses.
 */
export async function loadTable(table, { from, to, as } = {}, onProgress) {
  const name = as || table;
  const { meta, parts } = await partsOf(table, from, to);
  if (!meta) throw new Error(`The phone hasn't sent ${table} yet`);
  const sig = parts.map(([k, p]) => k + ':' + p.fp).join('|');
  if (loaded.get(name) === sig) return;
  const { db, conn } = await duck();
  const types = Object.fromEntries((meta.columns || []).map((c) => [c.name, SQL_TYPES[c.type] || 'VARCHAR']));
  const files = await fetchAll(parts, async ([k, p]) => {
    const bytes = await getFile(p.path, p.fp);
    const file = `${name}__${k}.csv`;
    const nl = bytes.indexOf(10);
    const header = new TextDecoder().decode(bytes.subarray(0, nl < 0 ? bytes.length : nl)).replace(/\r$/, '');
    // The buffer moves to DuckDB's worker here, so read the header first.
    await db.registerFileBuffer(file, bytes);
    return { file, header };
  }, onProgress);
  // Files written by the same app version share a header; read each group in one go.
  const groups = new Map();
  for (const f of files) {
    if (!f.header) continue;
    if (!groups.has(f.header)) groups.set(f.header, []);
    groups.get(f.header).push(f.file);
  }
  const selects = [...groups].map(([header, list]) => {
    const cols = header.split(',').map((c) => c.replace(/^"|"$/g, ''));
    const struct = '{' + cols.map((c) => `${lit(c)}: ${lit(types[c] || 'VARCHAR')}`).join(', ') + '}';
    return `SELECT * FROM read_csv([${list.map(lit).join(', ')}], header = true, columns = ${struct}, nullstr = '', quote = '"', escape = '"')`;
  });
  const empty = `SELECT ${(meta.columns || []).map((c) => `CAST(NULL AS ${SQL_TYPES[c.type] || 'VARCHAR'}) AS ${ident(c.name)}`).join(', ') || '1 AS none'} WHERE false`;
  const body = selects.length ? selects.join(' UNION ALL BY NAME ') : empty;
  await conn.query(`CREATE OR REPLACE TABLE ${ident(name)} AS ${body}`);
  for (const f of files) await db.dropFile(f.file);
  loaded.set(name, sig);
}

/** Loads a summary file (see the phone's WebSync) as table summary_<name>. */
export async function loadSummary(name) {
  const m = await getManifest();
  const s = m.summaries?.[name];
  if (!s) throw new Error(`The phone hasn't sent the ${name} summary yet`);
  const table = `summary_${name}`;
  if (loaded.get(table) === s.fp) return table;
  const { db, conn } = await duck();
  const file = `${table}.csv`;
  await db.registerFileBuffer(file, await getFile(s.path, s.fp));
  await conn.query(`CREATE OR REPLACE TABLE ${ident(table)} AS SELECT * FROM read_csv(${lit(file)}, header = true, nullstr = '')`);
  await db.dropFile(file);
  loaded.set(table, s.fp);
  return table;
}

/** Writes a query's result to a CSV or Parquet file and returns it as a Blob. */
export async function exportQuery(sql, format) {
  const { db, conn } = await duck();
  const file = `export.${format}`;
  const opts = format === 'parquet' ? "(FORMAT parquet, COMPRESSION zstd)" : "(FORMAT csv, HEADER true)";
  await conn.query(`COPY (${sql}) TO ${lit(file)} ${opts}`);
  const buf = await db.copyFileToBuffer(file);
  await db.dropFile(file);
  return new Blob([buf], { type: format === 'parquet' ? 'application/vnd.apache.parquet' : 'text/csv' });
}

export { ident, lit };
