// Today: the phone's Home screen, bigger. Everything here comes from now.json, plus live radar.
import { esc, temp, pct, mm, kmh, time, dayTime, dateLabel, today as todayAt, ago, hour, hourNow } from '../format.js';
import { draw, base, legend } from '../charts.js';
import { placePicker } from '../app.js';
import { dayBarKey, drawDayBar, hasDayBar } from '../daybar.js';
import { drawHours, redrawHours, hasHours, hoursCard } from '../hours.js';
import { inApp, confidence } from '../desktop.js';
import { explainChips, wireExplain, comfortCard, drawComfort } from '../explain.js';

const LEVEL = { YES: 'yes', MAYBE: 'maybe', NO: 'no' };
const RATING = { GOOD: ['good', 'Good'], FAIR: ['fair', 'Fair'], POOR: ['poor', 'Poor'] };

export function kitChips(kit) {
  if (!kit) return '';
  return `<div class="chips">${kit.calls.map((c) => `<span class="chip ${c.blocked ? 'no' : LEVEL[c.level]}" title="${esc(c.why)}">${esc(c.icon)} ${esc(c.blocked ? c.label + ' (no use)' : c.short || c.label)}</span>`).join('')}</div>`;
}

export function ratingBadge(r) {
  const [cls, label] = RATING[r] || ['fair', r];
  const icon = { good: '✓', fair: '~', poor: '!' }[cls];
  return `<span class="badge ${cls}">${icon} ${label}</span>`;
}

