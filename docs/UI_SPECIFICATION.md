# PurePlay UI Specification

Original monochrome dark UI inspired by Poweramp Classic's compact playback layout. No proprietary
assets or skins are used; all icons are original vectors in `ui/theme/PureIcons.kt`.

![Player and playlist](screenshots/player_and_playlist.png)

*Rendered from `PlayerAndPlaylistSideBySide` by `ScreenshotTest` (Robolectric native graphics).
The artwork shows the placeholder because no copyrighted artwork is bundled.*

## Colour palette

| Token | Hex | Use |
|---|---|---|
| Background | `#101010` | Screen background |
| Surface | `#242424` | Play/pause circle, folder header bars, dialogs, artwork placeholder |
| Text primary | `#FFFFFF` | Titles, track names |
| Text secondary | `#CCCCCC` | Artist/album, quality line, times, receiver name |
| Disabled | `#777777` | Shuffle/repeat off, disabled controls |
| Divider | `#333333` | Seek-bar track, dividers |
| Now playing | `#303030` | Current playlist row, selected rows |
| Active | `#FFFFFF` | Enabled controls, progress |

No blue/green, gradients, decorative shadows, dynamic colour or heavy rounded cards. Artwork and
rows use at most 6 dp corners.

## Main player (default screen)

Top to bottom, edge-to-edge with system-inset padding (`safeDrawingPadding`):

1. **Header (48 dp)** — stacked-folder icon (left, opens folder browser) and, next to it, a
   list-music icon (24 dp, 48 dp touch target, white, transparent) that opens the Active Playlist; receiver name in
   secondary text and cast icon (right, opens device selector). Cast icon is white when connected,
   grey otherwise. Output status: `Denon AVR-X1800H` (connected), `Denon AVR-X1800H…`
   (connecting/reconnecting), `Denon AVR-X1800H — ✕` in `#777777` (preferred but unavailable),
   `This Phone` (phone preferred).
   **Vertical structure (three sections):** fixed header · flexible artwork region · bottom-anchored
   group (track info, seek bar, controls) ending 24 dp above the navigation inset (insets applied
   once via `safeDrawingPadding`). The artwork region takes all remaining height (8 dp below the
   header); the largest square that fits is centred in it with weighted spacers. On short screens
   the spacers shrink first, then the artwork. Inside the group: 24 dp region → title, 4 dp between
   title / album / quality, 24 dp quality → visible seek track.
2. **Artwork region** — square artwork anchored under the header,
   `ContentScale.Fit` (original aspect ratio preserved), embedded art via Coil, monochrome note
   placeholder otherwise. Artwork is always shown; the playlist is a separate screen.
3. **Track info** — title (22 sp semibold), "Album · Artist" (16 sp secondary), quality line
   (14 sp secondary, e.g. `FLAC · 16-bit / 44.1 kHz`, `DSD64 · 2.8224 MHz`). Only values read from
   the file are shown. Tapping the quality line opens the audio-information dialog.
   **Folder navigation:** Previous Folder and Next Folder buttons flank the track information
   (`Previous Folder | track info | Next Folder`). Original outlined-folder icons with a left/right
   arrow, 28 dp in a 48 × 48 dp touch target, transparent, no border/label; white when available,
   `#777777` when disabled. The text column sits between them, so long titles ellipsize instead of
   overlapping. Content descriptions "Previous folder" / "Next folder".
   **Sound mode** (receiver only): second header row, 2 dp below the top row, right-aligned so the
   chevron lines up with the cast icon's right edge — 14 dp waveform icon, mode name 12 sp
   `#AAAAAA`, 12 dp down chevron, transparent. Takes 20 dp of layout; its 48 dp touch target
   extends downward only (header drawn above the artwork), never over the cast icon.
   Shows only the receiver-confirmed mode (unknown reports verbatim, "Sound mode —" until known)
   and is hidden during local playback or without a Denon control channel. Disabled (`#777777`)
   while unknown or while a change is pending.
   Tapping opens the **sound mode selector**: compact dialog, `#242424`, title "Sound mode", one
   48 dp row per mode (white text, `#777777` when not selectable, `#303030` background and white
   checkmark on the active mode). It closes when the receiver confirms the selection; a refusal or
   timeout is shown as one line of `#CCCCCC` text and the dialog stays open.
