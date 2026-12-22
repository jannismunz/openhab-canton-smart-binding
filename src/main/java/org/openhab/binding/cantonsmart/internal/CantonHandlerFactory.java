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

import org.openhab.core.thing.Thing;
import org.openhab.core.thing.ThingTypeUID;
import org.openhab.core.thing.binding.BaseThingHandlerFactory;
import org.openhab.core.thing.binding.ThingHandler;

/**
 * Creates handlers for Canton Smart things. Registered as OSGi DS component via
 * OSGI-INF/org.openhab.binding.cantonsmart.internal.CantonHandlerFactory.xml (constructor injection of the state
 * description provider).
 *
 * @author Jannis Munz - Initial contribution
 */
public class CantonHandlerFactory extends BaseThingHandlerFactory {

    private final CantonStateDescriptionProvider stateDescriptionProvider;

    public CantonHandlerFactory(CantonStateDescriptionProvider stateDescriptionProvider) {
        this.stateDescriptionProvider = stateDescriptionProvider;
    }

    @Override
    public boolean supportsThingType(ThingTypeUID thingTypeUID) {
        return SUPPORTED_THING_TYPES.contains(thingTypeUID);
    }

    @Override
    protected ThingHandler createHandler(Thing thing) {
        if (THING_TYPE_DEVICE.equals(thing.getThingTypeUID())) {
            return new CantonHandler(thing, stateDescriptionProvider);
        }
        return null;
    }
}
