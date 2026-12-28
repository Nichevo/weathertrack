// What Today's values mean, and the comfort map. The phone works all of this out (core TodayExtras.kt)
// and sends it in now.json, so the words and the numbers here are the app's own: `scales` once, and
// `explain` and `comfort` for each place. A phone on an older version sends none of them, and these
// cards then stay away.
import { esc, temp, pct, time, dayTime } from './format.js';
import { draw, base } from './charts.js';

/** Colours come from now.json, so only a plain hex colour is ever put into a style. */
const colour = (c) => (/^#[0-9a-f]{6}$/i.test(c || '') ? c : 'transparent');

// ---- The values you can open ----

/** A button for each value the phone has a reading for. */
export function explainChips(now, p) {
  const scales = Object.fromEntries((now.scales || []).map((s) => [s.key, s]));
  const items = (p.explain || []).filter((e) => scales[e.key]);
  if (!items.length) return '';
  return `<div class="explain-chips">${items.map((e) => {
    const s = scales[e.key];
    const band = s.bands[e.band] || {};
    return `<button type="button" class="explain-chip" data-explain="${esc(e.key)}" title="What ${esc(s.title.toLowerCase())} means">
      <i class="swatch" style="background:${colour(band.colour)}"></i><span class="muted">${esc(s.chip)}</span> <b>${esc(e.text)}</b> <span>${esc(band.name || '')}</span></button>`;
  }).join('')}</div>`;
}

/** Opens the explainer when one of [el]'s value buttons is pressed. */
export function wireExplain(el, now, p) {
  el.querySelectorAll('[data-explain]').forEach((b) => { b.onclick = () => openExplain(now, p, b.dataset.explain); });
}

function scaleBar(s, e) {
  const n = s.bands.length;
  return `<div class="scale" role="img" aria-label="${esc(s.title)} scale: ${esc(e.text)}, ${esc(s.bands[e.band]?.name || '')}">
    <div class="scale-mark" style="left:${Math.max(0, Math.min(1, Number(e.pos) || 0)) * 100}%"></div>
    <div class="scale-bar">${s.bands.map((b, i) => `<i style="background:${colour(b.colour)}" class="${i === e.band ? 'on' : ''}" title="${esc(b.name)}: ${esc(b.range)}"></i>`).join('')}</div>
    <div class="scale-ticks">${s.bands.slice(1).map((b, i) => `<span style="left:${((i + 1) / n) * 100}%">${esc(b.from ?? '')}</span>`).join('')}</div>
  </div>`;
}

/** How many of the compared days fell in each step, with today's picked out. */
function histogram(h) {
  const max = Math.max(1, ...h.bins);
  const at = ((h.bin + 0.5) / h.bins.length) * 100;
  return `<div class="hist" role="img" aria-label="${esc(h.text)}">
    <div class="hist-bars">${h.bins.map((n, i) => `<i class="${i === h.bin ? 'on' : ''}" style="height:${Math.max((n / max) * 100, i === h.bin ? 6 : n > 0 ? 3 : 0)}%" title="${n} day${n === 1 ? '' : 's'}"></i>`).join('')}</div>
    <div class="hist-axis"><span>${at > 18 ? esc(h.low) : ''}</span><b style="left:${at}%">${esc(h.value)}</b><span>${at < 82 ? esc(h.high) : ''}</span></div>
  </div>`;
}

function explainBody(now, p, key) {
  const scales = now.scales || [];
  const s = scales.find((x) => x.key === key);
  const e = (p.explain || []).find((x) => x.key === key);
  if (!s || !e) return '';
  const band = s.bands[e.band] || {};
  const others = (p.explain || []).filter((x) => scales.some((y) => y.key === x.key));
  const when = p.fetchedAt ? `at ${time(p.fetchedAt / 1000, p.timezone)}` : 'now';
  return `
    <div class="row spread">
      <div class="explain-tabs">${others.map((x) => `<button type="button" data-explain="${esc(x.key)}" class="${x.key === key ? 'on' : ''}" ${x.key === key ? 'aria-current="true"' : ''}>${esc(scales.find((y) => y.key === x.key).chip)}</button>`).join('')}</div>
      <button type="button" data-close aria-label="Close">Close</button>
    </div>
    <div class="muted small" style="margin-top:14px">${esc(s.title)} · ${esc(p.name)}, ${esc(when)}</div>
    <div class="row" style="gap:10px"><span class="explain-value">${esc(e.text)}</span><i class="swatch big" style="background:${colour(band.colour)}"></i><b>${esc(band.name || '')}</b></div>
    <p>${esc(s.what)}</p>
    ${scaleBar(s, e)}
    ${e.forYou?.length ? `<div class="panel"><h3>For you</h3>${e.forYou.map((l) => `<p><b>${esc(l.label)}</b><br>${esc(l.text)}</p>`).join('')}</div>` : ''}
    ${e.history ? `<div class="panel"><h3>At this place</h3><p>${esc(e.history.text)}</p>${histogram(e.history)}
      <p class="small muted">From ${Number(e.history.days) || 0} days within 10 days of this date.</p></div>` : ''}
    ${e.sameAir?.length ? `<div class="panel"><h3>Why not just humidity %?</h3>
      <p>Humidity % changes with the temperature even when the moisture doesn't. In the next 24 hours this same air would read:</p>
      <div class="same-air">${e.sameAir.map((a) => `<div><b>${esc(a.humidity)}</b><span class="small muted">${esc(a.when)}</span></div>`).join('')}</div></div>` : ''}
    <details class="full-scale"><summary>See the full scale</summary>
      <table><tr><th></th><th>Step</th><th>What it's like</th><th class="num">Range</th></tr>
      ${s.bands.map((b, i) => `<tr class="${i === e.band ? 'on' : ''}"><td><i class="swatch" style="background:${colour(b.colour)}"></i></td>
        <td><b>${esc(b.name)}</b>${i === e.band ? ` <span class="small">· now, ${esc(e.text)}</span>` : ''}</td><td class="wrap">${esc(b.note)}</td><td class="num">${esc(b.range)}</td></tr>`).join('')}
      </table></details>`;
}

function openExplain(now, p, key) {
  let d = document.getElementById('explain');
  if (!d) {
    d = document.createElement('dialog');
    d.id = 'explain';
    d.className = 'explain';
    document.body.append(d);
    // A click on the dimmed page behind closes it.
    d.addEventListener('click', (ev) => { if (ev.target === d) d.close(); });
  }
  const show = (k) => {
    const open = d.querySelector('.full-scale')?.open;
    d.innerHTML = `<div class="explain-in">${explainBody(now, p, k)}</div>`;
    if (open) d.querySelector('.full-scale').open = true;
    d.querySelector('[data-close]')?.addEventListener('click', () => d.close());
    d.querySelectorAll('.explain-tabs [data-explain]').forEach((b) => { b.onclick = () => show(b.dataset.explain); });
  };
  show(key);
  if (!d.open) d.showModal();
}

// ---- The comfort map ----

// Humidity and dew point from each other (Magnus formula over water), as the app has it in Moisture.
const A = 17.62;
const B = 243.12;
const vapour = (dew) => 6.112 * Math.exp((A * dew) / (B + dew));
const humidity = (t, dew) => Math.max(0, Math.min(100, (100 * vapour(dew)) / vapour(t)));
const dewAt = (t, rh) => { const g = Math.log(rh / 100) + (A * t) / (B + t); return (B * g) / (A - g); };

const KEY = {
  line: (c) => `<svg width="18" height="10" aria-hidden="true"><line x1="1" y1="5" x2="17" y2="5" stroke="${c}" stroke-width="2" stroke-linecap="round"/></svg>`,
  up: '<svg width="12" height="12" viewBox="-6 -6 12 12" aria-hidden="true"><path d="M0,-4.5L4.5,3.5H-4.5Z" fill="none" stroke="currentColor" stroke-width="1.5"/></svg>',
  down: '<svg width="12" height="12" viewBox="-6 -6 12 12" aria-hidden="true"><path d="M0,4.5L4.5,-3.5H-4.5Z" fill="none" stroke="currentColor" stroke-width="1.5"/></svg>',
};

export function comfortCard(p) {
  const c = p.comfort;
  if (!c?.now) return '';
  const zone = p.timezone;
  const rows = [...(c.past || []), c.now, ...(c.next || [])];
  return `<div class="card span-12" id="comfort">
    <h2>Comfort map</h2>
    <div class="comfort">
      <div>
        <div class="legend">
          <span>${KEY.line('var(--text-secondary)')} Last 24 hours</span><span>${KEY.line('var(--series-2)')} Next 24 hours</span>
          ${c.chilly?.length ? `<span>${KEY.down} You tapped Chilly</span>` : ''}${c.warm?.length ? `<span>${KEY.up} You tapped Too warm</span>` : ''}
        </div>
        <div class="chart" id="comfortChart"></div>
      </div>
      <div>
        <div class="tile"><div class="value">${esc(c.head)}</div></div>
        <p>${esc(c.detail)}</p>
        ${(c.walks || []).map((w) => `<p><b>${esc(w.label)}</b><br>${esc(w.text)}</p>`).join('')}
        <p class="small muted">Across: temperature. Up: dew point, the moisture in the air. Dashed lines are humidity.
          The red area feels like ${temp(c.petLimit)} or more in the shade with a light breeze; sun makes it hotter. ${esc(c.note || '')}</p>
        <details><summary>Show as a table</summary><div class="scroll tall"><table class="small">
          <tr><th>When</th><th class="num">Temperature</th><th class="num">Dew point</th><th class="num">Humidity</th><th>What it's like</th></tr>
          ${rows.map((r) => `<tr class="${r === c.now ? 'on' : ''}"><td>${r === c.now ? 'Now' : dayTime(r[0], zone)}</td><td class="num">${temp(r[1])}</td><td class="num">${temp(r[2])}</td>
            <td class="num">${pct(humidity(r[1], r[2]))}</td><td>${esc(r[3])}</td></tr>`).join('')}
        </table></div></details>
      </div>
    </div>
  </div>`;
}

export function drawComfort(el, p) {
  const c = p.comfort;
  const box = el.querySelector('#comfortChart');
  if (!c?.now || !box) return;
  const zone = p.timezone;
  const point = (r, what) => ({ t: r[0], temp: r[1], dew: r[2], word: r[3], what });
  const here = point(c.now, 'Now');
  const past = [...(c.past || []).map((r) => point(r, 'past')), here];
  const next = [here, ...(c.next || []).map((r) => point(r, 'next'))];
  const taps = [...(c.chilly || []).map((r) => ({ temp: r[0], dew: r[1], up: false })), ...(c.warm || []).map((r) => ({ temp: r[0], dew: r[1], up: true }))];
  const z = c.zone;
  const all = [...past, ...next, ...taps];
  // Always wide enough to show the zone and where it gets too hot for the dog.
  const x0 = Math.floor(Math.min(...all.map((a) => a.temp), z.coolest - 4)) - 1;
  const x1 = Math.ceil(Math.max(...all.map((a) => a.temp), z.warmest + 4, 28)) + 1;
  const y0 = Math.floor(Math.min(...all.map((a) => a.dew), z.driest - 1)) - 1;
  const y1 = Math.ceil(Math.max(...all.map((a) => a.dew), z.muggiest + 4, 20)) + 1;
  const steps = (from, to, n = 40) => Array.from({ length: n + 1 }, (_, i) => from + ((to - from) * i) / n);
  // Above this line the air can't hold the moisture: fog or dew.
  const full = steps(x0, x1).map((t) => ({ t, lo: Math.max(y0, Math.min(y1, t)), hi: y1 }));
  const rh = [80, 60, 40].flatMap((h) => steps(x0, x1).map((t) => ({ h, t, d: dewAt(t, h) })));
  const rhNames = [80, 60, 40].map((h) => {
    // Named where the line leaves the chart: on the right, or along the top.
    const d = dewAt(x1, h);
    if (d < y1 - 1) return { h, t: x1, d, top: false };
    const t = steps(x0, x1, 200).find((v) => dewAt(v, h) >= y1 - 1) ?? x1;
    return { h, t, d: y1 - 1, top: true };
  });
  const pet = (c.petLine || []).map((r) => ({ t: r[0], d: r[1] })).filter((r) => r.d >= y0 - 2 && r.d <= y1 + 2);
  // A dot and its hour every six hours along what's coming.
  const marks = [6, 12, 18, 24].map((h) => next.reduce((best, a) => (Math.abs(a.t - (here.t + h * 3600)) < Math.abs(best.t - (here.t + h * 3600)) ? a : best), next[0]))
    .filter((a, i, list) => a !== here && list.indexOf(a) === i)
    // An hour that lands on "Now" or on an earlier one isn't named again.
    .reduce((kept, a) => ([here, ...kept].some((b) => Math.abs(a.temp - b.temp) < (x1 - x0) / 14 && Math.abs(a.dew - b.dew) < (y1 - y0) / 9) ? kept : [...kept, a]), []);
  const hourOf = (t) => new Intl.DateTimeFormat('en-NZ', { timeZone: zone, hour: 'numeric' }).format(t * 1000).replace(/\s/g, ' ');
  const tip = (a) => `${a === here ? 'Now' : dayTime(a.t, zone)}\n${temp(a.temp)}, dew point ${temp(a.dew)}\nHumidity ${pct(humidity(a.temp, a.dew))}\n${a.word[0].toUpperCase()}${a.word.slice(1)}`;
  const trail = [...past.slice(0, -1), ...next];
  const status = (name) => getComputedStyle(document.documentElement).getPropertyValue(`--${name}`).trim();

  draw(box, (Plot, width, col) => {
    const good = status('good');
    const critical = status('critical');
    const halo = { stroke: col.surface, strokeWidth: 4, fill: col.text };
    return Plot.plot({
      ...base(Math.min(width, 720), Math.round(Math.min(width, 720) * 0.62) + 40, col, { marginBottom: 40, marginRight: 34 }),
      x: { domain: [x0, x1], label: 'Temperature (°C)', grid: true, tickFormat: (v) => `${v}°`, ticks: Math.round((x1 - x0) / 5) },
      y: { domain: [y0, y1], label: 'Dew point (°C)', grid: true, tickFormat: (v) => `${v}°`, ticks: Math.round((y1 - y0) / 5) },
      marks: [
        Plot.areaY(full, { x: 't', y1: 'lo', y2: 'hi', fill: col.muted, fillOpacity: 0.12, clip: true }),
        Plot.areaX(pet, { y: 'd', x1: 't', x2: x1, fill: critical, fillOpacity: 0.1, clip: true }),
        Plot.line([{ v: Math.max(x0, y0) }, { v: Math.min(x1, y1) }], { x: 'v', y: 'v', stroke: col.muted, strokeWidth: 1, clip: true }),
        Plot.line(rh, { x: 't', y: 'd', z: 'h', stroke: col.muted, strokeWidth: 1.5, strokeDasharray: '6,4', clip: true }),
        Plot.text(rhNames.filter((n) => !n.top), { x: 't', y: 'd', text: (n) => `${n.h}%`, textAnchor: 'start', dx: 4, fill: col.muted }),
        Plot.text(rhNames.filter((n) => n.top), { x: 't', y: 'd', text: (n) => `${n.h}%`, textAnchor: 'start', dx: 6, dy: 2, ...halo, fill: col.muted }),
        Plot.rect([z], { x1: 'coolest', x2: 'warmest', y1: 'driest', y2: 'muggiest', fill: good, fillOpacity: 0.1, stroke: good, strokeWidth: 1.5, rx: 8 }),
        Plot.text([z], { x: (d) => (d.coolest + d.warmest) / 2, y: 'driest', text: 'label', dy: -9, fontWeight: 600, ...halo }),
        Plot.text([{}], { frameAnchor: 'bottom-right', text: () => 'Too hot for the pup', dx: -6, dy: -6, fontWeight: 600, ...halo }),
        Plot.text([{}], { frameAnchor: 'top-left', text: () => 'Fog or dew', dx: 8, dy: 8, fill: col.muted }),
        Plot.dot(taps, { x: 'temp', y: 'dew', symbol: 'triangle', rotate: (d) => (d.up ? 0 : 180), r: 5, fill: col.surface, stroke: col.text, strokeWidth: 1.5, clip: true }),
        Plot.line(past, { x: 'temp', y: 'dew', stroke: col.muted, strokeWidth: 2, strokeLinejoin: 'round', strokeLinecap: 'round' }),
        Plot.line(next, { x: 'temp', y: 'dew', stroke: col.temp, strokeWidth: 2, strokeLinejoin: 'round', strokeLinecap: 'round' }),
        Plot.dot(marks, { x: 'temp', y: 'dew', r: 4, fill: col.temp, stroke: col.surface, strokeWidth: 2 }),
        Plot.text(marks, { x: 'temp', y: 'dew', text: (a) => hourOf(a.t), dy: 14, ...halo }),
        Plot.dot([here], { x: 'temp', y: 'dew', r: 6.5, fill: col.temp, stroke: col.surface, strokeWidth: 2 }),
        Plot.text([here], { x: 'temp', y: 'dew', text: () => 'Now', dy: -15, fontWeight: 700, fontSize: 13, ...halo }),
        // The nearest hour to the pointer, anywhere on the map.
        Plot.dot(trail, Plot.pointer({ x: 'temp', y: 'dew', r: 6, fill: 'none', stroke: col.text, strokeWidth: 1.5 })),
        Plot.tip(trail, Plot.pointer({ x: 'temp', y: 'dew', title: tip, fill: col.surface })),
      ],
    });
  });
}
