//! How sure each value is, hour by hour: every source blended by its weight, and how closely they agree.
//! The same sums as `Sources.blend` and `Agreement` in the Android app, whose tests read this crate's
//! `tests/data/confidence.json` too, so a source or a cut-off changed on one side only is noticed.

use std::collections::BTreeMap;

use serde::{Deserialize, Serialize};

use crate::weather::SourceHour;

const HOUR: i64 = 3600;
/// Hours worked out. The page shows 48, and an hour's rain is in the entry of the hour after it.
pub const HOURS: i64 = 50;
const MIN_SOURCES: usize = 3;

/// What a source counts for in the blend. The phone works these out from each source's record at the place.
#[derive(Clone, Debug, Deserialize)]
pub struct Weight {
    pub source: String,
    pub temp: Option<f64>,
    pub rain: Option<f64>,
    pub wind: Option<f64>,
    pub cloud: Option<f64>,
}

/// One hour, with the names it has in the phone's now.json.
#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub struct Hour {
    pub t: i64,
    pub temp: Option<f64>,
    pub chance: Option<f64>,
    #[serde(rename = "chanceLow")]
    pub chance_low: Option<f64>,
    #[serde(rename = "chanceHigh")]
    pub chance_high: Option<f64>,
    pub n: usize,
    pub wind: Option<f64>,
    pub cloud: Option<f64>,
    /// Lowest, highest and level (1 to 4) for `temp`, `rain`, `wind` and `cloud`. Rain is for the hour ending at `t`.
    pub agree: BTreeMap<String, (f64, f64, u8)>,
}

struct Measure {
    name: &'static str,
    value: fn(&SourceHour) -> Option<f64>,
    weight: fn(&Weight) -> Option<f64>,
    /// The largest weighted spread for levels 4, 3 and 2, in the value's own unit.
    cuts: [f64; 3],
}

const MEASURES: [Measure; 4] = [
    Measure { name: "temp", value: |h| h.temperature, weight: |w| w.temp, cuts: [0.8, 1.5, 2.5] },
    Measure { name: "rain", value: |h| h.rain_chance, weight: |w| w.rain, cuts: [8.0, 18.0, 30.0] },
    Measure { name: "wind", value: |h| h.wind_speed, weight: |w| w.wind, cuts: [3.0, 5.0, 8.0] },
    Measure { name: "cloud", value: |h| h.cloud_cover, weight: |w| w.cloud, cuts: [12.0, 22.0, 32.0] },
];

fn rounded(v: f64, to: f64) -> f64 {
    (v * to).round_ties_even() / to
}

struct Together {
    mean: f64,
    low: f64,
    high: f64,
    level: Option<u8>,
}

/// Values with their weights. None if nothing counts.
fn together(values: &[(f64, f64)], cuts: [f64; 3]) -> Option<Together> {
    let total: f64 = values.iter().map(|v| v.1).sum();
    if total <= 0.0 {
        return None;
    }
    let mean = values.iter().map(|v| v.0 * v.1).sum::<f64>() / total;
    let spread = (values.iter().map(|v| (v.0 - mean).powi(2) * v.1).sum::<f64>() / total).sqrt();
    let level = cuts.iter().position(|c| spread <= *c).map_or(1, |i| 4 - i as u8);
    Some(Together {
        mean,
        low: values.iter().map(|v| v.0).fold(f64::INFINITY, f64::min),
        high: values.iter().map(|v| v.0).fold(f64::NEG_INFINITY, f64::max),
        level: (values.len() >= MIN_SOURCES).then_some(level),
    })
}

/// The hours from the one under way on. `latest` holds one forecast per source. A source the phone gave no
/// weight counts as an average one, and with no weights at all they all count the same.
pub fn hours(latest: &[SourceHour], weights: &[Weight], now: i64) -> Vec<Hour> {
    let from = now - HOUR;
    let mut times: BTreeMap<i64, Vec<&SourceHour>> = BTreeMap::new();
    for h in latest.iter().filter(|h| h.time > from && h.time <= from + HOURS * HOUR) {
        times.entry(h.time).or_default().push(h);
    }
    let usual: Vec<f64> = MEASURES.iter().map(|m| {
        let known: Vec<f64> = weights.iter().filter_map(m.weight).collect();
        let mean = known.iter().sum::<f64>() / known.len().max(1) as f64;
        if mean > 0.0 { mean } else { 1.0 }
    }).collect();
    times.into_iter().map(|(t, rows)| {
        let mut out = Hour {
            t, temp: None, chance: None, chance_low: None, chance_high: None, n: rows.len(), wind: None, cloud: None, agree: BTreeMap::new(),
        };
        for (m, usual) in MEASURES.iter().zip(&usual) {
            let values: Vec<(f64, f64)> = rows.iter().filter_map(|h| {
                let weight = weights.iter().find(|w| w.source == h.source).and_then(m.weight).unwrap_or(*usual);
                Some(((m.value)(h)?, weight))
            }).collect();
            let Some(all) = together(&values, m.cuts) else { continue };
            let mean = Some(rounded(all.mean, 100.0));
            match m.name {
                "temp" => out.temp = mean,
                "wind" => out.wind = mean,
                "cloud" => out.cloud = mean,
                _ => {
                    out.chance = mean;
                    out.chance_low = Some(rounded(all.low, 100.0));
                    out.chance_high = Some(rounded(all.high, 100.0));
                }
            }
            if let Some(level) = all.level {
                out.agree.insert(m.name.into(), (rounded(all.low, 10.0), rounded(all.high, 10.0), level));
            }
        }
        out
    }).collect()
}
