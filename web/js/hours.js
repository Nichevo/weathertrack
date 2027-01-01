// The next 48 hours, hour by hour, with how sure each value is. The hours are the main forecast in
// now.json. How sure comes from how closely the forecast sources agree. The Windows app works that out itself
// for whichever place is open (desktop/recorder, `p.pc`). On the web it is the phone's (core Agreement), for the
// selected place and places with "All sources" on; other places show the hours alone.
import { esc, temp, pct, mm, kmh, hour, time, dayTime } from './format.js';
import { WORDS, clock, icon, sunHeight } from './daybar.js';

const HOURS = 48;
const LEFT = 104; // the names of the rows
const LEVELS = ['', 'Low', 'Fair', 'Good', 'High'];
const MEASURES = [['temp', 'Temperature'], ['rain', 'Rain'], ['wind', 'Wind'], ['cloud', 'Cloud']];
const POINTS = ['north', 'north-east', 'east', 'south-east', 'south', 'south-west', 'west', 'north-west'];

/** The hour that was open and how far along the reader was, so a redraw with newer data doesn't lose either. */
const kept = { place: null, t: null, scroll: 0 };

/**
 * The hours from now on. Each gets `blend`, the sources together at that time, and `agree`: [lowest,
 * highest, level 1-4] for each value. Rain in the blend is for the hour that ends at its time, and in
 * `hourly` for the hour that starts then, so rain is taken from the next blend hour.
 */
export function hoursOf(p, nowS) {
  const blend = new Map((p.sources?.blend || []).map((b) => [b.t, b]));
  return (p.hourly || []).filter((h) => h.t + 3600 > nowS && h.temp != null).slice(0, HOURS).map((h) => {
    const at = blend.get(h.t);
    const next = blend.get(h.t + 3600);
    const agree = { ...at?.agree };
    delete agree.rain;
    if (next?.agree?.rain) agree.rain = next.agree.rain;
    return { ...h, agree, blend: { temp: at?.temp, wind: at?.wind, cloud: at?.cloud, rain: next?.chance } };
  });
}

export const hasHours = (p) => hoursOf(p, Date.now() / 1000).length > 0;

export const hoursCard = () => `<div class="card span-12"><h2>Hour by hour</h2><div id="hours"></div></div>`;

const dots = (n) => `<span class="sure-dots" aria-hidden="true">${[1, 2, 3, 4].map((i) => `<i class="${i <= n ? 'on' : ''}"></i>`).join('')}</span>`;

function details(p, h, scored) {
  const tile = (name, value, sub, key, unit) => {
    const a = h.agree[key];
    const sources = a ? `Sources ${unit(a[0])} to ${unit(a[1])}${h.blend[key] != null ? `, blend ${unit(h.blend[key])}` : ''}` : '';
    const sure = a ? `${dots(a[2])}${LEVELS[a[2]]} confidence` : !scored ? '' : key ? 'Too few sources to say how sure' : 'One source, so not scored';
    return `<div><div class="label">${name}</div><div class="value">${value}</div>${[sub, sources].filter(Boolean).map((s) => `<div class="small muted">${s}</div>`).join('')}
      ${sure ? `<div class="small${a ? '' : ' muted'}">${sure}</div>` : ''}</div>`;
  };
  const from = h.dir != null ? `From the ${POINTS[Math.round(h.dir / 45) % 8]}, gusts ${kmh(h.gust)}` : `Gusts ${kmh(h.gust)}`;
  return `<div class="hours-when"><b>${dayTime(h.t, p.timezone)}</b>${WORDS[h.code] ? ` · ${WORDS[h.code]}` : ''}</div>
    ${tile('Temperature', temp(h.temp), '', 'temp', temp)}
    ${tile('Rain', pct(h.chance), h.mm != null ? `${mm(h.mm)} in the hour` : '', 'rain', pct)}
    ${tile('Wind', kmh(h.wind), from, 'wind', (v) => kmh(v))}
    ${tile('Cloud', pct(h.cloud), h.low != null ? `Low ${pct(h.low)}, high ${pct(h.high)}` : '', 'cloud', pct)}
    ${tile('Feels like', temp(h.feels), '')}
    ${tile('Humidity', pct(h.hum), h.dew != null ? `Dew point ${temp(h.dew)}` : '')}`;
}

