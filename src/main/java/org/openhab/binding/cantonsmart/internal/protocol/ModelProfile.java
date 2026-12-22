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

import java.util.Collections;
import java.util.EnumMap;
import java.util.Locale;
import java.util.Map;

/**
 * Canton Smart models and their model-specific OSD menu IDs.
 *
 * Menu IDs come from the thecodingdad/ha-canton reference (reverse engineered from the Canton app). On hardware they
 * were confirmed on a Smart Soundbar 10 and a Smart Soundbox 3 (which uses other value codes, see {@link #SOUNDBOX_3});
 * the other models are untested. {@link #GENERIC} is used when the model is unknown: it has no menu IDs, so the
 * binding never sends a menu command to an unidentified device.
 *
 * @author Jannis Munz - Initial contribution
 */
public enum ModelProfile {

    SOUNDBAR_10("Smart Soundbar 10"),
    SOUNDBAR_9("Smart Soundbar 9"),
    SOUNDDECK_100("Smart Sounddeck 100"),
    SOUNDBOX_3("Smart Soundbox 3"),
    CONNECT_51("Smart Connect 5.1"),
    AMP_51("Smart Amp 5.1"),
    GENERIC("");

    /** Model name as reported in the LSSDP header CAST_MODEL. */
    public final String modelName;
    private final Map<MenuSetting, Integer> menuIds = new EnumMap<>(MenuSetting.class);
    /** Value codes that differ from the reference table in {@link MenuSetting}. */
    private final Map<MenuSetting, Map<Integer, String>> optionCodes = new EnumMap<>(MenuSetting.class);
    private final Map<MenuSetting, Boolean> invertedCodes = new EnumMap<>(MenuSetting.class);
    /** True if EQ bands are sent as dB + range (0 .. 2 x range) instead of signed dB. */
    private boolean eqOffset;
    /** True if the device ignores tunnel volume SETs and takes the volume via LUCI on every input. */
    private boolean volumeViaLuci;

    ModelProfile(String modelName) {
        this.modelName = modelName;
    }

    static {
        // setting:            SB10 SB9  SD100 SBX3 C5.1 A5.1
        ids(MenuSetting.DRC, 19, 19, 19, null, 19, 19);
        ids(MenuSetting.VOICE_CLARITY, 20, 21, 20, 19, 20, 20);
        ids(MenuSetting.SLEEP_TIMER, 33, 33, 33, 33, 33, 33);
        ids(MenuSetting.CEC, 35, 35, 35, null, 35, 35);
        ids(MenuSetting.STANDBY_MODE, 36, 36, 36, 35, 36, 36);
        ids(MenuSetting.INPUT_SELECTION, 38, 38, 38, 36, null, null);
        ids(MenuSetting.MAX_VOLUME, 41, 42, 41, 38, 40, 41);
        ids(MenuSetting.TOUCH_PANEL, 44, null, null, 40, 45, 45);
        ids(MenuSetting.LED_FLASHING, 674, 690, 690, 627, null, null);
        ids(MenuSetting.INPUT_STREAM_DISPLAY, 675, 691, 691, null, null, null);
        ids(MenuSetting.SLAVE_DISPLAY, 676, 692, 692, null, 708, 708);
        ids(MenuSetting.RF_POWER, 67, 67, 67, 66, 66, 65);
        ids(MenuSetting.RF_CHANNEL, 68, 68, 68, null, 67, 66);

        // Smart Soundbox 3, firmware p15493.7128.060: each setting changed in the Canton app and the raw menu value
        // read back (2026-12-07/08). The reference codes are right on a Smart Soundbar 10 (firmware p15493.4290.0,
        // written and checked in the app on 2026-12-12) and are kept for the other models. The app calls standby
        // mode 2 "Auto"; the option key stays SIGNAL.
        SOUNDBOX_3.optionCodes.put(MenuSetting.SLEEP_TIMER,
                MenuSetting.options(0, "OFF", 1, "MIN_15", 2, "MIN_30", 3, "MIN_45", 4, "MIN_60"));
        SOUNDBOX_3.optionCodes.put(MenuSetting.STANDBY_MODE,
                MenuSetting.options(0, "NETWORK", 1, "ECO", 2, "SIGNAL", 3, "MANUAL"));
        SOUNDBOX_3.invertedCodes.put(MenuSetting.TOUCH_PANEL, false);
        // EQ frame with all bands at 0 dB in the app: 06 06 06 06 (treble, mid, bass, range); bass +2 dB: 06 06 08 06
        SOUNDBOX_3.eqOffset = true;
        // on AUX, tunnel volume SETs (one or two bytes) were ignored; a LUCI volume SET set the amplifier (20 -> 14/70)
        SOUNDBOX_3.volumeViaLuci = true;
    }

    private static void ids(MenuSetting setting, Integer sb10, Integer sb9, Integer sd100, Integer sbx3, Integer c51,
            Integer a51) {
        put(SOUNDBAR_10, setting, sb10);
        put(SOUNDBAR_9, setting, sb9);
        put(SOUNDDECK_100, setting, sd100);
        put(SOUNDBOX_3, setting, sbx3);
        put(CONNECT_51, setting, c51);
        put(AMP_51, setting, a51);
    }

