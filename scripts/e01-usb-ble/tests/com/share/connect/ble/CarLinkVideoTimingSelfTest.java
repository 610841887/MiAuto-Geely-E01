package com.share.connect.ble;

public final class CarLinkVideoTimingSelfTest {
    private static final long MS = 1_000_000L;

    public static void main(String[] args) {
        E01CarLinkVideoTiming timing = new E01CarLinkVideoTiming();
        Object decoder = new Object();
        Object nextDecoder = new Object();
        equal(null, timing.recordReceived(10 * MS, 10_000, 0, false));
        int first = timing.recordQueued(decoder, 10, 10 * MS, 10 * MS, false);
        number(first, timing.recordOutput(decoder, 10, 11 * MS));
        equal(null, timing.recordSurface(decoder, first, 12 * MS, false));
        equal(null, timing.recordSubmitted(10 * MS, 12 * MS));
        equal(null, timing.recordReceived(640 * MS, 15_000, 4, false));
        int second = timing.recordQueued(decoder, 20, 640 * MS, 1_009 * MS, false);
        equal("windowMs=1000 received=2 submitted=2 receiveGapMaxMs=630"
                        + " recvToCodecAvgUs=186000 recvToCodecMaxUs=370000 receivedKbps=200"
                        + " queueDepth=4 queueDepthMax=4 decoded=1 codecToOutputAvgUs=1000 codecToOutputMaxUs=1000"
                        + " surfaceSubmitted=1 recvToSurfaceAvgUs=2000 recvToSurfaceMaxUs=2000",
                timing.recordSubmitted(640 * MS, 1010 * MS));

        number(second, timing.recordOutput(decoder, 20, 1025 * MS));
        equal(null, timing.recordSurface(decoder, second, 0, false));
        number(-1, timing.recordOutput(decoder, 20, 1030 * MS));
        equal("windowMs=1000 received=1 submitted=0 receiveGapMaxMs=1370"
                        + " recvToCodecAvgUs=-1 recvToCodecMaxUs=-1 receivedKbps=8"
                        + " queueDepth=1 queueDepthMax=1 decoded=1 codecToOutputAvgUs=16000 codecToOutputMaxUs=16000"
                        + " surfaceSubmitted=0 recvToSurfaceAvgUs=-1 recvToSurfaceMaxUs=-1",
                timing.recordReceived(2010 * MS, 1_000, 1, false));
        equal(null, timing.recordReceived(2050 * MS, 500_000, 47, false));
        timing.recordQueued(decoder, 30, 2050 * MS, 2051 * MS, false);
        timing.reset();
        equal(null, timing.recordSubmitted(2010 * MS, 2080 * MS));
        equal(null, timing.recordReceived(3010 * MS, 20_000, 6, false));
        equal(null, timing.recordSubmitted(2010 * MS, 3020 * MS));
        timing.recordQueued(nextDecoder, 40, 2010 * MS, 3011 * MS, false);
        int next = timing.recordQueued(nextDecoder, 30, 3010 * MS, 3013 * MS, false);
        int failed = timing.recordQueued(nextDecoder, 50, 3010 * MS, 3014 * MS, false);
        timing.discardQueued(failed, nextDecoder, 3014 * MS);
        equal(null, timing.recordSubmitted(3010 * MS, 3014 * MS));
        number(-1, timing.recordOutput(decoder, 30, 3015 * MS));
        number(-1, timing.recordOutput(nextDecoder, 40, 3016 * MS));
        number(-1, timing.recordOutput(nextDecoder, 50, 3017 * MS));
        number(next, timing.recordOutput(nextDecoder, 30, 3033 * MS));
        equal(null, timing.recordSurface(decoder, next, 3035 * MS, false));
        equal(null, timing.recordSurface(nextDecoder, next, 3036 * MS, false));
        equal(null, timing.recordSurface(nextDecoder, next, 3037 * MS, false));
        equal("windowMs=1000 received=2 submitted=1 receiveGapMaxMs=1000"
                        + " recvToCodecAvgUs=4000 recvToCodecMaxUs=4000 receivedKbps=240"
                        + " queueDepth=2 queueDepthMax=6 decoded=1 codecToOutputAvgUs=20000 codecToOutputMaxUs=20000"
                        + " surfaceSubmitted=1 recvToSurfaceAvgUs=26000 recvToSurfaceMaxUs=26000",
                timing.recordReceived(4010 * MS, 10_000, 2, false));
        equal("windowMs=1000 received=1 submitted=0 receiveGapMaxMs=1000"
                        + " recvToCodecAvgUs=-1 recvToCodecMaxUs=-1 receivedKbps=8"
                        + " queueDepth=0 queueDepthMax=0 decoded=0 codecToOutputAvgUs=-1 codecToOutputMaxUs=-1"
                        + " surfaceSubmitted=0 recvToSurfaceAvgUs=-1 recvToSurfaceMaxUs=-1",
                timing.recordReceived(5010 * MS, 1_000, 0, false));

        timing.reset();
        E01CarLinkDiagnostics.wfdRequested(1920, 720);
        long arrival = System.nanoTime();
        int reference = timing.recordQueued(decoder, 60, arrival, arrival, true);
        number(reference, timing.recordOutput(decoder, 60, arrival + MS));
        equal(null, timing.recordSurface(decoder, reference, 0, false));
        if (!E01CarLinkDiagnostics.summary().contains("首帧送显 等待首帧")) {
            throw new AssertionError("reference-only decode counted as the first picture");
        }
        int cached = timing.recordQueued(decoder, 70, arrival, arrival + MS, true);
        number(cached, timing.recordOutput(decoder, 70, arrival + 2 * MS));
        equal(null, timing.recordSurface(decoder, cached, arrival + 3 * MS, false));
        if (!E01CarLinkDiagnostics.summary().contains("首帧送显（缓存画面） +")) {
            throw new AssertionError("the first submitted replay picture was not recorded");
        }
        equal(null, timing.recordReceived(arrival + 10 * MS, 1_000, 0, false));
        equal("windowMs=1000 received=2 submitted=0 receiveGapMaxMs=1000"
                        + " recvToCodecAvgUs=-1 recvToCodecMaxUs=-1 receivedKbps=16"
                        + " queueDepth=0 queueDepthMax=0 decoded=0 codecToOutputAvgUs=-1 codecToOutputMaxUs=-1"
                        + " surfaceSubmitted=0 recvToSurfaceAvgUs=-1 recvToSurfaceMaxUs=-1",
                timing.recordReceived(arrival + 1010 * MS, 1_000, 0, false));

        verifyInputStall();
        System.out.println("PASS CarLink video timing and stall recovery");
    }

