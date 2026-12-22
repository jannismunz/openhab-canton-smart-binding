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

import org.openhab.binding.cantonsmart.internal.protocol.ProtocolTest;

/**
 * Runs all tests; exits with status 1 on the first failure.
 *
 * @author Jannis Munz - Initial contribution
 */
public class AllTests {

    public static void main(String[] args) {
        long start = System.currentTimeMillis();
        try {
            ProtocolTest.run();
            QueueAndTunnelTest.run();
            HandlerTest.run();
            RegressionTest.run();
        } catch (Throwable t) {
            t.printStackTrace();
            System.exit(1);
        }
        System.out.printf("All %d checks passed in %.1f s%n", Checks.passed,
                (System.currentTimeMillis() - start) / 1000.0);
        System.exit(0);
    }
}
