# PurePlay Architecture

Single Gradle application module (`:app`), MVVM + pragmatic Clean Architecture, Kotlin,
Jetpack Compose, Hilt, Coroutines/StateFlow.

## Package map

```text
com.pureplay.player
├── MainActivity / PurePlayApp        Entry points; volume-key routing; Coil image loader
├── ui/
│   ├── player/      PlayerScreen (stateless), PlayerViewModel, AudioInfoDialog, previews
│   ├── playlist/    PlaylistView: Active Playlist screen (status rows, mini-player)
│   ├── folders/     FolderBrowserScreen + FolderBrowserViewModel
│   ├── devices/     DeviceSelectorDialog + DevicesViewModel
│   ├── components/  AudioLabels (formatting), EmbeddedArtwork (Coil fetcher), SampleLibrary
│   └── theme/       PureColors, PurePlayTheme, PureIcons (original vectors)
├── domain/          Pure Kotlin — no Android imports
│   ├── model/       Track, AudioFormat, ShuffleMode, RepeatMode, PlaybackState, ReceiverDevice …
│   ├── playlist/    NaturalOrderComparator, FolderTraversal, SelectionResolver, PlaylistRows
│   ├── shuffle/     ShuffleEngine (internal playback order, history, repeat semantics)
│   ├── playback/    PlaybackController (single source of truth), PlaybackTransport interface
│   └── safety/      ReceiverSafetyGuard, ReceiverCommand, DenonVolumeScale, SafetyPolicy
├── data/
│   ├── database/    Room: QueueEntity / QueueDao / PurePlayDatabase
│   ├── preferences/ DataStore: modes, position, last browse location, authorised receiver
│   ├── repository/  QueueRepository, RoomPlaybackPersistence, LibraryRepository (LibrarySource)
│   ├── filesystem/  SafFileNode (DocumentsContract queries under persisted tree grants)
│   └── metadata/    NativeAudioParser (FLAC/WAV/AIFF/DSF/ALAC headers), MetadataExtractor
├── network/
│   ├── http/        MediaHttpServer (embedded), MediaSource, RangeParser, MediaPublisher
│   ├── heos/        HeosCommands (allowlist), HeosMessage parser, HeosClient (TCP 1255)
│   ├── dlna/        UPnP description parser, SOAP, DlnaClient (AVTransport/ConnectionManager), DIDL
│   ├── denon/       DenonControlClient (TCP 23, MV commands only)
│   ├── ssdp/        SsdpDiscovery (M-SEARCH), SsdpParser
│   ├── JsonLite, ReceiverIdentifier, ReceiverDiscovery
│   ├── ReceiverSession   implements ReceiverControlPort (only the guard calls it)
│   └── RemoteTransport   PlaybackTransport for the receiver (all commands via the guard)
├── service/         PlaybackService (MediaSessionService), SessionPlayer (SimpleBasePlayer),
│                    LocalTransport (ExoPlayer), ReceiverManager, StreamingLocks
└── di/              AppModule, BindingsModule
```

## Data flow (unidirectional)

```text
UI event ─▶ ViewModel ─▶ PlaybackController ─▶ PlaybackTransport (Local | Remote)
   ▲                         │  StateFlow<ControllerState>            │ TransportEvent flow
   └──── PlayerUiState ◀─────┴──────────────────────────────────◀────┘
MediaSession (SessionPlayer) reads the same controller state; lock-screen/notification
commands call the same controller methods.
```

* **Single source of truth:** `PlaybackController.state`. The UI, MediaSession and notification all
  render it; nothing else holds playback state.
* **Exactly one transport** is active. Switching output stops and releases the old transport and
  leaves the new one idle (paused) — never auto-plays.
* **Visible playlist vs. internal order:** the queue (`ControllerState.queue`) is always in
  hierarchical natural order. `ShuffleEngine` keeps a separate playback order, cursor and history.
* **Playback history:** `ControllerState.completedIds` holds tracks whose end was confirmed by the
  transport (`TransportEvent.Completed`) — never skips, failures or interrupted tracks. It is a set
  (repeats count once), pruned on removal, cleared when the playlist is replaced or a new Repeat All
  cycle starts (`ShuffleEngine.cycle`), and persisted in DataStore so a restart keeps the cycle; on
  restore, played tracks are kept out of the upcoming shuffled order.
* **Next track:** `ControllerState.nextTrackId = ShuffleEngine.peekNext(repeat)`, refreshed after
  every controller operation. Peeking never reorders; at the end of a shuffled Repeat All cycle the
  next cycle is generated once at peek time and then used by `next()`, so "Next" is always what
  actually plays. The Active Playlist combines these with the queue-derived rows
  (`PlaylistRows.withStatus`, one pass) only when they change — never on position ticks.

## Remote signal path

```text
SAF content URI ─▶ MediaHttpServer (original bytes, Range/206) ─▶ LAN ─▶ AVR-X1800H decoder ─▶ DAC ─▶ amp
                       ▲  opaque /media/<128-bit token>.<ext> URL, LAN clients only
RemoteTransport ─▶ ReceiverSafetyGuard ─▶ ReceiverSession ─▶ DLNA AVTransport  (playback, seek)
                                                           ├▶ HEOS CLI          (fallback playback, events)
                                                           └▶ Denon control MV  (0.5 dB volume)
```

