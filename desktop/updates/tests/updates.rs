use std::io::{BufRead, BufReader, Write};
use std::net::TcpListener;
use std::path::Path;
use std::sync::{Arc, Mutex};
use std::time::Duration;

use serde_json::{json, Value};
use sha2::{Digest, Sha256};
use weathertrack_updates::*;

const PREFIX: &str = "https://github.com/Nichevo/weathertrack/releases/download/";

fn sha(b: &[u8]) -> String {
    Sha256::digest(b).iter().map(|x| format!("{x:02x}")).collect()
}

fn release(tag: &str, prefix: &str, body: &[u8]) -> Value {
    json!({
        "tag_name": tag, "draft": false, "prerelease": false, "body": format!("What {tag} brings\nmore"),
        "published_at": "2026-12-01T00:00:00Z",
        "assets": [
            { "name": "weathertrack.apk", "browser_download_url": format!("{prefix}{tag}/a.apk"), "size": 5, "digest": format!("sha256:{}", sha(b"apk")) },
            { "name": format!("WeatherTrack_{tag}_x64-setup.exe"), "browser_download_url": format!("{prefix}{tag}/x-setup.exe"),
              "size": body.len(), "digest": format!("sha256:{}", sha(body)) },
        ],
    })
}

/// A stand-in for GitHub: a list of releases, and the bytes it sends for any download.
struct Fake {
    port: u16,
    list: Mutex<Value>,
    file: Mutex<Vec<u8>>,
    delay: Mutex<Duration>,
    downloads: Mutex<u32>,
}

fn fake(tags: &[&str], file: &[u8]) -> Arc<Fake> {
    let l = TcpListener::bind("127.0.0.1:0").unwrap();
    let port = l.local_addr().unwrap().port();
    let prefix = format!("http://127.0.0.1:{port}/download/");
    let list = Value::Array(tags.iter().map(|t| release(t, &prefix, file)).collect());
    let f = Arc::new(Fake { port, list: Mutex::new(list), file: Mutex::new(file.into()), delay: Mutex::default(), downloads: Mutex::default() });
    let g = f.clone();
    std::thread::spawn(move || {
        for c in l.incoming() {
            let (mut c, g) = (c.unwrap(), g.clone());
            std::thread::spawn(move || {
                let lines: Vec<String> = BufReader::new(c.try_clone().unwrap()).lines().map_while(Result::ok).take_while(|l| !l.is_empty()).collect();
                let body = if lines[0].contains("/releases") {
                    g.list.lock().unwrap().to_string().into_bytes()
                } else {
                    *g.downloads.lock().unwrap() += 1;
                    std::thread::sleep(*g.delay.lock().unwrap());
                    g.file.lock().unwrap().clone()
                };
                let _ = write!(c, "HTTP/1.1 200 OK\r\nContent-Length: {}\r\nConnection: close\r\n\r\n", body.len());
                let _ = c.write_all(&body);
            });
        }
    });
    f
}

fn open(dir: &Path, version: &str, f: &Fake) -> Updater {
    Updater::open(version, dir, Source::stand_in(&format!("http://127.0.0.1:{}", f.port)).unwrap())
}

#[test]
fn versions_compare_as_numbers() {
    let v = |s| Version::parse(s).unwrap();
    assert!(v("1.10.0") > v("1.9.0"));
    assert!(v("1.15.110") > v("1.15.99"));
    for odd in ["1.2", "1.2.3.4", "1.2.x", "1..3", "1.2.3-beta", "+1.2.3", ""] {
        assert!(Version::parse(odd).is_none(), "{odd}");
    }
}

#[test]
fn releases_that_cant_be_installed_are_skipped() {
    let mut list = vec![release("v1.9.0", PREFIX, b"x"), release("v1.10.0", PREFIX, b"x")];
    let mut odd = |tag: &str, change: &dyn Fn(&mut Value)| {
        let mut r = release(tag, PREFIX, b"x");
        change(&mut r);
        list.push(r);
    };
    odd("v2.0.0", &|r| r["draft"] = json!(true));
    odd("v2.0.1", &|r| r["prerelease"] = json!(true));
    odd("v2.0", &|_| {});
    odd("2.0.2", &|_| {});
    odd("v2.0.3", &|r| { r["assets"].as_array_mut().unwrap().pop(); }); // Android only
    odd("v2.0.4", &|r| r["assets"][1]["digest"] = Value::Null);
    odd("v2.0.5", &|r| r["assets"][1]["digest"] = json!("sha256:zz"));
    odd("v2.0.6", &|r| r["assets"][1]["browser_download_url"] = json!("https://github.com/someone/else/releases/download/v2/x-setup.exe"));
    odd("v2.0.7", &|r| r["assets"][1]["size"] = json!(0));
    let got = parse_releases(&Value::Array(list), PREFIX);
    assert_eq!(got.iter().map(|r| r.version.as_str()).collect::<Vec<_>>(), ["1.10.0", "1.9.0"]);
    assert_eq!(got[0].what, "What v1.10.0 brings");
    assert!(parse_releases(&json!({ "message": "Not Found" }), PREFIX).is_empty());
}

#[test]
fn only_a_stand_in_on_this_machine_is_accepted() {
    assert!(Source::stand_in("http://127.0.0.1:8080").is_some());
    for bad in ["https://127.0.0.1:1", "http://127.0.0.1", "http://127.0.0.1:80/x", "http://127.0.0.1:80@evil.test", "http://localhost:80", "http://evil.test:80"] {
        assert!(Source::stand_in(bad).is_none(), "{bad}");
    }
}

