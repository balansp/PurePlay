# Receiver Safety

Target hardware: **Denon AVR-X1800H**, custom 8 Ω front speakers, separately amplified JBL
subwoofer. Receiver and speaker protection is non-negotiable.

> The 75 (−5 dB) ceiling is an **application command ceiling**, not a safe listening level and not
> a hardware protection. PurePlay cannot stop the physical remote, the front-panel knob, the HEOS
> app or any other controller from changing volume.

## ReceiverSafetyGuard

`domain/safety/ReceiverSafetyGuard.kt` is the only path to a receiver. `ReceiverSession`
implements `ReceiverControlPort` and is only ever invoked by the guard; protocol clients are
private to the session. UI, MediaSession, hardware keys and `RemoteTransport` all go through
`guard.execute(ReceiverCommand)`.

### Command model (allowlist by construction)

`LoadMedia`, `Play`, `Pause`, `Stop`, `Seek`, `QueryTransportState`, `QueryPosition`,
`QueryVolume`, `VolumeStep(up)`, `QuerySoundMode`, `SetSoundMode(mode)`. There is no type for
power, input, speaker configuration, Audyssey, channel levels, subwoofer, crossover, bass
management, amplifier assignment, volume-limit settings, firmware or factory reset — those
operations cannot be expressed.

### Sound mode rules

* `SetSoundMode` exists only for an explicit user tap in the selector. Nothing calls it on connect,
  reconnect, track or folder transitions, and a previous mode is never restored.
* Only the documented `MS` parameters in `SoundMode.COMMANDS` pass validation (and the Denon client
  re-checks the allowlist before writing). Modes without a documented command are rejected.
* Requires a verified session and a connected Denon control channel; dropped after `endSession`.
* At most one change per second (faster requests are rejected, never queued), never retried
  (a resend could switch twice), one change in flight at a time (`SoundModeSync`).
* No volume command is part of a sound-mode change, even though modes can change perceived
  loudness and bass/subwoofer output; PurePlay does not compensate.

### Volume rules

| Rule | Implementation |
|---|---|
| Hard ceiling 75 (−5 dB) | `SafetyPolicy.volumeCeiling ≤ 75` enforced in `init`; targets are clamped and snapped *down* |
| Respect lower receiver limit | `MVMAX` → `effectiveCeiling = min(75, MVMAX)` |
| Never modify receiver max | No command exists for it |
| Never auto-increase / restore / raise on connect | Only `VolumeStep` writes volume; it is only created by hardware-key handlers; volume is never persisted; `beginSession` clears volume state |
| No change on track transitions | Transport commands never write volume (tested) |
| Unknown/stale volume → no increase | Reading older than 2 s is refreshed once with `MV?`; if still unknown, increase is rejected |
| ≥ 75 → reduction only | Increase rejected at/above the effective ceiling |
| No sudden jumps | Each step is exactly 0.5 dB from the *current receiver-reported* value |
| Serialised | Single mutex around all receiver commands |
| External changes | Receiver-pushed `MV` lines update the base value immediately |
| Scale conversion | `DenonVolumeScale` (tested encode/decode, 80 = 0 dB) |
| Rate limiting | Volume steps < 150 ms apart are **dropped**, not queued; ≤ 10 commands/s overall |
| Decrease when unknown | Allowed as one relative step (`MVDOWN` or HEOS `volume_down step=1`) — the safe direction |
| Failed/timeout write | Volume state invalidated → next increase must re-read |
| No 0.5 dB channel | Increase refused (HEOS has no verified dB mapping) |
| Published volume is confirmed only | `volumeFlow` carries receiver-reported values (MV pushes / `MV?` replies). The value just written is kept internally as the next step's base but never shown; failures, timeouts, relative steps, invalidation and session changes clear it |

### Volume overlay

The on-screen overlay only *reads* `ReceiverState.volume` / `volumeCeiling`. It sends no commands;
key presses still go `MainActivity.onKeyDown → PlayerViewModel.onVolumeKey → ReceiverManager.volumeStep
→ ReceiverSafetyGuard`, so throttling, the 0.5 dB increment and the ceilings are unchanged.

### Command safety

* Identity must be verified (UDN/serial match) before any command; otherwise rejected.
* `LoadMedia` URL must start with the running server's prefix; CR/LF and whitespace rejected in
  URL, MIME type and metadata. HEOS builder additionally pattern-checks the URL; pids are numeric.
