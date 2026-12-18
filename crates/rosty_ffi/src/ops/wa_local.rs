//! `wa_local.*`: Contacts' on-device, people-only WhatsApp device (`rosty_wa_local`, plan
//! `_bmad-output/kotlin-ui/plans/wa-local-people.md`).
//!
//! Every request that opens the file carries `key_b64`, the 32-byte sealing key Kotlin unwraps from its Keystore key
//! for the call; it is wiped after use and never stored here. `wa_local.open` answers a `handle` of one run; the
//! people steps (`lookup`, `profiles`, `picture`) answer the same shapes as the gateway's `wa.lookup_users`,
//! `wa.profiles` and `wa.picture`, so the people sync runner treats both executors alike. `wa_local.close` seals the
//! store and releases the handle; `wa_local.unlink` removes the device from the account (with a handle, best
//! effort) and deletes the file.
//!
//! Errors: `not_found` with `{code: not_linked}` (no device), `{code: not_open}` (no such handle); `invalid` with
//! `{code: rate_limited, retry_after_ms?, source: whatsapp}` or `{code: not_connected}`; `auth` with `{code:
//! logged_out}` (removed in WhatsApp) or `{code: sealed}` (the file does not open with this key); `network`; `io`.

use std::path::PathBuf;
use std::sync::{Arc, Mutex, MutexGuard, PoisonError};
use std::time::Duration;

use base64::Engine as _;
use base64::engine::general_purpose::STANDARD;
use rosty_wa_local::{Error, Key, LinkState, LocalLink, Options, PictureFetch, Stored};
use rosty_wa_proto::{WaProfile, WaUser};
use serde::{Deserialize, Serialize};
use serde_json::json;
use zeroize::Zeroizing;

use crate::envelope::{ErrorKind, FfiError};
use crate::handles;
use crate::op;
use crate::ops::registry::{Case, OpSpec};
use crate::state;

pub(super) const OPS: &[OpSpec] = &[
    op!("wa_local.stored", StoredReq, Stored, stored, stored_cases),
    op!("wa_local.open", OpenReq, OpenAns, open, open_cases),
    op!("wa_local.wait", WaitReq, LinkState, wait, wait_cases),
    op!(
        "wa_local.lookup",
        JidsReq,
        Vec<WaUser>,
        lookup,
        lookup_cases
    ),
    op!(
        "wa_local.profiles",
        JidsReq,
        Vec<WaProfile>,
        profiles,
        profiles_cases
    ),
    op!(
        "wa_local.picture",
        PictureReq,
        PictureFetch,
        picture,
        picture_cases
    ),
    op!("wa_local.close", HandleReq, Closed, close, close_cases),
    op!("wa_local.unlink", UnlinkReq, Unlinked, unlink, unlink_cases),
];

/// The longest `wa_local.wait`.
const MAX_WAIT: Duration = Duration::from_secs(30);
/// A key of 32 bytes in base64, for the fixtures only.
const FIXTURE_KEY: &str = "AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8=";
const UNKNOWN_HANDLE: i64 = 987_654;

type Shared = Arc<Mutex<Option<LocalLink>>>;

fn lock(link: &Shared) -> MutexGuard<'_, Option<LocalLink>> {
    link.lock().unwrap_or_else(PoisonError::into_inner)
}

fn coded(kind: ErrorKind, message: impl Into<String>, code: &str) -> FfiError {
    FfiError::new(kind, message).with_detail(json!({ "code": code }))
}

fn not_open(handle: i64) -> FfiError {
    coded(
        ErrorKind::NotFound,
        format!("wa_local handle {handle} is not open"),
        "not_open",
    )
}

/// The library's errors as the envelope kinds the people sync runner reads (`SyncReport` failure rules).
fn map(e: Error) -> FfiError {
    let message = e.to_string();
    match e {
        Error::NotLinked => coded(ErrorKind::NotFound, message, "not_linked"),
        Error::LoggedOut => coded(ErrorKind::Auth, message, "logged_out"),
        Error::Sealed(_) => coded(ErrorKind::Auth, message, "sealed"),
        Error::NotConnected => coded(ErrorKind::Invalid, message, "not_connected"),
        Error::RateLimited { retry_after_ms } => {
            let mut detail = json!({"code": "rate_limited", "source": "whatsapp"});
            if let Some(ms) = retry_after_ms {
                detail["retry_after_ms"] = json!(ms);
            }
            FfiError::invalid(message).with_detail(detail)
        }
        Error::BadKey(_) | Error::BadRequest(_) => FfiError::invalid(message),
        Error::Network(_) => FfiError::new(ErrorKind::Network, message),
        Error::Store(_) => FfiError::new(ErrorKind::Io, message),
        Error::Whatsapp(_) => coded(ErrorKind::Invalid, message, "whatsapp"),
    }
}

