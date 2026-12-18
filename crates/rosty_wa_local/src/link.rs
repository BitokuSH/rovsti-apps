//! [`LocalLink`]: one run of the local device. It opens the sealed store, connects (pairing first when the device is
//! new), answers the people steps, and seals the store again when closed.
//!
//! The device is people-only by construction: history sync is skipped, messages that Signal makes it decrypt are
//! dropped unread (no message handler), it never sends read receipts, and right after connecting it tells WhatsApp
//! it is unavailable (the library announces `available` on a reconnect; the stored push name is also kept empty so
//! that announcement is skipped from the second run on).

use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex, PoisonError};
use std::time::Duration;

use serde::Serialize;
use tokio::runtime::Runtime;
use tokio::sync::watch;
use whatsapp_rust::prelude::*;
use whatsapp_rust::wacore::types::events::Event;
use whatsapp_rust::{ContactError, IqError};

use crate::net::{self, HttpClient, WsFactory};
use crate::people::{self, Found, Info};
use crate::seal::{self, Key};
use crate::store::{Names, SnapStore, Snapshot};
use crate::{Error, now_ms};
use rosty_wa_proto::{WaProfile, WaUser};

/// The name WhatsApp shows in "Linked devices" (the OS field of the device props).
pub const DEVICE_NAME: &str = "Rosty Contacts";
const STOP_TIMEOUT: Duration = Duration::from_secs(10);
const IQ_TIMEOUT: Duration = Duration::from_secs(30);

/// Where the link stands.
#[derive(Clone, Debug, PartialEq, Eq, Serialize)]
#[serde(tag = "state", rename_all = "snake_case")]
pub enum LinkState {
    /// Connecting (or waiting for the first pairing code).
    Connecting,
    /// Waiting for the user: scan `qr` in WhatsApp > Linked devices, or enter `pair_code` there.
    Pairing {
        #[serde(skip_serializing_if = "Option::is_none")]
        qr: Option<String>,
        #[serde(skip_serializing_if = "Option::is_none")]
        pair_code: Option<String>,
        valid_ms: i64,
    },
    /// Connected and authenticated. `phone` is the account's own number (E.164 digits), for the settings row.
    Connected {
        #[serde(skip_serializing_if = "Option::is_none")]
        phone: Option<String>,
    },
    /// Removed in WhatsApp (or refused): the file is gone; link again.
    LoggedOut,
    /// WhatsApp blocked this device for a while.
    Banned { until_ms: i64 },
    /// The QR codes ran out without a scan, or another failure ended the run.
    Failed { message: String },
}

/// How a run is opened.
#[derive(Clone, Debug)]
pub struct Options {
    /// The app's `noBackupFilesDir`.
    pub dir: PathBuf,
    pub key: Key,
    /// True: pair a new device when there is none. False: only an existing device connects ([`Error::NotLinked`]).
    pub pair: bool,
    /// Pair by code for this number (digits) instead of the QR code.
    pub pair_phone: Option<String>,
    /// More trusted TLS roots (PEM) for the chat socket: a test proxy only. The apps pass `None`.
    pub extra_roots_pem: Option<Vec<u8>>,
}

/// One run of the local device.
pub struct LocalLink {
    rt: Runtime,
    client: Arc<Client>,
    bot: Option<BotHandle>,
    store: Arc<SnapStore>,
    state: Mutex<watch::Receiver<LinkState>>,
    dir: PathBuf,
    key: Key,
}

impl std::fmt::Debug for LocalLink {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("LocalLink")
            .field("dir", &self.dir)
            .finish_non_exhaustive()
    }
}

/// What a picture fetch got.
#[derive(Clone, Debug, PartialEq, Eq, Serialize)]
#[serde(tag = "kind", rename_all = "snake_case")]
pub enum PictureFetch {
    /// Stored at `path` (the caller reads and deletes it).
    Image {
        id: String,
        size: u64,
        path: String,
    },
    Unchanged,
    None,
}

