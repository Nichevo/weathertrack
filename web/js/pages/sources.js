// Sources: each forecast source and our blend, scored day by day (the phone's source_day table),
// plus the blend's current weights and health from now.json.
import { esc, pct, num, dateLabel } from '../format.js';
import { today as todayAt } from '../format.js';
import { draw, base, legend } from '../charts.js';
import { placePicker, cardError } from '../app.js';
import { loadTable, q } from '../db.js';

export async function render(el, { now, place: p, isCurrent }) {
  // DuckDB's current_date needs its time zone extension; the place's own date is what we want anyway.
  const TODAY = `DATE '${todayAt(p.timezone)}'`;
  const days = Number(new URLSearchParams(location.hash.split('?')[1] || '').get('days')) || 30;
  const labels = now.sourceLabels || {};
  const label = (k) => labels[k] || k;
  const s = p.sources;
  el.innerHTML = `
    <div class="row spread" style="margin-bottom:12px">
      <div><h1>Sources · ${esc(p.name)}</h1><div class="muted small">Every source the phone pulls, checked hour by hour against what happened.</div></div>
      <div class="row">${placePicker(now, p.id)}
        <select id="days" aria-label="Period">${[7, 30, 90, 365].map((d) => `<option value="${d}" ${d === days ? 'selected' : ''}>Last ${d} days</option>`).join('')}</select></div>
    </div>
    <div class="grid">
      <div class="card span-6"><h2>Overall: how the blend is doing</h2>${overview(s, label)}</div>
      <div class="card span-6"><h2>Blend weights now</h2>${weights(s, label)}</div>
      <div class="card span-12"><h2>Scores over the last ${days} days</h2><p class="progress" id="prog">Loading…</p><div class="scroll" id="scores"></div></div>
      <div class="card span-12"><h2>Temperature miss by week</h2><p class="small muted">Average miss in °C; darker is worse. Hover for details.</p><div class="chart" id="heat"></div></div>
      <div class="card span-12"><h2>Blend against the plain forecast</h2><div id="trendLegend"></div><div class="chart" id="trend"></div></div>
    </div>`;
  el.querySelector('#days').onchange = (e) => { location.hash = `#sources?days=${e.target.value}`; };
  const prog = el.querySelector('#prog');
  try { await loadTable('source_day'); } catch (e) { return cardError(prog, e); }
  if (!isCurrent()) return;
  prog.textContent = '';
  const id = Number(p.id);
  const where = `place_id = ${id} AND CAST(date AS DATE) >= ${TODAY} - INTERVAL ${days} DAY`;
  try {
    const rows = await q(`SELECT source, SUM(hours)::DOUBLE AS hours, SUM(temp_abs_sum) / NULLIF(SUM(temp_n), 0) AS temp_mae,
        SUM(temp_err_sum) / NULLIF(SUM(temp_n), 0) AS temp_bias, SUM(rain_right)::DOUBLE / NULLIF(SUM(rain_n), 0) AS rain_right,
        SUM(wind_abs_sum) / NULLIF(SUM(wind_n), 0) AS wind_mae, SUM(cloud_abs_sum) / NULLIF(SUM(cloud_n), 0) AS cloud_mae, COUNT(*) AS days
      FROM source_day WHERE ${where} GROUP BY source ORDER BY temp_mae NULLS LAST`);
    if (!rows.length) { el.querySelector('#scores').innerHTML = '<p class="muted small">No scored days in this period. The phone scores sources for the selected place and any place set to "All sources".</p>'; return; }
    const best = (k, dir) => { const v = rows.map((r) => r[k]).filter((x) => x != null); return v.length ? (dir < 0 ? Math.min(...v) : Math.max(...v)) : null; };
    const b = { temp_mae: best('temp_mae', -1), rain_right: best('rain_right', 1), wind_mae: best('wind_mae', -1), cloud_mae: best('cloud_mae', -1) };
    const cell = (r, k, f) => `<td class="num">${r[k] === b[k] && r[k] != null ? `<b>★ ${f(r[k])}</b>` : f(r[k])}</td>`;
    el.querySelector('#scores').innerHTML = `<table>
      <tr><th>Source</th><th class="num">Days</th><th class="num">Hours</th><th class="num">Temp miss</th><th class="num">Temp bias</th><th class="num">Rain or dry right</th><th class="num">Wind miss</th><th class="num">Cloud miss</th></tr>
      ${rows.map((r) => `<tr${r.source === 'blend' ? ' style="font-weight:600"' : ''}><td>${esc(label(r.source))}</td><td class="num">${r.days}</td><td class="num">${r.hours}</td>
        ${cell(r, 'temp_mae', (v) => (v == null ? '–' : num(v) + '°'))}<td class="num">${r.temp_bias == null ? '–' : (r.temp_bias >= 0 ? '+' : '') + num(r.temp_bias) + '°'}</td>
        ${cell(r, 'rain_right', (v) => (v == null ? '–' : pct(v * 100)))}${cell(r, 'wind_mae', (v) => (v == null ? '–' : num(v, 0) + ' km/h'))}${cell(r, 'cloud_mae', (v) => (v == null ? '–' : num(v, 0) + ' pts'))}</tr>`).join('')}
    </table><p class="small muted">★ best in the column. Bias above zero: the source ran warm.</p>`;

    const weekly = await q(`SELECT source, CAST(date_trunc('week', CAST(date AS DATE)) AS VARCHAR) AS week, SUM(temp_abs_sum) / NULLIF(SUM(temp_n), 0) AS mae,
        SUM(rain_right)::DOUBLE / NULLIF(SUM(rain_n), 0) AS rain, SUM(temp_n)::DOUBLE AS n
      FROM source_day WHERE ${where} GROUP BY source, week HAVING SUM(temp_n) > 0 ORDER BY week`);
    const order = rows.map((r) => label(r.source));
    const pts = weekly.map((r) => ({ ...r, name: label(r.source), d: new Date(r.week.slice(0, 10) + 'T00:00:00Z') }));
    draw(el.querySelector('#heat'), (Plot, width, c) => Plot.plot({
      ...base(width, 28 * order.length + 50, c, { marginLeft: 150 }), x: { type: 'band', label: null, tickFormat: (w) => dateLabel(w.slice(0, 10), { day: 'numeric', month: 'short' }) },
      y: { domain: order, label: null }, color: { type: 'sequential', scheme: 'blues', label: 'Average miss, °C', legend: true },
      marks: [
        Plot.cell(pts, { x: 'week', y: 'name', fill: 'mae', inset: 1, rx: 2 }),
        Plot.tip(pts, Plot.pointer({ x: 'week', y: 'name', title: (r) => `${r.name}, week of ${dateLabel(r.week.slice(0, 10))}\nTemperature off by ${num(r.mae)}°\nRain or dry right ${pct((r.rain ?? 0) * 100)} (${r.n} hours)`, fill: c.surface })),
      ],
    }));
    const pick = ['blend', 'main'];
    const tPts = pts.filter((r) => pick.includes(r.source));
    el.querySelector('#trendLegend').innerHTML = legend([{ label: label('blend'), color: 'var(--series-1)' }, { label: label('main'), color: 'var(--series-2)' }]);
    draw(el.querySelector('#trend'), (Plot, width, c) => Plot.plot({
      ...base(width, 220, c), x: { type: 'utc', label: null }, y: { grid: true, label: 'Temperature miss, °C', zero: true },
      marks: [
        Plot.lineY(tPts, { x: 'd', y: 'mae', z: 'source', stroke: (r) => (r.source === 'blend' ? c.s[0] : c.s[1]), strokeWidth: 2 }),
        Plot.dot(tPts, { x: 'd', y: 'mae', fill: (r) => (r.source === 'blend' ? c.s[0] : c.s[1]), r: 3 }),
        Plot.tip(tPts, Plot.pointer({ x: 'd', y: 'mae', title: (r) => `${r.name}, week of ${dateLabel(r.week.slice(0, 10))}: ${num(r.mae)}°`, fill: c.surface })),
      ],
    }));
  } catch (e) { cardError(el.querySelector('#scores'), e); }
}

