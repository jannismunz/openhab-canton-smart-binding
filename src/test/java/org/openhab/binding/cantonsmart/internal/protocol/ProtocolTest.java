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
package org.openhab.binding.cantonsmart.internal.protocol;

import static org.openhab.binding.cantonsmart.internal.Checks.*;
import static org.openhab.binding.cantonsmart.internal.protocol.CantonFrame.*;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.openhab.binding.cantonsmart.internal.discovery.LssdpScanner;
import org.openhab.binding.cantonsmart.internal.protocol.DeviceState.Aspect;

/**
 * Protocol level tests. The first groups are the 38 checks of 1.x, ported to the 2.x classes; the expectations only
 * changed where 1.x was wrong (documented inline).
 *
 * @author Jannis Munz - Initial contribution
 */
public class ProtocolTest {

    public static void run() throws Exception {
        frameEncoding();
        frameParsing();
        inputCodes();
        statusDecoding();
        streamDecoder();
        sourcesAndModes();
        modelProfiles();
        soundbox3ValueCodes();
        deviceStateValidation();
        luciCodec();
        lssdp();
    }

    static byte[] hex(String s) {
        String[] p = s.trim().split("\\s+");
        byte[] b = new byte[p.length];
        for (int i = 0; i < p.length; i++) {
            b[i] = (byte) Integer.parseInt(p[i], 16);
        }
        return b;
    }

    // ---------------------------------------------------------------- ported from 1.x

    static void frameEncoding() {
        group("1.x frame encoding");
        check(Arrays.equals(CantonFrame.of(CMD_STANDBY, TYPE_SET, 1).toBytes(), hex("FF AA 00 06 01 00 01 01")),
                "power on frame");
        check(Arrays.equals(CantonFrame.of(CMD_VOLUME, TYPE_GET).toBytes(), hex("FF AA 00 0C 02 00 00")),
                "volume query frame");
        check(Arrays.equals(CantonFrame.of(CMD_EQ, TYPE_SET, -3 & 0xFF, 0, 5, 0x0A).toBytes(),
                hex("FF AA 00 04 01 00 04 FD 00 05 0A")), "eq frame with negative treble");
        check(Arrays.equals(CantonFrame.of(CMD_PRESET, TYPE_ACTION, 7, 1).toBytes(),
                hex("FF AA 00 07 03 00 02 07 01")), "preset frame");
        check(Arrays.equals(CantonFrame.of(CMD_SOURCE, TYPE_SET, 0x15, 0x13, 2).toBytes(),
                hex("FF AA 00 03 01 00 03 15 13 02")), "input frame");
    }

    static void frameParsing() {
        group("1.x frame parsing");
        byte[] raw = hex("00 11 FF AA 00 06 01 00 01 01 FF AA 00 0C 02 00 01 23 FF AA 00 04 01 00 03 FF");
        CantonFrame.ParseResult r = CantonFrame.parse(raw);
        check(r.frames().size() == 2, "two complete frames parsed, garbage skipped");
        check(r.frames().get(0).getCommand() == CMD_STANDBY && r.frames().get(0).u8(0) == 1, "first is power on");
        check(r.frames().get(1).getCommand() == CMD_VOLUME && r.frames().get(1).u8(0) == 0x23, "volume 35");
        check(r.consumed() == 18, "incomplete trailing frame not consumed");
        CantonFrame.ParseResult junk = CantonFrame.parse(hex("01 02 03 04 05 06 07 08 FF"));
        check(junk.frames().isEmpty() && junk.consumed() == 8, "pure garbage dropped, trailing FF kept");
        CantonFrame.ParseResult empty = CantonFrame.parse(hex("FF AA 00 0A 01 00 00"));
        check(empty.frames().size() == 1 && empty.frames().get(0).length() == 0, "zero-length frame");
    }