/** What a screen reader says for an hour. */
const spoken = (p, h) => [dayTime(h.t, p.timezone), WORDS[h.code], temp(h.temp), `rain ${pct(h.chance)}`, `wind ${kmh(h.wind)}`, h.hum != null && `humidity ${pct(h.hum)}`,
  ...MEASURES.filter(([k]) => h.agree[k]).map(([k, name]) => `${name.toLowerCase()} confidence ${LEVELS[h.agree[k][2]].toLowerCase()}`)].filter(Boolean).join(', ');

function chart(p, hs, cw, scored) {
  const zone = p.timezone;
  const x = (i) => cw * (i + 0.5);
  const width = cw * hs.length;
  const all = hs.flatMap((h) => [h.temp, ...(h.agree.temp?.slice(0, 2) || [])]);
  const lo = Math.min(...all);
  const y = (v) => 144 - ((v - lo) / Math.max(1, Math.max(...all) - lo)) * 56;
  const rainY = (v) => 210 - v * 0.4;
  const dark = (h) => sunHeight(h.t + 1800, p.lat, p.lon) < -0.833;
  // The range is drawn in runs, so an hour without one leaves a gap.
  const runs = [];
  hs.forEach((h, i) => { if (!h.agree.temp) return; if (runs.at(-1)?.at(-1) === i - 1) runs.at(-1).push(i); else runs.push([i]); });
  const bands = runs.filter((r) => r.length > 1).map((r) => `<path class="band" d="M${r.map((i) => `${x(i)},${y(hs[i].agree.temp[1])}`).join('L')}L${[...r].reverse().map((i) => `${x(i)},${y(hs[i].agree.temp[0])}`).join('L')}Z"/>`);
  const columns = hs.map((h, i) => {
    const c = clock(h.t, zone);
    const midnight = c.h === 0;
    const name = i === 0 ? 'Now' : midnight ? new Intl.DateTimeFormat('en-NZ', { timeZone: zone, weekday: 'short' }).format(h.t * 1000) : hour(h.t, zone);
    const chance = h.chance ?? 0;
    const r = h.agree.rain;
    return `<text x="${x(i)}" y="18" class="${i === 0 || midnight ? 'strong' : ''}">${esc(name)}</text>
      <g transform="translate(${x(i) - 13} 25)">${icon(h.code, !dark(h)).replace('<svg', '<svg width="26" height="26"')}</g>
      <circle cx="${x(i)}" cy="${y(h.temp)}" r="3"/><text x="${x(i)}" y="${y(h.temp) - 9}" class="strong">${temp(h.temp)}</text>
      <rect class="rain" x="${x(i) - 8}" y="${rainY(Math.max(chance, 2))}" width="16" height="${210 - rainY(Math.max(chance, 2))}" rx="2"/>
      ${r && r[1] - r[0] >= 5 ? `<path class="range" d="M${x(i)},${rainY(r[1])}V${rainY(r[0])}"/>` : ''}
      <text x="${x(i)}" y="225" class="chance">${pct(h.chance)}</text>
      ${h.dir != null ? `<path class="arrow" transform="translate(${x(i) - 11} 243) rotate(${h.dir + 180})" d="M0,-5L3.5,4L0,2L-3.5,4Z"/>` : ''}
      <text x="${x(i) + (h.dir != null ? 6 : 0)}" y="247">${h.wind != null ? Math.round(h.wind) : '–'}</text>
      <text x="${x(i)}" y="269">${h.hum != null ? Math.round(h.hum) : '–'}</text>
      ${scored ? MEASURES.map(([k], n) => {
        const a = h.agree[k];
        return a ? `<rect class="sure s${a[2]}" x="${cw * i + 1}" y="${312 + n * 22}" width="${cw - 2}" height="19" rx="4"/><text x="${x(i)}" y="${326 + n * 22}" class="sure-n s${a[2]}">${a[2]}</text>`
          : `<text x="${x(i)}" y="${326 + n * 22}" class="none">–</text>`;
      }).join('') : ''}`;
  });
  return `<svg width="${width}" height="${scored ? 402 : 284}" aria-hidden="true">
    ${hs.map((h, i) => (dark(h) ? `<rect class="night" x="${cw * i}" y="0" width="${cw}" height="280"/>` : '')).join('')}
    ${bands.join('')}<path class="temp-line" d="M${hs.map((h, i) => `${x(i)},${y(h.temp)}`).join('L')}"/>${columns.join('')}</svg>`;
}