fn phone_of(jid: &Jid) -> Option<String> {
    jid.is_pn().then(|| jid.to_non_ad().to_string())
}

fn contact_error(e: &ContactError) -> Error {
    match e {
        ContactError::Iq(IqError::ServerError { code, backoff, .. }) => {
            people::classify(Some(*code), *backoff, &e.to_string())
        }
        ContactError::Iq(IqError::NotConnected) => Error::NotConnected,
        ContactError::Iq(IqError::Timeout) => {
            Error::Network("WhatsApp did not answer in time".into())
        }
        _ => people::classify(None, None, &e.to_string()),
    }
}

/// The phone JID an event's JID stands for: itself, or the stored pair of a LID.
async fn phone_jid(store: &SnapStore, jid: &Jid) -> Option<String> {
    if jid.is_pn() {
        return phone_of(jid);
    }
    if jid.is_lid() {
        let lid = jid.user.to_string();
        return store
            .lid_phone(&lid)
            .await
            .map(|pn| format!("{pn}@s.whatsapp.net"));
    }
    None
}

impl LocalLink {
    /// Opens the store and starts connecting. Returns at once; follow [`LocalLink::wait`].
    pub fn open(options: Options) -> Result<Self, Error> {
        let snap = match seal::load(&options.dir, &options.key)? {
            Some(snap) => snap,
            None if options.pair => Snapshot::default(),
            None => return Err(Error::NotLinked),
        };
        let rt = tokio::runtime::Builder::new_multi_thread()
            .worker_threads(2)
            .thread_name("wa-local")
            .enable_all()
            .build()
            .map_err(|e| Error::Store(format!("runtime: {e}")))?;
        let store = SnapStore::new(snap);
        let (tx, rx) = watch::channel(LinkState::Connecting);
        let tx = Arc::new(tx);
        let (client, bot) = rt.block_on(Self::start(&options, Arc::clone(&store), tx))?;
        Ok(Self {
            rt,
            client,
            bot: Some(bot),
            store,
            state: Mutex::new(rx),
            dir: options.dir,
            key: options.key,
        })
    }

    async fn start(
        options: &Options,
        store: Arc<SnapStore>,
        tx: Arc<watch::Sender<LinkState>>,
    ) -> Result<(Arc<Client>, BotHandle), Error> {
        let props = whatsapp_rust::wacore::store::DevicePropsOverride::new().with_os(DEVICE_NAME);
        let mut builder = Bot::builder()
            .with_backend_arc(Arc::clone(&store) as Arc<dyn whatsapp_rust::store::traits::Backend>)
            .with_transport_factory(WsFactory::new(options.extra_roots_pem.as_deref())?)
            .with_http_client(HttpClient::new())
            .with_device_props(props)
            .skip_history_sync()
            .on_event_for(
                &[
                    EventKind::PairingQrCode,
                    EventKind::PairingCode,
                    EventKind::PairingQrCodesExhausted,
                    EventKind::PairSuccess,
                    EventKind::Connected,
                    EventKind::LoggedOut,
                    EventKind::TemporaryBan,
                    EventKind::ConnectFailure,
                    EventKind::ClientOutdated,
                    EventKind::PushNameUpdate,
                    EventKind::ContactUpdate,
                ],
                {
                    let store = Arc::clone(&store);
                    let tx = Arc::clone(&tx);
                    move |event, client| {
                        let store = Arc::clone(&store);
                        let tx = Arc::clone(&tx);
                        async move { on_event(&store, &tx, &client, &event).await }
                    }
                },
            );
        if let Some(phone) = options
            .pair_phone
            .as_deref()
            .map(|p| p.chars().filter(char::is_ascii_digit).collect::<String>())
            .filter(|p| !p.is_empty())
        {
            builder = builder.with_pair_code(whatsapp_rust::pair_code::PairCodeOptions {
                phone_number: phone,
                ..Default::default()
            });
        }
        let bot = builder
            .build()
            .await
            .map_err(|e| Error::Whatsapp(format!("could not start: {e}")))?;
        let client = bot.client();
        Ok((client, bot.spawn()))
    }

