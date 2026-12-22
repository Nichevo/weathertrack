// Forecast check: how the stored forecasts did against what happened, from the phone's summaries
// (first forecast issued at each lead, rain chance reliability, hourly misses by month) and observed_day.
import { esc, temp1, pct, mm, dateLabel, num } from '../format.js';
import { today as todayAt } from '../format.js';
import { draw, base, legend } from '../charts.js';
import { placePicker, cardError } from '../app.js';
import { loadTable, loadSummary, q } from '../db.js';

export async function render(el, { now, place: p, isCurrent }) {
  // DuckDB's current_date needs its time zone extension; the place's own date is what we want anyway.
  const TODAY = `DATE '${todayAt(p.timezone)}'`;
  const days = Number(new URLSearchParams(location.hash.split('?')[1] || '').get('days')) || 90;
  el.innerHTML = `
    <div class="row spread" style="margin-bottom:12px">
      <div><h1>Forecast check · ${esc(p.name)}</h1><div class="muted small">Forecasts as the phone stored them, against Open-Meteo's record of what happened.</div></div>
      <div class="row">${placePicker(now, p.id)}
        <select id="days" aria-label="Period">${[30, 90, 180, 365].map((d) => `<option value="${d}" ${d === days ? 'selected' : ''}>Last ${d} days</option>`).join('')}</select></div>
    </div>
    <p class="progress" id="prog">Loading…</p>
    <div class="grid">
      <div class="card span-6"><h2>Daily high and low: average miss by days ahead</h2><div id="leadLegend"></div><div class="chart" id="leadChart"></div><div class="scroll" id="leadTable"></div></div>
      <div class="card span-6"><h2>Rain chance: when it said X%, how often did it rain?</h2><div id="relLegend"></div><div class="chart" id="relChart"></div>
        <p class="small muted">Hourly, last 400 days. On the diagonal is perfect; below it, rain was less likely than forecast.</p></div>
      <div class="card span-12"><h2>Hourly temperature miss by month</h2><div id="monthLegend"></div><div class="chart" id="monthChart"></div></div>
      <div class="card span-6"><h2>Biggest misses (forecast made the day before)</h2><div class="scroll" id="misses"></div></div>
      <div class="card span-6"><h2>Rain days called right</h2><div class="scroll" id="rainDays"></div>
        <p class="small muted">A rain day is 1 mm or more. The forecast counts as saying rain at 1 mm or more, or a 50% chance or higher.</p></div>
    </div>`;
  el.querySelector('#days').onchange = (e) => { location.hash = `#check?days=${e.target.value}`; };
  const prog = el.querySelector('#prog');
  try {
    await Promise.all([loadTable('observed_day'), loadSummary('forecast_day_by_lead'), loadSummary('rain_reliability'), loadSummary('hourly_error_by_lead')]);
  } catch (e) { return cardError(prog, e); }
  if (!isCurrent()) return;
  prog.textContent = '';
  const id = Number(p.id);
  const joined = `(SELECT f.lead_days, CAST(f.date AS VARCHAR) AS date, f.temperature_max AS fmax, f.temperature_min AS fmin, f.precipitation_sum AS fmm,
      f.precipitation_probability_max AS fchance, o.temperature_max AS omax, o.temperature_min AS omin, o.precipitation_sum AS omm
    FROM summary_forecast_day_by_lead f JOIN observed_day o ON o.place_id = f.place_id AND o.date = CAST(f.date AS VARCHAR)
    WHERE f.place_id = ${id} AND CAST(f.date AS DATE) >= ${TODAY} - INTERVAL ${days} DAY AND CAST(f.date AS DATE) < ${TODAY})`;
  leads(el, joined);
  reliability(el, id);
  monthly(el, id);
  misses(el, joined);
  rainDays(el, joined);
}

