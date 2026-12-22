//! Call statistics: totals, per-day and per-week talk time and top people.
//!
//! Both the system call log and the app's own WhatsApp history feed one
//! [`StatCall`] list, so every number is computed by the same code.

use crate::lang::{self, Lang, month_short, pick, weekday_short};
use crate::say;
use std::collections::HashMap;

use crate::{
    call_log::{self, civil_from_days},
    phone_number::PhoneNumber,
    recents::ExtraCall,
    wire::{CallLogEntry, CallLogKind},
};

/// The most calls `top_people` looks at.
const MAX_CALLS: usize = 5000;
const DAY_S: i64 = 86_400;

#[derive(Clone, Copy, Debug, PartialEq, Eq, serde::Serialize, serde::Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum StatDir {
    Incoming,
    Outgoing,
    Missed,
}

#[derive(Clone, Debug, PartialEq, Eq, serde::Serialize, serde::Deserialize)]
pub struct StatCall {
    /// The number as stored (raw).
    pub number: String,
    pub name: Option<String>,
    pub date_ms: i64,
    pub duration_s: u64,
    pub dir: StatDir,
    pub whatsapp: bool,
}

/// Merges the call log and the extra (WhatsApp) calls. Blocked and unknown
/// entries are dropped; rejected and voicemail count as missed.
pub fn from_sources(entries: &[CallLogEntry], extras: &[ExtraCall]) -> Vec<StatCall> {
    let from_log = entries.iter().filter_map(|e| {
        let dir = match e.kind {
            CallLogKind::Incoming => StatDir::Incoming,
            CallLogKind::Outgoing => StatDir::Outgoing,
            CallLogKind::Missed | CallLogKind::Rejected | CallLogKind::Voicemail => StatDir::Missed,
            CallLogKind::Blocked | CallLogKind::Unknown => return None,
        };
        let number = if e.number_raw.is_empty() {
            &e.normalized
        } else {
            &e.number_raw
        };
        Some(StatCall {
            number: number.clone(),
            name: e.cached_name.clone().filter(|n| !n.is_empty()),
            date_ms: e.date_ms,
            duration_s: u64::try_from(e.duration_s).unwrap_or(0),
            dir,
            whatsapp: false,
        })
    });
    let from_extras = extras.iter().map(|x| StatCall {
        number: x.number_raw.clone(),
        name: x.label.clone().filter(|n| !n.is_empty()),
        date_ms: x.started_ms,
        duration_s: x.duration_s,
        dir: if x.missed {
            StatDir::Missed
        } else if x.outgoing {
            StatDir::Outgoing
        } else {
            StatDir::Incoming
        },
        whatsapp: true,
    });
    from_log.chain(from_extras).collect()
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, serde::Serialize, serde::Deserialize)]
pub struct Totals {
    pub calls: u32,
    pub incoming: u32,
    pub outgoing: u32,
    pub missed: u32,
    /// Talk time of answered calls only.
    pub talk_s: u64,
    pub longest_s: u64,
}

impl Totals {
    fn add(&mut self, c: &StatCall) {
        self.calls += 1;
        match c.dir {
            StatDir::Incoming => self.incoming += 1,
            StatDir::Outgoing => self.outgoing += 1,
            StatDir::Missed => self.missed += 1,
        }
        if c.dir != StatDir::Missed {
            self.talk_s += c.duration_s;
            self.longest_s = self.longest_s.max(c.duration_s);
        }
    }
}

fn digits_key(raw: &str) -> String {
    raw.chars()
        .filter(|c| c.is_ascii_digit() || *c == '+')
        .collect()
}

/// The calls whose number matches any of `numbers`, in their order.
pub fn calls_for_numbers(calls: &[StatCall], numbers: &[&str]) -> Vec<StatCall> {
    let wanted: Vec<(Option<PhoneNumber>, String)> = numbers
        .iter()
        .map(|n| (PhoneNumber::parse(n).ok(), digits_key(n)))
        .filter(|(_, k)| !k.is_empty())
        .collect();
    calls
        .iter()
        .filter(|c| {
            let parsed = PhoneNumber::parse(&c.number).ok();
            let key = digits_key(&c.number);
            wanted.iter().any(|(p, k)| match (p, &parsed) {
                (Some(a), Some(b)) => a.matches(b),
                _ => !key.is_empty() && *k == key,
            })
        })
        .cloned()
        .collect()
}

/// Totals over the calls whose number matches any of `numbers`.
pub fn for_numbers(calls: &[StatCall], numbers: &[&str]) -> Totals {
    totals_since(&calls_for_numbers(calls, numbers), i64::MIN)
}

