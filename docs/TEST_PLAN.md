# PurePlay Test Plan

Run everything with:

```bash
./gradlew :app:testDebugUnitTest
```

All automated tests run on the JVM (plain JUnit, kotlinx-coroutines-test, Turbine, Robolectric 4.16
for Room/Compose). No emulator, device or real receiver is touched. **Last run: 282 tests, 0
failures, 0 skipped.** The mock-receiver suite was re-run 10× and the HTTP suite 3× to check for
flakiness (all passed after fixing the races described below).

## Automated test inventory

| Suite | Tests | Covers |
|---|---|---|
| `PlaylistDomainTest` | 7 | Recursive traversal, natural sorting, nested-selection de-duplication, 9-track A. R. Rahman fixture order |
| `PlaylistRowsTest` | 6 | Hierarchical rows, indentation, hidden common prefix, unique keys, played/current/next/upcoming statuses, nested completed folders, summary |
| `ShuffleEngineTest` | 31 | All four shuffle modes, three repeat modes, history, direct selection, queue add/remove, seeded determinism, `peekNext` equals the actual next track across Repeat All cycles in every mode, restored history excluded |
| `PlaybackControllerTest` | 39 | Restore without autoplay, completion, repeat, transport switch, persistence of modes, toasts, unsupported formats, paused next/prev, playback history (confirmed completions only; skips/failures/disconnects excluded; Repeat All reset; Repeat One counted once; removal; replacement; persistence/restore) and next-track accuracy in all shuffle modes, phone calls (incoming/outgoing/rejected/missed, call waiting, consecutive, no resume after manual pause/track change/device switch/disconnect/unavailable receiver) |
| `QueuePersistenceTest` (Robolectric/Room) | 4 | Queue persistence round-trip, replacement, special characters, 2 500-item chunking |
| `NativeAudioParserTest` | 7 | FLAC STREAMINFO (incl. ID3 prefix, 24/192), WAV, AIFF (80-bit rate), DSF, ALAC (96 kHz via ALACSpecificConfig), garbage → null, quality line |
| `HeosProtocolTest` | 13 | Command serialization, allowlist, URL/pid validation, encoding, response/event/error parsing, `command under process`, JSON |
| `DlnaAndDiscoveryTest` | 11 | Device description, XXE refusal, SOAP envelope/response/fault, time parsing, protocol-info negotiation, DIDL escaping, SSDP, AVR-X1800H identification, Denon status parsing (incl. `MS` sound-mode reports) |
| `ReceiverSafetyGuardTest` | 27 | Published volume is receiver-confirmed only and cleared on failure/disconnect, MVMAX republish, volume scale conversion, 75 ceiling, receiver limit, stale/unknown rejection, rate limiting, allowlist validation, identity gating, epoch discard, timeouts, bounded retries, external changes, sound-mode allowlist/rate limit/no retry/no volume, sound-mode report mapping |
| `MediaHttpServerTest` (real sockets) | 13 | SHA-256 equality, full GET, ranges (open/suffix/clamped), reassembly hash, HEAD, 416 cases, DLNA headers, unauthorized tokens and traversal, revocation, non-LAN 403, concurrency + 503, interrupted clients, 256 MB sparse file |
| `MockReceiverTest` (simulated AVR) | 40 | See below |
| `PlayerScreenTest` (Robolectric Compose) | 16 | Main player, 64 dp button, gestures (left/right; vertical, short & diagonal ignored), playlist icon (48 dp, beside the folder icon), shuffle/repeat cycling, play/pause, error/empty states, accessibility actions, sound-mode row (48 dp, hidden for local playback, disabled while unknown/pending, no overlapping touch targets) and selector |
| `FolderAndDeviceUiTest` (Robolectric Compose) | 17 | Per-directory scroll restoration (300+ folders) and last-opened highlighting via back, breadcrumbs and reopening, stable order across navigation and content changes, highlight independent of selection, Folder navigation/counts/breadcrumb, clickable and deeply nested breadcrumbs, tri-state select all, Play all / Shuffle & play with and without selection, rapid presses, empty/unreadable folders, recursive selection → 9 tracks without duplicates, single file add, search, device selector, manual IP validation |
| `VolumeOverlayTest` (Robolectric Compose) | 7 | Overlay size, confirmed value / `--`, 2 s dismissal with timer reset, hide on disconnect, touch pass-through, Active Playlist positioning (8 dp, centred), progress over effective range and clamping |
| `ActivePlaylistTest` (Robolectric Compose) | 6 | Hierarchy and summary, every status, shuffled history and actual next, tap keeps screen open, long-press removal confirmation, mini-player and back, 5,000-song list opened at the current song, indicators driven by the real controller incl. disconnection |
| `ReceiverReconnectTest` (Robolectric + simulated AVR) | 7 | Auto-connect on load at last IP without side effects, IP change rediscovered by serial (impostor rejected), unavailable receiver retried with preference kept and no phone fallback, reconnection after loss without play/volume/sound-mode changes, switch to phone during an attempt wins and persists, switch back, single connection under repeated starts, DataStore persistence |
| `CallStateMonitorTest` (Robolectric) | 8 | Cellular (Android 12+/10, permission denial, strong references, dual SIM), VoIP via audio mode without permission, focus held only for receiver playback, transient loss interrupts / ducking ignored, overlapping cellular+mode+focus, permanent focus loss drops resume |
| `ReconnectLoopTest` | 2 | Backoff 2/5/10/20/30/30 s, immediate retry on network return, no attempts offline, single flight, cancel |
| `ScreenshotTest` | 5 | Renders `docs/screenshots/player_and_playlist.png`, `active_playlist_shuffled.png`, `volume_overlay.png`, `file_explorer.png` and `sound_mode.png` |

