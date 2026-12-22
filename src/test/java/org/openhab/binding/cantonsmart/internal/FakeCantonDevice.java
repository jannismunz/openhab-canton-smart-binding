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

import static org.openhab.binding.cantonsmart.internal.protocol.CantonFrame.*;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.openhab.binding.cantonsmart.internal.protocol.CantonFrame;
import org.openhab.binding.cantonsmart.internal.protocol.FrameStreamDecoder;
import org.openhab.binding.cantonsmart.internal.protocol.LuciClient;

/**
 * Simulated Canton device with tunnel (single client, a new client takes over) and LUCI server.
 *
 * Behaviour follows the reference implementation; it is a test double, not proof of real device behaviour.
 *
 * @author Jannis Munz - Initial contribution
 */
public class FakeCantonDevice implements AutoCloseable {

    /** One entry of the input list: physical source, input name, sound mode. */
    public record Input(int source, int name, int mode) {
    }

    // --- device state
    public volatile int power = 0;
    public final List<Input> inputs = Collections.synchronizedList(new ArrayList<>());
    public volatile int source;
    public volatile int name;
    public volatile int mode = 1;
    public volatile int treble = 0, mid = 0, bass = 0, eqRange = 10;
    /** volumeMax is byte 1 of the VOLUME answer: the "Max Volume" limit of the device, not the scale (always 70). */
    public volatile int volume = 20, volumeMax = 70;
    /** Smart Soundbox 3 as measured: tunnel volume SETs are ignored, a LUCI volume SET drives the amplifier. */
    public volatile boolean volumeOnlyViaLuci = false;
    public volatile int mute = 0;
    public volatile int activePreset = 0;
    public final Set<Integer> configuredPresets = new HashSet<>(Set.of(1, 2));
    public final Map<Integer, Integer> menu = new HashMap<>();
    public volatile int netVolume = 30;

    // --- behaviour switches
    /** Time from STANDBY_SET 1 until GET reports 1. */
    public volatile long wakeDelayMs = 0;
    /** Sound modes the device ignores (stays on the old mode). */
    public final Set<Integer> refusedModes = Collections.synchronizedSet(new HashSet<>());
    /** Accept connections but never answer. */
    public volatile boolean silent;
    /**
     * Smart Soundbar 10 as seen on 2026-12-12: after power on it answers STANDBY and SOURCE (power on confirmed) and
     * then sends no answers for a few seconds. 0 = off.
     */
    public volatile long quietAfterWakeMs = 0;
    private volatile boolean quietPending;
    private volatile long quietUntil;
    /** Send push messages for changes caused by SET commands. */
    public volatile boolean pushChanges = true;
    /** Tunnel port stays closed until LUCI MID 111 (tunnel start) is received. */
    public volatile boolean tunnelNeedsStart;
    /** STANDBY ON commands to ignore before one is executed (lost command). */
    public volatile int ignoreStandbyOn;
    /** The device never wakes up (STANDBY ON is ignored). */
    public volatile boolean neverWakes;
    /** Answers are written one byte at a time (fragmented TCP). */
    public volatile boolean fragment;
    /** Every answer is preceded by garbage bytes and an unsolicited push frame in the same write. */
    public volatile boolean noisy;
    /** Menu IDs the device does not answer. */
    public final Set<Integer> unsupportedMenuIds = Collections.synchronizedSet(new HashSet<>());
    /** Menu IDs answered with an implausible value (e.g. another meaning on another generation). */
    public final Map<Integer, Integer> oddMenuValues = Collections.synchronizedMap(new HashMap<>());
    /** EQ answers without the range byte. */
    public volatile boolean eqWithoutRange;

    // --- observation
    public final List<String> log = Collections.synchronizedList(new ArrayList<>());
    public final List<CantonFrame> received = Collections.synchronizedList(new ArrayList<>());
    public volatile int tunnelConnections;
    public volatile int tunnelStarts;
    public volatile int luciRegistrations;

    private volatile ServerSocket tunnelServer;
    private volatile ServerSocket luciServer;
    private final int luciPort;
    private volatile Socket tunnelClient;
    private volatile long wakeAt;
    private final List<Socket> sockets = Collections.synchronizedList(new ArrayList<>());
    private volatile boolean closed;
    private final int tunnelPort;

    public FakeCantonDevice(List<Input> inputs, int source, int name) throws IOException {
        this.inputs.addAll(inputs);
        this.source = source;
        this.name = name;
        tunnelPort = freePort();
        luciPort = freePort();
        openLuci();
    }

