//! Finding, fetching and checking new versions of the Windows app. No window code here, so it can be
//! tested anywhere. The only requests made are for the list of releases and for the installer.
//!
//! The repository also publishes the Android app: most releases hold an APK, and only those that
//! changed the Windows app hold an installer too. Releases without an installer are skipped.

use std::fs;
use std::io::{Read, Write};
use std::path::{Path, PathBuf};
use std::sync::{Mutex, MutexGuard};
use std::time::{Duration, SystemTime, UNIX_EPOCH};

use serde::{Deserialize, Serialize};
use serde_json::Value;
use sha2::{Digest, Sha256};

const REPO: &str = "Nichevo/weathertrack";
pub const RELEASES_PAGE: &str = "https://github.com/Nichevo/weathertrack/releases";
const LOOK_EVERY_MS: u64 = 6 * 3600 * 1000;
const RETRY_AFTER_MS: u64 = 30 * 60 * 1000;
const STATE_FILE: &str = "updates.json";
const MAX_INSTALLER_BYTES: u64 = 500 * 1024 * 1024;

pub fn now_ms() -> u64 {
    SystemTime::now().duration_since(UNIX_EPOCH).map_or(0, |d| d.as_millis() as u64)
}

/// Three numbers, compared as numbers: 1.10.0 is newer than 1.9.0.
#[derive(Clone, Copy, Debug, PartialEq, Eq, PartialOrd, Ord)]
pub struct Version(u64, u64, u64);

impl Version {
    pub fn parse(s: &str) -> Option<Version> {
        let mut n = s.split('.').map(|p| {
            if !p.is_empty() && p.bytes().all(|b| b.is_ascii_digit()) { p.parse::<u64>().ok() } else { None }
        });
        let v = Version(n.next()??, n.next()??, n.next()??);
        n.next().is_none().then_some(v)
    }
}

/// A release that holds a Windows installer.
#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Release {
    pub version: String,
    pub what: String,
    pub published_at: String,
    pub url: String,
    pub size: u64,
    pub sha256: String,
}

impl Release {
    fn number(&self) -> Version {
        Version::parse(&self.version).unwrap_or(Version(0, 0, 0))
    }
}

/// Where versions come from: GitHub, or a stand-in on this machine for tests.
#[derive(Clone, Debug)]
pub struct Source {
    list_url: String,
    download_prefix: String,
    pub stand_in: bool,
}

impl Source {
    pub fn github() -> Source {
        Source {
            list_url: format!("https://api.github.com/repos/{REPO}/releases?per_page=100"),
            download_prefix: format!("https://github.com/{REPO}/releases/download/"),
            stand_in: false,
        }
    }

    /// A stand-in, only from `http://127.0.0.1:<port>`. Anything else gives None.
    pub fn stand_in(address: &str) -> Option<Source> {
        let port: u16 = address.strip_prefix("http://127.0.0.1:")?.parse().ok()?;
        let base = format!("http://127.0.0.1:{port}");
        Some(Source { list_url: format!("{base}/releases"), download_prefix: format!("{base}/download/"), stand_in: true })
    }
}

/// Reads GitHub's list of releases, newest version first, leaving out everything that can't be installed.
pub fn parse_releases(list: &Value, download_prefix: &str) -> Vec<Release> {
    let mut out: Vec<Release> = list.as_array().into_iter().flatten().filter_map(|r| release(r, download_prefix)).collect();
    out.sort_by_key(|r| std::cmp::Reverse(r.number()));
    out
}

