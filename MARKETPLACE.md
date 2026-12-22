<!--
NOT PUBLISHED. Forum post for the openHAB Community Marketplace (category Marketplace > Bundles).
Before posting:
  * replace every <…> placeholder below; the JAR link must end in .jar,
  * title:  Canton Smart Binding [5.2.0.0;5.4.0.0)
    openHAB reads the range in brackets (four numbers: the forum advises it because of a bug in the version
    handling); only list versions that were tested (5.2 on hardware, 5.3 with 5.3.0.RC1 so far),
  * tags:   binding, beta, published   ("published" makes it visible in the add-on store),
  * delete this comment block.
-->

Local control of **Canton Smart** soundbars and speakers: power from standby, inputs, volume, mute, sound mode,
EQ, presets and device settings. No cloud.

> Community binding by Jannis Munz. Not part of the openHAB project, not affiliated with or endorsed by the openHAB
> project or the openHAB Foundation, and not affiliated with, endorsed or supported by Canton Elektronik GmbH + Co. KG.

I wrote this binding together with the AI coding assistant Claude Code (Anthropic). The requirements, design decisions
and the tests on real devices (see below) are mine. It has not been reviewed by the openHAB maintainers.

## Features

* Power on from standby and power off (with confirmation)
* Input selection with the input names set on the device
* Volume and mute on every input (hardware inputs and NET/BT)
* Sound mode, bass/mid/treble (written only for a known model), presets 1–10 (not yet checked on hardware)
* Model specific settings for six Canton Smart models (S1/S2 names included); a setting is only changed after the
  device reported a valid value for it
* Device settings per model: standby mode, voice clarity, DRC, HDMI CEC, sleep timer, volume limit, touch panel,
  LED, input stream display, RF power/channel
* Discovery via LSSDP
* A remote control, not an audio sink: tested next to the Canton app, Chromecast and AirPlay on a Smart Soundbox 3;
  useful to switch the device on before an announcement

## Supported devices

| Model | Status |
|---|---|
| Smart Soundbar 10 | tested: power, inputs, volume on HDMI and NET, settings (sleep timer, standby mode, touch panel, input stream display, EQ) (firmware p15493.4290.0) |
| Smart Soundbox 3 | tested reading and writing: power, inputs, volume, mute, EQ, settings, mains loss, Canton app and Chromecast alongside (firmware p15493.7128.060) |
| Smart Soundbar 9, Sounddeck 100, Connect 5.1, Amp 5.1 | not tested |

Power, inputs, volume and mute are expected to work the same way on the other Canton Smart devices, but this is not
tested; the EQ encoding and the device settings can differ per model (they do on the Soundbox 3). If you have another model, I would like to add it: please open an issue in the repository with the model and
firmware (thing properties `modelId` and `firmwareVersion`) and say which settings match the Canton app.

Important: set the device's standby mode to *Network*. In *ECO* standby the device very likely cannot be switched on
over the network. After a power on from standby the streaming part needs more time: on a Soundbox 3 it was ready about
17 s after the power command (AirPlay audio sent earlier was lost).

## Installation

Install it from the add-on store (Community Marketplace) or put the JAR into the `addons` folder. Things are found by
discovery; see the README for configuration and channels.

Compatibility: targets openHAB 5.2.x and 5.3.x (Java 21). Hardware tests were performed with openHAB 5.2.5.
Compatibility was also checked with openHAB 5.3.0.RC1: all automated checks, a static check of every openHAB API
reference of the bundle, and a running 5.3.0.RC1 instance connected to the protocol simulator. No hardware tests with
openHAB 5.3 yet. The binding has no Jetty, servlet, `javax` or Jakarta dependencies.

## Resources

<RELEASE-JAR-URL>

SHA-256: <RELEASE-SHA256>

Source and documentation: <REPOSITORY-URL>

Use at your own risk: to the extent permitted by applicable law, the binding is provided as is, without any warranty
(see LICENSE, sections 5 and 6).

License: EPL-2.0. Protocol knowledge from thecodingdad/ha-canton and MSchenkl/ha-canton-smart-connect (both MIT);
see NOTICE in the repository and in the JAR.