    /** Port below the Linux ephemeral range: a closed port must refuse connections (no TCP self-connect). */
    private static int freePort() throws IOException {
        int port = 0;
        java.util.Random random = new java.util.Random();
        for (int i = 0; i < 100 && port == 0; i++) {
            int candidate = 20000 + random.nextInt(12000);
            try (ServerSocket probe = new ServerSocket(candidate, 50, InetAddress.getLoopbackAddress())) {
                port = candidate;
            } catch (IOException busy) {
                // try another one
            }
        }
        if (port == 0) {
            throw new IOException("no free port");
        }
        return port;
    }

    private synchronized void openLuci() throws IOException {
        if (luciServer != null) {
            return;
        }
        ServerSocket s = new ServerSocket();
        s.setReuseAddress(true);
        s.bind(new java.net.InetSocketAddress(InetAddress.getLoopbackAddress(), luciPort));
        luciServer = s;
        thread("luci-accept", () -> acceptLuci(s));
    }

    /** Soundbar 10 like input list (from the reference table, not from a real device). */
    public static FakeCantonDevice soundbar() throws IOException {
        return new FakeCantonDevice(List.of(new Input(1, 3, 2), new Input(2, 17, 1), new Input(6, 2, 2),
                new Input(7, 5, 1), new Input(21, 20, 1), new Input(23, 19, 1)), 6, 2);
    }

    /** Soundbox 3 like input list (assumption: AUX, BT, NET). */
    public static FakeCantonDevice soundbox() throws IOException {
        FakeCantonDevice d = new FakeCantonDevice(
                List.of(new Input(15, 18, 1), new Input(21, 20, 1), new Input(23, 19, 1)), 23, 19);
        d.volumeOnlyViaLuci = true;
        return d;
    }

    /** Changes the input configuration (renaming, other inputs) as the device menu would. */
    public synchronized void setInputs(List<Input> list) {
        inputs.clear();
        inputs.addAll(list);
    }

    public FakeCantonDevice start() throws IOException {
        if (!tunnelNeedsStart) {
            openTunnel();
        }
        return this;
    }

    public int tunnelPort() {
        return tunnelPort;
    }

    public int luciPort() {
        return luciPort;
    }

    private synchronized void openTunnel() throws IOException {
        if (tunnelServer != null) {
            return;
        }
        ServerSocket s = new ServerSocket();
        s.setReuseAddress(true);
        s.bind(new java.net.InetSocketAddress(InetAddress.getLoopbackAddress(), tunnelPort));
        tunnelServer = s;
        thread("tunnel-accept", () -> acceptTunnel(s));
    }

    /** Device disappears from the network: all connections reset, tunnel and LUCI ports closed. */
    public synchronized void goAway() throws IOException {
        ServerSocket s = tunnelServer;
        tunnelServer = null;
        if (s != null) {
            s.close();
        }
        ServerSocket l = luciServer;
        luciServer = null;
        if (l != null) {
            l.close();
        }
        dropConnections();
    }

    public synchronized void comeBack() throws IOException {
        openLuci();
        openTunnel();
    }

    /** Sends an unsolicited frame to the connected controller, as the device does after a change by remote or app. */
    public void pushNow(CantonFrame f) throws IOException {
        Socket s = tunnelClient;
        if (s != null && !s.isClosed()) {
            OutputStream out = s.getOutputStream();
            synchronized (out) {
                out.write(f.toBytes());
                out.flush();
            }
        }
    }

    /** Another controller (Canton app) connects to the tunnel and takes the slot over. */
    public Socket otherControllerConnects() throws IOException {
        Socket s = new Socket(InetAddress.getLoopbackAddress(), tunnelPort);
        sockets.add(s);
        return s;
    }

    private void dropConnections() {
        synchronized (sockets) {
            for (Socket s : sockets) {
                try {
                    s.close();
                } catch (IOException ignore) {
                    // nothing
                }
            }
            sockets.clear();
        }
    }

    private void thread(String name, Runnable r) {
        Thread t = new Thread(r, "fake-canton-" + name);
        t.setDaemon(true);
        t.start();
    }

    private void acceptTunnel(ServerSocket server) {
        while (!server.isClosed()) {
            try {
                Socket s = server.accept();
                sockets.add(s);
                tunnelConnections++;
                Socket previous = tunnelClient;
                tunnelClient = s;
                if (previous != null) {
                    log.add("tunnel takeover");
                    previous.close(); // single slot: the device closes the old connection
                }
                thread("tunnel", () -> serveTunnel(s));
            } catch (IOException e) {
                return;
            }
        }
    }

