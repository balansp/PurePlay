# PurePlay — Performance Audit and Optimization Report

Audit date: 2026-12-05 · Baseline commit `7a88ff5` · Scope: whole app (streaming, receiver
communication, Compose UI, File Explorer, playlist/shuffle, artwork/metadata, coroutines,
persistence, background execution, dependencies).

**What was measured and how.** All numbers below were measured in this session on the development
Mac (JVM unit tests and Robolectric), not on a phone. Absolute values are indicative; the
before/after comparison on the same machine is what matters. Nothing here was measured on the
Samsung S24 or the AVR-X1800H (see *Physical-device verification*). The PurePlay app was **not**
launched on the phone for this audit, because start-up auto-connects to the preferred receiver.

Benchmarks: `app/src/test/java/com/pureplay/player/perf/PerformanceBenchmarkTest.kt` (median of 5–7
runs after warm-up), plus measuring tests in `PlayerScreenTest` (recomposition count) and
`QueuePersistenceTest` (Room). Results are written to `app/build/perf/results.txt`.

## Summary

The codebase had no CPU hot spots at library scale: every playlist/shuffle/controller operation on
10,000 tracks takes ≤ 4.4 ms, and the embedded HTTP server streams at ≈ 340 MiB/s over loopback
(≈ 100× what a 24-bit/192 kHz FLAC needs) with bounded 64 KiB buffering. The real
inefficiencies were in **UI work per position tick**, **whole-table database rewrites**, **repeated
SAF listings when navigating back**, one **state race in DLNA polling** and minor resource/dead-code
items. These were fixed; several suspected items were investigated and deliberately left unchanged
(justified below).

## Findings and changes

| # | Severity | Issue | Root cause | Location | Change | Measured effect |
|---|---|---|---|---|---|---|
| 1 | High | Whole main player recomposed 2×/s (local) or 1×/s (receiver) during playback: artwork (Coil request node), header, track info, controls | `PlayerScreen` passed the full `PlayerUiState` (incl. `positionMs`) to every child; `MainActivity` also built a new `PlayerActions` on each recomposition | `ui/player/PlayerScreen.kt:123`, `MainActivity.kt:200` | Children other than the seek bar get a position-free state instance that only changes when other fields change; player actions are `remember`ed | Artwork recompositions per 30 ticks: **30 → 0** (`PlayerScreenTest.positionTicksDoNotRecomposeArtworkOrTrackInfo`) |
| 2 | Medium | Removing one track from a 10,000-track queue rewrote all 10,000 Room rows; appends too | `QueueRepository.save` always did `DELETE` + full insert | `data/repository/QueueRepository.kt:32` | Incremental: single removal → `DELETE WHERE trackId`, append → insert only new rows (positions stay increasing; gaps allowed); anything else → full rewrite | 10k queue: remove one **≈ 32 → 3.1 ms**, append 3 **≈ 32 → 8.8 ms** (Robolectric SQLite) |
| 3 | Medium | Going back to a folder showed a spinner and re-queried SAF before anything appeared | No listing cache in the browser | `ui/folders/FolderBrowserViewModel.kt:73` | LRU cache (64 folders): revisits render immediately, then revalidate in the background and update only if names/URIs changed | Revisited folder rendered with the storage listing blocked (`revisitedFolderRendersFromCacheWhileTheStorageListingRevalidates`). SAF latency itself requires a device |
| 4 | Medium | DLNA poll result could flip a just-paused track back to "playing" (UI briefly wrong; post-call auto-resume skipped as "already playing") | A `GetTransportInfo` in flight when the user/handler paused was still emitted | `network/RemoteTransport.kt:56,183` | Poll generation counter: results from polls started before polling stopped are dropped | Found via an intermittent `MockReceiverTest` failure under full-suite load; 3 consecutive full runs green afterwards. Not deterministically reproducible in the mock (mutex hand-off timing) |
| 5 | Low | Folder-count cache unbounded for the process lifetime | `HashMap` | `data/repository/LibraryRepository.kt:48` | `LruCache` (2,000 folders) | Bounded memory |
| 6 | Low | `MediaHttpServer.unregister` left the prefix-map entry behind and stripped prefixes incorrectly | Copy/paste | `network/http/MediaHttpServer.kt:85` | Removes both entries using the right prefix | Correctness/leak |
| 7 | Low | Unused dependency `androidx.lifecycle:lifecycle-process` | No references | `app/build.gradle.kts` | Removed (still present transitively where libraries need it) | Release APK unchanged (R8 already stripped it) |

## Investigated and intentionally not changed

| Area | Finding | Decision |
|---|---|---|
| Streaming pipeline (`MediaHttpServer.copy`, `ContentUriMediaSource`) | Incremental: file descriptor seeked to the range start, one 64 KiB buffer per connection, `BufferedOutputStream` writes larger chunks straight through; no whole-file reads; fd and pfd closed in `finally`. GET/HEAD/206/416 and headers verified by existing tests | Already efficient: 64 MiB in ≈ 189 ms (≈ 339 MiB/s) with SHA-256 match; random range request ≈ 0.3 ms to first 64 KiB. No buffer change without device evidence |
| DLNA polling (`RemoteTransport.kt:180`) | 2 SOAP requests/s while playing over DLNA (position + transport state); none while paused; HEOS is event-driven | Needed for completion detection and receiver-confirmed state; already bounded and stopped when not playing |
| Position checkpointing | DataStore write at most every 5 s and on track change/stop (`PlaybackController.kt:570`) | Already sensible |
| `PlaybackService` `runBlocking` on main thread (`PlaybackService.kt:50,56`) | One small DataStore write in `onTaskRemoved`/`onDestroy` | Kept: the process may die right after; the write must complete |
| `ShuffleEngine.folderNavigation` per controller op | 0.17 ms on 10k | Not worth caching |
| `Track.folderKey` recomputed (`Track.kt:55`) | Few ms total even for `playNow(10k)` | Not worth an extra field per track |
| Artwork | Coil memory cache keyed per track URI, decoded at layout size; Denon artwork extracted lazily once per published track and scaled to ≤ 500 px with power-of-two subsampling | Already bounded/asynchronous |
| Background | Wi-Fi/wake lock only while receiver playback is active; reconnection single-flight with bounded backoff and no polling offline; call/VoIP listeners registered once per process | No change |
| Release build | R8 + resource shrinking already enabled | No change |

