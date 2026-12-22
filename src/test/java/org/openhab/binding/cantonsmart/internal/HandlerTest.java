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

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.openhab.binding.cantonsmart.internal.protocol.CantonFrame;
import org.openhab.core.config.core.ConfigDescription;
import org.openhab.core.config.core.Configuration;
import org.openhab.core.library.types.DecimalType;
import org.openhab.core.library.types.IncreaseDecreaseType;
import org.openhab.core.library.types.OnOffType;
import org.openhab.core.library.types.PercentType;
import org.openhab.core.library.types.StringType;
import org.openhab.core.thing.Bridge;
import org.openhab.core.thing.Channel;
import org.openhab.core.thing.ChannelGroupUID;
import org.openhab.core.thing.ChannelUID;
import org.openhab.core.thing.Thing;
import org.openhab.core.thing.ThingStatus;
import org.openhab.core.thing.ThingStatusInfo;
import org.openhab.core.thing.ThingTypeUID;
import org.openhab.core.thing.ThingUID;
import org.openhab.core.thing.binding.ThingHandlerCallback;
import org.openhab.core.thing.binding.builder.ChannelBuilder;
import org.openhab.core.thing.binding.builder.ThingBuilder;
import org.openhab.core.thing.type.ChannelGroupTypeUID;
import org.openhab.core.thing.type.ChannelTypeUID;
import org.openhab.core.types.Command;
import org.openhab.binding.cantonsmart.internal.discovery.LssdpScanner;
import org.openhab.core.types.RefreshType;
import org.openhab.core.types.State;
import org.openhab.core.types.TimeSeries;
import org.openhab.core.types.UnDefType;

/**
 * Handler tests with the real openHAB 5.2.5 classes (Thing, ThingBuilder, BaseThingHandler, scheduler) and a fake
 * device. Only the framework callback is simulated. These tests say nothing about real hardware.
 *
 * @author Jannis Munz - Initial contribution
 */
public class HandlerTest {

    /** Records what the handler reports to the framework. */
    static class Callback implements ThingHandlerCallback {
        final Map<String, List<State>> states = new ConcurrentHashMap<>();
        final List<ThingStatusInfo> statuses = Collections.synchronizedList(new ArrayList<>());
        volatile Thing thing;

        @Override
        public void stateUpdated(ChannelUID channelUID, State state) {
            states.computeIfAbsent(channelUID.getId(), k -> Collections.synchronizedList(new ArrayList<>()))
                    .add(state);
        }

        State last(String channel) {
            List<State> l = states.get(channel);
            return l == null || l.isEmpty() ? null : l.get(l.size() - 1);
        }

        int count(String channel) {
            List<State> l = states.get(channel);
            return l == null ? 0 : l.size();
        }

        ThingStatus status() {
            return thing.getStatus();
        }

        @Override
        public void postCommand(ChannelUID channelUID, Command command) {
        }

        @Override
        public void sendTimeSeries(ChannelUID channelUID, TimeSeries timeSeries) {
        }

        @Override
        public void statusUpdated(Thing t, ThingStatusInfo info) {
            t.setStatusInfo(info);
            statuses.add(info);
        }

        @Override
        public void thingUpdated(Thing t) {
            thing = t;
        }

        @Override
        public void validateConfigurationParameters(Thing t, Map<String, Object> p) {
        }

        @Override
        public void validateConfigurationParameters(Channel c, Map<String, Object> p) {
        }

        @Override
        public ConfigDescription getConfigDescription(ChannelTypeUID channelTypeUID) {
            return null;
        }

        @Override
        public ConfigDescription getConfigDescription(ThingTypeUID thingTypeUID) {
            return null;
        }

        @Override
        public void configurationUpdated(Thing t) {
        }

        @Override
        public void migrateThingType(Thing t, ThingTypeUID thingTypeUID, Configuration configuration) {
        }

        @Override
        public void channelTriggered(Thing t, ChannelUID channelUID, String event) {
        }

        @Override
        public ChannelBuilder createChannelBuilder(ChannelUID channelUID, ChannelTypeUID channelTypeUID) {
            return ChannelBuilder.create(channelUID, "String").withType(channelTypeUID);
        }

        @Override
        public ChannelBuilder editChannel(Thing t, ChannelUID channelUID) {
            return ChannelBuilder.create(channelUID);
        }

        @Override
        public List<ChannelBuilder> createChannelBuilders(ChannelGroupUID channelGroupUID,
                ChannelGroupTypeUID channelGroupTypeUID) {
            return List.of();
        }

        @Override
        public boolean isChannelLinked(ChannelUID channelUID) {
            return true;
        }

        @Override
        public Bridge getBridge(ThingUID bridgeUID) {
            return null;
        }
    }

    record Setup(FakeCantonDevice dev, CantonHandler handler, Callback cb, Thing thing,
            CantonStateDescriptionProvider provider) implements AutoCloseable {
        void cmd(String channel, Command c) {
            handler.handleCommand(new ChannelUID(cb.thing.getUID(), channel), c);
        }

        @Override
        public void close() throws Exception {
            handler.dispose();
            dev.close();
        }
    }

    static final String[] BASE = { CHANNEL_POWER, CHANNEL_VOLUME, CHANNEL_MUTE, CHANNEL_INPUT, CHANNEL_PHYSICAL_SOURCE,
            CHANNEL_SOUND_MODE, CHANNEL_PRESET, CHANNEL_BASS, CHANNEL_MID, CHANNEL_TREBLE, CHANNEL_BT_PAIRING };
    static int thingCounter;

    static Setup setup(FakeCantonDevice dev, String model, Map<String, Object> extra) throws Exception {
        return setup(dev, model, extra, Map.of());
    }

    /** @param existing channels the thing already has (id -> accepted item type), as left by an older version */
    static Setup setup(FakeCantonDevice dev, String model, Map<String, Object> extra, Map<String, String> existing)
            throws Exception {
        // no real LSSDP lookup: it would send discovery packets into the LAN of whoever runs the tests (Codex M4)
        return setup(dev, model, extra, existing, n -> List.of());
    }

    /** @param lssdp answers of the LSSDP lookup per call (simulated; null would run a real lookup in the LAN) */
    static Setup setup(FakeCantonDevice dev, String model, Map<String, Object> extra, Map<String, String> existing,
            java.util.function.IntFunction<List<LssdpScanner.Device>> lssdp) throws Exception {
        dev.start();
        ThingUID uid = new ThingUID(THING_TYPE_DEVICE, "test" + (++thingCounter));
        Map<String, Object> cfg = new HashMap<>();
        cfg.put("host", "127.0.0.1");
        cfg.put("port", dev.tunnelPort());
        cfg.put("luciPort", dev.luciPort());
        cfg.put("model", model);
        cfg.put("refreshInterval", 5);
        cfg.put("powerOnTimeout", 8);
        cfg.putAll(extra);
        List<Channel> channels = new ArrayList<>();
        for (String id : BASE) {
            channels.add(ChannelBuilder.create(new ChannelUID(uid, id), "String").build());
        }
        existing.forEach(
                (id, itemType) -> channels.add(ChannelBuilder.create(new ChannelUID(uid, id), itemType).build()));
        Thing thing = ThingBuilder.create(THING_TYPE_DEVICE, uid).withConfiguration(new Configuration(cfg))
                .withChannels(channels).build();
        Callback cb = new Callback();
        cb.thing = thing;
        CantonStateDescriptionProvider provider = new CantonStateDescriptionProvider();
        java.util.concurrent.atomic.AtomicInteger lookups = new java.util.concurrent.atomic.AtomicInteger();
        CantonHandler handler = lssdp == null ? new CantonHandler(thing, provider)
                : new CantonHandler(thing, provider) {
                    @Override
                    List<LssdpScanner.Device> lssdpScan(int timeoutMs) {
                        return lssdp.apply(lookups.incrementAndGet());
                    }
                };
        handler.setCallback(cb);
        handler.initialize();
        return new Setup(dev, handler, cb, thing, provider);
    }

