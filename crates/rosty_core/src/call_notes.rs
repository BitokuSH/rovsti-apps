//! Per-call notes and the call details text.
//!
//! A note is keyed by number plus call time rather than by log id: ids change
//! after a backup restore, and a note typed during a call exists before the
//! call is logged.

use crate::lang::{self, Lang, month_short, pick, weekday_short};
use crate::say;
use serde::{Deserialize, Serialize};

use crate::call_log::{CallType, DateOrder, civil_from_days, clock_text, format_duration};
use crate::phone_number::PhoneNumber;
use crate::recents::{HistoryLine, LocaleTime, history_text};
use crate::search::fold;

/// One note on one call.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct CallNote {
    /// The number as dialed or logged.
    pub number: String,
    /// Call start, ms since the epoch.
    pub at_ms: i64,
    pub text: String,
    pub edited_ms: i64,
}

/// What `Notes::set` did.
#[derive(Clone, Copy, Debug, PartialEq, Eq, serde::Serialize, serde::Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum SetOutcome {
    Added,
    Updated,
    /// The cleaned text was empty, so the note was deleted.
    Removed,
    Unchanged,
}

/// All notes, as stored in `FILE`.
#[derive(Clone, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct Notes {
    #[serde(default)]
    pub schema: u32,
    #[serde(default)]
    pub notes: Vec<CallNote>,
}

pub const FILE: &str = "call-notes.json";
/// Longest note, in chars.
pub const MAX_LEN: usize = 1000;
pub const MAX_NOTES: usize = 2000;
/// A note belongs to a call that started within this many ms of its time.
pub const MATCH_WINDOW_MS: i64 = 120_000;

/// Trims, collapses 3+ newlines to 2, drops control chars except `\n` and
/// clips to `MAX_LEN` chars. Empty input gives `None`.
pub fn clean(text: &str) -> Option<String> {
    let mut out = String::with_capacity(text.len().min(MAX_LEN * 2));
    let mut newlines = 0;
    for c in text.trim().chars() {
        if c == '\r' {
            continue;
        }
        if c == '\n' {
            newlines += 1;
            if newlines > 2 {
                continue;
            }
        } else if c.is_control() {
            continue;
        } else {
            newlines = 0;
        }
        out.push(c);
    }
    let out = out.trim();
    if out.is_empty() {
        return None;
    }
    Some(
        out.chars()
            .take(MAX_LEN)
            .collect::<String>()
            .trim_end()
            .to_owned(),
    )
}

/// First line of `text`, at most 60 chars, with `…` when cut.
pub fn preview(text: &str) -> String {
    const MAX: usize = 60;
    let text = text.trim();
    let first = text.lines().next().unwrap_or("").trim_end();
    let cut = text.lines().nth(1).is_some_and(|l| !l.trim().is_empty());
    if first.chars().count() > MAX {
        let mut s: String = first.chars().take(MAX - 1).collect();
        s.push('\u{2026}');
        s
    } else if cut {
        format!("{first}\u{2026}")
    } else {
        first.to_owned()
    }
}

fn parse_number(raw: &str) -> Option<PhoneNumber> {
    let raw = raw.trim();
    if raw.is_empty() {
        return None;
    }
    PhoneNumber::parse(raw).ok()
}

impl Notes {
    /// Parses the stored JSON. Never fails: bad input gives no notes.
    pub fn parse(json: &str) -> Self {
        serde_json::from_str(json).unwrap_or_default()
    }

    pub fn to_json(&self) -> String {
        serde_json::to_string(self).unwrap_or_else(|_| "{}".to_owned())
    }

    /// The note for a call of `number` at `date_ms`: the nearest in time
    /// within `MATCH_WINDOW_MS`. A private or unparsable number never matches.
    pub fn find(&self, number: &str, date_ms: i64) -> Option<usize> {
        let wanted = parse_number(number)?;
        self.notes
            .iter()
            .enumerate()
            .filter_map(|(i, n)| {
                let gap = n.at_ms.abs_diff(date_ms);
                if gap > MATCH_WINDOW_MS as u64 {
                    return None;
                }
                parse_number(&n.number)
                    .filter(|p| p.matches(&wanted))
                    .map(|_| (gap, i))
            })
            .min()
            .map(|(_, i)| i)
    }

