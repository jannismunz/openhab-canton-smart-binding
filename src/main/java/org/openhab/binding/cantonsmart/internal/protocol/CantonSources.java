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

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Inputs of a Canton device.
 *
 * An input is addressed by its physical source (HDMI 1, OPT 1, NET, ...). Each physical source carries a name chosen
 * on the device under "System Setup → Input Setup → Input Name" (TV, PC, BDP, ...). Both tables come from the
 * thecodingdad/ha-canton reference; the device reports the actual list with tunnel command 2,2 (SOURCE_INFO).
 *
 * The channel value of an input is the stable physical key (e.g. {@code HDMI_2}); the label shown in the UI
 * contains the configured name (e.g. "HDMI 2 (PC)").
 *
 * @author Jannis Munz - Initial contribution
 */
public final class CantonSources {

    public static final int NAME_UNASSIGNED = 1;
    public static final int NAME_NET = 19;
    public static final int NAME_BT = 20;
    public static final int SOURCE_BT = 21;
    public static final int SOURCE_NET = 23;

    private static final Map<Integer, String> PHYSICAL = new LinkedHashMap<>();
    private static final Map<Integer, String> NAMES = new LinkedHashMap<>();
    private static final Pattern RAW = Pattern.compile("^\\s*([0-9A-Fa-f]{1,2})\\s*[:/,]\\s*([0-9A-Fa-f]{1,2})\\s*$");
    private static final Pattern SRC = Pattern.compile("^SRC_(\\d{1,3})$");

    static {
        for (int i = 1; i <= 5; i++) {
            PHYSICAL.put(i, "HDMI " + i);
        }
        PHYSICAL.put(6, "HDMI TV");
        for (int i = 1; i <= 4; i++) {
            PHYSICAL.put(6 + i, "OPT " + i);
        }
        PHYSICAL.put(11, "COAX 1");
        PHYSICAL.put(12, "COAX 2");
        PHYSICAL.put(15, "AUX 1");
        PHYSICAL.put(16, "AUX 2");
        PHYSICAL.put(20, "USB");
        PHYSICAL.put(SOURCE_BT, "BT");
        PHYSICAL.put(22, "WIRELESS");
        PHYSICAL.put(SOURCE_NET, "NET");

        String[] names = { null, "---", "TV", "BDP", "SAT", "CD", "DVD", "CAM", "REC", "PAD", "POD", "TAB", "TUN",
                "DAB", "PS", "VCR", "ATV", "PC", "AUX", "NET", "BT" };
        for (int i = 1; i < names.length; i++) {
            NAMES.put(i, names[i]);
        }
    }

    private CantonSources() {
    }

    /** Stable channel value of a physical source, e.g. {@code HDMI_TV}; unknown sources give {@code SRC_<id>}. */
    public static String key(int sourceId) {
        String label = PHYSICAL.get(sourceId);
        return label == null ? "SRC_" + sourceId : label.replace(' ', '_');
    }

    /** Human readable name of the physical connection, e.g. "HDMI TV". */
    public static String physicalLabel(int sourceId) {
        return PHYSICAL.getOrDefault(sourceId, "Source " + sourceId);
    }

    /** Name assigned on the device, or null if unassigned or unknown. */
    public static String inputName(int nameId) {
        if (nameId == NAME_UNASSIGNED) {
            return null;
        }
        return NAMES.get(nameId);
    }

    /** UI label: physical source plus the assigned name when it adds information, e.g. "HDMI 2 (PC)". */
    public static String label(int sourceId, int nameId) {
        String physical = physicalLabel(sourceId);
        String name = inputName(nameId);
        return name == null || name.equalsIgnoreCase(physical) ? physical : physical + " (" + name + ")";
    }

    public static boolean isNetworkSource(Integer sourceId, Integer nameId) {
        return (nameId != null && (nameId == NAME_NET || nameId == NAME_BT))
                || (sourceId != null && (sourceId == SOURCE_NET || sourceId == SOURCE_BT));
    }

    /** Target of an input command. */
    public record Target(int sourceId, int nameId) {
    }

