# PurePlay — Lossless Music Player
### By Balsoft 
## 1. Role and objective

Act as a senior Android architect, Kotlin engineer, network audio specialist and UI/UX engineer.

Design and develop a production-quality native Android application named **PurePlay**.

PurePlay is a minimal, Poweramp Classic-inspired music player designed primarily to stream local lossless audio files from an Android phone to a Denon AVR-X1800H receiver over a local network.

**Tagline:** Pure sound. Simple control.

The application's core principles are:

- Minimal and intuitive user experience.
- Original, unmodified lossless audio delivery.
- Native Android performance.
- Receiver and speaker safety.
- Offline-first architecture.
- No unnecessary dependencies or features.
- No reliance on the official HEOS application.

Do not merely generate sample code or an architectural proposal. Implement a complete, buildable Android Studio project incrementally, with automated tests and documentation.

## 2. Technology stack

Use the following technologies:

| Layer | Technology |
|---|---|
| Language | Kotlin |
| UI | Jetpack Compose |
| Design system | Material 3 with custom monochrome theme |
| Architecture | MVVM + pragmatic Clean Architecture |
| State management | StateFlow |
| Concurrency | Kotlin Coroutines |
| Dependency injection | Hilt |
| File access | Android Storage Access Framework |
| Music indexing | MediaStore where appropriate |
| Metadata | MediaMetadataRetriever and native format metadata parsing |
| Artwork | Coil |
| Database | Room |
| Preferences | Jetpack DataStore |
| Local playback | AndroidX Media3 / ExoPlayer |
| Remote playback | HEOS TCP API and DLNA/UPnP |
| Device discovery | SSDP |
| File delivery | Embedded HTTP server |
| Background execution | Android Foreground Service |
| Media controls | Android MediaSession |
| Build system | Gradle Kotlin DSL |
| Dependency management | Gradle Version Catalog |
| Testing | JUnit, MockK, Turbine, Compose UI Test |

Use stable, mutually compatible dependency versions. Verify compatibility before selecting versions.

Minimum Android version: Android 10 (API 29).

Target the latest stable Android SDK supported by the selected toolchain.

Prefer a single Gradle application module with clearly separated packages. Avoid premature modularization and unnecessary abstraction.

## 3. UI design system

The UI must be inspired by Poweramp Classic, particularly its compact, functional music playback experience. Do not copy proprietary assets or skins.

Use an original monochrome dark theme.

### Colour palette

- Main background: #101010
- Surface background: #242424
- Primary text: #FFFFFF
- Secondary text: #CCCCCC
- Disabled icons: #777777
- Divider: #333333
- Currently playing playlist item: #303030
- Active controls: #FFFFFF

Do not use blue, green, gradients, decorative shadows, excessive rounded cards or colourful Material You dynamic themes.

Use compact spacing, clean typography and simple monochrome icons.

Support Android system insets and edge-to-edge rendering.

## 4. Main player screen

The main player is the default application screen.

### Header

- Folder icon at the top-left.
- Connected receiver name toward the top-right.
- Cast/device selector icon at the top-right.
- Display connection state without introducing visual clutter.

### Album artwork

- Large square album artwork.
- Preserve the original artwork aspect ratio.
- Extract embedded album artwork from the current audio file.
- Provide a minimal monochrome placeholder when artwork is unavailable.
- Artwork must support directional swipe gestures.

### Track information

Below the artwork, display:

- Song title.
- Artist and album information.
- Audio format.
- Bit depth, when available.
- Sample rate, when available.

Example:

Pachai Nirame

Alaipayuthey · A. R. Rahman

FLAC · 16-bit / 44.1 kHz

Display actual source metadata rather than hardcoded or inferred audio quality values.

### Seek bar

- Thin white horizontal progress bar.
- Elapsed time on the left.
- Total duration on the right.
- Support seeking when the receiver and selected transport support it.
- Reflect actual receiver playback position.

### Playback controls

Arrange five controls horizontally:

Shuffle | Previous | Play/Pause | Next | Repeat

Play/pause button:

- Size: 64 × 64 dp.
- Icon size: 32 dp.
- Fully circular background.
- Background: #242424.
- Solid white play/pause icon.
- No border.
- No shadow.

Other controls should use simple monochrome icons.

### Explicit exclusions

Do not add:

- Volume slider.
- Bottom navigation.
- Playlist preview.
- Playlist indicator or handle.
- Dedicated home screen.
- Equalizer.
- DSP controls.
- Floating action buttons.
- Unnecessary menus.

## 5. Album artwork gestures

Implement directional gestures:

