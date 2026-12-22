# Canton Smart Binding for openHAB

Local control of **Canton Smart** soundbars and speakers: power on from standby, input selection, volume, mute,
sound mode, EQ, presets and the settings of the device menu. No cloud.

> **Beta (2.0.0-beta3).** Tested on a Smart Soundbox 3 and a Smart Soundbar 10 with openHAB 5.2.5. Four further
> models are implemented from the protocol reference but not tested (see *Supported models*). Requires openHAB 5.2 or
> 5.3 (Java 21); 5.3 was checked with 5.3.0.RC1, not yet on hardware (see `docs/TEST_REPORT.md`).

> Community binding by Jannis Munz. Not part of the openHAB project, not affiliated with or endorsed by the openHAB
> project or the openHAB Foundation, and not affiliated with, endorsed or supported by Canton Elektronik GmbH + Co. KG.
> "Canton" and "Canton Smart" are trademarks of their owner.

I wrote this binding together with the AI coding assistant Claude Code (Anthropic). I set the requirements and design
decisions, reviewed the changes and tested the binding on my own devices. It has automated tests against a protocol
simulator. It has not been reviewed by the openHAB maintainers.

## Installation

Install it from the add-on store (Community Marketplace) or put the JAR from the
[releases](https://github.com/jannismunz/openhab-canton-smart-binding/releases) into the `addons` folder.

Install only one copy: `bundle:list | grep -i canton` must show exactly one bundle. The device accepts only one control
connection, and two copies of the binding would take it from each other.

Building from source: `OPENHAB_DIST=/path/to/openhab-5.2.x ./build.sh` (JDK 21; runs all automated tests).

## What the binding does and does not do

* It is a **remote control**: it switches the device on and off, selects inputs and changes volume and settings.
* It is **not an audio sink** and plays no sound. For music, announcements and alarms keep using Chromecast or AirPlay.
* Values in openHAB change only when **the device confirms them**. If the device refuses a command or does not answer,
  the item returns to the last confirmed value.
* Initialising the thing, discovery and an openHAB restart only **read** from the device. They never switch it on and
  never change input, volume or settings.
* A device in standby is `ONLINE: Standby` with `power` OFF. A device that does not answer twice in a row is OFFLINE
  and its channels are `UNDEF` (except `btPairing`).

## Supported models

| Model | Basic control | Menu settings | Tested |
|---|---|---|---|
| Smart Soundbar 10 | yes | up to 13 settings | on hardware, firmware p15493.4290.0: power, inputs, volume on HDMI and NET, EQ, settings |
| Smart Soundbox 3 | yes | up to 8 settings | on hardware, firmware p15493.7128.060: power, inputs, volume, mute, EQ, settings, mains loss, Canton app and Chromecast alongside |
| Smart Soundbar 9, Smart Sounddeck 100, Smart Connect 5.1, Smart Amp 5.1 | expected, not tested | model table from the reference | no |
| Unknown model | yes, EQ read only | none | – |

The model table and the menu IDs come from the reference implementation
[thecodingdad/ha-canton](https://github.com/thecodingdad/ha-canton), whose author tested it on a Smart Soundbar 10.
Value codes and the EQ encoding can differ per model: on the Soundbox 3 they differ from the reference and were
measured on the device (see `docs/CHANNELS.md`). Only the firmware versions listed above were tested. S1 and S2
generations: see `docs/GENERATIONS.md`.

**Other models:** if you have another Canton Smart device, I would like to add it. Please open an issue with the
model and firmware (thing properties `modelId` and `firmwareVersion`) and say which settings show the same values as
the Canton app. Part A of `docs/HARDWARE_TEST.md` only reads and changes nothing on the device. A TRACE log helps; it
contains the device's IP address, name and USN, so remove them before posting it.

## Discovery

The binding searches the local network via LSSDP (UDP 1800, multicast 239.255.255.250 and broadcast) every 10
minutes and on a manual scan. Only Canton devices are added to the inbox. The thing ID comes from the device's unique
ID (USN), so a new IP address does not create a second inbox entry.

Discovery needs LSSDP multicast or broadcast between openHAB and the device; in a virtual machine use a bridged network
interface. If discovery finds nothing, add the thing manually with its IP address.

## Thing configuration

Thing type `cantonsmart:device`.

| Parameter | Default | Description |
|---|---|---|
| `host` | – | IP address or hostname (required). Give the device a fixed DHCP lease. |
| `model` | empty | Device model, e.g. `Smart Soundbox 3` or `Smart Soundbar 10 S2`. Empty: detected via LSSDP; while the device does not answer, the lookup is repeated every minute, and after three lookups without an answer from a reachable device the generic profile is used. Menu settings are only offered for a known model. |
| `connectionMode` | `AUTO` | `AUTO`: keeps the control connection open while no other controller needs it. `SHARED`: always short sessions. |
| `refreshInterval` | 30 s | Interval for reading the device state (in standby only the power state). |
| `settingsRefreshInterval` | 120 s | Interval for reading settings, input list and presets while the device is on (advanced). |
| `powerOnTimeout` | 15 s | How long to wait for the device to confirm power on or off. Commands sent meanwhile run afterwards (a newer command for the same channel replaces a waiting one). If power on is not confirmed in time, they are discarded; a power command sent meanwhile is kept. |
| `maxVolume` | 70 | Volume scale on hardware inputs: the raw value that equals 100 % (the devices use 0–70). On `NET` and `BT` the channel is the device's network volume in % and this parameter does not apply. **Not a volume limit**, see channel `volumeLimit`. |
| `port` | 50006 | Control tunnel port (advanced). |
| `luciPort` | 7777 | LUCI port (advanced). |

**Set `model` only to the exact model of your device, or leave it empty.** Settings use model specific menu IDs: ID 35
is HDMI CEC on a Soundbar 10 but the standby mode on a Soundbox 3. If the device reports a different known model, the
binding writes no settings and no EQ and logs a WARN. This check does not help if the device does not answer the model
lookup, reports an unknown model or another generation of the same model: then the configured model is used as it is.

## Channels

### All models

| Channel | Item type | R/W | Description |
|---|---|---|---|
| `power` | Switch | RW | ON wakes the device from standby, OFF puts it into standby. |
| `volume` | Dimmer | RW | Volume in %. INCREASE/DECREASE change it by one step. OFF on this channel mutes, ON unmutes. |
| `mute` | Switch | RW | ON mutes, OFF unmutes. |
| `input` | String | RW | Active physical input, e.g. `HDMI_TV`, `HDMI_1`, `OPT_1`, `NET`, `BT`; unknown inputs `SRC_<id>`. The options are the inputs the device reports, with the names set on the device (e.g. "HDMI 1 (BDP)"). Commands also accept these names if they are unique. |
| `physicalSource` | String | R | Physical connection of the active input, e.g. `HDMI TV`. |
| `soundMode` | String | RW | `STEREO`, `MOVIE`, `MUSIC`, `NIGHT`, `PARTY`, `DISCRETE`, `PURE`. Not every model accepts every mode; a refused mode is logged. |
| `preset` | Number | RW | Recalls a preset 1–10 stored on the device. Only presets configured on the device are accepted. |
| `bass` / `mid` / `treble` | Number | RW | EQ −10 … +10 dB. Values outside the range the device reports are refused. Written only for a known model. |
| `btPairing` | Switch | W | ON starts Bluetooth pairing once, then the channel returns to OFF (advanced). |

All commands except `power` need the device switched on; in standby they are refused and logged.

### Menu settings (only when the model is known)

| Channel | Item type | Soundbar 10 | Soundbox 3 | Values |
|---|---|---|---|---|
| `voiceClarity` | Switch | ✓ | ✓ | ON/OFF |
| `drc` | Switch | ✓ | – | dynamic range compression |
| `sleepTimer` | String | ✓ | ✓ | `OFF`, `MIN_15`, `MIN_30`, `MIN_45`, `MIN_60` |
| `cec` | Switch | ✓ | – | HDMI CEC |
| `standbyMode` | String | ✓ | ✓ | `ECO`, `NETWORK`, `SIGNAL` ("Auto" in the app), `MANUAL`; see *Standby* |
| `inputSelection` | String | ✓ | ✓ | `MANUAL`, `AUTO` |
| `volumeLimit` | Number | ✓ | ✓ | maximum volume 0–70 (raw) |
| `touchPanel` | Switch | ✓ | ✓ | ON = touch keys enabled |
| `ledFlashing` | Switch | ✓ | ✓ | |
| `inputStreamDisplay` | String | ✓ | – | `AUTO`, `MANUAL` |
| `slaveSpeakerDisplay` | Switch | ✓ | – | |
| `rfPower` | String | ✓ | ✓ | `ECO`, `MIDDLE`, `MAX` (wireless surround) |
| `rfChannel` | String | ✓ | – | `AUTO`, `2.4G1` … `5.8G3` |

A setting changes only on an explicit command, and only after the device reported a valid current value for it. The
device briefly opens its on-screen menu; the binding closes it and reads the value back. A setting the device does not
answer is removed and listed in the property `settingsUnsupported`. Lip sync and the subwoofer level are not supported
(see `docs/LIMITATIONS.md`). Menu IDs and value codes per model: `docs/CHANNELS.md`.

### Thing properties

`usn`, `deviceName`, `modelId`, `firmwareVersion`, `deviceProfile`, `generation`, `settingsConfirmed`,
`settingsUnsupported` and `tunnelMode` (`EXCLUSIVE` or `SHARED`).

## Standby (important)

Power on over the network only works if the device keeps its network active in standby: set its standby mode to
**Network**. In **ECO** standby the device very likely cannot be woken by openHAB. The binding never changes the
standby mode by itself. There is no Wake-on-LAN.

After power ON the binding waits up to `powerOnTimeout` for the confirmation; commands sent meanwhile run afterwards,
in order. The streaming part of the device needs longer: on a Soundbox 3 it was ready about 17 s after the power
command, while the binding reported "on" after about 5 s (single measurements; AirPlay audio sent earlier was lost).
Wait before starting a stream or an announcement.

## Canton app, Chromecast and AirPlay

* The device accepts **one** control connection at a time; a new client takes it over. In `AUTO` mode the binding
  keeps the connection while nobody else needs it and switches to short sessions when another controller takes over
  (property `tunnelMode`). In `SHARED` mode it always uses short sessions. App and binding can briefly interrupt each
  other. On a Soundbox 3 in `AUTO` mode the app kept working and the binding received every app change at once; other
  models were not tested.
* A device switched off at the mains looks like a takeover; the binding then uses short sessions for a while.
* The binding does not control Chromecast or AirPlay. When a cast starts, the device usually switches to `NET` by
  itself; the binding never switches back. On a Soundbox 3 a running cast was not disturbed.
* The device keeps one volume per input, so `volume` changes with the input. The binding never sets a volume by
  itself, also not on power on.

## Example (YAML, openHAB 5.x)

```yaml
version: 1

things:
  cantonsmart:device:speaker1:
    label: Canton Smart Soundbox 3
    config:
      host: 192.168.1.60
      model: Smart Soundbox 3

items:
  Speaker_Power:
    type: Switch
    label: Speaker Power
    channel: cantonsmart:device:speaker1:power
  Speaker_Volume:
    type: Dimmer
    label: Speaker Volume
    channel: cantonsmart:device:speaker1:volume
  Speaker_Input:
    type: String
    label: Speaker Input
    channel: cantonsmart:device:speaker1:input
```

Do not set `autoupdate` on these items: the channels already veto automatic updates, so the item always shows the
confirmed device state.

## Upgrading

Remove the old JAR **before** adding the new one, then check `bundle:list`. Changes per version: `CHANGELOG.md`;
changed channel values since 1.x: `docs/MIGRATION.md`.

## Troubleshooting

```
nc -zv -w 3 <ip> 50006                            # control tunnel reachable?
nc -zv -w 3 <ip> 7777                             # LUCI reachable?
log:set DEBUG org.openhab.binding.cantonsmart     # commands and confirmations
log:set TRACE org.openhab.binding.cantonsmart     # every message (tunnel frames in hex)
log:set INFO  org.openhab.binding.cantonsmart     # back to normal
```

* `OFFLINE (COMMUNICATION_ERROR)`: check both ports. If it happens only in standby, the standby mode is probably
  `ECO`: set it to `NETWORK`.
* Power ON not confirmed (WARN "did not confirm power ON"): check whether the device switches on with its remote, and
  raise `powerOnTimeout` if it needs longer.
* Settings channels missing: set `model`, check the property `settingsUnsupported`.
* Commands do nothing and the log says "ignored: the device is in standby": switch `power` ON first.

Traces contain the device's IP address, name and USN. Remove them before sharing a log.

## Privacy

The binding has no cloud backend and no telemetry; nothing is sent to Canton or any cloud service. It connects to the
configured device address and sends local LSSDP discovery requests (multicast 239.255.255.250 and broadcast, UDP 1800),
also for things added by hand. LUCI registration sends the local IP address of the openHAB host to the device. The
device protocol is not encrypted: use it in a trusted network only. Logs may contain network addresses, device
identifiers, names and protocol payloads (TRACE); review and redact them before sharing.

## Credits and license

Copyright (c) 2026 Jannis Munz, licensed under the Eclipse Public License 2.0 (`LICENSE`).

Use at your own risk: to the extent permitted by applicable law, the binding is provided as is, without any warranty
(see `LICENSE`, sections 5 and 6).

Credits, with thanks:

* [thecodingdad/ha-canton](https://github.com/thecodingdad/ha-canton) (MIT, Copyright (c) 2026 thecodingdad):
  tunnel command table, LUCI, LSSDP, tunnel sharing and the menu IDs per model.
* [MSchenkl/ha-canton-smart-connect](https://github.com/MSchenkl/ha-canton-smart-connect) (MIT, Copyright (c) 2026
  Mark Schenkl): frame layout and the input captures of version 1.x; version 1.x of this binding was a port of it.

Their license texts are in `NOTICE`, which is also packed into the JAR. Version 2 re-implements the protocol with these
projects as references; no source files were copied verbatim (see `docs/PROTOCOL.md`). "Canton" is a trademark of
Canton Elektronik GmbH + Co. KG. Chromecast is a trademark of Google LLC, AirPlay of Apple Inc.; other names are
trademarks of their respective owners and are only used to describe compatibility.
