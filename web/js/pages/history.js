// History: year-on-year, build-up charts and climate since 1940, from the phone's observed_day table
// (Open-Meteo's archive, back to 1940 for every saved place), and humidity from climate_day (back to 1991). Worked out here with DuckDB.
import { esc, temp1, pct, mm, dateLabel, today as todayAt } from '../format.js';
import { draw, base, legend } from '../charts.js';
import { placePicker, cardError } from '../app.js';
import { loadTable, q } from '../db.js';

const MONTHS = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec'];

export async function render(el, { now, place: p, isCurrent }) {
  const yearNow = Number(todayAt(p.timezone).slice(0, 4));
  const year = Number(new URLSearchParams(location.hash.split('?')[1] || '').get('year')) || yearNow;
  el.innerHTML = `
    <div class="row spread" style="margin-bottom:12px">
      <div><h1>History · ${esc(p.name)}</h1><div class="muted small">Daily weather from Open-Meteo's archive (ERA5 reanalysis). "Normal" is 1991–2020.</div></div>
      <div class="row">${placePicker(now, p.id)}<select id="year" aria-label="Year"></select></div>
    </div>
    <p class="progress" id="prog">Loading the daily history…</p>
    <div class="grid">
      <div class="card span-6"><h2>Rain so far this year</h2><div id="rainLegend"></div><div class="chart" id="rainBuild"></div></div>
      <div class="card span-6"><h2>Daily temperature against normal</h2><div id="tempLegend"></div><div class="chart" id="tempBand"></div></div>
      <div class="card span-12"><h2>Daily humidity against normal</h2><div id="humLegend"></div><div class="chart" id="humBand"><p class="muted small">Loading…</p></div></div>
      <div class="card span-8"><h2>Month by month</h2><div class="scroll" id="months"></div></div>
      <div class="card span-4"><h2>Records</h2><div id="records"></div></div>
      <div class="card span-12"><h2>Climate since 1940</h2><div id="climLegend"></div><div class="chart" id="annualTemp"></div><div class="chart" id="annualRain"></div></div>
    </div>`;
  const prog = el.querySelector('#prog');
  try {
    await loadTable('observed_day', {}, (d, n) => { prog.textContent = `Loading the daily history… ${d}/${n}`; });
  } catch (e) { return cardError(prog, e); }
  if (!isCurrent()) return;
  const id = Number(p.id);
  const years = await q(`SELECT DISTINCT CAST(substr(date,1,4) AS INT) AS y FROM observed_day WHERE place_id = ${id} ORDER BY y DESC`);
  if (!years.length) { prog.textContent = 'No history for this place yet. The phone downloads it in the background (newest years first).'; return; }
  prog.textContent = `${years.at(-1).y} to ${years[0].y}, ${years.length} years.`;
  const sel = el.querySelector('#year');
  sel.innerHTML = years.map(({ y }) => `<option ${y === year ? 'selected' : ''}>${y}</option>`).join('');
  sel.onchange = () => { location.hash = `#history?year=${sel.value}`; };

  const d = `(SELECT CAST(date AS DATE) AS day, CAST(substr(date,1,4) AS INT) AS y, dayofyear(CAST(date AS DATE)) AS doy, * EXCLUDE (date)
              FROM observed_day WHERE place_id = ${id})`;
  rainBuild(el, d, year);
  tempBand(el, d, year);
  const humid = humidity(el, id, year);
  months(el, d, year, humid);
  records(el, d, year);
  annual(el, d);
}

async function rainBuild(el, d, year) {
  try {
    const cum = `(SELECT y, doy, SUM(COALESCE(precipitation_sum, 0)) OVER (PARTITION BY y ORDER BY doy) AS cum FROM ${d})`;
    const band = await q(`SELECT doy, quantile_cont(cum, 0.1) AS lo, median(cum) AS mid, quantile_cont(cum, 0.9) AS hi
      FROM ${cum} WHERE y BETWEEN 1991 AND 2020 AND doy <= 365 GROUP BY doy ORDER BY doy`);
    const lines = await q(`SELECT y, doy, cum FROM ${cum} WHERE y IN (${year}, ${year - 1}) AND doy <= 366 ORDER BY y, doy`);
    const ref = (doy) => new Date(Date.UTC(2001, 0, doy));
    el.querySelector('#rainLegend').innerHTML = legend([
      { label: String(year), color: 'var(--series-1)' }, { label: String(year - 1), color: 'var(--series-3)' },
      { label: 'Normal (middle), 8 in 10 years in the band', color: 'var(--text-secondary)', kind: 'dash' },
    ]);
    const pts = lines.map((r) => ({ ...r, d: ref(r.doy) }));
    const bandPts = band.map((r) => ({ ...r, d: ref(r.doy) }));
    draw(el.querySelector('#rainBuild'), (Plot, width, c) => Plot.plot({
      ...base(width, 260, c), x: { type: 'utc', label: null, tickFormat: '%b' }, y: { grid: true, label: 'mm' },
      marks: [
        Plot.areaY(bandPts, { x: 'd', y1: 'lo', y2: 'hi', fill: c.muted, fillOpacity: 0.15 }),
        Plot.lineY(bandPts, { x: 'd', y: 'mid', stroke: c.muted, strokeDasharray: '4,3', strokeWidth: 1.5 }),
        Plot.lineY(pts, { x: 'd', y: 'cum', z: 'y', stroke: (r) => (r.y === year ? c.rain : c.s[2]), strokeWidth: 2 }),
        Plot.tip(pts, Plot.pointerX({ x: 'd', y: 'cum', title: (r) => `${r.y} to ${dateLabel(r.d.toISOString().slice(0, 10), { day: 'numeric', month: 'short' })}: ${mm(r.cum)}`, fill: c.surface })),
      ],
    }));
  } catch (e) { cardError(el.querySelector('#rainBuild'), e); }
}

