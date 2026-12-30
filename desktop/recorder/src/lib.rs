//! Records forecasts on the PC, so the phone doesn't have to: every hour, for each saved place except
//! the one selected on the phone, the forecast and (if "All sources" is on for it) every source.
//!
//! The list of places comes from the phone's `/web/now.json`. The record goes to `/pc` in the same
//! Dropbox app folder, which only this program writes, so the phone and the PC never overwrite each other:
//!
//! - `/pc/data/<table>/<place>/<UTC day>.csv.gz`: the rows, with the phone's own columns;
//! - `/pc/manifest.json`: every file with its rows and fingerprint;
//! - `/pc/status.json`: which places are being recorded and when that last worked. The phone reads this
//!   to know what it can leave to the PC, and does everything itself again when it gets old.
//!
//! Rows are first added to files on this PC, so nothing is lost while Dropbox can't be reached.
//! One PC records at a time: turning it on somewhere else takes over, and this one then stops.
//!
//! Apart from that, and also with recording off, it works out how sure each hour is for the place on
//! screen ([`Recorder::confidence`]), from every source asked from here. Nothing of that is saved.

pub mod confidence;
mod net;
mod time;
pub mod weather;

use std::collections::BTreeMap;
use std::fs;
use std::path::{Path, PathBuf};
use std::sync::{Mutex, MutexGuard};

use reqwest::blocking::Client;
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use sha2::{Digest, Sha256};

pub use net::{Hosts, SignIn};
use net::{get_json, gunzip, gzip, Dropbox, Trouble};
use confidence::{Hour, Weight};
use weather::{SourceHour, Table, FORECAST_DAY, FORECAST_HOUR, SOURCE_HOUR, TABLES};

const ROOT: &str = "/pc";
const HOUR: i64 = 3600;
/// Between rounds, and before trying again after trouble.
const EVERY_S: i64 = HOUR;
const RETRY_S: i64 = 10 * 60;
/// A round can start a little early, so what is due counts from a few minutes before.
const SLACK_S: i64 = 5 * 60;
/// Days a file stays on this PC after it is safely in Dropbox.
const KEEP_LOCAL_DAYS: i64 = 3;
/// How long the page's questions leave a source alone that just gave trouble.
const ASK_AGAIN_S: i64 = 5 * 60;
/// A source's last answer still counts this long while newer ones fail.
const TOO_OLD_S: i64 = 12 * HOUR;

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub struct Place {
    pub id: i64,
    pub name: String,
    pub lat: f64,
    pub lon: f64,
    /// Whether every source is recorded too.
    pub sources: bool,
}

/// One file in Dropbox.
#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
struct Part {
    path: String,
    place: i64,
    /// Where the place was, because a reinstalled phone numbers its places again.
    lat: f64,
    lon: f64,
    rows: u64,
    fp: String,
    bytes: u64,
    at: i64,
}

type Parts = BTreeMap<String, BTreeMap<String, Part>>;

/// What is kept between runs.
#[derive(Clone, Debug, Default, Serialize, Deserialize)]
#[serde(default)]
struct Saved {
    id: String,
    on: bool,
    /// This PC has looked at what is in Dropbox and is the one that records.
    claimed: bool,
    places: Vec<Place>,
    /// When each "place/source" was last fetched, epoch seconds.
    fetched: BTreeMap<String, i64>,
    parts: Parts,
    /// The last round, and the last one without trouble.
    tried_at: i64,
    done_at: i64,
    trouble: Option<String>,
    /// Another PC took over, so this one turned itself off.
    replaced: bool,
}

/// What the page shows.
#[derive(Clone, Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct View {
    pub on: bool,
    pub working: bool,
    pub signed_in: bool,
    pub places: Vec<Place>,
    pub done_at: i64,
    pub trouble: Option<String>,
    pub replaced: bool,
    pub files: usize,
    pub bytes: u64,
}

