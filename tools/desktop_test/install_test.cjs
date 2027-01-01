// Installs the Windows app on this machine and updates it for real, from a stand-in for GitHub.
//
//   node tools/desktop_test/install_test.cjs <this version's setup.exe> <newer version's setup.exe> <newer version> <screenshot folder>
//
// Runs on Windows in CI (needs playwright-core). It replaces any WeatherTrack installed for this user,
// so don't run it on a PC where you use the app. No real account, key or data is used.
const { spawn, execFileSync } = require('child_process');
const assert = require('assert');
const crypto = require('crypto');
const fs = require('fs');
const http = require('http');
const path = require('path');
const { chromium } = require('playwright-core');

const [setup, newerSetup, newer, shots] = process.argv.slice(2);
if (!process.env.CI) { console.error('This replaces the installed app, so it only runs in CI.'); process.exit(1); }
const LOCAL = process.env.LOCALAPPDATA;
const EXE = path.join(LOCAL, 'WeatherTrack', 'weathertrack.exe');
const DATA = path.join(LOCAL, 'app.weathertrack.desktop');
const KEPT = path.join(DATA, 'updates.json');
const CDP = 9333;
const sleep = (ms) => new Promise((ok) => setTimeout(ok, ms));
const ps = (cmd) => execFileSync('powershell', ['-NoProfile', '-Command', cmd], { encoding: 'utf8' }).trim();
const exeVersion = () => ps(`(Get-Item '${EXE}').VersionInfo.ProductVersion`);
const listedVersion = () => ps("(Get-ItemProperty 'HKCU:\\Software\\Microsoft\\Windows\\CurrentVersion\\Uninstall\\WeatherTrack').DisplayVersion");
const pids = () => ps('(Get-Process weathertrack -ErrorAction SilentlyContinue).Id').split(/\s+/).filter(Boolean);
const kept = () => JSON.parse(fs.readFileSync(KEPT, 'utf8'));

async function until(what, fn, ms = 60_000) {
  const end = Date.now() + ms;
  let last = '';
  for (;;) {
    let got;
    try { got = await fn(); } catch (e) { last = `, last error: ${e.message}`; }
    if (got) return got;
    if (Date.now() > end) throw new Error('Waited too long: ' + what + last);
    await sleep(300);
  }
}

/** What the app looks like from outside, for a failure that can't be seen in the page. */
function describe() {
  const show = (what, cmd) => { try { console.log(`--- ${what}\n${ps(cmd)}`); } catch (e) { console.log(what, e.message); } };
  show('processes', "Get-CimInstance Win32_Process | Where-Object { $_.Name -match 'weathertrack|msedgewebview2|setup' } | Select-Object ProcessId, Name, CommandLine | Format-List | Out-String -Width 1500");
  show('listening', `Get-NetTCPConnection -State Listen -LocalPort ${CDP} -ErrorAction SilentlyContinue | Out-String`);
  show('app errors', "Get-WinEvent -FilterHashtable @{LogName='Application'; Level=2} -MaxEvents 5 -ErrorAction SilentlyContinue | Format-List TimeCreated, Message | Out-String -Width 500");
  show('app folder', `Get-ChildItem '${DATA}' | Out-String`);
  show('screen', `Add-Type -AssemblyName System.Windows.Forms,System.Drawing; $b=[Windows.Forms.SystemInformation]::VirtualScreen; $i=New-Object Drawing.Bitmap $b.Width,$b.Height; [Drawing.Graphics]::FromImage($i).CopyFromScreen($b.Location,[Drawing.Point]::Empty,$b.Size); $i.Save('${path.join(shots, 'screen.png')}')`);
}

// ---- The stand-in for GitHub ----
const good = fs.readFileSync(newerSetup);
const github = { mode: 'ok', requests: [] };
const server = http.createServer((req, res) => {
  github.requests.push({ url: req.url, headers: req.headers });
  if (github.mode === 'down') return res.writeHead(503).end();
  if (req.url.startsWith('/download/')) {
    const body = Buffer.from(good);
    if (github.mode === 'changed') body[body.length >> 1] ^= 1;
    return res.writeHead(200, { 'Content-Length': body.length }).end(body);
  }
  const rel = (version, assets) => ({ tag_name: 'v' + version, draft: false, prerelease: false, body: `What ${version} brings\nmore`, published_at: '2026-12-01T00:00:00Z', assets });
  return res.end(JSON.stringify([
    rel('100.0.0', [{ name: 'weathertrack-100.0.0.apk', size: 3, digest: null, browser_download_url: 'x' }]), // Android only
    rel(newer, [{ name: `WeatherTrack_${newer}_x64-setup.exe`, size: good.length, digest: 'sha256:' + crypto.createHash('sha256').update(good).digest('hex'),
      browser_download_url: `http://127.0.0.1:${server.address().port}/download/x-setup.exe` }]),
  ]));
});