async function tempBand(el, d, year) {
  try {
    const smooth = `(SELECT y, doy, AVG(temperature_mean) OVER (PARTITION BY y ORDER BY doy ROWS BETWEEN 3 PRECEDING AND 3 FOLLOWING) AS t FROM ${d})`;
    const band = await q(`SELECT doy, quantile_cont(t, 0.1) AS lo, median(t) AS mid, quantile_cont(t, 0.9) AS hi
      FROM ${smooth} WHERE y BETWEEN 1991 AND 2020 AND doy <= 365 GROUP BY doy ORDER BY doy`);
    const line = await q(`SELECT doy, temperature_mean AS t, temperature_max AS hi, temperature_min AS lo FROM ${d} WHERE y = ${year} ORDER BY doy`);
    const ref = (doy) => new Date(Date.UTC(2001, 0, doy));
    el.querySelector('#tempLegend').innerHTML = legend([
      { label: `${year} daily mean`, color: 'var(--series-2)' },
      { label: 'Normal (7-day smoothed), 8 in 10 years in the band', color: 'var(--text-secondary)', kind: 'dash' },
    ]);
    const pts = line.map((r) => ({ ...r, d: ref(r.doy) }));
    const bandPts = band.map((r) => ({ ...r, d: ref(r.doy) }));
    draw(el.querySelector('#tempBand'), (Plot, width, c) => Plot.plot({
      ...base(width, 260, c), x: { type: 'utc', label: null, tickFormat: '%b' }, y: { grid: true, label: '°C' },
      marks: [
        Plot.areaY(bandPts, { x: 'd', y1: 'lo', y2: 'hi', fill: c.muted, fillOpacity: 0.15 }),
        Plot.lineY(bandPts, { x: 'd', y: 'mid', stroke: c.muted, strokeDasharray: '4,3', strokeWidth: 1.5 }),
        Plot.lineY(pts, { x: 'd', y: 't', stroke: c.temp, strokeWidth: 1.5 }),
        Plot.tip(pts, Plot.pointerX({ x: 'd', y: 't', title: (r) => `${dateLabel(r.d.toISOString().slice(0, 10), { day: 'numeric', month: 'short' })} ${year}: mean ${temp1(r.t)}, ${temp1(r.lo)} to ${temp1(r.hi)}`, fill: c.surface })),
      ],
    }));
  } catch (e) { cardError(el.querySelector('#tempBand'), e); }
}