    public static void run() throws Exception {
        initialisation();
        powerInputVolumeSequence();
        readModifyWrite();
        powerOrderingAndOffline();
        retryTiming();
        sharingWithApp();
        settingsAndPresets();
        soundbox3Settings();
        soundbox3Volume();
        soundbox3VolumeScale();
        eqWithoutModel();
        modelDetectionRetry();
        pendingModelKeepsChannels();
        quickMissesKeepSetting();
        slowPowerOnKeepsCommands();
        settingEncodedWhenItRuns();
        conflictingModelBlocksSettings();
        writeNeedsFreshAnswer();
        offKeptDuringLongPowerOn();
        eqNotWrittenWithoutModel();
        volumeStepNeedsFreshAnswer();
        inputNeedsFreshList();
        conflictBlocksRightAfterStart();
        slowModelCheckBlocks();
        powerOnNeedsValidInput();
        quietAfterPowerOn();
        upgradeFromBeta2();
        lifecycle();
        twoDevices();
    }

    static void initialisation() throws Exception {
        group("handler: initialisation (read only)");
        try (Setup s = setup(FakeCantonDevice.soundbar(), "Smart Soundbar 10", Map.of())) {
            eventually(() -> s.cb.status() == ThingStatus.ONLINE, 5000, "standby device answering: ONLINE");
            check(s.cb.last(CHANNEL_POWER) == OnOffType.OFF, "reachable standby: power OFF");
            check("@text/online.standby".equals(s.cb.thing.getStatusInfo().getDescription()),
                    "status description says standby");
            sleep(300);
            check(s.dev.countReceived(CMD_SOURCE, TYPE_GET) == 0 && s.dev.countReceived(CMD_MENU, TYPE_GET) == 0,
                    "in standby only the power state is read");
            check(!s.dev.receivedAnySet(), "initialisation sent no SET/ACTION/EXIT frame");
            long menuChannels = s.cb.thing.getChannels().stream()
                    .filter(c -> !List.of(BASE).contains(c.getUID().getId())).count();
            check(menuChannels == 13, "13 model channels added for Soundbar 10 (got " + menuChannels + ")");
            check(s.cb.thing.getChannel(CHANNEL_POWER) != null, "base channels kept");
            check(s.dev.countReceived(0x0B, TYPE_GET) == 0, "undocumented command 0x0B never sent");
        }
        FakeCantonDevice on = FakeCantonDevice.soundbar();
        on.power = 1;
        try (Setup s = setup(on, "Smart Soundbar 10", Map.of())) {
            eventually(() -> s.cb.status() == ThingStatus.ONLINE, 5000, "ONLINE");
            eventually(() -> s.cb.last(CHANNEL_INPUT) != null, 2000, "input published");
            check(new StringType("HDMI_TV").equals(s.cb.last(CHANNEL_INPUT)), "input is the physical key");
            check(new StringType("HDMI TV").equals(s.cb.last(CHANNEL_PHYSICAL_SOURCE)), "physical source");
            check(new PercentType(29).equals(s.cb.last(CHANNEL_VOLUME)), "volume 20/70 = 29 %");
            eventually(() -> new StringType("ECO").equals(s.cb.last("standbyMode")), 2000, "settings read while on");
            check(!s.dev.receivedAnySet(), "initialisation sent no SET/ACTION/EXIT frame");
            check(s.cb.thing.getStatusInfo().getDescription() == null, "no standby description while on");
        }
        try (Setup s = setup(FakeCantonDevice.soundbox(), "Smart Soundbox 3", Map.of())) {
            eventually(() -> s.cb.status() == ThingStatus.ONLINE, 5000, "Soundbox 3 ONLINE");
            check(s.cb.thing.getChannel("cec") == null && s.cb.thing.getChannel("standbyMode") != null,
                    "Soundbox 3: standbyMode but no CEC channel");
        }
        FakeCantonDevice unknown = FakeCantonDevice.soundbar();
        unknown.power = 1;
        try (Setup s = setup(unknown, "Some Future Model", Map.of())) {
            eventually(() -> s.cb.status() == ThingStatus.ONLINE, 5000, "unknown model ONLINE");
            sleep(300);
            check(s.cb.thing.getChannels().size() == BASE.length, "unknown model: no menu channels");
            check(s.dev.countReceived(CMD_MENU, TYPE_GET) == 0, "unknown model: no menu request at all");
        }
    }

    static void powerInputVolumeSequence() throws Exception {
        group("handler: ON -> input -> volume in one go");
        FakeCantonDevice dev = FakeCantonDevice.soundbar();
        dev.wakeDelayMs = 1500;
        try (Setup s = setup(dev, "Smart Soundbar 10", Map.of())) {
            eventually(() -> s.cb.status() == ThingStatus.ONLINE, 5000, "ONLINE");
            long t0 = System.currentTimeMillis();
            s.cmd(CHANNEL_POWER, OnOffType.ON);
            s.cmd(CHANNEL_INPUT, new StringType("BDP"));
            s.cmd(CHANNEL_VOLUME, new PercentType(25));
            eventually(() -> dev.volume == 18, 10000, "volume 25 % = raw 18 on HDMI");
            check(dev.power == 1 && dev.source == 1 && dev.name == 3, "device on, input HDMI 1 (BDP)");
            List<String> order = new ArrayList<>();
            synchronized (dev.received) {
                for (CantonFrame f : dev.received) {
                    if (f.getType() == TYPE_SET) {
                        order.add(Integer.toHexString(f.getCommand()));
                    }
                }
            }
            check(order.equals(List.of("6", "3", "c")), "SET order standby, source, volume: " + order);
            check(System.currentTimeMillis() - t0 >= 1500, "input waited for confirmed power ON");
            eventually(() -> OnOffType.ON.equals(s.cb.last(CHANNEL_POWER)), 2000, "power ON published");
            eventually(() -> new StringType("HDMI_1").equals(s.cb.last(CHANNEL_INPUT)), 2000, "input published");
            eventually(() -> new PercentType(26).equals(s.cb.last(CHANNEL_VOLUME)), 2000,
                    "volume read back (18/70 = 26 %)");

            s.cmd(CHANNEL_INPUT, new StringType("NET"));
            s.cmd(CHANNEL_VOLUME, new PercentType(40));
            eventually(() -> dev.netVolume == 40, 5000, "NET volume via LUCI 0-100");
            check(dev.volume == 18, "tunnel volume untouched on NET");
            eventually(() -> new PercentType(40).equals(s.cb.last(CHANNEL_VOLUME)), 2000, "NET volume published");
            s.cmd(CHANNEL_VOLUME, IncreaseDecreaseType.INCREASE);
            eventually(() -> dev.netVolume == 42, 3000, "relative step on NET");

            for (int i = 10; i <= 50; i += 5) {
                s.cmd(CHANNEL_VOLUME, new PercentType(i)); // slider
            }
            eventually(() -> dev.netVolume == 50, 5000, "slider ends at the last value");
            eventually(() -> s.handler.describe().contains("queue=0"), 3000, "queue empty");
        }
    }

