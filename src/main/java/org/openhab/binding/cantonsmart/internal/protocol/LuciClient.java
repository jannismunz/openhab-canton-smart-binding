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

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;

/**
 * Client for the LUCI protocol on TCP 7777, used for registration, the tunnel start fallback and the volume of the
 * NET/BT sources (on models that ignore the tunnel volume, of every input).
 *
 * Frame header (10 bytes): remoteId (2), type (1), mid (2), status (1), crc (2), length (2), followed by an UTF-8
 * payload. Requests are sent little-endian, the device answers big-endian (reference behaviour). The client never sends
 * MID_DEREGISTER: according to the reference this leaves the device unresponsive until a power cycle.
 *
 * @author Jannis Munz - Initial contribution
 */
public class LuciClient implements Closeable {

    public static final int HEADER_SIZE = 10;
    public static final int TYPE_GET = 1;
    public static final int TYPE_SET = 2;

    public static final int MID_REGISTER = 3;
    public static final int MID_GET_UI = 42;
    public static final int MID_VOLUME = 64;
    public static final int MID_DEVICE_NAME = 90;
    public static final int MID_TUNNELING_START = 111;

    private static final int MAX_MID = 1200;
    private static final int MAX_PAYLOAD = 64 * 1024;

    public record Message(int remoteId, int type, int mid, int status, String payload) {
    }

    private final String host;
    private final int port;
    private final int timeoutMs;
    private final Consumer<Message> pushListener;
    private final Runnable onUnexpectedClose;
    private final Consumer<String> trace;

    private volatile Socket socket;
    private volatile OutputStream out;
    private volatile boolean closing;
    private volatile int pendingMid = -1;
    private volatile CompletableFuture<Message> pendingFuture;
    private Thread reader;

    public LuciClient(String host, int port, int timeoutMs, Consumer<Message> pushListener,
            Runnable onUnexpectedClose, Consumer<String> trace) {
        this.host = host;
        this.port = port;
        this.timeoutMs = timeoutMs;
        this.pushListener = pushListener;
        this.onUnexpectedClose = onUnexpectedClose;
        this.trace = trace;
    }

    public static byte[] encode(int type, int mid, String payload) {
        byte[] p = payload == null ? new byte[0] : payload.getBytes(StandardCharsets.UTF_8);
        ByteArrayOutputStream b = new ByteArrayOutputStream(HEADER_SIZE + p.length);
        writeLe16(b, 0); // remote id
        b.write(type & 0xFF);
        writeLe16(b, mid);
        b.write(0); // status
        writeLe16(b, 0); // crc, unused
        writeLe16(b, p.length);
        b.write(p, 0, p.length);
        return b.toByteArray();
    }

    private static void writeLe16(ByteArrayOutputStream b, int v) {
        b.write(v & 0xFF);
        b.write((v >> 8) & 0xFF);
    }

    /** Decodes a big-endian device message; returns null if the header is not plausible. */
    public static Message decode(byte[] buf, int offset, int available) {
        if (available < HEADER_SIZE) {
            return null;
        }
        int remote = be16(buf, offset);
        int type = buf[offset + 2] & 0xFF;
        int mid = be16(buf, offset + 3);
        int status = buf[offset + 5] & 0xFF;
        int len = be16(buf, offset + 8);
        if (available < HEADER_SIZE + len) {
            return null;
        }
        String payload = new String(buf, offset + HEADER_SIZE, len, StandardCharsets.UTF_8);
        return new Message(remote, type, mid, status, payload);
    }

    private static int be16(byte[] b, int i) {
        return ((b[i] & 0xFF) << 8) | (b[i + 1] & 0xFF);
    }

