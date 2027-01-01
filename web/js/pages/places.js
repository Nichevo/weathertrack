// Places: every saved place side by side, from now.json.
import { esc, temp, pct, mm, kmh, time, today as todayAt, ago, hourNow } from '../format.js';
import { draw, base } from '../charts.js';
import { dayBarKey, drawDayBar, hasDayBar } from '../daybar.js';
import { setPlace } from '../app.js';
import { ratingBadge } from './today.js';

export async function render(el, { now }) {
  const nowS = Date.now() / 1000;
  const places = [...now.places].sort((a, b) => a.sortOrder - b.sortOrder);
  el.innerHTML = `
    <h1>Places</h1><p class="muted small">Every saved place, as the phone last stored it. Click a place to open it on Today.</p>
    ${places.some(hasDayBar) ? `<div style="margin-bottom:12px">${dayBarKey()}</div>` : ''}
    <div class="grid">${places.map((p) => {
      const d0 = (p.daily || []).find((d) => d.date === todayAt(p.timezone));
      const w = (p.walks || [])[0];
      return `<div class="card span-4" style="cursor:pointer" data-open="${p.id}">
        <div class="row spread"><h2 style="margin:0">${esc(p.name)}</h2><span class="muted small">${time(nowS, p.timezone)} local</span></div>
        <div class="muted small">${esc(p.country || '')}${p.fetchedAt ? ` · forecast ${ago(p.fetchedAt)}` : ' · no forecast yet'}</div>
        <div class="hero" style="margin:8px 0"><div class="temp" style="font-size:2.4rem">${temp(p.current?.temp)}</div>
          <div class="small"><b>${esc(p.current?.text || '')}</b><br>Today ${temp(d0?.max)} / ${temp(d0?.min)} · rain ${mm(d0?.mm)} (${pct(d0?.chance)})<br>Wind ${kmh(p.current?.wind)}, gusts ${kmh(p.current?.gust)}${hourNow(p)?.hum != null ? `<br>Humidity ${pct(hourNow(p).hum)}` : ''}</div></div>
        <div data-daybar="${p.id}" style="margin-bottom:8px"></div>
        <div class="small"><b>Take:</b> ${esc(p.kit?.headline || '–')}</div>
        ${p.rain?.startsAt ? `<div class="small">Rain from about ${time(p.rain.startsAt, p.timezone)}</div>` : ''}
        ${(p.alerts || []).map((a) => `<div class="small">⚠ ${esc(a.text)}</div>`).join('')}
        ${(p.warnings || []).length ? `<div class="small"><b>${p.warnings.length} official warning${p.warnings.length > 1 ? 's' : ''}</b></div>` : ''}
        ${w ? `<div class="small">${esc(w.name)} walk ${ratingBadge(w.rating)}</div>` : ''}
        <div class="chart" id="spark-${p.id}"></div>
      </div>`;
    }).join('')}</div>`;
  el.querySelectorAll('[data-open]').forEach((c) => c.addEventListener('click', () => { location.hash = '#today'; setPlace(Number(c.dataset.open)); }));
  for (const p of places) {
    drawDayBar(el.querySelector(`[data-daybar="${p.id}"]`), p);
    const hours = (p.hourly || []).filter((h) => h.t >= nowS).slice(0, 48).map((h) => ({ ...h, d: new Date(h.t * 1000) }));
    if (!hours.length) continue;
    draw(document.getElementById(`spark-${p.id}`), (Plot, width, c) => Plot.plot({
      ...base(width, 110, c, { marginLeft: 30, marginBottom: 22 }), x: { type: 'time', label: null, ticks: 4 },
      y: { label: null, grid: true, ticks: 3 },
      marks: [
        Plot.lineY(hours, { x: 'd', y: 'temp', stroke: c.temp, strokeWidth: 2, curve: 'monotone-x' }),
        Plot.tip(hours, Plot.pointerX({ x: 'd', y: 'temp', title: (h) => `${time(h.t, p.timezone)}: ${temp(h.temp)}, rain ${pct(h.chance)}, humidity ${pct(h.hum)}`, fill: c.surface })),
      ],
    }));
  }
}
