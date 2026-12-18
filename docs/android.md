# Android apps

> The apps are Kotlin + Compose (`android/`); the GPUI host, `gpuiforge` and the Rust bridge crate `rosty_android` were
> deleted in E8.6. The per-app sections below record which Android components each app declares and why; names such as
> `rosty_android::...`, `RostyBridge` and `apps/<app>/...` are the pre-Kotlin locations, and the same code now lives in
> `android/platform`, `android/shell`, the app modules and `crates/rosty_ffi`. The UI architecture is in
> [kotlin-ui/architecture.md](kotlin-ui/architecture.md).

## One-time setup

1. Rust targets: `rust-toolchain.toml` installs `aarch64-linux-android` on first use.
2. Android SDK, build tools and NDK r29+, a JDK 21: `bash scripts/android-setup.sh` (idempotent; see
   `scripts/android-env.sh` for the variables it exports).

## Build and run

```bash
bash scripts/build-apks.sh phone        # one app, or no argument for all four (release, arm64-v8a, R8)
bash scripts/check-apk.sh               # application ids, versionCode, signer, JNI exports, R8 keeps
adb install -r ~/Downloads/rosty-phone-release.apk
```

Release builds only; signing, flavors (`plain`, `firebase`) and the full gate (`scripts/kotlin-ui-check.sh`) are in
[kotlin-ui/toolchain.md](kotlin-ui/toolchain.md). Updating from a GPUI install: [kotlin-ui/upgrade.md](kotlin-ui/upgrade.md).
Role components every app needs: [architecture.md](architecture.md#what-each-app-needs-from-android).

## Messages host

`android/messages` (activity `dev.rosty.messages.MainActivity`, `minSdk` 34, `targetSdk` 36) uses the shared
`:platform` and `:shell` modules. Permissions: the SMS/MMS set, `READ_CONTACTS`, `READ_PHONE_STATE`,
`POST_NOTIFICATIONS`, `ACCESS_NETWORK_STATE`, `INTERNET` (gateway), `SCHEDULE_EXACT_ALARM` and
`RECEIVE_BOOT_COMPLETED`. There is no foreground service and no battery-optimization request.

**Role components** (all four are needed for Android to offer `ROLE_SMS`), declared in
`app/src/main/AndroidManifest.xml`:

| Component | Intent | Does |
| --- | --- | --- |
| `SmsDeliverReceiver` (`BROADCAST_SMS`) | `SMS_DELIVER` | writes `Telephony.Sms.Inbox`, `sms_classify`, notifies unless spam, emits `sms_received` and `sms_changed` |
| `MmsWapPushReceiver` (`BROADCAST_WAP_PUSH`) | `WAP_PUSH_DELIVER`, `application/vnd.wap.mms-message` | `mms_notification`, `MmsCodec.download`; the result goes to `MmsInbox` (`mms_retrieved`, `Telephony.Mms`, notify) |
| `HeadlessSmsSendService` (`SEND_RESPOND_VIA_MESSAGE`) | `RESPOND_VIA_MESSAGE`, `sms`/`smsto`/`mms`/`mmsto` | sends the quick reply through `SmsSend` |
| `MainActivity` | `SENDTO` (the same four schemes), `SEND` (`text/plain`, `image/*`) | `SENDTO`/`SEND` become the one-shot `open_thread` `{tag: "new"\|"share", to[], body?, stream_uri?, mime?}`; a notification tap is `open_thread` `{tag: "sms:<id>"\|"wa:<jid>"}` |

The rest: `ReplyReceiver` (inline reply, copy code, mark read), `ScheduledSmsReceiver` (alarm target),
`BootReceiver` (re-arms stored alarms after boot or an app update), `SmsStatusReceiver`,
`MmsResultReceiver` and `MmsFileProvider` (MMS PDU files), none exported. `MainActivity` posts
`open_thread` through `RostyBridge.postOneShot`, so it reaches Rust after its snapshot even on a cold
start, and forwards `onActivityResult` to `RostyBridge.handleActivityResult` (backup file pickers).
`RostyMessagesApp.onCreate` installs the bridge, sets `Headless.libName = "rosty_messages"` and
registers `MmsInbox` as the MMS download handler, so a cold receiver has both before `onReceive`.
The app icon is a vector (`ic_stat_message`); `MessageNotifications` uses `applicationInfo.icon` as the
small icon, so a host without an icon cannot post.

**Headless call and fallback.** Receivers call `Headless.call(kind, json)` on their own worker thread
(`goAsync`). It loads the library once (`System.loadLibrary`) and calls
`RostyBridge.nativeHeadless`. Kinds and JSON are documented at the top of
`apps/messages/src/headless.rs`. Any failure (no library, no symbol, panic, blank answer) is `null`
and every caller has a plain path: SMS is stored and notified without a passcode chip or spam check,
an MMS push is ignored, an inline reply on a WhatsApp notification is dropped. Spam rules are read
from `<data dir>/messages-prefs.json` (`spam` key); a missing or corrupt file means defaults.

**Exact-alarm fallback.** Scheduled SMS use one `AlarmManager` alarm per item. `ScheduledSms.arm`
uses `setExactAndAllowWhileIdle` when `canScheduleExactAlarms()` is true. If the user denied
"Alarms & reminders" (or the call throws `SecurityException`) it uses `setAndAllowWhileIdle`, so the
SMS still goes out, possibly a few minutes late, and the UI says so. The payload is kept in
SharedPreferences and sent by `SmsSend` from the receiver, so no native library is needed;
`BootReceiver` re-arms after a reboot.

**Call reminders (Phone).** "Call back later" uses `rosty_android::reminders` (`arm`, `disarm`,
`armed`, `rearm_all`) and `CallReminders.kt`. One alarm per reminder, always the inexact
`setAndAllowWhileIdle` (no exact-alarm permission, so it can be a few minutes late). The payload is
`reminder::arm_json` (the reminder plus the finished `title` and `body`) and is kept in
SharedPreferences. There is no boot receiver: the app calls `rearm_all` at launch, which re-sets
every stored alarm (due ones fire at once). `CallReminderReceiver` (not exported) posts a
notification on the `reminders` channel ("Call reminders", default importance), then forgets the
item and emits `reminder_fired {id}`. The tap and the "Call back" action are `ACTION_DIAL tel:`
addressed to the app's own package, so nothing is dialled without a further tap. No new permission.

**Composing an SMS with text.** `telecom::compose_sms(number, body)` calls
`RostyBridge.composeSms`: `ACTION_SENDTO smsto:<number>` with the `sms_body` extra. The user
presses send in their SMS app, so `SEND_SMS` is not needed.

**FCM flavor.** Same as Phone: put `google-services.json` in `android/messages/`.
Only then does `app/build.gradle.kts` apply the Google services plugin, add `firebase-messaging`, the
source directory `src/firebase/kotlin` and the manifest `src/firebase/AndroidManifest.xml`.
`RostyMessagingService` calls `WaPush.onMessage(message.data)`; for `kind=message` while the UI is
not attached it calls `nativeHeadless("wa_digest", {dir, chat})` and renders the answer with
`MessageNotifications` (AD-MSG5). With the UI attached the app posts from the event stream.

Pure Kotlin (`ComposeRequest`, the Rust answers) has JVM tests in
`app/src/test/kotlin/dev/rosty/messages`. Build: `scripts/build-apks.sh messages`.
Device checks are in [messages-acceptance.md](messages-acceptance.md).

## Stops host

`android/stops` (activity `dev.rosty.stops.MainActivity`, `minSdk` 34, `targetSdk` 36) uses the shared `:platform` and
`:shell` modules. Permissions: `ACCESS_FINE_LOCATION`,
`ACCESS_COARSE_LOCATION`, `ACCESS_BACKGROUND_LOCATION`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_LOCATION`, `POST_NOTIFICATIONS`,
`USE_FULL_SCREEN_INTENT`, `VIBRATE`, `WAKE_LOCK`, `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`,
`USE_EXACT_ALARM` (Stops is an alarm app; no `SCHEDULE_EXACT_ALARM`), `RECEIVE_BOOT_COMPLETED`,
`ACCESS_NETWORK_STATE` and `INTERNET` (gateway, arriving-soon message only).

`ACCESS_BACKGROUND_LOCATION` is there because of the Android 11+ while-in-use rule: a foreground
service of type `location` started while the app is in the background (after a process death, a
`START_FLAG_REDELIVERY` restart or the watchdog) only gets location when the app holds it. Stops has
`minSdk` 34, so the rule always applies. It is recommended, not required (AD-SA7 in
[architecture.md](architecture.md)): the Trip tab asks for it after foreground location. When Android
still refuses a background restart, `TripService` posts a notification on the channel `trip_problem`
("Trip paused", `IMPORTANCE_HIGH`) and Stops resumes with `backend::resume_trip` (AD-SA8).

Stops also uses the shared `telecom::share_text` (Saved > a place > Share); without a share sheet it copies the text to the clipboard.

| Component | Does |
| --- | --- |
| `TripService` (`foregroundServiceType="location"`) | location updates; each fix goes to `Headless.call("trip_fix", ...)`, the answer sets the next interval, the ongoing notification and the ring |
| `TripWatchdogReceiver` | exact alarm that asks for a fix when none arrived (Doze) |
| `AlarmActivity` | fallback alarm (plain Views); with `PlatformComponents.tripAlarm` installed (Stops: `StopsAlarmActivity`, the Compose alarm face over the lock screen: time, "Crossed A – B", Dismiss, Snooze; Back snoozes) it forwards there |
| `TripAlarmReceiver` | snooze fire and the notification's Dismiss/Snooze actions, through `Headless.call("trip_alarm", ...)` |
| `BootReceiver` | ends a trip left running before a reboot (`trip_end`, `cancelled`) |
| `MainActivity` | `VIEW` for `geo:` and the maps hosts (`maps.google.com`, `www.google.com/maps`, `www.openstreetmap.org`, `maps.apple.com`), `SEND text/plain`; both reach Rust through `Application::on_open_urls` and `on_receive_share` |

**Idle location.** To centre the map before a trip, `StopsLocation` answers two bridge calls:
`lastLocation` (sync, the last known fix or nothing) and `locateOnce` (asks for one fresh fix and
returns false without permission or a provider). The fix arrives as a `stops_location` event
(`rosty_android::location`, parsed by `parse_location_fix`). There is no background tracking and
no fix is stored.

`RostyStopsApp.onCreate` installs the bridge and sets `Headless.libName = "rosty_stops"`. Kinds and
JSON of the headless call are documented at the top of `apps/stops/src/headless.rs`.

**Settings that reach Kotlin.** Sound and vibration are read by `TripAlarm.ring` from
`stops-prefs.json` in the data directory of the last trip (both on when the file is missing or
unreadable, so a test ring before the first trip uses the defaults). The snooze length is applied in
Rust (`trip_alarm`, `snooze_min`). The Settings tab also offers the battery exemption
(`xiaomi::request_ignore_battery_optimizations`), the Xiaomi autostart page when `xiaomi::detect()`
finds MIUI or HyperOS, and the exact-alarm status.

**Alarm channel, audio and full screen.** `TripAlarm` posts on the channel `trip_alarm_v2`
(`IMPORTANCE_HIGH`, alarm sound with `USAGE_ALARM` attributes, `setBypassDnd(true)`; the old
`trip_alarm` channel is deleted), with `CATEGORY_ALARM`, so Do Not Disturb treats it as an alarm. On
Android 14+ `NotificationManager.canUseFullScreenIntent()` is checked at ring time; when denied the
heads-up notification and sound still run and Kotlin emits `{"state":"error","error":"full_screen"}`
on `trip_status`. The Stops UI row "Let the alarm wake the screen" reads
`rosty_android::permissions::can_use_full_screen_intent` (desktop `Unsupported`), opens
`open_full_screen_intent_settings` and refreshes when the window is activated again.
`AlarmActivity` uses `setShowWhenLocked` and `setTurnScreenOn`. `AlarmSound` requests
`AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE` with alarm attributes (abandoned on stop), raises
`STREAM_ALARM` to at least 80 % of max (or keeps a louder user level) with a ramp of about 4 s and
restores the saved level afterwards, then walks the sound fallback chain (AD-SA4). The ring stops
after 10 minutes and re-rings after the snooze length (AD-SA5). The policy comes from
`rosty_geo::alarm::AlarmPlan`.

**Doze.** Snooze uses `setAlarmClock`, which Doze lets through; the watchdog is an exact alarm. If
`canScheduleExactAlarms()` is false they fall back to `setExactAndAllowWhileIdle`, which may be late.
HyperOS can still delay location for a foreground service; the battery and autostart rows are the
mitigation. None of this has run on a phone: the open item is in [roadmap.md](roadmap.md#rosty-stops).

**Trigger and `FixOut`.** The service is trigger-agnostic: it reads `state`, `ring`, `next_fix_ms`,
`high_accuracy`, `retry_ms` (watchdog window), `title` and `text`. `distance_m` is now the distance to the line A-B. New fields,
all optional so older answers still parse: `side` (`"left"`, `"right"` or absent when on the line),
`inside` (bool, in the circle) and `circle_m` (metres to the circle, 0 inside). A `trip.json` of the
old single-destination shape is moved to `trip.legacy.json` and the service is answered
`{"state":"ended"}`.

Desktop: `ROSTY_STOPS_SIMULATE=1 cargo run -p rosty_stops` feeds synthetic fixes through the same
headless handler; the simulator starts 2 km left of the midpoint and walks across the diameter to
the right side, so the alarm rings once. Build: `scripts/build-apks.sh stops`.

## WhatsApp push and call audio

WhatsApp lives on the gateway ([architecture.md](architecture.md#whatsapp-gateway)).
The Kotlin side adds three small pieces to the bridge:

- `WaPush`: `RostyBridge.waPushToken()` reads the FCM token **by reflection** on
  `com.google.firebase.messaging.FirebaseMessaging`, so a host without Firebase still
  compiles and gets `""` (the app then registers nothing and the gateway sends it no
  push). `WaPush.onMessage(data)` turns an FCM data message into the Rust event
  `wa_push` (JSON of the data map).
- `WaCallAudio`: `AudioRecord` (`VOICE_COMMUNICATION`) and `AudioTrack`
  (`USAGE_VOICE_COMMUNICATION`), 16 kHz mono PCM16, 960-sample frames passed as
  base64 through `waAudioStart`, `waAudioStop`, `waMicFrame` and `waPlayFrame`.
  `waAudioStart` sets `AudioManager.MODE_IN_COMMUNICATION` and returns `false`
  without `RECORD_AUDIO`. Phone declares that permission in its manifest, and asks for it on demand through
  `permissions::Group::Microphone` (first WhatsApp call, or the "Allow" pill). The
  speaker toggle is `rosty_android::wa::call_audio_speaker`.
- `WaIncoming`: the incoming WhatsApp call notification, `CallStyle.forIncomingCall`
  on channel `wa_calls` with a full-screen intent and Answer and Decline actions.
  `WaIncomingNotice.of(data)` (pure, JVM-tested) reads an FCM `kind=call` message and
  picks the title: `name`, else the number in `from`, else "WhatsApp call".
  `WaPush.onMessage` shows it before it emits `wa_push`, so a cold process rings.
  Rust can show or cancel it through `rosty_android::wa::show_incoming` and
  `cancel_incoming`.
- `wa_call_action`: each notification button opens the launch activity with the extras
  `wa_call_id` and `wa_call_action` (`answer` or `decline`). The host's `MainActivity`
  calls `RostyBridge.deliverWaCallAction(intent)`, which queues the event
  `wa_call_action` (`{"call_id", "action"}`); Phone answers or declines once per call
  id. Decline sends the task back (`moveTaskToBack`) so the UI does not open.
- `call_end`: `WaPush.onMessage` handles an FCM `kind=call_end` message before it emits
  `wa_push`: it cancels the ringing `WaIncoming` notification for `call_id`, and with
  `missed=1` posts "Missed WhatsApp call" on channel `wa_missed` (importance default,
  title from the same name, number or "WhatsApp call" rule; tapping it opens the launch
  activity). `WaMissedNotice.of(data)` and `WaIncoming.missedNotificationId` are pure and
  JVM-tested; the missed notification id differs from the ringing one for the same call.
  The `wa_push` event then makes Phone fetch `GET /v1/calls`, which puts the call into
  Recents.

Push itself is optional and is a separate source set (the `firebase` flavor) of Phone and Messages. Put `google-services.json` in
`android/phone/`. Only when that file exists, `app/build.gradle.kts`
applies the `com.google.gms.google-services` plugin, adds `firebase-messaging`, adds
the source directory `src/firebase/kotlin` and merges `src/firebase/AndroidManifest.xml`.
Without the file the build is unchanged and no Firebase code is compiled.

The source set holds `RostyMessagingService`, a `FirebaseMessagingService` that only
calls `WaPush.onMessage(message.data)`:

- `kind=call`: `WaIncoming` posts the full-screen notification; Answer opens the
  activity and `wa_call_action` reaches Rust, which answers through the gateway.
- `kind=call_end`: the ringing notification goes away; a missed call posts the
  `wa_missed` notification.
- `kind=message`: the `wa_push` event; no message text is in the push, the app fetches it from
  the gateway. Phone stops there. (In the GPUI app Messages also built the notification with
  `nativeHeadless("wa_digest")`; the Kotlin apps do not, see [WhatsApp vault](#whatsapp-vault-kotlin-apps).)

The token is registered once per launch and link; a rotated token is picked up on the
next launch.

## WhatsApp vault (Kotlin apps)

Messages, Phone, Contacts and Stops each keep their WhatsApp link in a vault
([architecture.md](architecture.md#whatsapp-vault-ad-wa12) has the key hierarchy and the files). The Android
pieces:

- **Keystore and prompts** (`:platform` `vault/`): `AndroidVaultKeystore` makes the AES-256-GCM keys in
  AndroidKeyStore (StrongBox when present, falling back to the TEE; `setUnlockedDeviceRequired(true)`;
  `setUserAuthenticationParameters(0, …)`, so each seal and open is its own `BiometricPrompt` with a
  `CryptoObject`). `androidx.biometric` 1.1.0 needs a `FragmentActivity`: `RostyShellActivity` is one. Every app
  declares `USE_BIOMETRIC` (not `USE_FINGERPRINT`). K_hw (`rosty.wa.k.<id>`) takes a Class 3 biometric or the
  screen lock and survives a new enrolment; K_daily (`rosty.wa.d.b.<id>` biometric, `rosty.wa.d.c.<id>` screen
  lock on a phone with no Class 3 biometric) is invalidated by one. Round 7c adds K_stay (`rosty.wa.s.<id>`): no
  user authentication, only `setUnlockedDeviceRequired(true)`, used with no prompt to reopen the vault (a locked
  phone answers `DeviceLocked` and the wrap is kept; a dead key is deleted). Removing the screen lock deletes K_hw
  and K_daily: the vault is then broken and only "Forgot passphrase" (reset and link again) helps; K_stay is never
  used without a screen lock. `aliases()` lists only the vault's kinds, never the push key (`rosty.wa.push.*`).
- **State and screens** (`:wa` `vault/`): `WaVault` (no link, needs setup, locked, unlocked, broken) and the setup,
  unlock, change and forgot pages behind `WaVaultGate`. The passphrase field is a platform `EditText`
  (`IME_FLAG_NO_PERSONALIZED_LEARNING`, visible-password input, no suggestions); "Copy passphrase" uses the
  sensitive clipboard and clears it after 60 s. `SecureWindow` holds `FLAG_SECURE` per window.
- **Stays unlocked** (round 7c, `:shell` `VaultUseLifecycle`): no screen-off receiver, no background timer, no
  boot drop. Each activity start of an app with a `wa-vault.json` is a use: an open vault moves its 90-day clock
  (`vault.touch`, written at most once an hour), a locked one reopens with its stay wrap. "Lock WhatsApp now" locks
  every Rosty app through `WaLockAllReceiver` (manifest, `WA_LINK`), which also reaches an app that is not running
  and deletes its stay wrap without starting the core. The settings have no auto-lock row any more.
- **Media in RAM** (Messages): `MemfdRamFiles` (`memfd_create`, read through `/proc/self/fd/<n>`) so the image
  loader, the players and the gateway's send read RAM files by path.
- **Notifications while locked**: Messages' `LockedWhatsAppNotice` (one notice with the count, no action, public on
  the lock screen); Phone's `WaPush.locked` path (true in a cold process) posts the content-free CallStyle notice
  without a full-screen intent. Neither makes a gateway request.
- **Hand-over**: `WaLinkProvider` (`<package>.walink`, signature permission `dev.rosty.permission.WA_LINK`) answers
  only while its process has the vault unlocked; the receiving app asks only when the person taps "Use the link from
  …" on its link screen (round 7a: also by itself on the link screen and on the locked page; Stops takes part).
  Since round 7c the receiver then holds its own stay wrap.
- **Migration** (`:wa` `WaPlaintextMigration`, wired in `ShellContainer`): at an activity start, and after each
  unlock, until it has finished once (`rosty_wa_migration` preferences, `plaintext_wiped`). It runs when the vault is
  unlocked, when there is no link, or when the vault is broken; while locked too, unless Phone's
  `wa-identity.json` still waits to move into the vault cache at the next unlock; never while a link waits for its
  vault (Rust also refuses with `no_vault` while `whatsapp-link.json` has no vault). Kotlin drops the `declined`
  mark in `wa-link-share`, the message text of WhatsApp reminders in `rosty_message_reminders`, `cacheDir/wa-full`
  and (Messages) the `wa:` drafts and mutes; then `vault.wipe_plaintext` deletes the files Rust owns. A run with a
  failure is retried at the next start. Device checks: `_bmad-output/kotlin-ui/plans/wa-vault-device-tests.md`.

## Contact photos (Phone, story 10.5)

The bridge still moves only strings and ints. `RostyBridge.contactPhoto(uri, size)`
(`ContactPhotos.kt`) centre-crops the `PHOTO_THUMBNAIL_URI` image to a square of at most
`size` px, writes a PNG into `cacheDir/contact-photos/` and returns its path (`""` for none).
Rust (`backend::contact_photo`, background executor only) reads and decodes the file; the
`photos` module keeps 64 decoded `RenderImage`s in an LRU keyed by contact id. Avatars never
decode while painting. A photo edited in Contacts shows after the cached file is older than
10 minutes and the LRU entry was evicted or the app restarted.

### Changing a contact photo (Phone)

Phone now uses the contact-photo picker hand-back. "Choose new photo" in the photo viewer calls
`rosty_android::documents::pick_contact_photo`; the system picker answers with a `document_result`
of `DocumentOp::ContactPhoto`, and Phone applies it only when it asked for it itself
(`pending_photo_for`). The image is then written with `contacts_edit::set_photo` from a crop plan
made by `rosty_core::contact_photo`, and "Remove photo" uses `contacts_edit::remove_photo`. Both
return `Error::Unsupported` on desktop, where the pill says the action is not available.

## Gallery save and image share (MediaShare.kt)

`MediaShare.kt` (now in `android/platform`) backs
`rosty_android::media::save_image_to_gallery` and `share_image`; both return
`Error::Unsupported` on desktop. Save inserts into `MediaStore.Images` under
`Pictures/Rosty` with `IS_PENDING`, so no storage permission is needed (minSdk 34). Share
copies the image into `cacheDir/share/` (the newest 20 are kept) and hands the share sheet a
`content://` URI served by `RostyShareProvider`.

The host manifest must declare the provider (the Phone app already does):

```xml
<provider
    android:name="dev.rosty.bridge.RostyShareProvider"
    android:authorities="${applicationId}.rostyshare"
    android:exported="false"
    android:grantUriPermissions="true" />
```

The provider is read-only (`mode "r"`), serves only files in `cache/share` and rejects names
with separators or traversal (`MediaShare.isSafeName`).

## Contacts bridge additions

`RostyBridge.setContactGroupMembers(groupId, json)` (`ContactsEdit.setGroupMembers`) applies
`{add:[contactId], remove:[contactId]}` to a group in one `applyBatch` and answers
`{added, removed, skipped}`; contacts with no raw contact in the group's account are skipped.
`RostyBridge.sendEmailTo(address)` opens the e-mail composer (`mailto:`). `contactsFull` now
exports every contact, not only those with a number.
