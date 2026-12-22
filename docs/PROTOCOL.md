# Canton Smart protocol – comparison and implementation basis (v2.0.0)

Status: 12 Dec 2026. Most statements come from reading the reference source code; those marked [HW] were measured
on a Smart Soundbox 3 (firmware p15493.7128.060) and a Smart Soundbar 10 (firmware p15493.4290.0).
Legend: **[REF]** = taken from a reference implementation, **[V1]** = already used by binding 1.x,
**[ASSUMPTION]** = plausible but not proven, **[HW]** = measured on hardware, **[OPEN]** = not verified yet.

## References

| Project | Commit | License | Use |
|---|---|---|---|
| [MSchenkl/ha-canton-smart-connect](https://github.com/MSchenkl/ha-canton-smart-connect) | basis of 1.x | MIT | frame format, Smart Connect 5.1 captures |
| [thecodingdad/ha-canton](https://github.com/thecodingdad/ha-canton) | `372fa25990b5f6707a8ae85a6115d0ffbeeb7aa5` (27 Nov 2026) | MIT | main reference: command table, LUCI, LSSDP, tunnel sharing, model menu IDs. Author tested only a Smart Soundbar 10 |
| [thecodingdad/uc-intg-canton-smart](https://github.com/thecodingdad/uc-intg-canton-smart) | `04de85f373796ab64ad82369cc381f9035d43254` | MPL-2.0 | read only; its `protocol.py` is a copy of ha-canton, so **no independent confirmation**. No code taken |

No source files were copied verbatim. Version 1.x was a Java port of ha-canton-smart-connect; version 2 re-implements
the documented behaviour with both MIT projects as references (their notices are in `NOTICE`).

## Three interfaces

| Interface | Transport | Purpose | Used by 2.0 |
|---|---|---|---|
| LSSDP | UDP 1800, multicast 239.255.255.250 + broadcast | discovery (`ST: urn:schemas-upnp-org:device:DDMSServer:1`), headers USN, DeviceName, CAST_MODEL, FWVERSION, PORT [REF] | yes, discovery + model detection |
| LUCI | TCP 7777 | registration, tunnel start fallback, volume for NET/BT [REF] (Soundbox 3: on every input [HW]) | yes |
| Tunnel ("FFAA") | TCP 50006 | power, input, EQ, presets, mute, volume (hardware inputs), OSD menu [REF][V1] | yes |

## Tunnel framing [REF][V1 identical]

`FF AA 00 <cmd> <type> <lenHi> <lenLo> <payload>`. Binding 1.x read bytes 2–3 as a 16-bit command; since byte 2 is
always 0 this is the same as ha-canton's `(cmd, type)` pair. Responses are matched by `cmd` only, because the device
may answer with a different `type` [REF].

| cmd,type | Name | Request payload | Response / push payload | 1.x |
|---|---|---|---|---|
| 2,2 | SOURCE_INFO_GET | – | n × `[sourceId, nameId, playMode]` | sent as "STATUS", answer ignored |
| 3,1 | SOURCE_SET | `[sourceId, nameId, playMode]` | push on change, same layout | used as "input+mode" |
| 3,2 | SOURCE_GET | – | `[sourceId, nameId, playMode]` | used |
| 4,1 | EQ_SET | `[treble, mid, bass, range]` signed dB (Soundbox 3: dB + range [HW]) | push on change | used, range fixed 0x0A |
| 4,2 | EQ_GET | – | `[treble, mid, bass, range]` | used |
| 5,1 | MENU_SET | `[menuId (4 byte BE), value]` | push `[menuId, value]` | – |
| 5,2 | MENU_GET | `[menuId (4 byte BE)]` | `[menuId, value]` | – |
| 5,4 | MENU_EXIT | – | – (closes one OSD level) | – |
| 6,1 | STANDBY_SET | `[1=on, 0=standby]` | push on change | used as "power" |
| 6,2 | STANDBY_GET | – | `[1=on, 0=standby]` | used |
| 7,2 | PRESET_GET | – | `[active, s1..s10]`, `s=2` → configured | active only |
| 7,3 | PRESET_RECALL | `[preset, 1]` | push `[preset, 1]` (hardware button) | used |
| 9,1 | MUTE_SET | `[1/0]` | push | – |
| 9,2 | MUTE_GET | – | `[1/0]` | sent as "SETTING_09", answer ignored |
| 10,1 | BT_PAIR | – | – | used |
| 11,2 | – | – | **not in any reference** | sent as "ZONE" → **dropped in 2.0** |
| 12,1 | VOLUME_SET | `[raw]` (ignored by the Soundbox 3 [HW]) | push `[raw, limit]` | used |
| 12,2 | VOLUME_GET | – | `[raw, limit]` | used; byte 1 is the "Max Volume" limit [HW] |
| 1,2 | FIRMWARE | – | unknown | used once → **dropped in 2.0** (firmware comes from LSSDP) |

Physical source IDs [REF]: 1–5 HDMI 1–5, 6 HDMI TV, 7–10 OPT 1–4, 11–12 COAX 1–2, 15–16 AUX 1–2, 20 USB, 21 BT,
22 WIRELESS, 23 NET.
Input name IDs [REF]: 1 unassigned, 2 TV, 3 BDP, 4 SAT, 5 CD, 6 DVD, 7 CAM, 8 REC, 9 PAD, 10 POD, 11 TAB, 12 TUN,
13 DAB, 14 PS, 15 VCR, 16 ATV, 17 PC, 18 AUX, 19 NET, 20 BT.
Play modes [REF]: 1 Stereo, 2 Movie, 3 Music, 4 Night, 5 Party, 6 Discrete, 7 Pure, 8 Movie (second ID).

**Finding about 1.x input codes:** the pairs were `sourceId:nameId`. Seven of the nine Smart Connect captures fit the
reference table exactly (TV = 06:02 = HDMI TV/"TV", BDP = 01:03, SAT = 02:04, PS = 03:0E, CD = 07:05, DVD = 0B:06,
PAD = 0F:09). AUX = 17:12 (source 23 = NET in the reference) and NET = 15:13 (source 21 = BT) do **not** fit.
Either the Smart Connect numbers sources differently or the captures were mislabelled [OPEN]. 2.0 therefore reads the
input list from the device (2,2) instead of using a fixed table.

## Volume

* Hardware inputs: tunnel 12,x, raw 0–70; byte 1 of the answer is reported as maximum (ha-canton uses it as the
  scale) [REF]. On a Soundbox 3 byte 1 followed the "Max Volume" setting (70 → 60) while the scale stayed 70
  (LUCI 20 % = raw 14), so it is the limit [HW]. Since beta3 the scale is `maxVolume` (70).
* Smart Soundbox 3: a tunnel VOLUME_SET (one or two bytes) on AUX was ignored; LUCI MID 64 SET changed the amplifier on
  AUX as well [HW]. The binding uses LUCI for this model on every input.
* NET and BT (nameId 19/20): volume via LUCI MID 64, ASCII number 0–100, pushes on change [REF].
* Mute: tunnel 9,x, independent of volume [REF].
* Volume limit: OSD menu "Max Volume" (0–70), menu ID per model [REF].

## LUCI [REF]

10-byte header. Sent **little-endian** `<H remoteId, B type, H mid, B status, H crc=0, H len>`, received
**big-endian**. Type 1 = GET, 2 = SET. Registration: MID 3, SET, payload = own IP address; the answer must carry
MID 3. Never send MID 4 (deregister) — according to the reference this hangs the device until a power cycle.
Keepalive: MID 42 GET every 30 s. MID 111 (TUNNELING_START, payload "50006") opens the tunnel port but **kicks any
other tunnel client**; send it only if a plain tunnel connect fails.

## Single tunnel client [REF]

The device accepts one tunnel connection; a new client takes the slot and the old connection is closed. Reference
strategy, adopted for 2.0:
* exclusive: hold the tunnel, receive push messages;
* on takeover → shared: short session per command (~200 ms); the binding keeps polling every `refreshInterval` (the
  reference polls every 10 s);
* retry exclusive after 5, 10, 15, 30 min; an exclusive connection that survives 60 s resets the backoff.
* Option `connectionMode=shared` disables the exclusive mode completely (most app-friendly).

## Power and standby

* Power = STANDBY 6,x. 1 = on, 0 = standby [REF][V1].
* Standby modes (menu): ECO, Network, Signal, Manual [REF]. Only **Network** standby can be expected to keep
  TCP reachable; ECO very likely switches the network off [ASSUMPTION][OPEN]. Both test devices answered in Network
  standby [HW]. No Wake-on-LAN is known; 2.0 does not claim one.
* GET polling did not prevent auto-standby: a Soundbox 3 went to standby about 1 h after the last playback while the
  binding polled [HW]. 2.0 polls GETs only.
* After power on, a Soundbox 3 answered tunnel requests at once, but LUCI only about 17 s after the power command
  (single measurements; AirPlay audio sent before that was lost, Chromecast was not timed after a power on); a
  Soundbar 10 sent no answers for about 4 s after confirming power on [HW].

## Model-specific OSD menu IDs [REF; from ha-canton, whose author worked them out from the Canton Android app]

| Setting | Soundbar 10 | Soundbox 3 | Values |
|---|---|---|---|
| DRC | 19 | – | 0/1 |
| Voice clarity | 20 | 19 | 0/1 |
| Sleep timer | 33 | 33 | 0=15, 1=30, 2=45, 3=60 min, 4=off |
| HDMI CEC | 35 | – | 0/1 |
| Standby mode | 36 | 35 | 0 ECO, 1 Network, 2 Signal, 3 Manual |
| Input selection | 38 | 36 | 0 manual, 1 auto |
| Lip sync | 40 | – | 0–200 ms in one byte: **encoding unclear above 127 → not implemented** |
| Max volume | 41 | 38 | 0–70 |
| Touch panel | 44 | 40 | 0 = enabled, 1 = disabled (inverted) |
| LED flashing | 674 | 627 | 0/1 |
| Input stream display | 675 | – | 0/1 |
| Slave speaker display | 676 | – | 0/1 |
| RF power | 67 | 66 | 0 ECO, 3 Middle, 5 Max |
| RF channel | 68 | – | 0 AUTO, 7–15 2.4G1…5.8G3 |
| Subwoofer level | 281 | 276 | −10…+10 (not offered: no such setting in either app, meaning unconfirmed) |

Also known for Soundbar 9, Sounddeck 100, Smart Connect 5.1 and Smart Amp 5.1 (see `ModelProfile.java`).

**Measured on a Smart Soundbar 10** (firmware p15493.4290.0): the IDs and values above were right for the settings
read and written in the hardware test (`docs/HARDWARE_TEST.md`) [HW]; lip sync and the subwoofer IDs are not
understood, and not every setting was written.

**Measured on a Smart Soundbox 3** (firmware p15493.7128.060, 2026-12): the menu IDs above are right, but these values
differ from the reference column and are used for this model since 2.0.0-beta3 [HW]:
sleep timer 0 = off, 1–4 = 15/30/45/60 min; standby mode 0 = Network, 1 = ECO, 2 = Signal (app: "Auto"), 3 = Manual;
touch panel 1 = enabled. EQ (tunnel command 4) is sent as dB + range: with range 6, 0 dB = 6 and +2 dB = 8.
After MENU_SET the device opens its OSD; the reference sends MENU_EXIT 2–3 times with 200 ms gaps.
Menu settings are only offered when the model is known; with an unknown model the binding never sends MENU_SET.

## Hardware results for the former open points

1. Reachability in Network standby: both devices answer; a Soundbox 3 also after more than 2 h in standby [HW].
2. Power on from Network standby: a plain tunnel connect works, MID 111 was not needed; readiness see above [HW].
3. Input list (2,2): Soundbar 10 nine inputs, as in the app; Soundbox 3 AUX 1, NET, BT [HW].
4. VOLUME byte 1 is the "Max Volume" limit; the scale is 70; LUCI 0–100 maps to raw 0–70 [HW].
5. Canton app while the binding holds the tunnel (Soundbox 3): the app works and does not take the tunnel over [HW].
6. Polling does not prevent auto-standby (Soundbox 3) [HW].

Still open: the other models, ECO standby, sound modes and presets on the Soundbar 10, S1/S2 differences.

## Decisions in 2.0.0-beta3

| Topic | Evidence | Decision |
|---|---|---|
| Value codes per model | Soundbox 3 codes measured, differ from the reference; Soundbar 10 matches it [HW] | codes per model in `ModelProfile`; reference codes for all other models |
| EQ encoding | Soundbox 3 sends dB + range [HW] | per model; EQ ignored until the model is known |
| Volume scale | byte 1 follows "Max Volume" [HW] | scale = `maxVolume` (70) |
| Soundbox 3 volume | tunnel SET ignored on AUX, LUCI works [HW] | LUCI on every input for this model |
| Subwoofer level | no such setting in either app [HW] | not offered |
| Input stream display | the app shows Auto/Manual; Soundbar 10: 1 = Auto [HW] | String channel `AUTO`/`MANUAL` |
| Busy device after power on | Soundbar 10 silent for about 4 s [HW] | a command without answer is tried once more after 5 s |


## Decisions in 2.0.0-beta2

| Topic | Evidence | Decision |
|---|---|---|
| LUCI volume scale on NET/BT | ha-canton `__init__.py` sets `volume_max = 100` for NET/BT and 70 otherwise [REF] | LUCI 0–100 %, tunnel 0–scale; never converted into each other |
| Push messages | ha-canton handles pushes of SOURCE_SET, EQ_SET, STANDBY_SET, PRESET_RECALL, MENU_SET, MUTE_SET, VOLUME_SET [REF] | applied as confirmed values; a STANDBY push to "on" triggers a full read |
| Menu value encoding | ha-canton reads every menu value as a signed byte (`val - 256` above 127) and writes `value & 0xFF` [REF] | signed byte for all implemented settings (all within −10..70) |
| Lip sync (Soundbar 10 ID 40, 0–200 ms in the reference) | the signed read gives negative values above 127 ms; unit (ms or steps) undocumented | **not implemented** |
| Firmware | LSSDP `FWVERSION` [REF]; LUCI MID 5 only listed as a constant, never used in the reference | LSSDP only |
| Generations S1/S2 | no reference distinguishes them | family table for both; settings confirmed per device by reading (see `docs/GENERATIONS.md`) |
| Tunnel checksum | the frame has none [REF][V1] | header, length and value plausibility are validated |
| LUCI CRC | header field, sent as 0 and not checked by the reference [REF] | same |
| Readiness after power on | not documented | STANDBY reports on **and** SOURCE GET answers [ASSUMPTION]; confirmed on both test devices, but see the busy phase of the Soundbar 10 [HW] |
| Repeating STANDBY ON | the payload is an absolute state, so repeating it cannot toggle [REF layout] | at most one resend per connection; a reconnect after a connection error can send it again |
| MID 111 tunnel start | kicks other tunnel clients [REF] | only during a user power command after a failed connect |
