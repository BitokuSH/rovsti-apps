//! State of the "jump to latest" button and the unread divider in a chat.

use crate::lang::pick;
use crate::say;

const BADGE_CAP: u32 = 99;

/// Tracks whether the user is scrolled away from the newest message and how
/// many incoming messages arrived meanwhile.
#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct JumpState {
    away: bool,
    unseen: u32,
}

impl JumpState {
    /// Called on every scroll; reaching the end clears the badge.
    pub fn scrolled(&mut self, at_end: bool) {
        if at_end {
            self.away = false;
            self.unseen = 0;
        } else {
            self.away = true;
        }
    }

    /// Incoming messages count only while the user is away from the end.
    pub fn arrived(&mut self, incoming: u32) {
        if self.away {
            self.unseen = self.unseen.saturating_add(incoming);
        }
    }

    /// Whether the jump button should be shown.
    pub fn visible(&self) -> bool {
        self.away
    }

    /// Badge text: "3", "99+", or `None` when nothing is unseen.
    pub fn badge(&self) -> Option<String> {
        match self.unseen {
            0 => None,
            n if n > BADGE_CAP => Some(format!("{BADGE_CAP}+")),
            n => Some(n.to_string()),
        }
    }
}

/// Index of the item where the last `unread` incoming items begin
/// (oldest-first input). Falls back to the first incoming item when fewer
/// are loaded; `None` when there is nothing unread or no incoming item.
pub fn unread_divider(incoming: &[bool], unread: u32) -> Option<usize> {
    if unread == 0 {
        return None;
    }
    let mut left = unread;
    let mut found = None;
    for (i, _) in incoming.iter().enumerate().rev().filter(|(_, inc)| **inc) {
        found = Some(i);
        left -= 1;
        if left == 0 {
            break;
        }
    }
    found
}

/// Text of the unread divider.
/// How many items a page reload added after the ones already shown, for
/// [`JumpState::arrived`] (a reload that dropped items adds none).
pub fn newly_arrived(before: usize, after: usize) -> u32 {
    u32::try_from(after.saturating_sub(before)).unwrap_or(u32::MAX)
}

pub fn divider_label(unread: u32) -> String {
    if unread == 1 {
        pick("1 unread message", "1 okunmamış mesaj").to_string()
    } else {
        say!("{unread} unread messages", "{unread} okunmamış mesaj")
    }
}

/// Index of the next chat with unread messages after `current`, wrapping
/// around the end of `order` (each entry is a key and whether it is unread).
/// Never returns `current`; without a (found) `current` the first unread
/// entry is returned. `None` when no other chat is unread.
pub fn next_unread<K: PartialEq>(order: &[(K, bool)], current: Option<&K>) -> Option<usize> {
    let start = current
        .and_then(|c| order.iter().position(|(k, _)| k == c))
        .map_or(0, |i| i + 1);
    (0..order.len())
        .map(|step| (start + step) % order.len())
        .find(|&i| order[i].1 && current != Some(&order[i].0))
}

/// Label of the "next unread" button given how many other chats are unread:
/// `None`, "Next unread" (one) or "Next unread · 3".
pub fn next_unread_label(others: usize) -> Option<String> {
    match others {
        0 => None,
        1 => Some(pick("Next unread", "Sonraki okunmamış").to_string()),
        n => Some(say!("Next unread · {n}", "Sonraki okunmamış · {n}")),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn next_unread_wraps_and_skips_current() {
        let order = [("a", false), ("b", true), ("c", false), ("d", true)];
        assert_eq!(next_unread(&order, Some(&"a")), Some(1));
        assert_eq!(next_unread(&order, Some(&"b")), Some(3));
        assert_eq!(next_unread(&order, Some(&"d")), Some(1));
        assert_eq!(next_unread(&order, Some(&"c")), Some(3));
        assert_eq!(next_unread(&order, None), Some(1));
        assert_eq!(next_unread(&order, Some(&"zzz")), Some(1));
    }

    #[test]
    fn next_unread_none_when_only_current_or_nothing() {
        assert_eq!(next_unread(&[("a", true)], Some(&"a")), None);
        assert_eq!(next_unread(&[("a", true), ("b", false)], Some(&"a")), None);
        assert_eq!(next_unread(&[("a", false), ("b", false)], Some(&"a")), None);
        assert_eq!(next_unread::<&str>(&[], None), None);
        assert_eq!(next_unread(&[("a", true)], None), Some(0));
    }

    #[test]
    fn next_unread_label_counts() {
        assert_eq!(next_unread_label(0), None);
        assert_eq!(next_unread_label(1).as_deref(), Some("Next unread"));
        assert_eq!(next_unread_label(3).as_deref(), Some("Next unread · 3"));
    }

    #[test]
    fn badge_counts_only_while_away() {
        let mut s = JumpState::default();
        s.arrived(2);
        assert_eq!(s.badge(), None);
        assert!(!s.visible());
        s.scrolled(false);
        assert!(s.visible());
        s.arrived(2);
        s.arrived(1);
        assert_eq!(s.badge().as_deref(), Some("3"));
    }

    #[test]
    fn badge_caps_at_99() {
        let mut s = JumpState::default();
        s.scrolled(false);
        s.arrived(99);
        assert_eq!(s.badge().as_deref(), Some("99"));
        s.arrived(1);
        assert_eq!(s.badge().as_deref(), Some("99+"));
        s.arrived(u32::MAX);
        assert_eq!(s.badge().as_deref(), Some("99+"));
    }

    #[test]
    fn reaching_the_end_clears() {
        let mut s = JumpState::default();
        s.scrolled(false);
        s.arrived(4);
        s.scrolled(true);
        assert!(!s.visible());
        assert_eq!(s.badge(), None);
        s.arrived(1);
        assert_eq!(s.badge(), None);
    }

    #[test]
    fn divider_before_the_last_unread_incoming() {
        // out, in, in, out, in, in
        let items = [false, true, true, false, true, true];
        assert_eq!(unread_divider(&items, 2), Some(4));
        assert_eq!(unread_divider(&items, 3), Some(2));
        assert_eq!(unread_divider(&items, 0), None);
    }

    #[test]
    fn divider_with_fewer_loaded() {
        let items = [false, true, false, true];
        assert_eq!(unread_divider(&items, 10), Some(1));
        assert_eq!(unread_divider(&[false, false], 3), None);
        assert_eq!(unread_divider(&[], 1), None);
    }

    #[test]
    fn newly_arrived_counts_growth_only() {
        assert_eq!(newly_arrived(3, 5), 2);
        assert_eq!(newly_arrived(5, 5), 0);
        assert_eq!(newly_arrived(5, 3), 0);
    }

    #[test]
    fn divider_label_plural() {
        assert_eq!(divider_label(1), "1 unread message");
        assert_eq!(divider_label(5), "5 unread messages");
    }
}

#[cfg(test)]
mod turkish_tests {
    use super::*;
    use crate::lang::{Lang, with};

    #[test]
    fn labels() {
        with(Lang::Tr, || {
            assert_eq!(divider_label(1), "1 okunmamış mesaj");
            assert_eq!(divider_label(4), "4 okunmamış mesaj");
            assert_eq!(next_unread_label(0), None);
            assert_eq!(next_unread_label(1).as_deref(), Some("Sonraki okunmamış"));
            assert_eq!(
                next_unread_label(3).as_deref(),
                Some("Sonraki okunmamış · 3")
            );
        });
    }
}