| Gesture | Action |
|---|---|
| Swipe up on artwork | Reveal active playlist |
| Swipe down on playlist | Restore album artwork |
| Swipe left on artwork | Next track |
| Swipe right on artwork | Previous track |

Use appropriate gesture thresholds to prevent accidental track changes.

The playlist must replace only the album artwork region.

The header, track information, seek bar and playback controls must remain stationary.

Handle playlist scrolling and swipe-down dismissal without gesture conflicts. Dismiss the playlist when a downward gesture occurs at the top of its scrollable content.

Provide accessible alternatives for gesture-only interactions without adding permanent visual clutter.

## 6. Folder browser

Clicking the top-left folder icon opens a full-screen folder browser.

Requirements:

- Browse user-authorized music directories.
- Support internal storage and external SD cards where accessible.
- Display folder hierarchy.
- Show a small folder icon before each directory.
- Show a small music-note icon before each audio file.
- Display folder and song counts where available.
- Provide search within the browser.
- Support selecting individual folders and multiple folders.
- Support selecting individual audio files.
- Remember the last browsed location.
- Use Android Storage Access Framework with persistable URI permissions.
- Avoid unnecessary broad storage permissions.

Tapping a folder name navigates into that folder.

Selecting a folder includes all supported audio files recursively, including files in nested subfolders.

Provide two actions when folders or files are selected:

- Add to playlist: Append selected content to the active playlist.
- Play now: Replace the active playlist and begin playback.

Prevent duplicate entries when both a parent folder and its child folder are selected.

Handle large music libraries without blocking the UI thread.

## 7. Playlist management

Use a persistent active playback queue rather than requiring named playlists.

The playlist must:

- Preserve the original folder hierarchy.
- Preserve natural alphanumeric folder and filename ordering.
- Use deterministic depth-first directory traversal.
- Never globally sort tracks by title.
- Display compact folder headers.
- Display small folder icons before directory names.
- Display small music-note icons before track names.
- Preserve nested directory indentation.
- Highlight the currently playing track.
- Display a small playback indicator beside the current track.
- Automatically scroll to the current track when opened.
- Allow tapping any track to begin playback.
- Support removing individual tracks.
- Persist the queue across application restarts.
- Restore the last played track and position without automatically starting playback.

Example folder structure:

```text
Music/
└── A.R. Rahman/
    ├── 1992 - Roja/
    │   ├── 01 Chinna Chinna Aasai.flac
    │   ├── 02 Kadhal Rojave.flac
    │   └── 03 Pudhu Vellai Mazhai.flac
    ├── 1995 - Bombay/
    │   ├── 01 Kannalane.flac
    │   ├── 02 Uyire Uyire.flac
    │   └── 03 Andha Arabic Kadaloram.flac
    └── 2000 - Alaipayuthey/
        ├── 01 Pachai Nirame.flac
        ├── 02 Snehithane.flac
        └── 03 Yaro Yarodi.flac
```

Selecting the A.R. Rahman folder should load all nine example tracks in the original hierarchical sequence.

Use these Tamil A. R. Rahman songs for UI previews and test fixtures. Do not bundle copyrighted audio recordings or album artwork without permission.

## 8. Shuffle engine

Implement four shuffle modes.

Each tap on the shuffle button cycles through the following sequence:

1. SHUFFLE_ALL_SONGS
2. SHUFFLE_FOLDERS
3. SHUFFLE_SONGS_WITHIN_FOLDERS
4. SHUFFLE_OFF

### Mode 1: Shuffle all songs

Randomize all songs across the entire active playlist, irrespective of folder.

Icon: Standard shuffle arrows.

### Mode 2: Shuffle folders

Randomize folder order while preserving the original song order within each folder.

Icon: Folder with shuffle arrows.

### Mode 3: Shuffle songs within folders

Preserve the original folder order while randomizing songs within each folder.

Icon: Distinct custom vector combining music-note and shuffle symbols.

### Mode 4: Shuffle off

Preserve both folder order and song order.

Icon: Standard shuffle arrows in grey.

Do not strike out the disabled shuffle icon.

### Shuffle behaviour

- Enabled icons are white.
- Disabled icon is grey.
- Use visually distinguishable custom vector icons.
- Show a brief toast when the mode changes.
- Persist the selected mode.
- Do not interrupt the currently playing song when changing modes.
- Avoid repeating tracks until the shuffled sequence is exhausted.
- Maintain playback history for previous-track navigation.
- Keep the visible playlist hierarchy unchanged regardless of shuffle mode.
- Use a separate internal playback sequence.
- Define and test how direct track selection, queue modification and repeat interact with shuffle.

Implement deterministic, seeded randomness for automated tests.

