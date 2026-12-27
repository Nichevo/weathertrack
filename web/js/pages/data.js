// Data: load any of the phone's tables for a date range, query them with SQL (DuckDB, in this page),
// chart a result and download it as CSV or Parquet. The whole database is also downloadable.
import { esc, dateLabel } from '../format.js';
import { draw, base } from '../charts.js';
import { cardError } from '../app.js';
import { loadTable, loadSummary, partsOf, qWithColumns, exportQuery } from '../db.js';
import { temporaryLink } from '../dropbox.js';
import { beforeUpdate } from '../desktop.js';

const ABOUT = {
  forecast_hour: 'Every hourly forecast value as issued, one row per forecast pull and hour (pull_id below zero: recorded by the PC)',
  forecast_day: 'Every daily forecast as issued',
  source_hour: 'Every forecast source, hour by hour as issued (time is the end of the hour)',
  observed_hour: 'What happened each hour (Open-Meteo best estimate)',
  previous_run_hour: 'Earlier model runs (Open-Meteo Previous Runs)',
  observed_day: 'Daily history back to 1940 (archive)',
  climate_day: 'Daily climate for Home climate',
  source_day: 'Each source\'s daily score',
  energy_day: 'Your imported power use',
  user_report: 'Your Dry / Spitting / Rain / Heavy reports',
  feeling_report: 'Your Chilly / Too warm / Pollen reports',
  place: 'Saved places',
};
const isoDay = (d) => d.toISOString().slice(0, 10);
const size = (b) => (b > 1048576 ? `${(b / 1048576).toFixed(1)} MB` : `${Math.max(1, Math.round(b / 1024))} KB`);
let lastSql = '';
// The text in the SQL box. An update of the Windows app keeps it over the restart.
let draft = localStorage.getItem('wt.sqlDraft') || '';
localStorage.removeItem('wt.sqlDraft');
beforeUpdate(() => { if (draft) localStorage.setItem('wt.sqlDraft', draft); });
let lastResult = null;

