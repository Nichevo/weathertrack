// Drives the web page (web/) in Chromium against a pretend Dropbox: signing in, staying signed in,
// signing out, and the DuckDB pages. The page is served with the Content-Security-Policy in web/_headers.
//
//   node tools/web_test/web_test.cjs        (needs Playwright with Chromium, and jsDelivr reachable)
//
// No real account, key or data is used.
const http = require('http');
const fs = require('fs');
const path = require('path');
const zlib = require('zlib');
const assert = require('assert');
const { chromium } = require('playwright');

const WEB = path.join(__dirname, '../../web');
const TYPES = { '.html': 'text/html', '.js': 'text/javascript', '.css': 'text/css', '.svg': 'image/svg+xml', '.png': 'image/png', '.webmanifest': 'application/manifest+json' };
const headers = Object.fromEntries(
  fs.readFileSync(path.join(WEB, '_headers'), 'utf8').split('/js/*')[0].split('\n').filter((l) => /^\s+\S+:/.test(l))
    .map((l) => l.trim()).map((l) => [l.slice(0, l.indexOf(':')), l.slice(l.indexOf(':') + 1).trim()]),
);
const server = http.createServer((req, res) => {
  const file = path.join(WEB, decodeURIComponent(new URL(req.url, 'http://x').pathname).replace(/\/$/, '/index.html'));
  if (!file.startsWith(WEB) || !fs.existsSync(file)) return res.writeHead(404).end();
  return res.writeHead(200, { ...headers, 'Content-Type': TYPES[path.extname(file)] || 'application/octet-stream' }).end(fs.readFileSync(file));
});

