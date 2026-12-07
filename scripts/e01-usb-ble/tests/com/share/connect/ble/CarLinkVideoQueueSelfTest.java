package com.share.connect.ble;

import android.media.MediaCodec;
import android.media.MediaFormat;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Collection;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** Runs against VideoQueueManager from the APK overlay on Android 5.1. */
public final class CarLinkVideoQueueSelfTest {
    private static final byte[] AUD = {0, 0, 1, 9, (byte) 0xf0};
    private static final byte[] SPS = {0, 0, 0, 1, 0x67, 0x64, 0, 0x28, (byte) 0x80};
    private static final byte[] PPS = {0, 0, 1, 0x68, (byte) 0xce, 0x32};
    private static final byte[] IDR = {0, 0, 1, 0x65, (byte) 0xb8};
    private static final byte[] DELTA = {0, 0, 1, 0x41, (byte) 0x9a};
    private static final byte[] NON_REFERENCE = {0, 0, 1, 0x01, (byte) 0x9a};

    public static void main(String[] args) throws Exception {
        checkMtkDecoderOption();
        Class<?> sdkQueue = Class.forName("com.ucar.vehiclesdk.player.VideoQueueManager");
        Object queue = sdkQueue.getConstructor().newInstance();
        Method start = sdkQueue.getMethod("setMimeType", String.class);
        Method clear = sdkQueue.getMethod("clearData");
        Method setPaused = sdkQueue.getMethod("e01SetPaused", boolean.class);
        Method put = sdkQueue.getMethod("putData", ByteBuffer.class, long.class, long.class);
        Method size = sdkQueue.getMethod("getDataSize");
        Method take = sdkQueue.getMethod("getData");

        start.invoke(queue, "video/avc");
        byte[] framed = concat(AUD, SPS, PPS, IDR);
        offer(put, queue, framed);
        check((int) size.invoke(queue) == 1, "the complete IDR was queued");
        checkAccessUnit(take.invoke(queue), framed);

        clear.invoke(queue);
        offer(put, queue, concat(AUD, IDR));
        check((int) size.invoke(queue) == 1, "a rebuilt decoder can use the same stream's headers");
        checkAccessUnit(take.invoke(queue), framed);

        offer(put, queue, DELTA);
        start.invoke(queue, "video/avc");
        offer(put, queue, concat(AUD, IDR));
        check((int) size.invoke(queue) == 0, "a new stream discarded old frames and headers");
        offer(put, queue, SPS);
        offer(put, queue, PPS);
        offer(put, queue, concat(AUD, IDR));
        check((int) size.invoke(queue) == 1, "separate SPS and PPS restored the initial keyframe");
        checkAccessUnit(take.invoke(queue), framed);

        long burstAt = System.nanoTime();
        put.invoke(queue, ByteBuffer.wrap(framed), 10L, burstAt);
        for (int index = 1; index <= 25; index++) {
            put.invoke(queue, ByteBuffer.wrap(DELTA), 10L + index, burstAt + index * 3_000_000L);
        }
        put.invoke(queue, ByteBuffer.wrap(framed), 50L, burstAt + 80_000_000L);
        for (int index = 1; index <= 25; index++) {
            put.invoke(queue, ByteBuffer.wrap(DELTA), 50L + index, burstAt + (80 + index * 3) * 1_000_000L);
        }
        check((int) size.invoke(queue) == 26, "overflow keeps the newer keyframe and its dependent frames");
        Object burstKey = take.invoke(queue);
        checkAccessUnit(burstKey, framed);
        check(presentationTime(burstKey) == 50L,
                "the decoder resumes from the newer queued keyframe");
        check(presentationTime(take.invoke(queue)) == 51L && presentationTime(take.invoke(queue)) == 52L,
                "frames after the queued keyframe retain their order");

        start.invoke(queue, "video/avc");
        put.invoke(queue, ByteBuffer.wrap(framed), 80L, burstAt);
        put.invoke(queue, ByteBuffer.wrap(DELTA), 81L, burstAt + 120_000_000L);
        put.invoke(queue, ByteBuffer.wrap(framed), 82L, burstAt + 250_000_000L);
        check((int) size.invoke(queue) == 1, "a new keyframe replaces stale backlog before overflow");
        check(presentationTime(take.invoke(queue)) == 82L,
                "the new keyframe is available immediately");

        for (int index = 0; index < 48; index++) offer(put, queue, DELTA);
        offer(put, queue, NON_REFERENCE);
        check((int) size.invoke(queue) == 48, "a disposable frame can be skipped at capacity");
        take.invoke(queue);
        offer(put, queue, DELTA);
        check((int) size.invoke(queue) == 48, "dropping a disposable frame keeps the live reference chain usable");

        for (int index = 0; index < 52; index++) offer(put, queue, DELTA);
        check((int) size.invoke(queue) == 48, "overflow preserves queued references and waits for a safe restart");
        offer(put, queue, concat(AUD, IDR));
        check((int) size.invoke(queue) == 1, "queue recovered after overflow");
        checkAccessUnit(take.invoke(queue), framed);

        put.invoke(queue, ByteBuffer.wrap(NON_REFERENCE), 100L, System.nanoTime());
        for (long pts = 101L; pts <= 148L; pts++) {
            put.invoke(queue, ByteBuffer.wrap(DELTA), pts, System.nanoTime());
        }
        check(presentationTime(take.invoke(queue)) == 101L, "discard the pending disposable frame before a reference");
        offer(put, queue, DELTA);
        check((int) size.invoke(queue) == 48, "the decoder keeps receiving the reference chain");

        setPaused.invoke(queue, true);
        check((int) size.invoke(queue) == 0, "pausing discards the pending picture");
        start.invoke(queue, "video/avc");
        offer(put, queue, framed);
        offer(put, queue, DELTA);
        check((int) size.invoke(queue) == 0, "a format announcement does not resume a hidden picture");
        setPaused.invoke(queue, false);
        check((int) size.invoke(queue) == 0, "cached frames stay separate from the live queue");
        offer(put, queue, DELTA);
        check((int) size.invoke(queue) == 1, "live deltas can follow a complete cached GOP");
        Object cachedKey = take.invoke(queue);
        checkAccessUnit(cachedKey, framed);
        check(replayKind(cachedKey) == 2, "the reference keyframe is decoded without display");
        check(replayKind(take.invoke(queue)) == 1, "the latest cached picture is displayed");
        check(replayKind(take.invoke(queue)) == 0, "live frames follow the cached picture");

        setPaused.invoke(queue, true);
        setPaused.invoke(queue, false);
        offer(put, queue, DELTA);
        offer(put, queue, concat(AUD, IDR));
        check((int) size.invoke(queue) == 1, "a new keyframe supersedes pending cached and live frames");
        Object latestKey = take.invoke(queue);
        checkAccessUnit(latestKey, framed);
        check(replayKind(latestKey) == 0, "the new keyframe does not wait for replay");

        start.invoke(queue, "video/avc");
        long first = System.nanoTime() - 3_100_000_000L;
        for (int i = 0; i <= 6; i++) {
            put.invoke(queue, ByteBuffer.wrap(DELTA), 0L, first + i * 500_000_000L);
        }
        check((int) size.invoke(queue) == 0, "without an IDR, the projection is receiving but cannot feed the codec");
        Method claimStall = sdkQueue.getMethod("e01TakeInputStall");
        check((boolean) claimStall.invoke(queue), "the SDK queue detects a sustained decoder input stall");
        check(!(boolean) claimStall.invoke(queue), "pending recovery cannot be requested every heartbeat");
        checkConcurrentTrim(queue, start, put, take, framed, false);
        checkConcurrentTrim(queue, start, put, take, framed, true);
        checkLateOutputCallback(sdkQueue);
        System.out.println("PASS CarLink video queue, atomic trim, resume and released callbacks");
    }

