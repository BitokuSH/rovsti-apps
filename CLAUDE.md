# Rosty apps: agent notes

- Kotlin + Jetpack Compose UI under `android/`, domain logic in Rust crates reached through `rosty_ffi` (the only JNI
  crate). Four apps: Phone, Messages, Contacts, Stops. Read `docs/architecture.md` before changing crate boundaries.
- UI follows `.claude/skills/convx-motion-compose` (read its SKILL.md before UI work) and
  `docs/kotlin-ui/architecture.md`. Layout, spacing, safe area and component anatomy: `docs/design/layout.md`.
- Screenshot review: when the code follows Convx, blur, smear and glass-tint nuances are expected, not bugs. Do
  not open fix rounds for them. Review layout instead: fit or overflow, clipping, unwanted wraps, alignment, safe area.
- Rust style follows `.claude/skills/rust-best-practices`.
- Keep domain logic in platform-free crates (`rosty_core`, `rosty_geo`) with unit tests. JNI code (`rosty_ffi`) stays
  thin; Android platform glue is Kotlin (`android/platform`).
- Everything is local except WhatsApp, which runs on the user's gateway
  (`services/wa_gateway`). Apps reach it only through `rosty_wa_client`. The one
  exception: Contacts may link its own people-only WhatsApp device on the phone
  (`rosty_wa_local`, AD-WA13) so people sync never touches the gateway; messages and
  calls always go through the gateway. A
  linked WhatsApp instance is shared by apps via a connect key (link once in any app,
  or paste the key from another app). Stops also downloads map tiles from the
  user-chosen tile server (default the public VersaTiles server, `tiles.versatiles.org`)
  and caches them on the device. Messages fetches the tiles of shared-place cards from the
  default server into a small bounded cache (cleared with the WhatsApp data). No other backend,
  analytics or cloud sync.
- Planning uses BMAD (`/bmad-help`). Its outputs go to `_bmad-output/`, and project
  knowledge goes to `docs/`.
- Licence: GPL-3.0-or-later (`LICENSE`). Ported code keeps its upstream header and adds `Ported from Convx
  (https://github.com/cosmictaserdev-creator/Convx), GPL-3.0, <path>` (or the glisse line); list new sources in
  `android/THIRD_PARTY_NOTICES.md`.

- Kotlin UI rules (`android/`, `docs/kotlin-ui/architecture.md`): (a) every pushed page has the standard top-left glass
  back button and the tab bar never collapses into a lone gear; (b) every Rust call waits for `Rust.init`, never call
  `RustNative` before it (start-up `UnsatisfiedLinkError`); (c) text fields use `imeOverlapPadding`, never `imePadding` or
  `windowInsetsPadding(WindowInsets.ime)` (the HyperOS phone resizes the window too); (d) release builds use R8, so any class
  reached by name (JNI, reflection, manifest meta-data) needs a keep rule, checked with dexdump in `scripts/check-apk.sh`.

Checks before you finish:

```
bash scripts/kotlin-ui-check.sh
cargo fmt --all && cargo clippy --workspace --all-targets --profile checks && cargo test --workspace --profile checks
cargo check --release -p rosty_ffi --target aarch64-linux-android
```

`scripts/kotlin-ui-check.sh` is the full gate (it runs the cargo lines too) and runs **release builds only** (host Rust uses `--profile checks`, Gradle
uses the `*Release*` tasks). Never build debug (Rust or APK): every cargo command takes `--profile checks` or `--release`.
Never `cargo clean`, never delete `target/` itself. `target/debug` may always be deleted. If disk is low delete
`target/debug`, then `target/checks` or one module's `android/<module>/build`, never all of them.
