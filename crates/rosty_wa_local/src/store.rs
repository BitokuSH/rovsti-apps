//! [`SnapStore`]: whatsapp-rust's storage [`Backend`] as one serde document, so the whole linked device can be sealed
//! into a single encrypted file ([`crate::seal`]) instead of a plaintext SQLite database.
//!
//! Kept across runs: the device (identity keys, registration), the Signal state (identities, sessions, pre-keys,
//! sender keys), the app-state keys and versions (for the contact names), LID/phone pairs, device lists and trusted
//! contact tokens. Kept only in memory, because a people-only device never needs them after a run: base keys, group
//! metadata, sent messages, pending inbound messages and message secrets.
//!
//! The semantics follow wacore's reference `InMemoryBackend` (`wacore/src/store/in_memory.rs`, MIT).

use std::collections::{BTreeMap, HashMap};
use std::sync::Arc;

use async_trait::async_trait;
use base64::Engine as _;
use base64::engine::general_purpose::STANDARD;
use bytes::Bytes;
use serde::{Deserialize, Deserializer, Serialize, Serializer};
use whatsapp_rust::wacore::appstate::hash::HashState;
use whatsapp_rust::wacore::appstate::processor::AppStateMutationMAC;
use whatsapp_rust::wacore::store::Device;
use whatsapp_rust::wacore::store::error::{Result, StoreError};
use whatsapp_rust::wacore::store::traits::{
    AppStateSyncKey, AppSyncStore, DeviceListRecord, DeviceStore, LidPnMappingEntry,
    MsgSecretEntry, MsgSecretStore, ProtocolStore, SignalStore, TcTokenEntry,
};

/// The version of the snapshot document this build writes.
pub const SNAPSHOT_VERSION: u32 = 1;

/// Bytes stored as standard base64 text, so the document stays compact JSON.
#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct B64(pub Vec<u8>);

impl Serialize for B64 {
    fn serialize<S: Serializer>(&self, serializer: S) -> std::result::Result<S::Ok, S::Error> {
        serializer.serialize_str(&STANDARD.encode(&self.0))
    }
}

impl<'de> Deserialize<'de> for B64 {
    fn deserialize<D: Deserializer<'de>>(deserializer: D) -> std::result::Result<Self, D::Error> {
        let text = String::deserialize(deserializer)?;
        STANDARD
            .decode(text)
            .map(B64)
            .map_err(serde::de::Error::custom)
    }
}

/// What the people executor learned from events while connected: names WhatsApp itself sends, never asked for.
#[derive(Clone, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct Names {
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub push_name: Option<String>,
    /// The name this account saved for them in WhatsApp (app-state contact action).
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub contact_name: Option<String>,
}

/// Facts about the link itself, for the settings row.
#[derive(Clone, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct LinkFacts {
    /// When pairing succeeded (unix ms); 0 before.
    #[serde(default)]
    pub linked_ms: i64,
    /// The last time the device was connected and authenticated (unix ms).
    #[serde(default)]
    pub connected_ms: i64,
}

/// The persisted document.
#[derive(Clone, Default, Serialize, Deserialize)]
pub struct Snapshot {
    pub version: u32,
    #[serde(default)]
    pub device: Option<Device>,
    #[serde(default)]
    identities: BTreeMap<String, B64>,
    #[serde(default)]
    sessions: BTreeMap<String, B64>,
    #[serde(default)]
    prekeys: BTreeMap<u32, B64>,
    #[serde(default)]
    signed_prekeys: BTreeMap<u32, B64>,
    #[serde(default)]
    sender_keys: BTreeMap<String, B64>,
    /// Keyed by the key id in base64.
    #[serde(default)]
    sync_keys: BTreeMap<String, AppStateSyncKey>,
    #[serde(default)]
    latest_sync_key_id: Option<B64>,
    #[serde(default)]
    versions: BTreeMap<String, HashState>,
    /// Collection name -> base64 index MAC -> value MAC.
    #[serde(default)]
    mutation_macs: BTreeMap<String, BTreeMap<String, B64>>,
    #[serde(default)]
    sender_key_devices: BTreeMap<String, BTreeMap<String, bool>>,
    #[serde(default)]
    lid_mappings: BTreeMap<String, LidPnMappingEntry>,
    #[serde(default)]
    device_lists: BTreeMap<String, DeviceListRecord>,
    #[serde(default)]
    tc_tokens: BTreeMap<String, TcTokenEntry>,
    /// Phone JID (non-AD) -> names.
    #[serde(default)]
    pub names: BTreeMap<String, Names>,
    #[serde(default)]
    pub facts: LinkFacts,
}