#[derive(Clone, Debug, PartialEq, Eq, serde::Serialize, serde::Deserialize)]
pub struct DayBar {
    pub day_start_ms: i64,
    /// Start of the next bucket; calls with `date_ms < end_ms` belong here.
    pub end_ms: i64,
    pub label: String,
    pub talk_s: u64,
    pub calls: u32,
}

/// Local day number (days since 1970-01-01) of a timestamp.
fn local_day(ms: i64, tz_offset_s: i32) -> i64 {
    (ms.div_euclid(1000) + i64::from(tz_offset_s)).div_euclid(DAY_S)
}

/// 0 = Monday.
fn weekday(day: i64) -> usize {
    // 1970-01-01 was a Thursday.
    (day + 3).rem_euclid(7) as usize
}

/// Buckets of `span` days ending at the one that holds `last_start`; oldest first.
fn buckets(
    calls: &[StatCall],
    tz_offset_s: i32,
    first_start: i64,
    span: i64,
    n: usize,
    label: impl Fn(i64) -> String,
) -> Vec<DayBar> {
    let mut bars: Vec<DayBar> = (0..n as i64)
        .map(|i| {
            let start = first_start + i * span;
            DayBar {
                day_start_ms: (start * DAY_S - i64::from(tz_offset_s)) * 1000,
                end_ms: ((start + span) * DAY_S - i64::from(tz_offset_s)) * 1000,
                label: label(start),
                talk_s: 0,
                calls: 0,
            }
        })
        .collect();
    for c in calls {
        let idx = (local_day(c.date_ms, tz_offset_s) - first_start).div_euclid(span);
        if let Some(bar) = usize::try_from(idx).ok().and_then(|i| bars.get_mut(i)) {
            bar.calls += 1;
            if c.dir != StatDir::Missed {
                bar.talk_s += c.duration_s;
            }
        }
    }
    bars
}

/// The short weekday of a local day number: "Tue" / "Sal".
fn weekday_word(day: i64) -> &'static str {
    weekday_short(weekday(day) as u32 + 1)
}

/// `n` local days, oldest first, today last. Always `n` bars.
pub fn last_days(calls: &[StatCall], now_ms: i64, tz_offset_s: i32, n: usize) -> Vec<DayBar> {
    let today = local_day(now_ms, tz_offset_s);
    buckets(calls, tz_offset_s, today - n as i64 + 1, 1, n, |d| {
        weekday_word(d).to_owned()
    })
}

/// `n` Monday-based local weeks, oldest first, the current week last.
pub fn last_weeks(calls: &[StatCall], now_ms: i64, tz_offset_s: i32, n: usize) -> Vec<DayBar> {
    let today = local_day(now_ms, tz_offset_s);
    let this_monday = today - weekday(today) as i64;
    buckets(
        calls,
        tz_offset_s,
        this_monday - 7 * (n as i64 - 1),
        7,
        n,
        |d| {
            let (_, month, day) = civil_from_days(d);
            format!("{day} {}", month_short(month))
        },
    )
}

#[derive(Clone, Debug, PartialEq, Eq, serde::Serialize, serde::Deserialize)]
pub struct PersonStat {
    /// The canonical number, the same for national and international forms.
    pub key: String,
    pub name: Option<String>,
    pub number: String,
    pub totals: Totals,
}

struct Group {
    parsed: Option<PhoneNumber>,
    stat: PersonStat,
    name_ms: i64,
}

/// People ranked by talk time since `since_ms`. Looks at the first
/// [`MAX_CALLS`] calls only.
pub fn top_people(calls: &[StatCall], since_ms: i64, limit: usize) -> Vec<PersonStat> {
    let mut groups: Vec<Group> = Vec::new();
    let mut by_key: HashMap<String, usize> = HashMap::new();
    for c in calls
        .iter()
        .take(MAX_CALLS)
        .filter(|c| c.date_ms >= since_ms)
    {
        let raw_key = digits_key(&c.number);
        if raw_key.is_empty() {
            continue;
        }
        let parsed = PhoneNumber::parse(&c.number).ok();
        let found = by_key.get(&raw_key).copied().or_else(|| {
            let p = parsed.as_ref()?;
            groups
                .iter()
                .position(|g| g.parsed.as_ref().is_some_and(|q| q.matches(p)))
        });
        let i = found.unwrap_or_else(|| {
            let key = parsed
                .as_ref()
                .map_or_else(|| raw_key.clone(), |p| p.as_str().to_owned());
            groups.push(Group {
                parsed: parsed.clone(),
                stat: PersonStat {
                    key,
                    name: None,
                    number: c.number.clone(),
                    totals: Totals::default(),
                },
                name_ms: i64::MIN,
            });
            groups.len() - 1
        });
        by_key.insert(raw_key, i);
        let g = &mut groups[i];
        // Prefer the international form as the shown key and number.
        if let Some(p) = parsed.as_ref().filter(|p| p.is_international())
            && !g.parsed.as_ref().is_some_and(PhoneNumber::is_international)
        {
            g.stat.key = p.as_str().to_owned();
            g.stat.number = c.number.clone();
            g.parsed = parsed.clone();
        }
        if c.name.is_some() && c.date_ms >= g.name_ms {
            g.stat.name = c.name.clone();
            g.name_ms = c.date_ms;
        }
        g.stat.totals.add(c);
    }
    let mut out: Vec<PersonStat> = groups.into_iter().map(|g| g.stat).collect();
    out.sort_by(|a, b| {
        b.totals
            .talk_s
            .cmp(&a.totals.talk_s)
            .then(b.totals.calls.cmp(&a.totals.calls))
            .then_with(|| a.key.cmp(&b.key))
    });
    out.truncate(limit);
    out
}

