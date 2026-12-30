//! The Windows app: the web page from `web/` in a window of its own, plus updates and, if turned on,
//! recording forecasts in the background (see the recorder crate).
#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

use std::sync::Arc;
use std::time::Duration;

use tauri::menu::{Menu, MenuItem};
use tauri::tray::{MouseButton, MouseButtonState, TrayIconBuilder, TrayIconEvent};
use tauri::webview::{NewWindowResponse, WebviewWindowBuilder};
use tauri::{AppHandle, Manager, State, Url, WebviewUrl, WindowEvent};
use weathertrack_recorder::{confidence::Weight, Confidence, Hosts, Recorder, SignIn};
use weathertrack_updates::{now_ms, Source, Updater, View};

type Updates<'a> = State<'a, Arc<Updater>>;
type Records<'a> = State<'a, Arc<Recorder>>;

/// Given to the app when Windows starts it: no window, only the icon by the clock.
const IN_BACKGROUND: &str = "--background";
const TRAY: &str = "main";

/// Runs slow work off the window's thread.
async fn away<T: Send + 'static>(work: impl FnOnce() -> Result<T, String> + Send + 'static) -> Result<T, String> {
    tauri::async_runtime::spawn_blocking(work).await.map_err(|e| e.to_string())?
}

#[tauri::command]
fn update_view(u: Updates) -> View {
    u.view()
}

#[tauri::command]
fn update_seen(u: Updates) {
    u.seen();
}

#[tauri::command]
fn update_auto(u: Updates, on: bool) {
    u.set_auto(on);
}

#[tauri::command]
async fn update_look(u: Updates<'_>) -> Result<(), String> {
    let u = u.inner().clone();
    away(move || u.look()).await
}

#[tauri::command]
async fn update_fetch(u: Updates<'_>) -> Result<bool, String> {
    let u = u.inner().clone();
    away(move || u.fetch()).await
}

#[tauri::command]
fn update_cancel(u: Updates) {
    u.cancel();
}

/// Starts the installer and closes the app. The installer waits for that, then opens the new version.
#[tauri::command]
async fn update_restart(app: AppHandle, u: Updates<'_>) -> Result<(), String> {
    let u = u.inner().clone();
    away(move || {
        // /P: progress only, no questions. /R: open the app afterwards. /UPDATE: keep everything.
        let start = |file: &std::path::Path| std::process::Command::new(file).args(["/P", "/R", "/UPDATE"]).spawn().map(|_| ());
        if u.install(start)? {
            std::thread::sleep(slow_close());
            app.exit(0);
        }
        Ok(())
    })
    .await
}

#[tauri::command]
fn record_view(r: Records) -> weathertrack_recorder::View {
    r.view()
}

/// The page's Dropbox sign-in, for as long as the app runs. Nothing when signed out.
#[tauri::command]
fn record_sign_in(r: Records, key: Option<String>, refresh: Option<String>) {
    r.sign_in(key.zip(refresh).map(|(key, refresh)| SignIn { key, refresh }));
}

/// Turns recording on or off, and with it starting along with Windows and the icon by the clock.
#[tauri::command]
async fn record_set(app: AppHandle, r: Records<'_>, on: bool) -> Result<(), String> {
    let r = r.inner().clone();
    away(move || {
        start_with_windows(on)?;
        r.set_on(on, now_s())
    })
    .await?;
    show_tray(&app, on);
    Ok(())
}

/// How sure each hour is at the place on screen, worked out here from every source. Works with recording off too.
#[tauri::command]
async fn confidence(r: Records<'_>, lat: f64, lon: f64, weights: Vec<Weight>) -> Result<Confidence, String> {
    let r = r.inner().clone();
    away(move || r.confidence(lat, lon, &weights, now_s())).await
}

fn now_s() -> i64 {
    (now_ms() / 1000) as i64
}

