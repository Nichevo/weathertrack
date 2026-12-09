// Small wrappers around Observable Plot so every chart shares the same look: thin marks, recessive
// grid, a hover tip, and colours from the palette in app.css (light and dark).
import { cssVar } from './format.js';

const PLOT = 'https://cdn.jsdelivr.net/npm/@observablehq/plot@0.6.19/+esm';
let plotP = null;
export const plot = () => (plotP ||= import(PLOT));

export const colors = () => ({
  rain: cssVar('series-1'), temp: cssVar('series-2'), s: [1, 2, 3, 4, 5, 6, 7, 8].map((i) => cssVar(`series-${i}`)),
  text: cssVar('text-primary'), muted: cssVar('text-secondary'), grid: cssVar('grid'), surface: cssVar('surface-1'),
});

/** Renders a Plot chart into [el] at its current width; re-renders when the width changes. */
export async function draw(el, make) {
  const Plot = await plot();
  const render = () => {
    const width = Math.max(280, el.clientWidth || 600);
    const node = make(Plot, width, colors());
    node.style.background = 'transparent';
    el.replaceChildren(node);
  };
  render();
  let last = el.clientWidth;
  const ro = new ResizeObserver(() => {
    if (Math.abs(el.clientWidth - last) > 30) { last = el.clientWidth; render(); }
  });
  ro.observe(el);
}

/** Common options: recessive axes and grid, system font. */
export function base(width, height, c, extra = {}) {
  return {
    width, height, marginLeft: 44, marginRight: 16, marginTop: 12, marginBottom: 30,
    style: { fontSize: '12px', color: c.muted, fontFamily: 'inherit', overflow: 'visible' },
    ...extra,
  };
}

/** A legend line above a chart: [{label, color, kind: 'line'|'box'|'dash'}]. */
export function legend(items) {
  return `<div class="legend">${items
    .map((i) => `<span><i class="${i.kind === 'box' ? 'box' : i.kind === 'dash' ? 'dash' : ''}" style="background:${i.color};color:${i.color}"></i>${i.label}</span>`)
    .join('')}</div>`;
}
