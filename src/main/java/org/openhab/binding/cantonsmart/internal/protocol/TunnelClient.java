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

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * One TCP connection to the tunnel port (default 50006).
 *
 * A reader thread decodes all incoming frames. A frame that answers the single outstanding request is handed to the
 * caller of {@link #request}; every other frame is a push message and goes to the push listener. Requests are matched
 * by command only, because the device may answer with a different type byte than the request (reference behaviour).
 *
 * The class is not meant for concurrent requests: the binding serialises all device access per device.
 *
 * @author Jannis Munz - Initial contribution
 */
public class TunnelClient implements Closeable {

    private final String host;
    private final int port;
    private final int connectTimeoutMs;
    private final Consumer<CantonFrame> pushListener;
    private final Runnable onUnexpectedClose;
    private final Consumer<String> trace;
    private final FrameStreamDecoder decoder = new FrameStreamDecoder();

    private volatile Socket socket;
    private volatile OutputStream out;
    private volatile boolean closing;
    private volatile Pending pending;
    private Thread reader;

    private record Pending(int command, Predicate<CantonFrame> accept, CompletableFuture<CantonFrame> future) {
    }

    public TunnelClient(String host, int port, int connectTimeoutMs, Consumer<CantonFrame> pushListener,
            Runnable onUnexpectedClose, Consumer<String> trace) {
        this.host = host;
        this.port = port;
        this.connectTimeoutMs = connectTimeoutMs;
        this.pushListener = pushListener;
        this.onUnexpectedClose = onUnexpectedClose;
        this.trace = trace;
    }

    /** Opens the connection and starts the reader thread. On failure everything is closed again. */
    public synchronized void connect() throws IOException {
        if (socket != null) {
            throw new IllegalStateException("already connected");
        }
        Socket s = new Socket();
        try {
            s.setTcpNoDelay(true);
            s.setKeepAlive(true);
            s.connect(new InetSocketAddress(host, port), connectTimeoutMs);
            socket = s;
            out = s.getOutputStream();
            InputStream in = s.getInputStream();
            reader = new Thread(() -> readLoop(in), "OH-binding-cantonsmart-tunnel-" + host + ":" + port);
            reader.setDaemon(true);
            reader.start();
            trace.accept("tunnel connected " + host + ":" + port);
        } catch (IOException | RuntimeException e) {
            socket = null;
            out = null;
            try {
                s.close();
            } catch (IOException ignore) {
                // nothing to do
            }
            throw e;
        }
    }

    public boolean isOpen() {
        Socket s = socket;
        return s != null && !s.isClosed() && !closing;
    }

    /** Sends a frame without waiting for an answer. */
    public void send(CantonFrame frame) throws IOException {
        OutputStream o = out;
        if (o == null || !isOpen()) {
            throw new IOException("tunnel not connected");
        }
        byte[] bytes = frame.toBytes();
        trace.accept("TX " + CantonFrame.toHex(bytes));
        synchronized (this) {
            o.write(bytes);
            o.flush();
        }
    }

    /**
     * Sends a request and waits for the first frame with the same command that the predicate accepts.
     *
     * @return the answer, or null if none arrived in time (the connection stays open)
     * @throws IOException if the connection is or gets closed
     */
    public CantonFrame request(CantonFrame frame, Predicate<CantonFrame> accept, long timeoutMs) throws IOException {
        CompletableFuture<CantonFrame> future = new CompletableFuture<>();
        pending = new Pending(frame.getCommand(), accept, future);
        try {
            send(frame);
            return future.get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted");
        } catch (ExecutionException e) {
            throw new IOException("tunnel closed while waiting for an answer", e.getCause());
        } finally {
            pending = null;
        }
    }

    public CantonFrame request(CantonFrame frame, long timeoutMs) throws IOException {
        return request(frame, f -> true, timeoutMs);
    }

    private void readLoop(InputStream in) {
        byte[] chunk = new byte[2048];
        try {
            int n;
            while ((n = in.read(chunk)) >= 0) {
                if (n == 0) {
                    continue;
                }
                trace.accept("RX " + CantonFrame.toHex(java.util.Arrays.copyOf(chunk, n)));
                for (CantonFrame f : decoder.feed(chunk, n)) {
                    dispatch(f);
                }
            }
        } catch (IOException e) {
            if (!closing) {
                trace.accept("tunnel read error: " + e.getMessage());
            }
        } finally {
            boolean unexpected = !closing;
            closeQuietly();
            Pending p = pending;
            if (p != null) {
                p.future().completeExceptionally(new IOException("connection closed"));
            }
            if (unexpected) {
                trace.accept("tunnel closed by peer");
                onUnexpectedClose.run();
            }
        }
    }

    private void dispatch(CantonFrame f) {
        Pending p = pending;
        if (p != null && p.command() == f.getCommand() && p.accept().test(f) && p.future().complete(f)) {
            return;
        }
        try {
            pushListener.accept(f);
        } catch (RuntimeException e) {
            trace.accept("push listener failed: " + e);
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
