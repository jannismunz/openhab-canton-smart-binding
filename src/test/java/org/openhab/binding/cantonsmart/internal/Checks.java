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

import java.util.function.BooleanSupplier;

/**
 * Minimal assertion helper (the build has no access to JUnit).
 *
 * @author Jannis Munz - Initial contribution
 */
public final class Checks {

    public static int passed;
    public static String group = "";

    private Checks() {
    }

    public static void group(String name) {
        group = name;
        System.out.println("-- " + name);
    }

    public static void check(boolean condition, String what) {
        if (!condition) {
            throw new AssertionError("FAILED [" + group + "]: " + what);
        }
        passed++;
    }

    /** Waits up to timeoutMs for the condition. */
    public static void eventually(BooleanSupplier condition, long timeoutMs, String what) {
        long end = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < end) {
            if (condition.getAsBoolean()) {
                passed++;
                return;
            }
            sleep(20);
        }
        check(condition.getAsBoolean(), what + " (after " + timeoutMs + " ms)");
    }

    public static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
