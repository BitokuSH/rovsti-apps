//! The local device's file: the [`Snapshot`] as JSON, sealed with AES-256-GCM under a 32-byte key that Kotlin keeps
//! wrapped by an Android Keystore key (no user authentication, so the people sync worker runs in the background).
//!
//! Layout: `RWL1` magic, 12-byte random nonce, ciphertext with its 16-byte tag. The associated data binds the
//! format, so a blob of another file sealed with the same key never opens as this one. Written atomically
//! (temporary file, then rename) and owner-only.

use std::fs;
use std::io::{self, Write as _};
use std::path::Path;

use aes_gcm::aead::{Aead, KeyInit, Payload};
use aes_gcm::{Aes256Gcm, Nonce};
use zeroize::Zeroizing;

use crate::Error;
use crate::store::Snapshot;

/// The file name in the app's `noBackupFilesDir`.
pub const FILE: &str = "wa-local.bin";
const MAGIC: &[u8; 4] = b"RWL1";
const AD: &[u8] = b"rosty.wa-local.snapshot.v1";
const NONCE_LEN: usize = 12;

/// The sealing key: 32 bytes, wiped on drop.
#[derive(Clone)]
pub struct Key(Zeroizing<[u8; 32]>);

impl std::fmt::Debug for Key {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.write_str("Key(..)")
    }
}

impl Key {
    pub fn from_bytes(bytes: &[u8]) -> Result<Self, Error> {
        let array: [u8; 32] = bytes
            .try_into()
            .map_err(|_| Error::BadKey(format!("{} bytes, want 32", bytes.len())))?;
        Ok(Self(Zeroizing::new(array)))
    }

    fn cipher(&self) -> Aes256Gcm {
        Aes256Gcm::new(self.0.as_ref().into())
    }
}

/// Seals a snapshot into the file's bytes.
pub fn seal(key: &Key, snap: &Snapshot) -> Result<Vec<u8>, Error> {
    let plain = Zeroizing::new(serde_json::to_vec(snap).map_err(|e| Error::Store(e.to_string()))?);
    let mut nonce = [0u8; NONCE_LEN];
    getrandom::fill(&mut nonce).map_err(|e| Error::Store(format!("no randomness: {e}")))?;
    let sealed = key
        .cipher()
        .encrypt(
            Nonce::from_slice(&nonce),
            Payload {
                msg: &plain,
                aad: AD,
            },
        )
        .map_err(|_| Error::Store("sealing failed".into()))?;
    let mut out = Vec::with_capacity(MAGIC.len() + NONCE_LEN + sealed.len());
    out.extend_from_slice(MAGIC);
    out.extend_from_slice(&nonce);
    out.extend_from_slice(&sealed);
    Ok(out)
}

/// Opens the file's bytes. A wrong key, a changed byte or a cut file is [`Error::Sealed`].
pub fn open(key: &Key, bytes: &[u8]) -> Result<Snapshot, Error> {
    let body = bytes
        .strip_prefix(MAGIC.as_slice())
        .filter(|b| b.len() > NONCE_LEN)
        .ok_or_else(|| Error::Sealed("not a local device file".into()))?;
    let (nonce, sealed) = body.split_at(NONCE_LEN);
    let plain = Zeroizing::new(
        key.cipher()
            .decrypt(
                Nonce::from_slice(nonce),
                Payload {
                    msg: sealed,
                    aad: AD,
                },
            )
            .map_err(|_| Error::Sealed("the file does not open with this key".into()))?,
    );
    serde_json::from_slice(&plain).map_err(|e| Error::Sealed(format!("unreadable snapshot: {e}")))
}

/// Loads `dir/FILE`; `None` when there is no file.
pub fn load(dir: &Path, key: &Key) -> Result<Option<Snapshot>, Error> {
    match fs::read(dir.join(FILE)) {
        Ok(bytes) => open(key, &bytes).map(Some),
        Err(e) if e.kind() == io::ErrorKind::NotFound => Ok(None),
        Err(e) => Err(Error::Store(format!("reading {FILE}: {e}"))),
    }
}