/** Draws the year's humidity against normal. Gives each month's average, this year and normal, for the table. */
async function humidity(el, id, year) {
  const box = el.querySelector('#humBand');
  try {
    await loadTable('climate_day');
    const d = `(SELECT CAST(date AS DATE) AS day, CAST(substr(date,1,4) AS INT) AS y, dayofyear(CAST(date AS DATE)) AS doy, relative_humidity_mean AS hum, dew_point_mean AS dew
      FROM climate_day WHERE place_id = ${id} AND relative_humidity_mean IS NOT NULL)`;
    const line = await q(`SELECT doy, hum, dew FROM ${d} WHERE y = ${year} ORDER BY doy`);
    const band = await q(`SELECT doy, quantile_cont(h, 0.1) AS lo, median(h) AS mid, quantile_cont(h, 0.9) AS hi
      FROM (SELECT y, doy, AVG(hum) OVER (PARTITION BY y ORDER BY doy ROWS BETWEEN 3 PRECEDING AND 3 FOLLOWING) AS h FROM ${d})
      WHERE y BETWEEN 1991 AND 2020 AND doy <= 365 GROUP BY doy ORDER BY doy`);
    if (!box.isConnected) return null;
    if (!line.length) {
      box.innerHTML = `<p class="muted small">No humidity stored for ${year} here. It starts in 1991, and the phone downloads it in the background.</p>`;
    } else {
      const ref = (doy) => new Date(Date.UTC(2001, 0, doy));
      el.querySelector('#humLegend').innerHTML = legend([
        { label: `${year} daily mean`, color: 'var(--series-3)' },
        ...(band.length ? [{ label: 'Normal (7-day smoothed), 8 in 10 years in the band', color: 'var(--text-secondary)', kind: 'dash' }] : []),
      ]);
      const pts = line.map((r) => ({ ...r, d: ref(r.doy) }));
      const bandPts = band.map((r) => ({ ...r, d: ref(r.doy) }));
      draw(box, (Plot, width, c) => Plot.plot({
        ...base(width, 260, c), x: { type: 'utc', label: null, tickFormat: '%b' }, y: { grid: true, label: '%' },
        marks: [
          Plot.areaY(bandPts, { x: 'd', y1: 'lo', y2: 'hi', fill: c.muted, fillOpacity: 0.15 }),
          Plot.lineY(bandPts, { x: 'd', y: 'mid', stroke: c.muted, strokeDasharray: '4,3', strokeWidth: 1.5 }),
          Plot.lineY(pts, { x: 'd', y: 'hum', stroke: c.s[2], strokeWidth: 1.5 }),
          Plot.tip(pts, Plot.pointerX({ x: 'd', y: 'hum', title: (r) => `${dateLabel(r.d.toISOString().slice(0, 10), { day: 'numeric', month: 'short' })} ${year}: humidity ${pct(r.hum)}, dew point ${temp1(r.dew)}`, fill: c.surface })),
        ],
      }));
    }
    const rows = await q(`SELECT month(day) AS mo, AVG(CASE WHEN y = ${year} THEN hum END) AS hum, AVG(CASE WHEN y BETWEEN 1991 AND 2020 THEN hum END) AS norm FROM ${d} GROUP BY mo`);
    return new Map(rows.map((r) => [r.mo, r]));
  } catch (e) { if (box.isConnected) cardError(box, e); return null; }
}

async function months(el, d, year, humid) {
  try {
    const rows = await q(`
      WITH m AS (SELECT y, month(day) AS mo, SUM(precipitation_sum) AS rain, AVG(temperature_mean) AS t, AVG(temperature_max) AS tmax,
                   AVG(temperature_min) AS tmin, SUM(sunshine_duration) / 3600 AS sun, COUNT(*) AS days FROM ${d} GROUP BY y, mo)
      SELECT mo,
        MAX(CASE WHEN y = ${year} THEN rain END) AS rain, MAX(CASE WHEN y = ${year - 1} THEN rain END) AS rain_prev,
        AVG(CASE WHEN y BETWEEN 1991 AND 2020 THEN rain END) AS rain_norm,
        MAX(CASE WHEN y = ${year} THEN t END) AS t, MAX(CASE WHEN y = ${year - 1} THEN t END) AS t_prev,
        AVG(CASE WHEN y BETWEEN 1991 AND 2020 THEN t END) AS t_norm,
        MAX(CASE WHEN y = ${year} THEN sun END) AS sun, AVG(CASE WHEN y BETWEEN 1991 AND 2020 THEN sun END) AS sun_norm,
        MAX(CASE WHEN y = ${year} THEN days END) AS days
      FROM m GROUP BY mo ORDER BY mo`);
    const hum = (await humid) || new Map(); // empty when there is none stored
    const diff = (a, b, f) => (a == null || b == null ? '' : `<span class="muted small"> (${a - b >= 0 ? '+' : ''}${f(a - b)})</span>`);
    el.querySelector('#months').innerHTML = `<table>
      <tr><th>Month</th><th class="num">Rain ${year}</th><th class="num">${year - 1}</th><th class="num">Normal</th>
        <th class="num">Mean ${year}</th><th class="num">${year - 1}</th><th class="num">Normal</th><th class="num">Sun ${year}</th><th class="num">Normal</th>
        ${hum.size ? `<th class="num">Humidity ${year}</th><th class="num">Normal</th>` : ''}</tr>
      ${rows.map((r) => `<tr><td>${MONTHS[r.mo - 1]}${r.days && r.days < 28 ? ` <span class="muted small">(${r.days} days)</span>` : ''}</td>
        <td class="num">${mm(r.rain)}</td><td class="num">${mm(r.rain_prev)}</td><td class="num muted">${mm(r.rain_norm)}</td>
        <td class="num">${temp1(r.t)}${diff(r.t, r.t_norm, (v) => v.toFixed(1))}</td><td class="num">${temp1(r.t_prev)}</td><td class="num muted">${temp1(r.t_norm)}</td>
        <td class="num">${r.sun != null ? Math.round(r.sun) + ' h' : '–'}</td><td class="num muted">${r.sun_norm != null ? Math.round(r.sun_norm) + ' h' : '–'}</td>
        ${hum.size ? `<td class="num">${pct(hum.get(r.mo)?.hum)}</td><td class="num muted">${pct(hum.get(r.mo)?.norm)}</td>` : ''}</tr>`).join('')}
    </table>`;
  } catch (e) { cardError(el.querySelector('#months'), e); }
}