/// The span a statistics page looks at.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, serde::Serialize, serde::Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum Range {
    /// Since Monday 00:00 local.
    #[default]
    Week,
    /// The last seven local days, today included.
    Days7,
    /// The last eight Monday-based weeks, the current one included.
    Weeks8,
}

impl Range {
    pub const ALL: [Self; 3] = [Self::Week, Self::Days7, Self::Weeks8];

    pub fn label(self) -> &'static str {
        match lang::current() {
            Lang::En => self.file_label(),
            Lang::Tr => match self {
                Self::Week => "Bu hafta",
                Self::Days7 => "7 gün",
                Self::Weeks8 => "8 hafta",
            },
        }
    }

    /// The name written into the CSV and its file name, the same in every language.
    const fn file_label(self) -> &'static str {
        match self {
            Self::Week => "This week",
            Self::Days7 => "7 days",
            Self::Weeks8 => "8 weeks",
        }
    }

    /// The first instant (UTC ms) the range covers.
    pub fn since_ms(self, now_ms: i64, tz_offset_s: i32) -> i64 {
        let today = local_day(now_ms, tz_offset_s);
        let first = match self {
            Self::Week => today - weekday(today) as i64,
            Self::Days7 => today - 6,
            Self::Weeks8 => today - weekday(today) as i64 - 49,
        };
        (first * DAY_S - i64::from(tz_offset_s)) * 1000
    }

    /// The bars the page draws: seven days, or eight weeks.
    pub fn bars(self, calls: &[StatCall], now_ms: i64, tz_offset_s: i32) -> Vec<DayBar> {
        match self {
            Self::Week | Self::Days7 => last_days(calls, now_ms, tz_offset_s, 7),
            Self::Weeks8 => last_weeks(calls, now_ms, tz_offset_s, 8),
        }
    }
}

/// Totals over all calls since `since_ms`.
pub fn totals_since(calls: &[StatCall], since_ms: i64) -> Totals {
    let mut totals = Totals::default();
    for c in calls.iter().filter(|c| c.date_ms >= since_ms) {
        totals.add(c);
    }
    totals
}

/// [`for_numbers`] over the calls since `since_ms`.
pub fn for_numbers_since(calls: &[StatCall], numbers: &[&str], since_ms: i64) -> Totals {
    totals_since(&calls_for_numbers(calls, numbers), since_ms)
}

/// `0 min`, `45 s`, `12 min`, `1 h 05 min`, `26 h 10 min`.
pub fn talk_text(seconds: u64) -> String {
    match seconds {
        0 => pick("0 min", "0 dk").to_owned(),
        1..=59 => say!("{seconds} s", "{seconds} sn"),
        60..=3599 => say!("{} min", "{} dk", seconds / 60),
        _ => say!(
            "{} h {:02} min",
            "{} sa {:02} dk",
            seconds / 3600,
            seconds % 3600 / 60
        ),
    }
}

fn calls_text(n: u32) -> String {
    if n == 1 {
        pick("1 call", "1 arama").to_owned()
    } else {
        say!("{n} calls", "{n} arama")
    }
}

/// `12 calls · 1 h 05 min`.
pub fn summary_line(t: &Totals) -> String {
    format!("{} · {}", calls_text(t.calls), talk_text(t.talk_s))
}

/// The most calls `calls_in` returns.
const MAX_BUCKET_CALLS: usize = 200;

/// Calls with `start_ms <= date < end_ms`, newest first, at most 200.
pub fn calls_in(calls: &[StatCall], start_ms: i64, end_ms: i64) -> Vec<StatCall> {
    let mut out: Vec<StatCall> = calls
        .iter()
        .filter(|c| c.date_ms >= start_ms && c.date_ms < end_ms)
        .cloned()
        .collect();
    out.sort_by_key(|c| std::cmp::Reverse(c.date_ms));
    out.truncate(MAX_BUCKET_CALLS);
    out
}

