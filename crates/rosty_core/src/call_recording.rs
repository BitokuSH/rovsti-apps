//! Rules for recorded phone calls: what a file is called, which files the
//! user's limits delete, and which call a recording belongs to.
//!
//! The audio, the files and the settings are the platform's. A file name never
//! holds a phone number, because it is what a shared recording shows.

use serde::{Deserialize, Serialize};

use crate::call_log_query::local_date;
use crate::phone_number::PhoneNumber;

/// A recording belongs to a call that started within this many ms of its call
/// time. Both come from Telecom's creation time, so this is only slack; it is
/// short enough to tell a redial from the call before it.
pub const MATCH_WINDOW_MS: i64 = 15_000;

const DAY_MS: i64 = 86_400_000;

/// One recording on the phone.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct Recording {
    /// The file name without its extension: the id of the recording.
    pub name: String,
    /// The other party as Telecom gave it; empty for a withheld number.
    #[serde(default)]
    pub number: String,
    /// When the call started, ms since the epoch.
    pub call_ms: i64,
    #[serde(default)]
    pub size_bytes: u64,
}

/// The user's limits. `None` means no limit.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct Limits {
    #[serde(default)]
    pub keep_days: Option<u32>,
    #[serde(default)]
    pub max_bytes: Option<u64>,
}

/// What the limits delete.
#[derive(Clone, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct Plan {
    /// The recordings to delete, oldest first.
    pub delete: Vec<String>,
    /// Bytes left once they are gone.
    pub kept_bytes: u64,
}

/// One call, or a Recents row of several calls to one number.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct CallSpan {
    #[serde(default)]
    pub number: String,
    pub first_ms: i64,
    pub last_ms: i64,
}

/// `call-20260921-171320-in`, in local time, with `-2`, `-3`… when `taken`
/// already has it.
pub fn file_name(started_ms: i64, tz_offset_s: i32, incoming: bool, taken: &[String]) -> String {
    let (date, time) = local_date(started_ms, tz_offset_s);
    let seconds = started_ms.div_euclid(1000).rem_euclid(60);
    let direction = if incoming { "in" } else { "out" };
    let base = format!(
        "call-{}-{}{seconds:02}-{direction}",
        date.replace('-', ""),
        time.replace(':', ""),
    );
    if !taken.contains(&base) {
        return base;
    }
    (2_u32..)
        .map(|n| format!("{base}-{n}"))
        .find(|name| !taken.contains(name))
        .unwrap_or(base)
}

/// Which recordings `limits` delete at `now_ms`: those past their days, then
/// the oldest until the rest fit. `newest_kept` names a recording that was just
/// saved: it stays even when it is larger than the limit by itself.
pub fn plan(
    recordings: &[Recording],
    limits: Limits,
    now_ms: i64,
    newest_kept: Option<&str>,
) -> Plan {
    let mut by_age: Vec<&Recording> = recordings.iter().collect();
    by_age.sort_by(|a, b| (a.call_ms, &a.name).cmp(&(b.call_ms, &b.name)));
    let oldest_allowed = limits
        .keep_days
        .map(|days| now_ms.saturating_sub(i64::from(days) * DAY_MS));
    let mut kept_bytes = by_age
        .iter()
        .fold(0_u64, |sum, r| sum.saturating_add(r.size_bytes));
    let mut delete = Vec::new();
    for recording in by_age {
        if newest_kept == Some(recording.name.as_str()) {
            continue;
        }
        let too_old = oldest_allowed.is_some_and(|limit| recording.call_ms < limit);
        let too_much = limits.max_bytes.is_some_and(|limit| kept_bytes > limit);
        if too_old || too_much {
            kept_bytes = kept_bytes.saturating_sub(recording.size_bytes);
            delete.push(recording.name.clone());
        }
    }
    Plan { delete, kept_bytes }
}

/// For each call, the names of its recordings, oldest first. A withheld number
/// has nothing to compare, so there the time alone decides.
pub fn for_calls(recordings: &[Recording], calls: &[CallSpan]) -> Vec<Vec<String>> {
    let parsed: Vec<(&Recording, Option<PhoneNumber>)> =
        recordings.iter().map(|r| (r, parse(&r.number))).collect();
    calls
        .iter()
        .map(|call| {
            let wanted = parse(&call.number);
            let from = call.first_ms.saturating_sub(MATCH_WINDOW_MS);
            let to = call.last_ms.saturating_add(MATCH_WINDOW_MS);
            let mut found: Vec<&Recording> = parsed
                .iter()
                .filter(|(r, _)| (from..=to).contains(&r.call_ms))
                .filter(|(_, number)| match (number, &wanted) {
                    (Some(a), Some(b)) => a.matches(b),
                    (None, None) => true,
                    _ => false,
                })
                .map(|(r, _)| *r)
                .collect();
            found.sort_by(|a, b| (a.call_ms, &a.name).cmp(&(b.call_ms, &b.name)));
            found.into_iter().map(|r| r.name.clone()).collect()
        })
        .collect()
}