### Transport selection

| Renderer capability | Playback transport | Seek | Format check |
|---|---|---|---|
| UPnP AVTransport present | **DLNA** (preferred) | Yes (`Seek REL_TIME`) | ConnectionManager `GetProtocolInfo` sink list |
| Only HEOS player present | **HEOS Play URL** (`browse/play_stream`) | No (not in HEOS CLI spec) | Not advertised — reported as "Not reported" |

Only one is used per session; HEOS is never sent competing play commands while DLNA is active.

### Volume path

Volume is changed only through the Denon control protocol (`MV` absolute values, 0.5 dB), because
HEOS volume is a 0–100 integer whose mapping to the Denon dB scale is not documented. When the
control port is unavailable, increases are refused and decreases use HEOS `volume_down step=1`.

## Shuffle / repeat semantics (ShuffleEngine)

* Shuffle modes build a **cycle** containing every queued track once; already-played tracks in the
  cycle are never repeated until it is exhausted.
* Mode changes never change the current track; only the upcoming order is rebuilt.
* `SHUFFLE_FOLDERS` anchored on a track finishes the rest of that folder in order first.
* `SHUFFLE_SONGS_WITHIN_FOLDERS` starts with the current folder, then continues in folder order
  (wrapping to earlier folders so the cycle is complete).
* Direct selection: the tapped track becomes current; played tracks stay played; the rest are
  re-sequenced. With shuffle off it is a jump in natural order.
* Queue additions are merged into the upcoming part; removals are dropped; removing the current
  track makes the next one in the order current.
* Repeat ONE repeats on natural completion only; manual next/previous move on (and wrap).
* Repeat ALL starts a new cycle (re-shuffled, avoiding an immediate repeat across the boundary).
* Previous uses play history (bounded to 500) so it returns to what was actually heard; the
  controller restarts the current track instead if more than 3 s have elapsed.
* Folder navigation (`ShuffleEngine.jumpFolder`, `PlaybackController.previousFolder/nextFolder`):
  folders are those present in the queue (empty folders cannot appear). Folder order is the
  original hierarchy, except SHUFFLE_FOLDERS which uses the active shuffled folder sequence.
  Target song: first in original order (OFF / ALL / FOLDERS) or first of the folder's shuffled block
  (SONGS_WITHIN_FOLDERS). The existing order is reused — the cursor moves (or, in SHUFFLE_ALL, the
  target is moved next) — never regenerated. Explicit, so Repeat One does not block it; no wrap.
  Availability is published in `ControllerState.canPreviousFolder/canNextFolder` after every
  serialised controller operation; transitions use the normal load path (no volume commands).
* Randomness is injected (`Random(seed)`) for deterministic tests.

## Persistence

| What | Where |
|---|---|
| Active queue (order + full metadata) | Room `queue` table |
| Shuffle/repeat modes, current track id, position | DataStore |
| Last browsed folder (tree URI + document ids) | DataStore |
| Authorised receiver (host, UDN, serial, model, name) | DataStore |
| Receiver volume | **Never stored** |

On start the controller restores queue/track/position as *paused*; nothing is sent to any device.

## Lifecycle

* `PlaybackService` (Media3 `MediaSessionService`, `foregroundServiceType=mediaPlayback`) owns the
  session; Media3 posts the media notification and promotes/demotes the foreground state.
* `SessionPlayer` reports `PLAYBACK_TYPE_REMOTE` with relative volume while a receiver session is
  active, so hardware keys (including lock screen) reach the guard.
* `StreamingLocks` holds a Wi-Fi lock + partial wake lock only while remote playback is playing.
* Process death: the queue, position and modes are persisted; restore never auto-plays.

## Decisions (where the brief left details open)

| Decision | Reason |
|---|---|
| Version set AGP 8.13.2 / Gradle 8.13 / Kotlin 2.2.21 / KSP 2.2.21-2.0.5 / Hilt 2.57.2 / Compose BOM 2025.10.01 / Media3 1.8.0, compile/target SDK 36 | Stable, mutually compatible, verified to build here. AGP 9 / Kotlin 2.5 existed but were not needed. |
| Embedded HTTP server hand-written (≈300 lines) | Avoids a dependency; full control of range handling, token URLs and LAN-only policy. |
| JSON for HEOS via `JsonLite` | `org.json` is stubbed in JVM unit tests; no extra dependency needed. |
| Files before sub-folders inside a directory | Deterministic depth-first order; matches typical album folder layout. |
| Supported extensions: flac, wav, aif/aiff, m4a (ALAC; AAC flagged lossy), dsf, dff | Lossless focus; formats the AVR-X1800H family accepts over network. |
| Folder browser search filters the current folder | Fast on large libraries without a full index. |
| Folder counts are immediate children only | Recursive counts would walk entire libraries. |
| UI tests run on the JVM with Robolectric | No emulator/system image available in the build environment. |
| No gapless pre-loading to the receiver (`SetNextAVTransportURI`) | Not required by the brief; avoids unverified receiver behaviour. |
