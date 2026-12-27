//! What to ask the weather services for, and turning their answers into rows. The rows have the same
//! columns and the same meaning as the phone's own tables (OpenMeteoParser, Sources and Entities in the
//! Android app). `tests/data` holds answers and the rows expected from them; the Android side is tested
//! against the same files, so the two can't drift apart unnoticed.

use serde_json::Value;

use crate::time;

const HOUR: i64 = 3600;
/// Hours ahead kept from each source, as on the phone.
const KEEP_AHEAD_H: i64 = 48;
const WET_MM: f64 = 0.1;

pub const MAIN: &str = "main";
pub const METNO: &str = "metno";
/// Open-Meteo's single-run models. Only the first three are asked for if it no longer knows one of them.
pub const MODELS: [&str; 8] = [
    "ecmwf_ifs025", "gfs_seamless", "icon_seamless", "ukmo_seamless", "gem_seamless", "jma_seamless", "meteofrance_seamless", "cma_grapes_global",
];
pub const MODELS_SAFE: usize = 3;
pub const ENSEMBLES: [&str; 3] = ["ecmwf_ifs025", "gfs025", "icon_seamless"];

pub struct Table {
    pub name: &'static str,
    pub time_column: &'static str,
    /// Name and SQLite type, in file order.
    pub columns: &'static [(&'static str, &'static str)],
}

pub const FORECAST_HOUR: Table = Table {
    name: "forecast_hour",
    time_column: "issued_at",
    columns: &[
        ("pull_id", "INTEGER"), ("place_id", "INTEGER"), ("issued_at", "INTEGER"), ("valid_time", "INTEGER"), ("lead_hours", "INTEGER"),
        ("temperature", "REAL"), ("apparent_temperature", "REAL"), ("precipitation_probability", "REAL"), ("precipitation", "REAL"),
        ("weather_code", "INTEGER"), ("wind_speed", "REAL"), ("wind_gusts", "REAL"), ("wind_direction", "REAL"), ("uv_index", "REAL"),
        ("cloud_cover", "REAL"), ("humidity", "REAL"), ("cloud_cover_low", "REAL"), ("cloud_cover_mid", "REAL"), ("cloud_cover_high", "REAL"),
    ],
};
pub const FORECAST_DAY: Table = Table {
    name: "forecast_day",
    time_column: "issued_at",
    columns: &[
        ("pull_id", "INTEGER"), ("place_id", "INTEGER"), ("issued_at", "INTEGER"), ("date", "TEXT"), ("lead_days", "INTEGER"), ("weather_code", "INTEGER"),
        ("temperature_max", "REAL"), ("temperature_min", "REAL"), ("precipitation_sum", "REAL"), ("precipitation_probability_max", "REAL"),
        ("wind_gusts_max", "REAL"), ("uv_index_max", "REAL"),
    ],
};
pub const SOURCE_HOUR: Table = Table {
    name: "source_hour",
    time_column: "issued_at",
    columns: &[
        ("id", "INTEGER"), ("place_id", "INTEGER"), ("source", "TEXT"), ("issued_at", "INTEGER"), ("time", "INTEGER"), ("temperature", "REAL"),
        ("precipitation", "REAL"), ("rain_chance", "REAL"), ("wind_speed", "REAL"), ("cloud_cover", "REAL"),
    ],
};
pub const TABLES: [&Table; 3] = [&FORECAST_HOUR, &FORECAST_DAY, &SOURCE_HOUR];

// ---- Requests ----

const HOURLY: &str = "temperature_2m,apparent_temperature,precipitation_probability,precipitation,weather_code,wind_speed_10m,wind_gusts_10m,\
wind_direction_10m,uv_index,cloud_cover,relative_humidity_2m,is_day,cloud_cover_low,cloud_cover_mid,cloud_cover_high,shortwave_radiation,\
dew_point_2m,pressure_msl";
const DAILY: &str = "weather_code,temperature_2m_max,temperature_2m_min,precipitation_sum,precipitation_probability_max,wind_gusts_10m_max,\
uv_index_max,sunrise,sunset,et0_fao_evapotranspiration";

/// Everything after the host. Hourly values only for what is kept in rows, so without the phone's 15-minute rain.
pub fn forecast_path(lat: f64, lon: f64) -> String {
    format!("/v1/forecast?latitude={lat:.4}&longitude={lon:.4}&hourly={HOURLY}&daily={DAILY}&forecast_days=7&past_hours=1&timezone=auto&timeformat=unixtime&wind_speed_unit=kmh")
}

