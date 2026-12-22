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

import java.util.Arrays;
import java.util.List;

/**
 * Incremental decoder for the tunnel byte stream. Keeps incomplete frames between reads and never buffers more than
 * {@link #MAX_BUFFER} bytes: if a peer sends endless garbage the buffer is dropped instead of growing.
 *
 * @author Jannis Munz - Initial contribution
 */
public final class FrameStreamDecoder {

    public static final int MAX_BUFFER = 2 * (CantonFrame.HEADER_SIZE + CantonFrame.MAX_PAYLOAD);

    private byte[] buffer = new byte[0];
    private long droppedBytes;

    /** Appends received bytes and returns all frames that are now complete. */
    public synchronized List<CantonFrame> feed(byte[] data, int length) {
        byte[] all = new byte[buffer.length + length];
        System.arraycopy(buffer, 0, all, 0, buffer.length);
        System.arraycopy(data, 0, all, buffer.length, length);
        CantonFrame.ParseResult result = CantonFrame.parse(all);
        buffer = Arrays.copyOfRange(all, result.consumed(), all.length);
        if (buffer.length > MAX_BUFFER) {
            droppedBytes += buffer.length;
            buffer = new byte[0];
        }
        return result.frames();
    }

    public synchronized int buffered() {
        return buffer.length;
    }

    public synchronized long droppedBytes() {
        return droppedBytes;
    }

    public synchronized void reset() {
        buffer = new byte[0];
    }
}