/// `Tue 3 Nov`, or `Week of 2 Nov` for the weekly range.
pub fn bucket_title(bar: &DayBar, range: Range, tz_offset_s: i32) -> String {
    let day = local_day(bar.day_start_ms, tz_offset_s);
    let (_, month, d) = civil_from_days(day);
    let month = month_short(month);
    if range == Range::Weeks8 {
        say!("Week of {d} {month}", "{d} {month} haftası")
    } else {
        match lang::current() {
            Lang::En => format!("{} {d} {month}", weekday_word(day)),
            Lang::Tr => format!("{d} {month} {}", weekday_word(day)),
        }
    }
}

/// `4 calls · 12 min` over the calls, `No calls` for none.
pub fn bucket_summary(calls: &[StatCall]) -> String {
    if calls.is_empty() {
        return pick("No calls", "Arama yok").to_owned();
    }
    summary_line(&totals_since(calls, i64::MIN))
}

/// Title (name or grouped number) and subtitle (`14:32 · Outgoing · 4:32`)
/// of one call in a bucket list.
pub fn call_line(c: &StatCall, tz_offset_s: i32, hour12: bool) -> (String, String) {
    let title = c
        .name
        .clone()
        .filter(|n| !n.trim().is_empty())
        .unwrap_or_else(|| {
            PhoneNumber::parse(&c.number).map_or_else(
                |_| c.number.trim().to_owned(),
                |p| crate::call::format_number(&p),
            )
        });
    let dir = match c.dir {
        StatDir::Incoming => pick("Incoming", "Gelen"),
        StatDir::Outgoing => pick("Outgoing", "Giden"),
        StatDir::Missed => pick("Missed", "Cevapsız"),
    };
    let mut sub = format!(
        "{} · {dir}",
        call_log::clock_text(c.date_ms, tz_offset_s, hour12)
    );
    if c.dir != StatDir::Missed {
        sub.push_str(&format!(" · {}", call_log::format_duration(c.duration_s)));
    }
    if c.whatsapp {
        sub.push_str(" · WhatsApp");
    }
    (title, sub)
}

/// Plain multi-line text for sharing one person's statistics.
pub fn share_text(name: &str, all: &Totals, week: &Totals) -> String {
    say!(
        "Calls with {name}\nAll time: {}\nIncoming {} · Outgoing {} · Missed {}\nLongest call: {}\nThis week: {}",
        "{name} ile aramalar\nTüm zamanlar: {}\nGelen {} · Giden {} · Cevapsız {}\nEn uzun arama: {}\nBu hafta: {}",
        summary_line(all),
        all.incoming,
        all.outgoing,
        all.missed,
        talk_text(all.longest_s),
        summary_line(week),
    )
}

/// Plain text for sharing a statistics page: the range, the summed totals and
/// one line per person (the first 10). Empty when there is nothing to share.
/// `StatsViewModel.kt` reads the person lines back (after two header lines, the text after `": "`), so every
/// language keeps this shape.
pub fn range_share_text(people: &[PersonStat], range: Range) -> String {
    const MAX_LINES: usize = 10;
    let mut sum = Totals::default();
    for p in people {
        let t = &p.totals;
        sum.calls += t.calls;
        sum.incoming += t.incoming;
        sum.outgoing += t.outgoing;
        sum.missed += t.missed;
        sum.talk_s += t.talk_s;
        sum.longest_s = sum.longest_s.max(t.longest_s);
    }
    if sum.calls == 0 {
        return String::new();
    }
    let mut out = say!(
        "Call statistics, {}\n{}",
        "Arama istatistikleri, {}\n{}",
        range.label().to_lowercase(),
        summary_line(&sum)
    );
    for p in people.iter().take(MAX_LINES) {
        let who = p.name.clone().unwrap_or_else(|| {
            PhoneNumber::parse(&p.number)
                .map(|n| crate::call::format_number(&n))
                .unwrap_or_else(|_| p.number.clone())
        });
        out.push_str(&format!("\n{who}: {}", summary_line(&p.totals)));
    }
    out
}

const PEOPLE_CSV_HEADER: &str =
    "name,number,calls,incoming,outgoing,missed,talk_seconds,longest_seconds,range";

/// Per-person totals as CSV (CRLF lines, header always present).
pub fn people_csv(people: &[PersonStat], range: Range) -> String {
    use crate::call_log_query::cell;
    let mut out = String::from(PEOPLE_CSV_HEADER);
    out.push_str("\r\n");
    for p in people {
        let t = &p.totals;
        out.push_str(&format!(
            "{},{},{},{},{},{},{},{},{}\r\n",
            cell(p.name.as_deref().unwrap_or("")),
            cell(&p.number),
            t.calls,
            t.incoming,
            t.outgoing,
            t.missed,
            t.talk_s,
            t.longest_s,
            cell(range.file_label())
        ));
    }
    out
}

