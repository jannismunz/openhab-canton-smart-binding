# Channels per device profile (2.0.0-beta3)

Status legend, used in every table of this repository:

| Mark | Meaning |
|---|---|
| **I** | Implemented |
| **T** | Confirmed by automated tests (simulated device, see `docs/TEST_REPORT.md`); for the menu settings this means the menu mechanism with the Soundbar 10 and Soundbox 3 profiles, not a write test of every single setting (e.g. RF channel, LED) |
| **H** | Confirmed on real hardware |
| **–** | Not verified |

A passed build or simulator test does **not** prove that a command works on a real device. The H column names the
models on which a channel was confirmed on hardware (openHAB 5.2.5, see `docs/HARDWARE_TEST.md`): SBX3 = Smart
Soundbox 3 (firmware p15493.7128.060), SB10 = Smart Soundbar 10 (firmware p15493.4290.0). "(read)" means the value was
read and matched the Canton app, but not written.

## Channels on every device

| Channel | Item | R/W | Protocol | Notes | I | T | H |
|---|---|---|---|---|---|---|---|
| `power` | Switch | RW | tunnel 6,1 / 6,2 | ON counts only when the device reports "on" and answers a SOURCE request | ✓ | ✓ | SBX3, SB10 |
| `volume` | Dimmer | RW | tunnel 12,x (hardware inputs), LUCI MID 64 (NET/BT) | % of `maxVolume` on hardware inputs (byte 1 of the answer is the volume limit, not the scale), LUCI 0–100 on NET/BT; SBX3: via LUCI on every input, checked on NET and AUX; SB10: tunnel on HDMI, LUCI on NET | ✓ | ✓ | SBX3, SB10 |
| `mute` | Switch | RW | tunnel 9,x | independent of volume | ✓ | ✓ | SBX3 |
| `input` | String | RW | tunnel 2,2 / 3,x | value = physical input (`HDMI_TV`, `NET`, `SRC_30` …), options from the device; SBX3 checked with NET, BT and AUX, SB10 with HDMI TV and NET | ✓ | ✓ | SBX3, SB10 |
| `physicalSource` | String | R | tunnel 3,2 | e.g. `HDMI TV` | ✓ | ✓ | – |
| `soundMode` | String | RW | tunnel 3,x (play mode byte) | STEREO, MOVIE, MUSIC, NIGHT, PARTY, DISCRETE, PURE; which ones a model accepts is unknown; SBX3 accepts only STEREO | ✓ | ✓ | SBX3 (only STEREO), SB10 (read) |
| `preset` | Number | RW | tunnel 7,2 / 7,3 | only presets the device reports as stored | ✓ | ✓ | – |
| `bass`, `mid`, `treble` | Number | RW | tunnel 4,x | written only if the device reported its EQ range; SBX3 sends dB + range (since beta3), SB10 signed dB | ✓ | ✓ | SBX3, SB10 |
| `btPairing` | Switch | W | tunnel 10,1 | sent once per ON, never repeated | ✓ | ✓ | – |

All commands except `power` need the device switched on; in standby they are refused (logged as WARN).

## Settings channels per model family

The menu IDs come from thecodingdad/ha-canton (worked out from the Canton app by the ha-canton author, see
`docs/PROTOCOL.md`). The reference does not distinguish S1 and S2. A channel is created when the family is known,
removed again if this device does not answer it twice (at least a minute apart) or answers an impossible value, and
written only after a valid read in the same job.