function overview(s, label) {
  if (!s?.overview?.length) return '<p class="muted small">Not scored yet for this place.</p>';
  const unit = { Rain: '', Temp: '°', Wind: ' km/h', Cloud: ' pts' };
  return `<table class="small"><tr><th>Area</th><th>Lately</th><th class="num">Blend</th><th class="num">Best single</th><th class="num">Plain forecast</th><th class="num">Hours</th></tr>
    ${s.overview.map((a) => `<tr><td>${esc(a.area)}</td><td>${esc(a.health)}</td><td class="num">${num(a.blend, 2)}${unit[a.area] || ''}</td>
      <td class="num">${num(a.best, 2)}${unit[a.area] || ''} <span class="muted">${esc(a.bestSource)}</span></td><td class="num">${num(a.main, 2)}${unit[a.area] || ''}</td><td class="num">${a.hours}</td></tr>`).join('')}
  </table><p class="small muted">Misses over the last ${s.overviewDays || '–'} days, lower is better. Rain is the rain-chance error with wet and dry hours counted equally.</p>`;
}

function weights(s, label) {
  if (!s?.weights?.length) return '<p class="muted small">No weights yet.</p>';
  const w = [...s.weights].sort((a, b) => (b.temp ?? 0) - (a.temp ?? 0));
  return `<div class="scroll"><table class="small"><tr><th>Source</th><th class="num">Temp</th><th class="num">Rain</th><th class="num">Wind</th><th class="num">Cloud</th></tr>
    ${w.map((x) => `<tr><td>${esc(x.label || label(x.source))}</td>${['temp', 'rain', 'wind', 'cloud'].map((k) => `<td class="num">${pct((x[k] ?? 0) * 100)}</td>`).join('')}</tr>`).join('')}
  </table></div><p class="small muted">Share of each source in the blend, set from its record here.</p>`;
}
