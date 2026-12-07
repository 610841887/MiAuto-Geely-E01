package com.share.connect.ble;

import java.io.IOException;
import java.util.Arrays;

final class UsbFrames {
    interface Receiver { void packet(byte[] data); }
    final int type;
    private final byte[] buffer = new byte[2056];
    private int used;

    UsbFrames(int type) {
        if (type != 2 && type != 4) throw new IllegalArgumentException("Unsupported HCI packet type");
        this.type = type;
    }

    void accept(byte[] bytes, Receiver receiver) throws IOException {
        for (byte value : bytes) {
            if (used == buffer.length) throw new IOException("HCI buffer overflow");
            buffer[used++] = value;
            int header = type == 4 ? 2 : 4;
            if (used < header) continue;
            int length = type == 4 ? (buffer[1]&255) : (buffer[2]&255) | (buffer[3]&255)<<8;
            int total = header + length;
            if (total > 1028) throw new IOException("HCI packet exceeds the controller buffer");
            if (used == total) {
                receiver.packet(Arrays.copyOf(buffer, used));
                used = 0;
            }
        }
    }
}