impl std::fmt::Debug for Snapshot {
    /// Never prints key material: only the sizes.
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("Snapshot")
            .field("version", &self.version)
            .field("device", &self.device.is_some())
            .field("sessions", &self.sessions.len())
            .field("prekeys", &self.prekeys.len())
            .field("names", &self.names.len())
            .finish_non_exhaustive()
    }
}

/// A message secret in memory: secret, expiry, message time.
type SecretRow = (Vec<u8>, i64, i64);

/// State a run needs that is never written to disk.
#[derive(Default)]
struct Volatile {
    base_keys: HashMap<(String, String), Vec<u8>>,
    group_metadata: HashMap<String, Vec<u8>>,
    sent_messages: HashMap<(String, String), (Vec<u8>, i64)>,
    pending_inbound: HashMap<(String, String, String), (Vec<u8>, i64)>,
    msg_secrets: HashMap<(String, String, String), SecretRow>,
}

struct Inner {
    snap: Snapshot,
    volatile: Volatile,
    /// Bumped on every write to the persisted part; compared by [`SnapStore::take_dirty`].
    writes: u64,
    saved: u64,
}

/// The backend. Cheap to share: clone the `Arc`.
pub struct SnapStore {
    inner: async_lock::Mutex<Inner>,
}

impl std::fmt::Debug for SnapStore {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.write_str("SnapStore")
    }
}

impl SnapStore {
    pub fn new(snap: Snapshot) -> Arc<Self> {
        Arc::new(Self {
            inner: async_lock::Mutex::new(Inner {
                snap,
                volatile: Volatile::default(),
                writes: 0,
                saved: 0,
            }),
        })
    }

    /// A copy of the persisted part when it changed since the last call (`force`: always).
    pub async fn take_dirty(&self, force: bool) -> Option<Snapshot> {
        let mut inner = self.inner.lock().await;
        if !force && inner.writes == inner.saved {
            return None;
        }
        inner.saved = inner.writes;
        let mut snap = inner.snap.clone();
        snap.version = SNAPSHOT_VERSION;
        Some(snap)
    }

    /// Reads the persisted part.
    pub async fn read<T>(&self, f: impl FnOnce(&Snapshot) -> T) -> T {
        f(&self.inner.lock().await.snap)
    }

    /// Changes the persisted part.
    pub async fn write<T>(&self, f: impl FnOnce(&mut Snapshot) -> T) -> T {
        let mut inner = self.inner.lock().await;
        inner.writes += 1;
        f(&mut inner.snap)
    }

    /// The phone number (user part) of a LID, from the pairs the library learned.
    pub async fn lid_phone(&self, lid: &str) -> Option<String> {
        self.inner
            .lock()
            .await
            .snap
            .lid_mappings
            .get(lid)
            .map(|e| e.phone_number.clone())
    }

    async fn snap_mut(&self) -> async_lock::MutexGuard<'_, Inner> {
        let mut inner = self.inner.lock().await;
        inner.writes += 1;
        inner
    }
}

fn b64(bytes: &[u8]) -> String {
    STANDARD.encode(bytes)
}

fn is_user_address(addr: &str, user: &str) -> bool {
    addr.strip_prefix(user)
        .is_some_and(|rest| rest.starts_with('@') || rest.starts_with(':'))
}

#[async_trait]
impl SignalStore for SnapStore {
    async fn put_identity(&self, address: &str, key: [u8; 32]) -> Result<()> {
        self.snap_mut()
            .await
            .snap
            .identities
            .insert(address.to_owned(), B64(key.to_vec()));
        Ok(())
    }

