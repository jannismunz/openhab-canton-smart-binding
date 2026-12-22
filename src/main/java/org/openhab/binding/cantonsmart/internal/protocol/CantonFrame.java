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
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * A single frame of the Canton "FFAA" binary protocol.
 *
 * <pre>
 * +------+------+---------+------+---------+----------+
 * | 0xFF | 0xAA | cmd (2) | type | len (2) | data ... |
 * +------+------+---------+------+---------+----------+
 * </pre>
 *
 * All multi-byte values are big endian. Protocol knowledge is based on the reverse engineering work of
 * Mark Schenkl (https://github.com/MSchenkl/ha-canton-smart-connect, MIT licensed).
 *
 * @author Jannis Munz - Initial contribution
 */
public final class CantonFrame {

    public static final int HEADER_SIZE = 7;
    private static final byte MAGIC_1 = (byte) 0xFF;
    private static final byte MAGIC_2 = (byte) 0xAA;

    // Command IDs (byte 3 of the frame; byte 2 is always 0). Names and meaning follow the
    // thecodingdad/ha-canton reference, see docs/PROTOCOL.md.
    public static final int CMD_SOURCE_INFO = 0x0002;
    public static final int CMD_SOURCE = 0x0003;
    public static final int CMD_EQ = 0x0004;
    public static final int CMD_MENU = 0x0005;
    public static final int CMD_STANDBY = 0x0006;
    public static final int CMD_PRESET = 0x0007;
    public static final int CMD_MUTE = 0x0009;
    public static final int CMD_BT_PAIR = 0x000A;
    public static final int CMD_VOLUME = 0x000C;

    /** @deprecated 1.x name, not used by 2.x (meaning unknown). */
    @Deprecated
    public static final int CMD_FIRMWARE = 0x0001;
    /** @deprecated 1.x name of {@link #CMD_SOURCE_INFO}. */
    @Deprecated
    public static final int CMD_STATUS = CMD_SOURCE_INFO;
    /** @deprecated 1.x name of {@link #CMD_SOURCE}. */
    @Deprecated
    public static final int CMD_INPUT_MODE = CMD_SOURCE;
    /** @deprecated 1.x name of {@link #CMD_STANDBY}. */
    @Deprecated
    public static final int CMD_POWER = CMD_STANDBY;
    /** @deprecated 1.x name of {@link #CMD_MUTE}. */
    @Deprecated
    public static final int CMD_SETTING_09 = CMD_MUTE;
    /** @deprecated sent by 1.x, not documented by any reference; never sent by 2.x. */
    @Deprecated
    public static final int CMD_ZONE = 0x000B;

    // Type bytes
    public static final int TYPE_SET = 0x01;
    public static final int TYPE_GET = 0x02;
    public static final int TYPE_ACTION = 0x03;
    public static final int TYPE_EXIT = 0x04;

    /** Largest payload accepted from the device; real payloads are a few dozen bytes. */
    public static final int MAX_PAYLOAD = 4096;

    private final int command;
    private final int type;
    private final byte[] data;

    public CantonFrame(int command, int type, byte[] data) {
        this.command = command & 0xFFFF;
        this.type = type & 0xFF;
        this.data = data.clone();
    }

    public static CantonFrame of(int command, int type, int... data) {
        byte[] bytes = new byte[data.length];
        for (int i = 0; i < data.length; i++) {
            bytes[i] = (byte) data[i];
        }
        return new CantonFrame(command, type, bytes);
    }

    public int getCommand() {
        return command;
    }

    public int getType() {
        return type;
    }

    public byte[] getData() {
        return data.clone();
    }

    public int length() {
        return data.length;
    }

    /** Unsigned byte at the given index. */
    public int u8(int index) {
        return data[index] & 0xFF;
    }

    /** Signed byte at the given index. */
    public int s8(int index) {
        return data[index];
    }

    public byte[] toBytes() {
        ByteArrayOutputStream out = new ByteArrayOutputStream(HEADER_SIZE + data.length);
        out.write(MAGIC_1);
        out.write(MAGIC_2);
        out.write((command >> 8) & 0xFF);
        out.write(command & 0xFF);
        out.write(type);
        out.write((data.length >> 8) & 0xFF);
        out.write(data.length & 0xFF);
        out.write(data, 0, data.length);
        return out.toByteArray();
    }

    /**
     * Result of parsing a byte stream: the complete frames and the number of bytes consumed. Bytes after
     * {@link #consumed} belong to an incomplete frame and should be kept for the next read.
     */
    public record ParseResult(List<CantonFrame> frames, int consumed) {
    }

    /**
     * Parses all complete frames in the given buffer. Garbage before a magic sequence is skipped.
     */
    public static ParseResult parse(byte[] raw, int length) {
        List<CantonFrame> frames = new ArrayList<>();
        int pos = 0;
        while (pos + HEADER_SIZE <= length) {
            if (raw[pos] != MAGIC_1 || raw[pos + 1] != MAGIC_2) {
                int next = indexOfMagic(raw, pos + 1, length);
                if (next < 0) {
                    // keep a trailing 0xFF, it might be the start of the next frame
                    pos = (raw[length - 1] == MAGIC_1) ? length - 1 : length;
                    break;
                }
                pos = next;
                continue;
            }
            int cmd = ((raw[pos + 2] & 0xFF) << 8) | (raw[pos + 3] & 0xFF);
            int typ = raw[pos + 4] & 0xFF;
            int len = ((raw[pos + 5] & 0xFF) << 8) | (raw[pos + 6] & 0xFF);
            if (raw[pos + 2] != 0 || len > MAX_PAYLOAD) {
                // not a plausible header: skip this magic and resynchronise
                int next = indexOfMagic(raw, pos + 1, length);
                pos = next < 0 ? ((raw[length - 1] == MAGIC_1) ? length - 1 : length) : next;
                continue;
            }
            if (pos + HEADER_SIZE + len > length) {
                break; // incomplete
            }
            frames.add(new CantonFrame(cmd, typ, Arrays.copyOfRange(raw, pos + HEADER_SIZE, pos + HEADER_SIZE + len)));
            pos += HEADER_SIZE + len;
        }
        return new ParseResult(frames, pos);
    }

    public static ParseResult parse(byte[] raw) {
        return parse(raw, raw.length);
    }

    private static int indexOfMagic(byte[] raw, int from, int length) {
        for (int i = from; i < length - 1; i++) {
            if (raw[i] == MAGIC_1 && raw[i + 1] == MAGIC_2) {
                return i;
            }
        }
        return -1;
    }

    public static String toHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 3);
        for (int i = 0; i < bytes.length; i++) {
            if (i > 0) {
                sb.append(' ');
            }
            sb.append(String.format("%02X", bytes[i] & 0xFF));
        }
        return sb.toString();
    }

    public boolean isCommand(int cmd) {
        return command == cmd;
    }

    /** Big-endian unsigned 32-bit value starting at the given index (used for OSD menu IDs). */
    public long u32(int index) {
        return ((long) u8(index) << 24) | (u8(index + 1) << 16) | (u8(index + 2) << 8) | u8(index + 3);
    }

    @Override
    public String toString() {
        return String.format("Frame[cmd=0x%04X, type=0x%02X, data=%s]", command, type, toHex(data));
    }
}