// ---- The stand-in for Dropbox and the weather services, for recording ----
const answers = path.join(__dirname, '../../desktop/recorder/tests/data');
// The saved answers were fetched at this time. The app leaves out hours that have passed, so they are moved on by
// whole days to be a forecast from today.
const FETCHED_S = 1798412656;
const moved = Math.floor((Date.now() / 1000 - FETCHED_S) / 86400) * 86400;
const answer = (name) => fs.readFileSync(path.join(answers, `${name}.json`), 'utf8')
  .replace(/\b1[78]\d{8}\b/g, (t) => Number(t) + moved)
  .replace(/\b\d{4}-\d\d-\d\dT\d\d:\d\d:\d\dZ/g, (t) => new Date(Date.parse(t) + moved * 1000).toISOString().replace('.000', ''));
const place = (id) => ({ id, name: `Place ${id}`, lat: -10 - id, lon: 170, savesSources: id === 2 });
const world = { '/web/now.json': Buffer.from(JSON.stringify({ selectedPlaceId: 1, places: [place(1), place(2)] })) };
const records = http.createServer((req, res) => {
  const chunks = [];
  req.on('data', (c) => chunks.push(c)).on('end', () => {
    const service = req.url.split('/')[1];
    if (service === 'dropbox') return res.end('{"access_token":"A"}');
    if (service === 'content') {
      const file = JSON.parse(req.headers['dropbox-api-arg']).path;
      if (req.url.endsWith('/upload')) { world[file] = Buffer.concat(chunks); return res.end('{}'); }
      return world[file] ? res.end(world[file]) : res.writeHead(409).end('{"error_summary":"path/not_found/"}');
    }
    const name = { ensemble: 'ensemble', metno: 'metno' }[service] || (req.url.includes('&models=') ? 'models' : 'forecast');
    return res.end(answer(name));
  });
});
const pcStatus = () => JSON.parse(world['/pc/status.json'] || '{}');
// The app's own window, by its title. The process also has helper windows that count as visible but show nothing.
const windowShown = () => ps(`Add-Type -Namespace W -Name U -MemberDefinition '
  [DllImport("user32.dll", CharSet = CharSet.Unicode)] public static extern IntPtr FindWindowW(IntPtr c, string title);
  [DllImport("user32.dll")] public static extern bool IsWindowVisible(IntPtr w);'
  $w = [W.U]::FindWindowW([IntPtr]::Zero, 'WeatherTrack')
  if ($w -eq [IntPtr]::Zero) { throw 'no window' }
  [W.U]::IsWindowVisible($w)`) === 'True';
const startsWithWindows = () => ps("(Get-ItemProperty 'HKCU:\\Software\\Microsoft\\Windows\\CurrentVersion\\Run').WeatherTrack");

/** Lets this test look inside the window. A policy, because WebView2 can ignore the environment variable for it. */
function allowDebugging(on) {
  for (const root of ['HKCU', 'HKLM']) {
    const key = `${root}\\Software\\Policies\\Microsoft\\Edge\\WebView2\\AdditionalBrowserArguments`;
    const args = on ? ['add', key, '/v', 'weathertrack.exe', '/d', `--remote-debugging-port=${CDP}`, '/f'] : ['delete', key, '/v', 'weathertrack.exe', '/f'];
    try { execFileSync('reg', args, { stdio: 'ignore' }); } catch (e) { console.log(`Policy in ${root}: ${e.message}`); }
  }
}

let browser = null;
async function open(extra = {}, args = []) {
  spawn(EXE, args, {
    detached: true, stdio: 'ignore',
    env: { ...process.env, ...extra, WEATHERTRACK_UPDATE_SERVER: `http://127.0.0.1:${server.address().port}`,
      WEATHERTRACK_RECORD_SERVER: `http://127.0.0.1:${records.address().port}` },
  }).unref();
  browser = await until('the window opens', () => chromium.connectOverCDP(`http://127.0.0.1:${CDP}`));
  const page = await until('the page loads', () => browser.contexts()[0].pages().find((p) => p.url().includes('tauri.localhost')));
  page.setDefaultTimeout(30_000);
  await page.locator('main .card').first().waitFor();
  return page;
}
async function close() {
  await browser?.close().catch(() => {});
  browser = null;
  try { execFileSync('taskkill', ['/IM', 'weathertrack.exe'], { stdio: 'ignore' }); } catch { /* not running */ }
  await until('the app closes', () => pids().length === 0, 20_000);
}

let failed = 0;
async function check(name, fn) {
  const t0 = Date.now();
  try { await fn(); console.log(`ok   ${name} (${Math.round((Date.now() - t0) / 1000)} s)`); } catch (e) { failed++; console.log('FAIL', name, '\n    ', e.stack); if (failed === 1) describe(); }
}

