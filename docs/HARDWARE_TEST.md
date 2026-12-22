# Hardware test – Canton Smart Binding 2.0.0-beta3

Goal: show what works on real devices. Every row gets exactly one result:

* **PASSED** – behaves as expected
* **FAILED** – different behaviour (note the observation and a log excerpt)
* **NOT TESTED** – not run yet
* **NOT SUPPORTED** – the device or firmware does not offer the function (e.g. the item is missing in the device menu)

Do not enter results that were not observed. The results below come from my two devices; for another model add an
empty column.

Soundbox 3: tested on 2026-12-07/08 with openHAB 5.2.5, firmware p15493.7128.060, standby mode Network; A1–A8, B and C with 2.0.0-beta2, reading and writing the settings (A3, C10, D) with beta3.
Soundbar 10: read on 2026-12-08; on 2026-12-12 settings written and checked in the app (beta3, firmware
p15493.4290.0), then off/on, input NET and volume on NET. Volume on HDMI (C5) tested the same day.

Check of the published build (SHA-256 `9b672097…`, see `docs/TEST_REPORT.md`) on 2026-12-22 with openHAB 5.2.5 on
the Soundbox 3: power on and off, input NET, AUX 1 and BT, volume 20 %, three DECREASE and four INCREASE steps (a
DECREASE never made it louder), mute on and off, bass +2 dB and back to 0, sleep timer 15 min and off. Every command
was confirmed by the device; no WARN or ERROR from the binding. The first input command right after power on took
about 5 s. Not repeated with this build: B5 (ON, immediately OFF) and the restart cases A5/A6.

## Ground rules

* **Prefer a test instance.** On a production instance only by your own decision and only with a separate test
  thing; do not change existing things, items, rules or widgets.
* **Before:** remove an old 1.x JAR from `addons/` and check `bundle:list | grep canton` – exactly one bundle.
* Existing announcement and alarm rules (Chromecast, AirPlay) stay unchanged. Do not trigger announcements during the
  test, except in block G.
* Logs: `log:set TRACE org.openhab.binding.cantonsmart`. Keep traces local. Before sharing, remove IP addresses,
  device names, USN/MAC and SSIDs.
* Note the settings that applied before the test (standby mode, CEC, RF, volume limit, touch, LED) and restore them
  at the end.
* Trigger pairing (E5) only once, do not repeat it.

## Test devices

| | Soundbar 10 | Soundbox 3 |
|---|---|---|
| Thing property `modelId` (CAST_MODEL) | Smart Soundbar 10 | Smart Soundbox 3 |
| Thing property `firmwareVersion` | p15493.4290.0 | p15493.7128.060 |
| Thing property `deviceProfile` / `generation` | SOUNDBAR_10 / unknown | SOUNDBOX_3 / unknown |
| Generation on the type plate or box (S1/S2) | not recorded | not recorded |
| Standby mode before the test | Network | Network |
| openHAB version | 5.2.5 | 5.2.5 |

## Preparation

```
nc -zv -w 3 <IP> 50006
nc -zv -w 3 <IP> 7777
```

Both ports must be open while the device is on.

Test thing (YAML in a separate test file or created in the UI):

```yaml
version: 1

things:
  cantonsmart:device:test_speaker:
    label: TEST Soundbox 3
    config:
      host: <IP>
      model: Smart Soundbox 3
```

## Test cases

### A Setup (read only)

| No. | Step | Expected |
|---|---|---|
| A1 | Start discovery in the UI | The device appears in the inbox with model, name and firmware; no duplicate entry |
| A2 | Create the thing while the device is in standby | Thing ONLINE, `power` = OFF; the device does **not** wake up, no OSD |
| A3 | Create the thing while the device is on | `power`, `input`, `volume`, `mute`, `soundMode`, EQ and settings show the same values as the app |
| A4 | Look at the input options | The list matches the inputs of the device, labels e.g. "HDMI TV (TV)" |
| A5 | Restart openHAB | The device changes nothing (no power on, no input change, no volume change) |
| A6 | Disable and enable the thing | as A5 |
| A7 | Device in standby, look at the thing status | `ONLINE: Standby`; the TRACE log shows only STANDBY requests (6,2) |
| A8 | Device on, look at the properties after 1 min | `settingsConfirmed` lists the settings of the model; `settingsUnsupported` is empty, otherwise note it |