    private static void verifyInputStall() {
        E01CarLinkVideoTiming timing = new E01CarLinkVideoTiming();
        stall(false, timing, 100);
        receiveRun(timing, 100, 100);
        stall(false, timing, 3500);
        receiveRun(timing, 4000, 6500);
        stall(false, timing, 6500);
        timing.recordSubmitted(6500 * MS, 6500 * MS);
        receiveRun(timing, 7000, 9000);
        stall(false, timing, 9000);
        receiveRun(timing, 9500, 9500);
        stall(true, timing, 9500);

        timing.reset();
        receiveRun(timing, 12000, 30000);
        stall(false, timing, 30000);
        timing.recordSubmitted(30000 * MS, 30000 * MS);
        receiveRun(timing, 30500, 33000);
        stall(true, timing, 33000);

        timing.reset();
        timing.onNewStream();
        receiveRun(timing, 34000, 38000);
        stall(false, timing, 38000);
        receiveRun(timing, 38500, 53000);
        stall(true, timing, 53000);
    }

    private static void receiveRun(E01CarLinkVideoTiming timing, long from, long through) {
        for (long now = from; now <= through; now += 500) timing.recordReceived(now * MS, 1000, 0, false);
    }

    private static void stall(boolean expected, E01CarLinkVideoTiming timing, long now) {
        if (timing.claimInputStall(now * MS) != expected) throw new AssertionError("stall at " + now);
    }

    private static void equal(String expected, String actual) {
        if (expected == null ? actual != null : !expected.equals(actual)) {
            throw new AssertionError("Expected " + expected + ", got " + actual);
        }
    }

    private static void number(int expected, int actual) {
        if (expected != actual) throw new AssertionError("Expected slot " + expected + ", got " + actual);
    }
}