/** Clicks Update and restart, and waits until the newer version runs by itself. */
async function update(page) {
  const before = pids();
  await page.goto('http://tauri.localhost/#settings');
  await page.click('#look').catch(() => {});
  await page.locator('#updateNow').waitFor();
  await page.evaluate(() => { localStorage.setItem('wt.test', 'still here'); });
  await page.locator('#updateNow').dblclick();
  await until('the newer version is installed', () => exeVersion().startsWith(newer), 120_000);
  await until('it is open again', () => pids().length > 0 && !pids().some((p) => before.includes(p)));
  await until('it notes the new version', () => kept().version === newer);
  await until('the updates folder is empty', () => !fs.existsSync(path.join(DATA, 'updates')), 90_000);
  assert.equal(listedVersion(), newer);
}

(async () => {
  fs.mkdirSync(shots, { recursive: true });
  await new Promise((ok) => server.listen(0, '127.0.0.1', ok));
  await new Promise((ok) => records.listen(0, '127.0.0.1', ok));
  let page;
  let first;

  await check('installs without questions and opens', async () => {
    execFileSync(setup, ['/S'], { timeout: 120_000 });
    await until('it is installed', () => fs.existsSync(EXE));
    first = listedVersion();
    allowDebugging(true);
    page = await open();
    await page.locator('h1', { hasText: 'Sign in with Dropbox' }).waitFor();
    await page.screenshot({ path: path.join(shots, 'sign-in.png') });
  });

  if (!page) process.exit(1); // nothing below can work

  await check('the page works in the app: code sign-in link, SQL and saving a file', async () => {
    const problems = [];
    page.on('console', (m) => { if (/Content Security Policy|Refused to/.test(m.text())) problems.push(m.text()); });
    await page.fill('#key', 'testkey123');
    await page.click('#getCode');
    const link = await page.locator('#codeLink a').getAttribute('href');
    assert.ok(link.startsWith('https://www.dropbox.com/oauth2/authorize?') && !link.includes('redirect_uri'));
    const csv = await page.evaluate(async () => {
      const db = await import('./js/db.js');
      const [r] = await db.q('SELECT 41 + 1 AS n');
      return [r.n, await (await db.exportQuery('SELECT 42 AS n', 'csv')).text()];
    });
    assert.deepEqual(csv, [42, 'n\n42\n']);
    // Connecting for this test sends downloads elsewhere; put back what the app does by itself.
    await (await browser.newBrowserCDPSession()).send('Browser.setDownloadBehavior', { behavior: 'default' });
    const name = `weathertrack-test-${Date.now()}.csv`;
    await page.evaluate((n) => {
      const a = document.createElement('a');
      a.href = URL.createObjectURL(new Blob(['n\n42\n']));
      a.download = n;
      a.click();
    }, name);
    await until('the file is in Downloads', () => fs.existsSync(path.join(process.env.USERPROFILE, 'Downloads', name)), 20_000);
    assert.deepEqual(problems, []);
  });

  await check('Dropbox answers this app (a made-up sign-in is refused, not blocked)', async () => {
    const got = await page.evaluate(async () => {
      const r = await fetch('https://api.dropboxapi.com/oauth2/token', { method: 'POST', body: new URLSearchParams({ grant_type: 'refresh_token', refresh_token: 'x', client_id: 'x' }) });
      return r.status;
    });
    assert.ok(got >= 400 && got < 500, String(got));
  });

  await check('Settings opens without a sign-in, and offers the newest with an installer', async () => {
    await page.click('text=Settings and updates');
    await page.click('#look');
    await page.locator('#updateNow').waitFor();
    assert.match(await page.locator('#version').textContent(), new RegExp(`Version ${newer} is out`));
    assert.equal(await page.locator('#update a').textContent(), `New version ${newer}`);
    await page.screenshot({ path: path.join(shots, 'update-available.png') });
  });

  await check('says so when GitHub has trouble, and keeps working', async () => {
    github.mode = 'down';
    await page.click('#look');
    await page.locator('#version .err', { hasText: 'GitHub answered with an error' }).waitFor();
    github.mode = 'ok';
  });

  await check('refuses an installer with one changed byte', async () => {
    github.mode = 'changed';
    await page.click('#updateNow');
    await page.locator('#version .err', { hasText: "isn't the file that was published" }).waitFor();
    await page.screenshot({ path: path.join(shots, 'refused.png') });
    assert.ok(!fs.existsSync(path.join(DATA, 'updates')));
    assert.equal(exeVersion(), first);
    github.mode = 'ok';
  });

  await check('a failed save stops the update', async () => {
    await page.evaluate(() => { window.realSet = Storage.prototype.setItem; Storage.prototype.setItem = () => { throw new Error('disk full'); }; });
    await page.click('#updateNow');
    await page.locator('#version .err', { hasText: 'nothing was installed' }).waitFor();
    await page.evaluate(() => { Storage.prototype.setItem = window.realSet; });
    assert.ok(!fs.existsSync(path.join(DATA, 'updates')));
    assert.equal(exeVersion(), first);
  });

  await check('sends nothing about the person', async () => {
    for (const r of github.requests) {
      assert.deepEqual(Object.keys(r.headers).sort().filter((h) => !['accept', 'host', 'user-agent'].includes(h)), []);
      assert.equal(r.headers['user-agent'], `WeatherTrack/${first}`);
    }
  });

  await check('Update and restart: closes, installs and opens again', () => update(page));

  await check('the same data is there afterwards', async () => {
    await close();
    fs.writeFileSync(KEPT, JSON.stringify({ ...kept(), version: first })); // so that the message shows again
    page = await open();
    await page.locator('.toast', { hasText: `This is now version ${newer}.` }).waitFor();
    assert.equal(await page.evaluate(() => localStorage.getItem('wt.test')), 'still here');
    await page.goto('http://tauri.localhost/#settings');
    await page.locator('#version', { hasText: 'This is the newest' }).waitFor();
    await page.screenshot({ path: path.join(shots, 'updated.png') });
  });

  await check('the same with an app that takes 6 seconds to close', async () => {
    await close();
    execFileSync(setup, ['/S'], { timeout: 120_000 });
    await until('the first version is back', () => exeVersion() === first);
    page = await open({ WEATHERTRACK_CLOSE_DELAY_MS: '6000' });
    await update(page);
  });

  await check('records other places, and starts with Windows', async () => {
    await close();
    page = await open();
    await page.evaluate(() => { localStorage.setItem('wt.appKey', 'testkey123'); localStorage.setItem('wt.refreshToken', 'made up'); });
    await page.goto('http://tauri.localhost/#settings');
    await page.reload();
    await page.click('#recordOn');
    await page.locator('#record', { hasText: 'Last recorded' }).waitFor();
    assert.match(await page.locator('#record li').first().textContent(), /Place 2 with all sources/);
    assert.equal(await page.locator('#record .err').count(), 0);
    assert.equal(pcStatus().active, true);
    assert.ok(Object.keys(world).some((f) => f.startsWith('/pc/data/source_hour/2/')) && !Object.keys(world).some((f) => /\/1\/[^/]*$/.test(f)));
    assert.equal(startsWithWindows().toLowerCase(), `"${EXE}" --background`.toLowerCase());
    await page.screenshot({ path: path.join(shots, 'recording.png') });
  });

  await check('works out how sure each hour is, on this PC', async () => {
    const got = await page.evaluate(async () => (await import('./js/desktop.js')).confidence({ lat: -11, lon: 170 }));
    assert.equal(got.trouble, null);
    assert.ok(got.sources > 9, String(got.sources));
    assert.ok(got.hours.length > 12, String(got.hours.length));
  });

  await check('closing the window leaves it recording, and opening it again shows the window', async () => {
    const before = pids();
    assert.equal(windowShown(), true);
    execFileSync('taskkill', ['/IM', 'weathertrack.exe'], { stdio: 'ignore' }); // asks the window to close
    await until('the window is hidden', () => windowShown() === false, 20_000);
    assert.deepEqual(pids(), before);
    spawn(EXE, [], { detached: true, stdio: 'ignore' }).unref();
    await until('the window is back', () => windowShown() && pids().length === 1);
    assert.deepEqual(pids(), before);
  });

  await check('started by Windows it records without a window', async () => {
    await browser.close().catch(() => {});
    execFileSync('taskkill', ['/F', '/IM', 'weathertrack.exe'], { stdio: 'ignore' });
    await until('it is gone', () => pids().length === 0);
    const { seenAt } = pcStatus();
    page = await open({}, ['--background']);
    await until('it records again', () => pcStatus().seenAt > seenAt);
    assert.equal(windowShown(), false);
  });

  await check('turned off, it tells the phone, no longer starts with Windows, and closes', async () => {
    spawn(EXE, [], { detached: true, stdio: 'ignore' }).unref(); // as someone would, to get to Settings
    await until('the window is there', windowShown);
    await page.goto('http://tauri.localhost/#settings');
    await page.click('#recordOn');
    await until('the phone is told', () => pcStatus().active === false);
    await until('it is off', () => startsWithWindows() === '');
    await until('the page agrees', async () => !(await page.locator('#recordOn').isChecked()) && (await page.locator('#recordOn').isEnabled()));
    await close();
  });

  await close().catch(() => {});
  allowDebugging(false);
  records.close();
  server.close();
  process.exit(failed ? 1 : 0);
})().catch((e) => { console.error(e); process.exit(1); });