    private static void checkConcurrentTrim(Object queue, Method start, Method put, Method take,
                                            byte[] framed, boolean keepQueuedKey) throws Exception {
        TrimmingQueue pending = new TrimmingQueue();
        field(queue.getClass(), "mBufferQueue").set(queue, pending);
        start.invoke(queue, "video/avc");
        long when = System.nanoTime() - 300_000_000L;
        put.invoke(queue, ByteBuffer.wrap(framed), 100L, when);
        put.invoke(queue, ByteBuffer.wrap(DELTA), 101L, when + 10_000_000L);
        if (keepQueuedKey) {
            put.invoke(queue, ByteBuffer.wrap(framed), 200L, when + 20_000_000L);
            for (int i = 1; i <= 45; i++) {
                put.invoke(queue, ByteBuffer.wrap(DELTA), 200L + i, when + (20 + i) * 1_000_000L);
            }
        }
        pending.oldKey = pending.peek();
        AtomicReference<Object> frame = new AtomicReference<>();
        AtomicReference<Throwable> error = new AtomicReference<>();
        Thread decoder = new Thread(() -> {
            try {
                frame.set(take.invoke(queue));
            } catch (Exception failure) {
                error.set(failure);
            }
        }, "carlink-trim-test");
        decoder.setDaemon(true);
        decoder.start();
        check(pending.taking.await(2, TimeUnit.SECONDS), "decoder must be ready to take a frame");
        if (keepQueuedKey) {
            put.invoke(queue, ByteBuffer.wrap(DELTA), 246L, when + 70_000_000L);
        } else {
            put.invoke(queue, ByteBuffer.wrap(framed), 200L, when + 250_000_000L);
        }
        decoder.join(2_000);
        check(!decoder.isAlive() && error.get() == null && frame.get() != null,
                "decoder must wake once the queue has a safe frame");
        check(presentationTime(frame.get()) == 200L, "a concurrent decoder must see the new keyframe first");
    }