// ---- The pretend phone data ----
const H = 3600;
const nowS = () => Math.floor(Date.now() / 1000);
const hour0 = Math.floor(nowS() / H) * H;
const gz = (rows) => zlib.gzipSync(rows.map((r) => r.join(',')).join('\n') + '\n');
const iso = (n) => new Date(Date.now() + n * 86400e3).toISOString().slice(0, 10);
// What the phone sends for the explainers and the comfort map: written by core's TodayExtrasTest, so it is the app's own output.
const extras = JSON.parse(fs.readFileSync(path.join(__dirname, 'today_extras.json'), 'utf8'));
const phone = {
  now: () => ({
    version: 1, generatedAt: phone.generatedAt, selectedPlaceId: 1, settings: { walkWindows: [] }, sourceLabels: {},
    ...(phone.extras ? { scales: extras.scales } : {}),
    places: [{
      ...(phone.extras ? { explain: extras.explain, comfort: extras.comfort } : {}),
      id: 1, name: 'Testville', region: 'Test', country: 'Nowhere', lat: 0, lon: 0, timezone: 'UTC', sortOrder: 0, fetchedAt: Date.now(),
      current: { temp: phone.temp, feels: 17, wind: 10, gust: 20, text: 'Clear' },
      // Rain is likely from 3 to 5 hours on, and possible for the hour after.
      hourly: Array.from({ length: 48 }, (_, i) => ({ t: hour0 + i * H, temp: 15, feels: 14, chance: i === 3 || i === 4 ? 80 : i === 5 ? 40 : 10, mm: 0, code: i === 3 || i === 4 ? 61 : 1, wind: 10, gust: 20, dir: 270, cloud: 30, ...(phone.humid ? { hum: 70, dew: 9 } : {}) })),
      daily: [{ date: iso(0), sunrise: hour0 + 7 * H, sunset: hour0 + 19 * H, ...(phone.humid ? { humMin: 55, humMax: 91, dew: 9 } : {}) }],
      ...(phone.agree ? { sources: { blend: Array.from({ length: 48 }, (_, i) => ({ t: hour0 + i * H, temp: 15.4, chance: 12, wind: 11, cloud: 35,
        // Rain is for the hour that ends at t: the sources disagree about the hour that starts 3 hours on.
        agree: { temp: [14, 17, 3], rain: i === 4 ? [5, 90, 1] : [5, 10, 4], wind: [9, 12, 4] } })) } } : {}),
    }],
  }),
  temp: 18,
  /** False for a place whose sources aren't saved, or a phone on a version before 1.20. */
  agree: true,
  generatedAt: Date.now(),
  /** False for a forecast without humidity. */
  humid: true,
  /** False for a phone on a version before the explainers. */
  extras: true,
};
const files = {
  'data/observed_day/all.csv.gz': gz([['place_id', 'date', 'temperature_max', 'temperature_min', 'temperature_mean', 'precipitation_sum', 'sunshine_duration', 'wind_gusts_max'], ...[1, 2, 3, 4, 5].map((n) => [1, iso(-n), 20 + n, 10, 15, n % 2, 3600, 40])]),
  'data/climate_day/all.csv.gz': gz([['place_id', 'date', 'relative_humidity_mean', 'dew_point_mean'], ...[1, 2, 3, 4, 5].map((n) => [1, iso(-n), 80 + n, 12]), [1, '2000-06-01', 70, 8]]),
  'data/forecast_hour/d1.csv.gz': gz([['place_id', 'issued_at', 'valid_time', 'temperature'], [1, hour0, hour0 + H, 15.5], [1, hour0, hour0 + 2 * H, 16.5]]),
  'data/forecast_hour/d2.csv.gz': gz([['place_id', 'issued_at', 'valid_time', 'temperature'], [1, hour0 + H, hour0 + 2 * H, 17]]),
  'summary/forecast_day_by_lead.csv.gz': gz([['place_id', 'date', 'lead_days', 'issued_at', 'weather_code', 'temperature_max', 'temperature_min', 'precipitation_sum', 'precipitation_probability_max', 'wind_gusts_max', 'uv_index_max'],
    ...[1, 2, 3, 4, 5].flatMap((n) => [0, 1].map((lead) => [1, iso(-n), lead, 0, 1, 21, 9, 1.5, 60, 30, 5]))]),
  'summary/rain_reliability.csv.gz': gz([['place_id', 'lead', 'chance_bucket', 'hours', 'wet_hours', 'mean_chance'], [1, '1-6 h', 10, 123, 12, 14.5], [1, '1-6 h', 60, 40, 22, 64]]),
  'summary/hourly_error_by_lead.csv.gz': gz([['place_id', 'month', 'lead_max_h', 'hours', 'temp_mae', 'temp_bias', 'wind_mae', 'cloud_mae', 'rain_right', 'rain_brier'], [1, '2026-10', 6, 700, 1.1, 0, 3, 20, 0.9, 0.1], [1, '2026-11', 6, 700, 1.2, 0, 3, 20, 0.9, 0.1]]),
};
// What the Windows app recorded for another place: its own folder, one file per place and day.
const pcFile = '/pc/data/forecast_hour/2/d.csv.gz';
files[pcFile] = gz([['pull_id', 'place_id', 'issued_at', 'valid_time', 'temperature'], [-5, 2, hour0, hour0 + H, 11], [-5, 2, hour0, hour0 + 2 * H, 12]]);
const pcManifest = () => ({ version: 1, generatedAt: Date.now(), tables: { forecast_hour: { grain: 'day', columns: [], parts: {
  [`${iso(0)}_2`]: { path: pcFile, rows: 2, fp: 'pc1', bytes: files[pcFile].length }, [`${iso(-40)}_2`]: { path: '/pc/gone', rows: 9, fp: 'pc0', bytes: 1 } } } } });
