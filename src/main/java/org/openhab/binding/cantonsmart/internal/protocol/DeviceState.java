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

import static org.openhab.binding.cantonsmart.internal.protocol.CantonFrame.*;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Device state as <b>confirmed by the device</b> (answers and push messages). Commands never write into this object;
 * a value only changes when the device reports it. A field is null while it is unknown.
 *
 * A new instance is created for every handler session, so values of an earlier session are never reused.
 *
 * @author Jannis Munz - Initial contribution
 */
public class DeviceState {

    public enum Aspect {
        POWER,
        INPUTS,
        SOURCE,
        EQ,
        VOLUME,
        MUTE,
        PRESET,
        MENU,
        NET_VOLUME
    }

    public static final int MAX_EQ_RANGE = 30;

    private volatile ModelProfile profile;
    /** True while the model is still being detected: EQ encoding differs per model, so EQ frames are ignored. */
    private boolean profilePending;

    private Boolean power;
    private final Map<Integer, Integer> inputMap = new LinkedHashMap<>();
    private Integer sourceId;
    private Integer nameId;
    private Integer playMode;
    private Integer treble;
    private Integer mid;
    private Integer bass;
    private Integer eqRange;
    private Integer volumeRaw;
    /** Byte 1 of the VOLUME answer: the "Max Volume" limit set on the device (measured), not the volume scale. */
    private Integer volumeLimit;
    private Boolean muted;
    private Integer activePreset;
    private List<Integer> configuredPresets;
    private Integer netVolume;
    private final Map<MenuSetting, Integer> menu = new EnumMap<>(MenuSetting.class);

    public DeviceState(ModelProfile profile) {
        this.profile = profile;
    }

    /**
     * Applies a frame from the device after validating it.
     *
     * @return the aspects that the frame updated; empty if the frame was unknown or implausible
     */
    public synchronized Set<Aspect> apply(CantonFrame f) {
        Set<Aspect> changed = EnumSet.noneOf(Aspect.class);
        int len = f.length();
        switch (f.getCommand()) {
            case CMD_STANDBY:
                if (len >= 1 && f.u8(0) <= 1) {
                    power = f.u8(0) == 1;
                    changed.add(Aspect.POWER);
                }
                break;
            case CMD_SOURCE_INFO:
                if (len >= 3) {
                    Map<Integer, Integer> map = new LinkedHashMap<>();
                    for (int i = 0; i + 2 < len; i += 3) {
                        int src = f.u8(i);
                        if (src > 0) {
                            map.put(src, f.u8(i + 1));
                        }
                    }
                    if (!map.isEmpty()) {
                        inputMap.clear();
                        inputMap.putAll(map);
                        changed.add(Aspect.INPUTS);
                    }
                }
                break;
            case CMD_SOURCE:
                if (len >= 3 && f.u8(0) > 0) {
                    sourceId = f.u8(0);
                    nameId = f.u8(1);
                    playMode = f.u8(2);
                    changed.add(Aspect.SOURCE);
                }
                break;
            case CMD_EQ:
                if (len >= 3) {
                    // the range byte is only taken from the device; without it EQ values are shown but not written
                    if (profilePending) {
                        break;
                    }
                    Integer range = len >= 4 && f.u8(3) > 0 && f.u8(3) <= MAX_EQ_RANGE ? f.u8(3) : null;
                    int bound = range != null ? range : MAX_EQ_RANGE;
                    int t;
                    int m;
                    int b;
                    if (profile.eqOffsetEncoded()) {
                        // dB + range; without the range byte the values cannot be decoded
                        if (range == null) {
                            break;
                        }
                        t = f.u8(0) - range;
                        m = f.u8(1) - range;
                        b = f.u8(2) - range;
                    } else {
                        t = f.s8(0);
                        m = f.s8(1);
                        b = f.s8(2);
                    }
                    if (Math.abs(t) <= bound && Math.abs(m) <= bound && Math.abs(b) <= bound) {
                        treble = t;
                        mid = m;
                        bass = b;
                        eqRange = range;
                        changed.add(Aspect.EQ);
                    }
                }
                break;
            case CMD_VOLUME:
                if (len >= 1 && f.u8(0) <= 100) {
                    volumeRaw = f.u8(0);
                    if (len >= 2 && f.u8(1) > 0 && f.u8(1) <= 100) {
                        volumeLimit = f.u8(1);
                    }
                    changed.add(Aspect.VOLUME);
                }
                break;
            case CMD_MUTE:
                if (len >= 1 && f.u8(0) <= 1) {
                    muted = f.u8(0) == 1;
                    changed.add(Aspect.MUTE);
                }
                break;
            case CMD_PRESET:
                if (len >= 11 && f.getType() != TYPE_ACTION && f.u8(0) <= 10) {
                    activePreset = f.u8(0);
                    List<Integer> configured = new ArrayList<>();
                    for (int i = 1; i <= 10; i++) {
                        if (f.u8(i) == 2) {
                            configured.add(i);
                        }
                    }
                    configuredPresets = configured;
                    changed.add(Aspect.PRESET);
                } else if (len == 2 && f.u8(1) == 1 && f.u8(0) >= 1 && f.u8(0) <= 10) {
                    activePreset = f.u8(0); // recall notification (hardware button or app)
                    changed.add(Aspect.PRESET);
                }
                break;
            case CMD_MENU:
                if (len >= 5) {
                    long id = f.u32(0);
                    int value = f.s8(4);
                    for (Map.Entry<MenuSetting, Integer> e : profile.menuIds().entrySet()) {
                        if (e.getValue() == id && profile.isValid(e.getKey(), value)) {
                            menu.put(e.getKey(), value);
                            changed.add(Aspect.MENU);
                        }
                    }
                }
                break;
            default:
                break;
        }
        return changed;
    }