export async function render(el, { now, place: p, isCurrent }) {
  const zone = p.timezone;
  const nowS = Date.now() / 1000;
  const fetched = p.fetchedAt ? `Forecast fetched by the phone ${ago(p.fetchedAt)}, at ${time(p.fetchedAt / 1000, zone)}` : 'No forecast stored yet';
  const cur = p.current || {};
  const rain = p.rain || {};
  const alerts = p.alerts || [];
  const day0 = (p.daily || []).find((d) => d.date === todayAt(zone));
  const chips = explainChips(now, p);
  const air = hourNow(p, nowS);

  el.innerHTML = `
    <div class="row spread" style="margin-bottom:12px">
      <div><h1>${esc(p.name)}</h1><div class="muted small">${esc([p.region, p.country].filter(Boolean).join(', '))} · ${fetched} · local time ${time(nowS, zone)}</div></div>
      ${placePicker(now, p.id)}
    </div>
    <div class="grid">
      ${(p.warnings || []).length ? `<div class="card span-12 warn"><h2>Official warnings</h2>${p.warnings.map((w) => `
        <p><b>${esc(w.headline || w.event)}</b> <span class="muted small">${esc(w.severity)}${w.onset ? ` · from ${dayTime(w.onset, zone)}` : ''}${w.expires ? ` to ${dayTime(w.expires, zone)}` : ''}</span><br><span class="small">${esc(w.area)}</span></p>`).join('')}</div>` : ''}
      <div class="card span-4">
        <div class="hero">
          <div class="temp">${temp(cur.temp)}</div>
          <div>
            <div><b>${esc(cur.text || '')}</b></div>
            <div class="muted small">Feels ${temp(cur.feels)} · wind ${kmh(cur.wind)}, gusts ${kmh(cur.gust)}</div>
            ${air?.hum != null ? `<div class="muted small">Humidity ${pct(air.hum)}${air.dew != null ? ` · dew point ${temp(air.dew)}` : ''}</div>` : ''}
            ${day0 ? `<div class="muted small">Today ${temp(day0.max)} / ${temp(day0.min)} · UV ${day0.uv != null ? Math.round(day0.uv) : '–'}</div>` : ''}
          </div>
        </div>
      </div>
      <div class="card span-4 tile">
        <div class="label">What to take · next 3 h</div>
        <div class="value">${esc(p.kit?.headline || '–')}</div>
        ${kitChips(p.kit)}
      </div>
      <div class="card span-4 tile">
        <div class="label">Rain · next 3 h</div>
        <div class="value">${rain.startsAt ? `Starts about ${time(rain.startsAt, zone)}` : rain.maxChance != null ? `Up to ${pct(rain.maxChance)}` : '–'}</div>
        <div class="small muted">${rain.totalMm != null ? `${mm(rain.totalMm)} forecast to ${time(rain.windowEnd, zone)}` : ''}${rain.endsAt ? ` · stops about ${time(rain.endsAt, zone)}` : ''}</div>
        ${p.sure?.adjusted != null ? `<div class="small">Adjusted for here: about ${pct(p.sure.adjusted)}</div>` : ''}
        ${alerts.length ? `<div class="small" style="margin-top:6px">${alerts.map((a) => `⚠ ${esc(a.text)}`).join('<br>')}</div>` : ''}
      </div>

      ${hasDayBar(p) ? `<div class="card span-12"><h2>Next 24 hours</h2><div id="dayBar"></div>${dayBarKey()}</div>` : ''}

      ${chips ? `<div class="card span-12"><h2>Right now</h2>${chips}<p class="small muted" style="margin:8px 0 0">Choose a value to see what it means, what it means for you, and how today compares with other years here.</p></div>` : ''}

      <div class="card span-8">
        <h2>Next 48 hours</h2>
        ${legend([{ label: 'Temperature', color: 'var(--series-2)' }, { label: 'Feels like', color: 'var(--series-2)', kind: 'dash' }])}
        <div class="chart" id="tempChart"></div>
        ${legend([{ label: 'Rain chance', color: 'var(--series-1)', kind: 'box' }])}
        <div class="chart" id="rainChart"></div>
        ${(p.hourly || []).some((h) => h.hum != null) ? `${legend([{ label: 'Humidity', color: 'var(--series-3)' }])}<div class="chart" id="humChart"></div>` : ''}
        ${p.quarter?.some((q) => q.mm > 0) ? `<h3 style="margin-top:10px">Rain nowcast, 15-minute steps</h3><div class="chart" id="quarterChart"></div>` : ''}
      </div>
      <div class="card span-4" id="sure"></div>

      ${hasHours(p) ? hoursCard() : ''}

      ${comfortCard(p)}

      <div class="card span-6"><h2>Walks</h2><div id="walks"></div></div>
      <div class="card span-6"><h2>Garden</h2><div id="garden"></div></div>

      <div class="card span-8"><h2>Next days</h2><div class="scroll" id="days"></div></div>
      <div class="card span-4"><h2>Blend of sources</h2><div id="blend"></div></div>

      <div class="card span-12">
        <div class="row spread"><h2>Rain radar</h2><div class="row small"><span id="radarTime" class="muted"></span><button id="radarPlay">Pause</button></div></div>
        <div id="radar"></div>
        <p class="small muted">RainViewer, past two hours, refreshed when you open the page.</p>
      </div>
    </div>`;

  drawDayBar(el.querySelector('#dayBar'), p);
  hourCharts(p, zone, nowS);
  drawHours(el.querySelector('#hours'), inApp ? { ...p, pc: 'working' } : p);
  wireExplain(el, now, p);
  drawComfort(el, p);
  el.querySelector('#sure').innerHTML = sureCard(p, zone);
  el.querySelector('#walks').innerHTML = walksCard(p, zone);
  el.querySelector('#garden').innerHTML = gardenCard(p);
  el.querySelector('#days').innerHTML = daysTable(p);
  el.querySelector('#blend').innerHTML = blendCard(p, zone);
  radar(el.querySelector('#radar'), p);
  if (inApp && hasHours(p)) sureHere(el, p, zone, isCurrent);
}

