# Receiver Protocols — HEOS CLI, UPnP/DLNA, Denon Control

## Sources consulted

| Source | Used for |
|---|---|
| *HEOS CLI Protocol Specification* v1.17 (Denon/D&M, `rn.dmglobal.com/usmodel/HEOS_CLI_ProtocolSpecification-Version-1.17.pdf`) and the 2016 edition on `assets.denon.com` | All HEOS command syntax, responses, events, error codes |
| UPnP Device Architecture 1.1; UPnP AV AVTransport:1 / ConnectionManager:1 service templates | SSDP, device description, SOAP actions, error codes |
| Denon AVR control protocol (serial/IP, TCP 23) — master-volume (`MV`) section | 0.5 dB volume commands and `MVMAX` |
| *Denon AVR-X1800H Owner's Manual* | Volume scale (80 = 0 dB), Volume Limit setting, Network Control |

Nothing outside these documents is sent. Where a document is ambiguous the behaviour is marked
**unverified** and must be confirmed with the physical checklist in [TEST_PLAN.md](TEST_PLAN.md).

## HEOS CLI (TCP 1255)

* Framing: commands `heos://group/command?attr=value&…` terminated by `\r\n`; responses are JSON
  objects terminated by `\r\n` (spec §3).
* `&`, `=`, `%` inside values are encoded `%26`, `%3D`, `%25` (spec §3.1) — `HeosCommands.encode/decode`.
* A response with message `command under process` is provisional; the real response follows (§3.2).
  `HeosClient` keeps waiting for it.
* Command names in the spec's own examples contain stray spaces (`" player/ get_volume "`); the
  parser normalises them.
* One command in flight at a time (mutex); 5 s timeout; malformed lines are dropped.

### Allowlist (the only commands PurePlay can build or send)

| Command | Purpose |
|---|---|
| `system/register_for_change_events?enable=on` | Receive state/progress/volume events |
| `system/heart_beat` | Reserved for keep-alive |
| `player/get_players` | Discovery and identification (name, pid, model, serial, ip) |
| `player/get_player_info?pid=` | Identification |
| `player/get_play_state?pid=` | Transport state (HEOS transport) |
| `player/set_play_state?pid=&state=play|pause|stop` | Transport control (HEOS transport) |
| `player/get_now_playing_media?pid=` | Read-only |
| `player/get_volume?pid=` | Read-only |
| `player/volume_down?pid=&step=1` | Fallback volume **decrease only** |
| `browse/play_stream?pid=&url=` | Play URL (spec 4.4.10, `url` must be last) |

Not present and impossible to build: `set_volume`, `volume_up`, `set_mute`, `reboot`, account
sign-in, `check_update`, `set_play_mode`, group/zone commands, any system or setup command.
`play_stream` additionally only accepts URLs matching
`http://<host>/media/<22-char token>[.ext]`.

### Events consumed

`event/player_state_changed` (state), `event/player_now_playing_progress` (`cur_pos`, `duration` in
ms), `event/player_playback_error` (shown to the user). Others are ignored.

### HEOS limitations that shaped the design

* **No seek command** exists in the CLI (re-verified against v1.17: no seek or position-setting
  command). With the HEOS transport, seeking is unavailable and the UI says so when touched.
  PurePlay never approximates seeking via byte offsets; HTTP Range support on the media server
  lets a renderer seek, but only a renderer-level command (DLNA `Seek REL_TIME`) triggers it.
* **By-IP connections** (manual IP, auto-reconnect) first try unicast M-SEARCH, then multicast
  M-SEARCH filtered to that IP, before falling back to HEOS-only identification — so the DLNA
  AVTransport (and seek) is kept for renderers that ignore unicast searches.
* **Volume is 0–100 integer, step 1–10.** No documented mapping to the Denon dB scale and no
  0.5 dB resolution → PurePlay never *raises* volume through HEOS.
* `play_stream` starts playback immediately, so PurePlay defers it until the user presses play.
* The CLI does not report the input signal format → "Receiver input resolution: Not reported".
* Format support for Play URL is not advertised by the protocol. **Unverified** for 24/192 FLAC,
  ALAC and DSD over HEOS URL playback.

## UPnP / DLNA

### Discovery (read-only)

