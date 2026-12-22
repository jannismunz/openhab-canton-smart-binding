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
package org.openhab.binding.cantonsmart.internal.discovery;

import static org.openhab.binding.cantonsmart.internal.CantonBindingConstants.*;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import org.openhab.binding.cantonsmart.internal.protocol.ModelProfile;
import org.openhab.core.config.discovery.AbstractDiscoveryService;
import org.openhab.core.config.discovery.DiscoveryResult;
import org.openhab.core.config.discovery.DiscoveryResultBuilder;
import org.openhab.core.thing.Thing;
import org.openhab.core.thing.ThingUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Finds Canton Smart devices via LSSDP. Only answers whose CAST_MODEL is a known Canton Smart model become inbox
 * entries; things are never created automatically. The USN is the representation property, so a device that changes
 * its IP address is not added twice. Registered via
 * OSGI-INF/org.openhab.binding.cantonsmart.internal.discovery.CantonDiscoveryService.xml.
 *
 * @author Jannis Munz - Initial contribution
 */
public class CantonDiscoveryService extends AbstractDiscoveryService {

    private static final int SCAN_TIMEOUT_S = 5;
    private static final int BACKGROUND_INTERVAL_MIN = 10;

    private final Logger logger = LoggerFactory.getLogger(CantonDiscoveryService.class);
    private ScheduledFuture<?> backgroundJob;

    public CantonDiscoveryService() {
        super(SUPPORTED_THING_TYPES, SCAN_TIMEOUT_S, true);
    }

    @Override
    protected void startScan() {
        scan();
    }

    @Override
    protected synchronized void startBackgroundDiscovery() {
        if (backgroundJob == null || backgroundJob.isCancelled()) {
            backgroundJob = scheduler.scheduleWithFixedDelay(this::scan, 30, BACKGROUND_INTERVAL_MIN * 60L,
                    TimeUnit.SECONDS);
        }
    }

    @Override
    protected synchronized void stopBackgroundDiscovery() {
        if (backgroundJob != null) {
            backgroundJob.cancel(true);
            backgroundJob = null;
        }
    }

    private void scan() {
        LssdpScanner scanner = new LssdpScanner(msg -> logger.debug("{}", msg));
        for (LssdpScanner.Device d : scanner.scan((SCAN_TIMEOUT_S - 1) * 1000)) {
            DiscoveryResult result = toResult(d);
            if (result != null) {
                thingDiscovered(result);
            } else {
                logger.debug("ignoring LSSDP answer from {} (model '{}')", d.host(), d.model());
            }
        }
    }

    static DiscoveryResult toResult(LssdpScanner.Device d) {
        ModelProfile profile = ModelProfile.fromName(d.model());
        if (profile == ModelProfile.GENERIC) {
            return null; // only clearly identified Canton devices
        }
        String id = d.usn().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
        if (id.isEmpty()) {
            return null;
        }
        Map<String, Object> props = new HashMap<>();
        props.put(CONFIG_HOST, d.host());
        // the reported name keeps the generation (e.g. "Smart Soundbar 10 S2"); the handler parses it the same way
        props.put(CONFIG_MODEL, d.model().trim());
        if (d.luciPort() != 7777) {
            props.put("luciPort", d.luciPort());
        }
        props.put(PROPERTY_USN, d.usn());
        props.put(Thing.PROPERTY_VENDOR, "Canton");
        props.put(Thing.PROPERTY_MODEL_ID, d.model());
        if (!d.firmware().isEmpty()) {
            props.put(Thing.PROPERTY_FIRMWARE_VERSION, d.firmware());
        }
        if (!d.name().isEmpty()) {
            props.put(PROPERTY_DEVICE_NAME, d.name());
        }
        String label = (d.name().isEmpty() ? "Canton" : d.name()) + " (" + d.model().trim() + ")";
        return DiscoveryResultBuilder.create(new ThingUID(THING_TYPE_DEVICE, id)).withProperties(props)
                .withRepresentationProperty(PROPERTY_USN).withLabel(label).build();
    }
}