/// Every source for one place, for the page.
#[derive(Clone, Debug, Serialize)]
pub struct Confidence {
    pub hours: Vec<Hour>,
    /// How many sources are in it, and when the oldest of their answers was fetched.
    pub sources: usize,
    pub at: i64,
    pub trouble: Option<String>,
}

/// A source's last answer for one spot.
#[derive(Default)]
struct Answer {
    at: i64,
    tried_at: i64,
    trouble: Option<String>,
    hours: Vec<SourceHour>,
}

struct State {
    saved: Saved,
    sign_in: Option<SignIn>,
    working: bool,
}

pub struct Recorder {
    version: String,
    dir: PathBuf,
    hosts: Hosts,
    state: Mutex<State>,
    /// Held for a whole round, so two can't run at once.
    round: Mutex<()>,
    /// The latest answers by spot and source, from rounds and from the page's questions. In memory only.
    latest: Mutex<BTreeMap<(String, String), Answer>>,
    /// Held while the page's question is answered, so asking twice doesn't fetch twice.
    asking: Mutex<()>,
}

/// Every source and how often it is fetched. MET Norway asks for no more than this.
fn every_source() -> Vec<(String, i64)> {
    let ensembles = weather::ENSEMBLES.iter().map(|e| (format!("ens_{e}"), 3 * HOUR));
    [(weather::MAIN.into(), HOUR), ("models".into(), HOUR)].into_iter().chain(ensembles).chain([(weather::METNO.into(), 3 * HOUR + SLACK_S)]).collect()
}

fn spot(lat: f64, lon: f64) -> String {
    format!("{lat:.4},{lon:.4}")
}

/// Asks a weather service. If it refuses the question (400), asks the `fallback`.
fn ask(client: &Client, service: &str, url: String, fallback: Option<String>) -> Result<Value, String> {
    let mut r = get_json(client, &url);
    if let (Err(Some(400)), Some(f)) = (&r, fallback) {
        r = get_json(client, &f);
    }
    r.map_err(|status| match status {
        Some(429) => format!("{service} is limiting requests for now."),
        Some(n) => format!("{service} answered with an error ({n})."),
        None => format!("Couldn't reach {service}."),
    })
}

fn hex(bytes: &[u8]) -> String {
    Sha256::digest(bytes).iter().take(8).map(|b| format!("{b:02x}")).collect()
}

impl Recorder {
    pub fn open(version: &str, dir: &Path, hosts: Hosts) -> Recorder {
        let mut saved: Saved = fs::read(dir.join("state.json")).ok().and_then(|b| serde_json::from_slice(&b).ok()).unwrap_or_default();
        if saved.id.is_empty() {
            let now = std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map_or(0, |d| d.as_nanos());
            // Only has to differ from the other PCs'; it says nothing about this one.
            saved.id = hex(format!("{now} {} {:p}", std::process::id(), &saved).as_bytes());
        }
        Recorder { version: version.into(), dir: dir.into(), hosts, state: Mutex::new(State { saved, sign_in: None, working: false }), round: Mutex::new(()), latest: Mutex::default(), asking: Mutex::new(()) }
    }