/// `rosty-call-stats-this-week-2026-11-06.csv` for the local date of `now_ms`.
pub fn stats_csv_file_name(range: Range, now_ms: i64, tz_offset_s: i32) -> String {
    let (y, m, d) = civil_from_days(local_day(now_ms, tz_offset_s));
    let slug = crate::number_format::file_slug(range.file_label());
    format!(
        "rosty-call-stats-{}-{y:04}-{m:02}-{d:02}.csv",
        slug.to_lowercase()
    )
}

#[cfg(test)]
mod tests {
    use super::*;

    fn call(number: &str, date_ms: i64, duration_s: u64, dir: StatDir) -> StatCall {
        StatCall {
            number: number.to_owned(),
            name: None,
            date_ms,
            duration_s,
            dir,
            whatsapp: false,
        }
    }

    fn entry(kind: CallLogKind, dur: i64) -> CallLogEntry {
        CallLogEntry {
            number_raw: "0555 111 22 33".into(),
            kind,
            date_ms: 1000,
            duration_s: dur,
            ..Default::default()
        }
    }

    fn extra(missed: bool, outgoing: bool) -> ExtraCall {
        ExtraCall {
            number_raw: "+905551112233".into(),
            started_ms: 5,
            duration_s: 20,
            missed,
            outgoing,
            label: Some("Zoe".into()),
            call_id: "w".into(),
        }
    }

    #[test]
    fn sources_skip_blocked_and_unknown_and_map_rejected_to_missed() {
        let entries = [
            entry(CallLogKind::Blocked, 0),
            entry(CallLogKind::Unknown, 5),
            entry(CallLogKind::Rejected, 0),
            entry(CallLogKind::Voicemail, 0),
            entry(CallLogKind::Incoming, 9),
        ];
        let out = from_sources(&entries, &[extra(false, true), extra(true, false)]);
        let dirs: Vec<_> = out.iter().map(|c| c.dir).collect();
        assert_eq!(
            dirs,
            [
                StatDir::Missed,
                StatDir::Missed,
                StatDir::Incoming,
                StatDir::Outgoing,
                StatDir::Missed
            ]
        );
        assert!(out[3].whatsapp && !out[0].whatsapp);
    }

    #[test]
    fn missed_duration_is_ignored() {
        let calls = [
            call("111", 0, 50, StatDir::Missed),
            call("111", 0, 30, StatDir::Incoming),
            call("111", 0, 70, StatDir::Outgoing),
        ];
        let t = for_numbers(&calls, &["111"]);
        assert_eq!((t.calls, t.incoming, t.outgoing, t.missed), (3, 1, 1, 1));
        assert_eq!((t.talk_s, t.longest_s), (100, 70));
    }

    #[test]
    fn national_and_international_forms_merge() {
        let calls = [
            call("0555 111 22 33", 10, 60, StatDir::Incoming),
            call("+905551112233", 20, 40, StatDir::Outgoing),
            call("0555 999 88 77", 30, 500, StatDir::Incoming),
        ];
        let t = for_numbers(&calls, &["+90 555 111 22 33"]);
        assert_eq!((t.calls, t.talk_s), (2, 100));
        let top = top_people(&calls, 0, 10);
        assert_eq!(top.len(), 2);
        assert_eq!(top[1].totals.calls, 2);
        assert_eq!(top[1].key, "+905551112233");
    }

    #[test]
    fn for_numbers_falls_back_to_plain_equality() {
        let calls = [call("*123#", 0, 5, StatDir::Incoming)];
        assert_eq!(for_numbers(&calls, &["*123#"]).calls, 1);
        assert_eq!(for_numbers(&calls, &["999"]).calls, 0);
    }

    const MON_2024_11_04: i64 = 1_730_678_400; // 2024-11-04 00:00 UTC, a Monday

    #[test]
    fn day_bars_respect_the_timezone() {
        let tz = 10_800;
        // 2024-11-04 23:30 local (UTC+3) is 20:30 UTC.
        let late = (MON_2024_11_04 + 20 * 3600 + 1800) * 1000;
        let now = (MON_2024_11_04 + 3600) * 1000; // 04:00 local Monday
        let calls = [call("1", late, 60, StatDir::Incoming)];
        let bars = last_days(&calls, now, tz, 7);
        assert_eq!(bars.len(), 7);
        assert_eq!(bars[6].label, "Mon");
        assert_eq!(bars[6].talk_s, 60);
        assert_eq!(bars[5].calls, 0);
        assert_eq!(bars[6].day_start_ms, (MON_2024_11_04 - 10_800) * 1000);
    }