/// Writes `dir/FILE` atomically and owner-only.
pub fn save(dir: &Path, key: &Key, snap: &Snapshot) -> Result<(), Error> {
    let bytes = seal(key, snap)?;
    let tmp = dir.join(format!("{FILE}.tmp"));
    let write = || -> io::Result<()> {
        fs::create_dir_all(dir)?;
        let mut options = fs::OpenOptions::new();
        options.write(true).create(true).truncate(true);
        #[cfg(unix)]
        std::os::unix::fs::OpenOptionsExt::mode(&mut options, 0o600);
        let mut file = options.open(&tmp)?;
        file.write_all(&bytes)?;
        file.sync_all()?;
        fs::rename(&tmp, dir.join(FILE))
    };
    write().map_err(|e| Error::Store(format!("writing {FILE}: {e}")))
}

/// Whether `dir/FILE` exists (the device was linked and not removed).
pub fn exists(dir: &Path) -> bool {
    dir.join(FILE).is_file()
}

/// Deletes the file (and a leftover temporary one). Missing files are fine.
pub fn delete(dir: &Path) -> Result<(), Error> {
    for name in [FILE.to_owned(), format!("{FILE}.tmp")] {
        match fs::remove_file(dir.join(name)) {
            Ok(()) => {}
            Err(e) if e.kind() == io::ErrorKind::NotFound => {}
            Err(e) => return Err(Error::Store(format!("deleting {FILE}: {e}"))),
        }
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::store::Names;

    fn key(byte: u8) -> Key {
        Key::from_bytes(&[byte; 32]).unwrap()
    }

    fn snap() -> Snapshot {
        let mut snap = Snapshot::default();
        snap.facts.linked_ms = 42;
        snap.names.insert(
            "100000000001@s.whatsapp.net".into(),
            Names {
                push_name: Some("Ada".into()),
                contact_name: None,
            },
        );
        snap
    }

    #[test]
    fn round_trip() {
        let sealed = seal(&key(1), &snap()).unwrap();
        assert!(sealed.starts_with(MAGIC));
        let back = open(&key(1), &sealed).unwrap();
        assert_eq!(back.facts.linked_ms, 42);
        assert_eq!(back.names, snap().names);
    }

    #[test]
    fn plaintext_is_not_in_the_file() {
        let sealed = seal(&key(1), &snap()).unwrap();
        assert!(!sealed.windows(3).any(|w| w == b"Ada"));
    }

    #[test]
    fn wrong_key_does_not_open() {
        let sealed = seal(&key(1), &snap()).unwrap();
        assert!(matches!(open(&key(2), &sealed), Err(Error::Sealed(_))));
    }

    #[test]
    fn changed_or_cut_files_do_not_open() {
        let sealed = seal(&key(1), &snap()).unwrap();
        let mut flipped = sealed.clone();
        let last = flipped.len() - 1;
        flipped[last] ^= 1;
        assert!(matches!(open(&key(1), &flipped), Err(Error::Sealed(_))));
        for cut in [0, 3, 4, 16, sealed.len() - 1] {
            assert!(
                matches!(open(&key(1), &sealed[..cut]), Err(Error::Sealed(_))),
                "cut at {cut}"
            );
        }
    }

    #[test]
    fn key_must_be_32_bytes() {
        assert!(matches!(Key::from_bytes(&[0; 31]), Err(Error::BadKey(_))));
    }

    #[test]
    fn save_load_delete() {
        let dir = std::env::temp_dir().join(format!("rosty-wa-local-{}", std::process::id()));
        let _ = fs::remove_dir_all(&dir);
        assert!(load(&dir, &key(1)).unwrap().is_none());
        save(&dir, &key(1), &snap()).unwrap();
        assert!(exists(&dir));
        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt as _;
            let mode = fs::metadata(dir.join(FILE)).unwrap().permissions().mode();
            assert_eq!(mode & 0o777, 0o600);
        }
        assert_eq!(load(&dir, &key(1)).unwrap().unwrap().facts.linked_ms, 42);
        delete(&dir).unwrap();
        assert!(!exists(&dir));
        delete(&dir).unwrap();
        let _ = fs::remove_dir_all(&dir);
    }
}