#[cfg(windows)]
fn start_with_windows(on: bool) -> Result<(), String> {
    use winreg::{enums::HKEY_CURRENT_USER, RegKey};
    let set = || -> std::io::Result<()> {
        // installer.nsh removes this name when the app is uninstalled.
        let (run, _) = RegKey::predef(HKEY_CURRENT_USER).create_subkey(r"Software\Microsoft\Windows\CurrentVersion\Run")?;
        if on {
            return run.set_value("WeatherTrack", &format!("\"{}\" {IN_BACKGROUND}", std::env::current_exe()?.display()));
        }
        match run.delete_value("WeatherTrack") {
            Err(e) if e.kind() != std::io::ErrorKind::NotFound => Err(e),
            _ => Ok(()),
        }
    };
    set().map_err(|e| format!("Couldn't change whether it starts with Windows ({e})."))
}

#[cfg(not(windows))]
fn start_with_windows(_on: bool) -> Result<(), String> {
    Ok(())
}

fn show_window(app: &AppHandle) {
    if let Some(w) = app.get_webview_window("main") {
        let _ = w.unminimize();
        let _ = w.show();
        let _ = w.set_focus();
    }
}

fn show_tray(app: &AppHandle, on: bool) {
    if let Some(t) = app.tray_by_id(TRAY) {
        let _ = t.set_visible(on);
    }
}

/// The icon by the clock, there while the app records: a click opens the window, its menu can quit.
fn add_tray(app: &tauri::App, on: bool) -> tauri::Result<()> {
    let open = MenuItem::with_id(app, "open", "Open WeatherTrack", true, None::<&str>)?;
    let quit = MenuItem::with_id(app, "quit", "Quit (stops recording until you open it again)", true, None::<&str>)?;
    let mut tray = TrayIconBuilder::with_id(TRAY)
        .tooltip("WeatherTrack is recording your other places")
        .menu(&Menu::with_items(app, &[&open, &quit])?)
        .show_menu_on_left_click(false)
        .on_menu_event(|app, e| match e.id().as_ref() {
            "quit" => app.exit(0),
            _ => show_window(app),
        })
        .on_tray_icon_event(|tray, e| {
            if let TrayIconEvent::Click { button: MouseButton::Left, button_state: MouseButtonState::Up, .. } = e {
                show_window(tray.app_handle());
            }
        });
    if let Some(icon) = app.default_window_icon() {
        tray = tray.icon(icon.clone());
    }
    tray.build(app)?.set_visible(on)
}

/// Recording ended by itself because another PC took over. Nothing is left to do in the background, so
/// an app without a window closes. Settings says why the next time it is opened.
fn stopped(app: &AppHandle) {
    if let Err(e) = start_with_windows(false) {
        eprintln!("{e}");
    }
    show_tray(app, false);
    if app.get_webview_window("main").is_some_and(|w| !w.is_visible().unwrap_or(true)) {
        app.exit(0);
    }
}

fn stand_in() -> Option<Source> {
    Source::stand_in(&std::env::var("WEATHERTRACK_UPDATE_SERVER").ok()?)
}

/// For the install test only: an app that takes a while to close.
fn slow_close() -> Duration {
    let ms = std::env::var("WEATHERTRACK_CLOSE_DELAY_MS").ok().filter(|_| stand_in().is_some()).and_then(|v| v.parse().ok());
    Duration::from_millis(ms.unwrap_or(0).min(20_000))
}

/// The page itself stays in the window. Everything else on the web opens in the normal browser.
fn is_own_page(url: &Url) -> bool {
    matches!(url.scheme(), "tauri" | "blob" | "about") || url.host_str() == Some("tauri.localhost")
}

fn open_in_browser(url: &Url) {
    if url.scheme() == "https" {
        if let Err(e) = opener::open_browser(url.as_str()) {
            eprintln!("Couldn't open the browser: {e}");
        }
    }
}

