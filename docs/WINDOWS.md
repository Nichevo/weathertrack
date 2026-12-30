# WeatherTrack on Windows (installed app)

`desktop/` wraps the page in `web/` in a window of its own, using Tauri and the WebView2 that comes with Windows.
The page is inside the app, so it needs no website. The data still comes straight from your Dropbox (see [WEB.md](WEB.md)).

## Installing, once on each PC
1. On the [releases page](https://github.com/Nichevo/weathertrack/releases), download the newest file ending in `-setup.exe`.
   Not every release has one: only those that changed the Windows app.
2. Run it. It isn't code signed, so Windows may say it protected your PC: choose **More info › Run anyway**.
   It installs for the current user and asks for no administrator.
3. Enter the Dropbox app key, click the link, approve in the browser, and paste the code back. No Redirect URI is needed.

## Updating
**Settings › This version** shows what runs and what is new. **Update and restart** does the rest.

- The app looks shortly after starting and every 6 hours, unless you turn that off. Nothing is installed without a click.
- It asks GitHub for the newest list again, downloads the installer, and compares its size and SHA-256 with GitHub's.
  If they differ, the file is deleted and the app carries on.
- It saves the page's state (the text in the SQL box) and checks that saving works, starts the installer and closes. The installer waits for that
  (`installer.nsh`), replaces the app and opens it again. The Dropbox sign-in stays.
- What it keeps is in `%LOCALAPPDATA%\app.weathertrack.desktop`: `updates.json`, and WebView2's storage with the sign-in.
- The list of versions is public. If the repository is ever made private, updating stops until the app is given a key.

## Recording your other places
**Settings › Record your other places on this PC** takes work off the phone. It is off until you turn it on, and needs
Sync to web on the phone.

- Every hour it fetches the forecast for every place except the one selected on the phone, and every source for places with
  "All sources" on. The requests and the rows are the phone's own.
- It starts with Windows (`--background`, no window) and stays by the clock when the window is closed. Quit is in that icon's menu.
- Rows go into `%LOCALAPPDATA%\app.weathertrack.desktop\record` first, then to `/pc` in the Dropbox app folder:
  `data/<table>/<place>/<UTC day>.csv.gz`, `manifest.json` and `status.json`. Only this app writes there and only the phone
  writes `/web`, so they never overwrite each other. Files stay on the PC for 3 days after they are sent.
- Row ids are below zero and always the same for the same row; the phone's are above it. So adding a file twice changes nothing.
- One PC records at a time. Turning it on somewhere else takes over that record, and the first one turns itself off and no longer starts with Windows.
  The first checks for that at the start of each round and again before it sends, so a round under way can't take the record back.
- Off or asleep, nothing is recorded: those hours stay empty. It carries on when the PC wakes. It never keeps the PC awake.
- Raw answers aren't kept, so values that are only in those (such as pressure and dew point) come from the phone's 6-hourly fetches.

The phone (`PcSync.kt`) reads `status.json` before each hourly run while a PC records (about every 6 hours otherwise). While a place's forecast there is under 3 hours old, the hourly run
fetches that place every 6 hours only and leaves its sources to the PC. Older than that (a PC asleep overnight, say), or turned off, and the phone does it all again until the PC records again.
Opening a place brings in up to 62 days of the PC's record (2 on mobile data); places with "All sources" on are brought in every
6 hours on Wi-Fi. These rows aren't sent back to `/web`.

## How sure each hour is
In Hour by hour, the app works out How sure itself (`desktop/recorder/src/confidence.rs`), with recording on or off.

- For the place on screen it asks every source directly: the main forecast and the models at most once an hour, the ensembles and
  MET Norway every 3 hours. What a recording round just fetched is used too. Answers are kept in memory only, and nothing of this is recorded.
- The sums are the phone's (`Sources.blend`, `Agreement`); `tests/data/confidence.json` holds both sides to the same result.
- The weights come from the phone (`sources.weights` in now.json), as they need its record of what happened. They change slowly.
  The phone also has weights by how far ahead an hour is, which it doesn't send, so a score can now and then differ by one from the phone's.
  A place without weights counts every source the same.
- The hours themselves (temperature, rain and so on) are still the phone's forecast from now.json.
- If a source fails, its last answer counts for up to 12 hours. If there are none at all, the phone's scores show.

## One repository, two apps
A merge to `main` makes one release, `v<release line>.<build number>`, for both apps:

- The `build` job publishes it with the APK and marks it as latest, as the Android app expects.
- `windows-release` then adds the installer, if `web/` or `desktop/` changed since the last release that had one.
  If the Windows build fails, the Android release still goes out.
- The first line of the release notes is the pull request's title, which is what the app shows as new.

## Working on it
- `desktop/updates`: finding, fetching and checking versions. No window code; `cargo test` runs anywhere.
- `desktop/app`: the window and the commands the page calls. `web/js/desktop.js` and `web/js/pages/settings.js` are the page's side;
  they do nothing on the web.
- `desktop/recorder`: recording, with no window code either. `tests/data` holds answers and the rows expected from them, and the
  Android app's `PcRecordTest` reads the same files, so the two sides can't drift apart.
- The Content-Security-Policy in `desktop/app/tauri.conf.json` must match `web/_headers`; a test checks it.
- `tools/desktop_test/install_test.cjs` runs in CI on Windows: it installs the app, offers it a newer build from a stand-in for
  GitHub (`WEATHERTRACK_UPDATE_SERVER`, only `http://127.0.0.1:<port>`), clicks **Update and restart** and checks the result,
  also with an app that takes 6 seconds to close. Then it turns recording on against a stand-in (`WEATHERTRACK_RECORD_SERVER`)
  and checks closing the window, starting with Windows and turning it off.