SSDP `M-SEARCH` to `239.255.255.250:1900` (or unicast to a manual IP), `MX: 2`, for
`urn:schemas-upnp-org:device:MediaRenderer:1` and `urn:schemas-denon-com:device:ACT-Denon:1`.
`LOCATION` descriptions are fetched with an XXE-safe DOM parser; embedded devices are searched for
the MediaRenderer. Denon devices are additionally queried with HEOS `get_players` (read-only).

### Identification

* AVR-X1800H: model string matches `AVR[- ]?X1800H` (description `modelName` or HEOS `model`).
* Identity for authorisation/reconnection: same **UDN** (preferred) or **serial number**. A device
  at the same IP with a different UDN fails closed.

### AVTransport actions used

`SetAVTransportURI` (with DIDL-Lite metadata and `protocolInfo`), `Play` (Speed 1), `Pause`,
`Stop`, `Seek` (`Unit=REL_TIME`, `H:MM:SS`), `GetPositionInfo`, `GetTransportInfo`.
ConnectionManager: `GetProtocolInfo` (sink list) — used to verify format support **before** playing.
SOAP faults surface the UPnP error code (e.g. 714 Illegal MIME-type).

### Format negotiation

| File | MIME candidates accepted from the sink list (`http-get` only) |
|---|---|
| FLAC | `audio/flac`, `audio/x-flac` |
| WAV | `audio/wav`, `audio/x-wav`, `audio/wave` |
| AIFF | `audio/aiff`, `audio/x-aiff` |
| ALAC/AAC (.m4a) | `audio/mp4`, `audio/x-m4a`, `audio/m4a` (+`audio/x-alac`) |
| DSF / DFF | `audio/dsf`, `audio/x-dsf`, `audio/dff`, `audio/x-dff`, `audio/x-dsd` |

If the sink list exists and none match, playback is refused with a clear message — no
transcoding. If no sink list is available the file's canonical MIME type is used and the dialog
says "Not reported".

### Album artwork

The current track's embedded cover (same `MetadataExtractor.embeddedArtwork` source as the main
player) is served at `http://<phone-ip>:<port>/artwork/<128-bit token>.jpg`: JPEG, longest side
≤ 500 px (aspect ratio kept, never upscaled), `Content-Type: image/jpeg`, correct
`Content-Length`, GET/HEAD, LAN clients only, same token rules as media URLs. It is extracted
lazily on the server's worker thread when the receiver first requests it (never on the playback
path); missing or corrupt artwork → 404. Only the current track's audio and artwork URLs exist —
each track change revokes the previous ones. The URL is sent in DIDL-Lite as
`<upnp:albumArtURI dlna:profileID="JPEG_TN">` with `SetAVTransportURI`.

**HEOS limitation:** `browse/play_stream` documents only `pid` and `url`; there is no documented
way to pass title, artist or artwork. With the HEOS transport any artwork shown is whatever the
receiver extracts itself. PurePlay does not switch transports for artwork.

**Unverified:** whether the AVR-X1800H fetches `upnp:albumArtURI` from DLNA metadata and shows it
on its Now Playing screen / HEOS app has not been tested on hardware.

### Completion detection

No GENA subscription (would require a callback server). While playing, PurePlay polls
`GetPositionInfo` + `GetTransportInfo` once per second. `PLAYING → STOPPED/NO_MEDIA_PRESENT`
within 5 s of the duration (or with unknown duration) and not caused by the user = completion.
Polling stops when paused/stopped.

## Embedded HTTP server

| Property | Behaviour |
|---|---|
| Methods | `GET`, `HEAD` (others 405) |
| Ranges | Single range → 206 + `Content-Range`; unsatisfiable/malformed → 416 `bytes */size`; multiple → 200 full |
| Headers | Correct `Content-Length`, `Content-Type`, `Accept-Ranges: bytes`, `transferMode.dlna.org`, `contentFeatures.dlna.org` (on request, `DLNA.ORG_OP=01`) |
| URLs | `/media/<base64url 128-bit token>.<ext>`; anything else 404 (no traversal possible) |
| Clients | Loopback / RFC 1918 / link-local / IPv6 ULA only (others 403); bound to the Wi-Fi IPv4 |
| Concurrency | ≤ 8 worker threads; excess connections get 503 |
| Streaming | 64 KB buffered copy from a seeked file descriptor; never loads whole files |
| Lifetime | Started with a receiver session, stopped on disconnect; only the current track is published |

