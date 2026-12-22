# Test report

## 2.0.0-beta3

Date: 2026-12-12. Environment: openHAB 5.2.5 (official distribution), OpenJDK 21; hardware tests with a Smart
Soundbox 3 (firmware p15493.7128.060) and a Smart Soundbar 10 (firmware p15493.4290.0).

### Build

| Check | Result |
|---|---|
| Compile (`javac --release 21 -Xlint:all -Werror`) | passed, no warnings |
| Bundle manifest | `Bundle-Version 2.0.0.beta3`, imports only `org.openhab.core.*` `[5.2,5.4)` and `org.slf4j` |
| Declarative services | 3 components (handler factory, discovery, state description provider) |
| Bundle contents | no openHAB or SLF4J classes; `LICENSE` and `NOTICE` in `META-INF` |
| Reproducible JAR | two builds of the same commit give the same SHA-256 |

### Published artifact (2026-12-22)

`org.openhab.binding.cantonsmart-2.0.0-beta3.jar`, SHA-256
`9b672097353680caf8e42d0c7f8d529c7173d0e5fee94ede0fc859a1d25831bb`, built by `build.sh` from the commit that adds
this section (openjdk version "21.0.13.1" 2026-11-17, against openHAB 5.2.5, `-Werror`, 433 checks passed, no network). The openHAB 5.3 checks below
were run with exactly this build. The hardware tests of 2026-12-07 to 2026-12-12 used earlier builds of 2.0.0-beta2
and beta3; on 2026-12-22 the main functions were checked again on a Soundbox 3 with this build (see
`docs/HARDWARE_TEST.md`). The SHA-256 changes only with code, resources, `NOTICE`, `LICENSE` or `MANIFEST.MF`.

### openHAB 5.3 (checked 2026-12-22 with 5.3.0.RC1)

openHAB 5.3.0 was not released yet; 5.3.0.RC1 (2026-12-18) was used. API jars from the openHAB milestone repository
(SHA-1 checked), distribution `openhab-5.3.0.RC1.tar.gz` from GitHub (SHA-256 checked). All runs without network.

| Check | Result |
|---|---|
| Packages exported by 5.3.0.RC1 | `org.openhab.core.*` version 5.3.0, Java 21; the bundle imports `[5.2,5.4)` |
| Classes built against 5.2.5 (the content of the published JAR) run on the 5.3.0.RC1 API jars | all 433 checks passed |
| Every reference of the bundle into `org.openhab.core` (83 classes, methods, fields) | present in 5.3.0.RC1 with the same signature |
| Source compiled against 5.3.0.RC1 (separate run without `-Werror`; `build.sh` builds against 5.2.5 with `-Werror`) | compiles; 3 warnings: `updateStatus(status, detail, description)` deprecated for removal (replacements do not exist in 5.2) |
| Jetty 12 / Jakarta EE 10 | not affected: the bundle imports only `org.openhab.core.*` and `org.slf4j`, no Jetty, servlet or `javax` |
| openHAB 5.3.0.RC1 instance with the release JAR in `addons` and the protocol simulator (Soundbox 3) | bundle `Active`; thing ONLINE 32 s after start; volume 25 reached the simulator via LUCI, item 25; power OFF reached the simulator, thing `ONLINE: Standby`; no WARN/ERROR of the binding, no resolution errors |

Not done on 5.3: a test with real hardware.

### Automated tests: 433 checks, all passed

2026-12-22, before publication: an independent review (OpenAI Codex, static) found five ways a write could go wrong
and test runs that sent LSSDP packets into the LAN. Each fix got a test first that failed for the reported reason:
setting command encoded with the model valid when it runs (NETWORK was written as ECO), no settings or EQ while
configured and detected model disagree (CEC changed the standby mode), writes only after a valid current answer (EQ
wrote old band values), OFF kept during a long power on (was dropped), no EQ write for an unknown model (0 dB was
written as −6 dB). Two follow-up reviews found further paths of the same kind, fixed the same way: a volume step
from an old volume, an input from an old input list, a setting right after the start or during a slow model check,
a power on confirmed by a rejected input answer. The handler tests now use a simulated LSSDP lookup.