#[test]
fn fetches_the_newest_and_installs_it_once() {
    let d = tempfile::tempdir().unwrap();
    let f = fake(&["v1.1.0", "v1.3.0", "v1.2.0"], b"installer");
    let u = open(d.path(), "1.1.0", &f);
    u.look().unwrap();
    assert_eq!(u.view().newer.iter().map(|r| r.version.as_str()).collect::<Vec<_>>(), ["1.3.0", "1.2.0"]);
    assert!(u.fetch().unwrap());
    assert_eq!(u.view().phase, "ready");
    let mut started = vec![];
    let ok = u.install(|p| { started.push((p.file_name().unwrap().to_owned(), std::fs::read(p)?)); Ok(()) });
    assert!(ok.unwrap());
    assert_eq!(started, [("WeatherTrack_1.3.0-setup.exe".into(), b"installer".to_vec())]);
    assert!(!u.install(|_| panic!("started twice")).unwrap());
}

#[test]
fn a_changed_byte_is_refused_and_nothing_stays() {
    let d = tempfile::tempdir().unwrap();
    let f = fake(&["v1.2.0"], b"installer");
    let u = open(d.path(), "1.1.0", &f);
    for bad in [&b"instalLer"[..], b"install", b"installer and more"] {
        *f.file.lock().unwrap() = bad.into();
        assert!(u.fetch().unwrap_err().contains("published"));
        assert!(!d.path().join("updates").exists());
        assert_eq!(u.view().phase, "idle");
    }
    assert!(!u.install(|_| panic!("installed a bad file")).unwrap());
    *f.file.lock().unwrap() = b"installer".into();
    assert!(u.fetch().unwrap(), "works again afterwards");
}

#[test]
fn a_failed_save_or_start_stops_the_update() {
    let d = tempfile::tempdir().unwrap();
    let f = fake(&["v1.2.0"], b"installer");
    let u = open(d.path(), "1.1.0", &f);
    assert!(u.fetch().unwrap());
    u.cancel();
    assert!(!d.path().join("updates").exists());
    assert!(!u.install(|_| panic!("installed after cancel")).unwrap());
    assert!(u.fetch().unwrap());
    assert!(u.install(|_| Err(std::io::Error::other("no"))).is_err());
    assert_eq!(u.view().phase, "idle");
    assert!(!d.path().join("updates").exists());
}

#[test]
fn two_clicks_download_once() {
    let d = tempfile::tempdir().unwrap();
    let f = fake(&["v1.2.0"], b"installer");
    *f.delay.lock().unwrap() = Duration::from_millis(500);
    let u = Arc::new(open(d.path(), "1.1.0", &f));
    let v = u.clone();
    let first = std::thread::spawn(move || v.fetch());
    while *f.downloads.lock().unwrap() == 0 { std::thread::sleep(Duration::from_millis(10)); }
    assert!(!u.fetch().unwrap());
    assert!(u.clean(), "cleaning leaves an update under way alone");
    assert!(first.join().unwrap().unwrap());
    assert_eq!(*f.downloads.lock().unwrap(), 1);
}

#[test]
fn a_new_version_is_noticed_once_and_leftovers_go() {
    let d = tempfile::tempdir().unwrap();
    let f = fake(&["v1.1.0", "v1.2.0", "v1.3.0"], b"installer");
    let u = open(d.path(), "1.1.0", &f);
    assert!(!u.view().just_updated, "a first install is not an update");
    u.set_auto(false);
    u.fetch().unwrap();
    drop(u);
    let u = open(d.path(), "1.3.0", &f);
    assert!(u.clean());
    assert!(!d.path().join("updates").exists());
    let v = u.view();
    assert!(v.just_updated && !v.auto && v.newer.is_empty());
    assert_eq!(v.previous.as_deref(), Some("1.1.0"));
    assert_eq!(v.brought.iter().map(|r| r.version.as_str()).collect::<Vec<_>>(), ["1.3.0", "1.2.0"]);
    u.seen();
    assert!(!u.view().just_updated);
    let again = open(d.path(), "1.3.0", &f).view();
    assert!(!again.just_updated);
    assert_eq!(again.previous.as_deref(), Some("1.1.0"));
}

#[test]
fn looks_every_six_hours_and_half_an_hour_after_a_failure() {
    let d = tempfile::tempdir().unwrap();
    let f = fake(&["v1.2.0"], b"x");
    let u = open(d.path(), "1.1.0", &f);
    let (min, hour) = (60_000, 3_600_000);
    assert!(u.due(now_ms()));
    u.look().unwrap();
    assert!(!u.due(now_ms() + 5 * hour));
    assert!(u.due(now_ms() + 6 * hour));
    *f.list.lock().unwrap() = json!({ "message": "no" });
    assert!(u.look().is_err());
    assert_eq!(u.view().newer.len(), 1, "the kept list stays after a failure");
    assert!(!u.due(now_ms() + 20 * min));
    assert!(u.due(now_ms() + 6 * hour));
    u.set_auto(false);
    assert!(!u.due(now_ms() + 99 * hour));
}

#[test]
fn a_broken_state_file_is_not_fatal() {
    let d = tempfile::tempdir().unwrap();
    std::fs::write(d.path().join("updates.json"), "{oops").unwrap();
    let f = fake(&[], b"x");
    assert!(open(d.path(), "1.1.0", &f).view().auto);
}
