package com.share.connect.ble;

import android.content.Context;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Handler;
import android.os.Looper;

import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Uses the patched SDK recorder with controlled AudioRecord outcomes. */
public final class E01MicLifecycleSelfTest {
    public static void main(String[] args) throws Exception {
        Looper.prepareMainLooper();
        verify(true, false);
        verify(false, false);
        verify(false, true);
        Context context = new E01BootHotspotSelfTest.TestContext(new File(args.length == 0 ? "/data/local/tmp" : args[0]));
        E01CarLinkHandoff.reserve(context);
        verifyDelayedStart(context, false);
        verifyDelayedStart(context, true);
        System.out.println("PASS E01 SDK microphone release, delayed restart and cancellation");
        System.exit(0);
    }

    private static void verify(boolean blocked, boolean callbackFails) throws Exception {
        TestRecord input = new TestRecord(blocked, callbackFails);
        Thread capture = captureWith(input);
        Class<?> recorder = capture.getClass();
        try {
            if (blocked) {
                check(input.reading.await(2, TimeUnit.SECONDS), "read did not start");
                recorder.getMethod("stopRecording").invoke(capture);
            }
            capture.join(2_000L);
            check(!capture.isAlive(), "old microphone thread did not close");
            check(field(recorder, "mAudioRecord").get(capture) == null && input.released,
                    "microphone must be released on every exit");
        } finally {
            input.resume.countDown();
            capture.join(2_000L);
        }
    }

    private static Thread captureWith(TestRecord input) throws Exception {
        String sdk = "com.ucar.vehiclesdk.recorder.";
        Class<?> config = Class.forName(sdk + "AudioConfig");
        Class<?> callback = Class.forName(sdk + "CarAudioRecorder$Callback");
        Class<?> recorder = Class.forName(sdk + "CarAudioRecorder");
        Object format = config.getConstructor(int.class, int.class, int.class, int.class)
                .newInstance(16000, AudioFormat.ENCODING_PCM_16BIT, MediaRecorder.AudioSource.MIC,
                        AudioFormat.CHANNEL_IN_MONO);
        Object receiver = Proxy.newProxyInstance(callback.getClassLoader(), new Class<?>[] {callback},
                (proxy, method, arguments) -> { throw new IllegalStateException("mock callback failure"); });
        Thread capture = (Thread) recorder.getConstructor(config, boolean.class, callback)
                .newInstance(format, false, receiver);
        field(recorder, "mAudioRecord").set(capture, input);
        field(recorder, "mIsRunning").setBoolean(capture, true);
        field(recorder, "mAudioBufSize").setInt(capture, 3200);
        capture.start();
        return capture;
    }

    private static void verifyDelayedStart(Context context, boolean cancel) throws Exception {
        String sdk = "com.ucar.vehiclesdk.";
        Class<?> manager = Class.forName(sdk + "audio.UCarAudioManager");
        Class<?> listener = Class.forName(sdk + "audio.UCarAudioManager$IUCarAudioListener");
        Object audio = manager.getConstructor(Context.class, boolean.class, listener).newInstance(context, false, null);
        Class<?> format = Class.forName(sdk + "UCarCommon$AudioFormat");
        Method start = manager.getMethod("startAudioRecord", format, boolean.class);
        Method stop = manager.getMethod("stopAudioRecord");
        Field current = field(manager, "mCarAudioRecorder");
        Field pending = field(manager, "e01PendingMicrophone");
        TestRecord input = new TestRecord(true, false);
        input.releaseOnStop = false;
        Thread previous = captureWith(input);
        current.set(audio, previous);
        try {
            check(input.reading.await(2, TimeUnit.SECONDS), "old microphone did not start");
            stop.invoke(audio);
            start.invoke(audio, audioFormat(format, 16000), false);
            Object first = pending.get(audio);
            check(first != null, "new start waits for the old microphone");
            start.invoke(audio, audioFormat(format, 48000), true);
            check(pending.get(audio) != null && pending.get(audio) != first, "a later start replaces the previous request");
            pump(850L);
            check(previous.isAlive() && current.get(audio) == previous, "no microphone overlap during slow release");
            if (cancel) stop.invoke(audio);
            input.resume.countDown();
            previous.join(2_000L);
            pump(350L);
            check(!previous.isAlive() && pending.get(audio) == null, "the queued request was settled");
            Object next = current.get(audio);
            if (cancel) {
                check(next == previous, "stop must cancel the queued microphone start");
            } else {
                check(next != null && next != previous, "the microphone starts again after a slow release");
                Object config = field(next.getClass(), "mAudioConfig").get(next);
                check((int) config.getClass().getMethod("getSampleRate").invoke(config) == 48000,
                        "the newest request supplies the microphone format");
            }
        } finally {
            stop.invoke(audio);
            input.resume.countDown();
            previous.join(2_000L);
        }
    }

    private static Object audioFormat(Class<?> format, int sampleRate) throws Exception {
        return format.getConstructor(String.class, int.class, int.class, int.class)
                .newInstance("audio/pcm", AudioFormat.ENCODING_PCM_16BIT, sampleRate, AudioFormat.CHANNEL_IN_MONO);
    }

    private static void pump(long delay) {
        new Handler(Looper.getMainLooper()).postDelayed(() -> { throw new Done(); }, delay);
        try { Looper.loop(); } catch (Done finished) { }
    }

    private static final class Done extends RuntimeException {}

    private static Field field(Class<?> owner, String name) throws Exception {
        Field field = owner.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private static final class TestRecord extends AudioRecord {
        final CountDownLatch reading = new CountDownLatch(1);
        final CountDownLatch resume = new CountDownLatch(1);
        final boolean blocked;
        final boolean callbackFails;
        boolean releaseOnStop = true;
        volatile boolean released;

        TestRecord(boolean blocked, boolean callbackFails) {
            super(MediaRecorder.AudioSource.MIC, 16000, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, 3200);
            this.blocked = blocked;
            this.callbackFails = callbackFails;
        }

        @Override public int getState() { return STATE_INITIALIZED; }
        @Override public int getRecordingState() { return RECORDSTATE_RECORDING; }
        @Override public void startRecording() {}
        @Override public void stop() { if (releaseOnStop) resume.countDown(); }
        @Override public void release() { released = true; super.release(); }

        @Override public int read(short[] data, int offset, int size) {
            reading.countDown();
            if (blocked) {
                while (resume.getCount() != 0) {
                    try {
                        resume.await();
                    } catch (InterruptedException ignored) {
                        // A native read needs AudioRecord.stop(), even after the thread interrupt.
                    }
                }
            }
            return callbackFails ? 1 : ERROR_INVALID_OPERATION;
        }
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
}
