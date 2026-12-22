# Call recording (Rosty Phone)

Owner's request (Turkish): "aramalara görüşme kaydetme özelliği kodlat". Decisions by the owner: normal (cellular) calls
only, never WhatsApp calls; no beep or other sound, only a written notice that telling the other person is the user's own
responsibility.

## What Android allows

- The call itself (`VOICE_CALL`, `VOICE_DOWNLINK`) needs `CAPTURE_AUDIO_OUTPUT`, a `signature|privileged` permission. An
  app installed from an APK cannot get it, not even as the default phone app.
- The microphone sources (`VOICE_RECOGNITION`, `MIC`) are not reliable either: since Android 10 an ordinary app's
  microphone may be muted during a call. The app then gets no error, only samples that are exactly zero.
- So there are three possible results on a given phone: both sides from the line (unlikely), the user's own voice with the
  other person faint or audible only on speaker, or **nothing at all**. Only a call on the phone can tell which.
- Android also limits starting the microphone while the app is not on screen. Auto-record of a call answered from the lock
  screen or a headset may therefore find silence until the call screen is opened; the app keeps trying (test 8).
- Not done, because it would need the owner's decision: an accessibility service. Android treats some of these more
  kindly for audio capture, but Google Play forbids using one to record calls, and it can read the whole screen.

The app never pretends: a call that gave only silence leaves no file, the button says "No sound", and the app says in
writing that nothing was saved.

## Design

| Part | Where |
| --- | --- |
| File names, matching a recording to a call, what the limits delete | `rosty_core::call_recording`, ops `call_recording.name / .for_calls / .plan` |
| Source chain, encoder, files, settings, foreground service | `android/platform/.../recording` |
| Player, sharing, lists for the screens | `phone/.../recording` |
| Record button | `phone/.../incall/RecordButton.kt` |
| Pages | `phone/.../settings/recording` |

- **Source chain** (`CallCapture`): `VOICE_CALL`, then `VOICE_RECOGNITION`, then `MIC`. A source counts only when real
  sound arrives; one that is refused or silent gives way to the next. After the last one the chain starts again, because
  another app may let the microphone go. The sound heard while testing a source is kept.
- **File**: 16 kHz mono AAC-LC, 32 kbit/s, in an `.m4a` (about 15 MB an hour), with a small `.json` beside it: number,
  time of the call, direction, length and the source that worked. It is `<name>.part` until it is complete.
- **Place**: `noBackupFilesDir/recordings`: private to the app and never in a backup. A recording leaves it only through
  the share sheet; the copy made for that is in the cache and goes when the recording is deleted.
- **Service**: `CallRecordingService`, foreground, type `microphone`, only while a call is recorded.
- **On hold** the recording pauses and lets the microphone go. With two calls, only the active one is recorded.
- **Never recorded**: WhatsApp calls and emergency numbers.
- **Settings**: off by default. The first switch-on shows the notice and stays off until it is accepted. Auto-record (all
  calls, or chosen contacts) is off by default too. Limits by age and by total size, both off by default. With less than
  100 MB free no recording starts, and one stops at 50 MB.
- **Log**: tag `call-recording`: `source_refused`, `source_silent`, `source_works` with the source's name, and `ended` with
  the source and the length. Never a number.

## What the owner tests on the phone

Nothing about the sound can be checked without a real call.

1. Settings, Call Recording: switch it on. The notice opens; "Not now" leaves the switch off. Accept it and allow the
   microphone.
2. Call a second phone you own and tap Record at the top right. Talk on both ends for 20 seconds **on the earpiece**. Does
   the button show a red dot and the time, or "No sound"?
3. Hang up. Open the call in Recents, then its details, and play the recording. Is your voice there? The other side's?
4. Do it again **on speaker**, then with a Bluetooth headset. Note the result of each.
5. Which source worked: the row in the call's details says "from the line" (`voice_call`) or "microphone". For the exact
   name, open Diagnostics (tap the version in Settings seven times), then the logs, tag `call-recording`: `source_works`.
6. Leave the call screen while recording, and lock the phone for a minute. Is the recording complete? Is the
   notification "Recording the call" there?
7. Put the call on hold and take it back: "Paused", then the time goes on.
8. Auto-record: All calls, then Chosen contacts with one person. Call with the app open, and once with the app closed and
   the phone locked.
9. A WhatsApp call shows no Record button.
10. In Recents a recorded call has a small microphone. Play, share and delete a recording; "Delete all recordings"
    empties the page.
11. Is there really no sound or beep on either side when recording starts and stops?