    static void readModifyWrite() throws Exception {
        group("handler: read-modify-write");
        FakeCantonDevice dev = FakeCantonDevice.soundbar();
        dev.power = 1;
        dev.treble = 4;
        dev.mid = -1;
        dev.bass = 2;
        dev.mode = 3;
        try (Setup s = setup(dev, "Smart Soundbar 10", Map.of())) {
            eventually(() -> s.cb.status() == ThingStatus.ONLINE, 5000, "ONLINE");
            dev.mid = -2; // changed with the remote, not yet known to openHAB
            s.cmd(CHANNEL_BASS, new DecimalType(5));
            s.cmd(CHANNEL_TREBLE, new DecimalType(-3));
            eventually(() -> dev.bass == 5 && dev.treble == -3, 5000, "both bands set");
            check(dev.mid == -2, "third band kept, including the remote change");
            int eqSets = dev.countReceived(CMD_EQ, TYPE_SET);
            s.cmd(CHANNEL_BASS, new DecimalType(11));
            sleep(800);
            check(dev.bass == 5 && dev.countReceived(CMD_EQ, TYPE_SET) == eqSets,
                    "EQ outside the reported range refused, not clamped");

            s.cmd(CHANNEL_INPUT, new StringType("HDMI_2"));
            eventually(() -> dev.source == 2, 3000, "input HDMI 2");
            check(dev.mode == 3, "input change kept sound mode MUSIC");
            s.cmd(CHANNEL_SOUND_MODE, new StringType("NIGHT"));
            eventually(() -> dev.mode == 4, 3000, "sound mode NIGHT");
            check(dev.source == 2, "sound mode change kept the input");
            dev.refusedModes.add(5);
            int before = dev.countReceived(CMD_SOURCE, TYPE_SET);
            int modeUpdates = s.cb.count(CHANNEL_SOUND_MODE);
            s.cmd(CHANNEL_SOUND_MODE, new StringType("PARTY"));
            eventually(() -> dev.countReceived(CMD_SOURCE, TYPE_SET) == before + 1, 3000, "PARTY sent");
            eventually(() -> s.cb.count(CHANNEL_SOUND_MODE) > modeUpdates
                    && new StringType("NIGHT").equals(s.cb.last(CHANNEL_SOUND_MODE)), 3000,
                    "refused mode: real mode published again (undoes the UI change)");
            int sets = dev.countReceived(CMD_SOURCE, TYPE_SET);
            s.cmd(CHANNEL_SOUND_MODE, new StringType("12"));
            s.cmd(CHANNEL_INPUT, new StringType("OPT_3"));
            sleep(800);
            check(dev.countReceived(CMD_SOURCE, TYPE_SET) == sets, "invalid mode and unknown input not sent");

            dev.silent = true; // device stops answering GETs
            s.cmd(CHANNEL_BASS, new DecimalType(-4));
            sleep(3000);
            check(dev.bass == 5, "no EQ write without a fresh read (no fallback to 0)");
            dev.silent = false;
        }
    }

    static void powerOrderingAndOffline() throws Exception {
        group("handler: power ordering, offline, reconnect");
        FakeCantonDevice dev = FakeCantonDevice.soundbar();
        dev.wakeDelayMs = 1500;
        try (Setup s = setup(dev, "Smart Soundbar 10", Map.of())) {
            eventually(() -> s.cb.status() == ThingStatus.ONLINE, 5000, "ONLINE");
            s.cmd(CHANNEL_POWER, OnOffType.ON); // runs, waits for the wake-up
            sleep(200);
            s.cmd(CHANNEL_POWER, OnOffType.ON); // waiting
            s.cmd(CHANNEL_POWER, OnOffType.OFF); // newer: replaces the waiting ON
            eventually(() -> dev.power == 0 && dev.countReceived(CMD_STANDBY, TYPE_SET) == 2, 8000, "ends OFF");
            check(dev.countReceived(CMD_STANDBY, TYPE_SET) == 2, "old ON not executed after the newer OFF");
            eventually(() -> s.handler.describe().contains("queue=0") && OnOffType.OFF.equals(s.cb.last(CHANNEL_POWER)),
                    5000, "OFF confirmed by the device");
            sleep(300);

            dev.goAway();
            s.cmd(CHANNEL_POWER, RefreshType.REFRESH);
            sleep(1000);
            check(s.cb.status() == ThingStatus.ONLINE, "one failed attempt: still ONLINE (debounced)");
            eventually(() -> s.cb.status() == ThingStatus.OFFLINE, 15000, "unreachable: OFFLINE after the retry");
            check("@text/offline.comm-error.unreachable".equals(s.cb.thing.getStatusInfo().getDescription()),
                    "reason: not reachable");
            check(UnDefType.UNDEF.equals(s.cb.last(CHANNEL_POWER)) && UnDefType.UNDEF.equals(s.cb.last(CHANNEL_INPUT)),
                    "stale values are not shown: channels UNDEF, unreachable device not reported as OFF");

            dev.wakeDelayMs = 0;
            new Thread(() -> {
                sleep(2500);
                try {
                    dev.comeBack();
                } catch (Exception e) {
                    // test fails below
                }
            }).start();
            s.cmd(CHANNEL_POWER, OnOffType.ON); // while OFFLINE
            eventually(() -> dev.power == 1, 8000, "power ON accepted while OFFLINE, sent when reachable");
            eventually(() -> s.cb.status() == ThingStatus.ONLINE, 3000, "ONLINE again");
            eventually(() -> OnOffType.ON.equals(s.cb.last(CHANNEL_POWER)), 2000, "power ON confirmed");
        }
        try (Setup s = setup(FakeCantonDevice.soundbar(), "Smart Soundbar 10", Map.of())) {
            eventually(() -> s.cb.status() == ThingStatus.ONLINE, 5000, "ONLINE");
            s.dev.goAway();
            s.cmd(CHANNEL_POWER, OnOffType.ON);
            eventually(() -> s.cb.status() == ThingStatus.OFFLINE, 12000, "power ON gives up after the timeout");
            int connections = s.dev.tunnelConnections;
            sleep(2000);
            check(s.dev.tunnelConnections == connections, "no endless retries");
        }
    }