4. **Seek bar** — 4 dp white progress on `#333333`, elapsed time left, duration right. 48 dp
   touch target (only 24 dp of layout space, so nothing moved). Tap or drag anywhere; a 7 dp white
   thumb and the elapsed time follow the finger; exactly one seek is sent on release. The chosen
   position is held until the player/receiver reports it (stale reports cannot pull it back);
   on failure the confirmed position returns. When the transport cannot seek (HEOS Play URL) or the
   length is unknown, touching the bar shows a short message instead of silently doing nothing.
5. **Controls** — Shuffle · Previous · **Play/Pause** · Next · Repeat. Play/pause: 64×64 dp circle,
   `#242424`, solid white 32 dp icon, no border/shadow.

Explicitly absent: volume slider (only the transient, read-only receiver volume overlay described
below), bottom navigation, playlist preview/handle, home screen, EQ/DSP, FABs, overflow menus.

## Gestures (artwork region)

| Gesture | Action | Threshold |
|---|---|---|
| Swipe left on artwork | Next track | ≥ 72 dp horizontal, ≥ 1.5× vertical |
| Swipe right on artwork | Previous track | same |

Vertical, diagonal or short drags do nothing (tested). The former swipe-up (show playlist) and
pull-down (hide playlist) gestures were removed.

**Accessible alternatives:** the artwork exposes custom accessibility actions *Next track* and
*Previous track*; each playlist track exposes *Remove from playlist*. The seek bar supports
`SetProgress`.

## Active Playlist (full screen)

![Player and shuffled playlist](screenshots/active_playlist_shuffled.png)

* Opened from the main player's playlist icon (no gesture). Back arrow / system back / tapping the
  mini-player's track info return to the player without interrupting playback. Opening or closing
  it sends no receiver command.
* Header: back arrow, "Playlist"; summary below, e.g. `9 songs · 6 played · 3 remaining`
  (remaining includes the current track until it completes).
* Hierarchical, natural order, never sorted by title or by shuffle order. Folder header rows:
  `#242424` bar, small folder icon, name, nested levels indent 14 dp; the common prefix shared by all
  tracks (e.g. `Music/A.R. Rahman`) is hidden. No artwork thumbnails.
* Song status:
  * **Played** (confirmed completion in this cycle) — `#777777` text and note icon, small grey check
    at the right; never struck through.
  * **Current** — `#303030` background, white medium-weight title; waveform at the right while
    playing, pause indicator when paused.
  * **Next** — the engine's actual next track (honours shuffle, repeat, manual/folder navigation);
    small "Next" label. Omitted when nothing follows; under Repeat One the current track is the
    target, so no separate label is shown.
  * **Upcoming** — white, no indicator. Rows above the current one are not assumed to be played.
* Completed folder: small grey check beside the name when every track below it (including
  subfolders) completed in the current cycle.
* Opens scrolled to the current song. Tap plays immediately and stays on the screen; long-press ▸
  one-item menu *Remove from playlist* (removes the queue entry only, never the file).
* Mini-player fixed at the bottom: `#181818`, 1 dp `#333333` top divider, title (white), album
  (`#AAAAAA`), play/pause and next buttons; no artwork, slider or other navigation. The list scrolls
  independently above it. The receiver volume overlay also appears here (right edge of the list,
  vertically centred, 8 dp inset).

## Shuffle and repeat icons

| Mode | Icon | Tint |
|---|---|---|
| SHUFFLE_ALL_SONGS | Crossing arrows | White |
| SHUFFLE_FOLDERS | Folder outline with arrows inside | White |
| SHUFFLE_SONGS_WITHIN_FOLDERS | Music note + crossing arrows | White |
| SHUFFLE_OFF | Crossing arrows | Grey (`#777777`), no strike-through |
| Repeat off / all / one | Loop arrows / loop arrows / loop arrows with "1" | Grey / White / White |

Each change shows a short toast with the mode name and is persisted.

## Folder browser (full screen)