async function leads(el, joined) {
  try {
    const rows = await q(`SELECT lead_days AS lead, COUNT(*) AS n,
        AVG(ABS(fmax - omax)) AS max_mae, AVG(fmax - omax) AS max_bias, AVG(ABS(fmin - omin)) AS min_mae, AVG(fmin - omin) AS min_bias,
        AVG(CASE WHEN ABS(fmax - omax) <= 2 THEN 1.0 ELSE 0.0 END) AS within2
      FROM ${joined} WHERE omax IS NOT NULL AND fmax IS NOT NULL GROUP BY lead_days ORDER BY lead_days`);
    if (!rows.length) { el.querySelector('#leadChart').innerHTML = '<p class="muted small">No checked days in this period yet.</p>'; return; }
    const long = rows.flatMap((r) => [{ lead: r.lead, what: 'High', v: r.max_mae, n: r.n }, { lead: r.lead, what: 'Low', v: r.min_mae, n: r.n }]);
    el.querySelector('#leadLegend').innerHTML = legend([{ label: 'High', color: 'var(--series-2)', kind: 'box' }, { label: 'Low', color: 'var(--series-1)', kind: 'box' }]);
    draw(el.querySelector('#leadChart'), (Plot, width, c) => Plot.plot({
      ...base(width, 220, c), fx: { label: 'Days ahead', axis: 'bottom', padding: 0.15, tickFormat: (d) => (d === 0 ? 'Same day' : String(d)) },
      y: { grid: true, label: 'Average miss, °C' },
      marks: [
        Plot.barY(long, { fx: 'lead', x: 'what', y: 'v', fill: (d) => (d.what === 'High' ? c.temp : c.rain), rx: 2, inset: 1 }),
        Plot.ruleY([0], { stroke: c.grid }),
        Plot.tip(long, Plot.pointer({ fx: 'lead', x: 'what', y: 'v', title: (d) => `${d.what}, ${d.lead} day${d.lead === 1 ? '' : 's'} ahead: off by ${num(d.v)}° on average (${d.n} days)`, fill: c.surface })),
      ],
      x: { axis: null },
      marginBottom: 34,
    }));
    el.querySelector('#leadTable').innerHTML = `<table class="small"><tr><th>Days ahead</th><th class="num">Days</th><th class="num">High miss</th><th class="num">High bias</th><th class="num">Within 2°</th><th class="num">Low miss</th><th class="num">Low bias</th></tr>
      ${rows.map((r) => `<tr><td>${r.lead === 0 ? 'Same day' : r.lead}</td><td class="num">${r.n}</td><td class="num">${num(r.max_mae)}°</td><td class="num">${r.max_bias >= 0 ? '+' : ''}${num(r.max_bias)}°</td>
        <td class="num">${pct(r.within2 * 100)}</td><td class="num">${num(r.min_mae)}°</td><td class="num">${r.min_bias >= 0 ? '+' : ''}${num(r.min_bias)}°</td></tr>`).join('')}</table>
      <p class="small muted">Bias above zero: forecasts ran warm.</p>`;
  } catch (e) { cardError(el.querySelector('#leadChart'), e); }
}

async function reliability(el, id) {
  try {
    const rows = await q(`SELECT lead, chance_bucket, SUM(hours)::DOUBLE AS hours, SUM(wet_hours) * 100.0 / SUM(hours) AS wet,
        SUM(mean_chance * hours) / SUM(hours) AS chance
      FROM summary_rain_reliability WHERE place_id = ${id} GROUP BY lead, chance_bucket HAVING SUM(hours) >= 10 ORDER BY lead, chance_bucket`);
    if (!rows.length) { el.querySelector('#relChart').innerHTML = '<p class="muted small">Not enough checked hours yet.</p>'; return; }
    const leadsOrder = ['1-6 h', '7-24 h', '25-48 h'];
    const colorOf = (c, l) => c.s[[0, 2, 6][leadsOrder.indexOf(l)] ?? 0];
    el.querySelector('#relLegend').innerHTML = legend(leadsOrder.map((l, i) => ({ label: `${l} ahead`, color: `var(--series-${[1, 3, 7][i]})` })));
    draw(el.querySelector('#relChart'), (Plot, width, c) => Plot.plot({
      ...base(Math.min(width, 520), Math.min(width, 520) * 0.8, c),
      x: { domain: [0, 100], label: 'Forecast rain chance, %', grid: true }, y: { domain: [0, 100], label: 'It rained, % of hours', grid: true },
      marks: [
        Plot.line([[0, 0], [100, 100]], { stroke: c.muted, strokeDasharray: '4,3' }),
        Plot.line(rows, { x: 'chance', y: 'wet', z: 'lead', stroke: (r) => colorOf(c, r.lead), strokeWidth: 2 }),
        Plot.dot(rows, { x: 'chance', y: 'wet', fill: (r) => colorOf(c, r.lead), r: 4, stroke: c.surface, strokeWidth: 2 }),
        Plot.tip(rows, Plot.pointer({ x: 'chance', y: 'wet', title: (r) => `${r.lead} ahead, forecast ${pct(r.chance)}: rained ${pct(r.wet)} of ${r.hours} hours`, fill: c.surface })),
      ],
    }));
  } catch (e) { cardError(el.querySelector('#relChart'), e); }
}

