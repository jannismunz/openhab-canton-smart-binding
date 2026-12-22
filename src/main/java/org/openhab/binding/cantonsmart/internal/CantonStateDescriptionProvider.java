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

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.openhab.core.thing.Channel;
import org.openhab.core.thing.ChannelUID;
import org.openhab.core.thing.type.DynamicStateDescriptionProvider;
import org.openhab.core.types.StateDescription;
import org.openhab.core.types.StateDescriptionFragmentBuilder;
import org.openhab.core.types.StateOption;

/**
 * Provides state options that depend on the device, e.g. the inputs and presets it reports. Registered as OSGi
 * service via OSGI-INF/org.openhab.binding.cantonsmart.internal.CantonStateDescriptionProvider.xml.
 *
 * @author Jannis Munz - Initial contribution
 */
public class CantonStateDescriptionProvider implements DynamicStateDescriptionProvider {

    private final Map<ChannelUID, List<StateOption>> options = new ConcurrentHashMap<>();

    public void setOptions(ChannelUID channel, List<StateOption> stateOptions) {
        options.put(channel, List.copyOf(stateOptions));
    }

    public void removeOptions(ChannelUID channel) {
        options.remove(channel);
    }

    public void removeAllFor(String thingUidPrefix) {
        options.keySet().removeIf(uid -> uid.getAsString().startsWith(thingUidPrefix + ":"));
    }

    @Override
    public StateDescription getStateDescription(Channel channel, StateDescription original, Locale locale) {
        List<StateOption> opts = options.get(channel.getUID());
        if (opts == null) {
            return null;
        }
        StateDescriptionFragmentBuilder builder = original == null ? StateDescriptionFragmentBuilder.create()
                : StateDescriptionFragmentBuilder.create(original);
        return builder.withOptions(opts).build().toStateDescription();
    }
}