* Top bar: back (up one level / close), current folder name, search toggle (filters current folder).
* Breadcrumb under the bar when nested: every parent segment is clickable (grey #CCCCCC), the current
  folder is white, small chevron separators, horizontally scrollable (auto-scrolls to the end).
  Navigating (breadcrumb, folder tap or back) clears the selection.
* Action toolbar under the breadcrumb (#101010 background, #333333 dividers): tri-state **Select all**
  checkbox (label becomes "N selected"), **▶ Play all** and **Shuffle & play** buttons (#242424, 8 dp
  radius, 16 dp icons, 12 sp text, 48 dp touch height, #777777 when disabled).
  * No selection ▸ everything in the current folder (recursive); selection ▸ only the selected items
    (folders recursive, duplicates removed, natural order).
  * Play all replaces the playlist with Shuffle Off; Shuffle & play uses Shuffle All Songs. Both
    start at the first track of the resulting sequence, return to the player and never touch volume.
    Repeated taps while starting are ignored; empty/unreadable folders show "No playable audio files here".
* Roots list = folders the user granted via the Android folder picker; **Add music folder** row.
* Rows: checkbox, folder or note icon, name; folders show "N folders · M songs" (immediate children).
* Tap folder name ▸ navigate; checkbox ▸ select (folders are recursive); tap file ▸ select.
* Bottom bar when something is selected: "N selected", **Add to playlist**, **Play now**.
* Last location is restored on the next visit.
* Each directory remembers its scroll position and the child last opened from it (folder opened, or
  file row tapped), keyed by document URI. Returning (back, toolbar back, breadcrumb, or reopening the
  browser from the player) restores the position and highlights that child with `#303030`, scrolling
  it into view if needed. The highlight is independent of checkbox selection. The previous folder
  stays on screen until the next one has loaded, then breadcrumb and contents switch together.
* Ordering is natural (folders, then files) with the document URI as the final tie-breaker; it never
  depends on selection, playback or recent use. List items are keyed by document URI.

## Device selector (dialog)

"Play on" title with refresh; *This phone* (local, labelled "not bit-perfect"); discovered
receivers (AVR-X1800H labelled with model and IP); status message; manual IPv4 field + Find
(validated). Selecting a receiver authorises it.

## Audio information dialog

Two sections — **Source file (verified from file)**: filename, format, bit depth, sample rate,
bitrate, channels, duration, size, source resolution; **Delivery**: transport, transcoding
("None — original file bytes"), served MIME type, whether the receiver advertised the format,
receiver-reported input resolution ("Not reported" — no documented query exists). Unknown values
read "Unknown". A footnote explains that receiver DSP (Audyssey, bass management) may alter
decoded audio, so no bit-perfect claim is made.

## Receiver volume overlay

![Volume overlay](screenshots/volume_overlay.png)

Transient, non-interactive indicator shown when a physical Volume Up/Down key is pressed while a
receiver is connected (`ui/player/VolumeOverlay.kt`).

| Property | Value |
|---|---|
| Size / shape | 36 × 174 dp, 18 dp corners, `#303030`, no border, no shadow |
| Content (top → bottom) | Absolute volume (`43.5`, white 11 sp medium; `--` when unknown) · 8 dp vertical track `#555555` filled white from the bottom · 14 dp white speaker icon |
| Value source | Receiver-confirmed volume only (`ReceiverSafetyGuard.volumeFlow` → `ReceiverState.volume`) |
| Progress | `volume / min(75, receiver MVMAX)`, clamped to 0–1 |
| Position | Right edge of the visible artwork square (or of the list region on the Active Playlist screen), vertically centred, 8 dp inset; drawn in a `Box` overlay so nothing reflows |
| Timing | Fade in/out 150 ms; hidden 2 s after the last key press; every press restarts the timer; hidden immediately on disconnect |
| Interaction | None — no pointer input, touches reach the artwork/playlist beneath; exposed to TalkBack as a polite live region "Receiver volume 43.5" |

No dB value, percentage, receiver name or other text is shown. During local playback the keys are
not consumed and Android's own volume panel appears instead; while connected the keys are consumed
by the activity, so the system panel does not appear on top of the overlay.

## App icon

Adaptive icon: the supplied black-disc/play artwork (`drawable-nodpi/ic_launcher_art.png`) inset
16 % on a black background so the whole disc stays in the safe zone; themed (monochrome) icon uses
the vector ring-and-play mark.