## Denon control protocol (TCP 23)

* CR-terminated ASCII. Allowlist: `MV?`, `MV<NN>`/`MV<NN5>` (absolute), `MVDOWN`, `MS?` and the
  sound-mode commands below. Nothing else.
* Responses parsed: `MV455` → 45.5, `MV45` → 45.0, `MVMAX 80` → receiver max 80.0.
* Scale: 0–98 in 0.5 steps; **80 = 0 dB**, so **75 = −5 dB** (application ceiling).
* ≥ 50 ms spacing between commands.
* The AVR pushes `MV…` lines when volume changes from any source (remote, knob, other apps) —
  these update the guard's volume state.
* **Caveat:** many Denon models allow only one control connection on port 23. If another app holds
  it, PurePlay reports "Volume control unavailable", refuses volume increases and hides the sound
  mode. Volume and sound mode share PurePlay's single port-23 connection.

### Sound mode (`MS`)

Source: *Denon FY23-CY2022 AVR control protocol V02* (columns AVR-X2800H / AVR-S970H, the same
platform generation; Denon has not published a sheet naming the AVR-X1800H that we could find) and
the AVR-X1800H owner's manual ("Sound mode that can be selected for each input signal", 2-channel
input). Only modes present in both are offered.

| UI | Command | Confirming report(s) |
|---|---|---|
| Stereo | `MSSTEREO` | `MSSTEREO` |
| Direct | `MSDIRECT` | `MSDIRECT`, `MSDSD DIRECT` |
| Pure Direct | `MSPURE DIRECT` (sheet: *North America model only*) | `MSPURE DIRECT`, `MSDSD PURE DIRECT` |
| Auto | `MSAUTO` | `MSAUTO` |
| Dolby Surround | `MSDOLBY DIGITAL` (Dolby group command) | `…DSUR`, e.g. `MSDOLBY AUDIO-DSUR` |
| DTS Neural:X | `MSDTS SURROUND` (DTS group command) | `…NEURAL:X` or `…VIRTUAL:X` (receiver's choice) |
| DTS Virtual:X | — no documented command; shown when reported, not selectable | `…VIRTUAL:X` |
| Multi Ch Stereo | `MSMCH STEREO` | `MSMCH STEREO` |
| Rock Arena / Jazz Club / Mono Movie / Matrix / Video Game | `MSROCK ARENA`, `MSJAZZ CLUB`, `MSMONO MOVIE`, `MSMATRIX`, `MSVIDEO GAME` | same text |

* `MS?` → `MS<mode>` (RESPONSE within 200 ms). Changes from any source arrive as unsolicited
  `MS<mode>` EVENTs (within 5 s), so no polling is used; `MS?` is sent only on (re)connection, when
  the selector opens, and once if a selection is not confirmed by an event.
* Rule F of the sheet: on a change the AVR first re-reports the *current* mode, then the new one.
  PurePlay therefore waits for a report that matches the request (5 s), then asks `MS?` once.
* Not used: `MSMOVIE`/`MSMUSIC`/`MSGAME` (cycle buttons), `MSLEFT`/`MSRIGHT`, `MSQUICK*`
  (`MSQUICK…` reports are not treated as modes), `MSVIRTUAL` (AVR-A1H only), Auro/IMAX (not on
  X2800H/S970H columns).
* Reports PurePlay cannot map (native decoders such as `MSDOLBY ATMOS`, future values) are shown
  verbatim and kept raw; processing applied to stereo FLAC is never presented as a source format.

## Assumptions to verify on hardware

1. AVR-X1800H exposes a UPnP MediaRenderer with AVTransport and ConnectionManager.
2. Its sink protocol info lists FLAC up to 24/192 and which MIME it expects for ALAC/DSD.
3. `MVMAX` reflects the configured Volume Limit.
4. Port 23 accepts a connection while HEOS is also connected.
5. DLNA renderer state transitions on track end are `PLAYING → STOPPED`.
6. The `MS` commands above behave on the AVR-X1800H as on the CY2022 models (especially
   `MSPURE DIRECT` outside North America, `MSAUTO` reporting `MSAUTO`, and `MSDOLBY DIGITAL` /
   `MSDTS SURROUND` upmixing 2-channel PCM).