fn data_dir(dir: &Option<String>) -> Result<PathBuf, FfiError> {
    match dir {
        Some(dir) => Ok(dir.into()),
        None => state::dirs()
            .map(|d| d.data_dir.clone())
            .ok_or_else(|| FfiError::invalid("init was not called")),
    }
}

fn cache_dir(dir: &Option<String>) -> Result<PathBuf, FfiError> {
    match dir {
        Some(dir) => Ok(dir.into()),
        None => state::dirs()
            .map(|d| d.cache_dir.join("wa-local"))
            .ok_or_else(|| FfiError::invalid("init was not called")),
    }
}

fn key(b64: &str) -> Result<Key, FfiError> {
    let bytes = Zeroizing::new(
        STANDARD
            .decode(b64.trim())
            .map_err(|_| FfiError::invalid("key_b64 is not base64"))?,
    );
    Key::from_bytes(&bytes).map_err(map)
}

/// The run behind `handle`; the registry is not held while the caller works on it.
fn shared(handle: i64) -> Result<Shared, FfiError> {
    handles::global()
        .with::<Shared, _>(handle, |s| Arc::clone(s))
        .ok_or_else(|| not_open(handle))
}

fn with_link<T>(
    handle: i64,
    f: impl FnOnce(&LocalLink) -> Result<T, Error>,
) -> Result<T, FfiError> {
    let link = shared(handle)?;
    let guard = lock(&link);
    let open = guard.as_ref().ok_or_else(|| not_open(handle))?;
    f(open).map_err(map)
}

// ---- wa_local.stored

#[derive(Deserialize)]
pub(super) struct StoredReq {
    #[serde(default)]
    dir: Option<String>,
    key_b64: String,
}

fn stored(req: StoredReq) -> Result<Stored, FfiError> {
    rosty_wa_local::stored(&data_dir(&req.dir)?, &key(&req.key_b64)?).map_err(map)
}

fn stored_cases() -> Vec<Case> {
    vec![
        Case::new(json!({"dir": "$DIR", "key_b64": FIXTURE_KEY})).seeded("people"),
        Case::named("bad_key", json!({"dir": "$DIR", "key_b64": "AAAA"})).seeded("people"),
    ]
}

// ---- wa_local.open

#[derive(Deserialize)]
pub(super) struct OpenReq {
    #[serde(default)]
    dir: Option<String>,
    key_b64: String,
    /// True: pair a new device when none is stored (the QR code or `pair_phone`'s code follows in `wa_local.wait`).
    #[serde(default)]
    pair: bool,
    #[serde(default)]
    pair_phone: Option<String>,
}

#[derive(Serialize)]
pub(super) struct OpenAns {
    handle: i64,
    state: LinkState,
}

fn open(req: OpenReq) -> Result<OpenAns, FfiError> {
    let link = LocalLink::open(Options {
        dir: data_dir(&req.dir)?,
        key: key(&req.key_b64)?,
        pair: req.pair,
        pair_phone: req.pair_phone,
        extra_roots_pem: None,
    })
    .map_err(map)?;
    let state = link.state();
    let shared: Shared = Arc::new(Mutex::new(Some(link)));
    Ok(OpenAns {
        handle: handles::global().insert(shared),
        state,
    })
}

fn open_cases() -> Vec<Case> {
    vec![
        Case::named(
            "not_linked",
            json!({"dir": "$DIR", "key_b64": FIXTURE_KEY, "pair": false}),
        )
        .seeded("people"),
    ]
}

// ---- wa_local.wait

#[derive(Deserialize)]
pub(super) struct WaitReq {
    handle: i64,
    #[serde(default)]
    wait_ms: i64,
}

fn wait(req: WaitReq) -> Result<LinkState, FfiError> {
    let ms = u64::try_from(req.wait_ms.max(0)).unwrap_or(0);
    let timeout = Duration::from_millis(ms).min(MAX_WAIT);
    with_link(req.handle, |link| Ok(link.wait(timeout)))
}

fn wait_cases() -> Vec<Case> {
    vec![Case::named(
        "not_open",
        json!({"handle": UNKNOWN_HANDLE, "wait_ms": 0}),
    )]
}

// ---- wa_local.lookup / wa_local.profiles

#[derive(Deserialize)]
pub(super) struct JidsReq {
    handle: i64,
    jids: Vec<String>,
}