    static void inputCodes() throws Exception {
        group("1.x input codes (now CantonSources)");
        Map<Integer, Integer> inputs = new LinkedHashMap<>(Map.of(6, 2, 23, 19, 21, 20, 3, 14));
        check(CantonSources.key(6).equals("HDMI_TV"), "TV pair 06:02 is physical HDMI TV");
        check(CantonSources.key(0x1A).equals("SRC_26"), "unknown source shown as SRC_<id> (1.x: hex)");
        check(CantonSources.resolve("net", inputs).equals(new CantonSources.Target(23, 19)),
                "name case-insensitive (1.x mapped NET to 15:13, see PROTOCOL.md)");
        boolean unreported = false;
        try {
            CantonSources.resolve("1a:07", inputs);
        } catch (CantonSources.UnresolvableInputException e) {
            unreported = true;
        }
        check(unreported, "raw pair of a source the device does not report is refused (no arbitrary SET)");
        check(CantonSources.resolve(" 3 / e ", inputs).equals(new CantonSources.Target(3, 14)),
                "raw hex pair with spaces");
        check(CantonSources.resolve("06:07", inputs).equals(new CantonSources.Target(6, 2)),
                "raw pair with a stale name: the name ID always comes from the device list");
        boolean rejected = false;
        try {
            CantonSources.resolve("HDMI9", inputs);
        } catch (CantonSources.UnresolvableInputException e) {
            rejected = true;
        }
        check(rejected, "reject unknown name");
    }

    static void statusDecoding() {
        group("1.x status decoding (now DeviceState)");
        DeviceState s = new DeviceState(ModelProfile.GENERIC);
        List<CantonFrame> frames = CantonFrame.parse(hex("FF AA 00 06 02 00 01 01 " // power on
                + "FF AA 00 03 01 00 03 06 02 02 " // HDMI TV / TV / movie
                + "FF AA 00 04 02 00 04 FE 00 0A 0A " // treble -2, mid 0, bass 10
                + "FF AA 00 07 02 00 0B 04 02 02 01 02 01 01 01 01 01 01 " // active 4, stored 1,2,4
                + "FF AA 00 0C 02 00 02 28 46 " // volume 40 of 70
                + "FF AA 00 0B 02 00 01 00")).frames(); // undocumented command 0x0B
        Set<Aspect> all = new java.util.HashSet<>();
        for (CantonFrame f : frames) {
            all.addAll(s.apply(f));
        }
        check(!all.isEmpty(), "status understood");
        check(Boolean.TRUE.equals(s.power()), "power");
        check(s.sourceId() == 6 && s.nameId() == 2 && s.playMode() == 2, "input HDMI TV / movie");
        check(s.treble() == -2 && s.mid() == 0 && s.bass() == 10, "signed EQ");
        check(s.activePreset() == 4 && s.configuredPresets().equals(List.of(1, 2, 4)), "preset and stored presets");
        check(s.volumeRaw() == 40 && s.volumeLimit() == 70, "volume and volume limit");
        check(s.apply(CantonFrame.of(0x0B, TYPE_GET, 0)).isEmpty(), "undocumented command ignored");
        check(s.apply(CantonFrame.of(CMD_STANDBY, TYPE_GET, 7)).isEmpty() && s.power(),
                "implausible power byte ignored (1.x: treated as off)");
    }

    // ---------------------------------------------------------------- new in 2.x

    static void streamDecoder() {
        group("stream decoder");
        FrameStreamDecoder d = new FrameStreamDecoder();
        byte[] frame = CantonFrame.of(CMD_SOURCE, TYPE_SET, 6, 2, 1).toBytes();
        check(d.feed(frame, 4).isEmpty() && d.buffered() == 4, "fragment buffered");
        check(d.feed(Arrays.copyOfRange(frame, 4, frame.length), frame.length - 4).size() == 1, "fragment joined");
        byte[] two = new byte[frame.length * 2];
        System.arraycopy(frame, 0, two, 0, frame.length);
        System.arraycopy(frame, 0, two, frame.length, frame.length);
        check(d.feed(two, two.length).size() == 2 && d.buffered() == 0, "two frames in one read");
        check(CantonFrame.parse(hex("FF AA 05 06 01 00 01 01 FF AA 00 06 01 00 01 00")).frames().size() == 1,
                "header with byte 2 != 0 skipped");
        check(CantonFrame.parse(hex("FF AA 00 06 01 FF FF FF AA 00 06 01 00 01 00")).frames().size() == 1,
                "absurd length resynchronised");
        byte[] garbage = new byte[FrameStreamDecoder.MAX_BUFFER + 100];
        garbage[0] = (byte) 0xFF;
        garbage[1] = (byte) 0xAA;
        garbage[5] = 0x0F; // claims 4095 bytes that never complete
        garbage[6] = (byte) 0xFF;
        d.feed(garbage, garbage.length);
        check(d.buffered() <= FrameStreamDecoder.MAX_BUFFER, "buffer bounded");
    }