fn main() {
    tauri::Builder::default()
        // Opening it a second time shows the window that is already there. Two running copies would
        // also keep the installer from replacing the app.
        .plugin(tauri_plugin_single_instance::init(|app, args, _| {
            if !args.iter().any(|a| a == IN_BACKGROUND) {
                show_window(app);
            }
        }))
        .invoke_handler(tauri::generate_handler![
            update_view, update_seen, update_auto, update_look, update_fetch, update_cancel, update_restart,
            record_view, record_sign_in, record_set, confidence
        ])
        // While it records, closing the window leaves the app running.
        .on_window_event(|window, e| {
            if let WindowEvent::CloseRequested { api, .. } = e {
                if window.state::<Arc<Recorder>>().is_on() {
                    api.prevent_close();
                    let _ = window.hide();
                }
            }
        })
        .setup(|app| {
            let updater = Arc::new(Updater::open(
                &app.package_info().version.to_string(),
                &app.path().app_local_data_dir()?,
                stand_in().unwrap_or_else(Source::github),
            ));
            app.manage(updater.clone());

            let hosts = std::env::var("WEATHERTRACK_RECORD_SERVER").ok().and_then(|a| Hosts::stand_in(&a)).unwrap_or_else(Hosts::real);
            let recorder = Arc::new(Recorder::open(&app.package_info().version.to_string(), &app.path().app_local_data_dir()?.join("record"), hosts));
            app.manage(recorder.clone());
            add_tray(app, recorder.is_on())?;
            // Without recording there is no icon to open the window with, so then it always shows.
            let hidden = recorder.is_on() && std::env::args().any(|a| a == IN_BACKGROUND);

            WebviewWindowBuilder::new(app, "main", WebviewUrl::default())
                .title("WeatherTrack")
                .visible(!hidden)
                .inner_size(1280.0, 860.0)
                .min_inner_size(420.0, 480.0)
                .on_navigation(|url| {
                    let own = is_own_page(url);
                    if !own {
                        open_in_browser(url);
                    }
                    own
                })
                .on_new_window(|url, _| {
                    open_in_browser(&url);
                    NewWindowResponse::Deny
                })
                .build()?;

            // None of these ever holds up the window.
            let app = app.handle().clone();
            std::thread::spawn(move || loop {
                // Often enough to notice soon after the PC wakes up.
                std::thread::sleep(Duration::from_secs(5));
                if recorder.due(now_s()) {
                    recorder.run(now_s());
                    if !recorder.is_on() {
                        stopped(&app);
                    }
                }
            });
            let u = updater.clone();
            std::thread::spawn(move || {
                for _ in 0..60 {
                    if u.clean() {
                        break;
                    }
                    std::thread::sleep(Duration::from_secs(1));
                }
            });
            std::thread::spawn(move || {
                std::thread::sleep(Duration::from_secs(10));
                loop {
                    if updater.due(now_ms()) {
                        let _ = updater.look();
                    }
                    std::thread::sleep(Duration::from_secs(60));
                }
            });
            Ok(())
        })
        .run(tauri::generate_context!())
        .expect("WeatherTrack couldn't start");
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn only_the_page_itself_stays_in_the_window() {
        let own = |u: &str| is_own_page(&Url::parse(u).unwrap());
        assert!(own("http://tauri.localhost/#data"));
        assert!(own("tauri://localhost/"));
        assert!(!own("https://www.dropbox.com/oauth2/authorize?x=1"));
        assert!(!own("https://tauri.localhost.evil.test/"));
    }

    /// The window has the same content rules as the web page, plus the app's own channel.
    #[test]
    fn content_policy_matches_the_web_page() {
        let conf: serde_json::Value = serde_json::from_str(include_str!("../tauri.conf.json")).unwrap();
        let headers = include_str!("../../../web/_headers");
        let web = headers.lines().find_map(|l| l.trim().strip_prefix("Content-Security-Policy: ")).unwrap();
        let expected = web.replace("connect-src 'self'", "connect-src 'self' ipc: http://ipc.localhost");
        assert_eq!(conf["app"]["security"]["csp"].as_str().unwrap(), expected);
    }
}
