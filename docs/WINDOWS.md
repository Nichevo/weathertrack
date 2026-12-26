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
- The Content-Security-Policy in `desktop/app/tauri.conf.json` must match `web/_headers`; a test checks it.
- `tools/desktop_test/install_test.cjs` runs in CI on Windows: it installs the app, offers it a newer build from a stand-in for
  GitHub (`WEATHERTRACK_UPDATE_SERVER`, only `http://127.0.0.1:<port>`), clicks **Update and restart** and checks the result,
  also with an app that takes 6 seconds to close.
