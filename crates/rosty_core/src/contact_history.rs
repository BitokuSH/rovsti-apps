//! Calls with one contact on the card. The matching is
//! [`recents::history`](crate::recents::history) and the line text is
//! [`recents::history_text`](crate::recents::history_text); this module only
//! holds the limits, the header and the permission text.

use crate::{lang::pick, say};

use crate::{
    contacts_view::recent_when,
    recents::{HistoryLine, LocaleTime, history_text},
};

/// Calls shown on the card.
pub const CARD_LIMIT: usize = 5;
/// Newest call-log rows read to find them.
pub const PULL_LIMIT: usize = 500;

/// "3 calls", "1 call"; `None` when there are none.
pub fn summary(lines: &[HistoryLine]) -> Option<String> {
    match lines.len() {
        0 => None,
        1 => Some(pick("1 call", "1 arama").to_owned()),
        n => Some(say!("{n} calls", "{n} arama")),
    }
}

/// [`summary`] plus when the newest call was: "3 calls, last call 2 days ago".
pub fn summary_at(lines: &[HistoryLine], now_ms: i64, tz_offset_s: i32) -> Option<String> {
    let count = summary(lines)?;
    let newest = lines.iter().map(|l| l.date_ms).max()?;
    let when = recent_when(newest, now_ms, tz_offset_s);
    let when = if when == pick("Today", "Bugün") || when == pick("Yesterday", "Dün") {
        when.to_lowercase()
    } else {
        when
    };
    Some(say!(
        "{count}, last call {when}",
        "{count}, son arama {when}"
    ))
}

/// Title and detail of the lines the card shows: the newest [`CARD_LIMIT`].
pub fn history_rows(
    lines: &[HistoryLine],
    now_ms: i64,
    locale: LocaleTime,
) -> Vec<(String, String)> {
    lines
        .iter()
        .take(CARD_LIMIT)
        .map(|line| history_text(line, now_ms, locale))
        .collect()
}

/// Title and body of the call-log permission prompt.
pub fn permission_text() -> (&'static str, &'static str) {
    (
        pick(
            "Show calls with this contact?",
            "Bu kişiyle yapılan aramalar gösterilsin mi?",
        ),
        pick(
            "Rosty Contacts reads your call log on this phone only.",
            "Rosty Kişiler arama kaydınızı yalnızca bu telefonda okur.",
        ),
    )
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{
        call_log::{CallType, EntryRef},
        contact_dates::local_day,
    };

    const DAY_MS: i64 = 86_400_000;
    const NOW: i64 = 1_700_000_000_000;

    fn line(id: i64, date_ms: i64) -> HistoryLine {
        HistoryLine {
            entry: EntryRef::Log(id),
            blocked: false,
            call_type: CallType::Incoming,
            whatsapp: false,
            date_ms,
            duration_s: 10,
            number: "555".to_owned(),
        }
    }

    #[test]
    fn history_rows_map_lines_and_stop_at_the_card_limit() {
        let lines: Vec<HistoryLine> = (0..8).map(|i| line(i, NOW - i * 1000)).collect();
        let rows = history_rows(&lines, NOW, LocaleTime::default());
        assert_eq!(rows.len(), CARD_LIMIT);
        assert_eq!(rows[0].0, "Incoming call");
        assert!(rows[0].1.ends_with("0:10"), "{:?}", rows[0]);
        assert!(history_rows(&[], NOW, LocaleTime::default()).is_empty());
    }

    #[test]
    fn summary_counts_calls() {
        assert_eq!(summary(&[]), None);
        assert_eq!(summary(&[line(1, NOW)]).as_deref(), Some("1 call"));
        let many = [line(1, NOW), line(2, NOW), line(3, NOW)];
        assert_eq!(summary(&many).as_deref(), Some("3 calls"));
    }

    #[test]
    fn summary_at_names_the_newest_call() {
        assert_eq!(summary_at(&[], NOW, 0), None);
        let lines = [line(1, NOW - 2 * DAY_MS), line(2, NOW - 4 * DAY_MS)];
        assert_eq!(local_day(NOW, 0) - local_day(NOW - 2 * DAY_MS, 0), 2);
        assert_eq!(
            summary_at(&lines, NOW, 0).as_deref(),
            Some("2 calls, last call 2 days ago")
        );
        assert_eq!(
            summary_at(&[line(1, NOW)], NOW, 0).as_deref(),
            Some("1 call, last call today")
        );
        assert_eq!(
            summary_at(&[line(1, NOW - DAY_MS)], NOW, 0).as_deref(),
            Some("1 call, last call yesterday")
        );
    }

    #[test]
    fn permission_text_is_fixed() {
        let (title, body) = permission_text();
        assert_eq!(title, "Show calls with this contact?");
        assert!(body.contains("this phone only"));
    }

    #[test]
    fn turkish_texts() {
        use crate::lang::{Lang, with};
        with(Lang::Tr, || {
            assert_eq!(summary(&[line(1, NOW)]).as_deref(), Some("1 arama"));
            let two = [line(1, NOW), line(2, NOW - DAY_MS)];
            assert_eq!(
                summary_at(&two, NOW, 0).as_deref(),
                Some("2 arama, son arama bugün")
            );
            assert_eq!(
                summary_at(&two[1..], NOW, 0).as_deref(),
                Some("1 arama, son arama dün")
            );
            let old = [line(1, NOW - 3 * DAY_MS)];
            assert_eq!(
                summary_at(&old, NOW, 0).as_deref(),
                Some("1 arama, son arama 3 gün önce")
            );
            assert!(permission_text().0.ends_with("gösterilsin mi?"));
        });
    }
}