    private void serveTunnel(Socket s) {
        FrameStreamDecoder dec = new FrameStreamDecoder();
        try (s) {
            InputStream in = s.getInputStream();
            OutputStream out = s.getOutputStream();
            byte[] buf = new byte[1024];
            int n;
            while ((n = in.read(buf)) > 0) {
                for (CantonFrame f : dec.feed(buf, n)) {
                    received.add(f);
                    if (silent || System.currentTimeMillis() < quietUntil) {
                        continue;
                    }
                    for (CantonFrame answer : handle(f)) {
                        synchronized (out) {
                            byte[] bytes = answer.toBytes();
                            if (noisy) {
                                java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
                                // junk + broken header
                                b.write(new byte[] { 0x00, 0x13, (byte) 0xFF, 0x00, (byte) 0xAA });
                                b.write(CantonFrame.of(CMD_MUTE, TYPE_SET, mute).toBytes()); // unsolicited push
                                b.write(bytes);
                                bytes = b.toByteArray();
                            }
                            if (fragment) {
                                for (byte x : bytes) {
                                    out.write(x);
                                    out.flush();
                                    sleepQuietly(1);
                                }
                            } else {
                                out.write(bytes);
                                out.flush();
                            }
                        }
                    }
                }
            }
        } catch (IOException e) {
            // closed
        }
    }