    /**
     * The quick retry (5 s) and the reconnect backoff (10 s) must happen on time, not only at the next regular poll:
     * refreshInterval is 60 s here.
     */
    static void retryTiming() throws Exception {
        group("handler: retry and reconnect on time");
        FakeCantonDevice dev = FakeCantonDevice.soundbar();
        dev.power = 1;
        try (Setup s = setup(dev, "Smart Soundbar 10", Map.of("refreshInterval", 60))) {
            eventually(() -> s.cb.status() == ThingStatus.ONLINE, 5000, "ONLINE");
            sleep(500);
            dev.silent = true;
            s.cmd(CHANNEL_POWER, RefreshType.REFRESH);
            sleep(3000); // the GET times out, first failure
            dev.silent = false;
            int gets = dev.countReceived(CMD_STANDBY, TYPE_GET);
            eventually(() -> dev.countReceived(CMD_STANDBY, TYPE_GET) > gets, 8000,
                    "quick retry about 5 s after the failure, not at the next poll (60 s)");
            check(s.cb.status() == ThingStatus.ONLINE, "still ONLINE after one failed attempt");

            dev.silent = true;
            s.cmd(CHANNEL_POWER, RefreshType.REFRESH);
            eventually(() -> s.cb.status() == ThingStatus.OFFLINE, 15000, "OFFLINE after two failures");
            dev.silent = false;
            eventually(() -> s.cb.status() == ThingStatus.ONLINE, 16000,
                    "reconnect after the 10 s backoff, not at the next poll (60 s)");
        }
    }

    static void sharingWithApp() throws Exception {
        group("handler: coexistence with the Canton app");
        FakeCantonDevice dev = FakeCantonDevice.soundbar();
        dev.power = 1;
        try (Setup s = setup(dev, "Smart Soundbar 10", Map.of())) {
            eventually(() -> s.cb.status() == ThingStatus.ONLINE, 5000, "ONLINE");
            dev.mute = 1;
            dev.otherControllerConnects(); // app takes the tunnel; the device closes ours
            eventually(() -> s.handler.describe().contains("mode=SHARED"), 3000, "switched to shared mode");
            s.cmd(CHANNEL_MUTE, OnOffType.OFF);
            eventually(() -> dev.mute == 0, 3000, "commands work in shared mode");
            check(s.cb.status() == ThingStatus.ONLINE, "stays ONLINE while sharing");
            int before = dev.tunnelConnections;
            sleep(1000);
            check(dev.tunnelConnections == before, "no reconnect loop (no connection ping-pong)");
        }
        FakeCantonDevice dev2 = FakeCantonDevice.soundbar();
        dev2.power = 1;
        try (Setup s = setup(dev2, "Smart Soundbar 10", Map.of("connectionMode", "SHARED"))) {
            eventually(() -> s.cb.status() == ThingStatus.ONLINE, 5000, "SHARED mode ONLINE");
            int c = dev2.tunnelConnections;
            s.cmd(CHANNEL_MUTE, OnOffType.ON);
            eventually(() -> dev2.mute == 1, 3000, "mute in SHARED mode");
            check(dev2.tunnelConnections == c + 1, "one short session per command");
        }
    }

    static void settingsAndPresets() throws Exception {
        group("handler: settings, presets, pairing");
        FakeCantonDevice dev = FakeCantonDevice.soundbar();
        dev.power = 1;
        dev.menu.put(675, 1); // input stream display AUTO
        try (Setup s = setup(dev, "Smart Soundbar 10", Map.of())) {
            eventually(() -> s.cb.status() == ThingStatus.ONLINE, 5000, "ONLINE");
            eventually(() -> new StringType("ECO").equals(s.cb.last("standbyMode")), 3000,
                    "menu value read (0 = ECO)");
            s.cmd("standbyMode", new StringType("NETWORK"));
            eventually(() -> Integer.valueOf(1).equals(dev.menu.get(36)), 3000, "standby mode NETWORK = 1 at ID 36");
            eventually(() -> dev.log.stream().filter("menu exit"::equals).count() == 2, 2000,
                    "OSD closed with 2 MENU_EXIT");
            eventually(() -> new StringType("NETWORK").equals(s.cb.last("standbyMode")), 2000, "read back");
            s.cmd("touchPanel", OnOffType.OFF);
            eventually(() -> Integer.valueOf(1).equals(dev.menu.get(44)), 3000, "touch panel OFF = 1 (inverted)");
            eventually(() -> new StringType("AUTO").equals(s.cb.last("inputStreamDisplay")), 3000,
                    "input stream display 1 shown as AUTO");
            s.cmd("inputStreamDisplay", new StringType("MANUAL"));
            eventually(() -> Integer.valueOf(0).equals(dev.menu.get(675)), 3000, "input stream display MANUAL = 0");
            check(s.cb.thing.getChannel("subwooferLevel") == null, "no subwoofer level channel");
            s.cmd("volumeLimit", new DecimalType(90));
            sleep(500);
            check(!dev.menu.containsKey(41), "volume limit 90 refused (0-70)");
            s.cmd("volumeLimit", new DecimalType(50));
            eventually(() -> Integer.valueOf(50).equals(dev.menu.get(41)), 3000, "volume limit 50");

            int recalls = dev.countReceived(CMD_PRESET, TYPE_ACTION);
            s.cmd(CHANNEL_PRESET, new DecimalType(7));
            sleep(800);
            check(dev.countReceived(CMD_PRESET, TYPE_ACTION) == recalls, "preset 7 not stored: not recalled");
            s.cmd(CHANNEL_PRESET, new DecimalType(2));
            eventually(() -> dev.activePreset == 2, 3000, "preset 2 recalled");
            eventually(() -> new DecimalType(3).equals(s.cb.last(CHANNEL_BASS)), 3000,
                    "settings changed by the preset read back");
            s.cmd(CHANNEL_BT_PAIRING, OnOffType.ON);
            eventually(() -> dev.log.contains("bt pairing"), 2000, "pairing sent");
            sleep(500);
            check(dev.log.stream().filter("bt pairing"::equals).count() == 1, "pairing sent exactly once");
            eventually(() -> OnOffType.OFF.equals(s.cb.last(CHANNEL_BT_PAIRING)), 1000, "pairing switch reset");
            check(dev.countReceived(CMD_STANDBY, TYPE_SET) == 0, "no power command without a user command");
        }
    }