    /// Whether a note of `number` written for a call that spanned
    /// `first_ms..=last_ms` (plus `MATCH_WINDOW_MS` each side) contains
    /// `folded_text` once folded with `search::fold`. False for empty text and
    /// for a private or unparsable number.
    pub fn mentions(&self, number: &str, first_ms: i64, last_ms: i64, folded_text: &str) -> bool {
        self.matching(number, first_ms, last_ms, folded_text)
            .is_some()
    }

    /// The first note [`Self::mentions`] would match, for showing a preview.
    pub fn matching(
        &self,
        number: &str,
        first_ms: i64,
        last_ms: i64,
        folded_text: &str,
    ) -> Option<&CallNote> {
        if folded_text.is_empty() {
            return None;
        }
        self.in_window(number, first_ms, last_ms)
            .find(|n| fold(&n.text).contains(folded_text))
    }

    /// Whether any note (whatever its text) belongs to a call of `number`
    /// that spanned `first_ms..=last_ms`, with the same window and number
    /// match as [`Self::matching`].
    pub fn has_note(&self, number: &str, first_ms: i64, last_ms: i64) -> bool {
        self.in_window(number, first_ms, last_ms).next().is_some()
    }

    /// The notes of `number` inside the call window, in stored order.
    fn in_window<'a>(
        &'a self,
        number: &str,
        first_ms: i64,
        last_ms: i64,
    ) -> impl Iterator<Item = &'a CallNote> + 'a {
        let wanted = parse_number(number);
        let lo = first_ms.saturating_sub(MATCH_WINDOW_MS);
        let hi = last_ms.saturating_add(MATCH_WINDOW_MS);
        self.notes.iter().filter(move |n| {
            wanted.as_ref().is_some_and(|w| {
                (lo..=hi).contains(&n.at_ms)
                    && parse_number(&n.number).is_some_and(|p| p.matches(w))
            })
        })
    }

    /// Adds, replaces or (for empty text) deletes the note of a call.
    pub fn set(&mut self, number: &str, at_ms: i64, text: &str, now_ms: i64) -> SetOutcome {
        let cleaned = clean(text);
        match (self.find(number, at_ms), cleaned) {
            (Some(i), None) => {
                self.notes.remove(i);
                SetOutcome::Removed
            }
            (Some(i), Some(text)) => {
                if self.notes[i].text == text {
                    return SetOutcome::Unchanged;
                }
                self.notes[i].text = text;
                self.notes[i].edited_ms = now_ms;
                SetOutcome::Updated
            }
            (None, None) => SetOutcome::Unchanged,
            (None, Some(text)) => {
                if parse_number(number).is_none() {
                    // Could never be found again.
                    return SetOutcome::Unchanged;
                }
                self.notes.push(CallNote {
                    number: number.trim().to_owned(),
                    at_ms,
                    text,
                    edited_ms: now_ms,
                });
                self.trim_to_cap();
                SetOutcome::Added
            }
        }
    }

    fn trim_to_cap(&mut self) {
        while self.notes.len() > MAX_NOTES {
            let Some(oldest) = self
                .notes
                .iter()
                .enumerate()
                .min_by_key(|(_, n)| n.at_ms)
                .map(|(i, _)| i)
            else {
                break;
            };
            self.notes.remove(oldest);
        }
    }

    /// Deletes the note of a call and returns it, for Undo.
    pub fn remove(&mut self, number: &str, date_ms: i64) -> Option<CallNote> {
        let i = self.find(number, date_ms)?;
        Some(self.notes.remove(i))
    }

    /// Puts a removed note back (replacing any note typed meanwhile).
    pub fn restore(&mut self, note: CallNote) {
        if let Some(i) = self.find(&note.number, note.at_ms) {
            self.notes.remove(i);
        }
        self.notes.push(note);
        self.trim_to_cap();
    }

    /// For each `(number, date_ms)` call, whether it has a note.
    pub fn for_calls(&self, calls: &[(String, i64)]) -> Vec<bool> {
        if self.notes.is_empty() {
            return vec![false; calls.len()];
        }
        let parsed: Vec<Option<PhoneNumber>> =
            self.notes.iter().map(|n| parse_number(&n.number)).collect();
        calls
            .iter()
            .map(|(number, date_ms)| {
                let Some(wanted) = parse_number(number) else {
                    return false;
                };
                self.notes.iter().zip(&parsed).any(|(n, p)| {
                    n.at_ms.abs_diff(*date_ms) <= MATCH_WINDOW_MS as u64
                        && p.as_ref().is_some_and(|p| p.matches(&wanted))
                })
            })
            .collect()
    }
}

