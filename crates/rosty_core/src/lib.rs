//! Platform-free domain types shared by Rosty Phone, Messages, Contacts and Stops.
//!
//! Nothing in this crate touches GPUI, JNI or the network, so it builds and
//! tests on any host in seconds.

pub mod audio;
pub mod avatar;
pub mod birthday_reminder;
pub mod blocklist;
pub mod call;
pub mod call_log;
pub mod call_log_query;
pub mod call_notes;
pub mod call_recording;
pub mod call_stats;
pub mod caller_id;
pub mod calling_code;
pub mod chat_export;
pub mod chat_find;
pub mod chat_gallery;
/// Wall clock for rendered times, with a fixed-instant override for tests.
pub mod clock;
pub mod contact;
pub mod contact_card;
/// Clean up filters: contacts without a number, name, photo or group.
pub mod contact_cleanup;
/// Contacts as CSV (Google and Outlook): export, import, file name.
pub mod contact_csv;
/// Birthdays and anniversaries: parsing, next occurrence, upcoming list.
pub mod contact_dates;
/// Duplicate detection and merging of contacts.
pub mod contact_dupes;
pub mod contact_edit;
/// Search in contact details: company, title, nickname, note, address, email, website.
pub mod contact_find;
/// Frequently contacted people from the local call log.
pub mod contact_frequent;
/// Calls with one contact on the card: limits, header, permission text.
pub mod contact_history;
/// Birthdays and anniversaries as an iCalendar (.ics) file.
pub mod contact_ics;
/// Contacts shared to the app: .vcf files and text.
pub mod contact_intake;
/// My card and emergency contacts: lookup, row texts, toggle, share text.
pub mod contact_me;
/// Per-contact ringtone and voicemail options, and the Home screen shortcut spec.
pub mod contact_options;
pub mod contact_photo;
/// Select mode in the Contacts list: export ids, group changes, notices, contact text.
/// Quick actions on a contact row.
pub mod contact_quick;
/// Recently added / edited contacts and the recently viewed list.
pub mod contact_recent;
/// Scan to add: QR decoding and the payload parser.
pub mod contact_scan;
pub mod contact_select;
/// Counts over the whole address book.
pub mod contact_stats;
/// Local trash for deleted contacts: retention, restore, texts.
pub mod contact_trash;
pub mod contacts_prefs;
pub mod contacts_view;
/// Header copy choices: name, number or WhatsApp ID.
pub mod copy_choices;
pub mod date_detect;
pub mod date_jump;
pub mod dial;
pub mod forward;
pub mod global_search;
/// Group utilities: SMS and email recipients, .vcf file name.
pub mod group_tools;
pub mod import_plan;
pub mod inbox;
/// Bulk actions for multi-selected inbox rows: availability, pin caps, notices.
pub mod inbox_bulk;
/// Inbox filter chips: matching, counts, visibility and labels.
pub mod inbox_filter;
/// OpenStreetMap links and share text for locations.
/// The language of the sentences for people, set by the app; `say!` and `pick` choose between English and Turkish.
pub mod lang;
pub mod location_link;
pub mod lru;
pub mod message_info;
/// Reminders attached to a single message.
pub mod message_reminder;
pub mod mms_pdu;
pub mod msg_backup;
pub mod multi_select;
pub mod mute;
pub mod names;
pub mod notify;
pub mod number_format;
pub mod otp;
pub mod pending_delete;
pub mod phone_number;
pub mod quick_replies;
pub mod recents;
pub mod redact;
pub mod reminder;
pub mod scene;
pub mod schedule;
pub mod search;
pub mod settings;
pub mod setup;
pub mod shared_card;
pub mod sim;
pub mod small_text;
pub mod sms;
pub mod sms_timeline;
pub mod spam;
pub mod speed_dial;
pub mod starred;
pub mod t9;
pub mod text_detect;
/// Chat text size setting.
pub mod text_scale;
pub mod thread;
/// Local pinned, archived and unread marks for SMS threads.
pub mod thread_marks;
pub mod unread_jump;
pub mod vault;
pub mod vcard;
pub mod voice_player;
/// The WhatsApp account and history: statuses, privacy, profile, search, older history, media re-upload (E6-WA R7).
pub mod wa_account;
/// WhatsApp message actions: edit, forward, mentions, link previews, message info, disappearing messages.
pub mod wa_actions;
/// WhatsApp groups: roles, members, notice lines, invite links, bulk results, communities (E6-WA R6).
pub mod wa_group;
/// WhatsApp identity: LID and phone-number ids of one person, the canonical key, the name rule.
pub mod wa_identity;
pub mod wa_rich;
pub mod wire;

pub use contact::{Contact, ContactId};
pub use phone_number::{PhoneNumber, PhoneNumberError};
pub use thread::{Channel, Message, MessageDirection, ThreadId};