    private static void checkMtkDecoderOption() {
        String decoder = "OMX.MTK.VIDEO.DECODER.AVC";
        String key = "vdec-lowlatency";
        MediaFormat avc = MediaFormat.createVideoFormat("video/avc", 1920, 720);
        check(!E01CarLinkDecoder.requestLowLatency(avc, decoder, false) && !avc.containsKey(key),
                "ordinary mode must omit the vendor key");
        check(!E01CarLinkDecoder.requestLowLatency(avc, "OMX.google.h264.decoder", true) && !avc.containsKey(key),
                "software AVC decoder must keep its original format");
        MediaFormat hevc = MediaFormat.createVideoFormat("video/hevc", 1920, 720);
        check(!E01CarLinkDecoder.requestLowLatency(hevc, decoder, true) && !hevc.containsKey(key),
                "the MTK AVC setting does not apply to other formats");
        check(E01CarLinkDecoder.requestLowLatency(avc, decoder, true) && avc.getInteger(key) == 1,
                "trial sends a single integer request to the MTK AVC decoder");
    }

    private static void checkLateOutputCallback(Class<?> sdkQueue) throws Exception {
        String codecName = "com.ucar.vehiclesdk.player.VideoPlayerV2";
        Class<?> type = Class.forName(codecName);
        Object player = type.getConstructor(sdkQueue, int.class, String.class)
                .newInstance(sdkQueue.getConstructor().newInstance(), 30, "video/avc");
        MediaCodec.Callback callback;
        MediaCodec codec;
        try {
            codec = (MediaCodec) field(type, "mCodec").get(player);
            Constructor<?> constructor = Class.forName(codecName + "$1").getDeclaredConstructor(type);
            constructor.setAccessible(true);
            callback = (MediaCodec.Callback) constructor.newInstance(player);
        } finally {
            type.getMethod("release").invoke(player);
        }
        callback.onOutputBufferAvailable(codec, 0, new MediaCodec.BufferInfo());
    }

    private static final class TrimmingQueue extends LinkedBlockingQueue<Object> {
        final CountDownLatch taking = new CountDownLatch(1);
        final CountDownLatch trimmed = new CountDownLatch(1);
        final CountDownLatch taken = new CountDownLatch(1);
        Object oldKey;

        @Override public Object take() throws InterruptedException {
            taking.countDown();
            check(trimmed.await(2, TimeUnit.SECONDS), "timed out waiting for the trim");
            Object frame = super.take();
            taken.countDown();
            return frame;
        }

        @Override public int drainTo(Collection<? super Object> batch) {
            int count = super.drainTo(batch);
            trimmed.countDown();
            return count;
        }

        @Override public boolean remove(Object frame) {
            boolean removed = super.remove(frame);
            if (removed && frame == oldKey) {
                trimmed.countDown();
                try {
                    check(taken.await(2, TimeUnit.SECONDS), "the decoder must run after the first removal");
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(interrupted);
                }
            }
            return removed;
        }
    }

    private static Field field(Class<?> type, String name) throws Exception {
        Field field = type.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private static int replayKind(Object unit) throws Exception {
        return field(unit.getClass(), "e01ReplayKind").getInt(unit);
    }

    private static long presentationTime(Object unit) throws Exception {
        return (long) unit.getClass().getMethod("presentationTimeUs").invoke(unit);
    }

    private static void offer(Method put, Object queue, byte[] data) throws Exception {
        put.invoke(queue, ByteBuffer.wrap(data), 0L, System.nanoTime());
    }

    private static void checkAccessUnit(Object unit, byte[] expected) throws Exception {
        check((boolean) unit.getClass().getMethod("isKeyFrame").invoke(unit), "IDR after an AUD must be a keyframe");
        ByteBuffer frame = (ByteBuffer) unit.getClass().getMethod("data").invoke(unit);
        byte[] actual = new byte[frame.remaining()];
        frame.get(actual);
        check(Arrays.equals(actual, expected), "keyframe must have the current SPS and PPS");
    }

    private static byte[] concat(byte[]... arrays) {
        int length = 0;
        for (byte[] array : arrays) length += array.length;
        ByteBuffer result = ByteBuffer.allocate(length);
        for (byte[] array : arrays) result.put(array);
        return result.array();
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