    #[test]
    fn seven_bars_even_when_empty() {
        let bars = last_days(&[], 0, 0, 7);
        assert_eq!(bars.len(), 7);
        assert!(bars.iter().all(|b| b.calls == 0 && b.talk_s == 0));
    }

    #[test]
    fn weeks_start_on_monday_local() {
        let tz = 3600;
        let monday_start_local = (MON_2024_11_04 - 3600) * 1000; // Mon 00:00 local
        let sunday_before = monday_start_local - 1;
        let calls = [
            call("1", monday_start_local, 10, StatDir::Incoming),
            call("1", sunday_before, 20, StatDir::Incoming),
        ];
        let now = monday_start_local + 3 * 86_400_000; // Thursday
        let bars = last_weeks(&calls, now, tz, 3);
        assert_eq!(bars.len(), 3);
        assert_eq!(bars[2].label, "4 Nov");
        assert_eq!(bars[1].label, "28 Oct");
        assert_eq!((bars[2].talk_s, bars[1].talk_s), (10, 20));
        assert_eq!(bars[2].day_start_ms, monday_start_local);
    }

    #[test]
    fn talk_text_edges() {
        assert_eq!(talk_text(0), "0 min");
        assert_eq!(talk_text(45), "45 s");
        assert_eq!(talk_text(59), "59 s");
        assert_eq!(talk_text(60), "1 min");
        assert_eq!(talk_text(3599), "59 min");
        assert_eq!(talk_text(3600), "1 h 00 min");
        assert_eq!(talk_text(3900), "1 h 05 min");
        assert_eq!(talk_text(26 * 3600 + 600), "26 h 10 min");
    }

    #[test]
    fn summary_and_share_text() {
        let t = Totals {
            calls: 12,
            incoming: 5,
            outgoing: 4,
            missed: 3,
            talk_s: 3900,
            longest_s: 600,
        };
        assert_eq!(summary_line(&t), "12 calls · 1 h 05 min");
        assert_eq!(
            summary_line(&Totals {
                calls: 1,
                ..Default::default()
            }),
            "1 call · 0 min"
        );
        let s = share_text("Zoe", &t, &Totals::default());
        assert!(s.starts_with("Calls with Zoe\n"));
        assert!(s.contains("Longest call: 10 min"));
    }

    #[test]
    fn top_people_order_limit_and_names() {
        let mut named = call("222", 50, 10, StatDir::Incoming);
        named.name = Some("Bea".into());
        let mut older = call("222", 5, 10, StatDir::Incoming);
        older.name = Some("Old".into());
        let calls = [
            call("333", 10, 100, StatDir::Incoming),
            named,
            older,
            call("111", 10, 20, StatDir::Incoming),
            call("444", 10, 20, StatDir::Incoming),
            call("999", 1, 900, StatDir::Incoming),
        ];
        let top = top_people(&calls, 2, 10);
        let keys: Vec<_> = top.iter().map(|p| p.key.as_str()).collect();
        // Ties on 20 s: 222 has two calls and wins, then key order.
        assert_eq!(keys, ["333", "222", "111", "444"]);
        assert_eq!(top_people(&calls, 2, 2).len(), 2);
        assert_eq!(top[1].name.as_deref(), Some("Bea"));
        assert!(top.iter().all(|p| p.key != "999"));
    }

    #[test]
    fn ranges_start_on_local_midnight() {
        // Thursday 5 Nov 2026 14:00 UTC, tz +3: local Thursday 17:00.
        let now = 1_793_887_200_000_i64;
        let tz = 10_800;
        let local = |ms: i64| (ms / 1000 + i64::from(tz)).rem_euclid(DAY_S);
        for r in Range::ALL {
            assert_eq!(local(r.since_ms(now, tz)), 0, "{r:?}");
        }
        let week = Range::Week.since_ms(now, tz);
        let days7 = Range::Days7.since_ms(now, tz);
        assert_eq!(now - week, (3 * 86_400 + 17 * 3600) * 1000);
        assert_eq!(now - days7, (6 * 86_400 + 17 * 3600) * 1000);
        assert_eq!(Range::Weeks8.since_ms(now, tz), week - 49 * 86_400 * 1000);
        assert_eq!(Range::Week.bars(&[], now, tz).len(), 7);
        assert_eq!(Range::Days7.bars(&[], now, tz).len(), 7);
        assert_eq!(Range::Weeks8.bars(&[], now, tz).len(), 8);
    }

