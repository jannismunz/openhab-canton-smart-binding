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

/**
 * Thing configuration.
 *
 * @author Jannis Munz - Initial contribution
 */
public class CantonConfiguration {
    public String host = "";
    /** Model name or empty for automatic detection via LSSDP. */
    public String model = "";
    /** Tunnel port (50006). */
    public int port = 50006;
    /** LUCI port (7777). */
    public int luciPort = 7777;
    /** AUTO (hold the tunnel while free) or SHARED (short sessions only). */
    public String connectionMode = "AUTO";
    /** Status polling interval in seconds. */
    public int refreshInterval = 30;
    /** Volume scale: raw volume that equals 100 % on hardware inputs (1.x name kept; not a volume limit). */
    public int maxVolume = 70;
    /** Interval for reading the device settings (menu), input list and presets while the device is on, in seconds. */
    public int settingsRefreshInterval = 120;
    /** Maximum time to wait for the device to report "on" after power on, in seconds. */
    public int powerOnTimeout = 15;

    /** @return null if valid, otherwise an error text */
    public String validate() {
        if (host == null || host.isBlank()) {
            return "@text/offline.conf-error.no-host";
        }
        if (port < 1 || port > 65535 || luciPort < 1 || luciPort > 65535) {
            return "@text/offline.conf-error.port";
        }
        if (refreshInterval < 5 || refreshInterval > 3600) {
            return "@text/offline.conf-error.refresh";
        }
        if (settingsRefreshInterval < 30 || settingsRefreshInterval > 86400) {
            return "@text/offline.conf-error.settings-refresh";
        }
        if (maxVolume < 1 || maxVolume > 100) {
            return "@text/offline.conf-error.max-volume";
        }
        if (powerOnTimeout < 2 || powerOnTimeout > 120) {
            return "@text/offline.conf-error.power-timeout";
        }
        if (!"AUTO".equalsIgnoreCase(connectionMode) && !"SHARED".equalsIgnoreCase(connectionMode)) {
            return "@text/offline.conf-error.connection-mode";
        }
        return null;
    }
}