/// The texts of the call details sheet.
#[derive(Clone, Debug, PartialEq, Eq, serde::Serialize, serde::Deserialize)]
pub struct CallDetails {
    /// "Incoming call", "WhatsApp Missed call".
    pub title: String,
    /// "Thu 5 Nov 2026, 14:32".
    pub when: String,
    /// `None` for calls that were not answered.
    pub duration: Option<String>,
    /// "Mobile", "WhatsApp" or the SIM label.
    pub channel: String,
    pub number: String,
}

fn when_text(ms: i64, locale: LocaleTime) -> String {
    let local_s = ms.div_euclid(1000) + i64::from(locale.tz_offset_s);
    let days = local_s.div_euclid(86_400);
    let (y, m, d) = civil_from_days(days);
    let weekday = weekday_short((days + 4).rem_euclid(7) as u32);
    let month = month_short(m);
    let clock = clock_text(ms, locale.tz_offset_s, locale.format.hour12);
    let clock = clock.as_str();
    let date = match locale.format.date_order {
        DateOrder::DayMonthYear => format!("{d} {month} {y}"),
        DateOrder::MonthDayYear => format!("{month} {d}, {y}"),
        DateOrder::YearMonthDay => format!("{y}-{m:02}-{d:02}"),
    };
    // Turkish names the weekday after the date: "5 Kas 2026 Per, 14:32".
    match lang::current() {
        Lang::En => format!("{weekday} {date}, {clock}"),
        Lang::Tr => format!("{date} {weekday}, {clock}"),
    }
}

/// Builds the details of one history line. `sim` is the SIM label, if known.
pub fn details(
    line: &HistoryLine,
    number: &str,
    sim: Option<&str>,
    locale: LocaleTime,
) -> CallDetails {
    let answered = line.duration_s > 0
        && !line.blocked
        && !matches!(line.call_type, CallType::Missed | CallType::Declined);
    let channel = if line.whatsapp {
        "WhatsApp".to_owned()
    } else {
        match sim.map(str::trim).filter(|s| !s.is_empty()) {
            Some(s) => s.to_owned(),
            None => pick("Mobile", "Cep").to_owned(),
        }
    };
    CallDetails {
        title: history_text(line, line.date_ms, locale).0,
        when: when_text(line.date_ms, locale),
        duration: answered.then(|| format_duration(line.duration_s).as_str().to_owned()),
        channel,
        number: number.trim().to_owned(),
    }
}

/// Multi-line text for "Copy details".
pub fn details_text(d: &CallDetails, note: Option<&str>) -> String {
    let mut out = String::new();
    if !d.number.is_empty() {
        out.push_str(&say!("Number: {}\n", "Numara: {}\n", d.number));
    }
    out.push_str(&say!("When: {}\n", "Zaman: {}\n", d.when));
    out.push_str(&say!("Type: {}\n", "Tür: {}\n", d.title));
    if let Some(dur) = &d.duration {
        out.push_str(&say!("Duration: {dur}\n", "Süre: {dur}\n"));
    }
    out.push_str(&say!("Via: {}", "Hat: {}", d.channel));
    if let Some(note) = note.and_then(clean) {
        out.push_str(&say!("\nNote: {note}", "\nNot: {note}"));
    }
    out
}