    #[test]
    fn totals_since_skips_older_calls() {
        let calls = [
            call("1", 100, 30, StatDir::Incoming),
            call("2", 10, 99, StatDir::Outgoing),
        ];
        let t = totals_since(&calls, 50);
        assert_eq!((t.calls, t.talk_s), (1, 30));
        assert_eq!(for_numbers_since(&calls, &["2"], 50).calls, 0);
        assert_eq!(for_numbers_since(&calls, &["2"], 0).talk_s, 99);
    }

    fn person(name: Option<&str>, number: &str, calls: u32) -> PersonStat {
        PersonStat {
            key: number.to_owned(),
            name: name.map(str::to_owned),
            number: number.to_owned(),
            totals: Totals {
                calls,
                incoming: 2,
                outgoing: 1,
                missed: 1,
                talk_s: 125,
                longest_s: 60,
            },
        }
    }

    #[test]
    fn people_csv_header_only_when_empty() {
        assert_eq!(
            people_csv(&[], Range::Week),
            "name,number,calls,incoming,outgoing,missed,talk_seconds,longest_seconds,range\r\n"
        );
    }

    #[test]
    fn people_csv_escapes_and_fills_columns() {
        let people = [
            person(Some("Smith, \"Anna\""), "+905321112233", 4),
            person(None, "=1+1", 1),
        ];
        let csv = people_csv(&people, Range::Days7);
        let lines: Vec<&str> = csv.split("\r\n").collect();
        assert_eq!(
            lines[1],
            "\"Smith, \"\"Anna\"\"\",+905321112233,4,2,1,1,125,60,7 days"
        );
        assert!(lines[2].starts_with(",'=1+1,1,"));
        assert_eq!(lines[3], "");
    }

    #[test]
    fn stats_file_names_per_range() {
        // 2026-11-06 15:14 UTC.
        let now = 1_793_978_040_000;
        assert_eq!(
            stats_csv_file_name(Range::Week, now, 0),
            "rosty-call-stats-this-week-2026-11-06.csv"
        );
        assert_eq!(
            stats_csv_file_name(Range::Days7, now, 0),
            "rosty-call-stats-7-days-2026-11-06.csv"
        );
        assert_eq!(
            stats_csv_file_name(Range::Weeks8, now, 10 * 3600),
            "rosty-call-stats-8-weeks-2026-11-07.csv"
        );
    }

    fn stat_of(name: Option<&str>, number: &str, calls: u32, talk_s: u64) -> PersonStat {
        PersonStat {
            key: number.to_owned(),
            name: name.map(str::to_owned),
            number: number.to_owned(),
            totals: Totals {
                calls,
                incoming: calls,
                talk_s,
                longest_s: talk_s,
                ..Default::default()
            },
        }
    }

    #[test]
    fn range_share_text_formats_and_sums() {
        assert_eq!(range_share_text(&[], Range::Week), "");
        assert_eq!(
            range_share_text(&[stat_of(None, "+905551112233", 0, 0)], Range::Week),
            ""
        );
        let text = range_share_text(
            &[
                stat_of(Some("Anna Smith"), "+49151", 5, 1920),
                stat_of(None, "+905551112233", 7, 1920),
            ],
            Range::Week,
        );
        assert_eq!(
            text,
            "Call statistics, this week\n12 calls · 1 h 04 min\nAnna Smith: 5 calls · 32 min\n+90 555 111 22 33: 7 calls · 32 min"
        );
    }

    #[test]
    fn range_share_text_caps_at_ten_people() {
        let people: Vec<PersonStat> = (0..12)
            .map(|i| stat_of(Some(&format!("P{i}")), &format!("+4915{i}"), 1, 60))
            .collect();
        let text = range_share_text(&people, Range::Days7);
        assert!(text.starts_with("Call statistics, 7 days\n12 calls · 12 min\n"));
        assert_eq!(text.lines().count(), 12);
        assert!(text.contains("P9:") && !text.contains("P10:"));
    }

    const H: i64 = 3_600_000;
    const D: i64 = 86_400_000;

    #[test]
    fn end_ms_is_the_next_bar_start() {
        let now = 20_000 * D + 5 * H;
        for tz in [0, 3 * 3600, -5 * 3600] {
            for bars in [last_days(&[], now, tz, 7), last_weeks(&[], now, tz, 8)] {
                for w in bars.windows(2) {
                    assert_eq!(w[0].end_ms, w[1].day_start_ms);
                }
            }
        }
        let days = last_days(&[], now, 0, 3);
        assert_eq!(days[2].end_ms - days[2].day_start_ms, D);
        let weeks = last_weeks(&[], now, 0, 2);
        assert_eq!(weeks[1].end_ms - weeks[1].day_start_ms, 7 * D);
    }

