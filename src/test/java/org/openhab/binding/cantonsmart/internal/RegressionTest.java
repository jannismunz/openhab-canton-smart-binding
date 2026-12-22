/*
 * Copyright (c) 2026 Jannis Munz
 *
 * See the NOTICE file(s) distributed with this work for additional
 * information.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License 2.0 which is available at
 * http://www.eclipse.org/legal/epl-2.0
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.openhab.binding.cantonsmart.internal;

import static org.openhab.binding.cantonsmart.internal.CantonBindingConstants.*;
import static org.openhab.binding.cantonsmart.internal.Checks.*;
import static org.openhab.binding.cantonsmart.internal.protocol.CantonFrame.*;

import java.util.List;
import java.util.Map;

import org.openhab.binding.cantonsmart.internal.FakeCantonDevice.Input;
import org.openhab.binding.cantonsmart.internal.HandlerTest.Setup;
import org.openhab.core.library.types.DecimalType;
import org.openhab.core.library.types.OnOffType;
import org.openhab.core.library.types.PercentType;
import org.openhab.core.library.types.StringType;
import org.openhab.core.thing.ThingStatus;
import org.openhab.core.types.RefreshType;
import org.openhab.core.types.StateDescription;
import org.openhab.core.types.StateOption;
import org.openhab.core.types.UnDefType;

/**
 * Regression tests for the findings of the beta1 review (see CHANGELOG 2.0.0-beta2). All against the simulated
 * device; they show the binding logic, not the behaviour of real hardware.
 *
 * @author Jannis Munz - Initial contribution
 */
public class RegressionTest {

    public static void run() throws Exception {
        noValidAnswer();
        debounce();
        powerTimeoutDiscardsCommands();
        powerDelayedAndResent();
        commandsInStandby();
        modelGenerations();
        unsupportedSettings();
        dynamicInputs();
        missingValues();
        volumePaths();
        reconnectFullSync();
        brokenStreams();
        pushPowerOn();
    }

    static Setup setup(FakeCantonDevice dev, String model) throws Exception {
        return HandlerTest.setup(dev, model, Map.of());
    }

    static List<String> inputOptions(Setup s) {
        StateDescription d = s.provider().getStateDescription(s.cb().thing.getChannel(CHANNEL_INPUT), null, null);
        return d == null ? List.of() : d.getOptions().stream().map(StateOption::getLabel).toList();
    }

    static void noValidAnswer() throws Exception {
        group("beta2: TCP connection without valid answer");
        FakeCantonDevice dev = FakeCantonDevice.soundbar();
        dev.silent = true; // accepts TCP, never answers
        try (Setup s = setup(dev, "Smart Soundbar 10")) {
            sleep(3000);
            check(s.cb().status() != ThingStatus.ONLINE, "an open TCP connection alone is not ONLINE");
            eventually(() -> s.cb().status() == ThingStatus.OFFLINE, 12000, "OFFLINE after the second attempt");
            check("@text/offline.comm-error.no-answer".equals(s.cb().thing.getStatusInfo().getDescription()),
                    "reason: connected but no valid answer");
            check(s.cb().statuses.stream().noneMatch(i -> i.getStatus() == ThingStatus.ONLINE),
                    "never reported ONLINE");
            check(!dev.receivedAnySet(), "nothing written");
        }
    }

    static void debounce() throws Exception {
        group("beta2: short drop is debounced");
        FakeCantonDevice dev = FakeCantonDevice.soundbar();
        dev.power = 1;
        try (Setup s = setup(dev, "Smart Soundbar 10")) {
            eventually(() -> s.cb().status() == ThingStatus.ONLINE, 5000, "ONLINE");
            dev.silent = true;
            s.cmd(CHANNEL_POWER, RefreshType.REFRESH); // this poll fails
            sleep(2500);
            dev.silent = false;
            sleep(6000); // next poll succeeds
            check(s.cb().statuses.stream().noneMatch(i -> i.getStatus() == ThingStatus.OFFLINE),
                    "one failed poll does not make the thing OFFLINE");
            check(OnOffType.ON.equals(s.cb().last(CHANNEL_POWER)), "values kept during a short drop");
        }
    }

