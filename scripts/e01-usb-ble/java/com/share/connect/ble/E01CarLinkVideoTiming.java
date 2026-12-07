package com.share.connect.ble;

import android.media.MediaCodec;
import android.media.MediaFormat;
import android.util.Log;

import java.util.Arrays;

public final class E01CarLinkVideoTiming {
    private static final String TAG = "MiAuto/E01CarLinkVideo";
    private static final String FRAME_TAG = "E01CarLinkFrame";
    private static final long REPORT_INTERVAL_NANOS = 1_000_000_000L;
    private static final long INPUT_STALL_NANOS = 3_000_000_000L;
    private static final long RECOVERY_COOLDOWN_NANOS = 20_000_000_000L;
    private static final int MAX_PENDING_OUTPUTS = 64;

    // shortcut: Sample the newest 64 outstanding inputs, raise the bound if a decoder buffers more.
    private final Object[] pendingCodec = new Object[MAX_PENDING_OUTPUTS];
    private final long[] pendingPts = new long[MAX_PENDING_OUTPUTS];
    private final long[] pendingSince = new long[MAX_PENDING_OUTPUTS];
    private final long[] pendingReceivedAt = new long[MAX_PENDING_OUTPUTS];
    private final long[] pendingOutputAt = new long[MAX_PENDING_OUTPUTS];
    private final boolean[] pendingReplay = new boolean[MAX_PENDING_OUTPUTS];
    private int nextPending;

    private boolean active;
    private long firstReceivedAt;
    private long lastReceivedAt;
    private long continuousReceiveSince;
    private long lastAcceptedAt;
    private long lastLiveSubmitAt;
    private long lastRecoveryAt;
    private boolean recoveryAttempted;
    private long windowStart;
    private int received;
    private long receivedBytes;
    private int submitted;
    private int queueDepth;
    private int maxQueueDepth;
    private int decoded;
    private long longestReceiveGap;
    private long totalSubmitDelay;
    private long longestSubmitDelay;
    private long totalDecodeDelay;
    private long longestDecodeDelay;
    private int surfaceSubmitted;
    private long totalSurfaceDelay;
    private long longestSurfaceDelay;
    private long lastOversizeLogAt;

    public void onReceived(long receivedAt, int bytes, int depth) {
        log(recordReceived(receivedAt, bytes, depth, Log.isLoggable(FRAME_TAG, Log.DEBUG)));
    }

    public synchronized void onAccepted(long receivedAt) {
        lastAcceptedAt = receivedAt;
    }

    public synchronized void onNewStream() {
        recoveryAttempted = false;
    }

    public static void backlogTrimmed(int frames) {
        if (frames > 0) Log.i(TAG, "trimmed " + frames + " queued video frames before a keyframe");
    }

    public static void backlogWaitingForKeyFrame() {
        Log.w(TAG, "video queue full without a replacement keyframe, keeping queued references");
    }

    public synchronized boolean takeInputStall() {
        if (!claimInputStall(System.nanoTime())) return false;
        Log.w(TAG, "rebinding stalled video, live packets still arriving, queueAccepted="
                + (lastReceivedAt - lastAcceptedAt < INPUT_STALL_NANOS && lastAcceptedAt != 0));
        return true;
    }

    synchronized boolean claimInputStall(long now) {
        long receiveAge = now - lastReceivedAt;
        if (!active || recoveryAttempted || receiveAge < 0 || receiveAge >= REPORT_INTERVAL_NANOS
                || lastReceivedAt - continuousReceiveSince < INPUT_STALL_NANOS
                || (lastLiveSubmitAt != 0 && lastReceivedAt - lastLiveSubmitAt < INPUT_STALL_NANOS)
                || (lastRecoveryAt != 0 && now - lastRecoveryAt < RECOVERY_COOLDOWN_NANOS)) return false;
        lastRecoveryAt = now;
        recoveryAttempted = true;
        return true;
    }

    public void queueInput(MediaCodec codec, int index, int size, long pts, long receivedAt, int replayKind) {
        boolean replay = replayKind != 0;
        long queuedAt = System.nanoTime();
        // The codec can deliver an output before queueInputBuffer returns.
        int tracked = recordQueued(codec, pts, receivedAt, queuedAt, replay);
        try {
            codec.queueInputBuffer(index, 0, size, pts, 0);
        } catch (RuntimeException | Error failure) {
            discardQueued(tracked, codec, queuedAt);
            throw failure;
        }
        if (!replay) log(recordSubmitted(receivedAt, System.nanoTime()));
    }