    fn lock(&self) -> MutexGuard<'_, State> {
        self.state.lock().unwrap_or_else(|e| e.into_inner())
    }

    fn change<T>(&self, f: impl FnOnce(&mut Saved) -> T) -> Result<T, String> {
        let mut s = self.lock();
        let out = f(&mut s.saved);
        write(&self.dir.join("state.json"), &serde_json::to_vec(&s.saved).map_err(|e| e.to_string())?)?;
        Ok(out)
    }

    pub fn is_on(&self) -> bool {
        self.lock().saved.on
    }

    pub fn view(&self) -> View {
        let s = self.lock();
        let files = || s.saved.parts.values().flat_map(|t| t.values());
        View {
            on: s.saved.on,
            working: s.working,
            signed_in: s.sign_in.is_some(),
            places: s.saved.places.clone(),
            done_at: s.saved.done_at,
            trouble: s.saved.trouble.clone(),
            replaced: s.saved.replaced,
            files: files().count(),
            bytes: files().map(|p| p.bytes).sum(),
        }
    }

    /// The page's Dropbox sign-in, or None after signing out.
    pub fn sign_in(&self, with: Option<SignIn>) {
        let mut s = self.lock();
        if s.sign_in != with {
            s.sign_in = with;
            s.saved.tried_at = 0; // no need to wait out the last trouble
        }
    }

    /// Turns recording on or off. Off also tells the phone, if Dropbox can be reached.
    pub fn set_on(&self, on: bool, now: i64) -> Result<(), String> {
        self.change(|s| {
            s.on = on;
            s.trouble = None;
            s.replaced = false;
            s.tried_at = 0;
            if on {
                s.claimed = false;
            }
        })?;
        if !on {
            let _round = self.round.lock().unwrap_or_else(|e| e.into_inner());
            let (saved, sign_in) = { let s = self.lock(); (s.saved.clone(), s.sign_in.clone()) };
            // It may have been turned on again meanwhile.
            if let (Some(sign_in), true, false) = (sign_in, saved.claimed, saved.on) {
                let client = self.hosts.client(&self.version)?;
                // Best effort: without this the phone takes over by itself within a few hours.
                if let Ok(dbx) = Dropbox::open(&client, &self.hosts, &sign_in) {
                    if owner(&dbx).is_ok_and(|o| o.as_deref() == Some(&saved.id)) {
                        let _ = dbx.upload(&format!("{ROOT}/status.json"), &status(&saved, now, &self.version));
                    }
                }
            }
        }
        Ok(())
    }

    pub fn due(&self, now: i64) -> bool {
        let s = self.lock();
        let wait = if s.saved.trouble.is_some() { RETRY_S } else { EVERY_S };
        // A time in the future means the clock was changed.
        s.saved.on && s.sign_in.is_some() && !(s.saved.tried_at..s.saved.tried_at + wait).contains(&now)
    }

    /// One round: reads the phone's places, records what is due, and sends what is new.
    pub fn run(&self, now: i64) {
        let Ok(_round) = self.round.try_lock() else { return };
        self.lock().working = true;
        let result = self.round(now);
        self.lock().working = false;
        let kept = self.change(|s| {
            s.tried_at = now;
            if result.is_ok() {
                s.done_at = now;
            }
            s.trouble = result.err();
        });
        if let Err(e) = kept {
            self.lock().saved.trouble = Some(e);
        }
    }

    fn round(&self, now: i64) -> Result<(), String> {
        let sign_in = self.lock().sign_in.clone().ok_or("Sign in to Dropbox first.")?;
        let client = self.hosts.client(&self.version)?;
        let dropbox = Dropbox::open(&client, &self.hosts, &sign_in).and_then(|dbx| self.prepare(&dbx, now).map(|_| dbx));
        let saved = self.lock().saved.clone();
        // Taken over, or never yet in charge: nothing to record. Otherwise carry on with the places known.
        if !saved.on || !saved.claimed {
            return dropbox.map(|_| ());
        }
        let mut trouble = vec![];
        for p in &saved.places {
            self.record(&client, p, now, &saved.fetched, &mut trouble)?;
        }
        let dbx = dropbox?;
        // Fetching takes a while, and another PC can be turned on meanwhile. Then its record stands,
        // and what this one just fetched is left out: the other PC has those hours too.
        if self.replaced(&dbx)? {
            return Ok(());
        }
        self.send(&dbx, now)?;
        trouble.dedup();
        if trouble.is_empty() { Ok(()) } else { Err(trouble.join(" ")) }
    }

    // ---- What is in Dropbox ----

    fn prepare(&self, dbx: &Dropbox, now: i64) -> Result<(), String> {
        if self.replaced(dbx)? {
            return Ok(());
        }
        let claimed = self.lock().saved.claimed;
        let places = match dbx.download("/web/now.json") {
            Ok(b) => places(&serde_json::from_slice(&b).unwrap_or_default()),
            Err(Trouble::NotFound) => return Err("The phone hasn't sent its places yet. On the phone, turn on Settings › Sync to web.".into()),
            Err(e) => return Err(e.into()),
        };
        if !claimed {
            self.claim(dbx, now)?;
        }
        self.change(|s| s.places = places)
    }

    /// Whether another PC has taken over the record this one was keeping. If so, this one turns itself off.
    fn replaced(&self, dbx: &Dropbox) -> Result<bool, String> {
        let (id, claimed) = { let s = self.lock(); (s.saved.id.clone(), s.saved.claimed) };
        if !claimed || owner(dbx)?.is_none_or(|o| o == id) {
            return Ok(false);
        }
        self.change(|s| {
            s.on = false;
            s.claimed = false;
            s.replaced = true;
        })?;
        Ok(true)
    }

    /// Takes over the record in Dropbox, whichever PC made it, and carries on today's files.
    fn claim(&self, dbx: &Dropbox, now: i64) -> Result<(), String> {
        let theirs: Parts = match dbx.download(&format!("{ROOT}/manifest.json")) {
            Ok(b) => {
                let m: Value = serde_json::from_slice(&b).map_err(|_| "The PC's list of files in Dropbox can't be read.")?;
                let tables = m["tables"].as_object().ok_or("The PC's list of files in Dropbox can't be read.")?;
                tables.iter().map(|(name, t)| Ok((name.clone(), serde_json::from_value(t["parts"].clone())?))).collect::<Result<_, serde_json::Error>>()
                    .map_err(|_| "The PC's list of files in Dropbox can't be read.")?
            }
            Err(Trouble::NotFound) => Parts::new(),
            Err(e) => return Err(e.into()),
        };
        let mine = self.lock().saved.parts.clone();
        let today = time::day(now);
        for (table, parts) in &theirs {
            for (key, part) in parts {
                let file = self.file(table, part.place, key.split('_').next().unwrap_or(""));
                let same = mine.get(table).and_then(|t| t.get(key)).is_some_and(|p| p.fp == part.fp);
                // Only files that can still change here matter: today's, and any still on this PC.
                if same && file.exists() || !file.exists() && !key.starts_with(&today) {
                    continue;
                }
                let csv = gunzip(&dbx.download(&part.path)?).map_err(|e| format!("A file in Dropbox can't be unpacked ({e})."))?;
                write(&file, &joined(csv, &fs::read(&file).unwrap_or_default()))?;
            }
        }
        // From here on the other PC knows to stop.
        let saved = self.lock().saved.clone();
        dbx.upload(&format!("{ROOT}/status.json"), &status(&saved, now, &self.version))?;
        self.change(|s| {
            s.parts = theirs;
            s.claimed = true;
        })
    }

    /// Sends every file that changed, then the list of them, then the note for the phone.
    fn send(&self, dbx: &Dropbox, now: i64) -> Result<(), String> {
        let places = self.lock().saved.places.clone();
        let oldest = time::day(now - KEEP_LOCAL_DAYS * 24 * HOUR);
        for t in TABLES {
            for dir in list(&self.dir.join(t.name)) {
                let Some(place) = name(&dir).parse::<i64>().ok() else { continue };
                for file in list(&dir) {
                    let Some(day) = name(&file).strip_suffix(".csv").map(String::from) else { continue };
                    let csv = fs::read(&file).map_err(disk)?;
                    let (key, fp) = (format!("{day}_{place}"), hex(&csv));
                    let before = self.lock().saved.parts.get(t.name).and_then(|p| p.get(&key)).cloned();
                    if before.as_ref().is_some_and(|p| p.fp == fp) {
                        if day < oldest {
                            let _ = fs::remove_file(&file);
                        }
                        continue;
                    }
                    let spot = places.iter().find(|p| p.id == place).map(|p| (p.lat, p.lon)).or(before.map(|p| (p.lat, p.lon)));
                    let Some((lat, lon)) = spot else { continue };
                    let gz = gzip(&csv).map_err(disk)?;
                    let path = format!("{ROOT}/data/{}/{place}/{day}.csv.gz", t.name);
                    dbx.upload(&path, &gz)?;
                    // Every line but the header. A file emptied by something else has none.
                    let rows = (csv.iter().filter(|b| **b == b'\n').count() as u64).saturating_sub(1);
                    let part = Part { path, place, lat, lon, rows, fp, bytes: gz.len() as u64, at: now * 1000 };
                    self.change(|s| s.parts.entry(t.name.into()).or_default().insert(key, part))?;
                }
            }
        }
        let saved = self.lock().saved.clone();
        dbx.upload(&format!("{ROOT}/manifest.json"), &manifest(&saved, now, &self.version))?;
        Ok(dbx.upload(&format!("{ROOT}/status.json"), &status(&saved, now, &self.version))?)
    }

    // ---- Recording ----

    fn record(&self, client: &Client, p: &Place, now: i64, fetched: &BTreeMap<String, i64>, trouble: &mut Vec<String>) -> Result<(), String> {
        let due = |what: &str, every: i64| {
            let last = fetched.get(&format!("{}/{what}", p.id)).copied().unwrap_or(0);
            last > now || now - last >= every - SLACK_S
        };
        let (lat, lon) = (p.lat, p.lon);

        if due("forecast", HOUR) {
            let got = ask(client, "Open-Meteo", self.hosts.forecast.clone() + &weather::forecast_path(lat, lon), None);
            let got = got.map_err(|e| trouble.push(e)).ok();
            if let Some(f) = got.and_then(|v| weather::parse_forecast(&v, p.id, now)) {
                self.add(&FORECAST_HOUR, p.id, now, &f.hours)?;
                self.add(&FORECAST_DAY, p.id, now, &f.days)?;
                if p.sources {
                    self.add(&SOURCE_HOUR, p.id, now, &weather::source_rows(&f.main, p.id, now))?;
                }
                self.fetched(p, "forecast", now)?;
                self.keep(lat, lon, weather::MAIN, now, Ok(f.main));
            }
        }
        if !p.sources {
            return Ok(());
        }
        for (what, every) in every_source().into_iter().filter(|(what, _)| what != weather::MAIN) {
            if !due(&what, every) {
                continue;
            }
            match self.source(client, &what, lat, lon) {
                Ok(hours) => {
                    self.add(&SOURCE_HOUR, p.id, now, &weather::source_rows(&hours, p.id, now))?;
                    self.fetched(p, &what, now)?;
                    self.keep(lat, lon, &what, now, Ok(hours));
                }
                Err(e) => trouble.push(e),
            }
        }
        Ok(())
    }

    /// One of [`every_source`] for a spot: what it says now.
    fn source(&self, client: &Client, what: &str, lat: f64, lon: f64) -> Result<Vec<SourceHour>, String> {
        let h = &self.hosts;
        match what {
            weather::MAIN => {
                let v = ask(client, "Open-Meteo", h.forecast.clone() + &weather::forecast_path(lat, lon), None)?;
                Ok(weather::parse_forecast(&v, 0, 0).map(|f| f.main).unwrap_or_default())
            }
            "models" => {
                let url = |safe| h.forecast.clone() + &weather::models_path(lat, lon, safe);
                Ok(weather::parse_models(&ask(client, "Open-Meteo", url(false), Some(url(true)))?))
            }
            weather::METNO => Ok(weather::parse_metno(&ask(client, "MET Norway", h.metno.clone() + &weather::metno_path(lat, lon), None)?)),
            _ => {
                let e = what.trim_start_matches("ens_");
                let url = |safe| h.ensemble.clone() + &weather::ensemble_path(lat, lon, e, safe);
                Ok(weather::parse_ensemble(&ask(client, "Open-Meteo's ensembles", url(false), Some(url(true)))?, e))
            }
        }
    }

    // ---- How sure each hour is ----

    fn answers(&self) -> MutexGuard<'_, BTreeMap<(String, String), Answer>> {
        self.latest.lock().unwrap_or_else(|e| e.into_inner())
    }

    /// Notes a source's answer, or that it gave none: then the one before stays.
    fn keep(&self, lat: f64, lon: f64, what: &str, now: i64, got: Result<Vec<SourceHour>, String>) {
        let mut all = self.answers();
        all.retain(|_, a| (0..=TOO_OLD_S).contains(&(now - a.tried_at)));
        let a = all.entry((spot(lat, lon), what.into())).or_default();
        a.tried_at = now;
        match got {
            Ok(hours) => *a = Answer { at: now, tried_at: now, trouble: None, hours },
            Err(e) => a.trouble = Some(e),
        }
    }

    /// How sure each of the next hours is at a place, from every source. Only fetches what is due, so it
    /// can be asked often. `weights` are the phone's for this place, or empty.
    pub fn confidence(&self, lat: f64, lon: f64, weights: &[Weight], now: i64) -> Result<Confidence, String> {
        let _asking = self.asking.lock().unwrap_or_else(|e| e.into_inner());
        let here = spot(lat, lon);
        let due: Vec<String> = {
            let all = self.answers();
            every_source().into_iter().filter(|(what, every)| {
                let Some(a) = all.get(&(here.clone(), what.clone())) else { return true };
                let wait = if a.trouble.is_some() { ASK_AGAIN_S } else { every - SLACK_S };
                // A time in the future means the clock was changed.
                !(a.tried_at..a.tried_at + wait).contains(&now)
            }).map(|(what, _)| what).collect()
        };
        if !due.is_empty() {
            let client = self.hosts.client(&self.version)?;
            // All at once: someone is waiting for this.
            let got: Vec<_> = std::thread::scope(|s| {
                let asked: Vec<_> = due.iter().map(|what| s.spawn(|| self.source(&client, what, lat, lon))).collect();
                asked.into_iter().map(|t| t.join().unwrap_or_else(|_| Err("A source's answer couldn't be read.".into()))).collect()
            });
            for (what, got) in due.iter().zip(got) {
                self.keep(lat, lon, what, now, got);
            }
        }
        let all = self.answers();
        let mine: Vec<&Answer> = all.iter().filter(|((at, _), _)| *at == here).map(|(_, a)| a).collect();
        let mut trouble: Vec<&str> = mine.iter().filter_map(|a| a.trouble.as_deref()).collect();
        trouble.sort();
        trouble.dedup();
        let used: Vec<&Answer> = mine.iter().copied().filter(|a| !a.hours.is_empty() && now - a.at <= TOO_OLD_S).collect();
        let latest: Vec<SourceHour> = used.iter().flat_map(|a| a.hours.iter().cloned()).collect();
        let names: std::collections::BTreeSet<&str> = latest.iter().map(|h| h.source.as_str()).collect();
        Ok(Confidence {
            hours: confidence::hours(&latest, weights, now),
            sources: names.len(),
            at: used.iter().map(|a| a.at).min().unwrap_or(0),
            trouble: (!trouble.is_empty()).then(|| trouble.join(" ")),
        })
    }

    fn fetched(&self, p: &Place, what: &str, now: i64) -> Result<(), String> {
        self.change(|s| s.fetched.insert(format!("{}/{what}", p.id), now)).map(|_| ())
    }

    fn file(&self, table: &str, place: i64, day: &str) -> PathBuf {
        self.dir.join(table).join(place.to_string()).join(format!("{day}.csv"))
    }

    /// Adds rows to the day's file. It is replaced in one step, so it is never left half written.
    fn add(&self, t: &Table, place: i64, now: i64, rows: &str) -> Result<(), String> {
        if rows.is_empty() {
            return Ok(());
        }
        let file = self.file(t.name, place, &time::day(now));
        let mut csv = match fs::read(&file) {
            Ok(b) => b,
            Err(e) if e.kind() == std::io::ErrorKind::NotFound => weather::header(t).into_bytes(),
            Err(e) => return Err(disk(e)),
        };
        csv.extend_from_slice(rows.as_bytes());
        write(&file, &csv)
    }
}