Known: "unreachable device raises IOException" failed once in 10 full runs on 2026-12-22 (see `CHANGELOG.md`).

New since beta2, each written before the fix and failing without it: Soundbox 3 value codes, EQ encoding and volume
via LUCI, volume scale from `maxVolume`, EQ ignored while the model is unknown, repeated model lookup, channels kept
while the model is detected, missed setting answers only counted a minute apart, commands kept during a slow power on,
a busy device after power on, scheduled retries, upgrade of a beta2 thing (retired channel, changed item type), a held
connection surviving one missing answer, the queue surviving an Error, locale independent LSSDP headers.

Known: the check "unreachable device raises IOException" failed once in 5 full runs and passed in 32 further runs
(see `CHANGELOG.md`).

### Hardware

Results per test case: `docs/HARDWARE_TEST.md`; summary: `docs/LIMITATIONS.md`.

### Definition of Done

| Item | Status |
|---|---|
| Build against openHAB 5.2.x | done (5.2.5) |
| Checked against openHAB 5.3 | done (5.3.0.RC1, see below) |
| Review before publication (2026-12-22) | independent static review (OpenAI Codex) plus two follow-up reviews; findings fixed with tests or documented (see `CHANGELOG.md`); the findings of the second follow-up were fixed without a further review |
| Soundbox 3 verified on hardware | done, except A4, B6, C1, C7, C11, D13, E2, E3, E5, E7, E8, G1 (E6 3 h instead of 24 h) |
| Soundbar 10 verified on hardware | done for power, inputs, volume, EQ and the settings that differ per model; the rest of the matrix is open |
| Documentation | done |
| Marketplace | forum post prepared (`MARKETPLACE.md`), publication open |

## 2.0.0-beta2 (historical, without hardware)

Date: 2026-12-03. Environment: sandbox, openHAB 5.2.5 (official distribution), OpenJDK 21. **No real Canton
device was available.** Every result below shows the binding logic against a protocol simulator; none of it proves
that a command works on a Soundbar 10 or Soundbox 3.

### 1 Build

`bash build.sh` compiles with `javac --release 21 -Xlint:all -Werror` against the openHAB 5.2.5 API jars, runs all
tests, packages the JAR with a fixed timestamp and checks that no openHAB or SLF4J class is bundled.

| Check | Result |
|---|---|
| Compile, no warnings | passed |
| Bundle manifest | `Bundle-Version 2.0.0.beta2`, imports only `org.openhab.core.*` `[5.2,5.3)` and `org.slf4j` |
| Declarative services | 3 components (handler factory, discovery, state description provider) |
| `thing-types.xml` | valid against the openHAB 5.2 XSD |
| Reproducible JAR | two builds of the same commit give the same SHA-256 |

### 2 Automated tests: 328 checks, all passed (two full runs)

| Group | What is shown |
|---|---|
| Protocol | frame codec incl. the 38 ported 1.x checks; stream decoder with resync; input resolution (device list only, 1.x fallbacks, duplicates, raw codes, unknown codes); model parsing of 16 names incl. S1/S2, Canton prefix, Gen 2, unknown; device state validation (EQ without range not guessed, reset) |
| Queue and tunnel | serial queue (order, coalescing, max age, bound), **discard of dependent commands after a failed power on while a later OFF still runs**, tunnel client, exclusive/shared sharing with back-off, **tunnel start via LUCI only for user commands, never while polling** |
| Handler | read-only start in standby (power state only) and while on; 14/9 setting channels; ON → input → volume order; read-modify-write; refused sound mode; power ordering; offline/reconnect; Canton app takeover; settings, presets, pairing; dispose during a running job; two devices |
| Regression (beta1 review) | see table 3 |

### 3 Regression tests for the review findings