    static void powerTimeoutDiscardsCommands() throws Exception {
        group("beta2: power timeout discards dependent commands");
        FakeCantonDevice dev = FakeCantonDevice.soundbar();
        dev.neverWakes = true;
        try (Setup s = setup(dev, "Smart Soundbar 10")) {
            eventually(() -> s.cb().status() == ThingStatus.ONLINE, 5000, "ONLINE in standby");
            s.cmd(CHANNEL_POWER, OnOffType.ON);
            s.cmd(CHANNEL_INPUT, new StringType("BDP"));
            s.cmd(CHANNEL_VOLUME, new PercentType(80));
            s.cmd(CHANNEL_MUTE, OnOffType.ON);
            eventually(() -> s.handler().describe().contains("queue=0"), 12000, "power job finished");
            sleep(500);
            check(dev.countReceived(CMD_STANDBY, TYPE_SET) == 2, "STANDBY ON sent at most twice (idempotent resend)");
            check(dev.countReceived(CMD_SOURCE, TYPE_SET) == 0 && dev.countReceived(CMD_VOLUME, TYPE_SET) == 0
                    && dev.countReceived(CMD_MUTE, TYPE_SET) == 0, "input, volume and mute were discarded");
            check(dev.volume == 20, "no volume change, in particular no high volume");
            check(OnOffType.OFF.equals(s.cb().last(CHANNEL_POWER)), "power stays OFF (confirmed state)");
            check(s.cb().status() == ThingStatus.ONLINE, "device answers: stays ONLINE");
            int sets = dev.countReceived(CMD_STANDBY, TYPE_SET);
            sleep(6000);
            check(dev.countReceived(CMD_STANDBY, TYPE_SET) == sets, "no endless power retries");
            s.cmd(CHANNEL_POWER, OnOffType.OFF);
            eventually(() -> s.handler().describe().contains("queue=0"), 5000, "OFF still processed");
        }
    }

    static void powerDelayedAndResent() throws Exception {
        group("beta2: delayed and lost power ON");
        FakeCantonDevice slow = FakeCantonDevice.soundbar();
        slow.wakeDelayMs = 3000;
        try (Setup s = setup(slow, "Smart Soundbar 10")) {
            eventually(() -> s.cb().status() == ThingStatus.ONLINE, 5000, "ONLINE");
            s.cmd(CHANNEL_POWER, OnOffType.ON);
            s.cmd(CHANNEL_INPUT, new StringType("PC"));
            s.cmd(CHANNEL_VOLUME, new PercentType(30));
            eventually(() -> slow.source == 2 && slow.volume == 21, 12000, "input and volume after delayed wake-up");
            check(slow.countReceived(CMD_STANDBY, TYPE_SET) == 1, "no resend when the device confirms in time");
        }
        FakeCantonDevice lossy = FakeCantonDevice.soundbar();
        lossy.ignoreStandbyOn = 1; // first ON is lost
        try (Setup s = setup(lossy, "Smart Soundbar 10")) {
            eventually(() -> s.cb().status() == ThingStatus.ONLINE, 5000, "ONLINE");
            s.cmd(CHANNEL_POWER, OnOffType.ON);
            s.cmd(CHANNEL_INPUT, new StringType("HDMI_2"));
            eventually(() -> lossy.power == 1 && lossy.source == 2, 12000, "resent ON works, input follows");
            check(lossy.countReceived(CMD_STANDBY, TYPE_SET) == 2, "exactly one resend");
        }
    }

