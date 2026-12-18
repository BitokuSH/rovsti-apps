//! Manual smoke test: connects a fresh (unpaired) local device until WhatsApp hands out the first pairing QR code,
//! then closes without pairing. Prints only the state kind, never the code. `cargo run --profile checks
//! -p rosty_wa_local --example qr_smoke`.

use std::time::Duration;

use rosty_wa_local::{Key, LinkState, LocalLink, Options};

fn main() -> Result<(), rosty_wa_local::Error> {
    env_logger::init();
    let dir = std::env::temp_dir().join(format!("wa-local-smoke-{}", std::process::id()));
    let link = LocalLink::open(Options {
        dir: dir.clone(),
        key: Key::from_bytes(&[7; 32])?,
        pair: true,
        pair_phone: None,
        // A TLS-intercepting test proxy: its CA bundle (PEM).
        extra_roots_pem: std::env::var_os("WA_LOCAL_EXTRA_CA").and_then(|p| std::fs::read(p).ok()),
    })?;
    let deadline = std::time::Instant::now() + Duration::from_secs(40);
    let state = loop {
        let state = link.wait(Duration::from_secs(2));
        if !matches!(state, LinkState::Connecting) || std::time::Instant::now() > deadline {
            break state;
        }
    };
    let kind = match &state {
        LinkState::Pairing { qr: Some(_), .. } => "pairing (qr received)",
        LinkState::Pairing { .. } => "pairing",
        LinkState::Connecting => "still connecting",
        LinkState::Connected { .. } => "connected",
        LinkState::LoggedOut => "logged out",
        LinkState::Banned { .. } => "banned",
        LinkState::Failed { .. } => "failed",
    };
    println!("state: {kind}");
    link.close()?;
    println!("file left behind: {}", rosty_wa_local::seal::exists(&dir));
    let _ = std::fs::remove_dir_all(&dir);
    Ok(())
}