let sureTimer = 0;
/** The Windows app: how sure each hour is, worked out on this PC, and again every few minutes while the page is open. */
async function sureHere(el, p, zone, isCurrent) {
  clearTimeout(sureTimer);
  if (document.visibilityState === 'visible') {
    const pc = await confidence(p).catch((e) => ({ hours: [], trouble: String(e?.message || e) }));
    if (!isCurrent()) return;
    // The scores and the blend come from the same sources, so the two cards never disagree.
    const shown = { ...p, pc, sources: pc.hours.length ? { ...p.sources, blend: pc.hours } : p.sources };
    redrawHours(el.querySelector('#hours'), shown);
    el.querySelector('#blend').innerHTML = blendCard(shown, zone);
  }
  clearTimeout(sureTimer);
  sureTimer = setTimeout(() => { if (isCurrent()) sureHere(el, p, zone, isCurrent); }, 5 * 60_000);
}

function hourCharts(p, zone, nowS) {
  const hours = (p.hourly || []).filter((h) => h.t >= nowS - 3 * 3600).map((h) => ({ ...h, d: new Date(h.t * 1000) }));
  if (!hours.length) return;
  const nowD = new Date(nowS * 1000);
  const x = { type: 'time', label: null, domain: [hours[0].d, new Date(hours.at(-1).t * 1000 + 3600e3)] };
  const tip = (h) => `${dayTime(h.t, zone)}\n${temp(h.temp)}, feels ${temp(h.feels)}\nRain ${pct(h.chance)}, ${mm(h.mm)}\nWind ${kmh(h.wind)}, gusts ${kmh(h.gust)}\nCloud ${pct(h.cloud)} · humidity ${pct(h.hum)}${h.dew != null ? `, dew point ${temp(h.dew)}` : ''}${h.uv != null ? ` · UV ${h.uv.toFixed(0)}` : ''}`;
  draw(document.getElementById('tempChart'), (Plot, width, c) => Plot.plot({
    ...base(width, 200, c), x, y: { grid: true, label: '°C', nice: true },
    marks: [
      Plot.ruleX([nowD], { stroke: c.muted, strokeDasharray: '2,3' }),
      Plot.lineY(hours, { x: 'd', y: 'feels', stroke: c.temp, strokeWidth: 1.5, strokeDasharray: '4,3', curve: 'monotone-x' }),
      Plot.lineY(hours, { x: 'd', y: 'temp', stroke: c.temp, strokeWidth: 2, curve: 'monotone-x' }),
      Plot.ruleX(hours, Plot.pointerX({ x: 'd', stroke: c.muted, strokeOpacity: 0.5 })),
      Plot.dot(hours, Plot.pointerX({ x: 'd', y: 'temp', fill: c.temp, r: 4, stroke: c.surface, strokeWidth: 2 })),
      Plot.tip(hours, Plot.pointerX({ x: 'd', y: 'temp', title: tip, fill: c.surface })),
    ],
  }));
  draw(document.getElementById('rainChart'), (Plot, width, c) => Plot.plot({
    ...base(width, 130, c), x, y: { grid: true, label: '%', domain: [0, 100], ticks: [0, 50, 100] },
    marks: [
      Plot.rectY(hours, { x1: 'd', x2: (h) => new Date(h.t * 1000 + 3600e3), y: (h) => h.chance ?? 0, fill: c.rain, inset: 1, rx: 2 }),
      Plot.ruleX([nowD], { stroke: c.muted, strokeDasharray: '2,3' }),
      Plot.ruleY([0], { stroke: c.grid }),
      Plot.tip(hours, Plot.pointerX({ x: (h) => new Date(h.t * 1000 + 1800e3), y: (h) => h.chance ?? 0, title: tip, fill: c.surface })),
    ],
  }));
  const humEl = document.getElementById('humChart');
  if (humEl) {
    draw(humEl, (Plot, width, c) => Plot.plot({
      ...base(width, 130, c), x, y: { grid: true, label: '%', domain: [0, 100], ticks: [0, 50, 100] },
      marks: [
        Plot.ruleX([nowD], { stroke: c.muted, strokeDasharray: '2,3' }),
        Plot.lineY(hours, { x: 'd', y: 'hum', stroke: c.s[2], strokeWidth: 2, curve: 'monotone-x' }),
        Plot.ruleX(hours, Plot.pointerX({ x: 'd', stroke: c.muted, strokeOpacity: 0.5 })),
        Plot.dot(hours, Plot.pointerX({ x: 'd', y: 'hum', fill: c.s[2], r: 4, stroke: c.surface, strokeWidth: 2 })),
        Plot.tip(hours, Plot.pointerX({ x: 'd', y: 'hum', title: tip, fill: c.surface })),
      ],
    }));
  }
  const q = (p.quarter || []).map((s) => ({ ...s, d: new Date(s.t * 1000) }));
  const qEl = document.getElementById('quarterChart');
  if (qEl && q.length) {
    draw(qEl, (Plot, width, c) => Plot.plot({
      ...base(width, 110, c), x: { type: 'time', label: null }, y: { grid: true, label: 'mm' },
      marks: [
        Plot.rectY(q, { x1: 'd', x2: (s) => new Date(s.t * 1000 + 900e3), y: (s) => s.mm ?? 0, fill: c.rain, inset: 1, rx: 2 }),
        Plot.ruleY([0], { stroke: c.grid }),
        Plot.tip(q, Plot.pointerX({ x: 'd', y: (s) => s.mm ?? 0, title: (s) => `${time(s.t, zone)}: ${(s.mm ?? 0).toFixed(1)} mm`, fill: c.surface })),
      ],
    }));
  }
}