    async fn load_identity(&self, address: &str) -> Result<Option<[u8; 32]>> {
        let inner = self.inner.lock().await;
        match inner.snap.identities.get(address) {
            None => Ok(None),
            Some(B64(bytes)) => <[u8; 32]>::try_from(bytes.as_slice())
                .map(Some)
                .map_err(|_| StoreError::Validation(format!("identity of {} bytes", bytes.len()))),
        }
    }

    async fn delete_identity(&self, address: &str) -> Result<()> {
        self.snap_mut().await.snap.identities.remove(address);
        Ok(())
    }

    async fn get_session(&self, address: &str) -> Result<Option<Bytes>> {
        let inner = self.inner.lock().await;
        Ok(inner
            .snap
            .sessions
            .get(address)
            .map(|s| Bytes::copy_from_slice(&s.0)))
    }

    async fn put_session(&self, address: &str, session: &[u8]) -> Result<()> {
        self.snap_mut()
            .await
            .snap
            .sessions
            .insert(address.to_owned(), B64(session.to_vec()));
        Ok(())
    }

    async fn put_sessions_batch(&self, sessions: &[(Arc<str>, Bytes)]) -> Result<()> {
        let mut inner = self.snap_mut().await;
        for (address, session) in sessions {
            inner
                .snap
                .sessions
                .insert(address.to_string(), B64(session.to_vec()));
        }
        Ok(())
    }

    async fn delete_session(&self, address: &str) -> Result<()> {
        self.snap_mut().await.snap.sessions.remove(address);
        Ok(())
    }

    async fn has_session(&self, address: &str) -> Result<bool> {
        Ok(self.inner.lock().await.snap.sessions.contains_key(address))
    }

    async fn has_signal_state_for_user(&self, user: &str) -> Result<bool> {
        let inner = self.inner.lock().await;
        Ok(inner.snap.sessions.keys().any(|k| is_user_address(k, user))
            || inner
                .snap
                .identities
                .keys()
                .any(|k| is_user_address(k, user)))
    }

    async fn store_prekey(&self, id: u32, record: &[u8], _uploaded: bool) -> Result<()> {
        self.snap_mut()
            .await
            .snap
            .prekeys
            .insert(id, B64(record.to_vec()));
        Ok(())
    }

    async fn store_prekeys_batch(&self, keys: &[(u32, Bytes)], _uploaded: bool) -> Result<()> {
        let mut inner = self.snap_mut().await;
        for (id, record) in keys {
            inner.snap.prekeys.insert(*id, B64(record.to_vec()));
        }
        Ok(())
    }

    async fn load_prekey(&self, id: u32) -> Result<Option<Bytes>> {
        let inner = self.inner.lock().await;
        Ok(inner
            .snap
            .prekeys
            .get(&id)
            .map(|r| Bytes::copy_from_slice(&r.0)))
    }

    async fn mark_prekeys_uploaded(&self, _ids: &[u32]) -> Result<()> {
        // Like the reference store: the flag is not tracked, and a no-op never resurrects a deleted row.
        Ok(())
    }

    async fn remove_prekey(&self, id: u32) -> Result<()> {
        self.snap_mut().await.snap.prekeys.remove(&id);
        Ok(())
    }

    async fn get_max_prekey_id(&self) -> Result<u32> {
        Ok(self
            .inner
            .lock()
            .await
            .snap
            .prekeys
            .keys()
            .next_back()
            .copied()
            .unwrap_or(0))
    }

    async fn store_signed_prekey(&self, id: u32, record: &[u8]) -> Result<()> {
        self.snap_mut()
            .await
            .snap
            .signed_prekeys
            .insert(id, B64(record.to_vec()));
        Ok(())
    }

    async fn load_signed_prekey(&self, id: u32) -> Result<Option<Vec<u8>>> {
        let inner = self.inner.lock().await;
        Ok(inner.snap.signed_prekeys.get(&id).map(|r| r.0.clone()))
    }

    async fn load_all_signed_prekeys(&self) -> Result<Vec<(u32, Vec<u8>)>> {
        let inner = self.inner.lock().await;
        Ok(inner
            .snap
            .signed_prekeys
            .iter()
            .map(|(id, r)| (*id, r.0.clone()))
            .collect())
    }