## 9. Repeat modes

Cycle through:

- Repeat off.
- Repeat all.
- Repeat one.

Use grey for disabled and white for enabled.

Use a repeat-one icon for single-track repeat.

Do not use strike-through icons.

Persist the selected repeat mode.

## 10. Receiver discovery and connection

The top-right cast icon opens a minimal device selector dialog.

Support:

- Automatic HEOS and UPnP device discovery.
- SSDP discovery.
- Denon AVR-X1800H identification.
- Manual IP address entry.
- Refresh discovered devices.
- Connection status.
- Remember the last connected receiver.
- Automatic reconnection to the previously authorized receiver.
- Local phone playback as an alternative output.

Automatic reconnection must never automatically start playback, power on the receiver or increase volume.

Do not send control commands to arbitrary discovered devices without user authorization.

Verify receiver identity before enabling playback and volume controls.

## 11. Lossless streaming architecture

This is a critical requirement.

The Android application must act as a local HTTP media server and remote playback controller when playing through Denon.

Signal path:

Original audio file → Embedded HTTP server → Local network → Denon AVR-X1800H → Native receiver decoding → DAC → Amplification.

### Mandatory requirements

- Serve the original audio file bytes.
- No transcoding.
- No resampling.
- No bit-depth conversion.
- No normalization.
- No replay gain processing.
- No software equalizer.
- No Android audio mixer involvement during remote playback.
- No Bluetooth audio transport for lossless remote playback.
- No temporary re-encoded audio files.

Support receiver-compatible formats including:

- FLAC.
- WAV.
- ALAC.
- DSD, where supported by the receiver and selected network transport.

Target native FLAC playback up to 24-bit / 192 kHz.

Do not assume every receiver-supported format is available through every network protocol. Verify format and transport compatibility.

Do not silently transcode unsupported formats. Display a clear error instead.

Local phone playback is a separate mode and must not be advertised as bit-perfect unless verified.

### Embedded HTTP server

Implement a lightweight local HTTP server that supports:

- Streaming directly from authorized content URIs.
- HTTP GET and HEAD.
- Byte-range requests.
- HTTP 206 Partial Content.
- Correct Content-Length.
- Correct Content-Type.
- Correct Content-Range.
- HTTP 416 for invalid ranges.
- Large audio files.
- Concurrent requests with sensible resource limits.
- Seeking.
- Cancellation and connection cleanup.
- Receiver-accessible local network URLs.
- No unnecessary full-file buffering.
- Opaque, unguessable media URLs.
- Prevention of directory traversal and unauthorized file access.

Restrict the server to authorized media and the local network. Do not expose arbitrary phone files.

Start and stop the HTTP server according to playback lifecycle requirements.

Verify original-file delivery using SHA-256 comparisons and byte-range tests.

## 12. HEOS and DLNA integration

Use documented HEOS TCP commands over port 1255 and supported DLNA/UPnP AVTransport services.

Implement separate transport adapters behind a common playback interface.

Required capabilities:

- Discover players.
- Identify receiver.
- Play an authorized media URL.
- Pause.
- Resume.
- Stop.
- Seek where supported.
- Read playback state.
- Read playback position.
- Read volume.
- Adjust volume safely.
- Subscribe to supported playback events.
- Detect track completion.
- Advance to the next queued track.

Use official HEOS CLI documentation and Denon documentation as the source of truth.

Verify command syntax, parameter ranges, response formats and event semantics.

Do not invent HEOS commands.

Do not assume HEOS URL playback supports every required transport capability.

Select the most appropriate transport based on verified capabilities. Avoid sending competing playback commands through HEOS and DLNA simultaneously.

Maintain a single authoritative playback state.

Implement robust TCP framing, parsing, timeouts, serialized command handling and reconnection logic.

## 13. Physical volume buttons

Do not display a volume slider in the application.

When connected to Denon:

- Phone Volume Up controls Denon master volume.
- Phone Volume Down controls Denon master volume.
- Use Android MediaSession remote volume handling where supported.
- Use small, controlled volume adjustments.
- Prefer 0.5 dB increments where supported by the documented protocol.
- If the protocol does not support 0.5 dB, use the smallest verified supported increment.
- Rate-limit repeated hardware button events.
- Avoid sending commands based on stale receiver volume state.

When disconnected or playing locally, restore normal Android volume behaviour.

Validate physical volume control while the app is foregrounded, backgrounded and the device is locked.

Do not claim background or lock-screen support until tested on a physical Android device.

## 14. Receiver safety — mandatory

Receiver and speaker protection is a non-negotiable requirement.

Target hardware:

