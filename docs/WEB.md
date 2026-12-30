# WeatherTrack on a PC or iPad (web page)

A static web page (`web/`) that reads the phone's data straight from your Dropbox in the browser.
There is no server of ours: the host only serves the page's code, and the data goes phone → Dropbox → browser.

## How it fits together

1. **Phone** (Settings › Sync to web) writes files into the Dropbox app folder, under `web/`:
   - `now.json`: what Today shows, for every saved place, after each refresh on Wi-Fi. It also carries the explainers
     and the comfort map already worked out (`scales` once, `explain` and `comfort` per place, from `TodayExtras.kt`
     in `core`), so the page shows the app's own words and numbers and holds none of that logic itself.
   - `data/<table>/<part>.csv.gz`: every table. `forecast_hour` and `source_hour` are split by UTC day of issue;
     `forecast_day` by month of issue; `observed_hour` and `previous_run_hour` by month; the rest are whole.
     Sent once a day, only the parts that changed. A part is never replaced by a smaller one, so rows the phone later
     thins out (forecasts older than 30 days, source hours older than 7 days) stay in full in Dropbox.
   - `summary/*.csv.gz`: small tables for Forecast check (first forecast per day and lead, rain-chance reliability,
     hourly misses by month and lead). The SQL is in `WebSync.kt`.
   - `manifest.json`: every file with its rows, fingerprint and the column types.
   - `latest.db.gz`: the whole SQLite database, daily.
   If the Windows app records your other places, its files are next to these under `pc/` (see [WINDOWS.md](WINDOWS.md)), and
   the page adds them to the same tables.
2. **Cloudflare Pages** serves `web/` from this repo and redeploys on every merge to `main`.
3. **The browser** signs in to the same Dropbox app (OAuth PKCE, app folder only), downloads the files, keeps them in
   IndexedDB, and works everything out locally. Charts use Observable Plot; History, Forecast check, Sources,
   Home climate and Data use DuckDB (WebAssembly) in the page. Both load from jsDelivr, pinned to a version.

The bar of the next 24 hours on Today and Places (`daybar.js`) needs nothing new from the phone: its sky colours come from the
sun's height, worked out in the page from the place's position, and the rest from the hours already in `now.json`.

Hour by hour (`hours.js`) shows the same hours. How sure each value is comes from `agree` in `sources.blend`: `[lowest, highest, level]`
for `temp`, `rain`, `wind` and `cloud`, worked out by `Agreement` in `core`. It is there for places whose sources are saved, from 1.20 on.
The Windows app works out the same itself instead (see [WINDOWS.md](WINDOWS.md)).
Like the rest of the blend, its rain is for the hour that ends at `t`; the page lines it up with `hourly`, where rain is for the hour that starts.

No build step: the page is plain HTML, CSS and JavaScript modules.

A page that stays open looks for a newer `now.json` every 5 minutes while it shows, and when its tab or window comes
back. Today and Places redraw; other pages only update the "Phone: … ago" line, so a query in progress stays put.

## One-time setup

### Cloudflare Pages
1. Cloudflare dashboard › **Workers & Pages** › **Create application** › **Pages** › **Connect to Git**.
2. Pick this repository. Production branch: `main`.
3. Build settings: Framework preset **None**, Build command **empty**, Build output directory **`web`**. Save and Deploy.
4. In the new project › **Custom domains** › **Set up a custom domain**, enter the subdomain you want and confirm.
   The domain is only ever set here, never in the repo.
5. Optional: Cloudflare **Zero Trust › Access** can put a login in front of the page. Not needed, since the page
   shows nothing without your Dropbox sign-in.

### Dropbox
1. Dropbox App Console (dropbox.com/developers/apps) › the app the phone already uses › **Settings**.
2. Under **OAuth 2 › Redirect URIs**, add `https://<your subdomain>/` (with the trailing slash) and click Add.
3. Copy the **App key** from the same page; the web page asks for it once per browser.

### Signing in, and staying signed in
- The sign-in lasts until you sign out, or remove the app in your Dropbox account settings. If Dropbox is busy or the
  network is down, the page says so and keeps the sign-in.
- **iPad or iPhone:** use Share › **Add to Home Screen**, then sign in from that icon. Safari clears what a site has
  stored after 7 days of Safari use without a visit, which would sign you out of a normal tab.
- A private window, or a browser set to clear site data on closing, forgets the sign-in each time.
- If the redirect sign-in doesn't work, open **Trouble signing in? Use a code instead** and paste the code Dropbox shows.
  That way needs no Redirect URI.

### Phone
Settings › **Sync to web** on, then **Sync now**. The first sync can take a few runs if there is a lot of history;
it carries on by itself on Wi-Fi.

## Privacy
- The repo holds code only: no data, no place names, no Dropbox key, no domain.
- `_headers` sets a strict Content-Security-Policy (only Dropbox, jsDelivr, DuckDB's extension host, RainViewer and
  OpenStreetMap tiles), no referrer, and `noindex`. The one exception is OpenStreetMap's map tiles, which are refused
  without a referrer: they are sent the site's address and nothing else.
- Sign out on a shared computer cancels the sign-in at Dropbox and removes this browser's copy of the data.

## Changing the page
Edit files in `web/`, open a PR, merge. To try it locally, serve `web/` on `http://localhost:<port>/` and add that
address as another Redirect URI in the Dropbox app.

`node tools/web_test/web_test.cjs` drives the page in Chromium against a pretend Dropbox (needs Playwright): signing in
both ways, staying signed in through errors, signing out, Today's explainers and comfort map, Forecast check and the
Data page. It uses no real account. `WEB_TEST_SHOTS=<folder>` also saves pictures of the explainer and the comfort map.

The explainers and comfort map in that test are drawn from `tools/web_test/today_extras.json`, which is the phone's
real output: `TodayExtrasTest` in `core` writes it when `TODAY_EXTRAS_SAMPLE` names the file. Write it again after
changing what `TodayExtras.kt` sends.