/// The places to record: all but the phone's selected one, which it keeps up to date itself.
fn places(now: &Value) -> Vec<Place> {
    let selected = now["selectedPlaceId"].as_i64();
    now["places"].as_array().into_iter().flatten().filter_map(|p| {
        let id = p["id"].as_i64().filter(|id| Some(*id) != selected)?;
        Some(Place {
            id,
            name: p["name"].as_str().unwrap_or("").into(),
            lat: p["lat"].as_f64()?,
            lon: p["lon"].as_f64()?,
            sources: p["savesSources"].as_bool().unwrap_or(false),
        })
    }).collect()
}

/// The id of the PC that records now, if any ever did.
fn owner(dbx: &Dropbox) -> Result<Option<String>, String> {
    match dbx.download(&format!("{ROOT}/status.json")) {
        Ok(b) => Ok(serde_json::from_slice::<Value>(&b).ok().and_then(|v| v["recorder"].as_str().map(String::from))),
        Err(Trouble::NotFound) => Ok(None),
        Err(e) => Err(e.into()),
    }
}

/// All of `csv`, then the lines of `more` it doesn't have yet.
fn joined(mut csv: Vec<u8>, more: &[u8]) -> Vec<u8> {
    let new: Vec<u8> = {
        let have: std::collections::HashSet<&[u8]> = csv.split_inclusive(|b| *b == b'\n').collect();
        more.split_inclusive(|b| *b == b'\n').filter(|l| !have.contains(l)).flatten().copied().collect()
    };
    csv.extend(new);
    csv
}

