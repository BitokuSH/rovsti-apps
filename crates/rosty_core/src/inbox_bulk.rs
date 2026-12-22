//! Bulk actions for multi-selected inbox rows: which actions apply, pin caps and
//! the notices shown afterwards.

use crate::lang::{self, Lang, pick};
use crate::thread_marks;

/// Most WhatsApp chats that can be pinned.
pub const WA_PIN_LIMIT: usize = 3;

/// Pill text when the WhatsApp pin cap is hit.
fn wa_too_many_pins() -> &'static str {
    pick(
        "You can pin up to 3 WhatsApp chats",
        "En fazla 3 WhatsApp sohbeti sabitleyebilirsiniz",
    )
}

/// What the inbox knows about one selected row.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, serde::Serialize, serde::Deserialize)]
#[serde(default)]
pub struct BulkFacts {
    /// Row has unread messages.
    pub unread: bool,
    /// Row is muted.
    pub muted: bool,
    /// Row is pinned.
    pub pinned: bool,
    /// Row is archived.
    pub archived: bool,
    /// Row is a WhatsApp chat.
    pub whatsapp: bool,
    /// Row is an SMS conversation.
    pub sms: bool,
    /// Row is SMS only (no WhatsApp side), so it can be deleted locally.
    pub sms_only: bool,
}

/// An action applicable to a whole selection.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash, serde::Serialize, serde::Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum BulkAction {
    /// Mark as read.
    MarkRead,
    /// Mark as unread.
    MarkUnread,
    /// Mute.
    Mute,
    /// Unmute.
    Unmute,
    /// Pin.
    Pin,
    /// Unpin.
    Unpin,
    /// Archive.
    Archive,
    /// Move out of the archive.
    Unarchive,
    /// Delete the conversations.
    Delete,
}

impl BulkAction {
    /// Button label.
    pub fn label(self) -> &'static str {
        match self {
            Self::MarkRead => pick("Mark read", "Okundu İşaretle"),
            Self::MarkUnread => pick("Mark unread", "Okunmadı İşaretle"),
            Self::Mute => pick("Mute", "Sessize Al"),
            Self::Unmute => pick("Unmute", "Sesi Aç"),
            Self::Pin => pick("Pin", "Sabitle"),
            Self::Unpin => pick("Unpin", "Sabitlemeyi Kaldır"),
            Self::Archive => pick("Archive", "Arşivle"),
            Self::Unarchive => pick("Unarchive", "Arşivden Çıkar"),
            Self::Delete => pick("Delete", "Sil"),
        }
    }

    /// Whether the action needs a confirmation.
    pub fn is_destructive(self) -> bool {
        matches!(self, Self::Delete)
    }
}

/// Actions to offer for `selected`, in display order.
pub fn actions(selected: &[BulkFacts], in_archive: bool) -> Vec<BulkAction> {
    if selected.is_empty() {
        return Vec::new();
    }
    let mut out = Vec::with_capacity(5);
    out.push(if selected.iter().any(|r| r.unread) {
        BulkAction::MarkRead
    } else {
        BulkAction::MarkUnread
    });
    out.push(if selected.iter().all(|r| r.muted) {
        BulkAction::Unmute
    } else {
        BulkAction::Mute
    });
    if !in_archive {
        out.push(if selected.iter().all(|r| r.pinned) {
            BulkAction::Unpin
        } else {
            BulkAction::Pin
        });
    }
    out.push(if in_archive {
        BulkAction::Unarchive
    } else {
        BulkAction::Archive
    });
    if selected.iter().all(|r| r.sms_only) {
        out.push(BulkAction::Delete);
    }
    out
}

/// Checks that pinning the unpinned rows of `selected` stays within both caps.
pub fn pin_room(
    already_pinned_wa: usize,
    already_pinned_sms: usize,
    selected: &[BulkFacts],
) -> Result<(), &'static str> {
    let new_wa = selected.iter().filter(|r| r.whatsapp && !r.pinned).count();
    let new_sms = selected.iter().filter(|r| r.sms && !r.pinned).count();
    if already_pinned_wa + new_wa > WA_PIN_LIMIT {
        return Err(wa_too_many_pins());
    }
    if already_pinned_sms + new_sms > thread_marks::MAX_LOCAL_PINS {
        return Err(thread_marks::too_many_pins());
    }
    Ok(())
}

/// "1 chat" / "3 chats" (English only: Turkish keeps the noun singular).
fn chats(n: usize) -> String {
    format!("{n} {}", if n == 1 { "chat" } else { "chats" })
}

/// "1 conversation" / "3 conversations" (English only).
fn conversations(n: usize) -> String {
    let noun = if n == 1 {
        "conversation"
    } else {
        "conversations"
    };
    format!("{n} {noun}")
}