fn parse(raw: &str) -> Option<PhoneNumber> {
    PhoneNumber::parse(raw.trim()).ok()
}

#[cfg(test)]
mod tests {
    use super::*;

    /// 2026-09-21T14:13:20Z.
    const NOW: i64 = 1_790_000_000_000;

    fn rec(name: &str, number: &str, call_ms: i64, size_bytes: u64) -> Recording {
        Recording {
            name: name.into(),
            number: number.into(),
            call_ms,
            size_bytes,
        }
    }

    fn call(number: &str, first_ms: i64, last_ms: i64) -> CallSpan {
        CallSpan {
            number: number.into(),
            first_ms,
            last_ms,
        }
    }

    #[test]
    fn a_name_is_local_time_and_direction() {
        assert_eq!(file_name(NOW, 10_800, true, &[]), "call-20260921-171320-in");
        assert_eq!(file_name(NOW, 0, false, &[]), "call-20260921-141320-out");
    }

    #[test]
    fn a_taken_name_gets_a_counter() {
        let first = file_name(NOW, 0, true, &[]);
        let second = file_name(NOW, 0, true, std::slice::from_ref(&first));
        assert_eq!(second, format!("{first}-2"));
        assert_eq!(
            file_name(NOW, 0, true, &[first.clone(), second]),
            format!("{first}-3")
        );
    }

    #[test]
    fn no_limits_delete_nothing() {
        let all = [rec("a", "", 0, 10), rec("b", "", NOW, 5)];
        let plan = plan(&all, Limits::default(), NOW, None);
        assert_eq!(plan.delete, Vec::<String>::new());
        assert_eq!(plan.kept_bytes, 15);
    }

    #[test]
    fn days_delete_what_is_older() {
        let all = [
            rec("edge", "", NOW - 30 * DAY_MS, 1),
            rec("old", "", NOW - 30 * DAY_MS - 1, 1),
            rec("new", "", NOW, 1),
        ];
        let limits = Limits {
            keep_days: Some(30),
            max_bytes: None,
        };
        assert_eq!(plan(&all, limits, NOW, None).delete, ["old"]);
    }

    #[test]
    fn size_deletes_the_oldest_until_the_rest_fit() {
        let all = [
            rec("c", "", 3, 40),
            rec("a", "", 1, 40),
            rec("b", "", 2, 40),
        ];
        let limits = Limits {
            keep_days: None,
            max_bytes: Some(80),
        };
        let plan = plan(&all, limits, NOW, None);
        assert_eq!(plan.delete, ["a"]);
        assert_eq!(plan.kept_bytes, 80);
    }

    #[test]
    fn the_recording_just_saved_stays() {
        let all = [rec("a", "", 1, 40), rec("huge", "", 2, 500)];
        let limits = Limits {
            keep_days: Some(1),
            max_bytes: Some(100),
        };
        let plan = plan(&all, limits, NOW, Some("huge"));
        assert_eq!(plan.delete, ["a"]);
        assert_eq!(plan.kept_bytes, 500);
    }

    #[test]
    fn a_recording_finds_its_call_by_number_and_time() {
        let all = [
            rec("second", "+905321234567", NOW + 60_000, 0),
            rec("first", "0532 123 45 67", NOW + 200, 0),
            rec("other", "+902125550102", NOW, 0),
        ];
        let calls = [
            call("+905321234567", NOW, NOW),
            call("+905321234567", NOW, NOW + 60_000),
            call("+491512345678", NOW, NOW),
        ];
        let found = for_calls(&all, &calls);
        assert_eq!(found[0], ["first"]);
        assert_eq!(found[1], ["first", "second"]);
        assert_eq!(found[2], Vec::<String>::new());
    }

    #[test]
    fn a_withheld_number_matches_a_withheld_call_only() {
        let all = [rec("hidden", "", NOW, 0)];
        let calls = [
            call("", NOW + 900, NOW + 900),
            call("+905321234567", NOW, NOW),
            call("", NOW + MATCH_WINDOW_MS + 1, NOW + MATCH_WINDOW_MS + 1),
        ];
        let found = for_calls(&all, &calls);
        assert_eq!(found[0], ["hidden"]);
        assert!(found[1].is_empty());
        assert!(found[2].is_empty());
    }
}
