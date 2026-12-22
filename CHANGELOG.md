# Changelog

## 2.0.0-beta3 (2026-12-12, completed 2026-12-22) – hardware tested on a Smart Soundbox 3 and a Smart Soundbar 10

### Fixed before publication (2026-12-22, independent review)
Each fix has a test that failed before it, except the longer wait of a power command for the full read after a
power on (the OFF test covers a shortened limit; the boundary case of more than two minutes is not tested).
* **Setting command encoded with the model valid when it runs.** A setting command that waited in the queue while the
  model was detected kept the value code of the reference table; on a Soundbox 3 `standbyMode` NETWORK could be written
  as ECO. The value is now encoded when the command runs, and no setting is written while the model is detected.
* **Configured and detected model disagree.** The configured model won and settings were written with its menu IDs
  (Soundbar 10 CEC = Soundbox 3 standby mode). Now settings and EQ are not written until the model parameter is
  corrected (WARN in the log). Right after the start, settings and EQ wait for this check (at most about 5 s); if it is
  still running then, the command is refused (WARN). A lookup without answer counts as done: the configured model is
  used.
* **Writes need a valid current answer.** EQ, input, sound mode, volume and preset commands could use older values
  of the device state if the current answer was rejected or missing: EQ wrote the other two bands with old values, a
  volume step (DECREASE) started from an old volume and could make the device louder, an input was selected from an
  older input list (after inputs were renamed or moved). Now such a command is not sent (WARN). The power on is only
  confirmed with a valid current input answer.
* **OFF during a long power on.** A power command waited at most 60 s in the queue; with `powerOnTimeout` above 60 s
  an OFF sent during the power on could be dropped. It now waits as long as the power on and the full read after it
  may take (`powerOnTimeout` + 30 s + 50 s).
* **EQ without a known model.** If the model was neither configured nor detected, EQ was written with the reference
  encoding, which is wrong on a Soundbox 3 (0 dB written as −6 dB). EQ is now only read for an unknown model.
* **Tests no longer send LSSDP discovery packets** into the network of whoever runs `build.sh`; the handler tests use
  a simulated lookup. `javac` runs with `-proc:none`.

### Fixed
* **Smart Soundbox 3 value codes.** Measured on firmware p15493.7128.060: each setting changed in the Canton app,
  raw menu value read back. The menu IDs of the reference were right, the value codes were not:

  | Setting | Soundbox 3 (measured) | Reference (kept for the other models) |
  |---|---|---|
  | `sleepTimer` | 0 = off, 1 = 15, 2 = 30, 3 = 45, 4 = 60 min | 0 = 15, 1 = 30, 2 = 45, 3 = 60 min, 4 = off |
  | `standbyMode` | 0 = network, 1 = ECO, 2 = signal ("Auto" in the app), 3 = manual | 0 = ECO, 1 = network, 2 = signal, 3 = manual |
  | `touchPanel` | 1 = on | 0 = on (inverted) |

  With beta2, setting `standbyMode` to NETWORK on a Soundbox 3 switched it to ECO.
* **Smart Soundbox 3 EQ.** The device sends dB + range (range 6: 0 dB = 6, +2 dB = 8). beta2 showed +6 dB and
  dropped every EQ frame with a value above the range, so the EQ channels stopped updating. Reading and writing now
  use the offset on this model.
* **Volume percentage.** Byte 1 of the VOLUME answer is the device's volume limit ("Max Volume"), not the scale: on a
  Soundbox 3 it changed from 70 to 60 with the limit, while a LUCI volume of 20 % still gave raw 14. beta2 used it as
  the scale, so with a lower limit the channel showed too high values and set too low ones. The scale is now always
  `maxVolume` (default 70).
* **Smart Soundbox 3 volume on hardware inputs.** On AUX the device ignored every tunnel volume SET (one or two bytes)
  and kept its own value; a LUCI volume SET changed the amplifier. This model now gets the volume via LUCI on every
  input; the channel shows the amplifier volume read back afterwards.
* **EQ right after start without a configured model.** The first EQ read could happen before the LSSDP lookup had
  found the model, so a Soundbox 3 showed +6 dB for some seconds after a restart (and an EQ command in that window
  would have used the wrong encoding). EQ answers are now ignored until the lookup is done; a detected model change
  also forgets EQ values decoded before.