/// `safe` is the older, smaller request for when a model or variable is refused.
pub fn models_path(lat: f64, lon: f64, safe: bool) -> String {
    let (models, extra) = if safe { (&MODELS[..MODELS_SAFE], "") } else { (&MODELS[..], ",wind_speed_10m,cloud_cover") };
    format!(
        "/v1/forecast?latitude={lat:.4}&longitude={lon:.4}&hourly=temperature_2m,precipitation,precipitation_probability{extra}&models={}&forecast_days=3&past_hours=1&timezone=GMT&timeformat=unixtime&wind_speed_unit=kmh",
        models.join(",")
    )
}

pub fn ensemble_path(lat: f64, lon: f64, model: &str, safe: bool) -> String {
    let extra = if safe { "" } else { ",wind_speed_10m,cloud_cover" };
    format!("/v1/ensemble?latitude={lat:.4}&longitude={lon:.4}&hourly=temperature_2m,precipitation{extra}&models={model}&forecast_days=3&timezone=GMT&timeformat=unixtime&wind_speed_unit=kmh")
}

pub fn metno_path(lat: f64, lon: f64) -> String {
    format!("/weatherapi/locationforecast/2.0/compact?lat={lat:.3}&lon={lon:.3}")
}

// ---- Answers ----

#[derive(Clone, Debug, PartialEq)]
pub struct SourceHour {
    pub source: String,
    pub time: i64,
    pub temperature: Option<f64>,
    pub precipitation: Option<f64>,
    pub rain_chance: Option<f64>,
    pub wind_speed: Option<f64>,
    pub cloud_cover: Option<f64>,
}

fn numbers(block: &Value, key: &str) -> Option<Vec<Option<f64>>> {
    Some(block[key].as_array()?.iter().map(Value::as_f64).collect())
}

fn times(block: &Value) -> Vec<Option<i64>> {
    numbers(block, "time").unwrap_or_default().into_iter().map(|t| t.map(|t| t as i64)).collect()
}

fn at(v: &Option<Vec<Option<f64>>>, i: usize) -> Option<f64> {
    v.as_ref()?.get(i).copied().flatten()
}

/// A rain chance for a single-run model, from its amount (it either rains in the model or not).
fn chance_from_mm(mm: Option<f64>) -> Option<f64> {
    mm.map(|mm| if mm >= 0.5 { 90.0 } else if mm >= WET_MM { 70.0 } else { 5.0 })
}

pub fn parse_models(root: &Value) -> Vec<SourceHour> {
    let h = &root["hourly"];
    let times = times(h);
    let mut out = vec![];
    for m in MODELS {
        let get = |name: &str| numbers(h, &format!("{name}_{m}"));
        let (t, p, pp, ws, cc) =
            (get("temperature_2m"), get("precipitation"), get("precipitation_probability"), get("wind_speed_10m"), get("cloud_cover"));
        for (i, time) in times.iter().enumerate() {
            let (Some(time), temperature, mm) = (*time, at(&t, i), at(&p, i)) else { continue };
            if temperature.is_none() && mm.is_none() {
                continue;
            }
            out.push(SourceHour {
                source: m.into(), time, temperature, precipitation: mm,
                rain_chance: at(&pp, i).or_else(|| chance_from_mm(mm)), wind_speed: at(&ws, i), cloud_cover: at(&cc, i),
            });
        }
    }
    out
}

/// An ensemble answers with one list per member (precipitation, precipitation_member01, ...).
pub fn parse_ensemble(root: &Value, model: &str) -> Vec<SourceHour> {
    let h = &root["hourly"];
    let members = |name: &str| -> Vec<Option<Vec<Option<f64>>>> {
        let member = format!("{name}_member");
        h.as_object().into_iter().flatten().filter(|(k, _)| *k == name || k.starts_with(&member)).map(|(k, _)| numbers(h, k)).collect()
    };
    let (rain, temp, wind, cloud) = (members("precipitation"), members("temperature_2m"), members("wind_speed_10m"), members("cloud_cover"));
    let values = |m: &[Option<Vec<Option<f64>>>], i: usize| -> Vec<f64> { m.iter().filter_map(|v| at(v, i)).collect() };
    let mean = |v: Vec<f64>| (!v.is_empty()).then(|| v.iter().sum::<f64>() / v.len() as f64);
    times(h).into_iter().enumerate().filter_map(|(i, time)| {
        let mut mm = values(&rain, i);
        if mm.is_empty() {
            return None;
        }
        mm.sort_by(f64::total_cmp);
        Some(SourceHour {
            source: format!("ens_{model}"),
            time: time?,
            temperature: mean(values(&temp, i)),
            precipitation: Some(mm[mm.len() / 2]),
            rain_chance: Some(100.0 * mm.iter().filter(|v| **v >= WET_MM).count() as f64 / mm.len() as f64),
            wind_speed: mean(values(&wind, i)),
            cloud_cover: mean(values(&cloud, i)),
        })
    }).collect()
}

