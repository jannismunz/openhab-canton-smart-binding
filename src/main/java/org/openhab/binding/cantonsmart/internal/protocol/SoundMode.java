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

import java.util.Locale;

/**
 * Play (sound) modes, IDs from the thecodingdad/ha-canton reference. ID 8 is a second "Movie" code reported by some
 * devices; it is shown as MOVIE but never sent. Which modes a source accepts is not documented: the device decides.
 *
 * @author Jannis Munz - Initial contribution
 */
public enum SoundMode {
    STEREO(1),
    MOVIE(2),
    MUSIC(3),
    NIGHT(4),
    PARTY(5),
    DISCRETE(6),
    PURE(7);

    public final int id;

    SoundMode(int id) {
        this.id = id;
    }

    /** Channel value for a device code; unknown codes are returned as number. */
    public static String nameOf(int id) {
        if (id == 8) {
            return MOVIE.name();
        }
        for (SoundMode m : values()) {
            if (m.id == id) {
                return m.name();
            }
        }
        return String.valueOf(id);
    }

    /** Parses a command (name or number 1–7); returns null if not a known mode. */
    public static SoundMode parse(String value) {
        String v = value.trim().toUpperCase(Locale.ROOT);
        for (SoundMode m : values()) {
            if (m.name().equals(v) || String.valueOf(m.id).equals(v)) {
                return m;
            }
        }
        return null;
    }
}