* **Review fixes** (code review of the whole binding, each with a test that fails without the fix):
  * A setting channel could be removed for good after two missed answers only seconds apart (e.g. the full read after
    power on plus a pushed refresh). Misses now count only when they are at least a minute apart.
  * Commands sent together with power ON were dropped after 30 s, even when power on may take up to
    `powerOnTimeout`. They now wait `powerOnTimeout` plus 60 s.
  * Without a configured model, the model was looked up only once at start; a device that was off or booting (e.g.
    after a power cut) stayed unrecognised for the whole session. The lookup is now repeated every minute; the
    generic profile is used only after three lookups without an answer while the device is reachable.
  * Without a configured model, every start removed all setting channels and added them back after the lookup. The
    channels are now left alone while the model is being detected.
  * One missing answer (a 2 s timeout) gave up the held connection for 5–30 minutes, so pushes from the remote or
    the app stopped. Only a broken connection ends the exclusive mode now.
  * Soundbox 3 on a hardware input: `maxVolume` other than 70 gave a wrong LUCI value; the amplifier volume is now
    read back at once instead of with the next poll.
  * LSSDP header names were upper-cased with the default locale (Turkish: dotted İ), so device name and WiFi band
    were lost.
  * A job that threw an Error (e.g. `NoClassDefFoundError` after a bundle update) stopped the command queue for good.
* **Device busy right after power on.** A Smart Soundbar 10 answered the power on and then nothing for about 4 s. The
  full read after power on failed, and a volume command sent with the power command failed in the retry wait and
  counted as a second failure: the thing went OFFLINE for 8 s and the command was lost. A failure during the wait of an
  already scheduled retry no longer counts, and a command that gets no answer is tried once more after 5 s.
* **Retry timing.** The quick retry after one failed attempt (5 s) and the reconnect backoff while OFFLINE
  (10/30/60 s) only blocked earlier attempts; the next attempt then waited for the next regular poll, up to
  `refreshInterval` later (log: "retrying in 5 s"). Both are now scheduled.

### Changed
* **`inputStreamDisplay` is now a String channel with `AUTO`/`MANUAL`** (was a Switch). The Canton app shows this
  setting as "Datenstromanzeige" with Auto/Manual; a Smart Soundbar 10 set to Auto answers 1. Items linked to it must
  be changed from Switch to String.
* Author and copyright: Jannis Munz (the earlier drafts said "openHAB community" as a placeholder). README states that the binding was written together
  with an AI coding assistant. Credits and license notes in README and NOTICE completed.
* Bundle version 2.0.0.beta3 for openHAB 5.2 and 5.3 (`Import-Package` `[5.2,5.4)`). Built against 5.2.5; checked
  against 5.3.0.RC1: all automated tests on the 5.3 API, every API reference of the bundle present in 5.3, bundle
  active and thing ONLINE in a 5.3.0.RC1 instance with the protocol simulator. In 5.3,
  `BaseThingHandler.updateStatus(status, detail, description)` is deprecated for removal; the replacements do not
  exist in 5.2, so the binding keeps it until 5.2 support ends (a later openHAB version may need a new build).
* `docs/HARDWARE_TEST.md` is now in English, with the results of both test devices.

### Removed
* **`subwooferLevel`.** Neither the Soundbar 10 nor the Soundbox 3 app shows a subwoofer level (the Soundbar 10 app
  shows sub phase, sub stereo and crossover), so the meaning of the reference menu ID is unknown. Links to the channel
  become orphaned. Things created by beta2 drop the channel on their first start.

### Hardware results (Smart Soundbar 10, firmware p15493.4290.0)
* Passed: A1, A2, A3, A4, A8, B1, B2, B7, C3, C5, C6, C10, D3, D5, D9, D11. The reference value codes are right on this
  model: sleep timer, standby mode, touch panel (inverted) and EQ (signed dB) were read and written and checked in
  the app; input stream display 0 = MANUAL, 1 = AUTO. Power off 2.7 s, power on 7.1 s; NET volume via LUCI.