/// Details for sharing: `Call with <who>` on top (left out for no name),
/// then [`details_text`].
pub fn share_text(d: &CallDetails, who: Option<&str>, note: Option<&str>) -> String {
    let body = details_text(d, note);
    match who.map(str::trim).filter(|w| !w.is_empty()) {
        Some(who) => say!("Call with {who}\n{body}", "{who} ile arama\n{body}"),
        None => body,
    }
}

/// Shown on the Notes page when there are no notes at all.
pub fn empty_text() -> &'static str {
    pick(
        "No call notes yet. Add one from a call's details.",
        "Henüz arama notu yok. Bir aramanın ayrıntılarından ekleyin.",
    )
}

/// Shown when a search matches no note.
pub fn no_match_text() -> &'static str {
    pick("No notes match your search", "Aramanızla eşleşen not yok")
}

/// "Thu 5 Nov 2026, 14:32" in the phone's clock and date style (the same text
/// as [`CallDetails::when`]).
pub fn when_line(at_ms: i64, locale: LocaleTime) -> String {
    when_text(at_ms, locale)
}

/// Title of a Notes page row: the contact name, else the number as stored.
pub fn row_title(name: Option<&str>, number: &str) -> String {
    name.map(str::trim)
        .filter(|n| !n.is_empty())
        .unwrap_or_else(|| number.trim())
        .to_owned()
}

/// Subtitle of a Notes page row: the date, then the one-line preview.
pub fn row_subtitle(when: &str, preview: &str) -> String {
    if preview.is_empty() {
        when.to_owned()
    } else {
        format!("{when} \u{b7} {preview}")
    }
}

/// One line of the Notes page.
#[derive(Clone, Debug, PartialEq, Eq, serde::Serialize, serde::Deserialize)]
pub struct NoteRow {
    /// Position in `Notes::notes`.
    pub index: usize,
    pub number: String,
    pub at_ms: i64,
    pub preview: String,
}

impl Notes {
    fn newest_first(&self) -> Vec<(usize, &CallNote)> {
        let mut all: Vec<_> = self.notes.iter().enumerate().collect();
        all.sort_by(|a, b| b.1.at_ms.cmp(&a.1.at_ms).then(b.0.cmp(&a.0)));
        all
    }

    /// Notes for the Notes page, newest call first. A query (trimmed, folded)
    /// matches the note text, the digits of the number or the contact name
    /// from `name_of`; an empty query lists everything.
    pub fn rows(&self, query: &str, name_of: impl Fn(&str) -> Option<String>) -> Vec<NoteRow> {
        let folded = fold(query.trim());
        let digits: String = folded.chars().filter(char::is_ascii_digit).collect();
        self.newest_first()
            .into_iter()
            .filter(|(_, note)| {
                folded.is_empty()
                    || fold(&note.text).contains(&folded)
                    || (!digits.is_empty()
                        && note
                            .number
                            .chars()
                            .filter(char::is_ascii_digit)
                            .collect::<String>()
                            .contains(&digits))
                    || name_of(&note.number).is_some_and(|name| fold(&name).contains(&folded))
            })
            .map(|(index, note)| NoteRow {
                index,
                number: note.number.clone(),
                at_ms: note.at_ms,
                preview: preview(&note.text),
            })
            .collect()
    }

    /// Every note as shareable text, newest first: `Name, Thu 5 Nov 2026,
    /// 14:32` (the number when no name) then the note, blocks separated by a
    /// blank line. Empty for no notes.
    pub fn all_text(&self, name_of: impl Fn(&str) -> Option<String>, tz_offset_s: i32) -> String {
        let locale = LocaleTime {
            tz_offset_s,
            ..LocaleTime::default()
        };
        self.newest_first()
            .into_iter()
            .map(|(_, note)| {
                let who = name_of(&note.number)
                    .map(|n| n.trim().to_owned())
                    .filter(|n| !n.is_empty())
                    .unwrap_or_else(|| note.number.trim().to_owned());
                let head = when_text(note.at_ms, locale);
                if who.is_empty() {
                    format!("{head}\n{}", note.text)
                } else {
                    format!("{who}, {head}\n{}", note.text)
                }
            })
            .collect::<Vec<_>>()
            .join("\n\n")
    }