    public int onDecoderOutput(MediaCodec codec, MediaCodec.BufferInfo info) {
        if ((info.flags & (MediaCodec.BUFFER_FLAG_CODEC_CONFIG | MediaCodec.BUFFER_FLAG_END_OF_STREAM)) != 0) return -1;
        return recordOutput(codec, info.presentationTimeUs, System.nanoTime());
    }

    public void onOutputReleased(MediaCodec codec, int slot, long surfaceAt) {
        if (slot < 0) return;
        log(recordSurface(codec, slot, surfaceAt, surfaceAt != 0 && Log.isLoggable(FRAME_TAG, Log.DEBUG)));
    }

    public static void configured(String mime, int width, int height, int inputCapacity) {
        Log.i(TAG, "configure mime=" + mime + " size=" + width + "x" + height
                + " requestedInputBytes=" + inputCapacity);
    }

    public static void outputFormat(MediaCodec codec, MediaFormat format) {
        String name;
        try {
            name = codec.getName();
        } catch (IllegalStateException released) {
            name = "unavailable";
        }
        Log.i(TAG, "output decoder=" + name + " format=" + format);
    }

    public synchronized void inputTooSmall(int frameBytes, int capacity) {
        long now = System.nanoTime();
        if (lastOversizeLogAt != 0 && now - lastOversizeLogAt < REPORT_INTERVAL_NANOS) return;
        lastOversizeLogAt = now;
        Log.w(TAG, "dropped frameBytes=" + frameBytes + " inputCapacity=" + capacity + "; waiting for keyframe");
    }

    public synchronized void reset() {
        active = false;
        lastOversizeLogAt = 0;
        lastAcceptedAt = 0;
        lastLiveSubmitAt = 0;
        queueDepth = 0;
        Arrays.fill(pendingCodec, null);
        nextPending = 0;
        clearWindow();
    }

    synchronized String recordReceived(long receivedAt, int bytes, int depth, boolean trace) {
        long gap = -1;
        if (!active) {
            active = true;
            firstReceivedAt = receivedAt;
            lastReceivedAt = receivedAt;
            continuousReceiveSince = receivedAt;
            windowStart = receivedAt;
        } else if (receivedAt - lastReceivedAt > 0) {
            gap = receivedAt - lastReceivedAt;
            longestReceiveGap = Math.max(longestReceiveGap, gap);
            lastReceivedAt = receivedAt;
            if (gap >= REPORT_INTERVAL_NANOS) continuousReceiveSince = receivedAt;
        }
        received++;
        receivedBytes += bytes;
        queueDepth = depth;
        maxQueueDepth = Math.max(maxQueueDepth, depth);
        if (trace) {
            Log.d(FRAME_TAG, "receive ns=" + receivedAt + " gapUs=" + (gap < 0 ? -1 : gap / 1_000)
                    + " depth=" + depth);
        }
        return reportWhenDue(receivedAt);
    }

    synchronized String recordSubmitted(long receivedAt, long submittedAt) {
        // A frame taken before a queue clear can finish submitting after the clear.
        if (!active || receivedAt - firstReceivedAt < 0) return null;
        lastLiveSubmitAt = submittedAt;
        recoveryAttempted = false;
        long delay = submittedAt - receivedAt;
        submitted++;
        totalSubmitDelay += delay;
        longestSubmitDelay = Math.max(longestSubmitDelay, delay);
        return reportWhenDue(submittedAt);
    }

    synchronized int recordQueued(Object codec, long pts, long receivedAt, long queuedAt, boolean replay) {
        // Replay can be submitted before the new live receive window opens.
        if (replay ? receivedAt <= 0 : !active || receivedAt - firstReceivedAt < 0) return -1;
        int slot = nextPending;
        pendingCodec[slot] = codec;
        pendingPts[slot] = pts;
        pendingSince[slot] = queuedAt;
        pendingReceivedAt[slot] = receivedAt;
        pendingOutputAt[slot] = 0;
        pendingReplay[slot] = replay;
        nextPending = (slot + 1) % MAX_PENDING_OUTPUTS;
        return slot;
    }

