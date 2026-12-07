package com.share.connect.ble;

import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.audiofx.AcousticEchoCanceler;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

public final class E01CarLinkRecorder extends AudioRecord {
    private static final String TAG = "MiAuto/E01CarLinkMic";

    private final boolean expandToStereo;
    private final int packetBufferBytes;
    private long nextCaptureLogMs;
    private int samplesSinceLog;
    private int peakSinceLog;

    private E01CarLinkRecorder(int source, int rate, int mask, int encoding, int bufferBytes,
                              boolean expandToStereo) {
        super(source, rate, mask, encoding, bufferBytes);
        this.expandToStereo = expandToStereo;
        packetBufferBytes = expandToStereo ? bufferBytes * 2 : bufferBytes;
    }

    public static E01CarLinkRecorder create(int source, int rate, int requestedMask, int encoding,
                                           boolean supportsStereo) {
        boolean expandToStereo = requestedMask == AudioFormat.CHANNEL_IN_STEREO && !supportsStereo;
        int captureMask = expandToStereo ? AudioFormat.CHANNEL_IN_MONO : requestedMask;
        int bufferBytes = AudioRecord.getMinBufferSize(rate, captureMask, encoding);
        String format = "source=" + source + " rate=" + rate + " requestedMask=" + requestedMask
                + " captureMask=" + captureMask + " encoding=" + encoding + " bufferBytes=" + bufferBytes;
        if (bufferBytes <= 0) {
            Log.w(TAG, "Legacy recorder format unavailable " + format);
            return null;
        }
        try {
            E01CarLinkRecorder record =
                    new E01CarLinkRecorder(source, rate, captureMask, encoding, bufferBytes, expandToStereo);
            if (record.getState() == AudioRecord.STATE_INITIALIZED) {
                Log.i(TAG, "Legacy recorder ready " + format);
                return record;
            }
            record.release();
            Log.w(TAG, "Legacy recorder did not initialize " + format);
        } catch (RuntimeException failure) {
            Log.w(TAG, "Legacy recorder creation failed " + format, failure);
        }
        return null;
    }

    public int getPacketBufferBytes() {
        return packetBufferBytes;
    }

    public static void unblockRead(AudioRecord record) {
        if (record == null) return;
        new Thread(() -> {
            synchronized (record) {
                try {
                    if (record.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING) record.stop();
                } catch (RuntimeException failure) {
                    Log.w(TAG, "Could not stop microphone read", failure);
                }
            }
        }, "MiAuto microphone stop").start();
    }

    public interface Restart {
        void resumeMicrophone(PendingStart pending, Object format, boolean callActive);
    }

    public static final class PendingStart {
        private final Handler worker;
        private final Runnable check;
        private volatile boolean cancelled;

        private PendingStart(Restart restart, Thread previous, Object format, boolean callActive) {
            Looper looper = Looper.myLooper();
            worker = new Handler(looper == null ? Looper.getMainLooper() : looper);
            check = E01CarLinkHandoff.guardCarLinkWork(() -> {
                if (cancelled) return;
                if (previous.isAlive()) schedule();
                else restart.resumeMicrophone(this, format, callActive);
            });
        }

        private void schedule() {
            worker.postDelayed(check, 100L);
        }

        public void cancel() {
            cancelled = true;
            worker.removeCallbacks(check);
        }
    }

    public static PendingStart deferStart(Restart restart, Thread previous, Object format, boolean callActive) {
        PendingStart pending = new PendingStart(restart, previous, format, callActive);
        pending.schedule();
        return pending;
    }

    public static void releaseCapture(AudioRecord record, AcousticEchoCanceler canceler) {
        try {
            if (canceler != null) canceler.release();
        } catch (RuntimeException failure) {
            Log.w(TAG, "Could not release microphone echo cancellation", failure);
        } finally {
            if (record != null) {
                synchronized (record) {
                    try {
                        record.release();
                        Log.i(TAG, "Microphone capture released");
                    } catch (RuntimeException failure) {
                        Log.w(TAG, "Could not release microphone capture", failure);
                    }
                }
            }
        }
    }

    public static void captureFailed(RuntimeException failure) {
        Log.w(TAG, "Microphone capture ended early", failure);
    }

    public static void readFailed(int status) {
        Log.w(TAG, "Stopping microphone after read error " + status);
    }

    @Override public int read(short[] samples, int offset, int size) {
        if (expandToStereo && (samples == null || offset < 0 || size < 0 || size > samples.length - offset)) {
            return ERROR_BAD_VALUE;
        }
        int captured = super.read(samples, offset, expandToStereo ? size / 2 : size);
        logCapture(samples, offset, captured);
        if (expandToStereo && captured > 0) {
            duplicateMono(samples, offset, captured);
            return captured * 2;
        }
        return captured;
    }

    static void duplicateMono(short[] samples, int offset, int count) {
        // Expand backwards so the input samples that still need copying stay intact.
        for (int i = count - 1; i >= 0; i--) {
            short sample = samples[offset + i];
            int pair = offset + i * 2;
            samples[pair] = sample;
            samples[pair + 1] = sample;
        }
    }

    private void logCapture(short[] samples, int offset, int captured) {
        if (captured > 0) {
            samplesSinceLog += captured;
            for (int i = offset; i < offset + captured; i++) {
                peakSinceLog = Math.max(peakSinceLog, Math.abs(samples[i]));
            }
        }
        long now = SystemClock.elapsedRealtime();
        if (now < nextCaptureLogMs) return;
        if (captured < 0) {
            Log.w(TAG, "Capture read failed result=" + captured);
        } else {
            Log.i(TAG, "Capture samples=" + samplesSinceLog + " peak=" + peakSinceLog);
        }
        nextCaptureLogMs = now + 1000;
        samplesSinceLog = 0;
        peakSinceLog = 0;
    }
}