### B Power on and off

| No. | Step | Expected |
|---|---|---|
| B1 | Standby mode *Network*, `power` ON | The device switches on; the item becomes ON only after the confirmation. Note the time until ON |
| B2 | `power` OFF | The device goes to standby, item OFF |
| B3 | After at least 2 h in standby: `power` ON | as B1 (reachability after a long idle time) |
| B4 | ON and right after it `input` and `volume` | The device switches on, then the input, then the volume – in this order |
| B5 | ON, immediately OFF | The device ends in standby, item OFF |
| B6 | Standby mode *ECO*, `power` ON | expected: device not reachable, thing OFFLINE or item stays OFF – note the result, do not repeat |
| B7 | Switch the device on/off with the remote | The item follows within `refreshInterval` (at once while the connection is held) |
| B8 | Device in standby, send only `input` (without ON) | Nothing happens, WARN "ignored: the device is in standby" |
| B9 | In the log after B1: "power ON confirmed after … ms" | Note the time; no "sending it once more" expected |

### C Inputs, volume, sound

| No. | Step | Expected |
|---|---|---|
| C1 | `input` = every available input | The device switches; the item shows the input |
| C2 | `input` with an input name (e.g. `TV`) | as C1 |
| C3 | `input` = `NET`, `BT` | as C1 |
| C4 | Invalid input (`FOO`) | Nothing happens, WARN in the log, item unchanged |
| C5 | `volume` 20 %, 40 % on HDMI/OPT | The device volume changes; the item shows the confirmed value (rounding ±1 % possible) |
| C6 | `volume` on NET/BT | as C5; compare with the volume in the app or Chromecast |
| C7 | Move the slider fast | The device ends at the last value, no jumps back |
| C8 | `mute` ON/OFF | The device mutes and unmutes |
| C9 | `soundMode`, every mode | The device switches or refuses (then NOT SUPPORTED for this mode) |
| C10 | Change `bass`/`mid`/`treble` | Only the chosen band changes |
| C11 | `preset` 1 (stored in the app before) | The preset is recalled; input, EQ and volume update |

### D Settings (device menu)

Change each setting, check the result on the device or in the app, then restore the original value.
Expected every time: the OSD opens and closes again, the item shows the new value.

| No. | Channel | Soundbar 10 | Soundbox 3 |
|---|---|---|---|
| D1 | `voiceClarity` | ✓ | ✓ |
| D2 | `drc` | ✓ | – |
| D3 | `sleepTimer` (MIN_15, then OFF) | ✓ | ✓ |
| D4 | `cec` | ✓ | – |
| D5 | `standbyMode` (only check ECO ↔ NETWORK, then NETWORK) | ✓ | ✓ |
| D6 | `inputSelection` | ✓ | ✓ |
| D7 | `volumeLimit` | ✓ | ✓ |
| D8 | `subwooferLevel` (removed in beta3) | – | – |
| D9 | `touchPanel` | ✓ | ✓ |
| D10 | `ledFlashing` | ✓ | ✓ |
| D11 | `inputStreamDisplay` | ✓ | – |
| D12 | `slaveSpeakerDisplay` | ✓ | – |
| D13 | `rfPower` (only with wireless surround speakers or subwoofer) | ✓ | ✓ |
| D14 | `rfChannel` (only with wireless surround speakers or subwoofer) | ✓ | – |

### E Running alongside other controllers, robustness

