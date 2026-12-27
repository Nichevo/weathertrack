//! The little calendar arithmetic the recorder needs. All days are UTC days.

const DAY: i64 = 86_400;

/// Days since 1970-01-01 for a date.
pub fn days_from_civil(y: i64, m: i64, d: i64) -> i64 {
    let y = if m <= 2 { y - 1 } else { y };
    let era = y.div_euclid(400);
    let yoe = y - era * 400;
    let doy = (153 * ((m + 9) % 12) + 2) / 5 + d - 1;
    era * 146_097 + yoe * 365 + yoe / 4 - yoe / 100 + doy - 719_468
}

/// "yyyy-mm-dd" of a time in epoch seconds.
pub fn day(t: i64) -> String {
    let z = t.div_euclid(DAY) + 719_468;
    let era = z.div_euclid(146_097);
    let doe = z - era * 146_097;
    let yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let m = if mp < 10 { mp + 3 } else { mp - 9 };
    let y = yoe + era * 400 + i64::from(m <= 2);
    format!("{y:04}-{m:02}-{:02}", doy - (153 * mp + 2) / 5 + 1)
}

/// Epoch seconds of "2026-12-28T03:00:00Z", the only form MET Norway sends.
pub fn parse_utc(s: &str) -> Option<i64> {
    let (date, clock) = s.strip_suffix('Z')?.split_once('T')?;
    let nums = |s: &str, sep| s.split(sep).map(|p| p.parse::<i64>().ok()).collect::<Option<Vec<_>>>();
    let (d, c) = (nums(date, '-')?, nums(clock, ':')?);
    let ([y, m, d], [h, min, s]) = (d[..].try_into().ok()?, c[..].try_into().ok()?);
    Some(days_from_civil(y, m, d) * DAY + h * 3600 + min * 60 + s)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn dates_go_there_and_back() {
        assert_eq!(day(0), "1970-01-01");
        assert_eq!(day(1_798_412_656), "2026-12-27");
        assert_eq!(parse_utc("2028-02-29T23:59:59Z").map(day).as_deref(), Some("2028-02-29"));
        for n in (0..60_000).step_by(7) {
            assert_eq!(parse_utc(&format!("{}T00:00:00Z", day(n * DAY))), Some(n * DAY));
        }
        assert_eq!(parse_utc("2026-12-28"), None);
    }
}