fn lookup(req: JidsReq) -> Result<Vec<WaUser>, FfiError> {
    with_link(req.handle, |link| link.lookup(&req.jids))
}

fn lookup_cases() -> Vec<Case> {
    vec![Case::named(
        "not_open",
        json!({"handle": UNKNOWN_HANDLE, "jids": ["100000000001@s.whatsapp.net"]}),
    )]
}

fn profiles(req: JidsReq) -> Result<Vec<WaProfile>, FfiError> {
    with_link(req.handle, |link| link.profiles(&req.jids))
}

fn profiles_cases() -> Vec<Case> {
    vec![Case::named(
        "not_open",
        json!({"handle": UNKNOWN_HANDLE, "jids": ["100000000001@s.whatsapp.net"]}),
    )]
}

// ---- wa_local.picture

#[derive(Deserialize)]
pub(super) struct PictureReq {
    handle: i64,
    jid: String,
    #[serde(default)]
    known_id: Option<String>,
    /// Where the picture file goes; default `<cache_dir>/wa-local`. The caller reads and deletes it.
    #[serde(default)]
    out_dir: Option<String>,
}

fn picture(req: PictureReq) -> Result<PictureFetch, FfiError> {
    let out = cache_dir(&req.out_dir)?;
    with_link(req.handle, |link| {
        link.picture(&req.jid, req.known_id.as_deref(), &out)
    })
}

fn picture_cases() -> Vec<Case> {
    vec![Case::named(
        "not_open",
        json!({"handle": UNKNOWN_HANDLE, "jid": "100000000001@s.whatsapp.net"}),
    )]
}

// ---- wa_local.close

#[derive(Deserialize)]
pub(super) struct HandleReq {
    handle: i64,
}

#[derive(Serialize)]
pub(super) struct Closed {
    /// False when the handle was not open (closing twice is fine).
    closed: bool,
}

fn close(req: HandleReq) -> Result<Closed, FfiError> {
    let Ok(link) = shared(req.handle) else {
        return Ok(Closed { closed: false });
    };
    handles::global().release(req.handle);
    let taken = lock(&link).take();
    match taken {
        Some(open) => open.close().map(|()| Closed { closed: true }).map_err(map),
        None => Ok(Closed { closed: false }),
    }
}

fn close_cases() -> Vec<Case> {
    vec![Case::new(json!({"handle": UNKNOWN_HANDLE}))]
}

// ---- wa_local.unlink

#[derive(Deserialize)]
pub(super) struct UnlinkReq {
    /// An open run: WhatsApp is told to remove the device first (best effort).
    #[serde(default)]
    handle: Option<i64>,
    #[serde(default)]
    dir: Option<String>,
}

#[derive(Serialize)]
pub(super) struct Unlinked {
    /// WhatsApp was told (an open, connected run); false: only the file was deleted, so the device stays in
    /// WhatsApp > Linked devices until removed there.
    told_whatsapp: bool,
}

fn unlink(req: UnlinkReq) -> Result<Unlinked, FfiError> {
    let dir = data_dir(&req.dir)?;
    let mut told = false;
    if let Some(handle) = req.handle
        && let Ok(link) = shared(handle)
    {
        handles::global().release(handle);
        let taken = lock(&link).take();
        if let Some(open) = taken {
            told = matches!(open.state(), LinkState::Connected { .. });
            open.unlink().map_err(map)?;
        }
    }
    rosty_wa_local::forget(&dir).map_err(map)?;
    Ok(Unlinked {
        told_whatsapp: told,
    })
}

fn unlink_cases() -> Vec<Case> {
    vec![Case::new(json!({"dir": "$DIR"})).seeded("people")]
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn errors_carry_the_codes_the_runner_reads() {
        let limited = map(Error::RateLimited {
            retry_after_ms: Some(30_000),
        });
        assert_eq!(limited.kind, ErrorKind::Invalid);
        assert_eq!(
            limited.detail,
            Some(json!({"code": "rate_limited", "source": "whatsapp", "retry_after_ms": 30_000}))
        );
        let gone = map(Error::NotConnected);
        assert_eq!(gone.detail, Some(json!({"code": "not_connected"})));
        assert_eq!(map(Error::LoggedOut).kind, ErrorKind::Auth);
        assert_eq!(map(Error::NotLinked).kind, ErrorKind::NotFound);
        assert_eq!(map(Error::Network("x".into())).kind, ErrorKind::Network);
    }

    #[test]
    fn fixture_key_is_32_bytes() {
        assert!(key(FIXTURE_KEY).is_ok());
        assert!(key("AAAA").is_err());
        assert!(key("not base64!").is_err());
    }
}