    static void sourcesAndModes() throws Exception {
        group("inputs and sound modes");
        Map<Integer, Integer> sb = new LinkedHashMap<>();
        sb.put(1, 3);
        sb.put(2, 17);
        sb.put(6, 2);
        sb.put(7, 5);
        sb.put(21, 20);
        sb.put(23, 19);
        check(CantonSources.label(2, 17).equals("HDMI 2 (PC)"), "label with assigned name");
        check(CantonSources.label(23, 19).equals("NET"), "name equal to source not repeated");
        check(CantonSources.label(7, 1).equals("OPT 1"), "unassigned name omitted");
        check(CantonSources.resolve("HDMI_2", sb).equals(new CantonSources.Target(2, 17)), "physical key");
        check(CantonSources.resolve("hdmi 2", sb).equals(new CantonSources.Target(2, 17)), "physical label");
        check(CantonSources.resolve("PC", sb).equals(new CantonSources.Target(2, 17)), "assigned name");
        check(CantonSources.resolve("TV", sb).equals(new CantonSources.Target(6, 2)), "1.x name TV");
        check(CantonSources.resolve("BT", sb).equals(new CantonSources.Target(21, 20)), "BT");
        boolean missing = false;
        try {
            CantonSources.resolve("OPT_2", sb);
        } catch (CantonSources.UnresolvableInputException e) {
            missing = true;
        }
        check(missing, "input not reported by the device is refused");
        Map<Integer, Integer> dup = Map.of(1, 2, 2, 2);
        boolean ambiguous = false;
        try {
            CantonSources.resolve("TV", dup);
        } catch (CantonSources.UnresolvableInputException e) {
            ambiguous = e.getMessage().contains("several");
        }
        check(ambiguous, "ambiguous name refused");
        boolean noList = false;
        try {
            CantonSources.resolve("NET", Map.of());
        } catch (CantonSources.UnresolvableInputException e) {
            noList = true;
        }
        check(noList, "nothing is sent while the input list is unknown");
        // 1.x values on a device where the input carries no name ("---")
        Map<Integer, Integer> plain = Map.of(6, 1, 15, 1, 21, 20, 23, 19);
        check(CantonSources.resolve("TV", plain).equals(new CantonSources.Target(6, 1)), "1.x TV -> HDMI TV");
        check(CantonSources.resolve("aux", plain).equals(new CantonSources.Target(15, 1)), "1.x AUX -> AUX 1");
        Map<Integer, Integer> twoAux = Map.of(15, 1, 16, 1);
        boolean auxAmbiguous = false;
        try {
            CantonSources.resolve("AUX", twoAux);
        } catch (CantonSources.UnresolvableInputException e) {
            auxAmbiguous = e.getMessage().contains("ambiguous");
        }
        check(auxAmbiguous, "1.x AUX with two AUX inputs is refused");
        Map<Integer, Integer> renamed = Map.of(6, 4, 2, 2); // HDMI TV renamed to SAT, HDMI 2 named TV
        check(CantonSources.resolve("TV", renamed).equals(new CantonSources.Target(2, 2)),
                "an assigned name wins over the 1.x fallback");
        boolean bdp = false;
        try {
            CantonSources.resolve("BDP", plain);
        } catch (CantonSources.UnresolvableInputException e) {
            bdp = true;
        }
        check(bdp, "a name that is not assigned is refused");
        check(CantonSources.isKnownSource(6) && !CantonSources.isKnownSource(30) && !CantonSources.isKnownName(25),
                "unknown codes recognised");
        check(CantonSources.key(30).equals("SRC_30") && CantonSources.label(30, 25).equals("Source 30"),
                "unknown codes kept as SRC_<id>");
        check(CantonSources.isNetworkSource(23, 19) && CantonSources.isNetworkSource(21, 20)
                && !CantonSources.isNetworkSource(6, 2), "network sources");
        check(SoundMode.parse("night") == SoundMode.NIGHT && SoundMode.parse("6") == SoundMode.DISCRETE,
                "sound mode by name and number");
        check(SoundMode.parse("8") == null && SoundMode.parse("0") == null && SoundMode.parse("300") == null,
                "invalid sound mode codes refused (1.x truncated to a byte)");
        check(SoundMode.nameOf(8).equals("MOVIE") && SoundMode.nameOf(9).equals("9"), "mode names");
    }