    /** Soundbox 3 with the value codes measured on a real device (see ProtocolTest.soundbox3ValueCodes). */
    static void soundbox3Settings() throws Exception {
        group("handler: Soundbox 3 value codes");
        FakeCantonDevice dev = FakeCantonDevice.soundbox();
        dev.power = 1;
        dev.menu.put(33, 0); // sleep timer off
        dev.menu.put(35, 0); // standby mode network
        dev.menu.put(40, 1); // touch panel on
        dev.eqRange = 6;
        dev.treble = 6; // raw 6 = 0 dB
        dev.mid = 6;
        dev.bass = 8; // +2 dB
        try (Setup s = setup(dev, "Smart Soundbox 3", Map.of())) {
            eventually(() -> s.cb.status() == ThingStatus.ONLINE, 5000, "ONLINE");
            eventually(() -> new StringType("NETWORK").equals(s.cb.last("standbyMode")), 3000,
                    "standby mode 0 shown as NETWORK");
            eventually(() -> new StringType("OFF").equals(s.cb.last("sleepTimer")), 2000, "sleep timer 0 shown as OFF");
            eventually(() -> OnOffType.ON.equals(s.cb.last("touchPanel")), 2000, "touch panel 1 shown as ON");
            eventually(() -> new DecimalType(2).equals(s.cb.last(CHANNEL_BASS)), 2000, "bass raw 8 shown as +2 dB");
            check(new DecimalType(0).equals(s.cb.last(CHANNEL_TREBLE)), "treble raw 6 shown as 0 dB");

            s.cmd("standbyMode", new StringType("ECO"));
            eventually(() -> Integer.valueOf(1).equals(dev.menu.get(35)), 3000, "standby mode ECO written as 1");
            s.cmd("standbyMode", new StringType("NETWORK"));
            eventually(() -> Integer.valueOf(0).equals(dev.menu.get(35)), 3000, "standby mode NETWORK written as 0");
            s.cmd("touchPanel", OnOffType.OFF);
            eventually(() -> Integer.valueOf(0).equals(dev.menu.get(40)), 3000, "touch panel OFF written as 0");
            s.cmd("sleepTimer", new StringType("MIN_30"));
            eventually(() -> Integer.valueOf(2).equals(dev.menu.get(33)), 3000, "sleep timer 30 min written as 2");
            s.cmd(CHANNEL_TREBLE, new DecimalType(-1));
            eventually(() -> dev.treble == 5, 3000, "treble -1 dB written as raw 5");
            check(dev.mid == 6 && dev.bass == 8, "other bands kept as raw values");
            eventually(() -> new DecimalType(-1).equals(s.cb.last(CHANNEL_TREBLE)), 2000, "treble read back as -1 dB");
            int eqSets = dev.countReceived(CMD_EQ, TYPE_SET);
            s.cmd(CHANNEL_BASS, new DecimalType(7));
            sleep(800);
            check(dev.countReceived(CMD_EQ, TYPE_SET) == eqSets, "bass +7 dB outside the range of 6 refused");
        }
    }

    /** Soundbox 3 on AUX: tunnel volume SETs are ignored by the device, LUCI drives the amplifier (measured). */
    static void soundbox3Volume() throws Exception {
        group("handler: Soundbox 3 volume on a hardware input");
        FakeCantonDevice dev = FakeCantonDevice.soundbox();
        dev.power = 1;
        dev.source = 15; // AUX
        dev.name = 18;
        dev.volume = 35;
        dev.volumeMax = 60; // volume limit 60 on the device
        try (Setup s = setup(dev, "Smart Soundbox 3", Map.of())) {
            eventually(() -> s.cb.status() == ThingStatus.ONLINE, 5000, "ONLINE");
            eventually(() -> new PercentType(50).equals(s.cb.last(CHANNEL_VOLUME)), 3000,
                    "AUX volume 35 of 70 = 50 % (limit 60 ignored for the scale)");
            int published = s.cb.states.get(CHANNEL_VOLUME).size();
            s.cmd(CHANNEL_VOLUME, new PercentType(20));
            eventually(() -> dev.netVolume == 20, 5000, "volume sent via LUCI on AUX");
            check(dev.countReceived(CMD_VOLUME, TYPE_SET) == 0, "no tunnel volume SET on the Soundbox 3");
            eventually(() -> new PercentType(20).equals(s.cb.last(CHANNEL_VOLUME)), 5000,
                    "amplifier volume read back: 14 of 70 = 20 %");
            sleep(500);
            List<State> after = new ArrayList<>(s.cb.states.get(CHANNEL_VOLUME));
            // the old value may be confirmed once more right after the command (autoupdate is vetoed, the item does not
            // change); it must not come back after the new value
            List<State> sinceCommand = after.subList(published, after.size());
            int firstNew = sinceCommand.indexOf(new PercentType(20));
            check(firstNew >= 0 && !sinceCommand.subList(firstNew, sinceCommand.size()).contains(new PercentType(50)),
                    "no jump back to the old volume after the new one: " + sinceCommand);
        }
    }

    /** Model not configured and not found via LSSDP: EQ must still be shown once the lookup has given up. */
    static void eqWithoutModel() throws Exception {
        group("handler: EQ without a configured model");
        FakeCantonDevice dev = FakeCantonDevice.soundbar();
        dev.power = 1;
        dev.treble = 2;
        dev.mid = 3;
        dev.bass = 0;
        long retry = CantonHandler.lssdpRetryMs;
        CantonHandler.lssdpRetryMs = 300;
        try (Setup s = setup(dev, "", Map.of(), Map.of(), n -> List.of())) {
            eventually(() -> s.cb.status() == ThingStatus.ONLINE, 5000, "ONLINE");
            eventually(() -> new DecimalType(2).equals(s.cb.last(CHANNEL_TREBLE)), 9000,
                    "EQ shown after the model lookup gave up (signed dB)");
            check(new DecimalType(3).equals(s.cb.last(CHANNEL_MID)), "mid shown");
        } finally {
            CantonHandler.lssdpRetryMs = retry;
        }
    }

    /** maxVolume other than 70 on a Soundbox 3 hardware input: LUCI 0-100 drives raw 0-70. */
    static void soundbox3VolumeScale() throws Exception {
        group("handler: Soundbox 3 volume with another volume scale");
        FakeCantonDevice dev = FakeCantonDevice.soundbox();
        dev.power = 1;
        dev.source = 15; // AUX
        dev.name = 18;
        dev.volume = 35;
        try (Setup s = setup(dev, "Smart Soundbox 3", Map.of("maxVolume", 100))) {
            eventually(() -> new PercentType(35).equals(s.cb.last(CHANNEL_VOLUME)), 5000, "35 of 100 = 35 %");
            s.cmd(CHANNEL_VOLUME, new PercentType(20));
            eventually(() -> dev.volume == 20, 5000, "20 % of scale 100 = raw 20 (LUCI 29)");
            eventually(() -> new PercentType(20).equals(s.cb.last(CHANNEL_VOLUME)), 5000, "channel shows 20 %");
        }
    }

    /** Device answers LSSDP only from the third lookup on (e.g. still booting after a power cut). */
    static void modelDetectionRetry() throws Exception {
        group("handler: model lookup is retried");
        FakeCantonDevice dev = FakeCantonDevice.soundbox();
        dev.power = 1;
        dev.eqRange = 6;
        dev.treble = 6;
        dev.mid = 6;
        dev.bass = 6; // 0 dB each; as signed dB this would be +6
        long retry = CantonHandler.lssdpRetryMs;
        CantonHandler.lssdpRetryMs = 300;
        LssdpScanner.Device box = new LssdpScanner.Device("127.0.0.1", "00005E005301", "Box", "Smart Soundbox 3",
                "p15493.7128.060", 7777, "");
        try (Setup s = setup(dev, "", Map.of(), Map.of(), n -> n < 3 ? List.of() : List.of(box))) {
            eventually(() -> "SOUNDBOX_3".equals(s.cb.thing.getProperties().get(PROPERTY_PROFILE)), 8000,
                    "model detected by a later lookup");
            eventually(() -> new DecimalType(0).equals(s.cb.last(CHANNEL_BASS)), 5000, "EQ decoded as Soundbox 3");
            List<State> bass = s.cb.states.getOrDefault(CHANNEL_BASS, List.of());
            check(!bass.contains(new DecimalType(6)), "EQ never shown with the generic encoding: " + bass);
            eventually(() -> s.cb.thing.getChannel("standbyMode") != null, 3000, "model settings added");
        } finally {
            CantonHandler.lssdpRetryMs = retry;
        }
    }

