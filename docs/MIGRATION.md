# Migration

There is no automatic migration. Things are not changed by the binding; thing type `cantonsmart:device`, channel IDs
and item types of 1.x are kept. What changes is the **behaviour** and some **state values**.

## Before you start

1. Note the bundle ID: `bundle:list | grep canton`.
2. Remove the old JAR from `addons/`. If the old version was installed with `bundle:install`, also run
   `bundle:uninstall <id>`. Only then add the new JAR. `bundle:list | grep canton` must show exactly one bundle:
   two versions fight for the single control connection of the device.
3. Things, items and links stay as they are.

## From 1.1.0 to 2.0.0-beta2

### State values that change

| Channel | 1.1.0 | 2.0.0-beta2 | What to do |
|---|---|---|---|
| `input` | input name: `TV`, `BDP`, `SAT`, `PS`, `CD`, `DVD`, `PAD`, `AUX`, `NET` or raw `1A:07` | physical input: `HDMI_TV`, `HDMI_1`, `OPT_1`, `AUX_1`, `NET`, `BT`, unknown inputs `SRC_<id>` | change rules, widgets, maps and sitemaps that compare with the old values |
| all channels | kept their value when the device was unreachable | `UNDEF` after two failed attempts (thing OFFLINE) | rules that react on every change: ignore `UNDEF` |
| `volume` | always tunnel scale | on `NET`/`BT` the LUCI volume (0–100), otherwise tunnel scale | the value can change when the input changes; the binding never writes a volume because of that |
| `soundMode` | STEREO, MOVIE, MUSIC | additionally NIGHT, PARTY, DISCRETE, PURE | – |
| `preset` | last recalled preset | active preset as reported by the device, `UNDEF` if none | – |

### Commands that still work

| Command | 1.1.0 meaning | 2.0.0-beta2 |
|---|---|---|
| `input` = `TV` | HDMI TV | input named TV on the device; if no input is named TV: `HDMI_TV` (if present) |
| `input` = `AUX` | 17:12 (capture of a Connect 5.1) | input named AUX; otherwise `AUX_1`/`AUX_2` if exactly one exists |
| `input` = `NET` | 15:13 | always the physical source 0x17 (`NET`); the name set on the device is not used for it, and a device without source 0x17 refuses the command (WARN) (Smart Connect 5.1: the 1.x captures 17:12 = AUX and 15:13 = NET contradict the current input table, where source 0x17 is NET; check `input` after upgrading before rules switch to NET or AUX) |
| `input` = `BDP`, `SAT`, `PS`, `CD`, `DVD`, `PAD` | fixed codes | only if an input carries this name on the device |
| `input` = raw `SS:NN` | any code was sent | only if the device reports source `SS`; the name ID is taken from the device |
| `bass` etc. outside the range | clamped | refused (WARN) |

### New channels and properties

Channels `mute`, `physicalSource` and the settings channels of the model (see `docs/CHANNELS.md`) appear
automatically. Properties `deviceProfile`, `generation`, `settingsConfirmed`, `settingsUnsupported`, `tunnelMode`.
The property `protocolFirmware` is gone.

### New behaviour

* Commands other than `power` are refused while the device is in standby. Switch it on first; commands sent right
  after `power` ON wait until the device is ready. If power on fails, they are discarded.
* The thing is ONLINE with the description "Standby" while the device answers in standby.
* `maxVolume` is now limited to 1–100 and is only a fallback scale (since beta3 it is always the scale, see below).

## From 2.0.0-beta2 to 2.0.0-beta3

| Area | beta2 | beta3 |
|---|---|---|
| Smart Soundbox 3 settings | reference value codes (wrong on this model) | measured codes: sleep timer 0 = OFF, standby mode 0 = NETWORK / 1 = ECO, touch panel 1 = ON |
| Smart Soundbox 3 EQ | raw value shown as dB, frames above the range dropped | dB + range decoded and written |
| `inputStreamDisplay` | Switch | String `AUTO` / `MANUAL`: change the item type |
| `subwooferLevel` | Number channel | removed: delete the item or its link |
| `volume` on hardware inputs | % of byte 1 of the device answer, else `maxVolume` | always % of `maxVolume` (byte 1 is the volume limit) |
| Smart Soundbox 3 volume | tunnel on hardware inputs (ignored by the device) | LUCI on every input |
| EQ before the model is known | decoded with the reference encoding | ignored until the model is detected |
| Command without answer right after power on | counted as failure, could set the thing OFFLINE | tried once more after 5 s |

On a Soundbox 3 check `standbyMode` after the upgrade: with beta2 a command NETWORK set the device to ECO.
A thing created with beta2 still lists the removed `subwooferLevel` channel. openHAB then waits 120 s for its channel
type before it starts the thing once (WARN "Channel types ... are missing"); the binding then removes the channel.
This happens only on the first start after the upgrade. The `inputStreamDisplay` channel is recreated as a String
channel on that start; its link stays, but the linked item must be a String item.

## From 2.0.0-beta1 to 2.0.0-beta2

| Area | beta1 | beta2 |
|---|---|---|
| ONLINE | after any finished job, even without answer | only after a valid answer of the device |
| OFFLINE | at the first failure, values kept | after two consecutive failures, values `UNDEF` |
| Power on fails | following commands ran anyway | following commands are discarded |
| Commands in standby | sent | refused |
| Polling in standby | all values | power state only; LUCI connection closed |
| Settings refresh | every 20th poll (10 min at 30 s) | new parameter `settingsRefreshInterval`, default 120 s, and after every power on |
| Unsupported settings | channel stayed, polled forever | channel removed, stored in `settingsUnsupported` |
| Model name "… S2" | unknown model, no settings | recognised as family, generation as property |
| EQ range missing | range 10 assumed | no write |
| Raw input codes | any code sent | only codes the device reports |
| LUCI tunnel start (MID 111) | also during polling | only during a user power command |

Nothing has to be changed in the thing configuration. Optional: set `settingsRefreshInterval`.

## Rollback

1. Remove `org.openhab.binding.cantonsmart-2.0.0-beta3.jar` from `addons/`, check with `bundle:list | grep canton`
   that it is gone (`bundle:uninstall <id>` if needed).
2. Put the previous JAR back (beta2, beta1 or 1.1.0).
3. Things and items stay. Channels that the older version does not know disappear; their links become orphaned and
   work again after an upgrade. The properties added since beta2 are harmless. Going back to beta2 brings back the
   wrong Soundbox 3 value codes and `inputStreamDisplay` as a Switch.
4. Rules changed for the new `input` values must be changed back when going back to 1.x.