pub fn parse_metno(root: &Value) -> Vec<SourceHour> {
    let series: Vec<(i64, &Value)> = root["properties"]["timeseries"].as_array().into_iter().flatten()
        .filter_map(|e| Some((time::parse_utc(e["time"].as_str()?)?, &e["data"]))).collect();
    let instant = |t: i64, name: &str| series.iter().find(|(at, _)| *at == t).and_then(|(_, d)| d["instant"]["details"][name].as_f64());
    series.iter().filter_map(|(start, data)| {
        let next = data["next_1_hours"]["details"].as_object()?;
        let get = |k: &str| next.get(k).and_then(Value::as_f64);
        let mm = get("precipitation_amount");
        // MET's hour starts at its time; Open-Meteo's ends at it. Temperature, wind and cloud are for the instant.
        let time = start + HOUR;
        Some(SourceHour {
            source: METNO.into(), time, temperature: instant(time, "air_temperature"), precipitation: mm,
            rain_chance: get("probability_of_precipitation").or_else(|| chance_from_mm(mm)),
            wind_speed: instant(time, "wind_speed").map(|v| v * 3.6), cloud_cover: instant(time, "cloud_area_fraction"),
        })
    }).collect()
}

/// Share of the sky covered by low or mid cloud, counting overlap once.
fn blocking(low: Option<f64>, mid: Option<f64>) -> Option<f64> {
    if low.is_none() && mid.is_none() {
        return None;
    }
    let part = |v: Option<f64>| v.unwrap_or(0.0).clamp(0.0, 100.0) / 100.0;
    Some(100.0 * (1.0 - (1.0 - part(low)) * (1.0 - part(mid))))
}

fn sky_code(blocking: f64) -> i64 {
    if blocking < 15.0 { 0 } else if blocking < 40.0 { 1 } else if blocking < 75.0 { 2 } else { 3 }
}

/// The rows of one forecast: hours, days, and the same hours as the source "main".
pub struct Forecast {
    pub hours: String,
    pub days: String,
    pub main: Vec<SourceHour>,
}