    /** No model configured: while the lookup runs, channels of an earlier detection must not be removed. */
    static void pendingModelKeepsChannels() throws Exception {
        group("handler: no channel churn while the model is detected");
        FakeCantonDevice dev = FakeCantonDevice.soundbar();
        dev.power = 1;
        LssdpScanner.Device bar = new LssdpScanner.Device("127.0.0.1", "00005E005302", "Bar", "Smart Soundbar 10",
                "p15493.4290.0", 7777, "");
        try (Setup s = setup(dev, "", Map.of(), Map.of("standbyMode", "String", "cec", "Switch"), n -> {
            sleep(1500);
            return List.of(bar);
        })) {
            sleep(600);
            check(s.cb.thing.getChannel("standbyMode") != null && s.cb.thing.getChannel("cec") != null,
                    "channels kept while the model lookup runs");
            eventually(() -> "SOUNDBAR_10".equals(s.cb.thing.getProperties().get(PROPERTY_PROFILE)), 5000, "detected");
            check(s.cb.thing.getChannel("standbyMode") != null, "channels still there after the detection");
        }
    }

    /** Two missed menu answers seconds apart (e.g. right after power on) must not remove a setting for good. */
    static void quickMissesKeepSetting() throws Exception {
        group("handler: quick missed menu answers");
        FakeCantonDevice dev = FakeCantonDevice.soundbar();
        dev.power = 1;
        dev.unsupportedMenuIds.add(35); // CEC does not answer for now
        try (Setup s = setup(dev, "Smart Soundbar 10", Map.of())) {
            eventually(() -> s.cb.status() == ThingStatus.ONLINE, 5000, "ONLINE");
            sleep(3000); // first settings pass done
            s.cmd("cec", RefreshType.REFRESH);
            s.cmd("cec", RefreshType.REFRESH);
            sleep(4000);
            check(s.cb.thing.getChannel("cec") != null, "misses within seconds count once: channel kept");
        }
    }

    /**
     * Codex 2026-12-22 (H1): a setting command that waits in the queue while the model is detected must be encoded
     * with the profile valid when it runs. Soundbox 3 standby: 0 = network, 1 = ECO; the reference table (used
     * before the detection) has it the other way round.
     */
    static void settingEncodedWhenItRuns() throws Exception {
        group("handler: setting command encoded with the model valid when it runs");
        FakeCantonDevice dev = FakeCantonDevice.soundbox();
        dev.wakeDelayMs = 5000; // keeps the queue busy while the model is detected
        dev.menu.put(35, 2); // standby mode Auto
        LssdpScanner.Device box = new LssdpScanner.Device("127.0.0.1", "00005E005303", "Box", "Smart Soundbox 3",
                "p15493.7128.060", 7777, "");
        try (Setup s = setup(dev, "", Map.of("powerOnTimeout", 10), Map.of(), n -> {
            sleep(1000);
            return List.of(box);
        })) {
            eventually(() -> s.cb.status() == ThingStatus.ONLINE, 2000, "ONLINE in standby");
            s.cmd(CHANNEL_POWER, OnOffType.ON); // the queue is busy for 5 s
            sleep(2000); // the LSSDP answer (model Soundbox 3) now waits in the queue behind the power on
            s.cmd("standbyMode", new StringType("NETWORK")); // arrives before that answer was applied
            eventually(() -> "SOUNDBOX_3".equals(s.cb.thing.getProperties().get(PROPERTY_PROFILE)), 9000,
                    "model detected while the command waits");
            eventually(() -> dev.power == 1, 8000, "powered on");
            sleep(3000);
            check(!Integer.valueOf(1).equals(dev.menu.get(35)), "NETWORK never written as 1 (= ECO on a Soundbox 3)");
            check(Integer.valueOf(0).equals(dev.menu.get(35)), "NETWORK written as 0: " + dev.menu.get(35));
        }
    }

    /**
     * Codex 2026-12-22 (H2): configured model and detected model disagree. The menu IDs differ (35 = CEC on a
     * Soundbar 10, standby mode on a Soundbox 3), so no setting is written until the configuration is fixed.
     */
    static void conflictingModelBlocksSettings() throws Exception {
        group("handler: no settings while configured and detected model disagree");
        FakeCantonDevice dev = FakeCantonDevice.soundbox();
        dev.power = 1;
        dev.menu.put(35, 0); // Soundbox 3: standby mode network
        LssdpScanner.Device box = new LssdpScanner.Device("127.0.0.1", "00005E005303", "Box", "Smart Soundbox 3",
                "p15493.7128.060", 7777, "");
        try (Setup s = setup(dev, "Smart Soundbar 10", Map.of(), Map.of(), n -> List.of(box))) {
            eventually(() -> s.cb.status() == ThingStatus.ONLINE, 5000, "ONLINE");
            sleep(1500); // model lookup done
            int sets = dev.countReceived(CMD_MENU, TYPE_SET);
            s.cmd("cec", OnOffType.ON);
            s.cmd(CHANNEL_BASS, new DecimalType(1));
            sleep(3000);
            check(Integer.valueOf(0).equals(dev.menu.get(35)), "Soundbox 3 standby mode untouched: " + dev.menu.get(35));
            check(dev.countReceived(CMD_MENU, TYPE_SET) == sets, "no menu SET sent");
            check(dev.countReceived(CMD_EQ, TYPE_SET) == 0, "no EQ SET sent (EQ encoding differs as well)");
        }
    }

    /**
     * Codex 2026-12-22 (H3): the current answer is invalid, the device state still holds older values. A write must
     * not use them: here EQ would write the other two bands with old values.
     */
    static void writeNeedsFreshAnswer() throws Exception {
        group("handler: writes need a valid current answer");
        FakeCantonDevice dev = FakeCantonDevice.soundbox();
        dev.power = 1;
        dev.eqRange = 6;
        dev.treble = 6;
        dev.mid = 6;
        dev.bass = 6; // 0 dB each on a Soundbox 3
        try (Setup s = setup(dev, "Smart Soundbox 3", Map.of())) {
            eventually(() -> new DecimalType(0).equals(s.cb.last(CHANNEL_BASS)), 5000, "EQ read");
            dev.bass = 100; // the next answer is out of range and rejected
            s.cmd(CHANNEL_TREBLE, new DecimalType(2));
            sleep(3000);
            check(dev.countReceived(CMD_EQ, TYPE_SET) == 0, "no EQ SET with old band values");
            check(dev.bass == 100 && dev.treble == 6, "device EQ untouched: " + dev.treble + "/" + dev.bass);
        }
    }