| Channel | Item | Values | SB10 | SB9 | SD100 | SBX3 | C5.1 | A5.1 | I | T | H |
|---|---|---|---|---|---|---|---|---|---|---|---|
| `drc` | Switch | ON/OFF | 19 | 19 | 19 | – | 19 | 19 | ✓ | ✓ | SB10 (read) |
| `voiceClarity` | Switch | ON/OFF | 20 | 21 | 20 | 19 | 20 | 20 | ✓ | ✓ | SBX3, SB10 (read) |
| `sleepTimer` | String | OFF, MIN_15 … MIN_60 | 33 | 33 | 33 | 33 | 33 | 33 | ✓ | ✓ | SBX3, SB10 |
| `cec` | Switch | ON/OFF | 35 | 35 | 35 | – | 35 | 35 | ✓ | ✓ | SB10 (read) |
| `standbyMode` | String | ECO, NETWORK, SIGNAL, MANUAL | 36 | 36 | 36 | 35 | 36 | 36 | ✓ | ✓ | SBX3, SB10 |
| `inputSelection` | String | MANUAL, AUTO | 38 | 38 | 38 | 36 | – | – | ✓ | ✓ | SBX3, SB10 (read) |
| `volumeLimit` | Number | 0–70 | 41 | 42 | 41 | 38 | 40 | 41 | ✓ | ✓ | SBX3, SB10 (read) |
| `touchPanel` | Switch | ON = enabled (reference: device value inverted; SBX3: 1 = enabled) | 44 | – | – | 40 | 45 | 45 | ✓ | ✓ | SBX3, SB10 |
| `ledFlashing` | Switch | ON/OFF | 674 | 690 | 690 | 627 | – | – | ✓ | ✓ | SBX3, SB10 (read) |
| `inputStreamDisplay` | String | MANUAL, AUTO (app: "Datenstromanzeige") | 675 | 691 | 691 | – | – | – | ✓ | ✓ | SB10 |
| `slaveSpeakerDisplay` | Switch | ON/OFF | 676 | 692 | 692 | – | 708 | 708 | ✓ | ✓ | SB10 (read) |
| `rfPower` | String | ECO, MIDDLE, MAX | 67 | 67 | 67 | 66 | 66 | 65 | ✓ | ✓ | SBX3 (read), SB10 (read) |
| `rfChannel` | String | AUTO, 2.4G1 … 5.8G3 | 68 | 68 | 68 | – | 67 | 66 | ✓ | ✓ | SB10 (read) |

Numbers are the menu IDs; "–" means the reference lists no ID for this model, so no channel is created.

Value codes: the column "Values" lists the option keys. The device codes behind them come from the reference and are
used for every model except the Smart Soundbox 3, where they were measured and differ (since beta3): sleep timer
0 = OFF, 1–4 = MIN_15 … MIN_60; standby mode 0 = NETWORK, 1 = ECO, 2 = SIGNAL ("Auto" in the app), 3 = MANUAL;
touch panel 1 = enabled. On a Smart Soundbar 10 (firmware p15493.4290.0) the reference codes are right: sleep timer,
standby mode, touch panel, input stream display (0 = MANUAL, 1 = AUTO) and EQ were read, written and checked in the app.

The reference also lists a subwoofer level (IDs 281/279/281/276/285/285). It is not offered: neither the Soundbar 10
nor the Soundbox 3 app shows such a setting (the Soundbar 10 app shows sub phase, sub stereo and crossover), so what
this ID changes is unknown.

SB10 = Smart Soundbar 10, SB9 = Smart Soundbar 9, SD100 = Smart Sounddeck 100, SBX3 = Smart Soundbox 3,
C5.1 = Smart Connect 5.1, A5.1 = Smart Amp 5.1.

Resulting channel count: Soundbar 10 = 11 + 13, Soundbox 3 = 11 + 8, unknown model = 11 (no setting is ever sent).

## Thing properties

| Property | Source | Example |
|---|---|---|
| `vendor` | fixed | Canton |
| `modelId`, `firmwareVersion`, `usn`, `deviceName` | LSSDP answer of this IP address | Smart Soundbar 10, p15493.4290.0, … |
| `deviceProfile` | model parameter or LSSDP | `SOUNDBAR_10 S2` |
| `generation` | suffix of the model name | S1, S2, unknown |
| `settingsConfirmed` | settings that answered a valid value on this device | `voiceClarity,standbyMode,…` |
| `settingsUnsupported` | settings removed on this device (`<profile>\|<firmware>\|<list>`) | `SOUNDBAR_10\|p15493.4290.0\|cec` |
| `tunnelMode` | connection state | EXCLUSIVE or SHARED |

`settingsUnsupported` is reset when the firmware reported by LSSDP changes or when the model family changes.

## Not implemented (see `docs/LIMITATIONS.md`)

Lip sync / audio delay, channel and subwoofer levels, surround settings, further play modes, power-on
settings other than the standby mode, playback control and metadata.