    async fn remove_signed_prekey(&self, id: u32) -> Result<()> {
        self.snap_mut().await.snap.signed_prekeys.remove(&id);
        Ok(())
    }

    async fn put_sender_key(&self, address: &str, record: &[u8]) -> Result<()> {
        self.snap_mut()
            .await
            .snap
            .sender_keys
            .insert(address.to_owned(), B64(record.to_vec()));
        Ok(())
    }

    async fn put_sender_keys_batch(&self, sender_keys: &[(Arc<str>, Bytes)]) -> Result<()> {
        let mut inner = self.snap_mut().await;
        for (address, record) in sender_keys {
            inner
                .snap
                .sender_keys
                .insert(address.to_string(), B64(record.to_vec()));
        }
        Ok(())
    }

    async fn get_sender_key(&self, address: &str) -> Result<Option<Vec<u8>>> {
        let inner = self.inner.lock().await;
        Ok(inner.snap.sender_keys.get(address).map(|r| r.0.clone()))
    }

    async fn delete_sender_key(&self, address: &str) -> Result<()> {
        self.snap_mut().await.snap.sender_keys.remove(address);
        Ok(())
    }
}

#[async_trait]
impl AppSyncStore for SnapStore {
    async fn get_sync_key(&self, key_id: &[u8]) -> Result<Option<AppStateSyncKey>> {
        let inner = self.inner.lock().await;
        Ok(inner.snap.sync_keys.get(&b64(key_id)).cloned())
    }

    async fn set_sync_key(&self, key_id: &[u8], key: AppStateSyncKey) -> Result<()> {
        let mut inner = self.snap_mut().await;
        inner.snap.sync_keys.insert(b64(key_id), key);
        inner.snap.latest_sync_key_id = Some(B64(key_id.to_vec()));
        Ok(())
    }

    async fn get_version(&self, name: &str) -> Result<HashState> {
        let inner = self.inner.lock().await;
        Ok(inner.snap.versions.get(name).cloned().unwrap_or_default())
    }

    async fn set_version(&self, name: &str, state: HashState) -> Result<()> {
        self.snap_mut()
            .await
            .snap
            .versions
            .insert(name.to_owned(), state);
        Ok(())
    }

    async fn put_mutation_macs(
        &self,
        name: &str,
        _version: u64,
        mutations: &[AppStateMutationMAC],
    ) -> Result<()> {
        let mut inner = self.snap_mut().await;
        let macs = inner.snap.mutation_macs.entry(name.to_owned()).or_default();
        for m in mutations {
            macs.insert(b64(&m.index_mac), B64(m.value_mac.clone()));
        }
        Ok(())
    }

    async fn get_mutation_mac(&self, name: &str, index_mac: &[u8]) -> Result<Option<Vec<u8>>> {
        let inner = self.inner.lock().await;
        Ok(inner
            .snap
            .mutation_macs
            .get(name)
            .and_then(|m| m.get(&b64(index_mac)))
            .map(|v| v.0.clone()))
    }

    async fn delete_mutation_macs(&self, name: &str, index_macs: &[Vec<u8>]) -> Result<()> {
        let mut inner = self.snap_mut().await;
        if let Some(macs) = inner.snap.mutation_macs.get_mut(name) {
            for index in index_macs {
                macs.remove(&b64(index));
            }
        }
        Ok(())
    }

    async fn clear_mutation_macs(&self, name: &str) -> Result<()> {
        self.snap_mut().await.snap.mutation_macs.remove(name);
        Ok(())
    }

    async fn get_latest_sync_key_id(&self) -> Result<Option<Vec<u8>>> {
        let inner = self.inner.lock().await;
        Ok(inner.snap.latest_sync_key_id.as_ref().map(|k| k.0.clone()))
    }
}

#[async_trait]
impl ProtocolStore for SnapStore {
    async fn get_sender_key_devices(&self, group_jid: &str) -> Result<Vec<(String, bool)>> {
        let inner = self.inner.lock().await;
        Ok(inner
            .snap
            .sender_key_devices
            .get(group_jid)
            .map(|m| m.iter().map(|(k, v)| (k.clone(), *v)).collect())
            .unwrap_or_default())
    }