    /** Codex 2026-12-22 (H4): an OFF sent during a long power on must survive it, also beyond 60 s of waiting. */
    static void offKeptDuringLongPowerOn() throws Exception {
        group("handler: OFF kept while a long power on runs");
        FakeCantonDevice dev = FakeCantonDevice.soundbar();
        dev.wakeDelayMs = 6000;
        long maxAge = CantonHandler.powerJobMaxAgeMs;
        CantonHandler.powerJobMaxAgeMs = 3000; // stands for the 60 s, the power on for the powerOnTimeout beyond it
        try (Setup s = setup(dev, "Smart Soundbar 10", Map.of("powerOnTimeout", 10))) {
            eventually(() -> s.cb.status() == ThingStatus.ONLINE, 5000, "ONLINE in standby");
            s.cmd(CHANNEL_POWER, OnOffType.ON);
            sleep(300);
            s.cmd(CHANNEL_POWER, OnOffType.OFF);
            eventually(() -> dev.power == 1, 9000, "power on confirmed");
            eventually(() -> dev.power == 0, 8000, "the OFF sent during the power on switched the device off");
        } finally {
            CantonHandler.powerJobMaxAgeMs = maxAge;
        }
    }

    /**
     * Codex 2026-12-22 (M1): model not configured and not detected. The EQ encoding differs per model (a Soundbox 3
     * at 0 dB answers 6 6 6), so EQ is not written; it is shown as read.
     */
    static void eqNotWrittenWithoutModel() throws Exception {
        group("handler: no EQ write without a known model");
        FakeCantonDevice dev = FakeCantonDevice.soundbox();
        dev.power = 1;
        dev.eqRange = 6;
        dev.treble = 6;
        dev.mid = 6;
        dev.bass = 6;
        long retry = CantonHandler.lssdpRetryMs;
        CantonHandler.lssdpRetryMs = 300;
        try (Setup s = setup(dev, "", Map.of(), Map.of(), n -> List.of())) {
            eventually(() -> s.cb.last(CHANNEL_BASS) != null, 9000, "EQ shown after the lookup gave up");
            s.cmd(CHANNEL_BASS, new DecimalType(0));
            sleep(2500);
            check(dev.countReceived(CMD_EQ, TYPE_SET) == 0 && dev.bass == 6, "no EQ written: raw bass " + dev.bass);
        } finally {
            CantonHandler.lssdpRetryMs = retry;
        }
    }

    /** Codex 2026-12-22 (H3, second look): a relative volume step must not start from an old volume. */
    static void volumeStepNeedsFreshAnswer() throws Exception {
        group("handler: volume step needs a valid current volume");
        FakeCantonDevice dev = FakeCantonDevice.soundbar(); // on HDMI TV: volume via the tunnel
        dev.power = 1;
        dev.volume = 40;
        try (Setup s = setup(dev, "Smart Soundbar 10", Map.of())) {
            eventually(() -> s.cb.last(CHANNEL_VOLUME) != null, 5000, "volume read");
            int sets = dev.countReceived(CMD_VOLUME, TYPE_SET);
            dev.volume = 255; // the next answer is out of range and rejected
            s.cmd(CHANNEL_VOLUME, IncreaseDecreaseType.DECREASE);
            sleep(2500);
            check(dev.countReceived(CMD_VOLUME, TYPE_SET) == sets && dev.volume == 255,
                    "no volume SET computed from the old volume: " + dev.volume);
        }
    }

    /** Codex 2026-12-22 (H3, second look): an input is only selected from a list the device reported now. */
    static void inputNeedsFreshList() throws Exception {
        group("handler: input selection needs a valid current input list");
        FakeCantonDevice dev = FakeCantonDevice.soundbar();
        dev.power = 1;
        try (Setup s = setup(dev, "Smart Soundbar 10", Map.of())) {
            eventually(() -> new StringType("HDMI_TV").equals(s.cb.last(CHANNEL_INPUT)), 5000, "input read");
            int sets = dev.countReceived(CMD_SOURCE, TYPE_SET);
            dev.setInputs(List.of()); // the device reports no valid input list any more
            s.cmd(CHANNEL_INPUT, new StringType("HDMI_2"));
            sleep(3500);
            check(dev.countReceived(CMD_SOURCE, TYPE_SET) == sets && dev.source == 6,
                    "no input selected from the old list: source " + dev.source);
        }
    }

    /**
     * Codex 2026-12-22 (H2, second look): a setting sent right after ONLINE, before the model check answered, must
     * wait for it (Soundbox 3 configured as Soundbar 10: CEC would change the standby mode).
     */
    static void conflictBlocksRightAfterStart() throws Exception {
        group("handler: settings wait for the model check after the start");
        FakeCantonDevice dev = FakeCantonDevice.soundbox();
        dev.power = 1;
        dev.menu.put(35, 0);
        LssdpScanner.Device box = new LssdpScanner.Device("127.0.0.1", "00005E005303", "Box", "Smart Soundbox 3",
                "p15493.7128.060", 7777, "");
        try (Setup s = setup(dev, "Smart Soundbar 10", Map.of(), Map.of(), n -> {
            sleep(1500);
            return List.of(box);
        })) {
            eventually(() -> s.cb.status() == ThingStatus.ONLINE, 5000, "ONLINE");
            s.cmd("cec", OnOffType.ON);
            sleep(5000);
            check(Integer.valueOf(0).equals(dev.menu.get(35)), "Soundbox 3 standby mode untouched: " + dev.menu.get(35));
        }
    }

    /**
     * Codex 2026-12-22 (H2, last look): the model check takes longer than the wait of a setting. The setting must
     * not be written with the configured model while the check still runs.
     */
    static void slowModelCheckBlocks() throws Exception {
        group("handler: no setting while a slow model check still runs");
        FakeCantonDevice dev = FakeCantonDevice.soundbox();
        dev.power = 1;
        dev.menu.put(35, 0);
        LssdpScanner.Device box = new LssdpScanner.Device("127.0.0.1", "00005E005303", "Box", "Smart Soundbox 3",
                "p15493.7128.060", 7777, "");
        try (Setup s = setup(dev, "Smart Soundbar 10", Map.of(), Map.of(), n -> {
            sleep(7000); // longer than LSSDP timeout + margin
            return List.of(box);
        })) {
            eventually(() -> s.cb.status() == ThingStatus.ONLINE, 5000, "ONLINE");
            s.cmd("cec", OnOffType.ON);
            sleep(9000);
            check(Integer.valueOf(0).equals(dev.menu.get(35)), "Soundbox 3 standby mode untouched: " + dev.menu.get(35));
        }
    }

