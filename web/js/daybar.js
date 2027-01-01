// The next 24 hours as one bar: the colour of the sky from the sun's height at the place, stripes where
// rain is on the way, and the weather and temperature above it. Everything comes from now.json.
import { esc, temp, pct, mm, kmh, time, hour, dayTime } from './format.js';

const HOURS = 24;

// ---- The sun ----

const RAD = Math.PI / 180;

/** The sun's height above the horizon in degrees (good to a small fraction of a degree). */
export function sunHeight(t, lat, lon) {
  const n = t / 86400 - 10957.5; // days since noon UTC on 1 January 2000
  const g = (357.529 + 0.98560028 * n) * RAD;
  const long = (280.459 + 0.98564736 * n + 1.915 * Math.sin(g) + 0.02 * Math.sin(2 * g)) * RAD;
  const tilt = (23.439 - 0.00000036 * n) * RAD;
  const ra = Math.atan2(Math.cos(tilt) * Math.sin(long), Math.cos(long));
  const dec = Math.asin(Math.sin(tilt) * Math.sin(long));
  const turn = (280.46061837 + 360.98564736629 * n + lon) * RAD - ra;
  return Math.asin(Math.sin(lat * RAD) * Math.sin(dec) + Math.cos(lat * RAD) * Math.cos(dec) * Math.cos(turn)) / RAD;
}

/** Sky colours from the lowest sun to the highest; each holds from [from] degrees up. -0.833 is sunrise and sunset. */
const SKY = [
  { from: -90, colour: '#0c1330' }, { from: -18, colour: '#141d47' }, { from: -12, colour: '#1f2f70' }, { from: -6, colour: '#2f55b5' },
  { from: -3, colour: '#e27a5c' }, { from: 2, colour: '#f2a74b' }, { from: 8, colour: '#8fc5f2' }, { from: 18, colour: '#5aa7ee' },
];

function skyStops(p, from, to) {
  const at = (t) => SKY.findLast((s) => sunHeight(t, p.lat, p.lon) >= s.from).colour;
  const stops = [];
  let colour = at(from);
  let start = 0;
  for (let t = from + 120; t < to; t += 120) {
    const c = at(t);
    if (c === colour) continue;
    const x = ((t - from) / (to - from)) * 100;
    stops.push(`${colour} ${start.toFixed(2)}% ${x.toFixed(2)}%`);
    colour = c;
    start = x;
  }
  stops.push(`${colour} ${start.toFixed(2)}% 100%`);
  return stops.join(', ');
}

// ---- The weather ----

const wetCode = (c) => c >= 51;
const snowCode = (c) => [71, 73, 75, 77, 85, 86].includes(c);

/** 2 when rain is likely (60% or more), 1 when it is possible (30%, or the hour's weather is wet), else 0. */
export function rainLevel(h) {
  if (h.chance >= 60) return 2;
  return h.chance >= 30 || wetCode(h.code) ? 1 : 0;
}

const CLOUD = '<path class="cloud" d="M7 18.5h10a4 4 0 0 0 .6-7.95A6 6 0 0 0 6.2 11.6 3.5 3.5 0 0 0 7 18.5Z"/>';
const HIGH_CLOUD = '<path class="cloud" d="M7 15.5h10a4 4 0 0 0 .6-7.95A6 6 0 0 0 6.2 8.6 3.5 3.5 0 0 0 7 15.5Z"/>';
const RAYS = 'M12 2.5v2M12 19.5v2M2.5 12h2M19.5 12h2M5.3 5.3l1.4 1.4M17.3 17.3l1.4 1.4M5.3 18.7l1.4-1.4M17.3 6.7l1.4-1.4';
const ICONS = {
  sun: `<g class="sun"><circle cx="12" cy="12" r="4.5"/><path d="${RAYS}"/></g>`,
  moon: '<path class="moon" d="M19.5 14.5A8 8 0 0 1 9.5 4.5a8 8 0 1 0 10 10Z"/>',
  partSun: `<g class="sun" transform="translate(5.5 -2.5) scale(.8)"><circle cx="12" cy="12" r="4.5"/><path d="${RAYS}"/></g>${CLOUD}`,
  partMoon: `<path class="moon" transform="translate(8 0) scale(.65)" d="M19.5 14.5A8 8 0 0 1 9.5 4.5a8 8 0 1 0 10 10Z"/>${CLOUD}`,
  cloud: CLOUD,
  fog: `${HIGH_CLOUD}<path class="line" d="M5 18.5h14M7.5 21.5h9"/>`,
  rain: `${HIGH_CLOUD}<path class="drop" d="M8.5 18l-1.2 3M12.6 18l-1.2 3M16.7 18l-1.2 3"/>`,
  snow: `${HIGH_CLOUD}<path class="drop" d="M8 19v.01M12 19v.01M16 19v.01M10 22v.01M14 22v.01"/>`,
  thunder: `${HIGH_CLOUD}<path class="bolt" d="M13 14l-3 4.5h3.5L11 22.5"/>`,
};

