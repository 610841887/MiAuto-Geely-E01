package com.share.connect.ble;

import java.io.IOException;
import java.io.OutputStream;
import java.util.concurrent.ArrayBlockingQueue;

final class UsbCommandWriter {
    interface Write {
        void frame(int type, byte[] bytes) throws IOException;
    }

    private static final class Frame {
        final int type;
        final byte[] bytes;

        Frame(int type, byte[] bytes) {
            this.type = type;
            this.bytes = bytes;
        }
    }

    private final ArrayBlockingQueue<Frame> pending;
    private final Thread worker;
    private boolean stopped;

    UsbCommandWriter(int capacity, Write write, Runnable onFailure) {
        pending = new ArrayBlockingQueue<>(capacity);
        worker = new Thread(() -> {
            try {
                while (!Thread.currentThread().isInterrupted()) {
                    Frame frame = pending.take();
                    write.frame(frame.type, frame.bytes);
                }
            } catch (InterruptedException closing) {
                Thread.currentThread().interrupt();
            } catch (IOException | RuntimeException failure) {
                onFailure.run();
            }
        }, "MiAuto USB HCI output");
    }

    void start() { worker.start(); }

    synchronized boolean offer(int type, byte[] bytes) {
        return !stopped && pending.offer(new Frame(type, bytes));
    }

    synchronized void stop() {
        stopped = true;
        pending.clear();
        worker.interrupt();
    }

    static void writeFrame(OutputStream stream, int type, byte[] bytes) throws IOException {
        stream.write(type);
        stream.write(bytes.length & 255);
        stream.write(bytes.length >>> 8);
        stream.write(bytes);
        stream.flush();
    }
}