## Benchmarks (before → after, same Mac)

| Metric | Before (`7a88ff5`) | After |
|---|---|---|
| `room.queue_full_rewrite.10000` (reorder/replace; unchanged path) | — | 32.6 ms |
| `room.queue_remove_one.10000` | 32.6 ms (old path = full rewrite) | 3.1 ms |
| `room.queue_append_3.10000` | 32.6 ms (old path = full rewrite) | 8.8 ms |
| `playlist.build.100` | 0.065 ms | 0.103 ms |
| `playlist.withStatus.100` | 0.050 ms | 0.096 ms |
| `playlist.build.1000` | 0.380 ms | 0.549 ms |
| `playlist.withStatus.1000` | 0.352 ms | 0.497 ms |
| `playlist.build.10000` | 0.958 ms | 1.075 ms |
| `playlist.withStatus.10000` | 1.210 ms | 0.945 ms |
| `http.full_64MiB` | 189.234 ms (338 MiB/s), sha256 match | 188.630 ms (339 MiB/s), sha256 match |
| `http.range_seek_first_64KiB` | 0.454 ms | 0.285 ms |
| `shuffle.reset.10000.SHUFFLE_ALL_SONGS` | 1.769 ms | 0.487 ms |
| `shuffle.reset.10000.SHUFFLE_FOLDERS` | 1.491 ms | 2.111 ms |
| `shuffle.reset.10000.SHUFFLE_SONGS_WITHIN_FOLDERS` | 0.811 ms | 1.337 ms |
| `shuffle.reset.10000.SHUFFLE_OFF` | 0.713 ms | 0.215 ms |
| `shuffle.folderNavigation.10000` | 0.178 ms | 0.165 ms |
| `shuffle.peekNext.10000` | 0.000 ms | 0.000 ms |
| `shuffle.select.10000` | 0.594 ms | 0.561 ms |
| `controller.playNow.10000` | 4.377 ms | 2.755 ms |
| `controller.next.10000` | 0.154 ms | 0.136 ms |
| `controller.completed_advance.10000` | 0.152 ms | 0.158 ms |
| `controller.position_event.10000` | 0.003 ms | 0.003 ms |
| `folder.sortChildren.1000` | 2.015 ms | 1.907 ms |
| `compose.artwork_recompositions_per_30_ticks` | 30 | 0 |

Small differences in the unchanged CPU benchmarks (playlist, shuffle, controller, sorting) are
run-to-run noise; none of that code was changed except where noted.

APK size: release (R8, unsigned) **4,428,845 → 4,428,845 bytes**; debug 41.9 → 42.4 MB
(unminified debug build; not shipped).

## Audio integrity

* `PerformanceBenchmarkTest.httpStreamingThroughputIntegrityAndSeekLatency`: 64 MiB file served by
  the production server path; SHA-256 of received bytes equals the source.
* Existing `MockReceiverTest` cases: the simulated renderer downloads the published URL and its
  SHA-256 equals the original file for FLAC, WAV and ALAC (DLNA and HEOS); range/seek tests pass.
* No change was made to MIME negotiation, transport choice, file access or the bytes served. No
  transcoding, resampling or DSP exists in the app.

## Regression results

`./gradlew :app:testDebugUnitTest`: **290 tests, 0 failures** (two consecutive full `--rerun-tasks`
runs), `:app:lintDebug` clean, `assembleDebug` and `assembleRelease` successful. Covered: player,
File Explorer (breadcrumbs, scroll restoration, highlighting, select all, Play all / Shuffle & play,
recursive selection), Active Playlist (checkmarks, Next), shuffle/repeat modes, seek, artwork URL
delivery, volume overlay and guard, sound mode, discovery/reconnection/preferred device, cellular
and VoIP interruptions, local playback, ReceiverSafetyGuard (ceiling 75, receiver limit,
allowlists).

## Receiver safety

No guard check, allowlist, rate limit, acknowledgement or serialization was removed or relaxed.
The polling change only drops stale query results; it sends no additional commands.

## Remaining risks and limitations

* Folder-listing cache may show a just-renamed/deleted entry for the instant before revalidation
  replaces it (no stale data persists).
* The DLNA stale-poll fix is reasoned and stress-tested, not reproduced deterministically.
* Host-JVM numbers do not represent phone CPU, SAF latency or Wi-Fi throughput.

## Physical-device verification required (not performed)

Cold/warm start time, frame timing/jank, CPU and memory during playback, memory with large
playlists, SAF folder loading and recursive scan time on real storage, artwork load time, HTTP
throughput over Wi-Fi to the AVR-X1800H, seek response and track-transition latency on the
receiver, receiver command frequency, background battery drain. Suggested tools: Android Studio
Profiler / Perfetto (`adb shell perfetto`), `adb shell am start -W` for start-up,
`adb shell dumpsys gfxinfo com.pureplay.player` for jank, `adb shell dumpsys meminfo
com.pureplay.player` for memory, and Macrobenchmark for repeatable start-up/scroll measurements.