    /// The state now.
    pub fn state(&self) -> LinkState {
        self.state
            .lock()
            .unwrap_or_else(PoisonError::into_inner)
            .borrow()
            .clone()
    }

    /// Waits up to `timeout` for the state to change (a new QR code, connected, logged out), then answers it.
    pub fn wait(&self, timeout: Duration) -> LinkState {
        let mut rx = self
            .state
            .lock()
            .unwrap_or_else(PoisonError::into_inner)
            .clone();
        self.rt.block_on(async {
            let _ = tokio::time::timeout(timeout, rx.changed()).await;
        });
        let state = rx.borrow_and_update().clone();
        *self.state.lock().unwrap_or_else(PoisonError::into_inner) = rx;
        state
    }

    /// Waits up to `timeout` until connected; any other settled state is an error.
    pub fn wait_connected(&self, timeout: Duration) -> Result<(), Error> {
        let deadline = std::time::Instant::now() + timeout;
        loop {
            match self.state() {
                LinkState::Connected { .. } => return Ok(()),
                LinkState::LoggedOut => return Err(Error::LoggedOut),
                LinkState::Banned { until_ms } => {
                    return Err(Error::RateLimited {
                        retry_after_ms: Some((until_ms - now_ms()).max(0)),
                    });
                }
                LinkState::Failed { message } => return Err(Error::Whatsapp(message)),
                LinkState::Pairing { .. } => return Err(Error::NotLinked),
                LinkState::Connecting => {}
            }
            let left = deadline.saturating_duration_since(std::time::Instant::now());
            if left.is_zero() {
                return Err(Error::Network("WhatsApp did not connect in time".into()));
            }
            self.wait(left.min(Duration::from_secs(1)));
        }
    }

    fn ready(&self) -> Result<(), Error> {
        match self.state() {
            LinkState::Connected { .. } => Ok(()),
            LinkState::LoggedOut => Err(Error::LoggedOut),
            _ => Err(Error::NotConnected),
        }
    }

    /// `is_on_whatsapp` for these phone JIDs; one answer per JID, in order.
    pub fn lookup(&self, jids: &[String]) -> Result<Vec<WaUser>, Error> {
        self.ready()?;
        let parsed = parse_all(jids)?;
        let found = self.rt.block_on(async {
            tokio::time::timeout(IQ_TIMEOUT, self.client.contacts().is_on_whatsapp(&parsed))
                .await
                .map_err(|_| Error::Network("lookup timed out".into()))?
                .map_err(|e| contact_error(&e))
        })?;
        let found = found
            .into_iter()
            .map(|r| Found {
                jid: r.pn_jid.unwrap_or(r.jid).to_non_ad().to_string(),
                registered: r.is_registered,
                business: r.is_business,
                verified_name: r.verified_name.and_then(|v| v.name),
            })
            .collect();
        Ok(people::lookup_answers(jids, found))
    }

    /// `get_user_info` for these phone JIDs, with the names WhatsApp sent while connected.
    pub fn profiles(&self, jids: &[String]) -> Result<Vec<WaProfile>, Error> {
        self.ready()?;
        let parsed = parse_all(jids)?;
        let infos = self.rt.block_on(async {
            tokio::time::timeout(IQ_TIMEOUT, self.client.contacts().get_user_info(&parsed))
                .await
                .map_err(|_| Error::Network("profiles timed out".into()))?
                .map_err(|e| contact_error(&e))
        })?;
        let infos = infos
            .into_iter()
            .map(|(jid, info)| {
                (
                    jid.to_non_ad().to_string(),
                    Info {
                        about: info.status,
                        picture_id: info.picture_id,
                        business: info.is_business,
                        verified_name: info.verified_name.and_then(|v| v.name),
                        lid: info.lid.map(|l| l.to_non_ad().to_string()),
                    },
                )
            })
            .collect();
        let names = self.rt.block_on(self.store.read(|s| s.names.clone()));
        Ok(people::profiles(jids, &infos, &names, now_ms()))
    }

