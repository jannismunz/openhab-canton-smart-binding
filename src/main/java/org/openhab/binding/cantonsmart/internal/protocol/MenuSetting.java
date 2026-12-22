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
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * OSD menu settings reachable via tunnel command 5 (MENU_GET/SET). Values and the number of MENU_EXIT commands needed
 * to close the on-screen menu after a SET come from the thecodingdad/ha-canton reference.
 *
 * Lip sync is intentionally missing: the reference transfers 0–200 ms in one signed byte, so values above 127 are not
 * proven to work. The subwoofer level of the reference is missing too: neither the Soundbar 10 nor the Soundbox 3 app
 * shows such a setting, so the meaning of its menu ID could not be confirmed.
 *
 * @author Jannis Munz - Initial contribution
 */
public enum MenuSetting {

    DRC("drc", Kind.SWITCH, 2, false, null, 0, 1),
    VOICE_CLARITY("voiceClarity", Kind.SWITCH, 2, false, null, 0, 1),
    SLEEP_TIMER("sleepTimer", Kind.OPTION, 2, false,
            options(0, "MIN_15", 1, "MIN_30", 2, "MIN_45", 3, "MIN_60", 4, "OFF"), 0, 4),
    CEC("cec", Kind.SWITCH, 2, false, null, 0, 1),
    STANDBY_MODE("standbyMode", Kind.OPTION, 2, false,
            options(0, "ECO", 1, "NETWORK", 2, "SIGNAL", 3, "MANUAL"), 0, 3),
    INPUT_SELECTION("inputSelection", Kind.OPTION, 2, false, options(0, "MANUAL", 1, "AUTO"), 0, 1),
    MAX_VOLUME("volumeLimit", Kind.NUMBER, 2, false, null, 0, 70),
    TOUCH_PANEL("touchPanel", Kind.SWITCH, 2, true, null, 0, 1),
    LED_FLASHING("ledFlashing", Kind.SWITCH, 3, false, null, 0, 1),
    // the Canton app shows this as Auto/Manual; a Smart Soundbar 10 set to Auto answered 1
    INPUT_STREAM_DISPLAY("inputStreamDisplay", Kind.OPTION, 3, false, options(0, "MANUAL", 1, "AUTO"), 0, 1),
    SLAVE_DISPLAY("slaveSpeakerDisplay", Kind.SWITCH, 3, false, null, 0, 1),
    RF_POWER("rfPower", Kind.OPTION, 2, false, options(0, "ECO", 3, "MIDDLE", 5, "MAX"), 0, 5),
    RF_CHANNEL("rfChannel", Kind.OPTION, 2, false, options(0, "AUTO", 7, "2.4G1", 8, "2.4G2", 9, "2.4G3", 10,
            "5.2G1", 11, "5.2G2", 12, "5.2G3", 13, "5.8G1", 14, "5.8G2", 15, "5.8G3"), 0, 15);

    public enum Kind {
        SWITCH,
        OPTION,
        NUMBER
    }

    public final String channelId;
    public final Kind kind;
    /** Number of MENU_EXIT commands that close the OSD again after a SET. */
    public final int exitCount;
    /** True if 0 means "on" (touch panel: 0 = enabled). Reference value; a model may differ, see ModelProfile. */
    public final boolean inverted;
    /** Device value → stable option key (OPTION kind only). Reference codes; a model may differ, see ModelProfile. */
    public final Map<Integer, String> options;
    public final int min;
    public final int max;

    MenuSetting(String channelId, Kind kind, int exitCount, boolean inverted, Map<Integer, String> options, int min,
            int max) {
        this.channelId = channelId;
        this.kind = kind;
        this.exitCount = exitCount;
        this.inverted = inverted;
        this.options = options == null ? Map.of() : Collections.unmodifiableMap(options);
        this.min = min;
        this.max = max;
    }

    static Map<Integer, String> options(Object... pairs) {
        Map<Integer, String> m = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            m.put((Integer) pairs[i], (String) pairs[i + 1]);
        }
        return m;
    }

    /** Validates a device value for this setting (range and, for options, allowed codes). */
    public boolean isValid(int value) {
        if (kind == Kind.OPTION) {
            return options.containsKey(value);
        }
        return value >= min && value <= max;
    }

    public Integer optionValue(String key) {
        for (Map.Entry<Integer, String> e : options.entrySet()) {
            if (e.getValue().equalsIgnoreCase(key.trim())) {
                return e.getKey();
            }
        }
        return null;
    }

    public static MenuSetting byChannel(String channelId) {
        for (MenuSetting s : values()) {
            if (s.channelId.equals(channelId)) {
                return s;
            }
        }
        return null;
    }
}