    static void commandsInStandby() throws Exception {
        group("beta2: commands while the device is in standby");
        FakeCantonDevice dev = FakeCantonDevice.soundbar();
        try (Setup s = setup(dev, "Smart Soundbar 10")) {
            eventually(() -> s.cb().status() == ThingStatus.ONLINE, 5000, "ONLINE in standby");
            s.cmd(CHANNEL_INPUT, new StringType("BDP"));
            s.cmd(CHANNEL_VOLUME, new PercentType(50));
            s.cmd("standbyMode", new StringType("NETWORK"));
            eventually(() -> s.handler().describe().contains("queue=0"), 5000, "jobs done");
            sleep(300);
            check(!dev.receivedAnySet(), "nothing written to a device in standby");
            check(dev.power == 0, "device not woken up by other commands");
        }
    }

    static void modelGenerations() throws Exception {
        group("beta2: model names with generation");
        FakeCantonDevice dev = FakeCantonDevice.soundbar();
        try (Setup s = setup(dev, "Canton Smart Soundbar 10 S2")) {
            eventually(() -> s.cb().status() == ThingStatus.ONLINE, 5000, "ONLINE");
            check(s.cb().thing.getChannel("cec") != null, "S2 name recognised as Soundbar 10 family");
            check("SOUNDBAR_10 S2".equals(s.cb().thing.getProperties().get(PROPERTY_PROFILE))
                    && "S2".equals(s.cb().thing.getProperties().get(PROPERTY_GENERATION)), "profile properties");
        }
        FakeCantonDevice box = FakeCantonDevice.soundbox();
        try (Setup s = setup(box, "smart soundbox 3 s1")) {
            eventually(() -> s.cb().status() == ThingStatus.ONLINE, 5000, "ONLINE");
            check(s.cb().thing.getChannel("standbyMode") != null && s.cb().thing.getChannel("cec") == null,
                    "Soundbox 3 S1: Soundbox channels");
        }
    }

    static void unsupportedSettings() throws Exception {
        group("beta2: settings the device does not support");
        FakeCantonDevice dev = FakeCantonDevice.soundbar();
        dev.power = 1;
        dev.unsupportedMenuIds.add(35); // CEC not answered
        dev.oddMenuValues.put(676, 9); // slave display answers an impossible value
        long spacing = CantonHandler.menuMissSpacingMs;
        CantonHandler.menuMissSpacingMs = 300; // misses count only when they are apart; the default is one minute
        try (Setup s = setup(dev, "Smart Soundbar 10 S2")) {
            eventually(() -> s.cb().status() == ThingStatus.ONLINE, 5000, "ONLINE");
            eventually(() -> s.cb().thing.getChannel("slaveSpeakerDisplay") == null, 5000,
                    "setting with an impossible value removed at once");
            check(s.cb().thing.getChannel("cec") != null, "one missing answer is not enough");
            check(s.cb().status() == ThingStatus.ONLINE, "unsupported settings do not make the thing OFFLINE");
            sleep(400);
            s.cmd("cec", RefreshType.REFRESH); // second pass
            eventually(() -> s.cb().thing.getChannel("cec") == null, 5000, "removed after the second missing answer");
            String unsupported = s.cb().thing.getProperties().get(PROPERTY_SETTINGS_UNSUPPORTED);
            check(unsupported != null && unsupported.startsWith("SOUNDBAR_10|") && unsupported.contains("cec")
                    && unsupported.contains("slaveSpeakerDisplay"), "stored as property: " + unsupported);
            check(s.cb().thing.getProperties().getOrDefault(PROPERTY_SETTINGS_CONFIRMED, "").contains("standbyMode"),
                    "confirmed settings listed");
            int menuGets = dev.countReceived(CMD_MENU, TYPE_GET);
            s.cmd("cec", OnOffType.ON);
            sleep(500);
            check(dev.countReceived(CMD_MENU, TYPE_SET) == 0, "unsupported setting never written");
            s.handler().dispose();
            s.handler().initialize();
            eventually(() -> s.cb().status() == ThingStatus.ONLINE, 5000, "reinitialised");
            sleep(500);
            check(s.cb().thing.getChannel("cec") == null, "not offered again after restart");
            check(dev.countReceived(CMD_MENU, TYPE_GET) > menuGets, "other settings read again");
            s.cmd("touchPanel", OnOffType.OFF);
            eventually(() -> Integer.valueOf(1).equals(dev.menu.get(44)), 3000, "supported setting still works");
        } finally {
            CantonHandler.menuMissSpacingMs = spacing;
        }
    }

