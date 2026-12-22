# S1 and S2 generations

## What is known

* Canton sells some Smart models in two generations, e.g. "Smart Soundbar 10 S2". The two test devices report
  `CAST_MODEL` "Smart Soundbox 3" and "Smart Soundbar 10" without a generation; whether an S2 device adds one is
  unknown.
* The protocol reference thecodingdad/ha-canton has one menu-ID table per model and no notion of generations. Its
  author tested one Smart Soundbar 10; the generation of that device is not documented.
* No source available to this project lists differences between S1 and S2 in the tunnel or LUCI protocol.

Consequence: every difference between S1 and S2 listed below is **possible but unverified**. Differences between
models are real: the Soundbox 3 uses other value codes than the reference (see `docs/CHANNELS.md`). The binding
reduces the risk of wrong writes (valid current value before every write, no settings or EQ while configured and
detected model disagree), but it cannot detect a menu ID that has another meaning with a plausible value (see below).

## How the binding handles generations

| Aspect | Behaviour | Status |
|---|---|---|
| Model name | "Canton Smart Soundbar 10", "Smart Soundbar 10 S2", "smart soundbox 3 (s1)", "Soundbar 10 Gen 2" … are all accepted; family and generation are separated | I, T |
| Menu IDs | taken from the family; the generation does not change them because nothing else is known | I |
| Each setting | channel created for the family; removed if this device does not answer it in two passes at least a minute apart or answers an impossible value | I, T |
| Writing a setting | only after a valid read of the same setting in the same job; after the write the value is read back | I, T |
| Unknown generation (S3 …) | treated like the family, property `generation` = OTHER | I, T |
| Firmware | read from LSSDP (`FWVERSION`) into `firmwareVersion`; a new firmware clears the list of unsupported settings so they are probed again | I (no automated test: needs LSSDP) |
| Manual model | the `model` parameter accepts free text, e.g. "Smart Soundbar 10 S2"; it wins over the detected model (a mismatch is logged) | I, T (parsing); I (mismatch log) |

## Possible differences to check on hardware

| Possible difference | Effect if it exists | Protection in the binding |
|---|---|---|
| Menu ID missing on one generation | no answer | channel removed after two missing answers |
| Menu ID with another meaning | value read and shown for the wrong setting; a write changes the other setting | only partly: an impossible value removes the channel; a plausible value cannot be detected → **hardware test D** |
| Different value ranges (e.g. volume limit) | refused writes or wrong display | Java range check, readback after every write |
| Different input lists | other inputs | the input list always comes from the device |
| Different volume scale | wrong % mapping | `maxVolume` (default 70, measured on both test devices) |
| Network standby behaviour | power on not possible | documented; `standbyMode` channel |

Please report the `CAST_MODEL` and firmware your devices show (thing properties `modelId` and `firmwareVersion`)
and, if you know it, the generation from the type plate, together with the results of `docs/HARDWARE_TEST.md`.