/// For each place, `forecastAt` is when its forecast was last recorded: what the phone goes by.
fn status(s: &Saved, now: i64, version: &str) -> Vec<u8> {
    let places: Vec<Value> = s.places.iter().map(|p| {
        let at = s.fetched.get(&format!("{}/forecast", p.id)).copied().unwrap_or(0) * 1000;
        json!({ "id": p.id, "lat": p.lat, "lon": p.lon, "sources": p.sources, "forecastAt": at })
    }).collect();
    json!({ "version": 1, "recorder": s.id, "active": s.on, "seenAt": now * 1000, "appVersion": version, "places": places }).to_string().into_bytes()
}

fn manifest(s: &Saved, now: i64, version: &str) -> Vec<u8> {
    let none = BTreeMap::new();
    let tables: serde_json::Map<String, Value> = TABLES.iter().map(|t| {
        let columns: Vec<Value> = t.columns.iter().map(|(name, kind)| json!({ "name": name, "type": kind })).collect();
        (t.name.into(), json!({ "grain": "day", "timeColumn": t.time_column, "columns": columns, "parts": s.parts.get(t.name).unwrap_or(&none) }))
    }).collect();
    json!({ "version": 1, "generatedAt": now * 1000, "appVersion": version, "tables": tables }).to_string().into_bytes()
}

// ---- Files on this PC ----

fn disk(e: std::io::Error) -> String {
    format!("Couldn't use this PC's disk ({e}).")
}

fn write(file: &Path, bytes: &[u8]) -> Result<(), String> {
    let go = || {
        fs::create_dir_all(file.parent().unwrap_or(Path::new(".")))?;
        let part = file.with_extension("part");
        fs::write(&part, bytes)?;
        fs::rename(&part, file)
    };
    go().map_err(disk)
}

fn list(dir: &Path) -> Vec<PathBuf> {
    let mut out: Vec<PathBuf> = fs::read_dir(dir).into_iter().flatten().flatten().map(|e| e.path()).collect();
    out.sort();
    out
}

fn name(p: &Path) -> &str {
    p.file_name().and_then(|n| n.to_str()).unwrap_or("")
}
