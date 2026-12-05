# PurePlay — Lossless Music Player

*Pure sound. Simple control.* — by Balsoft

PurePlay is a minimal, Poweramp Classic–inspired Android music player that streams **original,
unmodified** local lossless files from an Android phone to a **Denon AVR-X1800H** over the local
network. The phone acts as a small HTTP media server; the receiver fetches the file and decodes
it natively. No transcoding, resampling, normalisation, DSP, Bluetooth or cloud.

![Main player and playlist side by side](docs/screenshots/player_and_playlist.png)

## Documentation

| Document | Contents |
|---|---|
| [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) | Packages, data flow, transports, decisions |
| [docs/UI_SPECIFICATION.md](docs/UI_SPECIFICATION.md) | Screens, gestures, colours, icons, accessibility |
| [docs/PERFORMANCE_REPORT.md](docs/PERFORMANCE_REPORT.md) | Performance audit, benchmarks and optimizations |
| [docs/HEOS_PROTOCOL.md](docs/HEOS_PROTOCOL.md) | HEOS CLI / DLNA / Denon control usage and limitations |
| [docs/SAFETY.md](docs/SAFETY.md) | ReceiverSafetyGuard rules and receiver-protection policy |
| [docs/TEST_PLAN.md](docs/TEST_PLAN.md) | Automated test inventory and the physical AVR checklist |
| [docs/IMPLEMENTATION_STATUS.md](docs/IMPLEMENTATION_STATUS.md) | Implemented vs tested vs simulated vs physically unverified |

## Requirements (macOS)

| Tool | Version used |
|---|---|
| macOS | 26 (Apple silicon tested) |
| JDK | 17 or 21 (Gradle toolchain compiles for JVM 17) |
| Android Studio | Any recent stable release with Android SDK Platform 36 |
| Android SDK | Platform 36, Build-Tools 35+ |
| Gradle | 8.13 via the included wrapper (`./gradlew`) |
| Device | Android 10 (API 29) or newer |

## Build

### Android Studio

1. **File ▸ Open…** and select this folder.
2. Let Gradle sync (Studio creates `local.properties` with your SDK path).
3. Select the **app** configuration and press **Run**.

### Command line

```bash
cd PurePlay
echo "sdk.dir=$HOME/Library/Android/sdk" > local.properties   # if not already present
export JAVA_HOME=$(/usr/libexec/java_home -v 21)              # or 17

./gradlew :app:assembleDebug          # app/build/outputs/apk/debug/app-debug.apk
./gradlew :app:testDebugUnitTest      # all automated tests (JVM + Robolectric)
./gradlew :app:lintDebug              # Android lint
./gradlew :app:assembleRelease        # minified release (unsigned unless keystore.properties exists)
```

### Release signing

Create `keystore.properties` in the project root (it is git-ignored):

```properties
storeFile=/absolute/path/to/pureplay.jks
storePassword=…
keyAlias=pureplay
keyPassword=…
```

Without it, `assembleRelease` produces `app-release-unsigned.apk`, which must be signed
(`apksigner`) before installation.

## Install

```bash
adb devices                                   # enable USB debugging on the phone first
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

## Configure

1. **Add music** — tap the folder icon (top-left) ▸ **Add music folder** and pick a folder on
   internal storage or an SD card. Android's folder picker grants PurePlay persistent read access to
   that folder only; no broad storage permission is requested.
2. **Select** folders (recursive) or individual files with the checkboxes, then **Add to playlist**
   or **Play now**.
3. **Connect the receiver** — phone and AVR on the same Wi-Fi/LAN. Tap the cast icon (top-right),
   wait for discovery or enter the AVR's IP address, and choose the receiver. Choosing it is the
   authorisation; PurePlay remembers the choice (receiver or This phone) and on later launches
   reconnects to the receiver — retrying if it is unavailable — *without* starting playback or
   touching volume. The header shows `Denon AVR-X1800H`, `Denon AVR-X1800H…` (connecting),
   `Denon AVR-X1800H — ✕` (unavailable, retrying) or `This Phone`.
4. **Receiver settings recommended before first use** (on the AVR, not in PurePlay):
   - **Network ▸ Network Control ▸ Always On** (keeps HEOS/control ports reachable).
   - **Setup ▸ Audio ▸ Volume ▸ Limit** set conservatively (e.g. 60 / −20 dB) for initial testing.
   - Start at low listening volume (around −60 dB). See [docs/SAFETY.md](docs/SAFETY.md).
5. Hardware **Volume Up/Down** controls the Denon master volume in 0.5 dB steps while connected,
   capped by PurePlay at **75 (−5 dB)** or the receiver's lower limit. A small overlay on the
   right of the artwork shows the receiver-confirmed volume for 2 s after each press. Disconnect (choose
   **This phone**) to restore normal phone volume behaviour.

## What PurePlay deliberately does not do

No volume slider, equaliser, DSP, transcoding, Bluetooth streaming, analytics, ads, login, cloud,
Firebase, FFmpeg, WebView, React Native or Flutter. It never powers on the receiver, changes its
setup (speakers, Audyssey, crossovers, limits), changes the sound mode without an explicit tap, or
increases volume automatically.

## Status

Built and tested in this environment (see [docs/IMPLEMENTATION_STATUS.md](docs/IMPLEMENTATION_STATUS.md)):
290 automated tests pass; debug APK 41.6 MB (unminified, debuggable); release APK 4.36 MB (R8).
**Nothing has been verified against a physical AVR-X1800H or on a physical Android device yet.**