- Denon AVR-X1800H.
- Custom-built 8-ohm front speakers.
- Separately amplified JBL subwoofer.

Implement a dedicated ReceiverSafetyGuard.

All receiver control commands must pass through this guard. No UI component or playback controller may bypass it.

### Volume safety

- Hard application upper limit: 75 on the Denon absolute volume scale, equivalent to −5 dB.
- Respect any lower receiver-configured volume limit.
- Never modify the receiver's configured maximum volume.
- Never automatically increase volume.
- Never restore a previous volume automatically.
- Never increase volume on connection or reconnection.
- Never change volume during track transitions.
- Never increase volume when current receiver volume is unknown or stale.
- If current volume is already at or above 75, allow only volume reduction.
- Prevent sudden volume jumps.
- Serialize volume operations.
- Account for concurrent external volume changes.
- Verify protocol-specific volume scale conversion.
- Use rate limiting and bounded command queues.

Treat 75 as an application command ceiling, not a guaranteed safe listening level or a hardware protection guarantee.

The application cannot prevent external devices or the physical Denon remote from changing receiver volume.

### Command safety

- Allowlist documented commands.
- Validate all command parameters.
- Reject malformed commands.
- Reject unsupported operations.
- Verify receiver identity.
- Apply command timeouts.
- Limit retries.
- Use exponential backoff.
- Discard pending commands after disconnection.
- Never replay stale volume commands after reconnection.
- Avoid command flooding.
- Fail closed when receiver state is uncertain.

### Protected receiver configuration

The application must never automatically modify:

- Firmware.
- Factory settings.
- Speaker impedance.
- Amplifier assignment.
- Speaker configuration.
- Crossover frequencies.
- Audyssey calibration.
- Channel gains.
- Subwoofer levels.
- Sound modes.
- Bass management.
- Receiver volume limit settings.

Do not implement firmware update, factory reset or undocumented service commands.

Do not automatically power on the receiver.

Initial physical testing must use low listening volume, preferably around −60 dB, with a conservative receiver-configured limit.

## 15. Audio information dialog

Tapping the audio format information opens a minimal dialog displaying:

- Filename.
- Audio format.
- Bit depth.
- Sample rate.
- Bitrate.
- Channels.
- Duration.
- File size.
- Selected playback transport.
- Source audio resolution.
- Receiver-reported input resolution, when available.
- Whether transcoding is performed.

Show unknown or unavailable values explicitly.

Distinguish verified source metadata from receiver-reported metadata.

Do not claim bit-perfect receiver processing merely because the source file is delivered unchanged.

Receiver-side Audyssey, bass management and other DSP may modify decoded audio.

## 16. Background playback and lifecycle

Implement:

- Appropriate foreground service.
- MediaSession integration.
- Android media notification.
- Lock-screen playback controls.
- Playback continuity while the screen is off.
- Proper lifecycle management.
- Network disconnection handling.
- Graceful resource cleanup.
- Persistent queue and playback position.
- Android process-death recovery.

Follow current Android foreground service, notification, local network access and permission requirements.

Do not silently resume playback after process death, app restart or receiver reconnection.

Avoid unnecessary battery consumption, polling and permanent wake locks.

## 17. Application architecture

Use the following package structure as a starting point:

```text
app/
└── src/main/java/com/pureplay/player/
    ├── ui/
    │   ├── player/
    │   ├── playlist/
    │   ├── folders/
    │   ├── devices/
    │   ├── components/
    │   └── theme/
    ├── domain/
    │   ├── model/
    │   ├── playback/
    │   ├── playlist/
    │   ├── shuffle/
    │   └── safety/
    ├── data/
    │   ├── database/
    │   ├── preferences/
    │   ├── repository/
    │   ├── filesystem/
    │   └── metadata/
    ├── network/
    │   ├── heos/
    │   ├── dlna/
    │   ├── ssdp/
    │   └── http/
    ├── service/
    └── di/
```

Apply:

- Unidirectional data flow.
- Immutable UI state.
- Lifecycle-aware state collection.
- Structured concurrency.
- Separation of UI and domain logic.
- Interface-based transport adapters.
- Single source of truth for playback state.
- Testable safety policies.
- Dependency inversion where beneficial.
- Minimal, maintainable abstractions.

## 18. Testing requirements

Implement comprehensive automated tests.

### Unit tests

- Recursive folder traversal.
- Natural filename sorting.
- Duplicate prevention.
- Playlist persistence.
- All four shuffle modes.
- All three repeat modes.
- Playback history.
- Metadata extraction.
- HEOS command serialization.
- HEOS response parsing.
- DLNA response parsing.
- Receiver identification.
- Volume scale conversion.
- Volume ceiling enforcement.
- Stale volume state rejection.
- Command rate limiting.
- Command allowlist validation.