function sureCard(p, zone) {
  const s = p.sure;
  const lines = [];
  if (!s) return '<h2>How sure is this?</h2><p class="muted small">Not enough stored forecasts yet.</p>';
  if (s.chance != null) {
    if (s.happened != null) {
      lines.push(`Rain: forecast up to ${pct(s.chance)} by ${time(p.rain?.windowEnd, zone)}. When it has said that here, it rained ${pct(s.happened)} of the time (${s.hours} hours).`);
      if (s.adjusted != null) lines.push(`<b>Adjusted for here: about ${pct(s.adjusted)}</b>`);
      const diff = s.happened - s.chance;
      if (diff <= -15) lines.push('<b>Rain is less likely than the forecast suggests.</b>');
      if (diff >= 15) lines.push('<b>Rain is more likely than the forecast suggests.</b>');
    } else {
      lines.push(`Rain: forecast up to ${pct(s.chance)}. Not enough stored forecasts yet to check how reliable that is here.`);
    }
  }
  if (s.highLow != null) lines.push(`High ${temp(s.high)}, likely ${temp(s.highLow)} to ${temp(s.highHigh)} (from ${s.highDays} past days).`);
  for (const d of p.spread || []) {
    if (d.models < 2) continue;
    lines.push(`${dateLabel(d.date)}, ${d.models} models: high ${temp(d.highMin)} to ${temp(d.highMax)}, rain ${mm(d.rainMin)} to ${mm(d.rainMax)}${d.disagree ? ' <b>(they disagree)</b>' : ' (they agree)'}`);
  }
  if (s.jacketDecided > 0) lines.push(`Morning take-or-not call right on ${s.jacketRight} of ${s.jacketDecided} mornings lately (${pct((100 * s.jacketRight) / s.jacketDecided)}).`);
  if (s.reports > 0 && s.reportsJudged > 0) lines.push(`<span class="small muted">Your ${s.reports} reports: forecast agreed ${s.reportsRight} of ${s.reportsJudged}.</span>`);
  const rel = (s.reliability || []).filter((r) => r.hours > 0);
  const table = rel.length ? `<details style="margin-top:8px"><summary>Rain chance vs what happened (90 days)</summary>
    <table class="small"><tr><th>Forecast</th><th class="num">Rained</th><th class="num">Hours</th></tr>
    ${rel.map((r) => `<tr><td>${esc(r.label)}</td><td class="num">${pct(r.observed)}</td><td class="num">${r.hours}</td></tr>`).join('')}</table></details>` : '';
  return `<h2>How sure is this?</h2>${lines.map((l) => `<p style="margin:0 0 6px">${l}</p>`).join('')}${table}
    ${(p.changes || []).length ? `<h3 style="margin-top:10px">Forecast changes since this morning</h3>${p.changes.map((c) => `<div class="small">${esc(c)}</div>`).join('')}` : ''}`;
}

