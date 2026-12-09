# WeatherTrack on a PC or iPad (web page)

A static web page (`web/`) that reads the phone's data straight from your Dropbox in the browser.
There is no server of ours: the host only serves the page's code, and the data goes phone → Dropbox → browser.

## How it fits together

1. **Phone** (Settings › Sync to web) writes files into the Dropbox app folder, under `web/`:
   - `now.json`: what Today shows, for every saved place, after each refresh on Wi-Fi.
   - `data/<table>/<part>.csv.gz`: every table. `forecast_hour` and `source_hour` are split by UTC day of issue;
     `forecast_day` by month of issue; `observed_hour` and `previous_run_hour` by month; the rest are whole.
     Sent once a day, only the parts that changed. A part is never replaced by a smaller one, so rows the phone later
     thins out (forecasts older than 30 days, source hours older than 7 days) stay in full in Dropbox.
   - `summary/*.csv.gz`: small tables for Forecast check (first forecast per day and lead, rain-chance reliability,
     hourly misses by month and lead). The SQL is in `WebSync.kt`.
   - `manifest.json`: every file with its rows, fingerprint and the column types.
   - `latest.db.gz`: the whole SQLite database, daily.
2. **Cloudflare Pages** serves `web/` from this repo and redeploys on every merge to `main`.
3. **The browser** signs in to the same Dropbox app (OAuth PKCE, app folder only), downloads the files, keeps them in
   IndexedDB, and works everything out locally. Charts use Observable Plot; History, Forecast check, Sources,
   Home climate and Data use DuckDB (WebAssembly) in the page. Both load from jsDelivr, pinned to a version.

No build step: the page is plain HTML, CSS and JavaScript modules.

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

### Phone
Settings › **Sync to web** on, then **Sync now**. The first sync can take a few runs if there is a lot of history;
it carries on by itself on Wi-Fi.

## Privacy
- The repo holds code only: no data, no place names, no Dropbox key, no domain.
- `_headers` sets a strict Content-Security-Policy (only Dropbox, jsDelivr, DuckDB's extension host, RainViewer and
  OpenStreetMap tiles), no referrer, and `noindex`.
- Sign out on a shared computer removes the sign-in and this browser's copy of the data.

## Changing the page
Edit files in `web/`, open a PR, merge. To try it locally, serve `web/` on `http://localhost:<port>/` and add that
address as another Redirect URI in the Dropbox app.