/// Pill text after `action` succeeded on `n` rows.
pub fn done_notice(action: BulkAction, n: usize) -> String {
    match (action, lang::current()) {
        (BulkAction::MarkRead, Lang::En) => format!("Marked {} as read", chats(n)),
        (BulkAction::MarkRead, Lang::Tr) => format!("{n} sohbet okundu işaretlendi"),
        (BulkAction::MarkUnread, Lang::En) => format!("Marked {} as unread", chats(n)),
        (BulkAction::MarkUnread, Lang::Tr) => format!("{n} sohbet okunmadı işaretlendi"),
        (BulkAction::Mute, Lang::En) => format!("Muted {}", chats(n)),
        (BulkAction::Mute, Lang::Tr) => format!("{n} sohbet sessize alındı"),
        (BulkAction::Unmute, Lang::En) => format!("Unmuted {}", chats(n)),
        (BulkAction::Unmute, Lang::Tr) => format!("{n} sohbetin sesi açıldı"),
        (BulkAction::Pin, Lang::En) => format!("Pinned {}", chats(n)),
        (BulkAction::Pin, Lang::Tr) => format!("{n} sohbet sabitlendi"),
        (BulkAction::Unpin, Lang::En) => format!("Unpinned {}", chats(n)),
        (BulkAction::Unpin, Lang::Tr) => format!("{n} sohbetin sabitlemesi kaldırıldı"),
        (BulkAction::Archive, Lang::En) => format!("Archived {}", chats(n)),
        (BulkAction::Archive, Lang::Tr) => format!("{n} sohbet arşivlendi"),
        (BulkAction::Unarchive, Lang::En) => format!("Unarchived {}", chats(n)),
        (BulkAction::Unarchive, Lang::Tr) => format!("{n} sohbet arşivden çıkarıldı"),
        (BulkAction::Delete, Lang::En) => format!("Deleted {}", conversations(n)),
        (BulkAction::Delete, Lang::Tr) => format!("{n} sohbet silindi"),
    }
}

/// Confirmation text before deleting `n` conversations.
pub fn delete_prompt(n: usize) -> String {
    match lang::current() {
        Lang::En => format!("Delete {}? This can't be undone.", conversations(n)),
        Lang::Tr => format!("{n} sohbet silinsin mi? Bu geri alınamaz."),
    }
}

