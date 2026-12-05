# Implementation Status

Legend — **Tested**: covered by passing automated tests in this repository. **Simulated**: tested
only against the mock receiver. **Built, untested on device**: compiles and is wired up, but needs a
physical Android device. **Physically unverified**: requires the real AVR-X1800H.

Environment used: macOS 26.6 (arm64), JDK 21, Android SDK 36, Gradle 8.13. No emulator image or
physical device was available; no real receiver was contacted.

## Build

| Item | Result |
|---|---|
| `assembleDebug` | ✅ `app-debug.apk` — 41.6 MB (debuggable, unminified) |
| `assembleRelease` | ✅ `app-release-unsigned.apk` — 4.36 MB (R8 + resource shrinking), measured |
| `lintDebug` | ✅ 0 errors; remaining warnings are newer-dependency notices, KTX suggestions, the intentionally exported Media3 service, and cleartext traffic (required for LAN UPnP) |
| `testDebugUnitTest` | ✅ 274 tests, 0 failures |
| Release on device | ⚠️ Not run — R8 keep rules rely on library consumer rules (Hilt, Room, Media3) and must be smoke-tested |

## Phases

| Phase | Status |
|---|---|
| 1 Project, architecture, dependencies, build | ✅ Done |
| 2 Theme, player, playlist, folder browser, previews | ✅ Done; previews + rendered screenshot |
| 3 SAF access, recursive scan, metadata, persistent playlist | ✅ Done; SAF itself untested on device |
| 4 Shuffle/repeat engine, playback state | ✅ Done, tested |
| 5 Embedded HTTP server + lossless tests | ✅ Done, tested (SHA-256) |
| 6 HEOS/DLNA adapters, discovery, simulated receiver | ✅ Done, simulated |
| 7 ReceiverSafetyGuard, hardware volume | ✅ Guard tested; key routing untested on device |
| 8 Foreground service, MediaSession, lifecycle | ✅ Built; untested on device |
| 9 Integration/UI tests, accessibility, performance | ✅ JVM/Robolectric; no device profiling |
| 10 Build verification, release prep, docs | ✅ Done |

## Feature matrix

| Feature | Status |
|---|---|
| Monochrome theme, main player layout, controls, 64 dp play button | Tested (Robolectric UI) |
| Artwork gestures (left/right; vertical swipes ignored), accessible alternatives | Tested (Robolectric UI) |
| Opening the playlist from the UI | Playlist icon in the player header opens the Active Playlist screen (no gestures) |
| Embedded artwork extraction (Coil + MediaMetadataRetriever) | Built, untested on device |
| Previous/Next Folder buttons (all shuffle modes, Repeat One, availability, serialised) | Tested (engine, controller, Robolectric UI) |
| Seek bar: tap/drag, release-only command, pending-seek hold, failure restore, request merging, unsupported feedback | Tested (Robolectric UI, controller, simulated DLNA); real AVR seek behaviour unverified |
| Receiver artwork: `/artwork/<token>.jpg` (≤500 px JPEG) + DIDL `upnp:albumArtURI` (DLNA only) | Tested (HTTP, DIDL, guard, simulated renderer); display on AVR unverified |
| Active Playlist: hierarchy, played/current/next/upcoming, completed folders, summary, auto-scroll, tap, remove, mini-player | Tested (Robolectric); not verified on a device |
| Playback history (confirmed completions, cycle reset, persistence) and engine-accurate next track | Tested |
| Phone call interruption: pause on RINGING/OFFHOOK, resume on IDLE only after a handler-owned pause on the same transport/track; local also via audio focus | Tested (controller, simulated AVR DLNA/HEOS, Robolectric telephony); not verified with real calls |
| Preferred output persistence, auto-connect on load (last IP → UDN/serial rediscovery), unlimited bounded-backoff reconnection, network-return retry, switch to phone cancels all receiver work | Tested with simulated AVR; not verified on the AVR-X1800H |
| Folder browser: navigation, counts, search, multi/recursive select, Add/Play now | Tested with in-memory tree; SAF provider untested on device |
| File Explorer: clickable breadcrumbs, tri-state Select all, Play all (Shuffle Off), Shuffle & play (Shuffle All Songs) | Tested with in-memory tree (Robolectric); not verified on a device |
| Persistable SAF grants, SD cards, last location | Built, untested on device |
| Natural ordering, depth-first traversal, de-duplication | Tested |
| Queue persistence (Room), modes/position (DataStore), restore without autoplay | Tested (Room via Robolectric; DataStore built) |
| Four shuffle modes, three repeat modes, history, toasts, persistence | Tested |
| Native metadata (FLAC/WAV/AIFF/DSF/ALAC) | Tested with synthesized headers |
| Audio information dialog | Built; row logic covered indirectly |
| Embedded HTTP server (ranges, 416, HEAD, tokens, LAN-only, limits) | Tested (real sockets) |
| Original-file delivery (SHA-256) | Tested (HTTP + simulated renderer download) |
| SSDP discovery, description parsing, AVR-X1800H identification | Parsing tested; live multicast untested |
| DLNA AVTransport playback/seek/position/completion | Simulated |
| HEOS Play URL playback, events, completion | Simulated |
| Format verification via ConnectionManager sink list; refusal instead of transcoding | Simulated |
| Denon `MV` 0.5 dB volume, `MVMAX` limit, external changes | Simulated |
| ReceiverSafetyGuard (ceiling, stale, rate, allowlist, epochs, retries) | Tested |
| Receiver sound mode: `MS?` on (re)connect, `MS` events, explicit selection with receiver acknowledgement, selector dialog | Tested against simulated AVR; not verified on the AVR-X1800H |
| Identity verification and auto-reconnect without side effects | Logic tested/simulated; live untested |
| Hardware volume keys → receiver (foreground) | Built, untested on device |
| Receiver volume overlay (confirmed value, timing, position, pass-through) | Tested (Robolectric UI + guard/mock tests); untested on device |
| Hardware volume keys in background / lock screen (MediaSession remote volume) | **Not claimed** — untested on device |
| Foreground service, notification, lock-screen controls | Built, untested on device |
| Wi-Fi/wake locks only while remote streaming | Built, untested on device |
| Local phone playback (ExoPlayer) | Built, untested on device; never labelled bit-perfect |
| App icon (supplied artwork, adaptive) | Built |
| **Everything involving the physical AVR-X1800H** | **Physically unverified** — see TEST_PLAN checklist |

## Known limitations

* HEOS CLI has no seek; with the HEOS transport the seek bar is disabled.
* Receiver-reported input resolution is shown as "Not reported" (no documented query used).
* No gapless transitions on the receiver (`SetNextAVTransportURI` not used).
* DLNA completion uses 1 s polling while playing (no GENA subscription).
* Denon port 23 commonly allows one client; if busy, volume increases are refused and the sound
  mode is hidden.
* Sound-mode commands are taken from Denon's CY2022 protocol sheet (X2800H/S970H) and the
  AVR-X1800H manual; X1800H behaviour (Pure Direct outside North America, Auto/Dolby/DTS reports)
  is physically unverified. DTS Virtual:X has no documented command and is display-only.
* Folder counts are immediate children only; browser search filters the current folder only.
* `MediaStore` is not used — SAF tree grants are the single library source (keeps permissions minimal).
* Android 16+/17 local-network permission changes: target SDK is 36; re-check when targeting 37.
* Instrumented (on-device) tests are not included; UI tests run under Robolectric.