    synchronized void discardQueued(int slot, Object codec, long queuedAt) {
        if (slot >= 0 && pendingCodec[slot] == codec && pendingSince[slot] == queuedAt) pendingCodec[slot] = null;
    }

    synchronized int recordOutput(Object codec, long pts, long outputAt) {
        for (int i = 0; i < MAX_PENDING_OUTPUTS; i++) {
            int slot = (nextPending + i) % MAX_PENDING_OUTPUTS;
            if (pendingCodec[slot] != codec || pendingPts[slot] != pts || pendingOutputAt[slot] != 0) continue;
            long delay = outputAt - pendingSince[slot];
            if (delay < 0) return -1;
            pendingOutputAt[slot] = outputAt;
            if (pendingReplay[slot]) return slot;
            decoded++;
            totalDecodeDelay += delay;
            longestDecodeDelay = Math.max(longestDecodeDelay, delay);
            log(reportWhenDue(outputAt));
            return slot;
        }
        return -1;
    }

    synchronized String recordSurface(Object codec, int slot, long surfaceAt, boolean trace) {
        if (slot < 0 || pendingCodec[slot] != codec || pendingOutputAt[slot] == 0) return null;
        long outputAt = pendingOutputAt[slot];
        long receivedAt = pendingReceivedAt[slot];
        pendingCodec[slot] = null;
        if (surfaceAt == 0 || surfaceAt < outputAt) return null;
        boolean replay = pendingReplay[slot];
        E01CarLinkDiagnostics.frameSubmitted(receivedAt, surfaceAt, replay);
        if (replay) return null;
        long delay = surfaceAt - receivedAt;
        surfaceSubmitted++;
        totalSurfaceDelay += delay;
        longestSurfaceDelay = Math.max(longestSurfaceDelay, delay);
        if (trace) {
            Log.d(FRAME_TAG, "submit ns=" + surfaceAt + " receiveNs=" + receivedAt + " outputNs=" + outputAt);
        }
        return reportWhenDue(surfaceAt);
    }

    private String reportWhenDue(long now) {
        long windowNanos = now - windowStart;
        if (windowNanos < REPORT_INTERVAL_NANOS) return null;
        long windowMs = windowNanos / 1_000_000;
        String report = "windowMs=" + windowMs
                + " received=" + received + " submitted=" + submitted
                + " receiveGapMaxMs=" + longestReceiveGap / 1_000_000
                + " recvToCodecAvgUs=" + (submitted == 0 ? -1 : totalSubmitDelay / submitted / 1_000)
                + " recvToCodecMaxUs=" + (submitted == 0 ? -1 : longestSubmitDelay / 1_000)
                + " receivedKbps=" + receivedBytes * 8 / windowMs
                + " queueDepth=" + queueDepth + " queueDepthMax=" + maxQueueDepth
                + " decoded=" + decoded
                + " codecToOutputAvgUs=" + (decoded == 0 ? -1 : totalDecodeDelay / decoded / 1_000)
                + " codecToOutputMaxUs=" + (decoded == 0 ? -1 : longestDecodeDelay / 1_000)
                + " surfaceSubmitted=" + surfaceSubmitted
                + " recvToSurfaceAvgUs=" + (surfaceSubmitted == 0 ? -1 : totalSurfaceDelay / surfaceSubmitted / 1_000)
                + " recvToSurfaceMaxUs=" + (surfaceSubmitted == 0 ? -1 : longestSurfaceDelay / 1_000);
        windowStart = now;
        clearWindow();
        return report;
    }

    private void clearWindow() {
        received = 0;
        receivedBytes = 0;
        submitted = 0;
        longestReceiveGap = 0;
        totalSubmitDelay = 0;
        longestSubmitDelay = 0;
        maxQueueDepth = 0;
        decoded = 0;
        totalDecodeDelay = 0;
        longestDecodeDelay = 0;
        surfaceSubmitted = 0;
        totalSurfaceDelay = 0;
        longestSurfaceDelay = 0;
    }

    private static void log(String report) {
        if (report != null) Log.i(TAG, report);
    }
}
