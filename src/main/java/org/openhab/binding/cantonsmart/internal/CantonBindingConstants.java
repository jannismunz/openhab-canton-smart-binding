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

import java.util.Set;

import org.openhab.core.thing.ThingTypeUID;

/**
 * Constants of the Canton Smart binding.
 *
 * @author Jannis Munz - Initial contribution
 */
public final class CantonBindingConstants {

    public static final String BINDING_ID = "cantonsmart";

    public static final ThingTypeUID THING_TYPE_DEVICE = new ThingTypeUID(BINDING_ID, "device");
    public static final Set<ThingTypeUID> SUPPORTED_THING_TYPES = Set.of(THING_TYPE_DEVICE);

    // channels present on every device (IDs of 1.x kept)
    public static final String CHANNEL_POWER = "power";
    public static final String CHANNEL_VOLUME = "volume";
    public static final String CHANNEL_MUTE = "mute";
    public static final String CHANNEL_INPUT = "input";
    public static final String CHANNEL_PHYSICAL_SOURCE = "physicalSource";
    public static final String CHANNEL_SOUND_MODE = "soundMode";
    public static final String CHANNEL_PRESET = "preset";
    public static final String CHANNEL_BASS = "bass";
    public static final String CHANNEL_MID = "mid";
    public static final String CHANNEL_TREBLE = "treble";
    public static final String CHANNEL_BT_PAIRING = "btPairing";

    // configuration
    public static final String CONFIG_HOST = "host";
    public static final String CONFIG_MODEL = "model";

    // properties
    public static final String PROPERTY_USN = "usn";
    public static final String PROPERTY_DEVICE_NAME = "deviceName";
    public static final String PROPERTY_TUNNEL_MODE = "tunnelMode";
    /** Parsed model: family and generation, e.g. "SOUNDBAR_10 S2". */
    public static final String PROPERTY_PROFILE = "deviceProfile";
    /** Generation from the model name: S1, S2 or unspecified. */
    public static final String PROPERTY_GENERATION = "generation";
    /** Menu settings that answered with a valid value on this device. */
    public static final String PROPERTY_SETTINGS_CONFIRMED = "settingsConfirmed";
    /** Menu settings the device did not answer (or answered with an invalid value); not offered and not polled. */
    public static final String PROPERTY_SETTINGS_UNSUPPORTED = "settingsUnsupported";

    private CantonBindingConstants() {
    }
}