/** Where the scores come from. `p.pc` is only there in the Windows app: 'working', or what it worked out. */
function sureNote(p, scored) {
  const means = 'How sure is how closely the forecast sources agree: 4 when they nearly all say the same, 1 when they are far apart.';
  const { pc } = p;
  if (pc === 'working') return `${scored ? means : ''} Working out how sure each value is on this PC…`;
  if (pc?.hours?.length) {
    return `${means} Worked out on this PC from ${pc.sources} sources, fetched since ${time(pc.at, p.timezone)}.
      ${p.sources?.weights?.length ? 'Sources with a better record here count for more.' : 'The phone keeps no record of the sources here, so they all count the same.'}
      ${pc.trouble ? esc(pc.trouble) : ''}`;
  }
  if (pc) return `${scored ? `${means} These scores are from the phone. ` : ''}This PC couldn't work them out just now. ${esc(pc.trouble || '')}`;
  return scored ? means : 'How sure each value is shows for the place selected on the phone and places with All sources on, once the phone has version 1.20.';
}

/** Draws [p]'s hours into [el], which must be new or empty. */
export function drawHours(el, p) {
  if (!el) return;
  const hs = hoursOf(p, Date.now() / 1000);
  if (!hs.length) return;
  const scored = hs.some((h) => Object.keys(h.agree).length);
  if (kept.place !== p.id) Object.assign(kept, { place: p.id, t: null, scroll: 0 });
  let pick = Math.max(0, hs.findIndex((h) => h.t === kept.t));
  let width = 0;
  const row = (y, text, cls = '') => `<div style="top:${y}px" class="${cls}">${text}</div>`;

  const choose = (i, focus) => {
    pick = i;
    kept.t = hs[i].t;
    el.querySelectorAll('.hours-pick').forEach((b, n) => {
      b.setAttribute('aria-pressed', n === i);
      b.tabIndex = n === i ? 0 : -1;
      if (n === i && focus) b.focus();
    });
    el.querySelector('.hours-details').innerHTML = details(p, hs[i], scored);
  };
  const render = () => {
    width = el.clientWidth;
    if (!width) return;
    // A day fits across a wide window; the second day is reached by scrolling.
    const cw = Math.max(44, Math.floor((width - LEFT) / 24));
    el.innerHTML = `<div class="hours">
        <div class="hours-names small muted" style="width:${LEFT}px">
          ${row(100, `Temperature${scored ? '<br><span>shaded: sources</span>' : ''}`)}${row(178, `Rain chance${scored ? '<br><span>line: sources</span>' : ''}`)}${row(233, 'Wind, km/h')}${row(255, 'Humidity, %')}
          ${scored ? `${row(288, 'How sure, 1 to 4', 'strong')}${MEASURES.map(([, name], n) => row(314 + n * 22, name)).join('')}` : ''}</div>
        <div class="hours-scroll"><div class="hours-in" style="width:${cw * hs.length}px">${chart(p, hs, cw, scored)}
          ${hs.map((h, i) => `<button type="button" class="hours-pick" style="left:${cw * i}px;width:${cw}px" aria-label="${esc(spoken(p, h))}"></button>`).join('')}</div></div>
      </div>
      <div class="hours-details" aria-live="polite"></div>
      <p class="small muted" style="margin:10px 0 0">Choose an hour for its details, and scroll right for the second day. Shaded hours are night.
        ${sureNote(p, scored)}</p>`;
    const scroll = el.querySelector('.hours-scroll');
    scroll.scrollLeft = kept.scroll;
    scroll.addEventListener('scroll', () => { kept.scroll = scroll.scrollLeft; }, { passive: true });
    choose(pick);
  };
  render();
  el.addEventListener('click', (e) => {
    const i = [...el.querySelectorAll('.hours-pick')].indexOf(e.target.closest('.hours-pick'));
    if (i >= 0) choose(i);
  });
  el.addEventListener('keydown', (e) => {
    const step = { ArrowLeft: -1, ArrowRight: 1 }[e.key];
    if (!step || !e.target.closest('.hours-pick')) return;
    e.preventDefault();
    choose(Math.max(0, Math.min(hs.length - 1, pick + step)), true);
  });
  const ro = new ResizeObserver(() => {
    if (!el.isConnected) ro.disconnect();
    else if (el.clientWidth !== width) render();
  });
  ro.observe(el);
}

/** Draws [p]'s hours again where [el] was, keeping the chosen hour, the scroll and the keyboard focus. */
export function redrawHours(el, p) {
  const focused = el.contains(document.activeElement);
  const fresh = el.cloneNode(false);
  el.replaceWith(fresh);
  drawHours(fresh, p);
  if (focused) fresh.querySelector('.hours-pick[aria-pressed=true]')?.focus({ preventScroll: true });
}
