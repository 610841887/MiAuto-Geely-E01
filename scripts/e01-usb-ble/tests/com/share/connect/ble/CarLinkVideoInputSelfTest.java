package com.share.connect.ble;

import java.nio.ByteBuffer;

public final class CarLinkVideoInputSelfTest {
    private static final byte[] AVC_SPS_0 = {0, 0, 1, 0x67, 0x64, 0, 0x28, (byte) 0x80};
    private static final byte[] AVC_PPS_0 = {0, 0, 1, 0x68, (byte) 0xc0};
    private static final byte[] AVC_SPS_1 = {0, 0, 1, 0x67, 0x64, 0, 0x28, 0x40};
    private static final byte[] AVC_PPS_1 = {0, 0, 1, 0x68, 0x48};
    private static final byte[] AVC_IDR_0 = {0, 0, 1, 0x65, (byte) 0xb8};
    private static final byte[] AVC_P = {0, 0, 1, 0x41, (byte) 0x9a};
    private static final byte[] AVC_NON_REFERENCE = {0, 0, 1, 0x01, (byte) 0x9a};

    public static void main(String[] args) {
        int standard = E01CarLinkVideoInput.preferredDecoderCapacity(1280, 720);
        int high = E01CarLinkVideoInput.preferredDecoderCapacity(1920, 1080);
        check(high > standard, "the decoder input request grows with the negotiated resolution");
        check(E01CarLinkVideoInput.preferredDecoderCapacity(3840, 2160) == 2 * 1024 * 1024,
                "the input request stays bounded");

        ByteBuffer encoded = ByteBuffer.allocate(900 * 1024);
        ByteBuffer small = ByteBuffer.allocate(512 * 1024);
        small.position(11);
        check(E01CarLinkVideoInput.copyToDecoder(encoded, small) == -1, "reject an oversized frame");
        check(small.position() == 11 && encoded.position() == 0, "keep both buffers intact on rejection");
        ByteBuffer large = ByteBuffer.allocate(high);
        check(E01CarLinkVideoInput.copyToDecoder(encoded, large) == encoded.limit(), "submit a fitting frame whole");
        check(encoded.position() == encoded.limit() && large.position() == encoded.limit(), "copy every frame byte");

        E01CarLinkVideoInput input = new E01CarLinkVideoInput();
        input.beginStream("video/hevc");
        ByteBuffer key = ByteBuffer.wrap(new byte[] {
                0, 0, 1, 70, 1, 0x50,
                0, 0, 1, 64, 1, 0x18,
                0, 0, 1, 66, 1, 0x11,
                1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, (byte) 0x80,
                0, 0, 1, 68, 1, (byte) 0xc0,
                0, 0, 1, 38, 1, (byte) 0xa0,
        });
        check(input.prepare(key, 0, 1) == key && input.isKeyFrame(), "HEVC supports an AUD and three-byte start codes");
        input.requireKeyFrame();
        ByteBuffer idr = ByteBuffer.wrap(new byte[] {0, 0, 1, 38, 1, (byte) 0xa0});
        ByteBuffer recovered = input.prepare(idr, 1, 2);
        check(recovered != null && recovered.remaining() == key.remaining() - 6, "restore VPS, SPS and PPS");
        input.beginStream("video/hevc");
        check(input.prepare(idr, 2, 3) == null, "new sessions discard the previous codec headers");

        input.beginStream("video/avc");
        long receivedAt = System.nanoTime() - 100_000_000L;
        input.setPaused(true);
        input.prepare(join(AVC_SPS_0, AVC_PPS_0), 0, receivedAt + 4);
        input.prepare(join(AVC_SPS_1, AVC_PPS_1), 1, receivedAt + 5);
        input.setPaused(false);
        ByteBuffer expected = join(AVC_SPS_0, AVC_PPS_0, AVC_IDR_0);
        check(expected.equals(input.prepare(join(AVC_IDR_0), 2, receivedAt + 6)),
                "an AVC keyframe must reuse the parameter sets it references");

        input.setPaused(true);
        input.prepare(join(AVC_P), 3, receivedAt + 7);
        input.prepare(join(AVC_SPS_1, AVC_PPS_1), 4, receivedAt + 8);
        input.setPaused(false);
        check(input.pollReplay().keyFrame && input.replayKind() == 2, "reference frames decode off screen");
        E01CarLinkVideoInput.ReplayFrame picture = input.pollReplay();
        check(picture.presentationTimeUs == 3 && picture.receivedAtNanos == receivedAt + 7 && input.replayKind() == 1,
                "the last picture is shown even if the cache ends in a configuration packet");
        check(input.pollReplay() != null && input.pollReplay() == null, "queued configuration is preserved");
        check(input.prepare(join(AVC_P), 5, receivedAt + 9) != null, "live P-frames continue from the cached GOP");

        input.setPaused(true);
        for (int i = 0; i < 200; i++) input.prepare(join(AVC_P), i + 6, receivedAt + i + 10);
        input.setPaused(false);
        int replayed = 0;
        while (input.pollReplay() != null) replayed++;
        check(replayed > 0 && replayed < 200, "replay remains bounded with very long GOPs");
        check(input.prepare(join(AVC_P), 450, receivedAt + 210) == null, "an incomplete GOP waits for a new keyframe");
        check(input.prepare(join(AVC_IDR_0), 451, receivedAt + 211) != null, "a fresh keyframe closes the gap");
        input.prepare(join(AVC_NON_REFERENCE), 452, receivedAt + 212);
        check(input.isDisposable(), "an AVC picture without references or metadata can be skipped");
        input.prepare(join(AVC_SPS_1, AVC_PPS_1, AVC_NON_REFERENCE), 453, receivedAt + 213);
        check(!input.isDisposable(), "a picture carrying new parameter sets must be kept");
        input.prepare(join(AVC_P), 454, receivedAt + 214);
        check(!input.isDisposable(), "a reference picture must be kept");

        verifyExpiredReplay(1);
        verifyExpiredReplay(181);
        System.out.println("CarLink input passed buffer, parameter set, and bounded replay checks.");
    }

    private static void verifyExpiredReplay(int deltas) {
        E01CarLinkVideoInput input = new E01CarLinkVideoInput();
        input.beginStream("video/avc");
        long old = System.nanoTime() - 60_000_000_000L;
        input.prepare(join(AVC_SPS_0, AVC_PPS_0, AVC_IDR_0), 0, old);
        for (int i = 1; i <= deltas; i++) input.prepare(join(AVC_P), i, old + i * 33_333_333L);
        input.setPaused(true);
        input.setPaused(false);
        check(input.pollReplay() == null, "resume must skip an expired cache");
        check(input.prepare(join(AVC_P), deltas + 1, System.nanoTime()) == null,
                "live playback still waits for a complete keyframe");
        check(input.prepare(join(AVC_IDR_0), deltas + 2, System.nanoTime()) != null && input.isKeyFrame(),
                "live playback resumes from a fresh keyframe");
    }

    private static ByteBuffer join(byte[]... frames) {
        int size = 0;
        for (byte[] frame : frames) size += frame.length;
        ByteBuffer sink = ByteBuffer.allocate(size);
        for (byte[] frame : frames) sink.put(frame);
        sink.flip();
        return sink;
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
