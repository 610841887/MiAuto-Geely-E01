package com.share.connect.ble;

import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.ArrayList;

/** Prepares Annex B access units under the SDK video queue's lock. */
public final class E01CarLinkVideoInput {
    private static final int MAX_ACCESS_UNIT_BYTES = 2 * 1024 * 1024;
    private static final int MAX_REPLAY_BYTES = 6 * 1024 * 1024;
    private static final int MAX_REPLAY_FRAMES = 180;
    private static final long MAX_REPLAY_AGE_NANOS = 1_000_000_000L;

    private final E01CarLinkParameterSets parameterSets = new E01CarLinkParameterSets();
    private final ArrayList<ReplayFrame> recent = new ArrayList<>();
    private final ArrayDeque<ReplayFrame> replay = new ArrayDeque<>();
    private int recentBytes;
    private int latestPicture = -1;
    private int skipReplayFrames;
    private long accessUnit;
    private boolean recentComplete;
    private boolean supported;
    private boolean hevc;
    private boolean needsKeyFrame;
    private boolean keyFrame;
    private boolean disposable;
    private boolean paused;
    private boolean replacedReplay;

    public void beginStream(String mime) {
        hevc = "video/hevc".equals(mime);
        supported = hevc || "video/avc".equals(mime);
        parameterSets.clear();
        recent.clear();
        recentBytes = 0;
        latestPicture = -1;
        recentComplete = false;
        clearPlayback();
    }

    public void requireKeyFrame() {
        needsKeyFrame = true;
        keyFrame = false;
    }

    public void clearPlayback() {
        requireKeyFrame();
        replay.clear();
        skipReplayFrames = 0;
    }

    public void setPaused(boolean paused) {
        if (this.paused == paused) return;
        this.paused = paused;
        clearPlayback();
        if (paused || latestPicture < 0) return;
        long age = System.nanoTime() - recent.get(latestPicture).receivedAtNanos;
        if (age < 0 || age > MAX_REPLAY_AGE_NANOS) return;
        replay.addAll(recent);
        skipReplayFrames = latestPicture;
        needsKeyFrame = !recentComplete;
    }

    public ReplayFrame pollReplay() {
        return replay.pollFirst();
    }

    public int replayKind() {
        if (skipReplayFrames == 0) return 1;
        skipReplayFrames--;
        return 2;
    }

    public boolean isKeyFrame() {
        return keyFrame;
    }

    public boolean isDisposable() {
        return disposable;
    }

    public boolean replacedReplay() {
        return replacedReplay;
    }

    public ByteBuffer prepare(ByteBuffer frame, long presentationTimeUs, long receivedAtNanos) {
        keyFrame = false;
        disposable = false;
        replacedReplay = false;
        if (!supported || !frame.hasRemaining()) return null;
        if (frame.remaining() > MAX_ACCESS_UNIT_BYTES) {
            recentComplete = false;
            requireKeyFrame();
            return null;
        }

        long unit = ++accessUnit;
        boolean picture = false;
        boolean hasAvcMetadata = false;
        int insertAt = frame.position();
        int start = findStartCode(frame, frame.position());
        while (start >= 0) {
            int nal = start + (frame.get(start + 2) == 1 ? 3 : 4);
            if (nal >= frame.limit()) break;
            int header = frame.get(nal) & 0xff;
            int type = hevc ? (header & 0x7e) >>> 1 : header & 0x1f;
            picture = hevc ? type < 32 : type >= 1 && type <= 5;
            if (picture) {
                keyFrame = hevc ? type >= 16 && type <= 21 : type == 5;
                disposable = !hevc && type == 1 && (header & 0x60) == 0 && !hasAvcMetadata;
                if (keyFrame) {
                    frame = parameterSets.completeKeyFrame(frame, nal, insertAt, hevc, unit, MAX_ACCESS_UNIT_BYTES);
                    if (frame == null) {
                        recentComplete = false;
                        requireKeyFrame();
                        return null;
                    }
                    if (!replay.isEmpty()) {
                        replay.clear();
                        skipReplayFrames = 0;
                        replacedReplay = true;
                    }
                    recent.clear();
                    recentBytes = 0;
                    latestPicture = -1;
                    recentComplete = true;
                    needsKeyFrame = false;
                }
                break;
            }

            int next = findStartCode(frame, nal + 1);
            int end = next < 0 ? frame.limit() : next;
            if (!hevc && type != 9) hasAvcMetadata = true;
            parameterSets.remember(frame, start, nal, end, hevc, type, unit);
            if (start == frame.position() && type == (hevc ? 35 : 9)) insertAt = end;
            start = next;
        }

        rememberForReplay(frame, presentationTimeUs, receivedAtNanos, picture);
        return paused || needsKeyFrame ? null : frame;
    }

    private void rememberForReplay(ByteBuffer frame, long presentationTimeUs, long receivedAtNanos, boolean picture) {
        if (!recentComplete) return;
        int size = frame.remaining();
        if (recent.size() >= MAX_REPLAY_FRAMES || recentBytes + size > MAX_REPLAY_BYTES) {
            // shortcut: retain the last decodable picture when a GOP exceeds the cache, until the next keyframe.
            recentComplete = false;
            return;
        }
        byte[] bytes = new byte[size];
        frame.duplicate().get(bytes);
        if (picture) latestPicture = recent.size();
        recent.add(new ReplayFrame(bytes, presentationTimeUs, receivedAtNanos, keyFrame));
        recentBytes += size;
    }

    private static int findStartCode(ByteBuffer frame, int from) {
        for (int i = from, limit = frame.limit(); i + 2 < limit; i++) {
            if (frame.get(i) != 0 || frame.get(i + 1) != 0) continue;
            byte marker = frame.get(i + 2);
            if (marker == 1 || (marker == 0 && i + 3 < limit && frame.get(i + 3) == 1)) return i;
        }
        return -1;
    }

    public static final class ReplayFrame {
        private final byte[] bytes;
        public final long presentationTimeUs;
        public final long receivedAtNanos;
        public final boolean keyFrame;

        ReplayFrame(byte[] bytes, long presentationTimeUs, long receivedAtNanos, boolean keyFrame) {
            this.bytes = bytes;
            this.presentationTimeUs = presentationTimeUs;
            this.receivedAtNanos = receivedAtNanos;
            this.keyFrame = keyFrame;
        }

        public ByteBuffer data() {
            return ByteBuffer.wrap(bytes).asReadOnlyBuffer();
        }
    }

    public static int preferredDecoderCapacity(int width, int height) {
        // AVC's 16x16 macroblocks, 4:2:0 at a minimum 2:1 compression ratio, plus headers.
        long blocks = ((width + 15L) / 16) * ((height + 15L) / 16);
        long bytes = blocks * 192 + E01CarLinkParameterSets.MAX_NAL_BYTES;
        return (int) Math.max(256 * 1024, Math.min(MAX_ACCESS_UNIT_BYTES, bytes));
    }

    public static int copyToDecoder(ByteBuffer frame, ByteBuffer target) {
        int bytes = frame.remaining();
        if (target == null || bytes > target.capacity()) return -1;
        target.clear();
        target.put(frame);
        return bytes;
    }
}
