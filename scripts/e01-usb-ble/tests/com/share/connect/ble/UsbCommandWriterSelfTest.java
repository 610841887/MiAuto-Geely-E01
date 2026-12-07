package com.share.connect.ble;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

public final class UsbCommandWriterSelfTest {
    public static void main(String[] args) throws Exception {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        CountDownLatch writing = new CountDownLatch(1);
        CountDownLatch unblock = new CountDownLatch(1);
        CountDownLatch written = new CountDownLatch(3);
        UsbCommandWriter writer = new UsbCommandWriter(2, (type, bytes) -> {
            writing.countDown();
            try {
                if (!unblock.await(2, TimeUnit.SECONDS)) throw new IOException("The fixture never unblocked");
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IOException(interrupted);
            }
            UsbCommandWriter.writeFrame(output, type, bytes);
            written.countDown();
        }, () -> { throw new AssertionError("Unexpected command write failure"); });
        writer.start();
        try {
            assert writer.offer(4, new byte[] { 21 });
            assert writing.await(2, TimeUnit.SECONDS);
            assert writer.offer(2, new byte[] { 22, 23 });
            assert writer.offer(7, new byte[0]);
            assert !writer.offer(9, new byte[0]);
            unblock.countDown();
            assert written.await(2, TimeUnit.SECONDS);
            assert Arrays.equals(output.toByteArray(), new byte[] { 4, 1, 0, 21, 2, 2, 0, 22, 23, 7, 0, 0 });
        } finally {
            writer.stop();
        }
        assert !writer.offer(9, new byte[0]);
        System.out.println("USB writes stay ordered and reject overflow while the pipe is blocked");
    }
}
