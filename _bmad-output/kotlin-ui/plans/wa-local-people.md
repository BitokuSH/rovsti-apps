<!-- Owner request (2026-12-18): keep the gateway, let Contacts optionally link to WhatsApp on the phone itself so
     people sync (names, profile photos) never touches the remote server; messages and calls still need the gateway. -->

# WhatsApp rework: on-device people sync in Contacts (plan)

Branch `ui-overhaul`. Plan only; implementation goes in rounds like E6-WA.

## 1. What the owner asked

- The remote gateway (`services/wa_gateway`) stays and keeps working exactly as today.
- Contacts can **optionally** link to WhatsApp **locally, on the phone**. With that link, people sync (who is on
  WhatsApp, names, about, profile photos, LID/phone mapping) runs entirely on the device. The address book numbers
  and the downloaded photos never go to the remote server.
- Messages and voice calls still require the remote gateway. No local messaging, no local calls.

## 2. Today (people sync v3)

- Contacts' planner (`rosty_app_core::people_sync`) sends the gateway every address-book number with a hash
  (`POST /v1/people/sync`). The gateway's people job does `is_on_whatsapp`, user info and profile pictures, then the
  phone downloads one bundle (`job_fetch`).
- Result: `people.json`, `people-sync.json` and the people pictures in Contacts, handed to Phone, Messages and Stops
  by the people provider.
- Privacy cost: the gateway receives the whole address book (numbers), and every photo passes through it.

## 3. Decision: a second, local WhatsApp device, used only for people

Contacts links its own **companion device** (one of WhatsApp's 4 linked-device slots), separate from the gateway's
device. It is a "people-only" client:

| | Gateway device (unchanged) | Local device (new, Contacts only) |
|---|---|---|
| Where | user's server | inside the Contacts process |
| Used for | chats, media, calls, push, status | people sync only |
| Sees address book numbers | no longer, when local mode is on | yes, on the device |
| History sync | as today | **skipped** (`BotBuilder::skip_history_sync`) |
| Stores messages | as today | **never**; decrypted only because Signal requires it, then dropped |
| Connection | always on | only while a sync runs (no long-lived socket) |
| Presence | as today | never sends `available` (does not show you online) |
| Read receipts | as today | never sends; delivery receipts the library sends are unavoidable |

Settings > WhatsApp in Contacts gets a **People sync source** choice:
1. **Gateway** (default today, unchanged).
2. **On this phone (private)**: shows a QR / pairing code for a new linked device named "Rosty Contacts".
   Scanned once on the main WhatsApp phone, like WhatsApp Web.
3. **Off**.

Contacts can be linked both ways at once (gateway for the chat/call handoff, local device for people). When the
source is "On this phone", Contacts and Phone never call `/v1/people/*`, and the gateway's people job stays idle for
that instance. Phone's own fallback engine (Phone without Contacts) keeps the gateway path; the local device lives
only in Contacts, which owns the people provider.

What the gateway still sees, said honestly in the UI: it is a full WhatsApp device, so it still receives push names
and can fetch photos of the people you chat with. Local mode stops the **address book upload** and keeps the **photo
library** on the phone; it does not hide your chat partners from your own gateway.

## 4. Local client design

- **New crate `rosty_wa_local`** (Rust, Contacts only): whatsapp-rust 0.7 client built with `skip_history_sync`, no
  event handler for messages beyond dropping them, a people executor (`is_on_whatsapp` in batches,
  `get_user_info`, `get_profile_picture`, app-state contact names, `PushNameUpdate` / `PictureUpdate` /
  `ContactUpdated` events while connected) and the pairing flow (QR + pairing code, `LoggedOut` handling).
- **Planner stays pure.** `people_sync` gets a third `Mode::Local` next to the v2 steps and the v3 job. The planner
  does not care who executes a step; the local executor answers the same step results, so hashes, `people.json`
  writes and the pacing rules are shared and unit-tested once.
- **Pacing (ban safety).** Same limits as v2 against WhatsApp: 15 JIDs per 20 s, one picture per 3 s, backoff on
  rate-limit errors, a daily cap; a first sync of a big book spreads over several runs. A phone-side client looks like
  any linked device doing lookups, so the limits are kept conservative.
- **Store and secrets.** whatsapp-rust's `Backend` trait is backed by `InMemoryBackend` plus an encrypted snapshot:
  the device keys and app-state are sealed with the wa-vault data key (AES-256-GCM, Keystore-wrapped, AD-WA12) and
  written to `noBackupFilesDir/wa-local.bin`. No plaintext SQLite. Unlink or "Off" deletes the file and the Keystore
  alias; a vault reset also wipes it.
- **Lifecycle.** Runs inside the existing people sync WorkManager foreground worker: connect, wait for the app-state
  bootstrap, run the planner, disconnect. Triggers stay as v3 (12 h periodic, foreground rule) plus one forced
  connect every 7 days so WhatsApp does not drop an idle linked device. A `LoggedOut` event marks the link as
  removed and the settings row asks to link again.
- **Transport and Android build.** whatsapp-rust's tokio transport uses rustls with `ring`, and its SQLite storage
  is not needed (in-memory backend). Round 1 spikes `cargo build --target aarch64-linux-android` for the crate. If
  `ring` is a problem, plug a rustls-graviola transport through `with_transport_factory` (the same pure-Rust crypto
  `rosty_wa_client` already uses), so no new NDK requirement appears.
- **JNI seam.** New `people.local_*` ops in `rosty_ffi` (link_start, link_poll, unlink, state, run_step); strings
  only, like every other op. Kotlin's `PeopleSyncRunner` gains a local executor; the pairing screen reuses the QR /
  code UI from `android/wa`.
- **Size.** Only the Contacts APK grows (whatsapp-rust, wacore, protobufs). Budget: +6 MB; measured in round 1.

## 5. Unchanged

- Gateway, connect keys, Messages chats and media, WhatsApp calls in Phone, sealed push, vault, Stops' WhatsApp
  notice: no change.
- `people.json` format and the people provider: no change, so Phone, Messages and Stops benefit without code changes.
- Name priority everywhere: device contact, then WhatsApp name, then number.

## 6. Docs to update during implementation

- `CLAUDE.md` and `docs/architecture.md` "Everything is local except WhatsApp": add that Contacts may run a local
  people-only WhatsApp device, and that messages and calls always go through the gateway.
- `docs/architecture.md` people sync section (v4: local source), new AD-WA13 for the local device.
- `docs/whatsapp-gateway.md`: the gateway is no longer needed for people sync when local mode is on.

## 7. Rounds

| Round | Content | Gate |
|---|---|---|
| L1 | Spike: `rosty_wa_local` builds for `aarch64-linux-android`, APK size measured, transport choice settled; encrypted snapshot backend with unit tests (round trip, wrong key, truncation) | `cargo test`, Android check, size note |
| L2 | Pairing (QR + code) and unlink through `rosty_ffi`; Contacts settings "People sync source" with the three options; `LoggedOut` handling | Robolectric + golden shots light/dark |
| L3 | `Mode::Local` in the planner, local executor (lookups, info, pictures, app-state names), pacing and backoff tests with a fake executor | planner unit tests, no gateway calls in local mode (test asserts it) |
| L4 | WorkManager wiring, 7-day keep-alive, progress in the settings row, migration from gateway source (keep existing `people.json`, rehash on first local run) | instrumented worker test |
| L5 | Docs (section 6), device test list for the owner: link, first sync of a large book, photos, unlink, phone offline 7+ days | owner device run |

## 8. Risks

- **Ban risk** from lookups on a phone-side client: mitigated by the shared conservative pacing; the gateway path
  already does the same lookups today.
- **Linked-device slot**: the local device uses one of 4 slots. The settings row says so before linking.
- **Idle unlink**: WhatsApp drops idle linked devices; the 7-day forced connect covers it, and relinking is one QR.
- **Battery**: no persistent socket; a sync run is the only time the local device is online.

## 9. As built (deviations from this plan)

- **Key.** The snapshot is sealed with Contacts' own 32-byte key (`AndroidWaLocalKeys`, wrapped by the Keystore
  AES key `rosty.wa.local`, no user authentication), not the wa-vault data key: the background worker must open the
  link while the vault is locked. Unlink deletes the file and that key; switching to "Off" keeps the link.