    /// The full profile picture of `jid`, written into `out_dir`; nothing is downloaded when `known_id` is current.
    pub fn picture(
        &self,
        jid: &str,
        known_id: Option<&str>,
        out_dir: &Path,
    ) -> Result<PictureFetch, Error> {
        self.ready()?;
        let parsed = parse_all(&[jid.to_owned()])?
            .pop()
            .ok_or_else(|| Error::BadRequest("no jid".into()))?;
        let found = self.rt.block_on(async {
            tokio::time::timeout(
                IQ_TIMEOUT,
                self.client.contacts().get_profile_picture(&parsed, false),
            )
            .await
            .map_err(|_| Error::Network("picture timed out".into()))?
            .map_err(|e| contact_error(&e))
        })?;
        let Some(found) = found.filter(|p| !p.id.is_empty() && !p.url.is_empty()) else {
            return Ok(PictureFetch::None);
        };
        if known_id == Some(found.id.as_str()) {
            return Ok(PictureFetch::Unchanged);
        }
        let url = found.url.clone();
        let bytes = self.rt.block_on(async {
            tokio::task::spawn_blocking(move || net::download_picture(&url))
                .await
                .map_err(|e| Error::Network(format!("picture task: {e}")))?
        })?;
        std::fs::create_dir_all(out_dir).map_err(|e| Error::Store(e.to_string()))?;
        let path = out_dir.join(format!(
            "wa-local-{}.img",
            found.id.replace(['/', '\\', '.'], "_")
        ));
        std::fs::write(&path, &bytes).map_err(|e| Error::Store(e.to_string()))?;
        Ok(PictureFetch::Image {
            id: found.id,
            size: bytes.len() as u64,
            path: path.to_string_lossy().into_owned(),
        })
    }

    /// Seals the store when it changed.
    pub fn save(&self) -> Result<(), Error> {
        if matches!(self.state(), LinkState::LoggedOut) {
            return Ok(());
        }
        let dirty = self.rt.block_on(self.store.take_dirty(false));
        match dirty {
            // Never anything but a paired device on disk: a run that never paired leaves no file.
            Some(snap) if snap.device.as_ref().is_some_and(|d| d.pn.is_some()) => {
                seal::save(&self.dir, &self.key, &strip(snap))
            }
            _ => Ok(()),
        }
    }

    /// Disconnects and seals the store.
    pub fn close(mut self) -> Result<(), Error> {
        let saved = self.stop();
        self.rt.shutdown_timeout(STOP_TIMEOUT);
        saved
    }

    fn stop(&mut self) -> Result<(), Error> {
        if let Some(bot) = self.bot.take() {
            self.rt.block_on(async {
                let _ = tokio::time::timeout(STOP_TIMEOUT, bot.shutdown()).await;
            });
        }
        self.save()
    }

    /// Removes this device from the account (best effort while connected) and deletes the file either way.
    pub fn unlink(mut self) -> Result<(), Error> {
        if matches!(self.state(), LinkState::Connected { .. }) {
            let client = Arc::clone(&self.client);
            self.rt.block_on(async {
                let _ = tokio::time::timeout(STOP_TIMEOUT, client.logout()).await;
            });
        }
        if let Some(bot) = self.bot.take() {
            bot.abort();
        }
        self.rt.shutdown_timeout(STOP_TIMEOUT);
        seal::delete(&self.dir)
    }
}

