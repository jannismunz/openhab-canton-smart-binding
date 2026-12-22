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

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;

/**
 * LSSDP discovery (UDP 1800) as used by the Canton app and documented by the thecodingdad/ha-canton reference: an
 * M-SEARCH with {@code ST: urn:schemas-upnp-org:device:DDMSServer:1} sent to the multicast group and the broadcast
 * address; devices answer with headers such as USN, DeviceName, CAST_MODEL, FWVERSION and PORT.
 *
 * @author Jannis Munz - Initial contribution
 */
public class LssdpScanner {

    public static final String MULTICAST_ADDRESS = "239.255.255.250";
    public static final int PORT = 1800;
    public static final String SEARCH_TARGET = "urn:schemas-upnp-org:device:DDMSServer:1";

    /** A device answer. {@code usn} is the unique identifier (looks like a MAC address on real devices). */
    public record Device(String host, String usn, String name, String model, String firmware, int luciPort,
            String wifiBand) {
    }

    private final List<InetSocketAddress> targets;
    private final Consumer<String> debug;

    /** Scanner for the real network (multicast + broadcast). */
    public LssdpScanner(Consumer<String> debug) {
        this(List.of(new InetSocketAddress(MULTICAST_ADDRESS, PORT), new InetSocketAddress("255.255.255.255", PORT)),
                debug);
    }

    /** Scanner with explicit targets (tests). */
    public LssdpScanner(List<InetSocketAddress> targets, Consumer<String> debug) {
        this.targets = targets;
        this.debug = debug;
    }

    static String searchRequest() {
        return "M-SEARCH * HTTP/1.1\r\n" + "HOST: " + MULTICAST_ADDRESS + ":" + PORT + "\r\n"
                + "MAN: \"ssdp:discover\"\r\n" + "ST: " + SEARCH_TARGET + "\r\n" + "MX: 10\r\n" + "\r\n";
    }

    /** Parses an answer; returns null for anything that is not a valid LSSDP response with a USN. */
    public static Device parse(String text, String host) {
        String[] lines = text.split("\r\n|\n");
        if (lines.length == 0 || !(lines[0].startsWith("HTTP/1.1 200") || lines[0].startsWith("NOTIFY"))) {
            return null;
        }
        Map<String, String> headers = new LinkedHashMap<>();
        for (int i = 1; i < lines.length; i++) {
            int colon = lines[i].indexOf(':');
            if (colon > 0) {
                headers.put(lines[i].substring(0, colon).trim().toUpperCase(Locale.ROOT),
                        lines[i].substring(colon + 1).trim());
            }
        }
        String usn = headers.getOrDefault("USN", "");
        if (usn.isEmpty()) {
            return null;
        }
        int luciPort = 7777;
        try {
            luciPort = Integer.parseInt(headers.getOrDefault("PORT", "7777"));
        } catch (NumberFormatException e) {
            // keep default
        }
        return new Device(host, usn, headers.getOrDefault("DEVICENAME", ""), headers.getOrDefault("CAST_MODEL", ""),
                headers.getOrDefault("FWVERSION", ""), luciPort, headers.getOrDefault("WIFIBAND", ""));
    }

    /**
     * Sends the search three times (0, 0.5 and 1.5 s, like the reference) and collects answers until the timeout.
     * The socket is always closed.
     */
    public List<Device> scan(int timeoutMs) {
        Map<String, Device> found = new LinkedHashMap<>();
        byte[] request = searchRequest().getBytes(StandardCharsets.UTF_8);
        try (DatagramSocket socket = new DatagramSocket(0)) {
            socket.setBroadcast(true);
            socket.setReuseAddress(true);
            long start = System.nanoTime();
            long[] sendAt = { 0, 500, 1500 };
            int sent = 0;
            byte[] buf = new byte[4096];
            while (true) {
                long elapsed = (System.nanoTime() - start) / 1_000_000;
                if (sent < sendAt.length && elapsed >= sendAt[sent]) {
                    for (InetSocketAddress t : targets) {
                        try {
                            socket.send(new DatagramPacket(request, request.length, t));
                        } catch (IOException e) {
                            debug.accept("LSSDP send to " + t + " failed: " + e.getMessage());
                        }
                    }
                    sent++;
                }
                long remaining = timeoutMs - elapsed;
                if (remaining <= 0) {
                    break;
                }
                long nextSend = sent < sendAt.length ? sendAt[sent] - elapsed : remaining;
                socket.setSoTimeout((int) Math.max(1, Math.min(remaining, Math.max(1, nextSend))));
                DatagramPacket p = new DatagramPacket(buf, buf.length);
                try {
                    socket.receive(p);
                } catch (SocketTimeoutException e) {
                    continue;
                }
                InetAddress from = p.getAddress();
                Device d = parse(new String(p.getData(), 0, p.getLength(), StandardCharsets.UTF_8),
                        from.getHostAddress());
                if (d != null) {
                    found.put(d.usn(), d);
                }
            }
        } catch (IOException e) {
            debug.accept("LSSDP scan failed: " + e.getMessage());
        }
        return new ArrayList<>(found.values());
    }
}