    static void dynamicInputs() throws Exception {
        group("beta2: dynamic, renamed and duplicate inputs");
        FakeCantonDevice dev = FakeCantonDevice.soundbar();
        dev.power = 1;
        try (Setup s = setup(dev, "Smart Soundbar 10")) {
            eventually(() -> s.cb().status() == ThingStatus.ONLINE, 5000, "ONLINE");
            eventually(() -> inputOptions(s).contains("HDMI 2 (PC)"), 3000, "options from the device");
            check(!inputOptions(s).contains("OPT 2") && !inputOptions(s).contains("HDMI 3"),
                    "only inputs the device reports");
            // renamed on the device: HDMI 2 is now SAT
            dev.setInputs(List.of(new Input(1, 3, 2), new Input(2, 4, 1), new Input(6, 2, 2), new Input(23, 19, 1)));
            s.cmd(CHANNEL_INPUT, new StringType("SAT"));
            eventually(() -> dev.source == 2 && dev.name == 4, 3000, "renamed input found by its new name");
            eventually(() -> inputOptions(s).contains("HDMI 2 (SAT)") && !inputOptions(s).contains("HDMI 2 (PC)"),
                    2000, "options follow the renaming");
            int sets = dev.countReceived(CMD_SOURCE, TYPE_SET);
            s.cmd(CHANNEL_INPUT, new StringType("PC"));
            sleep(800);
            check(dev.countReceived(CMD_SOURCE, TYPE_SET) == sets, "old name no longer accepted");
            // two inputs with the same name
            dev.setInputs(List.of(new Input(1, 2, 2), new Input(6, 2, 2), new Input(23, 19, 1)));
            s.cmd(CHANNEL_INPUT, new StringType("TV"));
            sleep(800);
            check(dev.countReceived(CMD_SOURCE, TYPE_SET) == sets, "duplicate name refused");
            s.cmd(CHANNEL_INPUT, new StringType("HDMI_TV"));
            eventually(() -> dev.source == 6, 3000, "physical key always unique");
            // raw code of an input the device does not have
            s.cmd(CHANNEL_INPUT, new StringType("0B:01"));
            sleep(800);
            check(dev.source == 6, "raw code of an unreported input not sent");
            // unknown code reported by the device
            dev.setInputs(List.of(new Input(6, 2, 2), new Input(30, 25, 1), new Input(23, 19, 1)));
            s.cmd(CHANNEL_INPUT, new StringType("SRC_30"));
            eventually(() -> dev.source == 30, 3000, "unknown input usable as SRC_30");
            eventually(() -> new StringType("SRC_30").equals(s.cb().last(CHANNEL_INPUT)), 2000,
                    "unknown input shown without loss");
        }
        FakeCantonDevice box = FakeCantonDevice.soundbox();
        box.power = 1;
        box.setInputs(List.of(new Input(15, 1, 1), new Input(21, 20, 1), new Input(23, 19, 1))); // AUX without name
        try (Setup s = setup(box, "Smart Soundbox 3")) {
            eventually(() -> s.cb().status() == ThingStatus.ONLINE, 5000, "Soundbox ONLINE");
            eventually(() -> inputOptions(s).size() == 3, 3000, "three inputs");
            check(inputOptions(s).stream().noneMatch(o -> o.startsWith("HDMI")), "no HDMI on the Soundbox 3 list");
            s.cmd(CHANNEL_INPUT, new StringType("AUX"));
            eventually(() -> box.source == 15, 3000, "1.x value AUX mapped to AUX 1");
            s.cmd(CHANNEL_INPUT, new StringType("NET"));
            eventually(() -> box.source == 23, 3000, "1.x value NET");
        }
    }