const col = (n, t) => ({ name: n, type: t });
const part = (p) => ({ path: p, rows: 2, fp: p, bytes: files[p].length, at: Date.now() });
const manifest = () => ({
  version: 1, generatedAt: Date.now(), complete: true,
  tables: {
    observed_day: { grain: 'all', columns: [col('place_id', 'INTEGER'), col('date', 'TEXT'), col('temperature_max', 'REAL'), col('temperature_min', 'REAL'), col('temperature_mean', 'REAL'), col('precipitation_sum', 'REAL'), col('sunshine_duration', 'REAL'), col('wind_gusts_max', 'REAL')], parts: { all: part('data/observed_day/all.csv.gz') } },
    climate_day: { grain: 'all', columns: [col('place_id', 'INTEGER'), col('date', 'TEXT'), col('relative_humidity_mean', 'REAL'), col('dew_point_mean', 'REAL')], parts: { all: part('data/climate_day/all.csv.gz') } },
    forecast_hour: { grain: 'day', columns: [col('pull_id', 'INTEGER'), col('place_id', 'INTEGER'), col('issued_at', 'INTEGER'), col('valid_time', 'INTEGER'), col('temperature', 'REAL')], parts: { [iso(-1)]: part('data/forecast_hour/d1.csv.gz'), [iso(0)]: part('data/forecast_hour/d2.csv.gz') } },
  },
  summaries: Object.fromEntries(['forecast_day_by_lead', 'rain_reliability', 'hourly_error_by_lead'].map((n) => [n, part(`summary/${n}.csv.gz`)])),
});

// ---- The pretend Dropbox ----
const box = { mode: 'ok', refreshes: 0, revoked: 0, codes: [], pc: false, osmReferers: [] };
const CORS = { 'Access-Control-Allow-Origin': '*', 'Access-Control-Allow-Headers': '*' };
const json = (route, status, body) => route.fulfill({ status, headers: CORS, contentType: 'application/json', body: JSON.stringify(body) });
const PIXEL = Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==', 'base64');

async function mock(context) {
  await context.route('https://www.dropbox.com/**', (route) => {
    const q = new URL(route.request().url()).searchParams;
    const back = q.get('redirect_uri');
    if (!back) return route.fulfill({ contentType: 'text/html', body: 'Your code: PASTED' });
    return route.fulfill({ status: 302, headers: { Location: `${back}?code=REDIRECTED&state=${q.get('state')}` } });
  });
  await context.route('https://api.dropboxapi.com/**', (route) => {
    const req = route.request();
    if (req.method() === 'OPTIONS') return route.fulfill({ status: 204, headers: CORS });
    if (req.url().endsWith('/auth/token/revoke')) { box.revoked++; return json(route, 200, null); }
    const body = new URLSearchParams(req.postData() || '');
    if (body.get('grant_type') === 'authorization_code') {
      box.codes.push({ code: body.get('code'), redirect: body.get('redirect_uri'), verifier: (body.get('code_verifier') || '').length });
      return json(route, 200, { access_token: 'A', refresh_token: 'R', expires_in: 14400 });
    }
    box.refreshes++;
    if (box.mode === 'offline') return route.abort();
    if (box.mode === 'busy') return json(route, 503, {});
    if (box.mode === 'blocked') return json(route, 400, { error: 'invalid_request' });
    if (box.mode === 'revoked') return json(route, 400, { error: 'invalid_grant', error_description: 'refresh token is invalid or revoked' });
    return json(route, 200, { access_token: 'A', expires_in: 14400 });
  });
  await context.route('https://content.dropboxapi.com/**', (route) => {
    if (route.request().method() === 'OPTIONS') return route.fulfill({ status: 204, headers: CORS });
    const p = JSON.parse(route.request().headers()['dropbox-api-arg']).path.replace('/web/', '');
    if (p === 'now.json') return json(route, 200, phone.now());
    if (p === '/pc/manifest.json') return box.pc ? json(route, 200, pcManifest()) : json(route, 409, { error_summary: 'path/not_found/' });
    if (p === 'manifest.json') return json(route, 200, manifest());
    if (files[p]) return route.fulfill({ status: 200, headers: CORS, contentType: 'application/octet-stream', body: files[p] });
    return json(route, 409, { error_summary: 'path/not_found/' });
  });
  await context.route('https://tile.openstreetmap.org/**', async (route) => {
    box.osmReferers.push((await route.request().allHeaders()).referer);
    return route.fulfill({ contentType: 'image/png', body: PIXEL });
  });
  await context.route('https://api.rainviewer.com/**', (route) => json(route, 200, { host: 'https://tilecache.rainviewer.com', radar: { past: [{ time: hour0, path: '/v2/radar/x' }] } }));
  await context.route('https://tilecache.rainviewer.com/**', (route) => route.fulfill({ contentType: 'image/png', body: PIXEL }));
}