    /** Connects and registers with the own IP address, like the Canton app does. */
    public synchronized void connect() throws IOException {
        Socket s = new Socket();
        try {
            s.setTcpNoDelay(true);
            s.setKeepAlive(true);
            s.connect(new InetSocketAddress(host, port), timeoutMs);
            s.setSoTimeout(timeoutMs);
            InputStream in = s.getInputStream();
            OutputStream o = s.getOutputStream();
            o.write(encode(TYPE_SET, MID_REGISTER, localAddressFor(host)));
            o.flush();
            byte[] head = in.readNBytes(HEADER_SIZE);
            if (head.length < HEADER_SIZE || be16(head, 3) != MID_REGISTER) {
                throw new IOException("LUCI registration not acknowledged");
            }
            int len = be16(head, 8);
            if (len > 0) {
                in.readNBytes(Math.min(len, MAX_PAYLOAD));
            }
            s.setSoTimeout(0);
            socket = s;
            out = o;
            reader = new Thread(() -> readLoop(in), "OH-binding-cantonsmart-luci-" + host + ":" + port);
            reader.setDaemon(true);
            reader.start();
            trace.accept("LUCI registered at " + host + ":" + port);
        } catch (IOException | RuntimeException e) {
            try {
                s.close();
            } catch (IOException ignore) {
                // nothing to do
            }
            throw e;
        }
    }

    static String localAddressFor(String host) {
        try (DatagramSocket probe = new DatagramSocket()) {
            probe.connect(InetAddress.getByName(host), 80);
            InetAddress local = probe.getLocalAddress();
            return local == null || local.isAnyLocalAddress() ? "" : local.getHostAddress();
        } catch (IOException | RuntimeException e) {
            return "";
        }
    }

    public boolean isOpen() {
        Socket s = socket;
        return s != null && !s.isClosed() && !closing;
    }

    public void send(int type, int mid, String payload) throws IOException {
        OutputStream o = out;
        if (o == null || !isOpen()) {
            throw new IOException("LUCI not connected");
        }
        trace.accept("LUCI TX type=" + type + " mid=" + mid + " payload=" + payload);
        synchronized (this) {
            o.write(encode(type, mid, payload));
            o.flush();
        }
    }

    /** Sends a request and waits for the next message with the same MID; null on timeout. */
    public Message request(int type, int mid, String payload) throws IOException {
        CompletableFuture<Message> future = new CompletableFuture<>();
        pendingFuture = future;
        pendingMid = mid;
        try {
            send(type, mid, payload);
            return future.get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted");
        } catch (ExecutionException e) {
            throw new IOException("LUCI closed while waiting", e.getCause());
        } finally {
            pendingMid = -1;
            pendingFuture = null;
        }
    }

    private void readLoop(InputStream in) {
        byte[] buf = new byte[0];
        byte[] chunk = new byte[4096];
        try {
            int n;
            while ((n = in.read(chunk)) >= 0) {
                byte[] all = Arrays.copyOf(buf, buf.length + n);
                System.arraycopy(chunk, 0, all, buf.length, n);
                int pos = 0;
                while (all.length - pos >= HEADER_SIZE) {
                    int mid = be16(all, pos + 3);
                    int len = be16(all, pos + 8);
                    if (mid >= MAX_MID || len > MAX_PAYLOAD) {
                        pos++; // resynchronise byte by byte, like the reference
                        continue;
                    }
                    Message m = decode(all, pos, all.length - pos);
                    if (m == null) {
                        break;
                    }
                    pos += HEADER_SIZE + len;
                    dispatch(m);
                }
                buf = Arrays.copyOfRange(all, pos, all.length);
                if (buf.length > 2 * MAX_PAYLOAD) {
                    buf = new byte[0];
                }
            }
        } catch (IOException e) {
            if (!closing) {
                trace.accept("LUCI read error: " + e.getMessage());
            }
        } finally {
            boolean unexpected = !closing;
            closeQuietly();
            CompletableFuture<Message> f = pendingFuture;
            if (f != null) {
                f.completeExceptionally(new IOException("connection closed"));
            }
            if (unexpected) {
                onUnexpectedClose.run();
            }
        }
    }

    private void dispatch(Message m) {
        trace.accept("LUCI RX mid=" + m.mid() + " payload=" + m.payload());
        CompletableFuture<Message> f = pendingFuture;
        if (f != null && pendingMid == m.mid() && f.complete(m)) {
            return;
        }
        try {
            pushListener.accept(m);
        } catch (RuntimeException e) {
            trace.accept("LUCI push listener failed: " + e);
        }
    }

    @Override
    public void close() {
        closing = true;
        closeQuietly();
        Thread r = reader;
        if (r != null && r != Thread.currentThread()) {
            try {
                r.join(2000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private void closeQuietly() {
        Socket s = socket;
        if (s != null) {
            try {
                s.close();
            } catch (IOException ignore) {
                // nothing to do
            }
        }
    }
}