export async function render(el, { now, manifest, place: p }) {
  if (!manifest) { el.innerHTML = '<div class="card">The phone hasn\'t sent its data files yet (Settings › Sync to web › Sync now).</div>'; return; }
  const tables = Object.entries(manifest.tables || {});
  const zone = p?.timezone || 'UTC';
  const to = isoDay(new Date());
  const from = isoDay(new Date(Date.now() - 7 * 86400e3));
  el.innerHTML = `
    <h1>Data</h1>
    <p class="muted small">Everything the phone stores, as sent ${manifest.generatedAt ? `at ${new Date(manifest.generatedAt).toLocaleString()}` : ''}${manifest.complete === false ? ' (the first sync is still sending files)' : ''}${manifest.pcAt ? `, and the PC's own record of your other places, sent at ${new Date(manifest.pcAt).toLocaleString()}` : ''}.
      Times are epoch seconds; <code>to_timestamp(valid_time)</code> turns one into a UTC time, and <code>to_timestamp(valid_time) AT TIME ZONE '${esc(zone)}'</code> gives local time (that loads DuckDB's time zone add-on the first time). Big tables load by date range; files you've loaded before come from this browser.</p>
    <div class="grid">
      <div class="card span-5">
        <h2>Load tables</h2>
        <div class="row"><label class="field">From<input type="date" id="from" value="${from}"></label><label class="field">To<input type="date" id="to" value="${to}"></label></div>
        <div id="tableList" style="margin-top:10px"></div>
        <div class="row" style="margin-top:10px"><button class="primary" id="load">Load ticked tables</button><span class="progress" id="loadProg"></span></div>
        <h3 style="margin-top:14px">Places</h3>
        <table class="small">${now.places.map((x) => `<tr><td class="num">${x.id}</td><td>${esc(x.name)}</td><td class="muted">${esc(x.timezone)}</td></tr>`).join('')}</table>
        <h3 style="margin-top:14px">Whole database</h3>
        <p class="small"><button id="dbLink">Download latest.db.gz</button> <span class="muted">SQLite, gzipped, updated daily.</span></p>
      </div>
      <div class="card span-7">
        <div class="row spread"><h2>SQL</h2>
          <select id="examples" aria-label="Example queries"><option value="">Examples…</option></select></div>
        <textarea id="sql" spellcheck="false"></textarea>
        <div class="row" style="margin-top:8px">
          <button class="primary" id="run">Run (Ctrl+Enter)</button>
          <button id="csv" disabled>Download CSV</button><button id="parquet" disabled>Download Parquet</button>
          <span class="progress" id="runInfo"></span>
        </div>
        <div class="scroll tall" id="result" style="margin-top:10px"></div>
      </div>
      <div class="card span-12">
        <div class="row spread"><h2>Chart the result</h2>
          <div class="row"><label class="field">X<select id="cx"></select></label><label class="field">Y<select id="cy"></select></label>
          <label class="field">Group by<select id="cz"><option value="">(none)</option></select></label>
          <label class="field">As<select id="ck"><option>line</option><option>dots</option><option>bars</option></select></label></div></div>
        <div class="chart" id="chart"><p class="muted small">Run a query, then pick columns.</p></div>
      </div>
    </div>`;

  const list = el.querySelector('#tableList');
  list.innerHTML = `<div class="scroll"><table class="small">${tables.map(([name, t]) => {
    const parts = Object.values(t.parts || {});
    const rows = parts.reduce((s, x) => s + x.rows, 0);
    const bytes = parts.reduce((s, x) => s + x.bytes, 0);
    return `<tr title="${esc(ABOUT[name] || '')}"><td><label><input type="checkbox" value="${esc(name)}" ${name === 'forecast_hour' || name === 'place' ? 'checked' : ''}> ${esc(name)}</label></td>
      <td class="muted">${t.grain === 'all' ? 'whole' : `by ${t.grain}`}</td><td class="num">${rows.toLocaleString()}</td><td class="num muted">${size(bytes)}</td></tr>`;
  }).join('')}
  ${Object.keys(manifest.summaries || {}).map((s) => `<tr><td><label><input type="checkbox" value="summary:${esc(s)}"> summary_${esc(s)}</label></td><td class="muted">summary</td><td class="num">${manifest.summaries[s].rows.toLocaleString()}</td><td class="num muted">${size(manifest.summaries[s].bytes)}</td></tr>`).join('')}
  </table></div><p class="small muted">Row counts are for all dates. Hover a table name for what's in it.</p>`;

  const sql = el.querySelector('#sql');
  const placeId = p?.id ?? 1;
  const examples = {
    'Latest forecast for the next day': `SELECT to_timestamp(valid_time) AS utc_time, temperature, precipitation_probability, precipitation, wind_gusts\nFROM forecast_hour\nWHERE place_id = ${placeId} AND issued_at = (SELECT MAX(issued_at) FROM forecast_hour WHERE place_id = ${placeId})\nORDER BY valid_time LIMIT 24`,
    'How the forecast for one hour changed': `-- every forecast made for 3 pm tomorrow (UTC hour; adjust)\nSELECT to_timestamp(issued_at) AS issued, lead_hours, temperature, precipitation_probability\nFROM forecast_hour\nWHERE place_id = ${placeId} AND valid_time = (SELECT MAX(valid_time) - 86400 * 5 FROM forecast_hour)\nORDER BY issued_at`,
    'Forecast vs actual by lead (temperature)': `SELECT f.lead_hours, COUNT(*) AS hours, AVG(ABS(f.temperature - o.temperature)) AS mae, AVG(f.temperature - o.temperature) AS bias\nFROM forecast_hour f JOIN observed_hour o USING (place_id, valid_time)\nWHERE f.place_id = ${placeId} AND f.lead_hours BETWEEN 1 AND 48\nGROUP BY 1 ORDER BY 1`,
    'Sources side by side for one hour': `SELECT source, to_timestamp(issued_at) AS issued, temperature, precipitation, rain_chance\nFROM source_hour\nWHERE place_id = ${placeId} AND time = (SELECT MAX(time) FROM source_hour WHERE time <= ${Math.floor(Date.now() / 1000)})\nORDER BY source, issued_at`,
    'Your rain reports': `SELECT to_timestamp(reported_at) AS at, rain_level, raining, forecast_chance, forecast_mm, radar_here\nFROM user_report ORDER BY reported_at DESC`,
    'What is loaded': `SELECT table_name, estimated_size AS rows FROM duckdb_tables() ORDER BY 1`,
  };
  el.querySelector('#examples').innerHTML += Object.keys(examples).map((k) => `<option>${esc(k)}</option>`).join('');
  el.querySelector('#examples').onchange = (e) => { if (examples[e.target.value]) draft = sql.value = examples[e.target.value]; };
  sql.value = draft || examples['Latest forecast for the next day'];

  sql.addEventListener('input', () => { draft = sql.value; });

  el.querySelector('#load').onclick = async () => {
    const prog = el.querySelector('#loadProg');
    const f = el.querySelector('#from').value;
    const t = el.querySelector('#to').value;
    const picked = [...list.querySelectorAll('input:checked')].map((i) => i.value);
    try {
      for (const name of picked) {
        if (name.startsWith('summary:')) { prog.textContent = `Loading ${name}…`; await loadSummary(name.slice(8)); continue; }
        const { parts } = await partsOf(name, f, t);
        prog.textContent = `Loading ${name} (${parts.length} file${parts.length === 1 ? '' : 's'})…`;
        await loadTable(name, { from: f, to: t }, (d, n) => { prog.textContent = `Loading ${name}: ${d} of ${n} files`; });
      }
      prog.textContent = `Loaded ${picked.length} table${picked.length === 1 ? '' : 's'} for ${dateLabel(f)} to ${dateLabel(t)}.`;
    } catch (e) { cardError(prog, e); }
  };

  const run = async () => {
    const info = el.querySelector('#runInfo');
    const text = sql.value.trim().replace(/;+\s*$/, '');
    if (!text) return;
    lastSql = text;
    info.textContent = 'Running…';
    const t0 = performance.now();
    try {
      lastResult = await qWithColumns(text);
      info.textContent = `${lastResult.rows.length.toLocaleString()} rows in ${Math.round(performance.now() - t0)} ms${lastResult.rows.length > 500 ? ', showing the first 500' : ''}`;
      showResult(el, lastResult);
      el.querySelector('#csv').disabled = false;
      el.querySelector('#parquet').disabled = false;
    } catch (e) {
      info.innerHTML = `<span class="err">${esc(e.message)}</span>${/does not exist/.test(e.message) ? ' Tick the table on the left and Load it first.' : ''}`;
    }
  };
  el.querySelector('#run').onclick = run;
  sql.addEventListener('keydown', (e) => { if ((e.ctrlKey || e.metaKey) && e.key === 'Enter') { e.preventDefault(); run(); } });

  const dl = async (fmt) => {
    const info = el.querySelector('#runInfo');
    try {
      info.textContent = `Writing ${fmt}…`;
      const blob = await exportQuery(lastSql, fmt);
      const a = document.createElement('a');
      a.href = URL.createObjectURL(blob);
      a.download = `weathertrack-${new Date().toISOString().slice(0, 16).replace(/[:T]/g, '')}.${fmt}`;
      a.click();
      setTimeout(() => URL.revokeObjectURL(a.href), 30000);
      info.textContent = `Saved ${a.download} (${size(blob.size)})`;
    } catch (e) { info.innerHTML = `<span class="err">${esc(e.message)}</span>`; }
  };
  el.querySelector('#csv').onclick = () => dl('csv');
  el.querySelector('#parquet').onclick = () => dl('parquet');
  el.querySelector('#dbLink').onclick = async (e) => {
    try { location.href = await temporaryLink('latest.db.gz'); } catch (err) { e.target.insertAdjacentHTML('afterend', ` <span class="err small">${esc(err.message)}</span>`); }
  };
  for (const id of ['cx', 'cy', 'cz', 'ck']) el.querySelector('#' + id).onchange = () => chart(el);
  if (lastResult) showResult(el, lastResult);
}

function cellText(v, type) {
  if (v == null) return '<span class="muted">null</span>';
  if (typeof v === 'number' && /^Timestamp/.test(type)) return new Date(v).toISOString().replace('T', ' ').slice(0, 19);
  if (typeof v === 'number' && /^Date/.test(type)) return new Date(v).toISOString().slice(0, 10);
  if (typeof v === 'number') return Number.isInteger(v) ? String(v) : String(Math.round(v * 1e4) / 1e4);
  return esc(String(v));
}

function showResult(el, { columns, rows }) {
  const shown = rows.slice(0, 500);
  el.querySelector('#result').innerHTML = `<table class="small"><tr>${columns.map((c) => `<th title="${esc(c.type)}">${esc(c.name)}</th>`).join('')}</tr>
    ${shown.map((r) => `<tr>${columns.map((c) => `<td class="${typeof r[c.name] === 'number' ? 'num' : ''}">${cellText(r[c.name], c.type)}</td>`).join('')}</tr>`).join('')}</table>`;
  const opts = columns.map((c) => `<option>${esc(c.name)}</option>`).join('');
  const numeric = columns.filter((c) => typeof rows.find((r) => r[c.name] != null)?.[c.name] === 'number');
  el.querySelector('#cx').innerHTML = opts;
  el.querySelector('#cy').innerHTML = numeric.map((c) => `<option>${esc(c.name)}</option>`).join('');
  el.querySelector('#cz').innerHTML = '<option value="">(none)</option>' + opts;
  if (numeric.length > 1) el.querySelector('#cy').value = numeric[1].name;
  chart(el);
}

function chart(el) {
  if (!lastResult?.rows.length) return;
  const x = el.querySelector('#cx').value;
  const y = el.querySelector('#cy').value;
  const z = el.querySelector('#cz').value || null;
  const kind = el.querySelector('#ck').value;
  if (!x || !y) return;
  // Epoch-second columns and timestamps plot as times.
  const sample = lastResult.rows.find((r) => r[x] != null)?.[x];
  const xType = lastResult.columns.find((c) => c.name === x)?.type || '';
  const asTime = /^(Timestamp|Date)/.test(xType) || (typeof sample === 'number' && sample > 9e8 && sample < 5e9) || /time|_at$|^day$|^date$/.test(x);
  const toX = (v) => (asTime ? (typeof v === 'number' ? new Date(v < 5e9 ? v * 1000 : v) : new Date(v)) : v);
  const data = lastResult.rows.slice(0, 20000).map((r) => ({ x: toX(r[x]), y: r[y], z: z ? String(r[z]) : '' }));
  const groups = z ? [...new Set(data.map((d) => d.z))] : [''];
  const tooMany = groups.length > 8;
  draw(el.querySelector('#chart'), (Plot, width, c) => {
    const color = (d) => c.s[Math.max(0, groups.indexOf(d.z)) % 8];
    const mark = kind === 'bars' ? Plot.barY(data, { x: 'x', y: 'y', fill: tooMany ? c.s[0] : color, rx: 2 })
      : kind === 'dots' ? Plot.dot(data, { x: 'x', y: 'y', fill: tooMany ? c.s[0] : color, r: 3, fillOpacity: 0.7 })
        : Plot.lineY(data, { x: 'x', y: 'y', z: 'z', stroke: tooMany ? c.s[0] : color, strokeWidth: 2 });
    const node = Plot.plot({
      ...base(width, 300, c), x: { label: x, type: asTime ? 'time' : kind === 'bars' ? 'band' : undefined },
      y: { label: y, grid: true },
      marks: [mark, Plot.tip(data, Plot.pointer({ x: 'x', y: 'y', title: (d) => `${x}: ${d.x instanceof Date ? d.x.toLocaleString() : d.x}\n${y}: ${d.y}${z ? `\n${z}: ${d.z}` : ''}`, fill: c.surface }))],
    });
    if (!z) return node;
    const wrap = document.createElement('div');
    wrap.innerHTML = tooMany ? `<p class="small muted">${groups.length} groups is too many to tell apart by colour; group by something with 8 or fewer values.</p>`
      : `<div class="legend">${groups.map((g, i) => `<span><i style="background:${c.s[i]}"></i>${esc(g)}</span>`).join('')}</div>`;
    wrap.append(node);
    return wrap;
  });
}
