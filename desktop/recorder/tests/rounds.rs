//! Whole rounds against a stand-in for Dropbox and the weather services.

use std::collections::{BTreeMap, HashMap};
use std::io::{BufRead, BufReader, Read, Write};
use std::net::TcpListener;
use std::path::Path;
use std::sync::{Arc, Mutex};

use serde_json::{json, Value};
use weathertrack_recorder::{Hosts, Recorder, SignIn};

const T0: i64 = 1_798_412_656; // 2026-12-27 23:04 UTC
const H: i64 = 3600;

#[derive(Default)]
struct World {
    files: BTreeMap<String, Vec<u8>>,
    asked: Vec<String>,
    /// Status to answer with, for a service or "content" (Dropbox files).
    broken: HashMap<&'static str, u16>,
    sign_in_ended: bool,
    /// Put in place of `/pc/status.json` the next time a weather service is asked: another PC taking over meanwhile.
    takes_over: Option<Vec<u8>>,
}

type Shared = Arc<Mutex<World>>;

fn data(name: &str) -> Vec<u8> {
    std::fs::read(Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/data").join(name)).unwrap()
}

fn answer(w: &mut World, path: &str, arg: Option<Value>, body: Vec<u8>) -> (u16, Vec<u8>) {
    let service = path.split('/').nth(1).unwrap();
    if let Some((_, code)) = w.broken.iter().find(|(k, _)| **k == service) {
        return (*code, b"{}".to_vec());
    }
    let file = arg.map(|a| a["path"].as_str().unwrap().to_string());
    match service {
        "dropbox" if w.sign_in_ended => (400, br#"{"error":"invalid_grant"}"#.to_vec()),
        "dropbox" => (200, br#"{"access_token":"A"}"#.to_vec()),
        "content" if path.ends_with("/upload") => {
            w.files.insert(file.unwrap(), body);
            (200, b"{}".to_vec())
        }
        "content" => w.files.get(&file.unwrap()).map_or((409, br#"{"error_summary":"path/not_found/"}"#.to_vec()), |b| (200, b.clone())),
        _ => {
            if let Some(status) = w.takes_over.take() {
                w.files.insert("/pc/status.json".into(), status);
            }
            w.asked.push(path.into());
            (200, data(match service {
                "ensemble" => "ensemble.json",
                "metno" => "metno.json",
                _ if path.contains("&models=") => "models.json",
                _ => "forecast.json",
            }))
        }
    }
}

fn world() -> (Shared, Hosts) {
    let l = TcpListener::bind("127.0.0.1:0").unwrap();
    let hosts = Hosts::stand_in(&format!("http://127.0.0.1:{}", l.local_addr().unwrap().port())).unwrap();
    let w: Shared = Arc::default();
    let shared = w.clone();
    std::thread::spawn(move || {
        for c in l.incoming() {
            let (mut c, w) = (c.unwrap(), shared.clone());
            std::thread::spawn(move || {
                let mut r = BufReader::new(c.try_clone().unwrap());
                let lines: Vec<String> = r.by_ref().lines().map_while(Result::ok).take_while(|l| !l.is_empty()).collect();
                let header = |name: &str| lines.iter().find_map(|l| {
                    let (k, v) = l.split_once(": ")?;
                    k.eq_ignore_ascii_case(name).then(|| v.to_string())
                });
                let mut body = vec![0; header("content-length").map_or(0, |n| n.parse().unwrap())];
                r.read_exact(&mut body).unwrap();
                let arg = header("dropbox-api-arg").map(|a| serde_json::from_str(&a).unwrap());
                let (code, out) = answer(&mut w.lock().unwrap(), lines[0].split(' ').nth(1).unwrap(), arg, body);
                let _ = write!(c, "HTTP/1.1 {code} X\r\nContent-Length: {}\r\nConnection: close\r\n\r\n", out.len());
                let _ = c.write_all(&out);
            });
        }
    });
    set_places(&w, 1);
    (w, hosts)
}

/// Three places on the phone: 2 with every source, 3 without.
fn set_places(w: &Shared, selected: i64) {
    let place = |id: i64, sources: bool| json!({ "id": id, "name": format!("Place {id}"), "lat": -10.0 - id as f64, "lon": 170.0, "savesSources": sources });
    let now = json!({ "selectedPlaceId": selected, "places": [place(1, true), place(2, true), place(3, false)] });
    w.lock().unwrap().files.insert("/web/now.json".into(), now.to_string().into_bytes());
}

fn recorder(dir: &Path, hosts: &Hosts) -> Recorder {
    let r = Recorder::open("1.0.0", dir, hosts.clone());
    r.sign_in(Some(SignIn { key: "k".into(), refresh: "r&1".into() }));
    r
}

fn json_file(w: &Shared, path: &str) -> Value {
    serde_json::from_slice(&w.lock().unwrap().files[path]).unwrap()
}

fn rows(w: &Shared, path: &str) -> Vec<String> {
    let mut text = String::new();
    flate2::read::GzDecoder::new(&w.lock().unwrap().files[path][..]).read_to_string(&mut text).unwrap();
    text.lines().skip(1).map(String::from).collect()
}

fn issues(w: &Shared, path: &str) -> Vec<i64> {
    let mut out: Vec<i64> = rows(w, path).iter().map(|r| r.split(',').nth(2).unwrap().parse().unwrap()).collect();
    out.dedup();
    out
}

fn asked(w: &Shared) -> Vec<String> {
    std::mem::take(&mut w.lock().unwrap().asked)
}

const DAY2: &str = "/pc/data/forecast_hour/2/2026-12-27.csv.gz";

#[test]
fn records_every_place_but_the_selected_one() {
    let (w, hosts) = world();
    let dir = tempfile::tempdir().unwrap();
    let r = recorder(dir.path(), &hosts);
    assert!(!r.due(T0));
    r.set_on(true, T0).unwrap();
    assert!(r.due(T0));
    r.run(T0);
    assert_eq!(r.view().trouble, None);
    assert!(!r.due(T0 + H / 2) && r.due(T0 + H));

    let asked1 = asked(&w);
    assert_eq!(asked1.len(), 1 + 1 + 3 + 1 + 1, "{asked1:#?}"); // forecast, models, 3 ensembles, MET Norway; then one forecast
    assert!(asked1.iter().all(|u| !u.contains("-11.0")), "asked for the selected place");
    let m = json_file(&w, "/pc/manifest.json");
    let files: Vec<&String> = m["tables"]["source_hour"]["parts"].as_object().unwrap().keys().collect();
    assert_eq!(files, ["2026-12-27_2"]);
    let part = &m["tables"]["forecast_hour"]["parts"]["2026-12-27_3"];
    assert_eq!((part["rows"].as_u64(), part["place"].as_i64(), part["lat"].as_f64()), (Some(72), Some(3), Some(-13.0)));
    let s = json_file(&w, "/pc/status.json");
    assert_eq!((s["active"].as_bool(), s["places"][0]["forecastAt"].as_i64()), (Some(true), Some(T0 * 1000)));

    // An hour later: the hourly ones again. Past midnight UTC that is a new file.
    r.run(T0 + H);
    assert_eq!(asked(&w).len(), 3);
    assert_eq!(issues(&w, DAY2), [T0]);
    assert_eq!(issues(&w, "/pc/data/forecast_hour/2/2026-12-28.csv.gz"), [T0 + H]);
    r.run(T0 + 2 * H);
    assert_eq!(issues(&w, "/pc/data/forecast_hour/2/2026-12-28.csv.gz"), [T0 + H, T0 + 2 * H]);
    assert_eq!(asked(&w).len(), 3);
    r.run(T0 + 3 * H);
    assert_eq!(asked(&w).len(), 3 + 3 + 1); // the ensembles and MET Norway, every 3 hours
}

#[test]
fn follows_the_phone_to_another_place() {
    let (w, hosts) = world();
    let dir = tempfile::tempdir().unwrap();
    let r = recorder(dir.path(), &hosts);
    r.set_on(true, T0).unwrap();
    r.run(T0);
    set_places(&w, 2);
    asked(&w);
    r.run(T0 + H);
    let urls = asked(&w);
    assert!(urls.iter().any(|u| u.contains("-11.0")) && !urls.iter().any(|u| u.contains("-12.0")), "{urls:#?}");
}

#[test]
fn keeps_recording_while_dropbox_is_away_and_sends_it_later() {
    let (w, hosts) = world();
    let dir = tempfile::tempdir().unwrap();
    let r = recorder(dir.path(), &hosts);
    r.set_on(true, T0).unwrap();
    r.run(T0);
    w.lock().unwrap().broken.insert("dropbox", 503);
    r.run(T0 + 2 * H);
    r.run(T0 + 3 * H);
    assert!(r.view().trouble.unwrap().contains("503"));
    assert_eq!(r.view().done_at, T0);
    // The app is closed and opened in between.
    drop(r);
    let r = recorder(dir.path(), &hosts);
    w.lock().unwrap().broken.clear();
    r.run(T0 + 4 * H);
    assert_eq!(r.view().trouble, None);
    assert_eq!(issues(&w, "/pc/data/forecast_hour/2/2026-12-28.csv.gz"), [2, 3, 4].map(|n| T0 + n * H));
}

#[test]
fn a_weather_service_with_trouble_does_not_stop_the_others() {
    let (w, hosts) = world();
    let dir = tempfile::tempdir().unwrap();
    let r = recorder(dir.path(), &hosts);
    r.set_on(true, T0).unwrap();
    w.lock().unwrap().broken.insert("forecast", 502);
    r.run(T0);
    assert!(r.view().trouble.unwrap().contains("Open-Meteo answered with an error (502)"));
    assert!(!rows(&w, "/pc/data/source_hour/2/2026-12-27.csv.gz").is_empty());
    // The phone must not think its forecasts are being kept.
    assert_eq!(json_file(&w, "/pc/status.json")["places"][0]["forecastAt"], 0);
    assert!(!r.due(T0 + 5 * 60) && r.due(T0 + 10 * 60), "tries again after 10 minutes");
}

#[test]
fn after_a_long_sleep_it_carries_on_with_a_gap() {
    let (w, hosts) = world();
    let dir = tempfile::tempdir().unwrap();
    let r = recorder(dir.path(), &hosts);
    r.set_on(true, T0).unwrap();
    r.run(T0 + H);
    assert!(r.due(T0 + 9 * H));
    r.run(T0 + 9 * H);
    assert_eq!(issues(&w, "/pc/data/forecast_hour/2/2026-12-28.csv.gz"), [T0 + H, T0 + 9 * H]);
    // Files safely in Dropbox don't pile up here.
    r.run(T0 + 9 * 24 * H);
    r.run(T0 + 9 * 24 * H + H);
    assert!(!dir.path().join("forecast_hour/2/2026-12-28.csv").exists());
    assert_eq!(json_file(&w, "/pc/manifest.json")["tables"]["forecast_hour"]["parts"].as_object().unwrap().len(), 6); // 3 days, 2 places
}

#[test]
fn another_pc_takes_over_and_nothing_is_lost() {
    let (w, hosts) = world();
    let (dir_a, dir_b) = (tempfile::tempdir().unwrap(), tempfile::tempdir().unwrap());
    let a = recorder(dir_a.path(), &hosts);
    a.set_on(true, T0).unwrap();
    a.run(T0 + H);
    let b = recorder(dir_b.path(), &hosts);
    b.set_on(true, T0).unwrap();
    b.run(T0 + 2 * H);
    let day = "/pc/data/forecast_hour/2/2026-12-28.csv.gz";
    assert_eq!(issues(&w, day), [T0 + H, T0 + 2 * H]);

    a.run(T0 + 3 * H);
    assert!(a.view().replaced && !a.is_on());
    assert_eq!(issues(&w, day), [T0 + H, T0 + 2 * H]);

    // Back again two days later: its own old copy of that day must not replace the fuller one.
    a.set_on(true, T0).unwrap();
    a.run(T0 + 49 * H);
    assert_eq!(a.view().trouble, None);
    assert_eq!(issues(&w, day), [T0 + H, T0 + 2 * H]);
    b.run(T0 + 50 * H);
    assert!(b.view().replaced);
    // Turning the replaced one off must not tell the phone that nobody records.
    b.set_on(false, T0).unwrap();
    assert_eq!(json_file(&w, "/pc/status.json")["active"], true);
}

#[test]
fn a_pc_that_takes_over_during_a_round_stays_in_charge() {
    let (w, hosts) = world();
    let dir = tempfile::tempdir().unwrap();
    let a = recorder(dir.path(), &hosts);
    a.set_on(true, T0).unwrap();
    a.run(T0);
    let before = w.lock().unwrap().files.clone();
    // While this PC fetches the next hour's forecasts, another one is turned on and claims the record.
    let theirs = json!({ "version": 1, "recorder": "another-pc", "active": true, "places": [] }).to_string().into_bytes();
    w.lock().unwrap().takes_over = Some(theirs.clone());
    a.run(T0 + H);
    assert!(a.view().replaced && !a.is_on());
    assert_eq!(a.view().trouble, None);
    let after = w.lock().unwrap().files.clone();
    assert_eq!(after["/pc/status.json"], theirs, "the other PC's note was overwritten");
    assert!(before.iter().all(|(path, bytes)| path == "/pc/status.json" || after[path] == *bytes), "wrote after being replaced");
    assert_eq!(before.len(), after.len());
}

#[test]
fn turning_it_off_tells_the_phone() {
    let (w, hosts) = world();
    let dir = tempfile::tempdir().unwrap();
    let r = recorder(dir.path(), &hosts);
    r.set_on(true, T0).unwrap();
    r.run(T0);
    r.set_on(false, T0 + 60).unwrap();
    assert_eq!(json_file(&w, "/pc/status.json")["active"], false);
    assert!(!r.due(T0 + 9 * H));
}

#[test]
fn says_what_is_wrong() {
    let (w, hosts) = world();
    let dir = tempfile::tempdir().unwrap();
    let r = recorder(dir.path(), &hosts);
    r.set_on(true, T0).unwrap();
    let now = w.lock().unwrap().files.remove("/web/now.json").unwrap();
    r.run(T0);
    assert!(r.view().trouble.unwrap().contains("Sync to web"));
    w.lock().unwrap().files.insert("/web/now.json".into(), now);
    w.lock().unwrap().sign_in_ended = true;
    r.run(T0 + H);
    assert!(r.view().trouble.unwrap().contains("sign in again"));
    assert!(w.lock().unwrap().files.keys().all(|k| !k.starts_with("/pc")));
    r.sign_in(None);
    assert!(!r.due(T0 + 9 * H), "signed out: nothing to do");
}

#[test]
fn writes_only_to_its_own_folder_and_keeps_the_sign_in_off_the_disk() {
    let (w, hosts) = world();
    let dir = tempfile::tempdir().unwrap();
    let r = recorder(dir.path(), &hosts);
    r.set_on(true, T0).unwrap();
    r.run(T0);
    assert!(w.lock().unwrap().files.keys().all(|k| k == "/web/now.json" || k.starts_with("/pc/")));
    let state = std::fs::read_to_string(dir.path().join("state.json")).unwrap();
    assert!(!state.contains("r&1"));
}

#[test]
fn works_out_how_sure_each_hour_is_without_the_phone_or_dropbox() {
    let (w, hosts) = world();
    let dir = tempfile::tempdir().unwrap();
    // Not signed in and not recording: only the weather services are needed.
    let r = Recorder::open("1.0.0", dir.path(), hosts);
    let c = r.confidence(-11.0, 170.0, &[], T0).unwrap();
    assert_eq!((c.at, c.trouble), (T0, None));
    assert_eq!(asked(&w).len(), 1 + 1 + 3 + 1);
    // main, the models in the answer, 3 ensembles and MET Norway
    assert!(c.sources > 9, "{}", c.sources);
    assert!(c.hours[0].t > T0 - H && c.hours[0].agree.contains_key("temp"));
    assert!(!dir.path().join("source_hour").exists(), "nothing is recorded by looking");

    // Asking again fetches only what is due: the forecast and the models by the hour, the rest every 3.
    r.confidence(-11.0, 170.0, &[], T0 + 600).unwrap();
    assert_eq!(asked(&w).len(), 0);
    r.confidence(-11.0, 170.0, &[], T0 + H).unwrap();
    assert_eq!(asked(&w).len(), 2);
    r.confidence(-12.0, 170.0, &[], T0 + H).unwrap();
    assert_eq!(asked(&w).len(), 6, "another place is asked for itself");
}

#[test]
fn how_sure_carries_on_when_a_service_has_trouble() {
    let (w, hosts) = world();
    let dir = tempfile::tempdir().unwrap();
    let r = Recorder::open("1.0.0", dir.path(), hosts);
    let all = r.confidence(-11.0, 170.0, &[], T0).unwrap().sources;
    asked(&w);
    w.lock().unwrap().broken.insert("forecast", 502);
    let c = r.confidence(-11.0, 170.0, &[], T0 + H).unwrap();
    assert!(c.trouble.unwrap().contains("Open-Meteo answered with an error (502)"));
    assert_eq!((c.sources, c.at), (all, T0), "the answers from before still count");
    // It is left alone for a few minutes, and then asked again.
    w.lock().unwrap().broken.clear();
    r.confidence(-11.0, 170.0, &[], T0 + H + 60).unwrap();
    assert_eq!(asked(&w).len(), 0);
    let c = r.confidence(-11.0, 170.0, &[], T0 + H + 300).unwrap();
    assert_eq!((c.trouble, asked(&w).len()), (None, 2));
    // Nothing answers for a long time: then there is nothing to say.
    for s in ["forecast", "ensemble", "metno"] {
        w.lock().unwrap().broken.insert(s, 503);
    }
    let c = r.confidence(-11.0, 170.0, &[], T0 + 20 * H).unwrap();
    assert!(c.hours.is_empty() && c.sources == 0 && c.trouble.is_some());
}

#[test]
fn how_sure_uses_what_was_just_recorded() {
    let (w, hosts) = world();
    let dir = tempfile::tempdir().unwrap();
    let r = recorder(dir.path(), &hosts);
    r.set_on(true, T0).unwrap();
    r.run(T0);
    asked(&w);
    assert!(r.confidence(-12.0, 170.0, &[], T0 + 60).unwrap().sources > 9);
    assert_eq!(asked(&w).len(), 0);
}
