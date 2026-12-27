//! Requests to the weather services and to Dropbox.

use std::io::{Read, Write};
use std::time::{Duration, Instant};

use flate2::{read::GzDecoder, write::GzEncoder, Compression};
use reqwest::blocking::{Client, RequestBuilder, Response};
use serde_json::{json, Value};

/// Where everything is: the real services, or a stand-in on this machine for tests.
#[derive(Clone, Debug)]
pub struct Hosts {
    pub forecast: String,
    pub ensemble: String,
    pub metno: String,
    pub dropbox: String,
    pub dropbox_content: String,
    stand_in: bool,
}

impl Hosts {
    pub fn real() -> Hosts {
        Hosts {
            forecast: "https://api.open-meteo.com".into(),
            ensemble: "https://ensemble-api.open-meteo.com".into(),
            metno: "https://api.met.no".into(),
            dropbox: "https://api.dropboxapi.com".into(),
            dropbox_content: "https://content.dropboxapi.com".into(),
            stand_in: false,
        }
    }

    /// A stand-in, only from `http://127.0.0.1:<port>`. Anything else gives None.
    pub fn stand_in(address: &str) -> Option<Hosts> {
        let port: u16 = address.strip_prefix("http://127.0.0.1:")?.parse().ok()?;
        let at = |name: &str| format!("http://127.0.0.1:{port}/{name}");
        Some(Hosts { forecast: at("forecast"), ensemble: at("ensemble"), metno: at("metno"), dropbox: at("dropbox"), dropbox_content: at("content"), stand_in: true })
    }

    pub fn client(&self, version: &str) -> Result<Client, String> {
        let b = Client::builder()
            // MET Norway asks every app to say what it is. Nothing here is about the person.
            .user_agent(format!("WeatherTrack/{version} (+https://github.com/Nichevo/weathertrack)"))
            .connect_timeout(Duration::from_secs(20))
            .timeout(Duration::from_secs(90))
            .https_only(!self.stand_in);
        let b = if self.stand_in { b.no_proxy() } else { b };
        b.build().map_err(|e| format!("Couldn't start a connection ({e})."))
    }
}

/// A weather service's answer. Err holds the HTTP status, or None if it couldn't be reached.
pub fn get_json(client: &Client, url: &str) -> Result<Value, Option<u16>> {
    let r = client.get(url).send().map_err(|_| None)?;
    if r.status().as_u16() != 200 {
        return Err(Some(r.status().as_u16()));
    }
    let bytes = r.bytes().map_err(|_| None)?;
    serde_json::from_slice(&bytes).map_err(|_| None)
}

/// The page's Dropbox sign-in. Held in memory only; the page hands it over each time the app starts.
#[derive(Clone, PartialEq)]
pub struct SignIn {
    pub key: String,
    pub refresh: String,
}

#[derive(Debug, PartialEq)]
pub enum Trouble {
    NotFound,
    Other(String),
}

impl From<Trouble> for String {
    fn from(t: Trouble) -> String {
        match t {
            Trouble::NotFound => "A file is missing in Dropbox.".into(),
            Trouble::Other(s) => s,
        }
    }
}

pub struct Dropbox<'a> {
    client: &'a Client,
    hosts: &'a Hosts,
    token: String,
}

const UNREACHABLE: &str = "Couldn't reach Dropbox.";

impl<'a> Dropbox<'a> {
    pub fn open(client: &'a Client, hosts: &'a Hosts, s: &SignIn) -> Result<Dropbox<'a>, String> {
        let form = format!("grant_type=refresh_token&refresh_token={}&client_id={}", escape(&s.refresh), escape(&s.key));
        let r = client.post(format!("{}/oauth2/token", hosts.dropbox)).header("Content-Type", "application/x-www-form-urlencoded").body(form)
            .send().map_err(|_| UNREACHABLE)?;
        let status = r.status().as_u16();
        let body: Value = r.bytes().ok().and_then(|b| serde_json::from_slice(&b).ok()).unwrap_or_default();
        if body["error"] == "invalid_grant" {
            return Err("Dropbox has ended this sign-in. Sign out here and sign in again.".into());
        }
        let token = body["access_token"].as_str().filter(|_| status == 200).ok_or(format!("Dropbox didn't answer properly ({status})."))?;
        Ok(Dropbox { client, hosts, token: token.into() })
    }

    /// Sends a request, waiting and trying again when Dropbox is busy.
    fn send(&self, make: impl Fn() -> RequestBuilder) -> Result<Response, Trouble> {
        let started = Instant::now();
        loop {
            let r = make().bearer_auth(&self.token).send().map_err(|_| Trouble::Other(UNREACHABLE.into()))?;
            let status = r.status().as_u16();
            if status == 200 {
                return Ok(r);
            }
            if (status == 429 || status >= 500) && started.elapsed() < Duration::from_secs(60) {
                let wait = r.headers().get("Retry-After").and_then(|v| v.to_str().ok()?.parse().ok()).unwrap_or(3u64);
                std::thread::sleep(Duration::from_secs(wait.min(30)));
                continue;
            }
            let text = r.text().unwrap_or_default();
            return Err(match status {
                409 if text.contains("not_found") => Trouble::NotFound,
                409 if text.contains("insufficient_space") => Trouble::Other("Dropbox is full.".into()),
                401 if text.contains("missing_scope") => Trouble::Other("This sign-in may not write to Dropbox. In the Dropbox App Console, allow files.content.write, then sign out here and sign in again.".into()),
                _ => Trouble::Other(format!("Dropbox answered with an error ({status}).")),
            });
        }
    }

    pub fn download(&self, path: &str) -> Result<Vec<u8>, Trouble> {
        let r = self.send(|| {
            self.client.post(format!("{}/2/files/download", self.hosts.dropbox_content)).header("Dropbox-API-Arg", json!({ "path": path }).to_string())
        })?;
        r.bytes().map(|b| b.to_vec()).map_err(|_| Trouble::Other(UNREACHABLE.into()))
    }

    pub fn upload(&self, path: &str, bytes: &[u8]) -> Result<(), Trouble> {
        self.send(|| {
            self.client.post(format!("{}/2/files/upload", self.hosts.dropbox_content))
                .header("Dropbox-API-Arg", json!({ "path": path, "mode": "overwrite", "mute": true }).to_string())
                .header("Content-Type", "application/octet-stream").body(bytes.to_vec())
        }).map(|_| ())
    }
}

fn escape(s: &str) -> String {
    s.bytes().map(|b| if b.is_ascii_alphanumeric() || b"-._~".contains(&b) { (b as char).to_string() } else { format!("%{b:02X}") }).collect()
}

pub fn gzip(bytes: &[u8]) -> std::io::Result<Vec<u8>> {
    let mut e = GzEncoder::new(vec![], Compression::default());
    e.write_all(bytes)?;
    e.finish()
}

pub fn gunzip(bytes: &[u8]) -> std::io::Result<Vec<u8>> {
    let mut out = vec![];
    GzDecoder::new(bytes).read_to_end(&mut out)?;
    Ok(out)
}