    /**
     * Codex 2026-12-22 (last look): power on is confirmed only with a valid current input answer. The device answers
     * "on" but reports source 0 (invalid); an input read before the standby must not confirm it, so a waiting MUTE is
     * discarded instead of being sent to a device that is not ready.
     */
    static void powerOnNeedsValidInput() throws Exception {
        group("handler: power on confirmed only with a valid input answer");
        FakeCantonDevice dev = FakeCantonDevice.soundbar();
        dev.power = 1;
        try (Setup s = setup(dev, "Smart Soundbar 10", Map.of("powerOnTimeout", 4))) {
            eventually(() -> new StringType("HDMI_TV").equals(s.cb.last(CHANNEL_INPUT)), 5000, "input read while on");
            s.cmd(CHANNEL_POWER, OnOffType.OFF);
            eventually(() -> dev.power == 0, 5000, "off");
            dev.source = 0; // after the next power on the device reports no valid input
            int mutes = dev.countReceived(CMD_MUTE, TYPE_SET);
            s.cmd(CHANNEL_POWER, OnOffType.ON);
            s.cmd(CHANNEL_MUTE, OnOffType.ON);
            sleep(7000);
            check(dev.countReceived(CMD_MUTE, TYPE_SET) == mutes, "MUTE not sent before a valid input answer");
        }
    }

    /** Commands sent with power ON wait as long as the power on may take (powerOnTimeout), not only 30 s. */
    static void slowPowerOnKeepsCommands() throws Exception {
        group("handler: commands behind a slow power on");
        FakeCantonDevice dev = FakeCantonDevice.soundbar();
        dev.wakeDelayMs = 32_000;
        try (Setup s = setup(dev, "Smart Soundbar 10", Map.of("powerOnTimeout", 40))) {
            eventually(() -> s.cb.status() == ThingStatus.ONLINE, 5000, "ONLINE in standby");
            s.cmd(CHANNEL_POWER, OnOffType.ON);
            s.cmd(CHANNEL_INPUT, new StringType("HDMI_2"));
            eventually(() -> dev.source == 2, 45_000, "input switched after a power on of 32 s");
        }
    }

    /**
     * Smart Soundbar 10 (2026-12-12): right after the confirmed power on the device did not answer for about 4 s. The
     * full read after power on failed (first failure), the volume command failed in the retry wait (counted as second
     * failure): thing OFFLINE for 8 s and the command lost.
     */
    static void quietAfterPowerOn() throws Exception {
        group("handler: device busy right after power on");
        FakeCantonDevice dev = FakeCantonDevice.soundbar();
        dev.quietAfterWakeMs = 4000;
        try (Setup s = setup(dev, "Smart Soundbar 10", Map.of("refreshInterval", 60))) {
            eventually(() -> s.cb.status() == ThingStatus.ONLINE, 5000, "ONLINE in standby");
            int statuses = s.cb.statuses.size();
            s.cmd(CHANNEL_POWER, OnOffType.ON);
            s.cmd(CHANNEL_VOLUME, new PercentType(30));
            eventually(() -> dev.volume == 21, 25_000, "volume set after the busy phase (30 % = raw 21)");
            List<ThingStatusInfo> seen = new ArrayList<>(s.cb.statuses.subList(statuses, s.cb.statuses.size()));
            check(seen.stream().noneMatch(st -> st.getStatus() == ThingStatus.OFFLINE),
                    "not OFFLINE because of the busy phase: " + seen);
        }
    }

    /** A thing created by beta2 keeps channels that beta3 removed or changed unless the handler cleans them up. */
    static void upgradeFromBeta2() throws Exception {
        group("handler: channels left by beta2");
        FakeCantonDevice dev = FakeCantonDevice.soundbar(); // in standby: the cleanup must not need the device on
        try (Setup s = setup(dev, "Smart Soundbar 10", Map.of(),
                Map.of("subwooferLevel", "Number", "inputStreamDisplay", "Switch"))) {
            eventually(() -> s.cb.status() == ThingStatus.ONLINE, 5000, "ONLINE in standby");
            check(s.cb.thing.getChannel("subwooferLevel") == null, "removed channel subwooferLevel dropped");
            Channel display = s.cb.thing.getChannel("inputStreamDisplay");
            check(display != null && "String".equals(display.getAcceptedItemType()),
                    "inputStreamDisplay recreated with the item type of the channel type");
            check(s.cb.thing.getChannel("touchPanel") != null, "other setting channels kept");
        }
    }

    static void lifecycle() throws Exception {
        group("handler: dispose and reinitialise");
        FakeCantonDevice dev = FakeCantonDevice.soundbar();
        dev.wakeDelayMs = 3000;
        Setup s = setup(dev, "Smart Soundbar 10", Map.of());
        eventually(() -> s.cb.status() == ThingStatus.ONLINE, 5000, "ONLINE");
        s.cmd(CHANNEL_POWER, OnOffType.ON); // long running job
        s.cmd(CHANNEL_VOLUME, new PercentType(60)); // waiting
        sleep(300);
        s.handler.dispose();
        int updates = s.cb.states.values().stream().mapToInt(List::size).sum();
        sleep(4000);
        check(dev.volume == 20, "waiting command of the disposed session not executed");
        check(s.cb.states.values().stream().mapToInt(List::size).sum() == updates, "no publication after dispose");
        int connections = dev.tunnelConnections;
        sleep(1500);
        check(dev.tunnelConnections == connections, "no connection attempts after dispose");

        s.handler.initialize();
        eventually(() -> s.cb.status() == ThingStatus.ONLINE, 5000, "reinitialised: ONLINE");
        eventually(() -> OnOffType.ON.equals(s.cb.last(CHANNEL_POWER)), 3000, "fresh state read after reinit");
        s.handler.dispose();
        long threads = Thread.getAllStackTraces().keySet().stream()
                .filter(t -> t.getName().startsWith("OH-binding-cantonsmart") && t.isAlive()).count();
        sleep(500);
        long after = Thread.getAllStackTraces().keySet().stream()
                .filter(t -> t.getName().startsWith("OH-binding-cantonsmart") && t.isAlive()).count();
        check(after == 0, "reader threads stopped after dispose (" + threads + " -> " + after + ")");
        dev.close();
    }

    static void twoDevices() throws Exception {
        group("handler: two independent devices");
        FakeCantonDevice boxDev = FakeCantonDevice.soundbox();
        boxDev.power = 1;
        try (Setup bar = setup(FakeCantonDevice.soundbar(), "Smart Soundbar 10", Map.of());
                Setup box = setup(boxDev, "Smart Soundbox 3", Map.of())) {
            eventually(() -> bar.cb.status() == ThingStatus.ONLINE && box.cb.status() == ThingStatus.ONLINE, 6000,
                    "both ONLINE");
            bar.dev.silent = true; // soundbar hangs
            bar.cmd(CHANNEL_POWER, OnOffType.ON);
            long t0 = System.currentTimeMillis();
            box.cmd(CHANNEL_MUTE, OnOffType.ON);
            eventually(() -> box.dev.mute == 1, 2000, "Soundbox 3 reacts while the soundbar hangs");
            check(System.currentTimeMillis() - t0 < 2000, "no blocking between devices");
            bar.dev.silent = false;
            box.cmd(CHANNEL_INPUT, new StringType("AUX"));
            eventually(() -> box.dev.source == 15, 3000, "Soundbox 3 input AUX (AUX 1)");
            check(bar.dev.source == 6, "soundbar untouched");
        }
    }
}