    async fn set_sender_key_status(&self, group_jid: &str, entries: &[(&str, bool)]) -> Result<()> {
        let mut inner = self.snap_mut().await;
        let map = inner
            .snap
            .sender_key_devices
            .entry(group_jid.to_owned())
            .or_default();
        for (device, has_key) in entries {
            map.insert((*device).to_owned(), *has_key);
        }
        Ok(())
    }

    async fn clear_sender_key_devices(&self, group_jid: &str) -> Result<()> {
        self.snap_mut()
            .await
            .snap
            .sender_key_devices
            .remove(group_jid);
        Ok(())
    }

    async fn delete_sender_key_device_rows(&self, device_jids: &[&str]) -> Result<()> {
        if device_jids.is_empty() {
            return Ok(());
        }
        let mut inner = self.snap_mut().await;
        for map in inner.snap.sender_key_devices.values_mut() {
            map.retain(|jid, _| !device_jids.contains(&jid.as_str()));
        }
        Ok(())
    }

    async fn clear_all_sender_key_devices(&self) -> Result<()> {
        self.snap_mut().await.snap.sender_key_devices.clear();
        Ok(())
    }

    async fn get_lid_mapping(&self, lid: &str) -> Result<Option<LidPnMappingEntry>> {
        Ok(self.inner.lock().await.snap.lid_mappings.get(lid).cloned())
    }

    async fn get_pn_mapping(&self, phone: &str) -> Result<Option<LidPnMappingEntry>> {
        // A people-only device holds a few thousand pairs at most: a scan is fine and keeps one source of truth.
        let inner = self.inner.lock().await;
        Ok(inner
            .snap
            .lid_mappings
            .values()
            .filter(|e| e.phone_number == phone)
            .max_by_key(|e| e.updated_at)
            .cloned())
    }

    async fn put_lid_mapping(&self, entry: &LidPnMappingEntry) -> Result<()> {
        self.snap_mut()
            .await
            .snap
            .lid_mappings
            .insert(entry.lid.clone(), entry.clone());
        Ok(())
    }

    async fn get_all_lid_mappings(&self) -> Result<Vec<LidPnMappingEntry>> {
        let inner = self.inner.lock().await;
        Ok(inner.snap.lid_mappings.values().cloned().collect())
    }

    async fn save_base_key(&self, address: &str, message_id: &str, base_key: &[u8]) -> Result<()> {
        self.inner.lock().await.volatile.base_keys.insert(
            (address.to_owned(), message_id.to_owned()),
            base_key.to_vec(),
        );
        Ok(())
    }

    async fn has_same_base_key(
        &self,
        address: &str,
        message_id: &str,
        current_base_key: &[u8],
    ) -> Result<bool> {
        let inner = self.inner.lock().await;
        Ok(inner
            .volatile
            .base_keys
            .get(&(address.to_owned(), message_id.to_owned()))
            .is_some_and(|stored| stored == current_base_key))
    }

    async fn delete_base_key(&self, address: &str, message_id: &str) -> Result<()> {
        self.inner
            .lock()
            .await
            .volatile
            .base_keys
            .remove(&(address.to_owned(), message_id.to_owned()));
        Ok(())
    }

    async fn update_device_list(&self, record: DeviceListRecord) -> Result<()> {
        self.snap_mut()
            .await
            .snap
            .device_lists
            .insert(record.user.clone(), record);
        Ok(())
    }

    async fn get_devices(&self, user: &str) -> Result<Option<DeviceListRecord>> {
        Ok(self.inner.lock().await.snap.device_lists.get(user).cloned())
    }

    async fn delete_devices(&self, user: &str) -> Result<()> {
        self.snap_mut().await.snap.device_lists.remove(user);
        Ok(())
    }

    async fn get_group_metadata(&self, group_jid: &str) -> Result<Option<Vec<u8>>> {
        Ok(self
            .inner
            .lock()
            .await
            .volatile
            .group_metadata
            .get(group_jid)
            .cloned())
    }

    async fn put_group_metadata(&self, group_jid: &str, blob: &[u8]) -> Result<()> {
        self.inner
            .lock()
            .await
            .volatile
            .group_metadata
            .insert(group_jid.to_owned(), blob.to_vec());
        Ok(())
    }