async function records(el, d, year) {
  try {
    const one = async (label, sql) => {
      const r = (await q(sql))[0];
      return r ? `<tr><td>${label}</td><td class="num">${r.v}</td><td class="small muted">${dateLabel(String(r.day).slice(0, 10), { day: 'numeric', month: 'short', year: 'numeric' })}</td></tr>` : '';
    };
    const fmt = (col, f, dir, where = '') => `SELECT ${f} AS v, CAST(day AS VARCHAR) AS day FROM ${d} WHERE ${col} IS NOT NULL ${where} ORDER BY ${col} ${dir} LIMIT 1`;
    const rows = await Promise.all([
      one('Hottest day', fmt('temperature_max', "printf('%.1f°', temperature_max)", 'DESC')),
      one('Coldest night', fmt('temperature_min', "printf('%.1f°', temperature_min)", 'ASC')),
      one('Wettest day', fmt('precipitation_sum', "printf('%.0f mm', precipitation_sum)", 'DESC')),
      one('Strongest gust', fmt('wind_gusts_max', "printf('%.0f km/h', wind_gusts_max)", 'DESC')),
      one(`Hottest in ${year}`, fmt('temperature_max', "printf('%.1f°', temperature_max)", 'DESC', `AND y = ${year}`)),
      one(`Coldest in ${year}`, fmt('temperature_min', "printf('%.1f°', temperature_min)", 'ASC', `AND y = ${year}`)),
      one(`Wettest in ${year}`, fmt('precipitation_sum', "printf('%.0f mm', precipitation_sum)", 'DESC', `AND y = ${year}`)),
    ]);
    el.querySelector('#records').innerHTML = `<table>${rows.join('')}</table>`;
  } catch (e) { cardError(el.querySelector('#records'), e); }
}

async function annual(el, d) {
  try {
    const rows = await q(`SELECT y, AVG(temperature_mean) AS t, SUM(precipitation_sum) AS rain, COUNT(*) AS days FROM ${d} GROUP BY y HAVING COUNT(*) >= 360 ORDER BY y`);
    const rolled = rows.map((r, i) => {
      const win = rows.slice(Math.max(0, i - 9), i + 1);
      return { ...r, d: new Date(Date.UTC(r.y, 6, 1)), roll: win.length >= 10 ? win.reduce((s, x) => s + x.t, 0) / win.length : null };
    });
    el.querySelector('#climLegend').innerHTML = legend([
      { label: 'Yearly mean temperature', color: 'var(--series-2)', kind: 'box' }, { label: '10-year average', color: 'var(--series-2)' },
    ]);
    draw(el.querySelector('#annualTemp'), (Plot, width, c) => Plot.plot({
      ...base(width, 220, c), x: { type: 'utc', label: null }, y: { grid: true, label: '°C', nice: true },
      marks: [
        Plot.dot(rolled, { x: 'd', y: 't', fill: c.temp, r: 3, fillOpacity: 0.6 }),
        Plot.lineY(rolled.filter((r) => r.roll != null), { x: 'd', y: 'roll', stroke: c.temp, strokeWidth: 2 }),
        Plot.tip(rolled, Plot.pointerX({ x: 'd', y: 't', title: (r) => `${r.y}: mean ${temp1(r.t)}${r.roll != null ? `, 10-year ${temp1(r.roll)}` : ''}\nRain ${mm(r.rain)}`, fill: c.surface })),
      ],
    }));
    draw(el.querySelector('#annualRain'), (Plot, width, c) => Plot.plot({
      ...base(width, 160, c), x: { type: 'utc', label: null }, y: { grid: true, label: 'Rain, mm per year' },
      marks: [
        Plot.rectY(rolled, { x1: (r) => new Date(Date.UTC(r.y, 0, 1)), x2: (r) => new Date(Date.UTC(r.y + 1, 0, 1)), y: 'rain', fill: c.rain, inset: 1, rx: 2 }),
        Plot.ruleY([0], { stroke: c.grid }),
        Plot.tip(rolled, Plot.pointerX({ x: 'd', y: 'rain', title: (r) => `${r.y}: ${mm(r.rain)}`, fill: c.surface })),
      ],
    }));
  } catch (e) { cardError(el.querySelector('#annualTemp'), e); }
}