* Volume on HDMI works through the tunnel on this model (30 % = raw 21), unlike the Soundbox 3.

### Hardware results (Smart Soundbox 3, firmware p15493.7128.060, openHAB 5.2.5)
* Passed: A1, A2, A3, A5, A6, A7, A8, B1, B2, B3, B4, B5, B7, B8, B9, C2, C3, C4, C5, C6, C8, C10, D1, D3, D5, D6,
  D7, D9, D10, E1, E4, F1, F2 (A3, C10 and D with beta3).
  E6 ran 3 h instead of 24 h: polling does not prevent auto standby (the device went to standby about 1 h after the
  last playback), no WARN/ERROR.
* Power on after more than 2 h in network standby (B3): on after 5.1 s, like after a short standby.
* Sound modes (C9): the device accepts only STEREO, on NET and on AUX; the binding reports every refused mode
  ("device did not accept sound mode … on the current input").
* The device keeps a volume per input (AUX 50 %, NET 30 %) and restores it on an input change; for about a second
  the reported volume can jump between the two values (the Canton app shows the same).
* Canton app next to the binding in `AUTO` mode (E1): the app worked, it did not take the connection over, and the
  binding got every app change at once. E2 does not apply.
* Mains off for 4 min (E4): OFFLINE after about 15 s, retries after 5/10/30/60 s, ONLINE again without intervention,
  no command sent. The device switched itself on when power came back.
* openHAB restart (A5): device unchanged, no command sent.
* Chromecast (F1/F2): before the mains test the Cast part of the device was hung (apps did not start, setup page did
  not answer). After the mains test casting worked again; during a cast
  the binding showed `NET` and changed nothing, and its volume equals the Chromecast volume.
* Power on from network standby: "on" after about 5 s, confirmed after 6.7 s. LUCI (port 7777) answered only about
  17 s after the power command (single measurements; AirPlay audio sent earlier was lost, Chromecast not timed); a
  volume command on NET sent with the power on was applied after 17.4 s in one run. The binding does not wait for LUCI
  explicitly.
* After mute OFF, the amplifier volume (VOLUME GET) and the LUCI volume differed for minutes until the next volume
  command.
* Not verified: value codes on models other than Soundbox 3 and Soundbar 10.
* Published build checked on a Soundbox 3 (2026-12-22): power, inputs, volume steps, mute, bass and sleep timer, each
  confirmed by the device, no WARN or ERROR (details in `docs/HARDWARE_TEST.md`).

### Known
* The automated check "unreachable device raises IOException" (tunnel sharing) failed once in 5 full test runs and
  passed in 32 further runs (2026-12-12), and once in 10 full runs on 2026-12-22; the cause is not found (the simulator picks its two ports without reserving them, which
  might explain it, but this is not confirmed).

## 2.0.0-beta2 (2026-12-03) – test version, not verified on hardware

Fixes for the independent review of beta1. Architecture unchanged. Built against openHAB 5.2.5; 328 automated
checks against a protocol simulator; checked in an openHAB 5.2.5 instance. **No test on a real device yet.**

### Fixed
* **ONLINE without a valid answer:** `refresh`, user commands and power on reported ONLINE even when the device did
  not answer. ONLINE now requires a valid STANDBY answer; an open TCP connection or a sent command is not enough.
* **Commands after a failed power on:** input, volume etc. queued behind a power ON ran even if the device never came
  on. They are now discarded (WARN with the list); a later OFF is still processed. Commands are also refused while
  the device is in standby.
* **Model names with generation:** "Smart Soundbox 3 S2", "Smart Soundbar 10 S2", "Canton …", "Gen 2" were treated
  as unknown models. Family and generation are now parsed separately.
* EQ range: beta1 assumed 10 when the device did not report it; now nothing is written without the reported range.
* EQ values outside the range were clamped; they are now refused.
* Raw input codes could send any source; now only sources the device reports, with the name ID from the device.
* NET/BT could be selected before the input list was known; not any more.
* Preset recall without a readable preset list; now refused.
* LUCI tunnel start (MID 111) could be sent by polling and take the connection from the Canton app; now only during
  a user power command.