    async fn delete_group_metadata(&self, group_jid: &str) -> Result<()> {
        self.inner
            .lock()
            .await
            .volatile
            .group_metadata
            .remove(group_jid);
        Ok(())
    }

    async fn get_tc_token(&self, jid: &str) -> Result<Option<TcTokenEntry>> {
        Ok(self.inner.lock().await.snap.tc_tokens.get(jid).cloned())
    }

    async fn put_tc_token(&self, jid: &str, entry: &TcTokenEntry) -> Result<()> {
        self.snap_mut()
            .await
            .snap
            .tc_tokens
            .insert(jid.to_owned(), entry.clone());
        Ok(())
    }

    async fn delete_tc_token(&self, jid: &str) -> Result<()> {
        self.snap_mut().await.snap.tc_tokens.remove(jid);
        Ok(())
    }

    async fn get_all_tc_token_jids(&self) -> Result<Vec<String>> {
        Ok(self
            .inner
            .lock()
            .await
            .snap
            .tc_tokens
            .keys()
            .cloned()
            .collect())
    }

    async fn delete_expired_tc_tokens(&self, token_cutoff: i64, sender_cutoff: i64) -> Result<u32> {
        let mut inner = self.snap_mut().await;
        let before = inner.snap.tc_tokens.len();
        inner.snap.tc_tokens.retain(|_, entry| {
            let token_live = !entry.token.is_empty() && entry.token_timestamp >= token_cutoff;
            let sender_live = entry.sender_timestamp.is_some_and(|ts| ts >= sender_cutoff);
            token_live || sender_live
        });
        Ok(u32::try_from(before - inner.snap.tc_tokens.len()).unwrap_or(u32::MAX))
    }

    async fn touch_tc_token_sender_timestamp(
        &self,
        jid: &str,
        sender_timestamp: i64,
    ) -> Result<()> {
        let mut inner = self.snap_mut().await;
        inner
            .snap
            .tc_tokens
            .entry(jid.to_owned())
            .and_modify(|e| {
                e.sender_timestamp = Some(
                    e.sender_timestamp
                        .map_or(sender_timestamp, |old| old.max(sender_timestamp)),
                );
            })
            .or_insert_with(|| TcTokenEntry {
                token: Vec::new(),
                token_timestamp: sender_timestamp,
                sender_timestamp: Some(sender_timestamp),
            });
        Ok(())
    }

    async fn store_received_tc_token(
        &self,
        jid: &str,
        token: &[u8],
        token_timestamp: i64,
    ) -> Result<()> {
        let mut inner = self.snap_mut().await;
        inner
            .snap
            .tc_tokens
            .entry(jid.to_owned())
            .and_modify(|e| {
                // Newer wins: a stale write never clobbers a fresher token.
                if e.token.is_empty() || token_timestamp >= e.token_timestamp {
                    e.token = token.to_vec();
                    e.token_timestamp = token_timestamp;
                }
            })
            .or_insert_with(|| TcTokenEntry {
                token: token.to_vec(),
                token_timestamp,
                sender_timestamp: None,
            });
        Ok(())
    }

    async fn store_sent_message(
        &self,
        chat_jid: &str,
        message_id: &str,
        payload: &[u8],
    ) -> Result<()> {
        // This device never sends messages; kept for the trait, bounded anyway.
        let mut inner = self.inner.lock().await;
        if inner.volatile.sent_messages.len() >= 256 {
            inner.volatile.sent_messages.clear();
        }
        inner.volatile.sent_messages.insert(
            (chat_jid.to_owned(), message_id.to_owned()),
            (payload.to_vec(), whatsapp_rust::wacore::time::now_secs()),
        );
        Ok(())
    }

    async fn take_sent_message(&self, chat_jid: &str, message_id: &str) -> Result<Option<Vec<u8>>> {
        Ok(self
            .inner
            .lock()
            .await
            .volatile
            .sent_messages
            .remove(&(chat_jid.to_owned(), message_id.to_owned()))
            .map(|(payload, _)| payload))
    }

