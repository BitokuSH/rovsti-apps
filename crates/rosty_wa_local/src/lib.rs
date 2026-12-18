#![cfg_attr(test, allow(clippy::unwrap_used))]

//! Contacts' on-device WhatsApp link (`_bmad-output/kotlin-ui/plans/wa-local-people.md`): a second linked device of
//! the user's account that lives inside the Contacts app and is used only for people sync, so the address book
//! numbers and the profile pictures never pass through the gateway. Messages and calls stay on the gateway.
//!
//! * [`store`]: whatsapp-rust's storage backend as one serde document.
//! * [`seal`]: that document sealed (AES-256-GCM) into `noBackupFilesDir/wa-local.bin`.
//! * [`net`]: the chat socket and HTTP over rustls with the pure-Rust graviola provider (no NDK needed).
//! * [`people`]: WhatsApp's answers in the gateway's `WaUser` / `WaProfile` shapes.
//! * [`link`]: one run: open, pair or connect, answer the people steps, close.
//!
//! The pace of the lookups is the planner's (`rosty_app_core::people_sync`), shared with the gateway path.

pub mod link;
pub mod net;
pub mod people;
pub mod seal;
pub mod store;

pub use link::{DEVICE_NAME, LinkState, LocalLink, Options, PictureFetch};
pub use seal::Key;

/// The log target.
pub const LOG: &str = "wa_local";

#[derive(Debug, thiserror::Error)]
pub enum Error {
    /// There is no local device (never linked, or removed).
    #[error("WhatsApp is not linked on this phone")]
    NotLinked,
    /// WhatsApp removed this device.
    #[error("WhatsApp removed this device")]
    LoggedOut,
    #[error("not connected to WhatsApp")]
    NotConnected,
    #[error("WhatsApp's rate limit")]
    RateLimited { retry_after_ms: Option<i64> },
    #[error("bad key: {0}")]
    BadKey(String),
    /// The file does not open (another key, changed or cut).
    #[error("{0}")]
    Sealed(String),
    #[error("{0}")]
    Store(String),
    #[error("{0}")]
    Network(String),
    #[error("{0}")]
    BadRequest(String),
    #[error("{0}")]
    Whatsapp(String),
}

impl Error {
    /// The stable kind the FFI answers.
    pub fn kind(&self) -> &'static str {
        match self {
            Self::NotLinked => "not_linked",
            Self::LoggedOut => "logged_out",
            Self::NotConnected => "not_connected",
            Self::RateLimited { .. } => "rate_limited",
            Self::BadKey(_) => "bad_key",
            Self::Sealed(_) => "sealed",
            Self::Store(_) => "store",
            Self::Network(_) => "network",
            Self::BadRequest(_) => "bad_request",
            Self::Whatsapp(_) => "whatsapp",
        }
    }
}

/// Unix ms now.
pub fn now_ms() -> i64 {
    std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map_or(0, |d| i64::try_from(d.as_millis()).unwrap_or(i64::MAX))
}

/// What the settings row shows without connecting: whether a device is stored, and its facts.
#[derive(Clone, Debug, Default, PartialEq, Eq, serde::Serialize)]
pub struct Stored {
    pub linked: bool,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub phone: Option<String>,
    pub linked_ms: i64,
    pub connected_ms: i64,
}

/// Reads the stored device's facts (opens the file; nothing goes to the network).
pub fn stored(dir: &std::path::Path, key: &Key) -> Result<Stored, Error> {
    Ok(match seal::load(dir, key)? {
        None => Stored::default(),
        Some(snap) => Stored {
            linked: snap.device.as_ref().is_some_and(|d| d.pn.is_some()),
            phone: snap
                .device
                .as_ref()
                .and_then(|d| d.pn.as_ref())
                .map(|pn| pn.user.to_string()),
            linked_ms: snap.facts.linked_ms,
            connected_ms: snap.facts.connected_ms,
        },
    })
}

/// Deletes the stored device without telling WhatsApp (the user removes it in WhatsApp > Linked devices).
pub fn forget(dir: &std::path::Path) -> Result<(), Error> {
    seal::delete(dir)
}