    private static void sleepQuietly(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private int effectivePower() {
        return power == 1 && System.currentTimeMillis() < wakeAt ? 0 : power;
    }

    private synchronized List<CantonFrame> handle(CantonFrame f) {
        List<CantonFrame> out = new ArrayList<>();
        boolean get = f.getType() == TYPE_GET;
        switch (f.getCommand()) {
            case CMD_STANDBY -> {
                if (!get && f.length() >= 1) {
                    int p = f.u8(0);
                    if (p == 1 && (neverWakes || ignoreStandbyOn > 0)) {
                        if (ignoreStandbyOn > 0) {
                            ignoreStandbyOn--;
                        }
                        log.add("standby on ignored");
                        return out;
                    }
                    if (p == 1 && power == 0) {
                        wakeAt = System.currentTimeMillis() + wakeDelayMs;
                        quietPending = quietAfterWakeMs > 0;
                    }
                    power = p;
                    if (pushChanges && wakeDelayMs == 0) {
                        out.add(CantonFrame.of(CMD_STANDBY, TYPE_SET, power));
                    }
                } else {
                    out.add(CantonFrame.of(CMD_STANDBY, TYPE_GET, effectivePower()));
                }
            }
            case CMD_SOURCE_INFO -> {
                int[] data = new int[inputs.size() * 3];
                for (int i = 0; i < inputs.size(); i++) {
                    Input in = inputs.get(i);
                    data[i * 3] = in.source();
                    data[i * 3 + 1] = in.name();
                    data[i * 3 + 2] = in.mode();
                }
                out.add(CantonFrame.of(CMD_SOURCE_INFO, TYPE_GET, data));
            }
            case CMD_SOURCE -> {
                if (get && quietPending && effectivePower() == 1) {
                    quietPending = false;
                    quietUntil = System.currentTimeMillis() + quietAfterWakeMs; // this answer still goes out
                }
                if (!get && f.length() >= 3) {
                    int src = f.u8(0);
                    boolean known = inputs.stream().anyMatch(i -> i.source() == src);
                    if (known) {
                        source = src;
                        name = f.u8(1);
                        if (!refusedModes.contains(f.u8(2))) {
                            mode = f.u8(2);
                        }
                    }
                    if (pushChanges) {
                        out.add(CantonFrame.of(CMD_SOURCE, TYPE_SET, source, name, mode));
                    }
                } else {
                    out.add(CantonFrame.of(CMD_SOURCE, TYPE_SET, source, name, mode));
                }
            }
            case CMD_EQ -> {
                if (!get && f.length() >= 4) {
                    treble = f.s8(0);
                    mid = f.s8(1);
                    bass = f.s8(2);
                    if (pushChanges) {
                        out.add(CantonFrame.of(CMD_EQ, TYPE_SET, treble & 0xFF, mid & 0xFF, bass & 0xFF, eqRange));
                    }
                } else {
                    out.add(eqWithoutRange ? CantonFrame.of(CMD_EQ, TYPE_GET, treble & 0xFF, mid & 0xFF, bass & 0xFF)
                            : CantonFrame.of(CMD_EQ, TYPE_GET, treble & 0xFF, mid & 0xFF, bass & 0xFF, eqRange));
                }
            }
            case CMD_VOLUME -> {
                if (!get && f.length() >= 1) {
                    if (!volumeOnlyViaLuci) {
                        volume = f.u8(0); // the reference says SETs are often not answered: no push here
                    }
                } else {
                    out.add(CantonFrame.of(CMD_VOLUME, TYPE_GET, volume, volumeMax));
                }
            }
            case CMD_MUTE -> {
                if (!get && f.length() >= 1) {
                    mute = f.u8(0);
                    if (pushChanges) {
                        out.add(CantonFrame.of(CMD_MUTE, TYPE_SET, mute));
                    }
                } else {
                    out.add(CantonFrame.of(CMD_MUTE, TYPE_GET, mute));
                }
            }
            case CMD_PRESET -> {
                if (f.getType() == TYPE_ACTION && f.length() >= 2) {
                    if (configuredPresets.contains(f.u8(0))) {
                        activePreset = f.u8(0);
                        bass = 3; // a preset changes settings
                        if (pushChanges) {
                            out.add(CantonFrame.of(CMD_PRESET, TYPE_ACTION, activePreset, 1));
                        }
                    }
                } else {
                    int[] d = new int[11];
                    d[0] = activePreset;
                    for (int i = 1; i <= 10; i++) {
                        d[i] = configuredPresets.contains(i) ? 2 : 1;
                    }
                    out.add(CantonFrame.of(CMD_PRESET, TYPE_GET, d));
                }
            }
            case CMD_MENU -> {
                if (f.getType() == TYPE_EXIT) {
                    log.add("menu exit");
                } else if (f.length() >= 4) {
                    int id = (int) f.u32(0);
                    if (unsupportedMenuIds.contains(id)) {
                        return out; // no answer
                    }
                    if (get && oddMenuValues.containsKey(id)) {
                        int odd = oddMenuValues.get(id);
                        out.add(new CantonFrame(CMD_MENU, TYPE_GET, new byte[] { (byte) (id >> 24), (byte) (id >> 16),
                                (byte) (id >> 8), (byte) id, (byte) odd }));
                        return out;
                    }
                    if (!get && f.length() >= 5) {
                        menu.put(id, f.s8(4));
                        log.add("menu set " + id + "=" + f.s8(4));
                    }
                    int v = menu.getOrDefault(id, 0);
                    if (get || pushChanges) {
                        out.add(new CantonFrame(CMD_MENU, get ? TYPE_GET : TYPE_SET,
                                new byte[] { (byte) (id >> 24), (byte) (id >> 16), (byte) (id >> 8), (byte) id,
                                        (byte) v }));
                    }
                }
            }
            case CMD_BT_PAIR -> log.add("bt pairing");
            default -> log.add("unknown command " + f);
        }
        return out;
    }

    // ------------------------------------------------------------------ LUCI

    private void acceptLuci(ServerSocket server) {
        while (!server.isClosed()) {
            try {
                Socket s = server.accept();
                sockets.add(s);
                thread("luci", () -> serveLuci(s));
            } catch (IOException e) {
                return;
            }
        }
    }

    private void serveLuci(Socket s) {
        try (s) {
            InputStream in = s.getInputStream();
            OutputStream out = s.getOutputStream();
            while (true) {
                byte[] h = in.readNBytes(LuciClient.HEADER_SIZE);
                if (h.length < LuciClient.HEADER_SIZE) {
                    return;
                }
                // requests are little-endian
                int type = h[2] & 0xFF;
                int mid = (h[3] & 0xFF) | ((h[4] & 0xFF) << 8);
                int len = (h[8] & 0xFF) | ((h[9] & 0xFF) << 8);
                String payload = new String(in.readNBytes(len), StandardCharsets.UTF_8);
                if (silent) {
                    continue;
                }
                String answer = "";
                switch (mid) {
                    case LuciClient.MID_REGISTER -> luciRegistrations++;
                    case LuciClient.MID_VOLUME -> {
                        if (type == LuciClient.TYPE_SET) {
                            netVolume = Integer.parseInt(payload.trim());
                            if (volumeOnlyViaLuci) {
                                volume = Math.round(netVolume * 70 / 100f);
                            }
                        }
                        answer = String.valueOf(netVolume);
                    }
                    case LuciClient.MID_TUNNELING_START -> {
                        tunnelStarts++;
                        openTunnel();
                        continue;
                    }
                    default -> answer = "";
                }
                out.write(beMessage(type, mid, answer));
                out.flush();
            }
        } catch (IOException e) {
            // closed
        }
    }

    static byte[] beMessage(int type, int mid, String payload) {
        byte[] p = payload.getBytes(StandardCharsets.UTF_8);
        byte[] b = new byte[LuciClient.HEADER_SIZE + p.length];
        b[2] = (byte) type;
        b[3] = (byte) (mid >> 8);
        b[4] = (byte) mid;
        b[8] = (byte) (p.length >> 8);
        b[9] = (byte) p.length;
        System.arraycopy(p, 0, b, LuciClient.HEADER_SIZE, p.length);
        return b;
    }

    public int countReceived(int cmd, int type) {
        synchronized (received) {
            return (int) received.stream().filter(f -> f.getCommand() == cmd && f.getType() == type).count();
        }
    }

    public boolean receivedAnySet() {
        synchronized (received) {
            return received.stream().anyMatch(f -> f.getType() == TYPE_SET || f.getType() == TYPE_ACTION
                    || f.getType() == TYPE_EXIT);
        }
    }

    @Override
    public void close() throws IOException {
        closed = true;
        goAway();
    }

    public boolean isClosed() {
        return closed;
    }
}