/// None if the answer isn't a forecast.
pub fn parse_forecast(root: &Value, place: i64, issued: i64) -> Option<Forecast> {
    let h = &root["hourly"];
    let times = times(h);
    if times.is_empty() {
        return None;
    }
    let get = |name: &str| numbers(h, name);
    let (temp, feels, chance, mm, code) =
        (get("temperature_2m"), get("apparent_temperature"), get("precipitation_probability"), get("precipitation"), get("weather_code"));
    let (wind, gust, dir, uv) = (get("wind_speed_10m"), get("wind_gusts_10m"), get("wind_direction_10m"), get("uv_index"));
    let (cloud, hum, low, mid, high) =
        (get("cloud_cover"), get("relative_humidity_2m"), get("cloud_cover_low"), get("cloud_cover_mid"), get("cloud_cover_high"));
    let id = pull_id(place, issued);
    let mut out = Forecast { hours: String::new(), days: String::new(), main: vec![] };
    for (i, time) in times.iter().enumerate() {
        let Some(time) = *time else { continue };
        // Clear to overcast goes by low and mid cloud only, as on the phone.
        let code = at(&code, i).map(|c| c as i64).map(|c| match blocking(at(&low, i), at(&mid, i)) {
            Some(b) if (0..=3).contains(&c) => sky_code(b),
            _ => c,
        });
        line(&mut out.hours, &[
            int(id), int(place), int(issued), int(time), int(rounded_hours(time - issued)), num(at(&temp, i)), num(at(&feels, i)),
            num(at(&chance, i)), num(at(&mm, i)), code.map(int).unwrap_or_default(), num(at(&wind, i)), num(at(&gust, i)), num(at(&dir, i)),
            num(at(&uv, i)), num(at(&cloud, i)), num(at(&hum, i)), num(at(&low, i)), num(at(&mid, i)), num(at(&high, i)),
        ]);
        out.main.push(SourceHour {
            source: MAIN.into(), time, temperature: at(&temp, i), precipitation: at(&mm, i), rain_chance: at(&chance, i),
            wind_speed: at(&wind, i), cloud_cover: at(&cloud, i),
        });
    }

    let d = &root["daily"];
    let offset = root["utc_offset_seconds"].as_f64().unwrap_or(0.0) as i64;
    let local_day = |t: i64| (t + offset).div_euclid(24 * HOUR);
    let get = |name: &str| numbers(d, name);
    let (code, max, min, sum) = (get("weather_code"), get("temperature_2m_max"), get("temperature_2m_min"), get("precipitation_sum"));
    let (chance, gust, uv) = (get("precipitation_probability_max"), get("wind_gusts_10m_max"), get("uv_index_max"));
    for (i, start) in self::times(d).into_iter().enumerate() {
        let Some(start) = start else { continue };
        let day = local_day(start);
        let code = at(&code, i).map(|c| c as i64).map(|c| {
            // Daytime hours (9 am to 5 pm) decide between clear and overcast.
            let sky: Vec<f64> = times.iter().enumerate().filter_map(|(j, t)| {
                let t = (*t)? - 1800;
                let hour = (t + offset).rem_euclid(24 * HOUR) / HOUR;
                if local_day(t) == day && (9..=17).contains(&hour) { blocking(at(&low, j), at(&mid, j)) } else { None }
            }).collect();
            if (0..=3).contains(&c) && sky.len() >= 4 { sky_code(sky.iter().sum::<f64>() / sky.len() as f64) } else { c }
        });
        line(&mut out.days, &[
            int(id), int(place), int(issued), time::day(start + offset), int(day - local_day(issued)), code.map(int).unwrap_or_default(),
            num(at(&max, i)), num(at(&min, i)), num(at(&sum, i)), num(at(&chance, i)), num(at(&gust, i)), num(at(&uv, i)),
        ]);
    }
    Some(out)
}

/// The rows kept from one source's answer: from an hour before it was fetched to two days ahead.
pub fn source_rows(hours: &[SourceHour], place: i64, issued: i64) -> String {
    let mut out = String::new();
    for h in hours.iter().filter(|h| (issued - HOUR..=issued + KEEP_AHEAD_H * HOUR).contains(&h.time)) {
        line(&mut out, &[
            int(source_row_id(&h.source, place, issued, h.time)), int(place), h.source.clone(), int(issued), int(h.time), num(h.temperature),
            num(h.precipitation), num(h.rain_chance), num(h.wind_speed), num(h.cloud_cover),
        ]);
    }
    out
}

// ---- Row numbers ----
// The phone numbers its own rows from 1 up. The PC's are negative, so the two never meet, and always the
// same for the same row, so fetching a file twice adds nothing.

pub fn pull_id(place: i64, issued: i64) -> i64 {
    -(issued * 10_000 + place.rem_euclid(10_000))
}

fn source_row_id(source: &str, place: i64, issued: i64, time: i64) -> i64 {
    let ens = source.strip_prefix("ens_").and_then(|m| ENSEMBLES.iter().position(|e| *e == m)).map(|i| 30 + i);
    let n = ens.or_else(|| MODELS.iter().position(|m| *m == source).map(|i| 10 + i)).unwrap_or(usize::from(source == METNO)) as i64;
    // Stays below 2^53, so the page can show it exactly.
    -((((issued - 1_700_000_000) * 1000 + place.rem_euclid(1000)) * 50 + n) * 100 + (time - issued).div_euclid(HOUR) + 2)
}

// ---- CSV ----

/// The nearest whole hour, halves up, as the phone rounds.
fn rounded_hours(seconds: i64) -> i64 {
    (seconds + HOUR / 2).div_euclid(HOUR)
}

fn int(v: i64) -> String {
    v.to_string()
}

fn num(v: Option<f64>) -> String {
    v.map(|v| v.to_string()).unwrap_or_default()
}

/// No value here ever holds a comma, quote or line break.
fn line(out: &mut String, cells: &[String]) {
    out.push_str(&cells.join(","));
    out.push('\n');
}

pub fn header(t: &Table) -> String {
    let mut out = String::new();
    line(&mut out, &t.columns.iter().map(|c| c.0.to_string()).collect::<Vec<_>>());
    out
}