- **Ops.** `wa_local.stored|open|wait|lookup|profiles|picture|close|unlink` instead of `people.local_*`; the planner
  got no `Mode::Local`: the local executor answers the v2 steps with the gateway's shapes, and the runner begins
  local slices with `jobs = false` and the link identity `local`.
- **Store.** A serde snapshot implementing whatsapp-rust's store traits (no `InMemoryBackend` plus dump), sealed as
  `RWL1` with AES-256-GCM, mode 0600, atomic writes.
- **Transport.** tokio-tungstenite 0.30 and ureq 3 over rustls with `rustls-graviola` from round 1, so the crate
  checks for `aarch64-linux-android` without an NDK.
- **Size.** `librosty_ffi.so` is one library shared by every app, so all four APKs grow, not only Contacts.
- **Keep-alive.** A local slice that asked nothing connects when the last connection is over 6 days old.

## 10. Owner device test list

1. Contacts, Settings, Names and Photos From, This Phone: the page shows the 4-slot note; Link With QR Code shows a
   QR; scan it in WhatsApp, Linked Devices. The page shows Linked with your number, and "Rosty Contacts" appears in
   WhatsApp's list.
2. Repeat with Link With Phone Number on a fresh link: an 8-character code appears and is accepted by WhatsApp.
3. A first sync runs by itself after linking: the sync rows count lookups, names, photos; photos appear in Contacts,
   Phone and Messages. Check the gateway logs: no `contacts/lookup`, `contacts/profiles`, `picture` or
   `people/sync` request from this phone during the run.
4. Your main phone keeps showing you online/offline as before (the link never shows as online).
5. Lock the WhatsApp vault and run Sync Now: the local sync still runs.
6. Remove "Rosty Contacts" in WhatsApp, then Sync Now: that run stops, the link file is deleted, the sync rows hide
   and the page offers linking again.
7. Unlink This Phone with the phone online: the device disappears from WhatsApp's list; the source falls back to
   Gateway; synced names and photos stay.
8. Leave the phone without a sync for 7+ days (or set the clock forward): the next periodic run connects and the
   device stays linked.
9. Switch back to Gateway: the next sync runs through the gateway as before.