### Simulated receiver (`MockReceiver`)

A test-only HEOS CLI server, Denon `MV`/`MS` control server and UPnP AVTransport/ConnectionManager
renderer on loopback ports. The renderer **downloads the published URL and hashes it**, so the
end-to-end path (SAF-like file → `MediaHttpServer` → renderer) is verified byte for byte.

| Scenario | Test |
|---|---|
| Successful playback (DLNA), SHA-256 equality, no competing HEOS commands | `dlna playback delivers the original file byte for byte` |
| Pause / resume / seek | `pause resume and seek` |
| Track completion | `track completion is detected`, `user stop is not mistaken for completion` |
| Volume changes in 0.5 dB | `volume steps go through the guard …` |
| Receiver-enforced limit (`MVMAX`) | `receiver enforced volume limit is respected` |
| Application ceiling | `application ceiling holds even when the receiver allows more` |
| External volume change | `external volume change is observed and used` |
| Rapid button presses | `rapid hardware volume presses cannot cause a jump` |
| Malformed responses | `malformed heos lines are ignored …` |
| Delayed responses / timeouts | `delayed receiver responses beyond the timeout fail the command`, `silent volume channel fails closed` |
| Disconnection | `disconnection is reported and volume state is invalidated` |
| Reconnection | `reconnection never sends playback or volume commands by itself` |
| Unsupported commands | `seek over heos is unsupported`, `unknown heos commands are rejected before sending` |
| Unsupported formats | `unsupported formats are refused without transcoding or sending anything` |
| HEOS URL transport | `heos url playback defers loading until play and reports progress and completion` |
| Sound mode query / parsing | `current sound mode is queried and parsed without changing it` |
| Sound mode selection + acknowledgement, no volume change | `selection is confirmed by the receiver event and never touches volume`, `dts surround is confirmed by whichever dts upmixer the receiver applies` |
| Unsupported (refused) mode | `refused mode fails gracefully and shows the receiver's actual mode` |
| Missing event / command timeout | `missing event falls back to one MS query for acknowledgement`, `command timeout without any receiver response fails cleanly` |
| External and unknown modes | `external changes from the remote are reported including unknown modes` |
| Rapid selection | `rapid selections send one command and later ones are dropped` |
| Disconnection / reconnection | `disconnection clears the mode and reconnection only reads it` |
| Lossless playback unaffected | `sound mode change leaves lossless playback untouched` |
| Playlist interactions send no volume command, never delete files | `playlist interactions only issue playback commands and never touch volume` |
| Natural completion when the renderer resets RelTime / cur_pos to 0 after ending (DLNA and HEOS); mid-track receiver stop is not completion | `natural end is completion even when the renderer resets its position after stopping`, `receiver stopping mid track is not completion` |
| History, summary and Next through the real controller + simulated AVR (auto-advance, skip, shuffle, Repeat All cycle reset) | `history and summary follow natural completion, automatic advance, skips, shuffle and repeat` |