    /// Every note as CSV, newest first: `date,time,name,number,note`, CRLF
    /// rows, local time, cells guarded and quoted.
    pub fn to_csv(&self, name_of: impl Fn(&str) -> Option<String>, tz_offset_s: i32) -> String {
        use crate::call_log_query::{cell, local_date};
        let mut out = String::from("date,time,name,number,note\r\n");
        for (_, note) in self.newest_first() {
            let (date, time) = local_date(note.at_ms, tz_offset_s);
            let name = name_of(&note.number).unwrap_or_default();
            out.push_str(&format!(
                "{date},{time},{},{},{}\r\n",
                cell(name.trim()),
                cell(note.number.trim()),
                cell(&note.text)
            ));
        }
        out
    }
}

/// `rosty-call-notes-YYYY-MM-DD.csv` for the local date of `now_ms`.
pub fn notes_csv_file_name(now_ms: i64, tz_offset_s: i32) -> String {
    format!(
        "rosty-call-notes-{}.csv",
        crate::call_log_query::local_date(now_ms, tz_offset_s).0
    )
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::call_log::EntryRef;
    use crate::call_log::TimeFormat;

    const T: i64 = 1_790_000_000_000;

    fn locale(hour12: bool, date_order: DateOrder) -> LocaleTime {
        LocaleTime {
            tz_offset_s: 0,
            format: TimeFormat { hour12, date_order },
        }
    }

    fn line(call_type: CallType, whatsapp: bool, dur: u64) -> HistoryLine {
        HistoryLine {
            entry: EntryRef::Log(1),
            blocked: false,
            call_type,
            whatsapp,
            date_ms: 1_793_889_120_000, // Thu 5 Nov 2026 14:32:00 UTC
            duration_s: dur,
            number: String::new(),
        }
    }

    #[test]
    fn clean_trims_and_drops_controls() {
        assert_eq!(clean("  hi\u{7} there \r\n"), Some("hi there".into()));
        assert_eq!(clean("a\n\n\n\n\nb"), Some("a\n\nb".into()));
        assert_eq!(clean("a\nb"), Some("a\nb".into()));
        assert_eq!(clean(" \n\t "), None);
        assert_eq!(clean(""), None);
    }

    #[test]
    fn clean_clips_on_char_boundary() {
        let s = "\u{e7}".repeat(MAX_LEN + 50);
        assert_eq!(clean(&s).expect("some").chars().count(), MAX_LEN);
    }

    #[test]
    fn preview_cuts() {
        assert_eq!(preview("short"), "short");
        assert_eq!(preview("one\ntwo"), "one\u{2026}");
        let p = preview(&"x".repeat(100));
        assert_eq!(p.chars().count(), 60);
        assert!(p.ends_with('\u{2026}'));
    }

    #[test]
    fn find_matches_national_and_international_in_window() {
        let mut n = Notes::default();
        n.set("+905321234567", T, "x", T);
        assert_eq!(n.find("0532 123 45 67", T + 119_000), Some(0));
        assert_eq!(n.find("0532 123 45 67", T + 121_000), None);
        assert_eq!(n.find("0555 000 00 00", T), None);
    }

    #[test]
    fn nearest_candidate_wins() {
        let mut n = Notes::default();
        n.set("+905321234567", T, "far", T);
        n.set("+905321234567", T + 200_000, "near", T);
        assert_eq!(n.notes.len(), 2);
        let i = n.find("+905321234567", T + 110_000).expect("present");
        assert_eq!(n.notes[i].text, "near");
    }

    #[test]
    fn private_number_never_matches() {
        let mut n = Notes::default();
        n.notes.push(CallNote {
            number: String::new(),
            at_ms: T,
            text: "p".into(),
            edited_ms: T,
        });
        assert_eq!(n.find("", T), None);
        assert_eq!(n.find("  ", T), None);
        assert_eq!(n.set("", T, "text", T), SetOutcome::Unchanged);
        assert_eq!(n.notes.len(), 1);
        assert_eq!(n.for_calls(&[(String::new(), T)]), vec![false]);
    }

    #[test]
    fn set_outcomes() {
        let mut n = Notes::default();
        assert_eq!(n.set("+905321234567", T, "a", 1), SetOutcome::Added);
        assert_eq!(n.set("+905321234567", T, "a", 2), SetOutcome::Unchanged);
        assert_eq!(n.set("+905321234567", T, "b", 3), SetOutcome::Updated);
        assert_eq!(n.notes[0].edited_ms, 3);
        assert_eq!(n.set("+905321234567", T, "  ", 4), SetOutcome::Removed);
        assert!(n.notes.is_empty());
        assert_eq!(n.set("+905321234567", T, "", 5), SetOutcome::Unchanged);
    }

    #[test]
    fn cap_drops_oldest() {
        let mut n = Notes::default();
        for i in 0..=MAX_NOTES as i64 {
            n.set("+905321234567", T + i * 1_000_000, "n", 0);
        }
        assert_eq!(n.notes.len(), MAX_NOTES);
        assert!(n.notes.iter().all(|c| c.at_ms != T));
    }

    #[test]
    fn remove_then_restore() {
        let mut n = Notes::default();
        n.set("+905321234567", T, "keep", 9);
        let gone = n.remove("05321234567", T).expect("present");
        assert!(n.notes.is_empty());
        assert!(n.remove("05321234567", T).is_none());
        n.restore(gone.clone());
        assert_eq!(n.notes, vec![gone]);
    }

    #[test]
    fn flags_for_calls() {
        let mut n = Notes::default();
        n.set("+905321234567", T, "x", 0);
        let calls = vec![
            ("05321234567".to_owned(), T + 5),
            ("05321234567".to_owned(), T + 500_000),
            ("0555 000 00 00".to_owned(), T),
        ];
        assert_eq!(n.for_calls(&calls), vec![true, false, false]);
    }

    #[test]
    fn json_round_trip_and_garbage() {
        let mut n = Notes::default();
        n.set("+905321234567", T, "caf\u{e9} \"x\"", 1);
        assert_eq!(Notes::parse(&n.to_json()), n);
        assert_eq!(Notes::parse("not json"), Notes::default());
        assert_eq!(Notes::parse(""), Notes::default());
        assert_eq!(Notes::parse("{}"), Notes::default());
    }

    #[test]
    fn details_dmy_24h() {
        let d = details(
            &line(CallType::Incoming, false, 65),
            " +905321234567 ",
            Some("SIM 1"),
            locale(false, DateOrder::DayMonthYear),
        );
        assert_eq!(d.title, "Incoming call");
        assert_eq!(d.when, "Thu 5 Nov 2026, 14:32");
        assert_eq!(d.duration.as_deref(), Some("1:05"));
        assert_eq!(d.channel, "SIM 1");
        assert_eq!(d.number, "+905321234567");
        let t = details_text(&d, Some(" call back \n"));
        assert_eq!(
            t,
            "Number: +905321234567\nWhen: Thu 5 Nov 2026, 14:32\nType: Incoming call\n\
             Duration: 1:05\nVia: SIM 1\nNote: call back"
        );
    }

    #[test]
    fn details_mdy_12h_and_ymd() {
        let l = line(CallType::Outgoing, false, 5);
        let d = details(&l, "123", None, locale(true, DateOrder::MonthDayYear));
        assert_eq!(d.when, "Thu Nov 5, 2026, 2:32 pm");
        assert_eq!(d.channel, "Mobile");
        let d = details(&l, "123", None, locale(false, DateOrder::YearMonthDay));
        assert_eq!(d.when, "Thu 2026-11-05, 14:32");
    }

    #[test]
    fn missed_has_no_duration_and_whatsapp_channel() {
        let d = details(
            &line(CallType::Missed, false, 30),
            "123",
            None,
            LocaleTime::default(),
        );
        assert_eq!(d.duration, None);
        assert!(!details_text(&d, None).contains("Duration"));
        assert!(!details_text(&d, None).contains("Note"));
        let w = details(
            &line(CallType::Incoming, true, 30),
            "123",
            Some("SIM 1"),
            LocaleTime::default(),
        );
        assert_eq!(w.channel, "WhatsApp");
        assert_eq!(w.title, "WhatsApp Incoming call");
    }

    #[test]
    fn matching_returns_the_note_text() {
        let mut notes = Notes::default();
        notes.set("+905551112233", T, "Bring the Invoice", T);
        let hit = notes.matching("0555 111 22 33", T, T, "invoice");
        assert_eq!(hit.map(|n| n.text.as_str()), Some("Bring the Invoice"));
        assert!(notes.matching("0555 111 22 33", T, T, "other").is_none());
        assert!(notes.matching("0555 111 22 33", T, T, "").is_none());
    }

    #[test]
    fn share_text_with_and_without_who() {
        let d = CallDetails {
            title: "Incoming call".into(),
            when: "Thu 5 Nov 2026, 14:32".into(),
            duration: Some("1:05".into()),
            channel: "Mobile".into(),
            number: "+90 532 111 22 33".into(),
        };
        let plain = details_text(&d, Some("Call me back"));
        assert_eq!(
            share_text(&d, Some(" Anna Smith "), Some("Call me back")),
            format!("Call with Anna Smith\n{plain}")
        );
        assert_eq!(share_text(&d, None, Some("Call me back")), plain);
        assert_eq!(share_text(&d, Some("  "), Some("Call me back")), plain);
        assert_eq!(share_text(&d, None, None), details_text(&d, None));
    }

    fn note(number: &str, at_ms: i64, text: &str) -> CallNote {
        CallNote {
            number: number.into(),
            at_ms,
            text: text.into(),
            edited_ms: at_ms,
        }
    }

    fn sample() -> Notes {
        Notes {
            schema: 1,
            notes: vec![
                note(
                    "+905551112233",
                    1_793_889_120_000,
                    "Bring the invoice\nand the key",
                ),
                note(
                    "0532 444 55 66",
                    1_793_000_000_000,
                    "Plumber Ayse says Tuesday",
                ),
                note("+905559998877", 1_794_000_000_000, "Dentist"),
            ],
        }
    }

    fn names(n: &str) -> Option<String> {
        n.ends_with("2233").then(|| "Anna Smith".to_owned())
    }

    #[test]
    fn note_rows_are_newest_first_and_filtered() {
        let notes = sample();
        let all = notes.rows("  ", names);
        assert_eq!(all.iter().map(|r| r.index).collect::<Vec<_>>(), [2, 0, 1]);
        assert_eq!(all[1].preview, "Bring the invoice\u{2026}");
        assert_eq!(notes.rows("anna", names).len(), 1);
        assert_eq!(notes.rows("ANNA", names)[0].index, 0);
        assert_eq!(notes.rows("444 55", names)[0].index, 1);
        assert_eq!(notes.rows("plumber", names)[0].index, 1);
        assert!(notes.rows("zzz", names).is_empty());
        assert!(Notes::default().rows("", names).is_empty());
    }

    #[test]
    fn row_texts_for_the_notes_page() {
        assert_eq!(row_title(Some(" Ayşe "), "+90 555"), "Ayşe");
        assert_eq!(row_title(Some("  "), " +90 555 "), "+90 555");
        assert_eq!(row_title(None, "+90 555"), "+90 555");
        assert_eq!(
            row_subtitle("Thu 5 Nov 2026, 14:32", "call back"),
            "Thu 5 Nov 2026, 14:32 \u{b7} call back"
        );
        assert_eq!(row_subtitle("Thu", ""), "Thu");
        assert_eq!(
            when_line(0, LocaleTime::default()),
            when_text(0, LocaleTime::default())
        );
        assert!(empty_text().starts_with("No call notes yet."));
    }

    #[test]
    fn all_text_lists_every_note() {
        let text = sample().all_text(names, 0);
        assert_eq!(
            text,
            "+905559998877, Fri 6 Nov 2026, 21:20\nDentist\n\n\
Anna Smith, Thu 5 Nov 2026, 14:32\nBring the invoice\nand the key\n\n\
0532 444 55 66, Mon 26 Oct 2026, 07:33\nPlumber Ayse says Tuesday"
        );
        assert_eq!(Notes::default().all_text(names, 0), "");
        assert!(
            sample()
                .all_text(names, 3600)
                .contains("Thu 5 Nov 2026, 15:32")
        );
    }

    #[test]
    fn has_note_window_number_and_text() {
        let at = 10_000_000;
        let n = Notes {
            schema: 1,
            notes: vec![CallNote {
                number: "+905551234567".into(),
                at_ms: at,
                text: "x".into(),
                edited_ms: at,
            }],
        };
        let w = MATCH_WINDOW_MS;
        assert!(n.has_note("+905551234567", at + w, at + w));
        assert!(!n.has_note("+905551234567", at + w + 1, at + w + 1));
        assert!(n.has_note("+905551234567", at - w, at - w));
        assert!(!n.has_note("+905551234567", at - w - 1, at - w - 1));
        assert!(n.has_note("+905551234567", 0, at * 2));
        // National form of the same number.
        assert!(n.has_note("0555 123 45 67", at, at));
        assert!(!n.has_note("+905559999999", at, at));
        assert!(!n.has_note("", at, at));
        assert!(!n.has_note("private", at, at));
        assert!(!Notes::default().has_note("+905551234567", at, at));
    }

    fn csv_notes() -> Notes {
        let mut n = Notes::default();
        n.set("+905551112233", 1_794_007_800_000, "old, \"quoted\"", 0);
        n.set("0850 000 00 00", 1_794_009_600_000, "=SUM(A1)\nsecond", 0);
        n
    }

    #[test]
    fn notes_csv_empty_is_header_only() {
        assert_eq!(
            Notes::default().to_csv(|_| None, 0),
            "date,time,name,number,note\r\n"
        );
    }

    #[test]
    fn notes_csv_newest_first_and_escaped() {
        let csv = csv_notes().to_csv(|n| n.starts_with("+90").then(|| "Anna, S".to_owned()), 0);
        assert_eq!(
            csv,
            "date,time,name,number,note\r\n\
             2026-11-07,00:00,,0850 000 00 00,\"'=SUM(A1)\nsecond\"\r\n\
             2026-11-06,23:30,\"Anna, S\",+905551112233,\"old, \"\"quoted\"\"\"\r\n"
        );
    }

    #[test]
    fn notes_csv_uses_timezone_and_file_name() {
        let csv = csv_notes().to_csv(|_| None, 3 * 3600);
        assert!(csv.contains("2026-11-07,02:30,"));
        assert_eq!(
            notes_csv_file_name(1_794_007_800_000, 0),
            "rosty-call-notes-2026-11-06.csv"
        );
    }

    #[test]
    fn turkish_texts() {
        crate::lang::with(crate::lang::Lang::Tr, || {
            let when = |order| when_line(T, locale(false, order));
            assert_eq!(when(DateOrder::DayMonthYear), "21 Eyl 2026 Pzt, 14:13");
            assert_eq!(when(DateOrder::MonthDayYear), "Eyl 21, 2026 Pzt, 14:13");
            assert_eq!(when(DateOrder::YearMonthDay), "2026-09-21 Pzt, 14:13");
            let d = details(
                &line(CallType::Outgoing, false, 125),
                "0532",
                None,
                locale(false, DateOrder::DayMonthYear),
            );
            assert_eq!(
                share_text(&d, Some("Ayşe"), Some("Geri ara")),
                format!(
                    "Ayşe ile arama\nNumara: 0532\nZaman: {}\nTür: Giden arama\nSüre: 2:05\nHat: Cep\nNot: Geri ara",
                    d.when
                )
            );
            assert_eq!(
                empty_text(),
                "Henüz arama notu yok. Bir aramanın ayrıntılarından ekleyin."
            );
            assert_eq!(no_match_text(), "Aramanızla eşleşen not yok");
            assert!(
                sample()
                    .to_csv(names, 0)
                    .starts_with("date,time,name,number,note\r\n")
            );
        });
    }
}
