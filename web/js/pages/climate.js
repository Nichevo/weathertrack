// Home climate: heating and cooling degree days, sun and humidity, and your power use against them,
// from the phone's climate_day and energy_day tables.
import { esc, num, pct, dateLabel } from '../format.js';
import { today as todayAt } from '../format.js';
import { draw, base, legend } from '../charts.js';
import { placePicker, cardError } from '../app.js';
import { loadTable, q } from '../db.js';

export async function render(el, { now, place: p, isCurrent }) {
  // DuckDB's current_date needs its time zone extension; the place's own date is what we want anyway.
  const TODAY = `DATE '${todayAt(p.timezone)}'`;
  const hb = now.settings?.heatingBase ?? 18;
  const cb = now.settings?.coolingBase ?? 22;
  el.innerHTML = `
    <div class="row spread" style="margin-bottom:12px">
      <div><h1>Home climate · ${esc(p.name)}</h1><div class="muted small">Degree days use your phone's settings: heating below ${hb}°, cooling above ${cb}° (daily mean).</div></div>
      ${placePicker(now, p.id)}
    </div>
    <p class="progress" id="prog">Loading…</p>
    <div class="grid">
      <div class="card span-12"><h2>Heating and cooling need, month by month</h2><div id="ddLegend"></div><div class="chart" id="dd"></div></div>
      <div class="card span-6"><h2>Sunshine</h2><div class="chart" id="sun"></div></div>
      <div class="card span-6"><h2>Humidity</h2><div class="chart" id="hum"></div></div>
      <div class="card span-6"><h2>Power use against heating need</h2><div id="fit"></div><div class="chart" id="scatter"></div></div>
      <div class="card span-6"><h2>Same month, year on year</h2><div class="scroll" id="yoy"></div></div>
    </div>`;
  const prog = el.querySelector('#prog');
  try { await loadTable('climate_day'); } catch (e) { return cardError(prog, e); }
  let energy = true;
  try { await loadTable('energy_day'); } catch { energy = false; }
  if (!isCurrent()) return;
  prog.textContent = '';
  const id = Number(p.id);
  const daily = `(SELECT CAST(date AS DATE) AS day, *, GREATEST(${hb} - temperature_mean, 0) AS hdd, GREATEST(temperature_mean - ${cb}, 0) AS cdd
    FROM climate_day WHERE place_id = ${id} AND temperature_mean IS NOT NULL)`;
  try {
    const months = await q(`SELECT CAST(date_trunc('month', day) AS VARCHAR) AS m, SUM(hdd) AS hdd, SUM(cdd) AS cdd, SUM(sunshine_duration) / 3600 AS sun,
        AVG(relative_humidity_mean) AS hum, AVG(dew_point_mean) AS dew, COUNT(*) AS days
      FROM ${daily} WHERE day >= date_trunc('month', ${TODAY}) - INTERVAL 35 MONTH GROUP BY m ORDER BY m`);
    if (!months.length) { prog.textContent = 'No home climate days yet for this place.'; return; }
    const pts = months.map((r) => ({ ...r, d: new Date(r.m.slice(0, 10) + 'T00:00:00Z') }));
    const end = (d) => new Date(Date.UTC(d.getUTCFullYear(), d.getUTCMonth() + 1, 1));
    const mid = (d) => new Date((d.getTime() + end(d).getTime()) / 2);
    const label = (r) => dateLabel(r.m.slice(0, 10), { month: 'long', year: 'numeric' });
    el.querySelector('#ddLegend').innerHTML = legend([{ label: 'Heating degree days', color: 'var(--series-1)', kind: 'box' }, { label: 'Cooling degree days', color: 'var(--series-2)', kind: 'box' }]);
    draw(el.querySelector('#dd'), (Plot, width, c) => Plot.plot({
      ...base(width, 240, c), x: { type: 'utc', label: null }, y: { grid: true, label: 'Degree days' },
      marks: [
        Plot.rectY(pts, { x1: 'd', x2: (r) => mid(r.d), y: 'hdd', fill: c.rain, inset: 1, rx: 2 }),
        Plot.rectY(pts, { x1: (r) => mid(r.d), x2: (r) => end(r.d), y: 'cdd', fill: c.temp, inset: 1, rx: 2 }),
        Plot.ruleY([0], { stroke: c.grid }),
        Plot.tip(pts, Plot.pointerX({ x: (r) => mid(r.d), y: 'hdd', title: (r) => `${label(r)}${r.days < 28 ? ` (${r.days} days)` : ''}\nHeating ${num(r.hdd, 0)} degree days\nCooling ${num(r.cdd, 0)} degree days`, fill: c.surface })),
      ],
    }));
    draw(el.querySelector('#sun'), (Plot, width, c) => Plot.plot({
      ...base(width, 200, c), x: { type: 'utc', label: null }, y: { grid: true, label: 'Hours of sun' },
      marks: [
        Plot.rectY(pts, { x1: 'd', x2: (r) => end(r.d), y: 'sun', fill: c.s[3], inset: 1, rx: 2 }),
        Plot.ruleY([0], { stroke: c.grid }),
        Plot.tip(pts, Plot.pointerX({ x: (r) => mid(r.d), y: 'sun', title: (r) => `${label(r)}: ${num(r.sun, 0)} h of sun`, fill: c.surface })),
      ],
    }));
    draw(el.querySelector('#hum'), (Plot, width, c) => Plot.plot({
      ...base(width, 200, c), x: { type: 'utc', label: null }, y: { grid: true, label: 'Mean humidity, %' },
      marks: [
        Plot.lineY(pts, { x: (r) => mid(r.d), y: 'hum', stroke: c.s[2], strokeWidth: 2 }),
        Plot.dot(pts, { x: (r) => mid(r.d), y: 'hum', fill: c.s[2], r: 3 }),
        Plot.tip(pts, Plot.pointerX({ x: (r) => mid(r.d), y: 'hum', title: (r) => `${label(r)}: humidity ${pct(r.hum)}, dew point ${num(r.dew)}°`, fill: c.surface })),
      ],
    }));
    const yoy = await q(`WITH m AS (SELECT year(day) AS y, month(day) AS mo, SUM(hdd) AS hdd, SUM(cdd) AS cdd FROM ${daily} GROUP BY y, mo)
      SELECT mo, MAX(CASE WHEN y = year(${TODAY}) THEN hdd END) AS this_h, MAX(CASE WHEN y = year(${TODAY}) - 1 THEN hdd END) AS last_h,
        AVG(CASE WHEN y < year(${TODAY}) THEN hdd END) AS avg_h, MAX(CASE WHEN y = year(${TODAY}) THEN cdd END) AS this_c,
        MAX(CASE WHEN y = year(${TODAY}) - 1 THEN cdd END) AS last_c, MIN(y) AS since
      FROM m GROUP BY mo ORDER BY mo`);
    const MONTHS = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec'];
    const n0 = (v) => (v == null ? '–' : num(v, 0));
    el.querySelector('#yoy').innerHTML = `<table class="small"><tr><th>Month</th><th class="num">Heating this year</th><th class="num">Last year</th><th class="num">Average</th><th class="num">Cooling this year</th><th class="num">Last year</th></tr>
      ${yoy.map((r) => `<tr><td>${MONTHS[r.mo - 1]}</td><td class="num">${n0(r.this_h)}</td><td class="num">${n0(r.last_h)}</td><td class="num muted">${n0(r.avg_h)}</td><td class="num">${n0(r.this_c)}</td><td class="num">${n0(r.last_c)}</td></tr>`).join('')}</table>
      <p class="small muted">Average over every earlier year stored (from ${yoy[0]?.since ?? '–'}).</p>`;
  } catch (e) { cardError(el.querySelector('#dd'), e); }

  if (!energy) { el.querySelector('#fit').innerHTML = '<p class="muted small">No power use imported. Import a CSV of daily kWh in the app (Home tab).</p>'; return; }
  try {
    const pts = await q(`SELECT CAST(d.day AS VARCHAR) AS day, d.hdd, d.cdd, d.temperature_mean AS t, e.kwh FROM ${daily} d JOIN energy_day e ON CAST(e.date AS DATE) = d.day ORDER BY d.day`);
    if (pts.length < 5) { el.querySelector('#fit').innerHTML = '<p class="muted small">Not enough days with both power use and weather yet.</p>'; return; }
    const fit = (await q(`SELECT regr_slope(kwh, hdd) AS slope, regr_intercept(kwh, hdd) AS base, regr_r2(kwh, hdd) AS r2, COUNT(*) AS n
      FROM (SELECT d.hdd, e.kwh FROM ${daily} d JOIN energy_day e ON CAST(e.date AS DATE) = d.day)`))[0];
    el.querySelector('#fit').innerHTML = `<p class="small">About <b>${num(fit.base)} kWh</b> a day plus <b>${num(fit.slope, 2)} kWh</b> for each heating degree day
      (fits ${pct(fit.r2 * 100)} of the day-to-day change, ${fit.n} days).</p>`;
    draw(el.querySelector('#scatter'), (Plot, width, c) => Plot.plot({
      ...base(width, 260, c), x: { label: 'Heating degree days', grid: true }, y: { label: 'kWh', grid: true },
      marks: [
        Plot.dot(pts, { x: 'hdd', y: 'kwh', fill: c.rain, r: 3, fillOpacity: 0.6 }),
        Plot.linearRegressionY(pts, { x: 'hdd', y: 'kwh', stroke: c.text, strokeWidth: 1.5 }),
        Plot.tip(pts, Plot.pointer({ x: 'hdd', y: 'kwh', title: (r) => `${dateLabel(r.day)}: ${num(r.kwh)} kWh, mean ${num(r.t)}°, ${num(r.hdd)} heating degree days`, fill: c.surface })),
      ],
    }));
  } catch (e) { cardError(el.querySelector('#fit'), e); }
}