/// Pill text when only some rows succeeded.
pub fn partial_notice(done: usize, failed: usize) -> String {
    match lang::current() {
        Lang::En => format!("{} done; {failed} failed", chats(done)),
        Lang::Tr => format!("{done} sohbet tamamlandı; {failed} başarısız"),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use BulkAction::*;

    fn wa() -> BulkFacts {
        BulkFacts {
            whatsapp: true,
            ..Default::default()
        }
    }
    fn sms() -> BulkFacts {
        BulkFacts {
            sms: true,
            sms_only: true,
            ..Default::default()
        }
    }

    #[test]
    fn empty_selection_has_no_actions() {
        assert!(actions(&[], false).is_empty());
    }

    #[test]
    fn mixed_selection() {
        let rows = [
            BulkFacts {
                unread: true,
                ..wa()
            },
            sms(),
        ];
        assert_eq!(actions(&rows, false), vec![MarkRead, Mute, Pin, Archive]);
    }

    #[test]
    fn all_read_offers_mark_unread() {
        assert_eq!(actions(&[sms()], false)[0], MarkUnread);
    }

    #[test]
    fn all_muted_and_pinned() {
        let r = BulkFacts {
            muted: true,
            pinned: true,
            ..sms()
        };
        assert_eq!(
            actions(&[r, r], false),
            vec![MarkUnread, Unmute, Unpin, Archive, Delete]
        );
        let half = [r, sms()];
        let a = actions(&half, false);
        assert!(a.contains(&Mute) && a.contains(&Pin));
    }

    #[test]
    fn archive_view() {
        let r = BulkFacts {
            pinned: true,
            ..sms()
        };
        let a = actions(&[r], true);
        assert_eq!(a, vec![MarkUnread, Mute, Unarchive, Delete]);
    }

    #[test]
    fn whatsapp_row_hides_delete() {
        assert!(!actions(&[sms(), wa()], false).contains(&Delete));
        assert!(actions(&[sms(), sms()], false).contains(&Delete));
    }

    #[test]
    fn destructive_and_labels() {
        assert!(Delete.is_destructive());
        for a in [
            MarkRead, MarkUnread, Mute, Unmute, Pin, Unpin, Archive, Unarchive,
        ] {
            assert!(!a.is_destructive());
        }
        assert_eq!(MarkRead.label(), "Mark read");
        assert_eq!(MarkUnread.label(), "Mark unread");
        assert_eq!(Mute.label(), "Mute");
        assert_eq!(Unmute.label(), "Unmute");
        assert_eq!(Pin.label(), "Pin");
        assert_eq!(Unpin.label(), "Unpin");
        assert_eq!(Archive.label(), "Archive");
        assert_eq!(Unarchive.label(), "Unarchive");
        assert_eq!(Delete.label(), "Delete");
    }

    #[test]
    fn wa_pin_cap() {
        assert_eq!(pin_room(1, 0, &[wa(), wa()]), Ok(()));
        assert_eq!(
            pin_room(2, 0, &[wa(), wa()]),
            Err("You can pin up to 3 WhatsApp chats")
        );
        let pinned = BulkFacts {
            pinned: true,
            ..wa()
        };
        assert_eq!(pin_room(3, 0, &[pinned]), Ok(()));
    }

    #[test]
    fn sms_pin_cap() {
        assert_eq!(pin_room(0, 4, &[sms()]), Ok(()));
        assert_eq!(
            pin_room(0, 4, &[sms(), sms()]),
            Err(thread_marks::TOO_MANY_PINS)
        );
        assert_eq!(pin_room(3, 5, &[]), Ok(()));
    }

    #[test]
    fn done_notices() {
        let cases = [
            (MarkRead, "Marked 1 chat as read", "Marked 3 chats as read"),
            (
                MarkUnread,
                "Marked 1 chat as unread",
                "Marked 3 chats as unread",
            ),
            (Mute, "Muted 1 chat", "Muted 3 chats"),
            (Unmute, "Unmuted 1 chat", "Unmuted 3 chats"),
            (Pin, "Pinned 1 chat", "Pinned 3 chats"),
            (Unpin, "Unpinned 1 chat", "Unpinned 3 chats"),
            (Archive, "Archived 1 chat", "Archived 3 chats"),
            (Unarchive, "Unarchived 1 chat", "Unarchived 3 chats"),
            (Delete, "Deleted 1 conversation", "Deleted 3 conversations"),
        ];
        for (a, one, many) in cases {
            assert_eq!(done_notice(a, 1), one);
            assert_eq!(done_notice(a, 3), many);
        }
    }

    #[test]
    fn prompts_and_partial() {
        assert_eq!(
            delete_prompt(2),
            "Delete 2 conversations? This can't be undone."
        );
        assert_eq!(
            delete_prompt(1),
            "Delete 1 conversation? This can't be undone."
        );
        assert_eq!(partial_notice(3, 1), "3 chats done; 1 failed");
        assert_eq!(partial_notice(1, 2), "1 chat done; 2 failed");
    }
}

#[cfg(test)]
mod turkish_tests {
    use super::*;
    use crate::lang::{Lang, with};

    #[test]
    fn labels_and_notices() {
        with(Lang::Tr, || {
            let cases = [
                (
                    BulkAction::MarkRead,
                    "Okundu İşaretle",
                    "3 sohbet okundu işaretlendi",
                ),
                (
                    BulkAction::MarkUnread,
                    "Okunmadı İşaretle",
                    "3 sohbet okunmadı işaretlendi",
                ),
                (BulkAction::Mute, "Sessize Al", "3 sohbet sessize alındı"),
                (BulkAction::Unmute, "Sesi Aç", "3 sohbetin sesi açıldı"),
                (BulkAction::Pin, "Sabitle", "3 sohbet sabitlendi"),
                (
                    BulkAction::Unpin,
                    "Sabitlemeyi Kaldır",
                    "3 sohbetin sabitlemesi kaldırıldı",
                ),
                (BulkAction::Archive, "Arşivle", "3 sohbet arşivlendi"),
                (
                    BulkAction::Unarchive,
                    "Arşivden Çıkar",
                    "3 sohbet arşivden çıkarıldı",
                ),
                (BulkAction::Delete, "Sil", "3 sohbet silindi"),
            ];
            for (action, label, done) in cases {
                assert_eq!(action.label(), label);
                assert_eq!(done_notice(action, 3), done);
            }
            assert_eq!(delete_prompt(1), "1 sohbet silinsin mi? Bu geri alınamaz.");
            assert_eq!(partial_notice(3, 1), "3 sohbet tamamlandı; 1 başarısız");
            let wa = BulkFacts {
                whatsapp: true,
                ..Default::default()
            };
            let sms = BulkFacts {
                sms: true,
                ..Default::default()
            };
            assert_eq!(
                pin_room(3, 0, &[wa]),
                Err("En fazla 3 WhatsApp sohbeti sabitleyebilirsiniz")
            );
            assert_eq!(
                pin_room(0, 5, &[sms]),
                Err("En fazla 5 SMS sohbeti sabitleyebilirsiniz")
            );
            // The wire name of an action is not a label.
            assert_eq!(
                serde_json::to_string(&BulkAction::MarkRead).expect("ok"),
                "\"mark_read\""
            );
        });
    }
}
