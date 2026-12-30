//! The rows made from the answers in `data`. The Android app's tests read the same files, so both sides
//! have to agree. After a wanted change, run with `WRITE_ROWS=1` to write new files, and check the Android side.

use std::path::PathBuf;

use serde_json::{json, Value};
use weathertrack_recorder::confidence::{hours, Weight};
use weathertrack_recorder::weather::*;

const ISSUED: i64 = 1_798_412_656;
const PLACE: i64 = 3;

fn path(name: &str) -> PathBuf {
    [env!("CARGO_MANIFEST_DIR"), "tests", "data", name].iter().collect()
}

fn answer(name: &str) -> Value {
    serde_json::from_slice(&std::fs::read(path(name)).unwrap()).unwrap()
}

fn expect(name: &str, got: String) {
    if std::env::var("WRITE_ROWS").is_ok() {
        std::fs::write(path(name), &got).unwrap();
    }
    // Git on Windows may have changed the line ends.
    assert_eq!(std::fs::read_to_string(path(name)).unwrap().replace("\r\n", "\n"), got, "{name}");
}

#[test]
fn a_forecast_gives_hours_and_days() {
    let f = parse_forecast(&answer("forecast.json"), PLACE, ISSUED).unwrap();
    expect("forecast_hour.csv", header(&FORECAST_HOUR) + &f.hours);
    expect("forecast_day.csv", header(&FORECAST_DAY) + &f.days);
}

#[test]
fn every_source_gives_the_same_kind_of_rows() {
    let main = parse_forecast(&answer("forecast.json"), PLACE, ISSUED).unwrap().main;
    let all = [main, parse_models(&answer("models.json")), parse_ensemble(&answer("ensemble.json"), "gfs025"), parse_metno(&answer("metno.json"))];
    let rows: String = all.iter().map(|h| source_rows(h, PLACE, ISSUED)).collect();
    expect("source_hour.csv", header(&SOURCE_HOUR) + &rows);
    let mut ids: Vec<i64> = rows.lines().map(|l| l.split(',').next().unwrap().parse().unwrap()).collect();
    let n = ids.len();
    ids.sort();
    ids.dedup();
    assert_eq!(ids.len(), n, "row numbers repeat");
    assert!(ids.iter().all(|id| (-(1i64 << 53)..0).contains(id)));
}

#[test]
fn asks_the_same_questions_as_the_phone() {
    let (lat, lon) = (-10.12345, 170.5);
    let urls = [
        format!("https://api.open-meteo.com{}", models_path(lat, lon, false)),
        format!("https://api.open-meteo.com{}", models_path(lat, lon, true)),
        format!("https://ensemble-api.open-meteo.com{}", ensemble_path(lat, lon, ENSEMBLES[1], false)),
        format!("https://ensemble-api.open-meteo.com{}", ensemble_path(lat, lon, ENSEMBLES[1], true)),
        format!("https://api.met.no{}", metno_path(lat, lon)),
    ];
    expect("urls.txt", urls.join("\n") + "\n");
}

#[test]
fn something_else_is_not_a_forecast() {
    assert!(parse_forecast(&serde_json::json!({ "error": true, "reason": "no" }), 1, ISSUED).is_none());
}

/// The phone's weights and what comes out of them. The Android app's test works out the same hours.
#[test]
fn the_same_confidence_as_the_phone() {
    let main = parse_forecast(&answer("forecast.json"), PLACE, ISSUED).unwrap().main;
    let latest = [main, parse_models(&answer("models.json")), parse_ensemble(&answer("ensemble.json"), "gfs025"), parse_metno(&answer("metno.json"))].concat();
    let sources: std::collections::BTreeSet<&str> = latest.iter().map(|h| h.source.as_str()).collect();
    let weights: Vec<Value> = sources.iter().enumerate().map(|(i, s)| {
        let i = i as f64;
        json!({ "source": s, "temp": 0.02 + 0.02 * i, "rain": 0.2 - 0.015 * i, "wind": 0.1, "cloud": 0.05 + 0.01 * i })
    }).collect();
    let got = hours(&latest, &serde_json::from_value::<Vec<Weight>>(json!(weights)).unwrap(), ISSUED);
    let levels: std::collections::BTreeSet<u8> = got.iter().flat_map(|h| h.agree.values().map(|a| a.2)).collect();
    assert_eq!(levels.into_iter().collect::<Vec<_>>(), [1, 2, 3, 4], "the answers should try every level");
    let lines: Vec<String> = got.iter().map(|h| "    ".to_string() + &serde_json::to_string(h).unwrap()).collect();
    let weights: Vec<String> = weights.iter().map(|w| format!("    {w}")).collect();
    expect("confidence.json", format!("{{\n  \"weights\": [\n{}\n  ],\n  \"hours\": [\n{}\n  ]\n}}\n", weights.join(",\n"), lines.join(",\n")));
}

fn source(name: &str, temperature: f64) -> SourceHour {
    SourceHour { source: name.into(), time: ISSUED + 600, temperature: Some(temperature), precipitation: None, rain_chance: None, wind_speed: None, cloud_cover: None }
}

#[test]
fn without_the_phones_weights_every_source_counts_the_same() {
    let four = [source("a", 15.0), source("b", 15.0), source("c", 15.0), source("d", 20.0)];
    let one = |w: Value, s: &[SourceHour]| hours(s, &serde_json::from_value::<Vec<Weight>>(w).unwrap(), ISSUED).remove(0);
    let h = one(json!([]), &four);
    assert_eq!((h.temp, h.agree["temp"], h.n), (Some(16.25), (15.0, 20.0, 2), 4));
    // A poor record makes the odd one out count for little. A new source counts as an average one.
    let h = one(json!([{ "source": "a", "temp": 0.3 }, { "source": "b", "temp": 0.3 }, { "source": "d", "temp": 0.006 }]), &four);
    assert_eq!(h.agree["temp"].2, 4);
    assert!(one(json!([]), &four[..2]).agree.is_empty(), "two sources say too little");
}