    async fn delete_expired_sent_messages(&self, cutoff_timestamp: i64) -> Result<u32> {
        let mut inner = self.inner.lock().await;
        let before = inner.volatile.sent_messages.len();
        inner
            .volatile
            .sent_messages
            .retain(|_, (_, at)| *at >= cutoff_timestamp);
        Ok(u32::try_from(before - inner.volatile.sent_messages.len()).unwrap_or(u32::MAX))
    }

    async fn store_pending_inbound(
        &self,
        chat: &str,
        sender: &str,
        id: &str,
        message: &[u8],
    ) -> Result<()> {
        self.inner.lock().await.volatile.pending_inbound.insert(
            (chat.to_owned(), sender.to_owned(), id.to_owned()),
            (message.to_vec(), whatsapp_rust::wacore::time::now_secs()),
        );
        Ok(())
    }

    async fn get_pending_inbound(
        &self,
        chat: &str,
        sender: &str,
        id: &str,
    ) -> Result<Option<Vec<u8>>> {
        Ok(self
            .inner
            .lock()
            .await
            .volatile
            .pending_inbound
            .get(&(chat.to_owned(), sender.to_owned(), id.to_owned()))
            .map(|(bytes, _)| bytes.clone()))
    }

    async fn delete_pending_inbound(&self, chat: &str, sender: &str, id: &str) -> Result<()> {
        self.inner.lock().await.volatile.pending_inbound.remove(&(
            chat.to_owned(),
            sender.to_owned(),
            id.to_owned(),
        ));
        Ok(())
    }

    async fn delete_expired_pending_inbound(&self, cutoff_timestamp: i64) -> Result<u32> {
        let mut inner = self.inner.lock().await;
        let before = inner.volatile.pending_inbound.len();
        inner
            .volatile
            .pending_inbound
            .retain(|_, (_, at)| *at >= cutoff_timestamp);
        Ok(u32::try_from(before - inner.volatile.pending_inbound.len()).unwrap_or(u32::MAX))
    }
}

#[async_trait]
impl MsgSecretStore for SnapStore {
    async fn put_msg_secrets(&self, entries: Vec<MsgSecretEntry>) -> Result<usize> {
        use whatsapp_rust::wacore::store::traits::{
            merge_msg_secret_expiry, merge_msg_secret_message_ts,
        };
        let stored = entries.len();
        let mut inner = self.inner.lock().await;
        for e in entries {
            let key = (
                e.chat.to_string(),
                e.sender.to_string(),
                e.msg_id.to_string(),
            );
            let secret = e.secret.to_vec();
            inner
                .volatile
                .msg_secrets
                .entry(key)
                .and_modify(|(s, exp, ts)| {
                    s.clone_from(&secret);
                    *exp = merge_msg_secret_expiry(*exp, e.expires_at);
                    *ts = merge_msg_secret_message_ts(*ts, e.message_ts);
                })
                .or_insert((secret.clone(), e.expires_at, e.message_ts));
        }
        Ok(stored)
    }

    async fn get_msg_secret(
        &self,
        chat: &str,
        sender: &str,
        msg_id: &str,
    ) -> Result<Option<Vec<u8>>> {
        Ok(self
            .get_msg_secret_with_ts(chat, sender, msg_id)
            .await?
            .map(|(s, _)| s))
    }

    async fn get_msg_secret_with_ts(
        &self,
        chat: &str,
        sender: &str,
        msg_id: &str,
    ) -> Result<Option<(Vec<u8>, i64)>> {
        Ok(self
            .inner
            .lock()
            .await
            .volatile
            .msg_secrets
            .get(&(chat.to_owned(), sender.to_owned(), msg_id.to_owned()))
            .map(|(s, _, ts)| (s.clone(), *ts)))
    }

    async fn delete_expired_msg_secrets(&self, cutoff_timestamp: i64) -> Result<u32> {
        let mut inner = self.inner.lock().await;
        let before = inner.volatile.msg_secrets.len();
        inner
            .volatile
            .msg_secrets
            .retain(|_, (_, exp, _)| *exp == 0 || *exp > cutoff_timestamp);
        Ok(u32::try_from(before - inner.volatile.msg_secrets.len()).unwrap_or(u32::MAX))
    }
}