async function monthly(el, id) {
  try {
    const rows = await q(`SELECT month, lead_max_h AS lead, SUM(hours)::DOUBLE AS hours, SUM(temp_mae * hours) / SUM(hours) AS mae,
        SUM(rain_right * hours) / SUM(hours) AS rain_right
      FROM summary_hourly_error_by_lead WHERE place_id = ${id} AND lead_max_h IN (6, 24, 48, 168) GROUP BY month, lead ORDER BY lead, month`);
    if (!rows.length) { el.querySelector('#monthChart').innerHTML = '<p class="muted small">Not enough checked hours yet.</p>'; return; }
    const names = { 6: 'Up to 6 h', 24: '12 to 24 h', 48: '1 to 2 days', 168: '4 to 7 days' };
    const slot = { 6: 0, 24: 2, 48: 6, 168: 1 };
    el.querySelector('#monthLegend').innerHTML = legend(Object.entries(names).map(([k, v]) => ({ label: `${v} ahead`, color: `var(--series-${slot[k] + 1})` })));
    const pts = rows.map((r) => ({ ...r, d: new Date(r.month + '-15T00:00:00Z') }));
    draw(el.querySelector('#monthChart'), (Plot, width, c) => Plot.plot({
      ...base(width, 240, c), x: { type: 'utc', label: null }, y: { grid: true, label: 'Average miss, °C', zero: true },
      marks: [
        Plot.lineY(pts, { x: 'd', y: 'mae', z: 'lead', stroke: (r) => c.s[slot[r.lead]], strokeWidth: 2 }),
        Plot.dot(pts, { x: 'd', y: 'mae', fill: (r) => c.s[slot[r.lead]], r: 3 }),
        Plot.tip(pts, Plot.pointer({ x: 'd', y: 'mae', title: (r) => `${dateLabel(r.month, { month: 'long', year: 'numeric' })}, ${names[r.lead]} ahead\nTemperature off by ${num(r.mae)}° on average\nRain or dry right ${pct(r.rain_right * 100)} of ${r.hours} hours`, fill: c.surface })),
      ],
    }));
  } catch (e) { cardError(el.querySelector('#monthChart'), e); }
}

async function misses(el, joined) {
  try {
    const rows = await q(`SELECT date, fmax, omax, fmm, omm, fmax - omax AS err FROM ${joined} WHERE lead_days = 1 AND omax IS NOT NULL ORDER BY ABS(fmax - omax) DESC LIMIT 10`);
    el.querySelector('#misses').innerHTML = rows.length ? `<table class="small"><tr><th>Day</th><th class="num">Forecast high</th><th class="num">Actual</th><th class="num">Off by</th><th class="num">Rain forecast</th><th class="num">Fell</th></tr>
      ${rows.map((r) => `<tr><td>${dateLabel(r.date)}</td><td class="num">${temp1(r.fmax)}</td><td class="num">${temp1(r.omax)}</td><td class="num">${r.err >= 0 ? '+' : ''}${num(r.err)}°</td><td class="num">${mm(r.fmm)}</td><td class="num">${mm(r.omm)}</td></tr>`).join('')}</table>`
      : '<p class="muted small">No checked days yet.</p>';
  } catch (e) { cardError(el.querySelector('#misses'), e); }
}

async function rainDays(el, joined) {
  try {
    const rows = await q(`SELECT lead_days AS lead, COUNT(*) AS n,
        SUM(CASE WHEN (fmm >= 1 OR fchance >= 50) AND omm >= 1 THEN 1 ELSE 0 END)::DOUBLE AS hit,
        SUM(CASE WHEN (fmm >= 1 OR fchance >= 50) AND omm < 1 THEN 1 ELSE 0 END)::DOUBLE AS false_alarm,
        SUM(CASE WHEN NOT (fmm >= 1 OR fchance >= 50) AND omm >= 1 THEN 1 ELSE 0 END)::DOUBLE AS missed,
        SUM(CASE WHEN NOT (fmm >= 1 OR fchance >= 50) AND omm < 1 THEN 1 ELSE 0 END)::DOUBLE AS dry_right
      FROM ${joined} WHERE omm IS NOT NULL GROUP BY lead_days ORDER BY lead_days`);
    el.querySelector('#rainDays').innerHTML = rows.length ? `<table class="small"><tr><th>Days ahead</th><th class="num">Right</th><th class="num">Rain called, it rained</th><th class="num">Rain called, stayed dry</th><th class="num">Missed rain</th></tr>
      ${rows.map((r) => `<tr><td>${r.lead === 0 ? 'Same day' : r.lead}</td><td class="num">${pct(((r.hit + r.dry_right) * 100) / r.n)}</td><td class="num">${r.hit}</td><td class="num">${r.false_alarm}</td><td class="num">${r.missed}</td></tr>`).join('')}</table>`
      : '<p class="muted small">No checked days yet.</p>';
  } catch (e) { cardError(el.querySelector('#rainDays'), e); }
}
