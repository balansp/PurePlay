# PurePlay Test Plan

Run everything with:

```bash
./gradlew :app:testDebugUnitTest
```

All automated tests run on the JVM (plain JUnit, kotlinx-coroutines-test, Turbine, Robolectric 4.16
for Room/Compose). No emulator, device or real receiver is touched. **Last run: 208 tests, 0
failures, 0 skipped.** The mock-receiver suite was re-run 10× and the HTTP suite 3× to check for
flakiness (all passed after fixing the races described below).

## Automated test inventory

| Suite | Tests | Covers |
|---|---|---|
| `PlaylistDomainTest` | 7 | Recursive traversal, natural sorting, nested-selection de-duplication, 9-track A. R. Rahman fixture order |
| `PlaylistRowsTest` | 4 | Hierarchical rows, indentation, hidden common prefix, unique keys |
| `ShuffleEngineTest` | 22 | All four shuffle modes, three repeat modes, history, direct selection, queue add/remove, seeded determinism |
| `PlaybackControllerTest` | 28 | Restore without autoplay, completion, repeat, transport switch, persistence of modes, toasts, unsupported formats, paused next/prev |
| `QueuePersistenceTest` (Robolectric/Room) | 4 | Queue persistence round-trip, replacement, special characters, 2 500-item chunking |
| `NativeAudioParserTest` | 7 | FLAC STREAMINFO (incl. ID3 prefix, 24/192), WAV, AIFF (80-bit rate), DSF, ALAC (96 kHz via ALACSpecificConfig), garbage → null, quality line |
| `HeosProtocolTest` | 13 | Command serialization, allowlist, URL/pid validation, encoding, response/event/error parsing, `command under process`, JSON |
| `DlnaAndDiscoveryTest` | 10 | Device description, XXE refusal, SOAP envelope/response/fault, time parsing, protocol-info negotiation, DIDL escaping, SSDP, AVR-X1800H identification, Denon status parsing |
| `ReceiverSafetyGuardTest` | 23 | Published volume is receiver-confirmed only and cleared on failure/disconnect, MVMAX republish, volume scale conversion, 75 ceiling, receiver limit, stale/unknown rejection, rate limiting, allowlist validation, identity gating, epoch discard, timeouts, bounded retries, external changes |
| `MediaHttpServerTest` (real sockets) | 13 | SHA-256 equality, full GET, ranges (open/suffix/clamped), reassembly hash, HEAD, 416 cases, DLNA headers, unauthorized tokens and traversal, revocation, non-LAN 403, concurrency + 503, interrupted clients, 256 MB sparse file |
| `MockReceiverTest` (simulated AVR) | 19 | See below |
| `PlayerScreenTest` (Robolectric Compose) | 11 | Main player, 64 dp button, gestures (left/right; vertical, short & diagonal ignored), playlist view rendering and auto-scroll, shuffle/repeat cycling, play/pause, error/empty states, accessibility actions |
| `FolderAndDeviceUiTest` (Robolectric Compose) | 13 | Folder navigation/counts/breadcrumb, clickable and deeply nested breadcrumbs, tri-state select all, Play all / Shuffle & play with and without selection, rapid presses, empty/unreadable folders, recursive selection → 9 tracks without duplicates, single file add, search, device selector, manual IP validation |
| `VolumeOverlayTest` (Robolectric Compose) | 7 | Overlay size, confirmed value / `--`, 2 s dismissal with timer reset, hide on disconnect, touch pass-through, playlist positioning (8 dp, centred), progress over effective range and clamping |
| `ScreenshotTest` | 3 | Renders `docs/screenshots/player_and_playlist.png`, `volume_overlay.png` and `file_explorer.png` |

### Simulated receiver (`MockReceiver`)

A test-only HEOS CLI server, Denon `MV` control server and UPnP AVTransport/ConnectionManager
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

### Defects found by the tests and fixed

1. 503 responses were reset by TCP before the client could read them (request not drained).
2. Denon status lines and disconnect notifications travelled on two flows; a late `MV` line could
   re-populate volume after a disconnect. Now one ordered stream.
3. Natural sort compared leading zeros before the rest of the name.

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