    static void modelProfiles() {
        group("model profiles");
        check(ModelProfile.fromName("Smart Soundbar 10") == ModelProfile.SOUNDBAR_10, "CAST_MODEL name");
        check(ModelProfile.fromName("smart soundbox 3") == ModelProfile.SOUNDBOX_3, "case-insensitive");
        check(ModelProfile.fromName("SOUNDBOX_3") == ModelProfile.SOUNDBOX_3, "enum name");
        check(ModelProfile.fromName("Nest Audio") == ModelProfile.GENERIC, "foreign model is generic");
        String[][] names = { { "Canton Smart Soundbox 3", "SOUNDBOX_3", "UNSPECIFIED" },
                { "Smart Soundbox 3", "SOUNDBOX_3", "UNSPECIFIED" }, { "Smart Soundbox 3 S1", "SOUNDBOX_3", "S1" },
                { "Smart Soundbox 3 S2", "SOUNDBOX_3", "S2" },
                { "Canton Smart Soundbar 10", "SOUNDBAR_10", "UNSPECIFIED" },
                { "Smart Soundbar 10", "SOUNDBAR_10", "UNSPECIFIED" }, { "Smart Soundbar 10 S1", "SOUNDBAR_10", "S1" },
                { "Smart Soundbar 10 S2", "SOUNDBAR_10", "S2" },
                { "  canton  SMART soundbar-10 (s2) ", "SOUNDBAR_10", "S2" },
                { "Smart Soundbar 10 Gen 2", "SOUNDBAR_10", "S2" }, { "Smart Soundbar 10 S3", "SOUNDBAR_10", "OTHER" },
                { "Smart Soundbar 9", "SOUNDBAR_9", "UNSPECIFIED" }, { "Smart Connect 5.1 S2", "CONNECT_51", "S2" },
                { "Smart Soundbar 100", "GENERIC", "UNSPECIFIED" }, { "Soundbar 10 Pro", "GENERIC", "UNSPECIFIED" },
                { "", "GENERIC", "UNSPECIFIED" } };
        for (String[] n : names) {
            ModelProfile.ModelInfo info = ModelProfile.parse(n[0]);
            check(info.profile().name().equals(n[1]) && info.generation().name().equals(n[2]),
                    "model '" + n[0] + "' -> " + n[1] + " " + n[2] + " (got " + info.profile() + " "
                            + info.generation() + ")");
        }
        check(ModelProfile.parse("Smart Soundbar 10 S2").describe().equals("SOUNDBAR_10 S2"), "profile property");
        check(ModelProfile.GENERIC.menuIds().isEmpty(), "generic model has no menu IDs");
        check(ModelProfile.SOUNDBOX_3.menuId(MenuSetting.STANDBY_MODE) == 35
                && ModelProfile.SOUNDBAR_10.menuId(MenuSetting.STANDBY_MODE) == 36, "standby mode IDs differ");
        check(ModelProfile.SOUNDBOX_3.menuId(MenuSetting.CEC) == null
                && ModelProfile.SOUNDBOX_3.menuId(MenuSetting.DRC) == null, "Soundbox 3 has no CEC/DRC");
        check(ModelProfile.SOUNDBAR_10.menuIds().size() == 13 && ModelProfile.SOUNDBOX_3.menuIds().size() == 8,
                "number of settings per model (no subwoofer level)");
        check(MenuSetting.TOUCH_PANEL.inverted && !MenuSetting.CEC.inverted, "touch panel inverted");
        check(MenuSetting.STANDBY_MODE.optionValue("network") == 1 && !MenuSetting.RF_POWER.isValid(2),
                "option codes");
        check(!MenuSetting.MAX_VOLUME.isValid(71) && MenuSetting.MAX_VOLUME.isValid(0), "ranges");
        // neither app (Soundbar 10, Soundbox 3) shows a subwoofer level; the reference ID answers, its meaning is
        // unknown
        check(MenuSetting.byChannel("subwooferLevel") == null, "no subwoofer level channel");
        // the app shows "input stream display" as Auto/Manual; a Soundbar 10 set to Auto answered 1
        check(MenuSetting.INPUT_STREAM_DISPLAY.kind == MenuSetting.Kind.OPTION
                && "AUTO".equals(ModelProfile.SOUNDBAR_10.options(MenuSetting.INPUT_STREAM_DISPLAY).get(1))
                && "MANUAL".equals(ModelProfile.SOUNDBAR_10.options(MenuSetting.INPUT_STREAM_DISPLAY).get(0)),
                "input stream display is an option: 1 = AUTO, 0 = MANUAL");
    }

