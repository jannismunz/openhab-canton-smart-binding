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

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Iterator;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/**
 * Per-device FIFO that runs one job at a time on a shared executor, so devices never block each other and the
 * openHAB event thread never waits for network I/O.
 *
 * Jobs with a coalescing key replace an older job with the same key:
 * <ul>
 * <li>{@link Coalesce#LATEST_WINS}: any waiting job with the key is removed (power: a newer OFF cancels a waiting ON);
 * the new job is appended at the end, so it never overtakes other waiting commands.</li>
 * <li>{@link Coalesce#TAIL}: only replaces the job if it is the last one in the queue (slider values); otherwise the
 * job is appended.</li>
 * <li>{@link Coalesce#DEDUPLICATE}: the new job is dropped if one with the key is already waiting (polls).</li>
 * </ul>
 * The queue is bounded, and jobs that waited longer than their maximum age are dropped instead of being executed late.
 *
 * @author Jannis Munz - Initial contribution
 */
public class SerialCommandQueue {

    public enum Coalesce {
        NONE,
        LATEST_WINS,
        TAIL,
        DEDUPLICATE
    }

    private record Job(String key, Coalesce mode, Runnable action, long enqueuedAt, long maxAgeMs, String name,
            boolean dependent) {
    }

    private final Executor executor;
    private final int capacity;
    private final LongSupplier clock;
    private final Consumer<String> warn;
    private final Deque<Job> queue = new ArrayDeque<>();
    private boolean running;
    private boolean closed;

    public SerialCommandQueue(Executor executor, int capacity, LongSupplier monotonicMillis, Consumer<String> warn) {
        this.executor = executor;
        this.capacity = capacity;
        this.clock = monotonicMillis;
        this.warn = warn;
    }

    /** @return false if the job was rejected (queue closed or full) or deduplicated */
    public boolean submit(String name, String key, Coalesce mode, long maxAgeMs, Runnable action) {
        return submit(name, key, mode, maxAgeMs, false, action);
    }

    /**
     * @param dependent true for user commands that need a reachable, switched-on device; they can be discarded with
     *            {@link #discardDependent()} when the device could not be switched on or became unreachable
     * @return false if the job was rejected (queue closed or full) or deduplicated
     */
    public boolean submit(String name, String key, Coalesce mode, long maxAgeMs, boolean dependent, Runnable action) {
        synchronized (this) {
            if (closed) {
                return false;
            }
            if (key != null) {
                switch (mode) {
                    case LATEST_WINS:
                        queue.removeIf(j -> key.equals(j.key()));
                        break;
                    case TAIL:
                        Job last = queue.peekLast();
                        if (last != null && key.equals(last.key())) {
                            queue.pollLast();
                        }
                        break;
                    case DEDUPLICATE:
                        for (Iterator<Job> it = queue.iterator(); it.hasNext();) {
                            if (key.equals(it.next().key())) {
                                return false;
                            }
                        }
                        break;
                    default:
                        break;
                }
            }
            if (queue.size() >= capacity) {
                warn.accept("command queue full, dropping " + name);
                return false;
            }
            queue.addLast(new Job(key, mode, action, clock.getAsLong(), maxAgeMs, name, dependent));
            if (running) {
                return true;
            }
            running = true;
        }
        executor.execute(this::drain);
        return true;
    }

    private void drain() {
        boolean finished = false;
        try {
            drainJobs();
            finished = true;
        } finally {
            if (!finished) {
                // an Error (e.g. NoClassDefFoundError after a bundle update) ended the loop: let the next submit
                // start a new drain instead of queueing forever
                synchronized (this) {
                    running = false;
                }
            }
        }
    }

    private void drainJobs() {
        while (true) {
            Job job;
            synchronized (this) {
                job = queue.pollFirst();
                if (job == null || closed) {
                    running = false;
                    if (closed) {
                        queue.clear();
                    }
                    return;
                }
            }
            long age = clock.getAsLong() - job.enqueuedAt();
            if (job.maxAgeMs() > 0 && age > job.maxAgeMs()) {
                warn.accept("dropping " + job.name() + ": waited " + age + " ms");
                continue;
            }
            try {
                job.action().run();
            } catch (RuntimeException e) {
                warn.accept(job.name() + " failed: " + e);
            }
        }
    }

    /**
     * Removes all waiting dependent jobs (user commands that need the device switched on).
     *
     * @return the names of the removed jobs
     */
    public synchronized java.util.List<String> discardDependent() {
        java.util.List<String> removed = new java.util.ArrayList<>();
        for (Iterator<Job> it = queue.iterator(); it.hasNext();) {
            Job j = it.next();
            if (j.dependent()) {
                removed.add(j.name());
                it.remove();
            }
        }
        return removed;
    }

    public synchronized int size() {
        return queue.size();
    }

    public synchronized boolean isIdle() {
        return !running && queue.isEmpty();
    }

    /** Rejects new jobs and discards waiting ones. A running job finishes; it must check its session itself. */
    public synchronized void close() {
        closed = true;
        queue.clear();
    }
}
