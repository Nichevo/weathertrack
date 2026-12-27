//! The rows made from the answers in `data`. The Android app's tests read the same files, so both sides
//! have to agree. After a wanted change, run with `WRITE_ROWS=1` to write new files, and check the Android side.

use std::path::PathBuf;

use serde_json::Value;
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