* Seek must be within 0–24 h.
* Timeouts: 5 s per command. Retries: **queries only**, max 2, exponential backoff 250/500 ms.
  Transport and volume commands are never retried (no double play, no repeated step).
* On disconnect the session epoch changes: commands waiting for the lock are discarded; stale
  volume is never replayed after reconnection.
* Fail closed: any uncertainty (no session, unverified identity, unknown volume, malformed input)
  results in rejection.

## Protected receiver configuration

PurePlay never sends anything that changes firmware, factory settings, speaker impedance,
amplifier assignment, speaker configuration, crossovers, Audyssey, channel gains, subwoofer
levels, bass management or volume-limit settings. Sound mode changes only on an explicit user
selection (see above). It never powers the receiver on.

## Reconnection behaviour

The preferred output (PHONE or RECEIVER + name, UDN/serial, last IP) is stored in DataStore and
changes only on an explicit selection in the device dialog — never because of failures.

* **On load:** PHONE ▸ no receiver contact. RECEIVER ▸ connect at the last IP, else rediscover and
  match the stored UDN/serial (a device with a different identity is never used).
* **While preferred but unavailable:** retries at 2, 5, 10, 20, 30 s, then every 30 s, while the app
  process runs; immediately when a network becomes available; no attempts while offline. One
  attempt at a time; an explicit choice cancels pending attempts and a stale attempt cannot open a
  session afterwards.
* Reconnection only re-opens control channels after identity verification (`MV?`/`MS?` reads and
  HEOS `get_players`/`register_for_change_events`). It never sends play, powers on, changes volume,
  sound mode or input, and never replays earlier commands.
* The phone is never used as a silent fallback: while the receiver is preferred but not connected,
  starting playback is refused with "… unavailable — reconnecting" (pausing still works).
* Choosing **This phone** stores PHONE, cancels all receiver work, closes the session and restores
  normal Android volume keys; PurePlay does not reconnect until the receiver is chosen again.

## Phone calls (the only automatic resume)

When a call starts ringing or an outgoing call begins (call state RINGING/OFFHOOK), playback that is
playing is paused with the normal transport pause (receiver: through ReceiverSafetyGuard). When the
call ends — answered, rejected or missed (IDLE) — it resumes with the normal play command, but only if:

* this handler paused it (not the user, not audio focus);
* the same transport instance is still active (same verified receiver session, or the phone) and the
  same track is current;
* nothing happened in between: no manual play/pause (app, notification or lock screen), track or
  folder change, playlist replacement, removal of the current track, device switch, playback error or
  receiver disconnection, and the preferred receiver is not unavailable.

It never reconnects or powers on a receiver for this, never sends volume or sound-mode commands and
never reloads the stream. Repeated events (RINGING→OFFHOOK, call waiting, duplicate IDLE) are
ignored; calls on any SIM count (one listener per active subscription). A pause refused transiently by the receiver is retried twice. Only the call *state* is read: Android 12+ needs READ_PHONE_STATE, requested once a receiver
first connects; if denied, local playback still pauses/resumes via ExoPlayer audio focus and receiver
playback is simply not paused for calls. No call log, contacts or phone numbers are accessed.

### VoIP calls (WhatsApp, Telegram, Signal, Teams, Meet, …)

Handled by the same interruption state as cellular calls (pause when the first source starts,
resume when the last one ends, same resume conditions):

* **Audio mode** (Android 12+, no permission): any mode other than NORMAL — IN_COMMUNICATION (live
  VoIP call), IN_CALL, RINGTONE, call screening — counts as a call.
* **Audio focus** (receiver playback only): while the receiver plays, PurePlay holds media audio
  focus (the playback foreground service makes this allowed) so it sees VoIP apps taking focus.
  LOSS_TRANSIENT interrupts until GAIN; LOSS_TRANSIENT_CAN_DUCK (notifications, navigation) is
  ignored; a permanent LOSS drops the pending resume. Local playback keeps ExoPlayer's own focus
  handling. No notification access, accessibility service, messages, contacts or numbers are used.

## Required precautions for the first physical tests

1. On the AVR set **Setup ▸ Audio ▸ Volume ▸ Limit** to a conservative value (e.g. 60 = −20 dB).
2. Set master volume to around **−60 dB** (≈ 20 on the absolute scale) before connecting.
3. Keep the physical remote at hand; be ready to mute.
4. Test with quiet material first; verify each step in [TEST_PLAN.md](TEST_PLAN.md) in order.
5. Do not leave the system unattended while testing volume keys.