export function icon(code, day) {
  const name = code == null ? null
    : code >= 95 ? 'thunder' : snowCode(code) ? 'snow' : wetCode(code) ? 'rain' : code === 45 || code === 48 ? 'fog'
      : code === 3 ? 'cloud' : code === 2 ? (day ? 'partSun' : 'partMoon') : day ? 'sun' : 'moon';
  return name ? `<svg viewBox="0 0 24 24" aria-hidden="true">${ICONS[name]}</svg>` : '';
}

export const WORDS = { 0: 'Clear', 1: 'Mostly clear', 2: 'Partly cloudy', 3: 'Overcast', 45: 'Fog', 48: 'Fog', 51: 'Light drizzle', 53: 'Drizzle', 55: 'Heavy drizzle',
  56: 'Freezing drizzle', 57: 'Freezing drizzle', 61: 'Light rain', 63: 'Rain', 65: 'Heavy rain', 66: 'Freezing rain', 67: 'Freezing rain', 71: 'Light snow', 73: 'Snow',
  75: 'Heavy snow', 77: 'Snow grains', 80: 'Light showers', 81: 'Showers', 82: 'Violent showers', 85: 'Snow showers', 86: 'Snow showers',
  95: 'Thunderstorm', 96: 'Thunderstorm with hail', 99: 'Thunderstorm with hail' }; // as in the app's WeatherCodes

// ---- The bar ----

/** The hour of forecast that covers [t], if there is one. */
const hourAt = (hours, t) => hours.findLast((h) => h.t <= t && t < h.t + 3600);

/** Temperature at [t], between the readings on each side of it. */
function tempAt(hours, t) {
  const a = hourAt(hours, t);
  if (a?.temp == null) return null;
  const b = hours.find((h) => h.t === a.t + 3600);
  return b?.temp == null ? a.temp : a.temp + ((b.temp - a.temp) * (t - a.t)) / 3600;
}

/** The hour (0-23) and minute on the clock at the place. */
export function clock(t, zone) {
  const parts = Object.fromEntries(new Intl.DateTimeFormat('en-GB', { timeZone: zone, hour: 'numeric', minute: 'numeric', hourCycle: 'h23' })
    .formatToParts(t * 1000).map((x) => [x.type, Number(x.value)]));
  return { h: parts.hour, m: parts.minute };
}

/** Sets labels of width [w] side by side: each as near its own place as it can be without touching the next. */
function spread(items, width) {
  let edge = 0;
  for (const i of items) { i.left = Math.max(edge, i.x - i.w / 2); edge = i.left + i.w + 8; }
  edge = width;
  for (const i of [...items].reverse()) { i.left = Math.min(i.left, edge - i.w); edge = i.left - 8; }
  return items;
}

/** What the bar covers, or null when the stored forecast has too little left to draw. */
function span(p, nowS) {
  const hours = (p.hourly || []).filter((h) => h.t + 3600 > nowS);
  if (!hours.length || p.lat == null || p.lon == null) return null;
  const to = Math.min(nowS + HOURS * 3600, hours.at(-1).t + 3600);
  return to - nowS >= 3 * 3600 ? { hours, from: nowS, to } : null;
}

export const hasDayBar = (p) => !!span(p, Date.now() / 1000);

export const dayBarKey = () => `<div class="daybar-key small muted">
  <span><i class="possible"></i>Rain possible (30% or more)</span><span><i class="likely"></i>Rain likely (60% or more)</span>
  <span>Colours show daylight, dusk and night</span></div>`;