    #[test]
    fn calls_in_bounds_order_and_cap() {
        let calls = vec![
            call("1", 10, 1, StatDir::Incoming),
            call("2", 30, 1, StatDir::Incoming),
            call("3", 20, 1, StatDir::Incoming),
            call("4", 40, 1, StatDir::Incoming),
        ];
        let got: Vec<i64> = calls_in(&calls, 10, 40).iter().map(|c| c.date_ms).collect();
        assert_eq!(got, [30, 20, 10]);
        let many: Vec<StatCall> = (0..300)
            .map(|i| call("1", i, 1, StatDir::Incoming))
            .collect();
        let got = calls_in(&many, 0, 1000);
        assert_eq!(got.len(), 200);
        assert_eq!(got[0].date_ms, 299);
    }

    #[test]
    fn bucket_titles_and_summary() {
        // 2020-11-03 is a Tuesday, 2020-11-02 a Monday.
        let tue = 18_569 * D;
        let days = last_days(&[], tue + H, 0, 7);
        assert_eq!(bucket_title(&days[6], Range::Days7, 0), "Tue 3 Nov");
        let weeks = last_weeks(&[], tue + H, 0, 8);
        assert_eq!(bucket_title(&weeks[7], Range::Weeks8, 0), "Week of 2 Nov");
        assert_eq!(bucket_summary(&[]), "No calls");
        let calls = [call("1", 1, 600, StatDir::Outgoing)];
        assert_eq!(
            bucket_summary(&calls),
            summary_line(&totals_since(&calls, i64::MIN))
        );
    }

    #[test]
    fn call_line_missed_whatsapp_and_clocks() {
        let at = 14 * H + 32 * 60_000;
        let mut missed = call("+905321112233", at, 99, StatDir::Missed);
        missed.whatsapp = true;
        assert_eq!(
            call_line(&missed, 0, false),
            (
                "+90 532 111 22 33".to_owned(),
                "14:32 · Missed · WhatsApp".to_owned()
            )
        );
        let mut out = call("05321112233", at, 272, StatDir::Outgoing);
        out.name = Some("Anna".into());
        assert_eq!(
            call_line(&out, 0, false),
            ("Anna".to_owned(), "14:32 · Outgoing · 4:32".to_owned())
        );
        let (_, sub) = call_line(&out, 0, true);
        assert!(
            sub.contains("pm") && sub.ends_with("Outgoing · 4:32"),
            "{sub}"
        );
    }

    #[test]
    fn turkish_texts() {
        crate::lang::with(crate::lang::Lang::Tr, || {
            assert_eq!(
                [0, 45, 125, 3900].map(talk_text),
                ["0 dk", "45 sn", "2 dk", "1 sa 05 dk"]
            );
            let now = (MON_2024_11_04 + 12 * 3600) * 1000;
            let calls = [
                call("0532 111 22 33", now, 90, StatDir::Outgoing),
                call("0532 111 22 33", now, 0, StatDir::Missed),
            ];
            let bars = last_days(&calls, now, 0, 7);
            assert_eq!(bars.last().expect("some").label, "Pzt");
            assert_eq!(
                bucket_title(bars.last().expect("some"), Range::Week, 0),
                "4 Kas Pzt"
            );
            let weeks = last_weeks(&calls, now, 0, 1);
            assert_eq!(weeks[0].label, "4 Kas");
            assert_eq!(bucket_title(&weeks[0], Range::Weeks8, 0), "4 Kas haftası");
            assert_eq!(bucket_summary(&calls), "2 arama · 1 dk");
            assert_eq!(bucket_summary(&[]), "Arama yok");
            assert_eq!(call_line(&calls[0], 0, false).1, "12:00 · Giden · 1:30");
            assert_eq!(call_line(&calls[1], 0, false).1, "12:00 · Cevapsız");
            let all = totals_since(&calls, 0);
            assert_eq!(
                share_text("Ayşe", &all, &all),
                "Ayşe ile aramalar\nTüm zamanlar: 2 arama · 1 dk\nGelen 0 · Giden 1 · Cevapsız 1\nEn uzun arama: 1 dk\nBu hafta: 2 arama · 1 dk"
            );
            let people = top_people(&calls, 0, 5);
            assert_eq!(
                range_share_text(&people, Range::Week),
                "Arama istatistikleri, bu hafta\n2 arama · 1 dk\n0532 111 22 33: 2 arama · 1 dk"
            );
            assert_eq!(
                Range::ALL.map(Range::label),
                ["Bu hafta", "7 gün", "8 hafta"]
            );
            // The file and its name do not follow the language.
            assert!(people_csv(&people, Range::Week).contains(",This week\r\n"));
            assert_eq!(
                stats_csv_file_name(Range::Week, now, 0),
                "rosty-call-stats-this-week-2024-11-04.csv"
            );
        });
    }
}