    private static void put(ModelProfile p, MenuSetting s, Integer id) {
        if (id != null) {
            p.menuIds.put(s, id);
        }
    }

    /** Menu ID of the setting on this model, or null if the model does not support it (or is unknown). */
    public Integer menuId(MenuSetting setting) {
        return menuIds.get(setting);
    }

    public Map<MenuSetting, Integer> menuIds() {
        return Collections.unmodifiableMap(menuIds);
    }

    /** Device value → option key of an OPTION setting on this model. */
    public Map<Integer, String> options(MenuSetting setting) {
        Map<Integer, String> codes = optionCodes.get(setting);
        return codes != null ? Collections.unmodifiableMap(codes) : setting.options;
    }

    /** True if 0 means "on" for this SWITCH setting on this model. */
    public boolean inverted(MenuSetting setting) {
        return invertedCodes.getOrDefault(setting, setting.inverted);
    }

    /** Validates a device value of the setting on this model (range and, for options, allowed codes). */
    public boolean isValid(MenuSetting setting, int value) {
        if (setting.kind == MenuSetting.Kind.OPTION) {
            return options(setting).containsKey(value);
        }
        return value >= setting.min && value <= setting.max;
    }

    /** Device value of an option key on this model, or null if the key is unknown. */
    public Integer optionValue(MenuSetting setting, String key) {
        for (Map.Entry<Integer, String> e : options(setting).entrySet()) {
            if (e.getValue().equalsIgnoreCase(key.trim())) {
                return e.getKey();
            }
        }
        return null;
    }

    /** True if this model sends EQ bands as dB + range instead of signed dB. */
    public boolean eqOffsetEncoded() {
        return eqOffset;
    }

    /** True if this model takes the volume only via LUCI, also on hardware inputs. */
    public boolean volumeViaLuci() {
        return volumeViaLuci;
    }

    /** Device value of an EQ band in dB for this model. */
    public int encodeEq(int db, int range) {
        return eqOffset ? db + range : db;
    }

    /** Device generation as far as it can be read from the model name. */
    public enum Generation {
        /** The name carries no generation suffix. */
        UNSPECIFIED,
        S1,
        S2,
        /** A suffix like S3 that this binding does not know. */
        OTHER
    }

    /**
     * Parsed model name: family profile, generation and the name as reported.
     *
     * The family decides which menu IDs are tried. The generation is reported as a property only: the reference table
     * does not distinguish generations, so menu settings are confirmed per device by reading them (see handler).
     */
    public record ModelInfo(ModelProfile profile, Generation generation, String reported) {
        public String describe() {
            if (profile == GENERIC) {
                return "unknown";
            }
            return profile.name() + (generation == Generation.UNSPECIFIED ? "" : " " + generation.name());
        }
    }

    private static final java.util.regex.Pattern MODEL_PATTERN = java.util.regex.Pattern
            .compile("^(?:CANTON)?(?:SMART)?(SOUNDBAR10|SOUNDBAR9|SOUNDDECK100|SOUNDBOX3|CONNECT51|AMP51)"
                    + "(?:(?:GENERATION|GEN|S)(\\d))?$");

    /**
     * Parses a model name as reported by the device (LSSDP CAST_MODEL) or entered by the user. Case, spaces,
     * punctuation, the prefixes "Canton" and "Smart" and a generation suffix (S1, S2, "Gen 2") are tolerated, as well
     * as the enum names (SOUNDBAR_10). Unknown names give {@link #GENERIC}.
     */
    public static ModelInfo parse(String name) {
        if (name == null || name.isBlank()) {
            return new ModelInfo(GENERIC, Generation.UNSPECIFIED, "");
        }
        String reported = name.trim();
        String compact = reported.toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]", "");
        java.util.regex.Matcher m = MODEL_PATTERN.matcher(compact);
        if (!m.matches()) {
            return new ModelInfo(GENERIC, Generation.UNSPECIFIED, reported);
        }
        ModelProfile profile = switch (m.group(1)) {
            case "SOUNDBAR10" -> SOUNDBAR_10;
            case "SOUNDBAR9" -> SOUNDBAR_9;
            case "SOUNDDECK100" -> SOUNDDECK_100;
            case "SOUNDBOX3" -> SOUNDBOX_3;
            case "CONNECT51" -> CONNECT_51;
            default -> AMP_51;
        };
        String g = m.group(2);
        Generation generation;
        if (g == null) {
            generation = Generation.UNSPECIFIED;
        } else {
            generation = switch (g) {
                case "1" -> Generation.S1;
                case "2" -> Generation.S2;
                default -> Generation.OTHER;
            };
        }
        return new ModelInfo(profile, generation, reported);
    }

    /** Family profile of a model name; see {@link #parse(String)}. */
    public static ModelProfile fromName(String name) {
        return parse(name).profile();
    }

    public static boolean isCantonModel(String castModel) {
        return fromName(castModel) != GENERIC;
    }
}