function html(p, { hours, from, to }, width) {
  const zone = p.timezone;
  const at = (t) => ((t - from) / (to - from)) * width;
  const wet = [];
  for (const h of hours) {
    const level = rainLevel(h);
    const a = Math.max(h.t, from);
    const b = Math.min(h.t + 3600, to);
    if (!level || b <= a) continue;
    const last = wet.at(-1);
    if (last && last.level === level && last.b === a) last.b = b;
    else wet.push({ level, a, b });
  }
  // A label every 1, 2, 3, 4 or 6 hours by the clock there, whichever leaves room for them.
  const step = [1, 2, 3, 4, 6].find((s) => (width / ((to - from) / 3600)) * s >= 58) || 6;
  const marks = [];
  for (let t = Math.ceil(from / 900) * 900; t <= to; t += 900) {
    const c = clock(t, zone);
    // Labels are centred on their hour, so one too near an end would hang off it.
    if (c.m !== 0 || c.h % step || at(t) < 18 || at(t) > width - 18) continue;
    const f = hourAt(hours, t);
    marks.push({ t, x: at(t), label: c.h === 0 ? new Intl.DateTimeFormat('en-NZ', { timeZone: zone, weekday: 'short' }).format(t * 1000) : hour(t, zone),
      code: f?.code, temp: tempAt(hours, t), day: sunHeight(t, p.lat, p.lon) > -0.833 });
  }
  const suns = (p.daily || []).flatMap((d) => [['Sunrise', d.sunrise], ['Sunset', d.sunset]])
    .filter(([, t]) => t > from && t < to).sort((a, b) => a[1] - b[1])
    .map(([name, t]) => ({ x: at(t), text: `${name} ${time(t, zone)}`, w: 122 }));
  const temps = hours.filter((h) => h.t < to && h.temp != null).map((h) => h.temp);
  const say = [`Next ${Math.round((to - from) / 3600)} hours at ${p.name}`, temps.length ? `${temp(Math.min(...temps))} to ${temp(Math.max(...temps))}` : '',
    ...wet.map((w) => `rain ${w.level === 2 ? 'likely' : 'possible'} ${dayTime(w.a, zone)} to ${time(w.b, zone)}`), ...suns.map((s) => s.text)].filter(Boolean).join(', ');
  const px = (v) => `${v.toFixed(1)}px`;
  return `<div class="daybar-in" role="img" aria-label="${esc(say)}">
    <div class="daybar-top">${marks.map((m) => `<span style="left:${px(m.x)}">${icon(m.code, m.day)}<b>${temp(m.temp)}</b></span>`).join('')}</div>
    <div class="daybar-sky" style="background:linear-gradient(90deg, ${skyStops(p, from, to)})">
      ${wet.map((w) => `<i class="${w.level === 2 ? 'likely' : 'possible'}" style="left:${px(at(w.a))};width:${px(at(w.b) - at(w.a))}"></i>`).join('')}
      ${suns.map((s) => `<i class="sunline" style="left:${px(s.x)}"></i>`).join('')}
      <span class="daybar-now">Now</span><i class="daybar-point" hidden></i>
    </div>
    <div class="daybar-hours">${marks.map((m) => `<span style="left:${px(m.x)}">${esc(m.label)}</span>`).join('')}</div>
    <div class="daybar-suns">${spread(suns, width).map((s) => `<span style="left:${px(s.left)};width:${s.w}px">${esc(s.text)}</span>`).join('')}</div>
    <div class="daybar-tip" hidden></div>
  </div>`;
}

function tipText(p, h, t) {
  const zone = p.timezone;
  return `<b>${dayTime(t, zone)}</b> ${esc(WORDS[h.code] || '')}<br>${temp(h.temp)}, feels ${temp(h.feels)}<br>Rain ${pct(h.chance)}, ${mm(h.mm)}<br>Wind ${kmh(h.wind)}, gusts ${kmh(h.gust)}${h.hum != null ? `<br>Humidity ${pct(h.hum)}` : ''}`;
}

/** Draws [p]'s bar into [el], and keeps it to the width and the time while it shows. */
export function drawDayBar(el, p) {
  if (!el) return;
  let now;
  let width;
  const render = () => {
    now = span(p, Date.now() / 1000);
    width = el.clientWidth;
    if (!now) el.replaceChildren();
    else if (width) el.innerHTML = html(p, now, width);
  };
  el.classList.add('daybar');
  render();
  el.addEventListener('pointermove', (e) => {
    const tip = el.querySelector('.daybar-tip');
    if (!now || !tip) return;
    const x = Math.max(0, Math.min(width - 1, e.clientX - el.getBoundingClientRect().left));
    const h = hourAt(now.hours, now.from + (x / width) * (now.to - now.from));
    const point = el.querySelector('.daybar-point');
    tip.hidden = point.hidden = !h;
    if (!h) return;
    point.style.left = `${x}px`;
    tip.innerHTML = tipText(p, h, Math.max(h.t, now.from));
    tip.style.left = `${Math.max(0, Math.min(width - tip.offsetWidth, x - tip.offsetWidth / 2))}px`;
  });
  el.addEventListener('pointerleave', () => el.querySelectorAll('.daybar-tip, .daybar-point').forEach((x) => { x.hidden = true; }));
  const ro = new ResizeObserver(() => { if (el.clientWidth !== width) render(); });
  ro.observe(el);
  // "Now" moves on while the page stays open.
  const timer = setInterval(() => {
    if (!el.isConnected) { clearInterval(timer); ro.disconnect(); } else render();
  }, 5 * 60_000);
}
