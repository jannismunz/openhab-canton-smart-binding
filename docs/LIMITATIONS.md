# Limitations and unverified functions (2.0.0-beta3)

Status legend: **I** implemented, **T** confirmed by automated tests (simulator), **H** confirmed on hardware,
**–** not verified. Hardware checks: a Smart Soundbox 3 (firmware p15493.7128.060) and a Smart Soundbar 10 (firmware
p15493.4290.0), both with openHAB 5.2.5; details in `docs/HARDWARE_TEST.md`. openHAB 5.3 was checked with 5.3.0.RC1 against the
protocol simulator, not on hardware (`docs/TEST_REPORT.md`).

## Answered on hardware

| Question | Result | Test |
|---|---|---|
| Power on from network standby | Soundbox 3 on after about 5 s (confirmed after 6.7 s), also after more than 2 h in standby; Soundbar 10 confirmed after 7.1 s. A plain tunnel connect works. | B1, B3 |
| Readiness after power on | Soundbox 3: tunnel commands at once; LUCI only about 17 s after the power command (single measurements; AirPlay audio sent earlier was lost, Chromecast not timed after a power on). Soundbar 10: no answers for about 4 s after the confirmation (single observation on 2026-12-12, not the full B4 test); the binding tries the status query of such a command once more after 5 s. | B4 (Soundbox 3) |
| Standby reachability | Both answer the power request in network standby. Soundbox 3: auto standby still happened about 1 h after the last playback while the binding polled (3 h test). | A2, E6 |
| Input list | Soundbar 10: nine inputs with the names set on the device, as in the app. Soundbox 3: reports AUX 1, NET and BT; all three were selected, the list was not compared with the device. | A4, C2, C3 |
| Volume scale | Byte 1 of the VOLUME answer is the "Max Volume" limit, not the scale; the scale is 70 (Soundbox 3: LUCI 20 % = raw 14). | C5, C6 |
| Volume on hardware inputs | Soundbox 3: only via LUCI (tunnel volume SET ignored on AUX). Soundbar 10: tunnel SET works on HDMI. | C5 |
| Volume via Chromecast | Soundbox 3: Chromecast and LUCI volume are the same value. | F2 |
| Menu IDs and value codes | Soundbox 3: IDs confirmed, value codes measured and corrected (sleep timer, standby mode, touch panel, EQ). Soundbar 10: the reference codes are right (sleep timer, standby mode, touch panel, input stream display, EQ). | A3, C10, D |
| Sound modes | Soundbox 3 accepts only STEREO (NET and AUX). | C9 |
| Canton app at the same time | Soundbox 3 in `AUTO` mode: the app works without taking the connection over; its changes reach the binding at once. | E1 |
| Effect on Chromecast playback | Soundbox 3: a cast ran through; the binding showed `NET` and changed nothing. | F1 |

## Still open

| Function | Open question | Hardware test |
|---|---|---|
| Value codes on other models | Soundbar 9, Sounddeck 100, Connect 5.1, Amp 5.1 are not tested; the reference codes proved wrong on the Soundbox 3. | A3, D |
| ECO standby | whether the device is really unreachable in ECO standby | B6 |
| Sound modes on the Soundbar 10 | which play modes it accepts | C9 |
| Presets | layout of PRESET_GET; no presets were stored on the test devices | C11 |
| Push messages | whether the device pushes power changes made with the remote (on both test devices the item followed with the next poll) | B7 |
| Long run | 24 h (the Soundbox 3 ran 3 h) | E6 |
| S1/S2 generations | the test devices report no generation; differences between S1 and S2 are unknown | – |

## Not implemented, with reason

| Function | Reason |
|---|---|
| Lip sync / audio delay | The reference lists menu ID 40 (Soundbar 10) with 0–200 ms, but reads every menu value as a **signed** byte, so values above 127 would come back negative. Whether the byte holds milliseconds or steps is undocumented. The range is therefore not reliably known. |
| Channel levels (centre, surround, height) | No menu IDs in the references. |
| Subwoofer level | The reference lists a menu ID, but neither the Soundbar 10 nor the Soundbox 3 app has such a setting (the Soundbar 10 app shows sub phase, sub stereo and crossover). What the ID changes is unknown, so it is not offered. |
| Surround settings, speaker setup | No menu IDs in the references. |
| Further sound modes | Play mode IDs 1–7 (and 8 = second Movie ID) are all that is documented. |
| Further power-on/standby settings (auto standby time, wake by signal) | Only the standby mode has a documented ID. |
| Wake-on-LAN | No evidence that the devices support it. |
| Playback control, title, artist, cover | Covered by the Chromecast binding; not a priority. |
| Firmware update, reboot, multiroom | Risky, not needed. |
| Firmware via LUCI MID 5 | Listed in the reference's constants but never used there; firmware comes from LSSDP. |

## Protocol limits

* Tunnel frames have **no checksum**. The binding validates header (`FF AA 00`), length (≤ 4096) and the plausibility
  of every value; implausible frames are dropped and the stream resynchronises.
* LUCI has a CRC field in the header. The reference sends 0 and does not check it; the binding does the same.
* Answers are matched to requests by command number (as in the reference). An unsolicited push of the same command
  during a request is accepted as the answer; both carry the current state.
* The device accepts one tunnel client. A device that disappears looks like a takeover by the app; the binding then
  also uses short sessions and tries to hold the connection again after 5, 10, 15 and 30 minutes.

## Behaviour to be aware of

* In standby only the power state is read. Input, volume and settings keep the last value read while the device was
  on (or a value restored by persistence) until the device is on again.
* While the device is in standby all commands except `power` are refused.
* A removed setting channel comes back only after a firmware change, a change of the model family or when the thing
  is recreated.
* Volume on `NET`/`BT` and on hardware inputs are separate values on the device; the channel can jump when the input
  changes. The binding never writes a volume on its own.
* The binding does not show whether a Chromecast, AirPlay or Spotify session is active.
* Settings and EQ are only written for a known model. If the model is neither configured nor detected, EQ is shown as
  read (the encoding may be wrong, e.g. +6 dB on a Soundbox 3 at 0 dB) and not written; set the `model` parameter. If
  the configured model and the model reported by the device disagree, no setting and no EQ is written (WARN in the log)
  until the parameter is corrected.
* A setting removed before the firmware version was known is stored with the firmware `-`; for such an entry a later
  firmware change does not reset it. It is probed again after a change of the model family or when the thing is
  recreated.
* `btPairing` is a one-time action: it returns to OFF by itself after it ran and is not set to `UNDEF` when the thing
  goes OFFLINE. If the pairing command is discarded before it runs (device not switched on), an item with autoupdate
  can stay ON; switch it OFF by hand.