    /** Thrown for commands that cannot be mapped unambiguously. */
    public static final class UnresolvableInputException extends Exception {
        private static final long serialVersionUID = 1L;

        public UnresolvableInputException(String message) {
            super(message);
        }
    }

    public static boolean isKnownSource(int sourceId) {
        return PHYSICAL.containsKey(sourceId);
    }

    public static boolean isKnownName(int nameId) {
        return NAMES.containsKey(nameId);
    }

    /**
     * Input values of version 1.x that are not an input name on every device: if no input carries the name, they are
     * mapped to the physical input they stood for in 1.x, provided the device reports exactly one such input.
     */
    private static final Map<String, List<Integer>> LEGACY = Map.of( //
            "TV", List.of(6), // 1.x: "TV (HDMI ARC)"
            "AUX", List.of(15, 16), //
            "NET", List.of(SOURCE_NET), //
            "BT", List.of(SOURCE_BT));

    /**
     * Resolves an input command against the input list reported by the device (sourceId → nameId).
     *
     * Accepted, in this order: a raw pair {@code SS:NN} (hex, as in 1.x), a physical key or label ({@code HDMI_2},
     * "HDMI 2", {@code SRC_17}), an input name assigned on the device (TV, PC, ...; must be unique), and the 1.x values
     * TV, AUX, NET, BT as a fallback (see {@link #LEGACY}). Only inputs that the device reported are ever returned; the
     * name ID always comes from the device list, so a stale or wrong name in a raw pair cannot be sent.
     */
    public static Target resolve(String command, Map<Integer, Integer> inputMap) throws UnresolvableInputException {
        String c = command.trim();
        String upper = c.toUpperCase(Locale.ROOT);
        if (inputMap.isEmpty()) {
            throw new UnresolvableInputException("input " + c + " not changed: the device did not report its inputs");
        }

        Integer source = null;
        Matcher raw = RAW.matcher(c);
        Matcher src = SRC.matcher(upper);
        if (raw.matches()) {
            source = Integer.parseInt(raw.group(1), 16);
        } else if (src.matches()) {
            source = Integer.valueOf(src.group(1));
        } else {
            String normalized = upper.replace('_', ' ');
            for (Map.Entry<Integer, String> e : PHYSICAL.entrySet()) {
                if (e.getValue().equals(normalized)) {
                    source = e.getKey();
                    break;
                }
            }
        }
        if (source != null) {
            Integer nameId = inputMap.get(source);
            if (nameId == null) {
                throw new UnresolvableInputException("input " + c + " is not reported by the device");
            }
            return new Target(source, nameId);
        }

        Integer nameId = null;
        for (Map.Entry<Integer, String> e : NAMES.entrySet()) {
            if (e.getValue().equals(upper)) {
                nameId = e.getKey();
                break;
            }
        }
        if (nameId != null && nameId != NAME_UNASSIGNED) {
            final Integer wanted = nameId;
            List<Integer> matches = inputMap.entrySet().stream().filter(e -> e.getValue().equals(wanted))
                    .map(Map.Entry::getKey).toList();
            if (matches.size() == 1) {
                return new Target(matches.get(0), nameId);
            }
            if (matches.size() > 1) {
                throw new UnresolvableInputException("input name " + c + " is assigned to several inputs "
                        + matches.stream().map(CantonSources::key).toList() + ", use the physical input instead");
            }
        }
        List<Integer> legacy = LEGACY.get(upper);
        if (legacy != null) {
            List<Integer> present = legacy.stream().filter(inputMap::containsKey).toList();
            if (present.size() == 1) {
                return new Target(present.get(0), inputMap.get(present.get(0)));
            }
            if (present.size() > 1) {
                throw new UnresolvableInputException("input " + c + " is ambiguous on this device "
                        + present.stream().map(CantonSources::key).toList() + ", use the physical input instead");
            }
        }
        if (nameId == null) {
            throw new UnresolvableInputException("unknown input " + c);
        }
        throw new UnresolvableInputException("no input is named " + c + " on this device");
    }
}
