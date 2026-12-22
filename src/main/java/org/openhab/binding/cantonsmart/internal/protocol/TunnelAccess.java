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

import java.io.IOException;
import java.net.SocketException;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/**
 * Shares the single tunnel slot of a Canton device with other controllers (Canton app, remotes).
 *
 * The device accepts one tunnel connection; a new client takes over and the old connection is closed. Following the
 * reference implementation the binding holds the tunnel permanently while nobody else uses it (EXCLUSIVE, push
 * messages arrive instantly). When the connection is taken away it switches to SHARED: every operation opens a short
 * session and closes it again, and the binding polls. After a growing back-off (5, 10, 15, 30 min) it tries to hold
 * the tunnel again; a permanent connection that survives 60 s resets the back-off.
 *
 * All methods except the close callback are called from the single device worker, so operations never overlap.
 *
 * @author Jannis Munz - Initial contribution
 */
public class TunnelAccess {

    public enum Policy {
        /** Hold the tunnel while it is free, share it when another controller takes it. */
        AUTO,
        /** Never hold the tunnel; short sessions only. Friendliest for the Canton app. */
        SHARED
    }

    public enum Mode {
        EXCLUSIVE,
        SHARED
    }

    @FunctionalInterface
    public interface Operation<T> {
        T run(TunnelClient tunnel) throws IOException;
    }

    /** Factory so that tests can use the real client against a fake device. */
    @FunctionalInterface
    public interface ClientFactory {
        TunnelClient create(Consumer<CantonFrame> push, Runnable onUnexpectedClose);
    }

    /** Hook to ask the device to open the tunnel port (LUCI MID 111); returns true if the request was sent. */
    @FunctionalInterface
    public interface TunnelStarter {
        boolean requestTunnelStart();
    }

    static final long[] SHARED_BACKOFF_MS = { 300_000, 600_000, 900_000, 1_800_000 };
    static final long EXCLUSIVE_STABLE_MS = 60_000;

    private final ClientFactory factory;
    private final Policy policy;
    private final Consumer<CantonFrame> push;
    private final TunnelStarter starter;
    private final Consumer<String> log;
    private final LongSupplier clock;

    private TunnelClient persistent;
    private Mode mode;
    private int sharedLevel;
    private long exclusiveSince;
    private long nextExclusiveAttempt;
    private volatile boolean closed;

    public TunnelAccess(ClientFactory factory, Policy policy, Consumer<CantonFrame> push, TunnelStarter starter,
            Consumer<String> log, LongSupplier monotonicMillis) {
        this.factory = factory;
        this.policy = policy;
        this.push = push;
        this.starter = starter;
        this.log = log;
        this.clock = monotonicMillis;
        this.mode = policy == Policy.SHARED ? Mode.SHARED : Mode.EXCLUSIVE;
    }

    public synchronized Mode mode() {
        return mode;
    }

    /**
     * Runs an operation on a connected tunnel: the permanent one in EXCLUSIVE mode, a short session in SHARED mode.
     *
     * @throws IOException if the device cannot be reached
     */
    public <T> T run(Operation<T> op) throws IOException {
        return run(op, false);
    }

    /**
     * @param allowTunnelStart true only for an explicit user command (power on): if a plain connect fails, the tunnel
     *            port may be opened via LUCI MID 111. Polling never does this, because MID 111 can take the connection
     *            away from another controller.
     */
    public <T> T run(Operation<T> op, boolean allowTunnelStart) throws IOException {
        if (closed) {
            throw new IOException("closed");
        }
        TunnelClient held = holdIfPossible(allowTunnelStart);
        if (held != null) {
            try {
                return op.run(held);
            } catch (IOException e) {
                // a missing answer (or an interrupted wait) leaves the connection usable; only a broken connection
                // ends the exclusive mode
                if (e instanceof SocketException || !held.isOpen()) {
                    dropPersistent(held);
                }
                throw e;
            }
        }
        TunnelClient session = factory.create(push, () -> {
        });
        connectWithFallback(session, allowTunnelStart);
        try {
            return op.run(session);
        } finally {
            session.close();
        }
    }

    private synchronized TunnelClient holdIfPossible(boolean allowTunnelStart) throws IOException {
        if (policy == Policy.SHARED) {
            return null;
        }
        if (persistent != null && persistent.isOpen()) {
            return persistent;
        }
        persistent = null;
        if (mode == Mode.SHARED && clock.getAsLong() < nextExclusiveAttempt) {
            return null;
        }
        TunnelClient c = factory.create(push, this::onPersistentLost);
        try {
            connectWithFallback(c, allowTunnelStart);
        } catch (IOException e) {
            if (mode == Mode.SHARED) {
                scheduleNextExclusive(); // device reachable state unknown; stay shared
            }
            throw e;
        }
        boolean wasShared = mode == Mode.SHARED;
        persistent = c;
        mode = Mode.EXCLUSIVE;
        exclusiveSince = clock.getAsLong();
        if (wasShared) {
            log.accept("tunnel is free again, holding it (exclusive mode)");
        }
        return c;
    }

    private void connectWithFallback(TunnelClient c, boolean allowTunnelStart) throws IOException {
        try {
            c.connect();
        } catch (IOException first) {
            // MID_TUNNELING_START would kick another controller, so it is only used when a plain connect fails
            if (!allowTunnelStart || starter == null || !starter.requestTunnelStart()) {
                throw first;
            }
            log.accept("tunnel connect failed (" + first.getMessage() + "), requested tunnel start via LUCI");
            try {
                Thread.sleep(500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw first;
            }
            c.connect();
        }
    }

    /** Called from the reader thread when the device closed the permanent connection. */
    private void onPersistentLost() {
        synchronized (this) {
            if (closed) {
                return;
            }
            persistent = null;
            enterShared();
        }
    }

    private synchronized void dropPersistent(TunnelClient c) {
        if (persistent == c) {
            persistent = null;
            c.close();
            enterShared();
        }
    }

    private void enterShared() {
        if (policy == Policy.SHARED) {
            return;
        }
        long now = clock.getAsLong();
        if (exclusiveSince > 0 && now - exclusiveSince >= EXCLUSIVE_STABLE_MS) {
            sharedLevel = 0;
        }
        exclusiveSince = 0;
        mode = Mode.SHARED;
        scheduleNextExclusive();
        log.accept("tunnel lost or taken over by another controller, sharing it (next exclusive attempt in "
                + (nextExclusiveAttempt - now) / 1000 + " s)");
    }

    private void scheduleNextExclusive() {
        long delay = SHARED_BACKOFF_MS[Math.min(sharedLevel, SHARED_BACKOFF_MS.length - 1)];
        sharedLevel++;
        nextExclusiveAttempt = clock.getAsLong() + delay;
    }

    public void close() {
        TunnelClient c;
        synchronized (this) {
            closed = true;
            c = persistent;
            persistent = null;
        }
        if (c != null) {
            c.close();
        }
    }
}
