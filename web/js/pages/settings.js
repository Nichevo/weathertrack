// Settings, only in the installed Windows app: recording other places, which version runs, and updating it.
import { esc, ago } from '../format.js';
import { updateState, onUpdateState, lookNow, setAuto, updateAndRestart, recordView, setRecording } from '../desktop.js';

let stop = null;

export function render(el, { isCurrent }) {
  el.innerHTML = '<h1>Settings</h1><div class="card" id="record" style="margin-top:12px"></div><div class="card" id="version" style="margin-top:12px"></div>';
  drawRecord(el.querySelector('#record'), isCurrent);
  const box = el.querySelector('#version');
  stop?.();
  stop = onUpdateState(() => { if (isCurrent()) draw(box); else stop(); });
  draw(box);
}

let recordTimer = 0;
let changing = false;
let recordError = '';

function recordStatus(v) {
  if (v.replaced) return '<p>Another PC has taken over the recording, so it is off here.</p>';
  if (!v.on) return '';
  if (!v.signedIn) return '<p class="err">Paused: sign in to Dropbox first.</p>';
  const names = v.places.map((p) => `<li>${esc(p.name)}${p.sources ? ' <span class="muted">with all sources</span>' : ''}</li>`).join('');
  const size = v.bytes > 1048576 ? `${(v.bytes / 1048576).toFixed(1)} MB` : `${Math.round(v.bytes / 1024)} KB`;
  return `${v.trouble ? `<p class="err" role="alert">${esc(v.trouble)} Trying again within 10 minutes.</p>` : ''}
    <p role="status">${v.working ? 'Recording now…' : v.doneAt ? `Last recorded ${ago(v.doneAt * 1000)}.` : 'Starting…'} ${v.files ? `<span class="muted">${v.files} files in Dropbox, ${size}.</span>` : ''}</p>
    ${names ? `<ul>${names}</ul>` : v.doneAt ? '<p>There are no other places to record: the phone has only the selected one.</p>' : ''}`;
}

async function drawRecord(box, isCurrent) {
  clearTimeout(recordTimer);
  if (!isCurrent()) return;
  try {
    const v = await recordView();
    if (!isCurrent()) return;
    const html = `
      <h2>Record your other places on this PC</h2>
      <label><input type="checkbox" id="recordOn" ${v.on ? 'checked' : ''} ${changing ? 'disabled' : ''}> Record every hour, and start with Windows</label>
      ${recordError ? `<p class="err" role="alert">${esc(recordError)}</p>` : ''}
      ${recordStatus(v)}
      <p class="small muted">Saves the forecasts for every place except the one selected on your phone, so the phone can fetch those only every 6 hours.
        Places with "All sources" on get every source too. Closing the window leaves it running by the clock; nothing is recorded while the PC is off or asleep.
        If this PC records nothing for about 3 hours, the phone goes back to doing it all until this PC records again.</p>`;
    if (box.dataset.html !== html) {
      box.dataset.html = html;
      box.innerHTML = html;
      box.querySelector('#recordOn').onchange = async (e) => {
        const on = e.target.checked;
        changing = true;
        recordError = '';
        e.target.disabled = true;
        try { await setRecording(on); } catch (err) { recordError = err?.message || String(err); }
        changing = false;
        box.dataset.html = '';
        drawRecord(box, isCurrent);
      };
    }
  } catch (e) {
    box.innerHTML = `<p class="err">${esc(e?.message || e)}</p>`;
  }
  clearTimeout(recordTimer);
  recordTimer = setTimeout(() => drawRecord(box, isCurrent), 2000);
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