    /**
     * Value codes of the Smart Soundbox 3, measured on firmware p15493.7128.060 by changing each setting in the Canton
     * app and reading the raw menu value. The Soundbar 10 keeps the reference codes.
     */
    static void soundbox3ValueCodes() {
        group("Soundbox 3 value codes (measured)");
        ModelProfile box = ModelProfile.SOUNDBOX_3;
        ModelProfile bar = ModelProfile.SOUNDBAR_10;
        check("OFF".equals(box.options(MenuSetting.SLEEP_TIMER).get(0))
                && "MIN_15".equals(box.options(MenuSetting.SLEEP_TIMER).get(1))
                && "MIN_30".equals(box.options(MenuSetting.SLEEP_TIMER).get(2))
                && "MIN_45".equals(box.options(MenuSetting.SLEEP_TIMER).get(3))
                && "MIN_60".equals(box.options(MenuSetting.SLEEP_TIMER).get(4)), "Soundbox 3 sleep timer: 0 = off");
        check("MIN_15".equals(bar.options(MenuSetting.SLEEP_TIMER).get(0))
                && "OFF".equals(bar.options(MenuSetting.SLEEP_TIMER).get(4)), "Soundbar 10 sleep timer unchanged");
        check("NETWORK".equals(box.options(MenuSetting.STANDBY_MODE).get(0))
                && "ECO".equals(box.options(MenuSetting.STANDBY_MODE).get(1))
                && "SIGNAL".equals(box.options(MenuSetting.STANDBY_MODE).get(2))
                && "MANUAL".equals(box.options(MenuSetting.STANDBY_MODE).get(3)),
                "Soundbox 3 standby mode: 0 = network, 1 = ECO");
        check(Integer.valueOf(0).equals(box.optionValue(MenuSetting.STANDBY_MODE, "network"))
                && Integer.valueOf(1).equals(bar.optionValue(MenuSetting.STANDBY_MODE, "network")),
                "NETWORK is written as 0 on the Soundbox 3, 1 on the Soundbar 10");
        check(box.optionValue(MenuSetting.STANDBY_MODE, "AUTO") == null, "unknown option key refused");
        check(!box.inverted(MenuSetting.TOUCH_PANEL) && bar.inverted(MenuSetting.TOUCH_PANEL),
                "touch panel: 1 = on on the Soundbox 3, inverted on the Soundbar 10");
        check(box.isValid(MenuSetting.STANDBY_MODE, 2) && !box.isValid(MenuSetting.STANDBY_MODE, 4)
                && !box.isValid(MenuSetting.SLEEP_TIMER, 5), "Soundbox 3 option ranges");
        check(box.eqOffsetEncoded() && !bar.eqOffsetEncoded(), "EQ encoding per model");
        check(box.volumeViaLuci() && !bar.volumeViaLuci(), "Soundbox 3 volume only via LUCI");

        DeviceState s = new DeviceState(box);
        // frame seen on the device with bass set to +2 dB in the app: treble, mid, bass, range
        check(!s.apply(CantonFrame.of(CMD_EQ, TYPE_GET, 6, 6, 8, 6)).isEmpty() && s.treble() == 0 && s.mid() == 0
                && s.bass() == 2 && s.eqRange() == 6, "Soundbox 3 EQ raw 6/6/8 with range 6 = 0/0/+2 dB");
        check(!s.apply(CantonFrame.of(CMD_EQ, TYPE_GET, 0, 12, 6, 6)).isEmpty() && s.treble() == -6 && s.mid() == 6,
                "Soundbox 3 EQ range ends");
        check(s.apply(CantonFrame.of(CMD_EQ, TYPE_GET, 13, 6, 6, 6)).isEmpty() && s.treble() == -6,
                "Soundbox 3 EQ raw above 2 x range refused");
        DeviceState noRange = new DeviceState(box);
        check(noRange.apply(CantonFrame.of(CMD_EQ, TYPE_GET, 6, 6, 6)).isEmpty() && noRange.bass() == null,
                "Soundbox 3 EQ without range byte cannot be decoded: ignored");
        check(box.encodeEq(2, 6) == 8 && box.encodeEq(-6, 6) == 0 && bar.encodeEq(-3, 10) == -3,
                "EQ write encoding per model");
        check(!s.apply(new CantonFrame(CMD_MENU, TYPE_GET, new byte[] { 0, 0, 0, 33, 4 })).isEmpty()
                && s.menuValue(MenuSetting.SLEEP_TIMER) == 4, "Soundbox 3 sleep timer 4 (60 min) accepted");

        // model not configured: until the LSSDP lookup is done the EQ encoding is unknown (seen after a restart: a
        // Soundbox 3 showed +6 dB for 7 s, decoded with the generic profile)
        DeviceState pending = new DeviceState(ModelProfile.GENERIC);
        pending.setProfilePending(true);
        // the frame the device sent after the restart: valid as signed dB too (+6), so only the pending flag stops it
        check(pending.apply(CantonFrame.of(CMD_EQ, TYPE_GET, 6, 6, 6, 6)).isEmpty() && pending.bass() == null,
                "EQ ignored while the model is still being detected");
        pending.setProfile(ModelProfile.SOUNDBOX_3);
        check(!pending.apply(CantonFrame.of(CMD_EQ, TYPE_GET, 6, 6, 8, 6)).isEmpty() && pending.bass() == 2,
                "after detection the EQ is decoded with the detected model");
        DeviceState notFound = new DeviceState(ModelProfile.GENERIC);
        notFound.setProfilePending(true);
        notFound.setProfilePending(false); // lookup gave no model: generic decoding as before
        check(!notFound.apply(CantonFrame.of(CMD_EQ, TYPE_GET, 2, 3, 0, 10)).isEmpty() && notFound.treble() == 2,
                "no model found: EQ decoded as signed dB");
        DeviceState changed = new DeviceState(ModelProfile.SOUNDBAR_10);
        changed.apply(CantonFrame.of(CMD_EQ, TYPE_GET, 2, 3, 0, 10));
        changed.setProfile(ModelProfile.SOUNDBOX_3);
        check(changed.treble() == null && changed.eqRange() == null,
                "a profile change forgets EQ values decoded before");
    }