| No. | Step | Expected |
|---|---|---|
| E1 | Open and use the Canton app while the thing runs | The app works; the thing stays ONLINE; note the property `tunnelMode` (SHARED if the app takes the connection over) |
| E2 | Close the app, wait 6 min | `tunnelMode` is EXCLUSIVE again |
| E3 | Control both devices at the same time | Commands to one device do not affect the other |
| E4 | Disconnect the device from mains, reconnect after 2 min | Thing OFFLINE, then ONLINE without intervention; no commands on reconnect |
| E5 | `btPairing` ON (once) | The device enters pairing mode; the item returns to OFF |
| E6 | Let it run for 24 h | No auto standby problem caused by polling, no pile-up of WARN/ERROR, memory stable |
| E7 | Disturb the device's WiFi briefly (< 10 s) or unplug the router port briefly | Thing stays ONLINE (debouncing) |
| E8 | Device off the network for more than 1 min | Thing OFFLINE, items UNDEF; then ONLINE by itself and values current again |

### F Chromecast (observe only)

| No. | Step | Expected |
|---|---|---|
| F1 | Play music on the device via Chromecast | `input` shows NET; the binding does not switch back |
| F2 | Change the volume via Chromecast | `volume` follows (or: note that they are separate values) |

### G Announcements (optional)

| No. | Step | Expected |
|---|---|---|
| G1 | Play one test announcement through your existing announcement rules | The announcement plays as before; the binding does not interfere |

## Result matrix

Enter the firmware per device. A result applies only to the firmware given.