    /** Applies the LUCI volume (0–100) reported for the NET/BT sources. */
    public synchronized boolean applyNetVolume(String payload) {
        try {
            int v = Integer.parseInt(payload.trim());
            if (v >= 0 && v <= 100) {
                netVolume = v;
                return true;
            }
        } catch (NumberFormatException e) {
            // ignore
        }
        return false;
    }

    /** Forgets every device value (after a persistent communication error); the profile is kept. */
    public synchronized void reset() {
        power = null;
        inputMap.clear();
        sourceId = null;
        nameId = null;
        playMode = null;
        treble = null;
        mid = null;
        bass = null;
        eqRange = null;
        volumeRaw = null;
        volumeLimit = null;
        muted = null;
        activePreset = null;
        configuredPresets = null;
        netVolume = null;
        menu.clear();
    }

    /** Forgets one menu value (setting found unsupported). */
    public synchronized void forgetMenu(MenuSetting setting) {
        menu.remove(setting);
    }

    public ModelProfile profile() {
        return profile;
    }

    /** Sets the model once it is known (detection runs after the session started); clears menu values. */
    public synchronized void setProfile(ModelProfile profile) {
        profilePending = false;
        if (this.profile != profile) {
            this.profile = profile;
            menu.clear();
            // decoded with the encoding of the previous profile
            treble = null;
            mid = null;
            bass = null;
            eqRange = null;
        }
    }

    public synchronized boolean isProfilePending() {
        return profilePending;
    }

    /** Marks the model as still being detected (true) or the current profile as final (false). */
    public synchronized void setProfilePending(boolean pending) {
        profilePending = pending;
    }

    public synchronized Boolean power() {
        return power;
    }

    public synchronized Map<Integer, Integer> inputMap() {
        return Collections.unmodifiableMap(new LinkedHashMap<>(inputMap));
    }

    public synchronized Integer sourceId() {
        return sourceId;
    }

    public synchronized Integer nameId() {
        return nameId;
    }

    public synchronized Integer playMode() {
        return playMode;
    }

    public synchronized Integer treble() {
        return treble;
    }

    public synchronized Integer mid() {
        return mid;
    }

    public synchronized Integer bass() {
        return bass;
    }

    /** EQ range as reported by the device, or null if the device did not report it. */
    public synchronized Integer eqRange() {
        return eqRange;
    }

    public synchronized Integer volumeRaw() {
        return volumeRaw;
    }

    public synchronized Integer volumeLimit() {
        return volumeLimit;
    }

    public synchronized Boolean muted() {
        return muted;
    }

    public synchronized Integer activePreset() {
        return activePreset;
    }

    public synchronized List<Integer> configuredPresets() {
        return configuredPresets == null ? null : List.copyOf(configuredPresets);
    }

    public synchronized Integer netVolume() {
        return netVolume;
    }

    public synchronized Integer menuValue(MenuSetting s) {
        return menu.get(s);
    }

    public synchronized boolean isNetworkSource() {
        return CantonSources.isNetworkSource(sourceId, nameId);
    }
}