### Defects found by the tests and fixed

1. 503 responses were reset by TCP before the client could read them (request not drained).
2. Denon status lines and disconnect notifications travelled on two flows; a late `MV` line could
   re-populate volume after a disconnect. Now one ordered stream.
3. Natural sort compared leading zeros before the rest of the name.
4. Natural track ends were classified as early stops when the renderer reported position 0 after
   stopping, so no completion was recorded and playback did not auto-advance. Completion is now
   judged on the furthest position reached.
5. Phone calls never paused playback on the device: the TelephonyCallback was registered with no
   strong reference; Android holds it weakly, so after the first GC events were dropped silently
   (Robolectric's shadow holds it strongly, hiding the bug). Found from the device's telephony
   registry and logcat during an outgoing call.

## Not automated

* Instrumented tests on a device/emulator (no system image was available). The Compose and Room
  tests use Robolectric instead.
* Real receiver behaviour, Android lock-screen/background volume routing, battery behaviour.

## Physical acceptance checklist — Denon AVR-X1800H

**Status: NOT PERFORMED.** None of these may be reported as passed until done on real hardware.
Record date, phone model/Android version, AVR firmware, and result for each.

### Preparation

- [ ] AVR: Network Control = Always On; Volume Limit = 60 (−20 dB); master volume ≈ −60 dB.
- [ ] Phone and AVR on the same Wi-Fi/LAN; note the AVR's IP.
- [ ] Remote control at hand.

### Discovery and identity

- [ ] AVR appears in the device dialog as "Denon AVR-X1800H · <ip>".
- [ ] Manual IP entry finds it.
- [ ] Connecting does **not** power on the AVR from standby, does not change input, volume or sound mode.
- [ ] After app restart PurePlay reconnects automatically and does **not** start playback or change volume.
- [ ] Give another device the AVR's old IP (or edit the saved host) → PurePlay refuses (identity mismatch).

### Lossless delivery

- [ ] AVR front display/info shows the expected input format for 16/44.1 FLAC.
- [ ] 24/96 and 24/192 FLAC play; AVR reports the source rate.
- [ ] WAV, ALAC (.m4a) play — or a clear "not supported" message appears (no transcoding).
- [ ] DSD (.dsf/.dff) behaviour recorded (plays or clear refusal).
- [ ] Record which transport the audio-info dialog shows (DLNA vs HEOS) and the served MIME type.
- [ ] Optional: capture the HTTP transfer (router/pcap) and compare SHA-256 with the source file.

### Transport

- [ ] Play, pause, resume, next, previous all work.
- [ ] Audio-info dialog shows "DLNA" transport after manual-IP connect and after app restart (auto-reconnect); if it shows HEOS, record it (seek unavailable).
- [ ] Tap-to-seek and drag-to-seek forward/backward, playing and paused, for FLAC (16/44.1, 24/192), WAV, ALAC; position on the AVR matches; play/pause state unchanged; volume unchanged.
- [ ] With DLNA transport, the AVR Now Playing screen (and HEOS app) shows the album cover; it changes on next track / next folder; tracks without embedded art show the default placeholder. Record the result either way.
- [ ] Rapid repeated taps on the seek bar: AVR ends at the last tapped position, no glitches or volume change.
- [ ] Track end advances to the next track (all repeat/shuffle modes spot-checked).
- [ ] Position in the app tracks the AVR.

### Volume (stay below the limit)

- [ ] Volume Up raises by exactly 0.5 dB per press, foreground.
- [ ] Holding Volume Up does not jump (rate limited).
- [ ] At the AVR's limit (60) further presses do nothing.
- [ ] With Volume Limit Off and volume at 75 (−5 dB), Volume Up is refused.
- [ ] Change volume with the remote, then press Volume Up: step is from the new value.
- [ ] Volume keys while app is backgrounded control the AVR.
- [ ] Volume keys on the lock screen control the AVR.
- [ ] After choosing "This phone", volume keys control phone volume again.
- [ ] Track transitions never change volume.
- [ ] Volume overlay appears on each key press, shows the value the AVR displays, disappears 2 s after the last press, and the system volume panel does not appear while connected.
- [ ] Overlay shows `--` (no increase) when the Denon control port is unavailable.

### Lifecycle and network

- [ ] Screen off for a full album: playback continues (Wi-Fi lock), notification and lock-screen controls work.
- [ ] Turn Wi-Fi off mid-track: app reports connection lost, falls back to phone, paused.
- [ ] Wi-Fi back: control reconnects without resuming playback or touching volume.
- [ ] Kill the app process: on relaunch the queue, track and position are restored, paused.
- [ ] Another app holding the Denon control port: PurePlay reports volume unavailable and refuses increases.

### Protected settings (verify unchanged after a full session)

- [ ] Speaker configuration, Audyssey, channel levels, subwoofer level, crossovers, sound mode, volume limit, input.

### Phone calls (physical verification required)

Watch the handler while testing: `adb logcat -c && adb logcat -s PurePlayCallState:D`
(expect `call state: subscription N -> OFFHOOK/RINGING`, `pause -> …`, `pause acknowledged`, and on
hang-up `IDLE`, `resume -> …`, `resume acknowledged`, or `resume: not eligible (reason)`).


- [ ] Local and Denon playback: incoming call pauses, answering keeps it paused, hanging up resumes the same track at the same position.
- [ ] Rejected and missed calls resume; outgoing calls pause and resume.
- [ ] Screen locked / app in background: same behaviour.
- [ ] Pause manually during a call: stays paused afterwards. Change track or output during a call: no resume.
- [ ] Receiver switched off during a call: no resume, no reconnect for it; volume and sound mode unchanged.
- [ ] WhatsApp voice and video, incoming (ringing, answered, rejected, missed) and outgoing, on Denon and on the phone; log shows `audio mode -> IN_COMMUNICATION` and/or `audio focus -> LOSS_TRANSIENT`.
- [ ] Telegram, Signal, Teams, Meet calls; a notification sound or navigation prompt does **not** pause (`LOSS_TRANSIENT_CAN_DUCK` ignored).
- [ ] VoIP call overlapping a cellular call: resumes only after both end.
- [ ] READ_PHONE_STATE denied: Denon playback is not paused for calls; local playback still pauses via audio focus.

### Sound mode (AVR-X1800H, physical verification required)

- [ ] Connecting shows the receiver's current mode under the quality line; it is not changed.
- [ ] Each offered mode is applied (front display) and the row updates; Pure Direct outside North America.
- [ ] Auto reports `MSAUTO` (or note what it reports); Dolby Surround / DTS Neural:X on 2-channel FLAC.
- [ ] Changing the mode with the remote or HEOS/AVR Remote app updates PurePlay within 5 s.
- [ ] A mode the input cannot use shows the error and the receiver's actual mode; nothing is retried.
- [ ] Volume (front display) is identical before and after every sound mode change.
- [ ] Playback continues without a gap or restart while changing modes.
- [ ] With another app holding port 23, the sound mode row is hidden.