| No. | Soundbar 10 (FW: p15493.4290.0) | Soundbox 3 (FW: p15493.7128.060) | Notes |
|---|---|---|---|
| A1 | PASSED | PASSED | Soundbox 3 and Soundbar 10 in the inbox, one entry each |
| A2 | PASSED | PASSED | ONLINE: Standby, device stayed off; Soundbar 10: thing created in standby, ONLINE: Standby, device stayed off |
| A3 | PASSED | PASSED | Soundbox 3 from beta3 on (beta2 translated sleep timer, standby mode, touch and EQ wrongly); Soundbar 10: all values as in the app (`inputStreamDisplay` from beta3 on) |
| A4 | PASSED | NOT TESTED | read: AUX 1 (AUX), NET, BT; not compared with the device yet; Soundbar 10: 9 inputs, names as on the device |
| A5 | NOT TESTED | PASSED | openHAB restart: device unchanged, no command |
| A6 | NOT TESTED | PASSED | thing restarted 25 times, no write command |
| A7 | NOT TESTED | PASSED | only requests 6,2 |
| A8 | PASSED | PASSED | 9 settings confirmed, none removed; Soundbar 10: 14 settings confirmed (both including the subwoofer level; 8 and 13 from beta3 on) |
| B1 | PASSED | PASSED | time until ON: about 5 s, confirmed after 6.7 s; Soundbar 10: on, confirmed after 7.1 s |
| B2 | PASSED | PASSED | standby confirmed after 3.3 s; Soundbar 10: off after 2.7 s |
| B3 | NOT TESTED | PASSED | after 2 h 12 min in standby: on after 5.1 s |
| B4 | NOT TESTED | PASSED | order right; volume on NET only after LUCI was ready (about 17 s after the power command); again on 2026-12-12: on and volume at once, on after 5.2 s, volume after 17.4 s, no OFFLINE |
| B5 | NOT TESTED | PASSED | device ends in standby |
| B6 | NOT TESTED | NOT TESTED | |
| B7 | PASSED | PASSED | on and off with the remote, the item follows with the next poll; Soundbar 10: switched on with the remote, the item followed |
| B8 | NOT TESTED | PASSED | |
| B9 | NOT TESTED | PASSED | 6.7 s, no second power command |
| C1 | NOT TESTED | NOT TESTED | |
| C2 | NOT TESTED | PASSED | "AUX" → AUX 1 |
| C3 | PASSED (NET only) | PASSED | BT and NET about 3 s each; Soundbar 10: NET at once, BT not checked |
| C4 | NOT TESTED | PASSED | WARN "unknown input FOO" |
| C5 | PASSED (HDMI, 30 %) | PASSED (AUX, 20 %) | from beta3 on via LUCI (tunnel SET is ignored on AUX); 20 % = raw 14 of 70; Soundbar 10: HDMI 30 % = raw 21 via the tunnel, back to 21 % (tunnel SET works on this model) |
| C6 | PASSED (NET) | PASSED (NET) | NET: binding volume = Chromecast volume; Soundbar 10: NET 16 %, back to 21 % via LUCI |
| C7 | NOT TESTED | NOT TESTED | |
| C8 | NOT TESTED | PASSED | afterwards VOLUME GET reported a different value than LUCI for minutes |
| C9 | NOT TESTED | NOT SUPPORTED | only STEREO, on NET and AUX; the device refuses the other modes |
| C10 | PASSED | PASSED | from beta3 on (the device sends dB + range); Soundbar 10: bass +1 dB = raw 1 (signed), treble and mid unchanged |
| C11 | NOT TESTED | NOT TESTED | |
| D1 | NOT TESTED | PASSED | |
| D2 | NOT TESTED | NOT SUPPORTED | no menu ID in the reference |
| D3 | PASSED | PASSED | from beta3 on: 0 = off, 1–4 = 15–60 min; Soundbar 10: 15 min = 0, off = 4 (reference table) |
| D4 | NOT TESTED | NOT SUPPORTED | no menu ID in the reference |
| D5 | PASSED | PASSED | from beta3 on: 0 = Network, 1 = ECO, 2 = Auto, 3 = Manual; Soundbar 10: ECO = 0, Network = 1 (reference table) |
| D6 | NOT TESTED | PASSED | |
| D7 | NOT TESTED | PASSED | limit 60: byte 1 of the volume answer follows the limit |
| D8 | NOT TESTED | NOT TESTED | raw 10; without a subwoofer the app shows no subwoofer level; Soundbar 10: raw 0, the app shows only sub phase, sub stereo and crossover, no level; channel therefore removed in beta3 |
| D9 | PASSED | PASSED | from beta3 on: 1 = on; Soundbar 10: off = 1, on = 0 (inverted, reference table) |
| D10 | NOT TESTED | PASSED | |
| D11 | PASSED | NOT SUPPORTED | no menu ID in the reference; Soundbar 10: "Datenstromanzeige" in the German app, an option channel from beta3 on; Manual = 0, Auto = 1, written and checked in the app |
| D12 | NOT TESTED | NOT SUPPORTED | no menu ID in the reference; Soundbar 10, read only: "Slave Display" on = raw 1 |
| D13 | NOT TESTED | NOT TESTED | |
| D14 | NOT TESTED | NOT SUPPORTED | no menu ID in the reference |
| E1 | NOT TESTED | PASSED | mode AUTO: the app worked, `tunnelMode` stayed EXCLUSIVE (the app does not take the connection over), app changes arrived at once as push messages |
| E2 | NOT TESTED | NOT TESTED | does not apply: the binding never lost the connection |
| E3 | NOT TESTED | NOT TESTED | joint test |
| E4 | NOT TESTED | PASSED | 4 min without power: OFFLINE after about 15 s, ONLINE again without intervention, no command; the device switched itself on when power came back |
| E5 | NOT TESTED | NOT TESTED | |
| E6 | NOT TESTED | PASSED (3 h only) | only 3 h instead of 24 h; memory not recorded; auto standby after about 1 h despite polling, no WARN/ERROR |
| E7 | NOT TESTED | NOT TESTED | |
| E8 | NOT TESTED | NOT TESTED | |
| F1 | NOT TESTED | PASSED | test tone via Chromecast: input NET, the binding does not interfere (before the test the Cast part of the device was hung; fine again after disconnecting the device from mains) |
| F2 | NOT TESTED | PASSED | same volume |
| G1 | NOT TESTED | NOT TESTED | optional |

"NOT SUPPORTED" in D2/D4/D11/D12/D14 for the Soundbox 3 comes from the reference, not from an observation. If the
device menu does have the item, please report it.

About block D: if the binding removed a setting (property `settingsUnsupported`), enter NOT SUPPORTED with the note
"removed by the binding" and check whether the device menu has the item.
Important for S1/S2: for every setting check that really **this** setting changes (OSD, app) and not another one –
the binding cannot detect a swapped menu ID by itself.

## After the test

1. Restore the settings to the values noted before the test.
2. `log:set INFO org.openhab.binding.cantonsmart`
3. Delete or keep the test thing.
4. Report the matrix with model and firmware as an issue in the repository.