    static void deviceStateValidation() {
        group("device state validation");
        DeviceState s = new DeviceState(ModelProfile.SOUNDBOX_3);
        check(s.apply(CantonFrame.of(CMD_EQ, TYPE_GET, 40, 0, 0, 10)).isEmpty() && s.treble() == null,
                "EQ outside range refused");
        DeviceState noRange = new DeviceState(ModelProfile.SOUNDBAR_10);
        check(!noRange.apply(CantonFrame.of(CMD_EQ, TYPE_GET, 2, 0, 0xFD)).isEmpty() && noRange.bass() == -3
                && noRange.eqRange() == null, "EQ without range byte: values shown, range unknown (no guess)");
        noRange.reset();
        check(noRange.bass() == null && noRange.power() == null && noRange.profile() == ModelProfile.SOUNDBAR_10,
                "reset forgets device values, keeps the profile");
        check(s.apply(CantonFrame.of(CMD_VOLUME, TYPE_GET, 150)).isEmpty(), "volume > 100 refused");
        check(s.apply(CantonFrame.of(CMD_SOURCE, TYPE_SET, 0, 1, 1)).isEmpty(), "source 0 refused");
        check(s.apply(CantonFrame.of(CMD_PRESET, TYPE_ACTION, 3, 1)).contains(Aspect.PRESET)
                && s.activePreset() == 3, "preset push");
        check(s.apply(CantonFrame.of(CMD_SOURCE_INFO, TYPE_GET, 15, 18, 1, 21, 20, 1, 23, 19, 1))
                .contains(Aspect.INPUTS) && s.inputMap().size() == 3, "input list");
        check(s.apply(new CantonFrame(CMD_MENU, TYPE_GET, new byte[] { 0, 0, 0, 35, 1 })).contains(Aspect.MENU)
                && s.menuValue(MenuSetting.STANDBY_MODE) == 1, "menu value mapped via model");
        check(s.apply(new CantonFrame(CMD_MENU, TYPE_GET, new byte[] { 0, 0, 0, 35, 9 })).isEmpty()
                && s.menuValue(MenuSetting.STANDBY_MODE) == 1, "invalid menu value refused");
        check(s.apply(new CantonFrame(CMD_MENU, TYPE_GET, new byte[] { 0, 0, 0, 36, 1 })).contains(Aspect.MENU)
                && s.menuValue(MenuSetting.INPUT_SELECTION) == 1, "Soundbox 3 ID 36 is input selection");
        DeviceState generic = new DeviceState(ModelProfile.GENERIC);
        check(generic.apply(new CantonFrame(CMD_MENU, TYPE_GET, new byte[] { 0, 0, 0, 35, 1 })).isEmpty(),
                "menu frames ignored without model");
        check(s.applyNetVolume(" 42 ") && s.netVolume() == 42 && !s.applyNetVolume("abc"), "LUCI volume");
    }