#[async_trait]
impl DeviceStore for SnapStore {
    async fn save(&self, device: &Device) -> Result<()> {
        self.snap_mut().await.snap.device = Some(device.clone());
        Ok(())
    }

    async fn load(&self) -> Result<Option<Device>> {
        Ok(self.inner.lock().await.snap.device.clone())
    }

    async fn exists(&self) -> Result<bool> {
        Ok(self.inner.lock().await.snap.device.is_some())
    }

    async fn create(&self) -> Result<i32> {
        let mut inner = self.snap_mut().await;
        if inner.snap.device.is_none() {
            inner.snap.device = Some(Device::new());
        }
        // One device per store.
        Ok(1)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use whatsapp_rust::wacore::store::traits::Backend;

    fn is_backend<T: Backend>() {}

    #[test]
    fn snap_store_is_a_backend() {
        is_backend::<SnapStore>();
    }

    fn block<F: std::future::Future>(f: F) -> F::Output {
        futures::executor::block_on(f)
    }

    #[test]
    fn persisted_state_survives_a_snapshot_round_trip() {
        let store = SnapStore::new(Snapshot::default());
        block(async {
            store
                .put_identity("1@s.whatsapp.net", [7; 32])
                .await
                .unwrap();
            store
                .put_session("1:2@s.whatsapp.net", b"sess")
                .await
                .unwrap();
            store.store_prekey(5, b"pk5", false).await.unwrap();
            store.store_prekey(9, b"pk9", false).await.unwrap();
            store
                .put_mutation_macs(
                    "regular",
                    1,
                    &[AppStateMutationMAC {
                        index_mac: vec![1, 2],
                        value_mac: vec![3],
                    }],
                )
                .await
                .unwrap();
            store.save_base_key("a", "m", b"volatile").await.unwrap();
            store.create().await.unwrap();
        });
        let snap = block(store.take_dirty(false)).expect("dirty");
        assert!(
            block(store.take_dirty(false)).is_none(),
            "clean after a take"
        );
        let json = serde_json::to_vec(&snap).unwrap();
        let back: Snapshot = serde_json::from_slice(&json).unwrap();
        let again = SnapStore::new(back);
        block(async {
            assert_eq!(
                again.load_identity("1@s.whatsapp.net").await.unwrap(),
                Some([7; 32])
            );
            assert_eq!(
                again
                    .get_session("1:2@s.whatsapp.net")
                    .await
                    .unwrap()
                    .as_deref(),
                Some(&b"sess"[..])
            );
            assert_eq!(again.get_max_prekey_id().await.unwrap(), 9);
            assert_eq!(
                again.get_mutation_mac("regular", &[1, 2]).await.unwrap(),
                Some(vec![3])
            );
            assert!(again.has_signal_state_for_user("1").await.unwrap());
            assert!(!again.has_signal_state_for_user("12").await.unwrap());
            assert!(again.exists().await.unwrap());
            // Base keys are a run's business only.
            assert!(
                !again
                    .has_same_base_key("a", "m", b"volatile")
                    .await
                    .unwrap()
            );
        });
    }

    #[test]
    fn pn_mapping_follows_the_newest_pair() {
        let store = SnapStore::new(Snapshot::default());
        let entry = |lid: &str, at: i64| LidPnMappingEntry {
            lid: lid.to_owned(),
            phone_number: "100".to_owned(),
            created_at: at,
            updated_at: at,
            learning_source: "usync".to_owned(),
        };
        block(async {
            store.put_lid_mapping(&entry("old", 1)).await.unwrap();
            store.put_lid_mapping(&entry("new", 2)).await.unwrap();
            assert_eq!(
                store.get_pn_mapping("100").await.unwrap().map(|e| e.lid),
                Some("new".to_owned())
            );
        });
    }

    #[test]
    fn debug_never_shows_key_material() {
        let store = SnapStore::new(Snapshot::default());
        block(store.put_identity("x", [0xAB; 32])).unwrap();
        let snap = block(store.take_dirty(true)).unwrap();
        let text = format!("{snap:?}");
        assert!(!text.contains("171") && !text.to_lowercase().contains("ab"));
    }
}