fn release(r: &Value, download_prefix: &str) -> Option<Release> {
    if r["draft"].as_bool() != Some(false) || r["prerelease"].as_bool() != Some(false) {
        return None;
    }
    let version = r["tag_name"].as_str()?.strip_prefix('v')?;
    Version::parse(version)?;
    let asset = r["assets"].as_array()?.iter().find(|a| a["name"].as_str().is_some_and(|n| n.ends_with("-setup.exe")))?;
    let url = asset["browser_download_url"].as_str()?;
    if !url.starts_with(download_prefix) {
        return None;
    }
    let sha256 = asset["digest"].as_str()?.strip_prefix("sha256:")?.to_ascii_lowercase();
    if sha256.len() != 64 || !sha256.bytes().all(|b| b.is_ascii_hexdigit()) {
        return None;
    }
    let what = r["body"].as_str().unwrap_or("").lines().next().unwrap_or("").trim();
    Some(Release {
        version: version.into(),
        what: what.chars().take(300).collect(),
        published_at: r["published_at"].as_str().unwrap_or("").into(),
        url: url.into(),
        size: asset["size"].as_u64().filter(|s| (1..=MAX_INSTALLER_BYTES).contains(s))?,
        sha256,
    })
}

/// What is kept between runs, in the app's own settings folder.
#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(default, rename_all = "camelCase")]
struct Saved {
    version: String,
    since: u64,
    previous: Option<String>,
    auto: bool,
    releases: Vec<Release>,
    checked_at: u64,
    failed_at: u64,
}

impl Default for Saved {
    fn default() -> Self {
        Saved { version: String::new(), since: 0, previous: None, auto: true, releases: vec![], checked_at: 0, failed_at: 0 }
    }
}

#[derive(Clone, Debug, PartialEq)]
enum Phase {
    Idle,
    Fetching { percent: u8 },
    /// Downloaded, and its SHA-256 is the published one.
    Ready { file: PathBuf },
    Installing,
}

/// Everything the page needs to draw the "This version" box.
#[derive(Clone, Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct View {
    pub version: String,
    pub since: u64,
    pub previous: Option<String>,
    pub auto: bool,
    pub checked_at: u64,
    /// Versions newer than this one, newest first.
    pub newer: Vec<Release>,
    /// What the last update brought: versions after the previous one, up to this one.
    pub brought: Vec<Release>,
    pub just_updated: bool,
    /// "idle", "fetching", "ready" or "installing".
    pub phase: &'static str,
    pub percent: u8,
    pub page: &'static str,
}

struct State {
    saved: Saved,
    phase: Phase,
    just_updated: bool,
}

pub struct Updater {
    version: String,
    dir: PathBuf,
    source: Source,
    state: Mutex<State>,
}

impl Updater {
    /// Opens the kept state in `dir`, and notes it when the version changed since the last run.
    pub fn open(version: &str, dir: &Path, source: Source) -> Updater {
        let mut saved: Saved =
            fs::read(dir.join(STATE_FILE)).ok().and_then(|b| serde_json::from_slice(&b).ok()).unwrap_or_default();
        let just_updated = !saved.version.is_empty() && saved.version != version;
        let changed = saved.version != version;
        if changed {
            saved.previous = just_updated.then(|| saved.version.clone());
            saved.version = version.into();
            saved.since = now_ms();
        }
        let u = Updater { version: version.into(), dir: dir.into(), source, state: Mutex::new(State { saved, phase: Phase::Idle, just_updated }) };
        if changed {
            u.keep(&u.lock().saved);
        }
        u
    }

