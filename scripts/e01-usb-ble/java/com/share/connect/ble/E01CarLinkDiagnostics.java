package com.share.connect.ble;

public final class E01CarLinkDiagnostics {
    private static Attempt latest;
    private static Attempt lastCompleted;

    private static final class Attempt {
        final long startedAt = System.nanoTime();
        Boolean needsHotspot;
        boolean ended;
        boolean hotspotFailed;
        boolean alreadyForeground;
        boolean firstFrameCached;
        long hotspotAt;
        long phoneAt;
        long launchAt;
        long foregroundAt;
        long requestedAt;
        long firstFrameAt;
        int requestedWidth;
        int requestedHeight;
        int sourceWidth;
        int sourceHeight;
    }

    private E01CarLinkDiagnostics() {}

    private static Attempt current() {
        return latest != null && !latest.ended ? latest : null;
    }

    private static Attempt startIfNeeded() {
        if (current() == null) {
            if (latest != null && latest.firstFrameAt != 0) lastCompleted = latest;
            latest = new Attempt();
        }
        return latest;
    }

    static synchronized void prepare(boolean needsHotspot) {
        Attempt attempt = startIfNeeded();
        if (attempt.phoneAt == 0) attempt.needsHotspot = needsHotspot;
    }

    static synchronized void waitForHotspot() {
        Attempt attempt = current();
        if (attempt != null && attempt.phoneAt == 0) attempt.hotspotAt = 0;
    }

    static synchronized void hotspotReady() {
        Attempt attempt = current();
        if (attempt != null && attempt.hotspotAt == 0) attempt.hotspotAt = System.nanoTime();
    }

    static synchronized void hotspotFailed() {
        Attempt attempt = current();
        if (attempt != null) {
            attempt.hotspotFailed = true;
            attempt.ended = true;
        }
    }

    public static synchronized void phoneConnection(boolean connected) {
        if (connected) {
            Attempt attempt = startIfNeeded();
            if (attempt.phoneAt == 0) attempt.phoneAt = System.nanoTime();
        } else if (current() != null && latest.phoneAt != 0) {
            latest.ended = true;
        }
    }

    public static synchronized void stopped() {
        if (latest != null) latest.ended = true;
    }

    public static synchronized void autoLaunchRequested() {
        Attempt attempt = current();
        if (attempt != null && attempt.launchAt == 0) attempt.launchAt = System.nanoTime();
    }

    public static synchronized void projectionFocused() {
        Attempt attempt = current();
        if (attempt != null && attempt.launchAt != 0 && attempt.foregroundAt == 0) {
            attempt.foregroundAt = System.nanoTime();
        }
    }

    public static synchronized void alreadyForeground() {
        Attempt attempt = current();
        if (attempt != null && attempt.launchAt == 0) attempt.alreadyForeground = true;
    }

    static synchronized void wfdRequested(int width, int height) {
        Attempt attempt = startIfNeeded();
        if (attempt.firstFrameAt != 0) return;
        attempt.requestedAt = System.nanoTime();
        attempt.requestedWidth = width;
        attempt.requestedHeight = height;
        attempt.sourceWidth = 0;
        attempt.sourceHeight = 0;
    }

    static synchronized void wfdSource(int width, int height) {
        Attempt attempt = current();
        if (attempt != null && attempt.requestedAt != 0 && attempt.firstFrameAt == 0) {
            attempt.sourceWidth = width;
            attempt.sourceHeight = height;
        }
    }

    static synchronized void frameSubmitted(long receivedAt, long surfaceAt, boolean cached) {
        Attempt attempt = current();
        if (attempt != null && attempt.firstFrameAt == 0 && attempt.requestedAt != 0
                && receivedAt >= attempt.requestedAt && surfaceAt >= receivedAt) {
            attempt.firstFrameAt = surfaceAt;
            attempt.firstFrameCached = cached;
        }
    }

    static synchronized String summary() {
        Attempt attempt = latest;
        if (attempt == null) return "CarLink 连接诊断\n暂无连接记录";
        String summary = describe(attempt);
        if (attempt.firstFrameAt == 0 && lastCompleted != null) summary += "\n\n" + describe(lastCompleted);
        return summary;
    }

    private static String describe(Attempt attempt) {
        StringBuilder text = new StringBuilder(attempt.ended
                ? "CarLink 连接诊断 · 上次连接" : "CarLink 连接诊断 · 本次连接");
        text.append("\n请求分辨率 ").append(size(attempt.requestedWidth, attempt.requestedHeight))
                .append("   回传分辨率 ").append(size(attempt.sourceWidth, attempt.sourceHeight));
        long start = attempt.startedAt;
        String hotspot = attempt.needsHotspot == null ? "未采集"
                : !attempt.needsHotspot ? "当前模式无需车载热点" : attempt.ended ? "未确认" : "等待确认";
        if (attempt.hotspotFailed) {
            text.append("\n热点就绪 准备失败（自动重试已用完）");
        } else {
            appendTime(text, "热点就绪", attempt.hotspotAt, start, 0, "", hotspot);
        }
        appendTime(text, "手机已连接", attempt.phoneAt, start, attempt.hotspotAt, "热点就绪",
                attempt.ended ? "未连上" : "等待手机");
        String launch = attempt.alreadyForeground ? "投屏已在前台"
                : attempt.launchAt == 0 ? "未触发" : attempt.ended ? "已请求，未获得焦点" : "已请求，等待投屏获得焦点";
        appendTime(text, "自动拉起", attempt.foregroundAt, start, attempt.phoneAt, "连上手机", launch);
        String firstFrame = attempt.firstFrameCached ? "首帧送显（缓存画面）" : "首帧送显";
        appendTime(text, firstFrame, attempt.firstFrameAt, start, attempt.foregroundAt, "自动拉起",
                attempt.ended ? "未送显" : "等待首帧");
        if (attempt.hotspotAt != 0 && attempt.firstFrameAt >= attempt.hotspotAt) {
            text.append("\n热点就绪至首帧送显 ").append(ms(attempt.firstFrameAt - attempt.hotspotAt)).append(" ms");
        }
        return text.toString();
    }

    private static String size(int width, int height) {
        return width > 0 && height > 0 ? width + "×" + height : "待协商";
    }

    private static long ms(long nanos) {
        return nanos / 1_000_000L;
    }

    private static void appendTime(StringBuilder text, String label, long time, long start,
                                   long previous, String previousLabel, String waiting) {
        text.append('\n').append(label).append(' ');
        if (time == 0) {
            text.append(waiting);
            return;
        }
        text.append('+').append(ms(time - start)).append(" ms");
        if (previous != 0 && time >= previous) {
            text.append("（距").append(previousLabel).append(' ').append(ms(time - previous)).append(" ms）");
        }
    }
}