/// The stored device keeps no push name: the library then skips its `available` announcement on a reconnect.
fn strip(mut snap: Snapshot) -> Snapshot {
    if let Some(device) = snap.device.as_mut() {
        device.push_name.clear();
    }
    snap
}

fn parse_all(jids: &[String]) -> Result<Vec<Jid>, Error> {
    jids.iter()
        .map(|j| {
            j.trim()
                .parse::<Jid>()
                .map_err(|e| Error::BadRequest(format!("invalid jid: {e}")))
        })
        .collect()
}

async fn on_event(
    store: &SnapStore,
    tx: &watch::Sender<LinkState>,
    client: &Arc<Client>,
    event: &Event,
) {
    match event {
        Event::PairingQrCode(qr) => {
            tx.send_replace(LinkState::Pairing {
                qr: Some(qr.code.clone()),
                pair_code: None,
                valid_ms: i64::try_from(qr.timeout.as_millis()).unwrap_or(i64::MAX),
            });
        }
        Event::PairingCode(code) => {
            tx.send_replace(LinkState::Pairing {
                qr: None,
                pair_code: Some(code.code.clone()),
                valid_ms: i64::try_from(code.timeout.as_millis()).unwrap_or(i64::MAX),
            });
        }
        Event::PairingQrCodesExhausted(_) => {
            tx.send_replace(LinkState::Failed {
                message: "the QR codes ran out without a scan".into(),
            });
        }
        Event::PairSuccess(_) => {
            store.write(|s| s.facts.linked_ms = now_ms()).await;
            tx.send_replace(LinkState::Connecting);
        }
        Event::Connected(_) => {
            // Never shown as online: the library may just have announced `available`.
            if let Err(e) = client.presence().set_unavailable().await {
                log::warn!(target: crate::LOG, "unavailable_failed error={e}");
            }
            store.write(|s| s.facts.connected_ms = now_ms()).await;
            let device = client.persistence_manager().get_device_snapshot();
            let phone = device.pn.as_ref().map(|pn| pn.user.to_string());
            log::info!(target: crate::LOG, "connected");
            tx.send_replace(LinkState::Connected { phone });
        }
        Event::LoggedOut(_) => {
            log::info!(target: crate::LOG, "logged_out");
            tx.send_replace(LinkState::LoggedOut);
        }
        Event::TemporaryBan(ban) => {
            let ms = ban.expire.num_milliseconds();
            log::warn!(target: crate::LOG, "temporary_ban ms={ms}");
            tx.send_replace(LinkState::Banned {
                until_ms: now_ms().saturating_add(ms),
            });
        }
        Event::ConnectFailure(failure) => {
            log::warn!(target: crate::LOG, "connect_failure reason={:?}", failure.reason);
            tx.send_replace(LinkState::Failed {
                message: format!("WhatsApp refused the connection ({:?})", failure.reason),
            });
        }
        Event::ClientOutdated(_) => {
            tx.send_replace(LinkState::Failed {
                message: "WhatsApp says this client is outdated".into(),
            });
        }
        Event::PushNameUpdate(update) => {
            if let Some(jid) = phone_jid(store, &update.jid).await {
                let name = update.new_push_name.trim().to_owned();
                store
                    .write(|s| s.names.entry(jid).or_default().push_name = Some(name))
                    .await;
            }
        }
        Event::ContactUpdate(update) => {
            let name = update
                .action
                .full_name
                .clone()
                .or_else(|| update.action.first_name.clone());
            let jid = match update
                .action
                .pn_jid
                .as_deref()
                .and_then(|j| j.parse::<Jid>().ok())
            {
                Some(pn) => phone_of(&pn),
                None => phone_jid(store, &update.jid).await,
            };
            if let Some(jid) = jid {
                store
                    .write(|s| {
                        let entry: &mut Names = s.names.entry(jid).or_default();
                        entry.contact_name = name;
                    })
                    .await;
            }
        }
        _ => {}
    }
}