function walksCard(p, zone) {
  const walks = p.walks || [];
  if (!walks.length) return '<p class="muted small">No walk windows in the forecast.</p>';
  return walks.map((w) => `
    <div style="margin-bottom:12px">
      <div class="row"><b>${esc(w.name)}</b> <span class="muted small">${dateLabel(w.date)} ${time(w.start, zone)}–${time(w.end, zone)}</span> ${ratingBadge(w.rating)}
        ${w.bestHour ? `<span class="small">best from ${time(w.bestHour, zone)}</span>` : ''}</div>
      <div class="small muted">Feels ${temp(w.feelsMin)} to ${temp(w.feelsMax)} · rain up to ${pct(w.rainMax)} · humidity ${pct(w.humMin)}–${pct(w.humMax)} · low cloud ${pct(w.cloudLow)}</div>
      ${w.issues?.length ? `<div class="small">${w.issues.map((i) => esc(i.text)).join(' · ')}</div>` : ''}
      ${w.kit ? `<div class="small" style="margin-top:4px">Take: ${esc(w.kit.short)}</div>` : ''}
    </div>`).join('');
}

function gardenCard(p) {
  const g = p.garden;
  if (!g) return '<p class="muted small">No garden outlook yet.</p>';
  const fill = Math.round((g.fill ?? 0) * 100);
  return `
    <div class="tile"><div class="value">${esc(g.summary)}</div></div>
    <div class="small">Soil water about ${fill}% of what it holds${g.fillIn3Days != null ? `, ${Math.round(g.fillIn3Days * 100)}% in 3 days if the forecast is right` : ''}.</div>
    <div class="small muted">${g.daysSinceRain != null ? `Last useful rain ${g.daysSinceRain} day${g.daysSinceRain === 1 ? '' : 's'} ago${g.lastRainMm != null ? ` (${mm(g.lastRainMm)})` : ''}. ` : ''}
    Last ${g.pastDays} days: ${mm(g.pastRainMm)} reached the beds, ${mm(g.pastLossMm)} dried out.</div>
    ${g.nextRainDate ? `<div class="small">Next useful rain ${dateLabel(g.nextRainDate)}: ${mm(g.nextRainMm)} (${pct(g.nextRainChance)})${g.nextRainEnough ? ', enough to top it up' : ', not enough on its own'}.</div>` : '<div class="small">No useful rain in the next week.</div>'}`;
}

function daysTable(p) {
  const days = p.daily || [];
  const spread = Object.fromEntries((p.spread || []).map((s) => [s.date, s]));
  // A phone on a version before 1.22 doesn't send the days' humidity.
  const humid = days.some((d) => d.humMax != null);
  return `<table>
    <tr><th>Day</th><th>Weather</th><th class="num">High</th><th class="num">Low</th><th class="num">Rain</th><th class="num">Chance</th><th class="num">Gusts</th><th class="num">UV</th>${humid ? '<th class="num">Humidity</th><th class="num">Dew point</th>' : ''}<th>Models</th></tr>
    ${days.map((d) => {
      const s = spread[d.date];
      return `<tr><td>${dateLabel(d.date)}</td><td>${esc(d.text)}</td><td class="num">${temp(d.max)}</td><td class="num">${temp(d.min)}</td>
        <td class="num">${mm(d.mm)}</td><td class="num">${pct(d.chance)}</td><td class="num">${kmh(d.gust)}</td><td class="num">${d.uv != null ? Math.round(d.uv) : '–'}</td>
        ${humid ? `<td class="num">${d.humMax != null ? `${Math.round(d.humMin)}–${pct(d.humMax)}` : '–'}</td><td class="num">${temp(d.dew)}</td>` : ''}
        <td class="small muted">${s && s.models > 1 ? `${temp(s.highMin)}–${temp(s.highMax)}${s.disagree ? ' ⚑' : ''}` : ''}</td></tr>`;
    }).join('')}</table>`;
}

