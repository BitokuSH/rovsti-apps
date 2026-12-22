//! Export of a chat as plain text, for the share sheet or a saved file.

use crate::call_log::{civil_from_days, day_key};
use crate::lang::{month_short, pick};
use crate::number_format::file_slug_opt;
use crate::say;

const SECS_PER_DAY: i64 = 86_400;

/// One message of the export, oldest first.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct ExportLine<'a> {
    pub at_ms: i64,
    pub author: &'a str,
    pub text: &'a str,
}

fn date_label(day: i64) -> String {
    let (year, month, d) = civil_from_days(day);
    format!("{d} {} {year}", month_short(month))
}

fn iso_date(day: i64) -> String {
    let (year, month, d) = civil_from_days(day);
    format!("{year:04}-{month:02}-{d:02}")
}

/// The chat as text: a header, a blank line, then [`block_text`].
pub fn export_text(title: &str, lines: &[ExportLine<'_>], tz_offset_s: i32) -> String {
    let mut out = say!("Chat with {title}\n", "Sohbet: {title}\n");
    let block = block_text(lines, tz_offset_s);
    if !block.is_empty() {
        out.push('\n');
        out.push_str(&block);
    }
    out
}

/// The messages as text without a header: a "-- 12 Nov 2026 --" line at each local
/// day change (days separated by a blank line) and "[14:05] Ada: text" per message.
/// Continuation lines are indented by two spaces, blank messages are skipped, the
/// text ends with a newline unless nothing is left.
pub fn block_text(lines: &[ExportLine<'_>], tz_offset_s: i32) -> String {
    let mut out = String::new();
    let mut day = None;
    for line in lines {
        if line.text.trim().is_empty() {
            continue;
        }
        let d = day_key(line.at_ms, tz_offset_s);
        if day != Some(d) {
            if day.is_some() {
                out.push('\n');
            }
            day = Some(d);
            out.push_str(&format!("-- {} --\n", date_label(d)));
        }
        let secs = (line.at_ms.div_euclid(1000) + i64::from(tz_offset_s)).rem_euclid(SECS_PER_DAY);
        let (h, m) = (secs / 3600, secs % 3600 / 60);
        let mut parts = line.text.trim_end().lines();
        let first = parts.next().unwrap_or_default();
        out.push_str(&format!("[{h:02}:{m:02}] {}: {first}\n", line.author));
        for rest in parts {
            if rest.trim().is_empty() {
                continue;
            }
            out.push_str("  ");
            out.push_str(rest);
            out.push('\n');
        }
    }
    out
}

/// "chat-ada-2026-11-12.txt", or "chat-2026-11-12.txt" without a usable title.
pub fn export_file_name(title: &str, now_ms: i64, tz_offset_s: i32) -> String {
    let date = iso_date(day_key(now_ms, tz_offset_s));
    match file_slug_opt(title) {
        Some(slug) => format!("chat-{slug}-{date}.txt"),
        None => format!("chat-{date}.txt"),
    }
}

/// The pill after the "Save as" sheet answered for an exported chat. `partial` is true
/// when older messages were not loaded, so the file holds only part of the chat.
pub fn export_notice(ok: bool, partial: bool) -> &'static str {
    match (ok, partial) {
        (false, _) => pick("Couldn't export", "Dışa aktarılamadı"),
        (true, true) => pick(
            "Exported the loaded messages",
            "Yüklenen mesajlar dışa aktarıldı",
        ),
        (true, false) => pick("Chat exported", "Sohbet dışa aktarıldı"),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    // 2026-11-12 14:05:00 UTC
    const T: i64 = 1_794_492_300_000;
    const DAY: i64 = 86_400_000;

    fn line<'a>(at_ms: i64, author: &'a str, text: &'a str) -> ExportLine<'a> {
        ExportLine {
            at_ms,
            author,
            text,
        }
    }

    #[test]
    fn export_groups_by_local_day() {
        let lines = [
            line(T, "Ada", "hi"),
            line(T + 60_000, "Me", "hello"),
            line(T + DAY, "Ada", "next"),
        ];
        let out = export_text("Ada", &lines, 0);
        assert_eq!(
            out,
            "Chat with Ada\n\n-- 12 Nov 2026 --\n[14:05] Ada: hi\n[14:06] Me: hello\n\n-- 13 Nov 2026 --\n[14:05] Ada: next\n"
        );
        // +10h pushes the first message to the next local day.
        let out = export_text("Ada", &lines[..1], 10 * 3600);
        assert!(out.contains("-- 13 Nov 2026 --\n[00:05] Ada: hi"));
    }

    #[test]
    fn block_text_is_export_minus_header() {
        let lines = [line(T, "Ada", "hi"), line(T + DAY, "Me", "next\nmore")];
        let export = export_text("Ada", &lines, 0);
        let block = block_text(&lines, 0);
        assert_eq!(export, format!("Chat with Ada\n\n{block}"));
        assert!(block.starts_with("-- 12 Nov 2026 --\n"));
        assert_eq!(block_text(&[line(T, "A", " ")], 0), "");
    }

    #[test]
    fn export_indents_multiline() {
        let out = export_text("A", &[line(T, "Ada", "one\ntwo\n\nthree")], 0);
        assert!(out.ends_with("[14:05] Ada: one\n  two\n  three\n"));
    }

    #[test]
    fn export_skips_blank() {
        let out = export_text("A", &[line(T, "Ada", "  \n")], 0);
        assert_eq!(out, "Chat with A\n");
    }

    #[test]
    fn file_name_slugs_title() {
        assert_eq!(
            export_file_name("Ada Lovelace!", T, 0),
            "chat-Ada-Lovelace-2026-11-12.txt"
        );
    }

    #[test]
    fn file_name_without_title() {
        assert_eq!(export_file_name(" ?? ", T, 0), "chat-2026-11-12.txt");
    }

    #[test]
    fn export_notice_tells_partial_and_failed() {
        assert_eq!(export_notice(true, false), "Chat exported");
        assert_eq!(export_notice(true, true), "Exported the loaded messages");
        assert_eq!(export_notice(false, true), "Couldn't export");
    }
}

#[cfg(test)]
mod turkish_tests {
    use super::*;
    use crate::lang::{Lang, with};

    #[test]
    fn export_reads_turkish() {
        with(Lang::Tr, || {
            let lines = [ExportLine {
                at_ms: 1_794_492_300_000,
                author: "Ada",
                text: "selam",
            }];
            assert_eq!(
                export_text("Ada", &lines, 0),
                "Sohbet: Ada\n\n-- 12 Kas 2026 --\n[14:05] Ada: selam\n"
            );
            assert_eq!(export_notice(true, false), "Sohbet dışa aktarıldı");
            assert_eq!(
                export_notice(true, true),
                "Yüklenen mesajlar dışa aktarıldı"
            );
            assert_eq!(export_notice(false, true), "Dışa aktarılamadı");
            // A file name is the same in every language.
            assert_eq!(
                export_file_name("Ada", 1_794_492_300_000, 0),
                "chat-Ada-2026-11-12.txt"
            );
        });
    }
}