| Finding | Test | Result |
|---|---|---|
| 1 ONLINE without valid answer | TCP accepted, no answer → never ONLINE, OFFLINE "no valid answer" after the second attempt | passed |
| 1 Debounce | one failed poll → stays ONLINE, values kept | passed |
| 1 Stale values | unreachable → OFFLINE after 2 failures, all channels UNDEF | passed |
| 1 Full sync after reconnect | value changed while away and settings re-read after reconnect, no command sent | passed |
| 1 Unsupported setting does not set OFFLINE | missing menu answers → thing stays ONLINE | passed |
| 2 Power timeout | device never confirms: ON sent twice at most, input/volume/mute discarded, volume untouched, no endless retries, later OFF processed | passed |
| 2 Delayed confirmation | 3 s wake-up: input and volume after confirmation, no resend | passed |
| 2 Lost ON | first ON ignored: one resend, input follows | passed |
| 2 Commands in standby | input, volume, setting refused, nothing written, device not woken | passed |
| 3 Model names S1/S2 | parsing table; handler with "Canton Smart Soundbar 10 S2" and "smart soundbox 3 s1" | passed |
| 3 Capabilities from answers | setting without answer removed after two passes, impossible value removed at once, stored in property, not offered after reinit, never written | passed |
| 4 Dynamic inputs | options only from the device; renamed input found by new name, old name refused; duplicate name refused; unreported raw code not sent; unknown code SRC_30 usable and shown; Soundbox without HDMI; 1.x AUX/NET | passed |
| 5 Settings refresh | settings read at start (if on), after power on (push from the remote) and on REFRESH; not in standby | passed |
| 6 Volume paths | scale reported by the device (50) used; NET shows LUCI volume; input change writes no volume; mute independent of volume 0 | passed |
| 7 Broken streams | answers byte by byte; junk bytes, broken header and unsolicited pushes in the same TCP packet | passed |
| 8 Missing values | EQ without range byte not written; preset not stored not recalled; invalid sound mode, volume 140, bass 99, subwoofer 11, sleep timer MIN_90 refused before sending | passed |
| 7 Dispose during commands | waiting command of a disposed session not executed, no publication, no threads left | passed |
| Two devices | one hanging device does not block the other | passed |

### 4 openHAB 5.2.5 instance with two simulated devices

| Check | Result |
|---|---|
| beta1 JAR removed, beta2 added, openHAB started | one bundle, `Active`, 2.0.0.beta2 |
| DS components | all three active |
| Devices in standby | both things `ONLINE: Standby`, only power state read, 0 write frames |
| Model "Canton Smart Soundbox 3 S2" | properties `deviceProfile = SOUNDBOX_3 S2`, `generation = S2` |
| Input command while in standby | refused with WARN, 0 frames written |
| Power ON → input BDP → volume 25 % (Soundbar) and power ON (Soundbox) at the same time | written in this order: STANDBY, SOURCE, VOLUME; both devices independent |
| Settings after power on | Soundbox: 9 settings confirmed (`settingsConfirmed`) |
| Setting standby mode NETWORK | MENU_SET + 2 × MENU_EXIT, value read back |
| Simulator stopped | after the retry both things OFFLINE "Device not reachable …", all items UNDEF |
| Simulator back, thing config changed | `ONLINE: Standby` again |
| Full openHAB restart | ONLINE again, **0 write frames** |
| `bundle:restart` | ONLINE again, 0 write frames, exactly one tunnel thread per device (LUCI closed in standby) |
| Discovery | both simulated devices in the inbox |
| Log | no WARN/ERROR from the binding except the intended "ignored: device is in standby" |

### 5 Not tested

Everything that needs real hardware: see `docs/HARDWARE_TEST.md` and `docs/LIMITATIONS.md`.

### Definition of Done

| Item | Status |
|---|---|
| Build against openHAB 5.2.x | done (5.2.5) |
| Regression tests for all review findings | done (simulator) |
| Bundle, imports and DS checked in an openHAB 5.2 instance | done (simulator) |
| No writes on start, restart, reconnect, discovery | shown in tests and in the instance |
| Documentation (README, CHANGELOG, channels, S1/S2, migration, limitations, hardware test) | done |
| **Soundbar 10 verified on hardware** | **open** |
| **Soundbox 3 verified on hardware** | **open** |
| Marketplace | open – only after hardware tests and approval |