function blendCard(p, zone) {
  const s = p.sources;
  if (!s) return '<p class="muted small">The phone saves every source for the selected place and any place set to "All sources".</p>';
  // Rain in the blend is for the hour that ends at its time, so the hour under way is the first to end from now.
  const next = (s.blend || []).filter((b) => b.t * 1000 > Date.now()).slice(0, 12);
  const overview = (s.overview || []).map((a) => `<tr><td>${esc(a.area)}</td><td>${esc(a.health)}</td><td class="small muted">${a.hours} h</td></tr>`).join('');
  return `
    ${overview ? `<table class="small"><tr><th>Area</th><th>Blend lately</th><th></th></tr>${overview}</table>` : ''}
    <h3 style="margin-top:10px">Next 12 hours (blend)</h3>
    <table class="small"><tr><th>Hour</th><th class="num">Temp</th><th class="num">Rain</th><th class="num">Range</th></tr>
    ${next.map((b) => `<tr><td>${hour(b.t - 3600, zone)}</td><td class="num">${temp(b.temp)}</td><td class="num">${pct(b.chance)}</td><td class="num muted">${pct(b.chanceLow)}–${pct(b.chanceHigh)}</td></tr>`).join('')}</table>
    <p class="small"><a href="#sources">Sources page</a></p>`;
}

async function radar(el, p) {
  const L = window.L;
  if (!L) { el.innerHTML = '<p class="muted small">The map library didn\'t load.</p>'; return; }
  const map = L.map(el, { zoomControl: true, attributionControl: true }).setView([p.lat, p.lon], 7);
  // OpenStreetMap refuses tiles to pages that don't say where they are; this sends the site's address only.
  L.tileLayer('https://tile.openstreetmap.org/{z}/{x}/{y}.png', { maxZoom: 12, referrerPolicy: 'strict-origin', attribution: '© OpenStreetMap contributors' }).addTo(map);
  L.circleMarker([p.lat, p.lon], { radius: 6, color: '#fff', weight: 2, fillColor: '#ec4647', fillOpacity: 1 }).addTo(map);
  const label = document.getElementById('radarTime');
  const btn = document.getElementById('radarPlay');
  try {
    const r = await fetch('https://api.rainviewer.com/public/weather-maps.json');
    const j = await r.json();
    const frames = (j.radar?.past || []).map((f) => ({
      time: f.time,
      layer: L.tileLayer(`${j.host}${f.path}/256/{z}/{x}/{y}/2/1_1.png`, { opacity: 0, maxNativeZoom: 7, maxZoom: 12, attribution: 'Radar: RainViewer' }).addTo(map),
    }));
    if (!frames.length) throw new Error('no frames');
    let i = frames.length - 1;
    let playing = true;
    const show = (k) => {
      frames.forEach((f, n) => f.layer.setOpacity(n === k ? 0.75 : 0));
      label.textContent = `${time(frames[k].time, p.timezone)}${k === frames.length - 1 ? ' (latest)' : ''}`;
    };
    show(i);
    const timer = setInterval(() => {
      if (!el.isConnected) return clearInterval(timer);
      if (!playing) return;
      i = (i + 1) % frames.length;
      show(i);
    }, 700);
    btn.onclick = () => { playing = !playing; btn.textContent = playing ? 'Pause' : 'Play'; if (!playing) { i = frames.length - 1; show(i); } };
  } catch {
    label.textContent = 'Radar unavailable right now';
    btn.hidden = true;
  }
}
