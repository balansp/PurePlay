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

Automatic reconnection (app start, network loss with bounded exponential backoff 2 → 30 s, 5 tries)
only re-opens control channels after re-verifying identity. It never sends play, never powers on,
never touches volume. After a connection loss, output falls back to the phone in a paused state.

## Required precautions for the first physical tests

1. On the AVR set **Setup ▸ Audio ▸ Volume ▸ Limit** to a conservative value (e.g. 60 = −20 dB).
2. Set master volume to around **−60 dB** (≈ 20 on the absolute scale) before connecting.
3. Keep the physical remote at hand; be ready to mute.
4. Test with quiet material first; verify each step in [TEST_PLAN.md](TEST_PLAN.md) in order.
5. Do not leave the system unattended while testing volume keys.
