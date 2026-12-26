// Settings, only in the installed Windows app: which version runs, and updating it.
import { esc, ago } from '../format.js';
import { updateState, onUpdateState, lookNow, setAuto, updateAndRestart } from '../desktop.js';

let stop = null;

export function render(el, { isCurrent }) {
  el.innerHTML = '<h1>Settings</h1><div class="card" id="version" style="margin-top:12px"></div>';
  const box = el.querySelector('#version');
  stop?.();
  stop = onUpdateState(() => { if (isCurrent()) draw(box); else stop(); });
  draw(box);
}

const date = (v) => new Date(v).toLocaleDateString('en-NZ', { day: 'numeric', month: 'long', year: 'numeric' });
const notes = (list) => `<ul>${list.map((r) => `<li><b>${esc(r.version)}</b> ${esc(r.what)}</li>`).join('')}</ul>`;

function status({ view: v, working, error }) {
  if (working === 'save' || v.phase === 'installing') return '<p role="status">Saving everything, and then the app closes. It opens again by itself.</p>';
  if (working === 'fetch' || v.phase === 'fetching') return `<p role="status">Fetching it: ${v.percent}%</p><progress max="100" value="${v.percent}" aria-label="Download"></progress>`;
  if (v.newer.length) {
    return `<h3>Version ${esc(v.newer[0].version)} is out</h3>${notes(v.newer)}
      <p><button class="primary" id="updateNow" ${working ? 'disabled' : ''}>Update and restart</button></p>`;
  }
  if (working === 'look') return '<p role="status">Looking…</p>';
  if (error) return '';
  const brought = v.brought.length ? `<p class="small muted">What the last update brought:</p>${notes(v.brought)}` : '';
  return (v.checkedAt ? `<p>This is the newest, checked ${ago(v.checkedAt)}.</p>` : '<p>Not checked for a newer version yet.</p>') + brought;
}

function draw(box) {
  const s = updateState();
  const v = s.view;
  if (!v) { box.innerHTML = '<p class="muted">Loading…</p>'; return; }
  const html = `
    <h2>This version</h2>
    <p><b>${esc(v.version)}</b> <span class="muted">since ${date(v.since)}${v.previous ? `, before that ${esc(v.previous)}` : ''}</span></p>
    ${status(s)}
    ${s.error ? `<p class="err" role="alert">${esc(s.error)}</p><p class="small">This version keeps working. You can also <a href="${esc(v.page)}" target="_blank" rel="noopener">install a version by hand</a>.</p>` : ''}
    <div class="row">
      <button id="look" ${s.working || v.phase !== 'idle' ? 'disabled' : ''}>Look now</button>
      <label class="small"><input type="checkbox" id="auto" ${v.auto ? 'checked' : ''}> Look for new versions a few times a day</label>
    </div>
    <p class="small muted">Nothing is installed until you click. Looking asks GitHub for the list of versions and sends nothing about you.</p>`;
  if (box.dataset.html === html) return; // keep the keyboard focus while nothing changes
  box.dataset.html = html;
  box.innerHTML = html;
  box.querySelector('#look').onclick = lookNow;
  box.querySelector('#auto').onchange = (e) => setAuto(e.target.checked);
  const now = box.querySelector('#updateNow');
  if (now) now.onclick = updateAndRestart;
}
