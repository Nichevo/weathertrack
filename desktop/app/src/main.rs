//! The Windows app: the web page from `web/` in a window of its own, plus updates.
#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

use std::sync::Arc;
use std::time::Duration;

use tauri::webview::{NewWindowResponse, WebviewWindowBuilder};
use tauri::{AppHandle, Manager, State, Url, WebviewUrl};
use weathertrack_updates::{now_ms, Source, Updater, View};

type Updates<'a> = State<'a, Arc<Updater>>;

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
        .plugin(tauri_plugin_single_instance::init(|app, _, _| {
            if let Some(w) = app.get_webview_window("main") {
                let _ = w.unminimize();
                let _ = w.show();
                let _ = w.set_focus();
            }
        }))
        .invoke_handler(tauri::generate_handler![
            update_view, update_seen, update_auto, update_look, update_fetch, update_cancel, update_restart
        ])
        .setup(|app| {
            let updater = Arc::new(Updater::open(
                &app.package_info().version.to_string(),
                &app.path().app_local_data_dir()?,
                stand_in().unwrap_or_else(Source::github),
            ));
            app.manage(updater.clone());

            WebviewWindowBuilder::new(app, "main", WebviewUrl::default())
                .title("WeatherTrack")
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

            // Neither of these ever holds up the window.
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