    static void luciCodec() {
        group("LUCI codec");
        byte[] reg = LuciClient.encode(LuciClient.TYPE_SET, LuciClient.MID_REGISTER, "10.0.0.5");
        check(reg.length == 18 && reg[2] == 2 && reg[3] == 3 && reg[4] == 0 && reg[8] == 8 && reg[9] == 0,
                "request is little-endian");
        byte[] answer = new byte[] { 0, 0, 1, 0, 64, 0, 0, 0, 0, 2, '4', '2' };
        LuciClient.Message m = LuciClient.decode(answer, 0, answer.length);
        check(m != null && m.mid() == 64 && m.payload().equals("42"), "answer is big-endian");
        check(LuciClient.decode(answer, 0, 11) == null, "incomplete answer");
    }

    static void lssdp() throws Exception {
        group("LSSDP");
        String answer = "HTTP/1.1 200 OK\r\nUSN: 00:00:5E:00:53:03\r\nDeviceName: Speaker\r\n"
                + "CAST_MODEL: Smart Soundbox 3\r\nFWVERSION: 1.2.3\r\nPORT: 7777\r\n\r\n";
        LssdpScanner.Device d = LssdpScanner.parse(answer, "192.168.1.20");
        check(d != null && d.usn().equals("00:00:5E:00:53:03") && d.model().equals("Smart Soundbox 3")
                && d.firmware().equals("1.2.3") && d.luciPort() == 7777, "answer parsed");
        check(LssdpScanner.parse("HTTP/1.1 200 OK\r\nDeviceName: x\r\n", "h") == null, "answer without USN refused");
        java.util.Locale before = java.util.Locale.getDefault();
        try {
            java.util.Locale.setDefault(java.util.Locale.forLanguageTag("tr-TR")); // "i".toUpperCase() is a dotted İ
            LssdpScanner.Device tr = LssdpScanner.parse(answer, "192.168.1.20");
            check(tr != null && "Speaker".equals(tr.name()), "header names do not depend on the default locale");
        } finally {
            java.util.Locale.setDefault(before);
        }
        check(LssdpScanner.parse("GET / HTTP/1.1\r\nUSN: x\r\n", "h") == null, "not an LSSDP answer");

        // real UDP round trip against a local responder
        try (DatagramSocket responder = new DatagramSocket(0, InetAddress.getLoopbackAddress())) {
            Thread t = new Thread(() -> {
                try {
                    byte[] buf = new byte[2048];
                    DatagramPacket p = new DatagramPacket(buf, buf.length);
                    responder.receive(p);
                    String req = new String(p.getData(), 0, p.getLength(), StandardCharsets.UTF_8);
                    if (req.contains(LssdpScanner.SEARCH_TARGET)) {
                        byte[] a = answer.getBytes(StandardCharsets.UTF_8);
                        responder.send(new DatagramPacket(a, a.length, p.getSocketAddress()));
                    }
                } catch (Exception e) {
                    // test fails below
                }
            });
            t.start();
            LssdpScanner scanner = new LssdpScanner(
                    List.of(new InetSocketAddress(InetAddress.getLoopbackAddress(), responder.getLocalPort())),
                    msg -> {
                    });
            List<LssdpScanner.Device> found = scanner.scan(800);
            check(found.size() == 1 && found.get(0).host().equals("127.0.0.1"), "UDP scan finds the responder");
        }
    }
}