    static void missingValues() throws Exception {
        group("beta2: missing values are not guessed");
        FakeCantonDevice dev = FakeCantonDevice.soundbar();
        dev.power = 1;
        dev.eqWithoutRange = true;
        dev.bass = 2;
        try (Setup s = setup(dev, "Smart Soundbar 10")) {
            eventually(() -> s.cb().status() == ThingStatus.ONLINE, 5000, "ONLINE");
            eventually(() -> new DecimalType(2).equals(s.cb().last(CHANNEL_BASS)), 2000, "EQ shown");
            s.cmd(CHANNEL_BASS, new DecimalType(4));
            sleep(800);
            check(dev.countReceived(CMD_EQ, TYPE_SET) == 0, "no EQ write without the range from the device");
            check(new DecimalType(2).equals(s.cb().last(CHANNEL_BASS)), "item back at the device value");
            dev.configuredPresets.clear();
            dev.configuredPresets.add(3);
            s.cmd(CHANNEL_PRESET, new DecimalType(1));
            sleep(800);
            check(dev.countReceived(CMD_PRESET, TYPE_ACTION) == 0, "preset not stored on the device: not recalled");
            s.cmd(CHANNEL_SOUND_MODE, new StringType("LOUD"));
            s.cmd(CHANNEL_VOLUME, new DecimalType(140));
            s.cmd(CHANNEL_BASS, new DecimalType(99));
            s.cmd("inputStreamDisplay", OnOffType.ON); // switch value of beta2, now an option channel
            s.cmd("sleepTimer", new StringType("MIN_90"));
            sleep(800);
            check(dev.countReceived(CMD_MENU, TYPE_SET) == 0 && dev.countReceived(CMD_SOURCE, TYPE_SET) == 0
                    && dev.countReceived(CMD_VOLUME, TYPE_SET) == 0 && dev.countReceived(CMD_EQ, TYPE_SET) == 0,
                    "invalid values refused in Java before anything is sent");
        }
    }

    static void volumePaths() throws Exception {
        group("beta2: volume scales and FFAA/LUCI");
        FakeCantonDevice dev = FakeCantonDevice.soundbar();
        dev.power = 1;
        dev.volumeMax = 50; // volume limit set to 50 on the device; the scale stays 70
        dev.volume = 14;
        dev.netVolume = 60;
        try (Setup s = setup(dev, "Smart Soundbar 10")) {
            eventually(() -> s.cb().status() == ThingStatus.ONLINE, 5000, "ONLINE");
            eventually(() -> new PercentType(20).equals(s.cb().last(CHANNEL_VOLUME)), 2000,
                    "byte 1 is the volume limit, not the scale: 14/70 = 20 %");
            s.cmd(CHANNEL_VOLUME, new PercentType(50));
            eventually(() -> dev.volume == 35, 3000, "50 % = raw 35 on scale 70");
            s.cmd(CHANNEL_INPUT, new StringType("NET"));
            eventually(() -> new PercentType(60).equals(s.cb().last(CHANNEL_VOLUME)), 3000,
                    "on NET the LUCI volume is shown");
            sleep(300);
            check(dev.volume == 35 && dev.netVolume == 60, "input change writes no volume");
            s.cmd(CHANNEL_MUTE, OnOffType.ON);
            eventually(() -> dev.mute == 1, 3000, "mute");
            check(dev.netVolume == 60 && dev.volume == 35, "mute does not touch the volume");
            s.cmd(CHANNEL_VOLUME, new PercentType(0));
            eventually(() -> dev.netVolume == 0, 3000, "volume 0 on NET");
            check(dev.mute == 1, "volume 0 is not mute and does not unmute");
            s.cmd(CHANNEL_INPUT, new StringType("HDMI_TV"));
            eventually(() -> new PercentType(50).equals(s.cb().last(CHANNEL_VOLUME)), 3000,
                    "back on HDMI: tunnel volume shown again");
            check(dev.countReceived(CMD_VOLUME, TYPE_SET) == 1, "exactly one tunnel volume SET in the whole test");
        }
    }