let failed = 0;
async function check(name, fn) {
  try { await fn(); console.log('ok  ', name); } catch (e) { failed++; console.log('FAIL', name, '\n    ', String(e.message).split('\n').slice(0, 6).join('\n     ')); }
}
/** With WEB_TEST_SHOTS=<folder>, saves pictures of the page in light and dark, to look at after changing how it looks. */
async function shot(page, name, part) {
  const dir = process.env.WEB_TEST_SHOTS;
  if (!dir) return;
  for (const scheme of ['light', 'dark']) {
    await page.emulateMedia({ colorScheme: scheme });
    await page.waitForTimeout(300);
    await (part || page).screenshot({ path: path.join(dir, `${name}-${scheme}.png`) });
  }
  await page.emulateMedia({ colorScheme: 'light' });
}
const hasSignIn = (page) => page.evaluate(() => !!localStorage.getItem('wt.refreshToken'));

(async () => {
  await new Promise((ok) => server.listen(0, '127.0.0.1', ok));
  const url = `http://localhost:${server.address().port}/`;
  const proxy = process.env.HTTPS_PROXY ? { server: process.env.HTTPS_PROXY, bypass: 'localhost' } : undefined;
  const browser = await chromium.launch({ proxy });
  const context = await browser.newContext();
  context.setDefaultTimeout(20_000);
  await mock(context);
  const page = await context.newPage();
  const problems = [];
  page.on('console', (m) => { if (/Content Security Policy|Refused to/.test(m.text())) problems.push(m.text()); });
  page.on('pageerror', (e) => problems.push(e.message));
  const today = () => page.locator('h1', { hasText: 'Testville' }).waitFor();

  await check('signs in through Dropbox and back', async () => {
    await page.goto(url);
    await page.fill('#key', 'testkey123');
    await page.click('#signin button');
    await today();
    assert.equal(box.codes[0].code, 'REDIRECTED');
    assert.equal(box.codes[0].redirect, url);
    assert.ok(box.codes[0].verifier >= 43);
    assert.ok(!page.url().includes('code='));
  });

  await check('stays signed in after closing the tab, with one token request for many files', async () => {
    box.refreshes = 0;
    const again = await context.newPage();
    await again.goto(url);
    await again.locator('h1', { hasText: 'Testville' }).waitFor();
    assert.equal(box.refreshes, 1);
    await again.close();
  });

  for (const mode of ['offline', 'busy', 'blocked']) {
    await check(`keeps the sign-in when Dropbox is ${mode}`, async () => {
      box.mode = mode;
      await page.reload();
      await page.locator('#retry').waitFor();
      assert.ok(await hasSignIn(page));
      box.mode = 'ok';
      await page.click('#retry');
      await today();
    });
  }

  await check('a repeated return from Dropbox does not show the sign-in page', async () => {
    await page.goto(url + '?code=OLD&state=OLD');
    await today();
  });

  await check('comes back to newer data when the tab is shown again', async () => {
    await page.reload();
    await today();
    phone.temp = 23;
    phone.generatedAt = Date.now() + 1;
    await page.evaluate(() => { const real = Date.now; Date.now = () => real() + 10 * 60_000; document.dispatchEvent(new Event('visibilitychange')); });
    await page.locator('.hero .temp', { hasText: '23' }).waitFor();
  });

  await check('a page left open keeps itself up to date', async () => {
    const open = await context.newPage();
    // Lets the test run the page's own timers without waiting for them.
    await open.addInitScript(() => {
      const real = window.setInterval;
      window.timers = [];
      window.setInterval = (fn, ms, ...rest) => { window.timers.push([fn, ms]); return real(fn, ms, ...rest); };
    });
    const later = (minutes, how) => open.evaluate(([m, h]) => {
      const real = Date.now;
      Date.now = () => real() + m * 60_000;
      if (h === 'focus') window.dispatchEvent(new Event('focus'));
      else for (const [fn, ms] of window.timers) if (ms >= 30_000) fn();
    }, [minutes, how]);
    phone.generatedAt = Date.now();
    await open.goto(url);
    await open.locator('h1', { hasText: 'Testville' }).waitFor();
    // Nothing new from the phone: only the line that says how old it is moves on.
    await later(20, 'focus');
    await open.locator('#topRight', { hasText: 'Phone: 20 min ago' }).waitFor();
    phone.temp = 27;
    phone.generatedAt = Date.now() + 1;
    await later(20, 'timer');
    await open.locator('.hero .temp', { hasText: '27' }).waitFor();
    await open.close();
  });

  await check('a value opens its explainer, in the phone\'s own words', async () => {
    await page.reload();
    await today();
    await page.locator('.explain-chip', { hasText: 'Feels like' }).click();
    const d = page.locator('dialog#explain');
    await d.locator('.explain-value', { hasText: '26°' }).waitFor();
    assert.equal(await d.evaluate((e) => e.open), true);
    const text = await d.innerText();
    for (const part of ['Warm', 'How warm it feels on your skin', 'For you', 'The pup', 'Too hot from 15h', 'At this place', 'higher than nearly all late December days here since 1960', 'From 732 days'])
      assert.ok(text.includes(part), `"${part}" is missing from: ${text}`);
    assert.equal(await d.locator('.scale-bar i').count(), 8);
    assert.equal(await d.locator('.scale-bar i.on').count(), 1);
    assert.equal(await d.locator('.hist-bars i').count(), 14);
    // The marker sits over the step the value is in.
    const [mark, on] = await Promise.all([d.locator('.scale-mark').boundingBox(), d.locator('.scale-bar i.on').boundingBox()]);
    assert.ok(mark.x + mark.width / 2 >= on.x && mark.x + mark.width / 2 <= on.x + on.width, 'the marker is off its step');
    await shot(page, 'explainer');
    await d.locator('.explain-tabs button', { hasText: 'Dew point' }).click();
    await d.locator('.explain-value', { hasText: '16°' }).waitFor();
    assert.ok((await d.innerText()).includes('Why not just humidity %?'));
    await d.locator('summary', { hasText: 'See the full scale' }).click();
    assert.equal(await d.locator('.full-scale tr.on').innerText().then((t) => t.includes('Slightly humid') && t.includes('now, 16°')), true);
    await d.locator('[data-close]').click();
    assert.equal(await d.evaluate((e) => e.open), false);
  });

  await check('the comfort map draws the day, with a table of the same hours', async () => {
    const card = page.locator('#comfort');
    await card.locator('#comfortChart svg').first().waitFor();
    const text = await card.innerText();
    for (const part of ['Hot and muggy right now', 'Evening walk, today', 'Too hot for the pup from 16h', 'Last 24 hours', 'Next 24 hours', 'You tapped Chilly', 'You tapped Too warm', 'Comfort zone', 'Now'])
      assert.ok(text.includes(part), `"${part}" is missing from: ${text}`);
    assert.equal(await card.locator('details table tr').count(), 1 + 15 + 1 + 24);
    const [outer, svg] = await Promise.all([card.boundingBox(), card.locator('#comfortChart svg').first().boundingBox()]);
    // Pointing anywhere on the map names the nearest hour.
    const chart = card.locator('#comfortChart svg').first();
    await chart.scrollIntoViewIfNeeded();
    await chart.hover({ position: { x: svg.width * 0.55, y: svg.height * 0.3 } });
    await chart.locator('[aria-label=tip]', { hasText: 'Humidity' }).waitFor();
    assert.match(await chart.locator('[aria-label=tip]').textContent(), /dew point 16°/);
    await shot(page, 'comfort-map', card);
    assert.ok(svg.x >= outer.x && svg.x + svg.width <= outer.x + outer.width + 1, 'the chart is wider than its card');
  });

  await check('the bar shows the next 24 hours, with the rain and the sun', async () => {
    const bar = page.locator('#dayBar');
    await bar.locator('.daybar-sky').waitFor();
    const say = await bar.locator('[role=img]').getAttribute('aria-label');
    for (const part of ['Next 24 hours at Testville', 'rain likely', 'rain possible', 'Sunrise', 'Sunset']) assert.ok(say.includes(part), `"${part}" is missing from: ${say}`);
    assert.equal(await bar.locator('.daybar-sky .likely').count(), 1); // two hours in a row are one stretch
    assert.equal(await bar.locator('.daybar-sky .possible').count(), 1);
    assert.ok(await bar.locator('.daybar-top span').count() >= 10);
    // The stripes sit where the rain is: from 3 to 5 hours after the start of this hour.
    const [sky, wet] = await Promise.all([bar.locator('.daybar-sky').boundingBox(), bar.locator('.daybar-sky .likely').boundingBox()]);
    const from = Date.now() / 1000;
    assert.ok(Math.abs(wet.x - sky.x - ((hour0 + 3 * H - from) / (24 * H)) * sky.width) < 4, 'the stripes are out of place');
    await bar.locator('.daybar-sky').hover({ position: { x: wet.x - sky.x + 10, y: 10 } });
    await bar.locator('.daybar-tip', { hasText: 'Rain 80%' }).waitFor();
    await shot(page, 'day-bar', bar);
  });

  await check('the sky colours follow the sun', async () => {
    const heights = await page.evaluate(async () => {
      const { sunHeight } = await import('/js/daybar.js');
      const at = (s) => Date.parse(s) / 1000;
      return [sunHeight(at('2026-03-20T12:07:00Z'), 0, 0), sunHeight(at('2026-06-21T12:02:00Z'), 51.48, 0), sunHeight(at('2026-06-21T00:02:00Z'), 51.48, 0)];
    });
    // Overhead at the equinox; 90 - 51.48 + 23.44 at midsummer noon in Greenwich, and as far below at midnight.
    [90, 61.96, -15.08].forEach((want, i) => assert.ok(Math.abs(heights[i] - want) < 0.6, `${heights[i]} is not ${want}`));
  });

  await check('hour by hour says how sure each value is, under the graph', async () => {
    const box = page.locator('#hours');
    assert.equal(await box.locator('.hours-pick').count(), 48);
    assert.equal(await page.locator('#tempChart svg').first().isVisible(), true);
    const [graph, hours] = await Promise.all([page.locator('#tempChart').boundingBox(), box.boundingBox()]);
    assert.ok(hours.y > graph.y);
    // Three hours on: the blend's rain for the hour that ends an hour later belongs to it.
    await box.locator('.hours-pick').nth(3).click();
    let text = await box.locator('.hours-details').innerText();
    for (const part of ['80%', 'Sources 5% to 90%', 'Low confidence', 'Sources 14° to 17°, blend 15°', 'Good confidence', 'High confidence', 'From the west', 'Too few sources', 'One source, so not scored'])
      assert.ok(text.includes(part), `"${part}" is missing from: ${text}`);
    await page.keyboard.press('ArrowRight');
    text = await box.locator('.hours-details').innerText();
    assert.ok(text.includes('Sources 5% to 10%') && !text.includes('Low confidence'));
    // The hour stays open when the page redraws itself with newer data.
    const open = () => box.locator('.hours-pick[aria-pressed=true]').getAttribute('aria-label');
    const before = await open();
    await page.locator('nav a', { hasText: 'Places' }).click();
    await page.locator('[data-daybar="1"] .daybar-sky').waitFor();
    await page.locator('nav a', { hasText: 'Today' }).click();
    await box.locator('.hours-pick').first().waitFor();
    assert.equal(await open(), before);
    await shot(page, 'hours', box);
  });

  await check('humidity is on the graph, in the details and on each place', async () => {
    assert.ok((await page.locator('.hero').first().innerText()).includes('Humidity 70% · dew point 9°'));
    await page.locator('#humChart svg').first().waitFor();
    assert.ok((await page.locator('#hours').innerText()).includes('Humidity, %'));
    assert.ok((await page.locator('#days').innerText()).includes('55–91%'));
    await page.locator('nav a', { hasText: 'Places' }).click();
    await page.locator('.hero', { hasText: 'Humidity 70%' }).waitFor();
    await page.locator('nav a', { hasText: 'Today' }).click();
    await today();
    phone.humid = false;
    await page.reload();
    await today();
    assert.equal(await page.locator('#humChart').count(), 0);
    assert.ok(!(await page.locator('.hero').first().innerText()).includes('Humidity') && !(await page.locator('#days').innerText()).includes('Humidity'));
    phone.humid = true;
    await page.reload();
    await today();
  });

  await check('a place without saved sources shows the hours alone', async () => {
    phone.agree = false;
    await page.reload();
    await today();
    const text = await page.locator('#hours').innerText();
    assert.ok(!text.includes('confidence') && !text.includes('How sure, 1 to 4') && text.includes('All sources on'));
    phone.agree = true;
    await page.reload();
    await today();
  });

  await check('the Windows app works out how sure each value is by itself', async () => {
    phone.agree = false; // nothing from the phone to go by
    const app = await context.newPage();
    app.on('pageerror', (e) => problems.push(e.message));
    const blend = Array.from({ length: 49 }, (_, i) => ({ t: hour0 + i * H, temp: 15.2, chance: 10, chanceLow: 5, chanceHigh: 20, n: 13, wind: 11, cloud: 35,
      agree: { temp: [14, 17, 3], rain: [5, 20, 4], wind: [2, 30, 1], cloud: [20, 60, 2] } }));
    // Stands in for the app's own side: the first answer waits for the test, and the second has trouble.
    await app.addInitScript((hours) => {
      window.asked = [];
      const update = { version: '1.0.0', newer: [], brought: [], phase: 'idle' };
      window.__TAURI__ = { core: { invoke: async (what, args) => {
        if (what !== 'confidence') return what === 'update_view' ? update : null;
        window.asked.push(args);
        if (window.asked.length > 1) return { hours: [], sources: 0, at: 0, trouble: "Couldn't reach Open-Meteo." };
        await new Promise((ok) => { window.answer = ok; });
        return { hours, sources: 13, at: hours[0].t, trouble: null };
      } } };
    }, blend);
    await app.goto(url);
    const box = app.locator('#hours');
    await box.locator('text=Working out how sure').waitFor();
    assert.equal(await box.locator('.sure').count(), 0);
    await box.locator('.hours-pick').nth(5).click();
    await app.evaluate(() => window.answer());
    await box.locator('text=Worked out on this PC from 13 sources').waitFor();
    assert.equal(await box.locator('.sure').count(), 48 * 4);
    // The hour that was open stays open, and keeps the keyboard.
    assert.equal(await box.locator('.hours-pick').nth(5).getAttribute('aria-pressed'), 'true');
    assert.equal(await box.locator('.hours-pick').nth(5).evaluate((b) => b === document.activeElement), true);
    assert.ok((await box.locator('.hours-details').innerText()).includes('Sources 14° to 17°, blend 15°'));
    assert.equal(await app.locator('#blend tr').count(), 13);
    assert.deepEqual(await app.evaluate(() => window.asked), [{ lat: 0, lon: 0, weights: [] }]);
    await shot(app, 'hours-app', box);
    // When this PC can't, the phone's scores show, and it says so.
    phone.agree = true;
    await app.click('#refresh');
    await box.locator('text=These scores are from the phone').waitFor();
    assert.ok((await box.innerText()).includes("Couldn't reach Open-Meteo.") && (await box.locator('.sure').count()) > 0);
    await app.close();
  });

  await check('a phone on an older version still shows Today, without those cards', async () => {
    phone.extras = false;
    await page.reload();
    await today();
    assert.equal(await page.locator('#comfort, .explain-chips').count(), 0);
    phone.extras = true;
  });

  await check('OpenStreetMap is told the site address, and nothing more', async () => {
    assert.ok(box.osmReferers.length > 0, 'no map tiles asked for');
    assert.deepEqual([...new Set(box.osmReferers)], [url]);
  });

  await check('Forecast check works (DuckDB)', async () => {
    await page.goto(url + '#check');
    await page.reload();
    await page.locator('#leadChart svg, #leadChart figure').first().waitFor({ timeout: 60_000 });
    await page.locator('#relChart svg, #relChart figure').first().waitFor();
    await page.locator('#monthChart svg, #monthChart figure').first().waitFor();
  });

  await check('History shows humidity, in its graph and month by month', async () => {
    await page.goto(url + `#history?year=${iso(-1).slice(0, 4)}`);
    await page.locator('#humBand svg').first().waitFor({ timeout: 60_000 });
    await page.locator('#months th', { hasText: 'Humidity' }).waitFor();
    assert.match(await page.locator('#months').innerText(), /8\d%/);
  });

  await check('whole-number totals reach the page as numbers', async () => {
    const r = await page.evaluate(async () => {
      const db = await import('./js/db.js');
      return db.q('SELECT SUM(hours)::DOUBLE AS hours FROM summary_rain_reliability');
    });
    assert.equal(r[0].hours, 163);
  });

  await check('Data page loads two day files, runs SQL and saves CSV', async () => {
    await page.goto(url + '#data');
    await page.click('#load');
    await page.locator('#loadProg', { hasText: 'Loaded' }).waitFor();
    await page.fill('#sql', 'SELECT COUNT(*) AS n FROM forecast_hour');
    await page.click('#run');
    await page.locator('#result td', { hasText: '3' }).first().waitFor();
    const [dl] = await Promise.all([page.waitForEvent('download'), page.click('#csv')]);
    assert.match(fs.readFileSync(await dl.path(), 'utf8'), /n\s+3/);
  });

  await check("reads the PC's record along with the phone's", async () => {
    box.pc = true;
    await page.reload();
    await page.click('#load');
    await page.locator('#loadProg', { hasText: 'Loaded' }).waitFor();
    const r = await page.evaluate(async () => (await import('./js/db.js')).q('SELECT place_id, COUNT(*) AS n, MIN(pull_id) AS pull FROM forecast_hour GROUP BY 1 ORDER BY 1'));
    assert.deepEqual(r, [{ place_id: 1, n: 3, pull: null }, { place_id: 2, n: 2, pull: -5 }]);
    assert.match(await page.locator('#topRight').textContent(), /PC just now/);
  });

  await check('signing out revokes the sign-in, clears this browser and tells other tabs', async () => {
    const other = await context.newPage();
    await other.goto(url);
    await other.locator('h1', { hasText: 'Testville' }).waitFor();
    await page.reload(); // no access token in memory yet
    await page.locator('#signout').waitFor();
    await page.click('#signout');
    await page.locator('#signin').waitFor();
    await other.locator('#signin').waitFor();
    assert.equal(await hasSignIn(page), false);
    assert.equal(box.revoked, 1);
    await other.close();
  });

  await check('signs in with a pasted code, even after the page is reopened', async () => {
    box.codes = [];
    await page.click('summary');
    await page.click('#getCode');
    assert.ok(!(await page.locator('#codeLink a').getAttribute('href')).includes('redirect_uri'));
    await page.reload();
    await page.fill('#code', ' PASTED ');
    await page.click('#codeForm button');
    await page.locator('h1', { hasText: 'Data' }).waitFor(); // back on the page they signed out from
    await page.goto(url + '#today');
    await today();
    assert.deepEqual(box.codes.map((c) => [c.code, c.redirect]), [['PASTED', null]]);
  });

  await check('asks to sign in again only when Dropbox has ended the sign-in', async () => {
    box.mode = 'revoked';
    await page.reload();
    await page.locator('#signin').waitFor();
    assert.match(await page.locator('.signin .err').first().textContent(), /ended this sign-in/);
    assert.equal(await hasSignIn(page), false);
  });

  await check('no script errors or blocked requests', async () => assert.deepEqual(problems, []));
  await browser.close();
  server.close();
  process.exit(failed ? 1 : 0);
})();