### Added
* Debounced status: one failed attempt is retried after 5 s; OFFLINE after two consecutive failures with the reason
  "not reachable" or "no valid answer". Channels become `UNDEF` while OFFLINE; after reconnect everything is read again.
* `ONLINE: Standby` status description. In standby only the power state is polled and LUCI is closed.
* Power on readiness: "on" plus an answer to SOURCE GET. One resend of the (idempotent) STANDBY ON halfway through
  `powerOnTimeout`.
* Parameter `settingsRefreshInterval` (default 120 s). Settings, input list and presets are also read after every
  power on (including power on by remote, detected via push) and on REFRESH of a settings channel.
* Setting probing: a setting that does not answer in two passes, or answers an impossible value, is removed and
  stored in the property `settingsUnsupported` (reset on firmware or model family change). Settings are written only
  after a valid read in the same job.
* Properties `deviceProfile`, `generation`, `settingsConfirmed`, `settingsUnsupported`.
* 1.x input values `TV`, `AUX`, `NET`, `BT` mapped to the physical input when no input carries that name and the
  mapping is unique.
* Unknown input codes are logged once and kept as `SRC_<id>`.
* LSSDP lookup at every start (properties), running beside the command queue.
* Discovery keeps the reported model name including the generation.
* Documentation: `docs/CHANNELS.md`, `docs/GENERATIONS.md`, `docs/MIGRATION.md`, `docs/LIMITATIONS.md`,
  `docs/TEST_REPORT.md`; hardware test guide extended.

### Changed
* Java-side validation of every command value before anything is queued.
* `model` parameter accepts free text (not limited to the options).

### Not added (see `docs/LIMITATIONS.md`)
* Lip sync: menu ID known, value range not reliably known.
* Channel levels other than subwoofer, surround settings, further sound modes, further standby settings, Wake-on-LAN.

## 2.0.0-beta1 (2026-12-03) – test version, not verified on hardware

Rework for the Smart Soundbar 10 and Smart Soundbox 3. Built against openHAB 5.2.5, tested with a protocol
simulator and in an openHAB 5.2.5 instance. **No test on a real device yet.**

### Added
* Real power on from standby: retries the connection until the device answers, then waits for the confirmation
  (`powerOnTimeout`). Commands sent meanwhile are queued and run afterwards.
* Direct input selection by physical input (`HDMI_TV`, `OPT_1`, `NET` …), by the input name set on the device, or by
  raw code. Options and labels are read from the device.
* Channels `mute` and `physicalSource`; sound modes `NIGHT`, `PARTY`, `DISCRETE`, `PURE`.
* Device settings of the on-screen menu per model (standby mode, voice clarity, DRC, CEC, sleep timer, volume
  limit, subwoofer level, touch panel, LED, RF …). Only for a known model, only on explicit command.
* LSSDP discovery with the device's unique ID as representation property.
* LUCI connection: volume on `NET`/`BT`, keepalive, fallback to start the control tunnel.
* Sharing the single control connection with the Canton app (`connectionMode` `AUTO`/`SHARED`, property `tunnelMode`).
* One serial command queue per device: commands never overlap; a newer power command replaces a waiting one; slider
  bursts are coalesced; stale commands are dropped after 30 s (power 60 s).
* German translation of all labels.

### Changed
* **Breaking:** the state of `input` is the physical input instead of the input name (see README, *Upgrading*).
* Items only change after the device confirms the value (`autoUpdatePolicy=veto`). Refused or unanswered commands
  restore the last confirmed value.
* EQ, input and sound mode are changed read-modify-write, so the other values of the same frame are kept.
* `maxVolume` is a fallback scale only (1–100); the scale reported by the device is preferred.
* Thing goes OFFLINE with a reconnect backoff of 10/30/60 s; channel values are kept while offline.
* Own thread pool `binding.cantonsmart`; all threads end on dispose.

### Removed
* Commands 0x0B and 0x01 and the property `protocolFirmware` (not documented in the reference; never sent anymore).

### Not included
* Lip sync (encoding unclear), firmware update, multiroom, playback control, audio output (use Chromecast).

## 1.1.0
* Channels are only updated when the value changes.
* Stale polls from a previous initialisation can no longer change the thing status.

## 1.0.0
* Initial port of ha-canton-smart-connect.