    static void reconnectFullSync() throws Exception {
        group("beta2: reconnect reads everything again");
        FakeCantonDevice dev = FakeCantonDevice.soundbar();
        dev.power = 1;
        try (Setup s = setup(dev, "Smart Soundbar 10")) {
            eventually(() -> s.cb().status() == ThingStatus.ONLINE, 5000, "ONLINE");
            dev.goAway();
            eventually(() -> s.cb().status() == ThingStatus.OFFLINE, 15000, "OFFLINE");
            check(UnDefType.UNDEF.equals(s.cb().last(CHANNEL_VOLUME)), "volume UNDEF while offline");
            int sets = dev.countReceived(CMD_STANDBY, TYPE_SET) + dev.countReceived(CMD_VOLUME, TYPE_SET);
            dev.volume = 35; // changed while offline (e.g. remote)
            dev.menu.put(36, 1);
            dev.comeBack();
            eventually(() -> s.cb().status() == ThingStatus.ONLINE, 20000, "ONLINE again without user action");
            eventually(() -> new PercentType(50).equals(s.cb().last(CHANNEL_VOLUME)), 3000,
                    "fresh volume after reconnect");
            eventually(() -> new StringType("NETWORK").equals(s.cb().last("standbyMode")), 3000,
                    "settings read again after reconnect");
            check(dev.countReceived(CMD_STANDBY, TYPE_SET) + dev.countReceived(CMD_VOLUME, TYPE_SET) == sets,
                    "reconnect sends no command");
        }
    }

    static void brokenStreams() throws Exception {
        group("beta2: fragmented, noisy and unexpected frames");
        FakeCantonDevice frag = FakeCantonDevice.soundbar();
        frag.power = 1;
        frag.fragment = true;
        try (Setup s = setup(frag, "Smart Soundbar 10")) {
            eventually(() -> s.cb().status() == ThingStatus.ONLINE, 8000, "fragmented answers understood");
            eventually(() -> new StringType("HDMI_TV").equals(s.cb().last(CHANNEL_INPUT)), 3000, "values correct");
            s.cmd(CHANNEL_INPUT, new StringType("PC"));
            eventually(() -> frag.source == 2, 5000, "command with fragmented answers");
        }
        FakeCantonDevice noisy = FakeCantonDevice.soundbar();
        noisy.power = 1;
        noisy.noisy = true;
        try (Setup s = setup(noisy, "Smart Soundbar 10")) {
            eventually(() -> s.cb().status() == ThingStatus.ONLINE, 5000, "junk bytes and pushes in between");
            eventually(() -> new PercentType(29).equals(s.cb().last(CHANNEL_VOLUME)), 3000, "values correct");
            s.cmd(CHANNEL_VOLUME, new PercentType(40));
            eventually(() -> noisy.volume == 28, 3000, "command works");
            check(OnOffType.OFF.equals(s.cb().last(CHANNEL_MUTE)), "unsolicited push applied correctly");
        }
    }

    static void pushPowerOn() throws Exception {
        group("beta2: power on by remote (push)");
        FakeCantonDevice dev = FakeCantonDevice.soundbar();
        try (Setup s = setup(dev, "Smart Soundbar 10")) {
            eventually(() -> s.cb().status() == ThingStatus.ONLINE, 5000, "ONLINE in standby");
            sleep(300);
            check(dev.countReceived(CMD_MENU, TYPE_GET) == 0, "no settings read in standby");
            // the remote switches the device on; the device pushes the new state
            dev.power = 1;
            dev.pushNow(org.openhab.binding.cantonsmart.internal.protocol.CantonFrame.of(CMD_STANDBY, TYPE_SET, 1));
            eventually(() -> OnOffType.ON.equals(s.cb().last(CHANNEL_POWER)), 2000, "push applied");
            eventually(() -> dev.countReceived(CMD_MENU, TYPE_GET) > 0, 3000, "full read after power on");
            eventually(() -> new StringType("HDMI_TV").equals(s.cb().last(CHANNEL_INPUT)), 2000, "input read");
            check(!dev.receivedAnySet(), "nothing written");
        }
    }
}