### HTTP integration tests

- Original-file SHA-256 comparison.
- Full-file requests.
- Byte-range requests.
- HEAD requests.
- Invalid ranges.
- Large files.
- Concurrent requests.
- Unauthorized requests.
- Path traversal prevention.
- Connection interruption.

### Mock receiver tests

Build a simulated HEOS/DLNA receiver for testing without physical hardware.

Simulate:

- Successful playback.
- Pause and resume.
- Track completion.
- Volume changes.
- Receiver-enforced volume limits.
- Malformed responses.
- Delayed responses.
- Network timeouts.
- Disconnection.
- Reconnection.
- External volume changes.
- Rapid physical volume button events.
- Unsupported commands.
- Unsupported audio formats.

### UI tests

- Main player.
- Artwork gestures.
- Playlist visibility.
- Folder navigation.
- Recursive folder selection.
- Shuffle cycling.
- Repeat cycling.
- Play/pause interaction.
- Receiver selection.
- Error states.
- Accessibility.

### Physical receiver acceptance tests

Provide a manual testing checklist for Denon AVR-X1800H.

Physical receiver tests must not be reported as passed unless actually performed.

Do not connect to or control a real receiver automatically during development or automated tests.

## 19. Performance and privacy

- Target release APK size below 15 MB where practical.
- Measure actual APK size rather than claiming a guaranteed target.
- Fast startup.
- Efficient lazy playlist rendering.
- Efficient scanning of large music collections.
- Background metadata extraction.
- Artwork caching.
- No unnecessary network polling.
- No advertisements.
- No analytics.
- No Firebase.
- No cloud backend.
- No login.
- No tracking.
- No external transmission of local music metadata.
- No FFmpeg.
- No WebView.
- No React Native.
- No Flutter.

The application must function on a local network without internet access.

## 20. Development execution plan

Implement incrementally in the following phases:

Phase 1 — Project initialization, architecture, dependency configuration and build verification.

Phase 2 — Monochrome theme, main player UI, playlist UI, folder browser and Compose previews.

Phase 3 — File access, recursive scanning, metadata extraction and persistent playlist.

Phase 4 — Shuffle engine, repeat engine and playback state management.

Phase 5 — Embedded HTTP server and byte-for-byte lossless delivery tests.

Phase 6 — HEOS/DLNA protocol adapters, discovery and simulated receiver.

Phase 7 — ReceiverSafetyGuard and physical volume control.

Phase 8 — Foreground service, MediaSession and lifecycle handling.

Phase 9 — Integration tests, UI tests, accessibility and performance optimization.

Phase 10 — Build verification, release APK preparation and documentation.

After every phase:

- Build the project.
- Run relevant automated tests.
- Resolve compilation errors.
- Review architectural consistency.
- Check for regressions.
- Document completed functionality and remaining limitations.

Do not proceed with unsafe or unverified receiver commands.

## 21. Deliverables

Produce:

- Complete Android Studio project.
- Gradle wrapper and build configuration.
- Production Kotlin source code.
- Jetpack Compose UI.
- Original vector icons.
- Mock HEOS/DLNA receiver.
- Automated tests.
- Debug APK if the environment supports building it.
- Release build configuration.
- README.md.
- ARCHITECTURE.md.
- UI_SPECIFICATION.md.
- HEOS_PROTOCOL.md.
- SAFETY.md.
- TEST_PLAN.md.
- IMPLEMENTATION_STATUS.md.

The README must explain how to build, install and configure PurePlay on macOS using Android Studio or Gradle.

For every UI design iteration, show the main player and playlist view side by side using Compose previews or screenshots.

Clearly distinguish implemented, tested, simulated and physically unverified functionality.

## 22. Instructions for execution

Before implementing:

1. Inspect the current development environment and project directory.
2. Check available JDK, Android SDK, Gradle and build tools.
3. Verify official HEOS and Denon protocol documentation.
4. Identify protocol limitations and architectural risks.
5. Create a concise implementation plan.
6. Begin implementation immediately after planning.

Do not stop after producing a plan.

Do not introduce unnecessary features or change the agreed UI without justification.

Make reasonable implementation decisions where details are unspecified, and document those decisions.

Never fabricate test results, build success, hardware compatibility or lossless verification.

If physical hardware or build tools are unavailable, continue with the supported portions and document the blockers.

Prioritize correctness, minimalism, lossless delivery, receiver safety and maintainability.

Begin developing PurePlay now.