    fn lock(&self) -> MutexGuard<'_, State> {
        self.state.lock().unwrap_or_else(|e| e.into_inner())
    }

    /// Best effort: if this can't be written, the app still works and looks again next time.
    fn keep(&self, saved: &Saved) {
        let write = || -> std::io::Result<()> {
            fs::create_dir_all(&self.dir)?;
            let tmp = self.dir.join("updates.json.tmp");
            fs::write(&tmp, serde_json::to_vec_pretty(saved)?)?;
            fs::rename(&tmp, self.dir.join(STATE_FILE))
        };
        if let Err(e) = write() {
            eprintln!("Couldn't keep the update state: {e}");
        }
    }

    fn updates_dir(&self) -> PathBuf {
        self.dir.join("updates")
    }

    /// Empties the updates folder unless an update is under way. False if something couldn't be
    /// deleted yet: the installer that opened this app can still be finishing.
    pub fn clean(&self) -> bool {
        let s = self.lock();
        if s.phase != Phase::Idle {
            return true;
        }
        let dir = self.updates_dir();
        !dir.exists() || fs::remove_dir_all(dir).is_ok()
    }

    pub fn view(&self) -> View {
        let s = self.lock();
        let here = Version::parse(&self.version);
        let previous = s.saved.previous.as_deref().and_then(Version::parse);
        let (phase, percent) = match &s.phase {
            Phase::Idle => ("idle", 0),
            Phase::Fetching { percent } => ("fetching", *percent),
            Phase::Ready { .. } => ("ready", 100),
            Phase::Installing => ("installing", 100),
        };
        View {
            version: self.version.clone(),
            since: s.saved.since,
            previous: s.saved.previous.clone(),
            auto: s.saved.auto,
            checked_at: s.saved.checked_at,
            newer: s.saved.releases.iter().filter(|r| Some(r.number()) > here).cloned().collect(),
            brought: s.saved.releases.iter().filter(|r| previous.is_some() && Some(r.number()) > previous && Some(r.number()) <= here).cloned().collect(),
            just_updated: s.just_updated,
            phase,
            percent,
            page: RELEASES_PAGE,
        }
    }

    /// The "This is now version …" message was shown.
    pub fn seen(&self) {
        self.lock().just_updated = false;
    }

    pub fn set_auto(&self, on: bool) {
        let mut s = self.lock();
        s.saved.auto = on;
        self.keep(&s.saved);
    }

    /// Whether it's time to look by itself: every 6 hours, or half an hour after a failure.
    pub fn due(&self, now: u64) -> bool {
        let s = &self.lock().saved;
        // A time in the future means the clock was changed: look again rather than wait for it.
        let passed = |at: u64, wait: u64| at > now || now - at >= wait;
        s.auto && passed(s.checked_at, LOOK_EVERY_MS) && passed(s.failed_at, RETRY_AFTER_MS)
    }

    fn client(&self) -> Result<reqwest::blocking::Client, String> {
        let b = reqwest::blocking::Client::builder()
            .user_agent(format!("WeatherTrack/{}", self.version))
            // For a blocking client this is the longest wait for any one step, not for the whole download.
            .timeout(Duration::from_secs(30))
            .https_only(!self.source.stand_in);
        let b = if self.source.stand_in { b.no_proxy() } else { b };
        b.build().map_err(|e| format!("Couldn't start the connection to GitHub ({e})."))
    }

    /// Asks for the list of versions and keeps it.
    pub fn look(&self) -> Result<(), String> {
        let got = self.fetch_list();
        let mut s = self.lock();
        match got {
            Ok(list) => {
                s.saved.releases = list;
                s.saved.checked_at = now_ms();
                s.saved.failed_at = 0;
                self.keep(&s.saved);
                Ok(())
            }
            Err(e) => {
                s.saved.failed_at = now_ms();
                self.keep(&s.saved);
                Err(e)
            }
        }
    }

    fn fetch_list(&self) -> Result<Vec<Release>, String> {
        let r = self
            .client()?
            .get(&self.source.list_url)
            .header("Accept", "application/vnd.github+json")
            .send()
            .map_err(|_| "Couldn't reach GitHub. Check the internet connection and try again.".to_string())?;
        match r.status().as_u16() {
            200 => {}
            403 | 429 => return Err("GitHub is limiting requests from this internet connection. Try again in an hour.".into()),
            404 => return Err("GitHub can't find the list of versions.".into()),
            n => return Err(format!("GitHub answered with an error ({n}). Try again later.")),
        }
        let body = r.bytes().map_err(|_| "The connection to GitHub was lost. Try again.".to_string())?;
        let list: Value = serde_json::from_slice(&body).map_err(|_| "GitHub's answer couldn't be read. Try again later.".to_string())?;
        if !list.is_array() {
            return Err("GitHub's answer couldn't be read. Try again later.".into());
        }
        Ok(parse_releases(&list, &self.source.download_prefix))
    }

    /// Downloads and checks the newest version. True when it is ready to install; false when another
    /// click is already doing that. After an error nothing of the download is left.
    pub fn fetch(&self) -> Result<bool, String> {
        {
            let mut s = self.lock();
            if s.phase != Phase::Idle && !matches!(s.phase, Phase::Ready { .. }) {
                return Ok(false);
            }
            s.phase = Phase::Fetching { percent: 0 };
        }
        let got = self.download_newest();
        let mut s = self.lock();
        match got {
            Ok(file) => {
                s.phase = Phase::Ready { file };
                Ok(true)
            }
            Err(e) => {
                let _ = fs::remove_dir_all(self.updates_dir());
                s.phase = Phase::Idle;
                Err(e)
            }
        }
    }

    fn download_newest(&self) -> Result<PathBuf, String> {
        // Asked again, so that the SHA-256 comes straight from GitHub and not from the kept list.
        self.look()?;
        let newest = self.view().newer.into_iter().next().ok_or("There is no newer version any more.")?;

        let dir = self.updates_dir();
        let disk = |e: std::io::Error| format!("Couldn't save the download ({e}).");
        if dir.exists() {
            fs::remove_dir_all(&dir).map_err(disk)?;
        }
        fs::create_dir_all(&dir).map_err(disk)?;
        // The version is three numbers, so this name can't lead anywhere else.
        let done = dir.join(format!("WeatherTrack_{}-setup.exe", newest.version));
        let part = done.with_extension("exe.part");

        let mut r = self.client()?.get(&newest.url).send().map_err(|_| "Couldn't reach GitHub to download it. Check the connection and try again.".to_string())?;
        if !r.status().is_success() {
            return Err(format!("GitHub couldn't send the installer ({}). Try again later.", r.status().as_u16()));
        }
        let mut file = fs::File::create(&part).map_err(disk)?;
        let mut hash = Sha256::new();
        let mut got = 0u64;
        let mut buf = vec![0u8; 64 * 1024];
        loop {
            let n = r.read(&mut buf).map_err(|_| "The download was cut off. Check the connection and try again.".to_string())?;
            if n == 0 {
                break;
            }
            got += n as u64;
            if got > newest.size {
                break;
            }
            hash.update(&buf[..n]);
            file.write_all(&buf[..n]).map_err(disk)?;
            self.lock().phase = Phase::Fetching { percent: (got * 100 / newest.size) as u8 };
        }
        file.sync_all().map_err(disk)?;
        drop(file);
        let sha: String = hash.finalize().iter().map(|b| format!("{b:02x}")).collect();
        if got != newest.size || sha != newest.sha256 {
            return Err("The download isn't the file that was published, so it was deleted. Try again.".into());
        }
        fs::rename(&part, &done).map_err(disk)?;
        Ok(done)
    }

    /// Gives up on a downloaded update, for example because saving failed.
    pub fn cancel(&self) {
        let mut s = self.lock();
        if matches!(s.phase, Phase::Ready { .. }) {
            let _ = fs::remove_dir_all(self.updates_dir());
            s.phase = Phase::Idle;
        }
    }

    /// Starts the downloaded installer with `start`. True if the app should now close; false when
    /// there is nothing ready, or it was already started.
    pub fn install(&self, start: impl FnOnce(&Path) -> std::io::Result<()>) -> Result<bool, String> {
        let mut s = self.lock();
        let Phase::Ready { file } = &s.phase else { return Ok(false) };
        match start(file) {
            Ok(()) => {
                s.phase = Phase::Installing;
                Ok(true)
            }
            Err(e) => {
                let _ = fs::remove_dir_all(self.updates_dir());
                s.phase = Phase::Idle;
                Err(format!("The installer didn't start ({e})."))
            }
        }
    }
}
