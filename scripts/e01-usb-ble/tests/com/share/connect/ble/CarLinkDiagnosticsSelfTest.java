package com.share.connect.ble;

public final class CarLinkDiagnosticsSelfTest {
    public static void main(String[] args) {
        includes("暂无连接记录");
        E01CarLinkDiagnostics.prepare(true);
        includes("热点就绪 等待确认");
        E01CarLinkDiagnostics.hotspotFailed();
        includes("热点就绪 准备失败（自动重试已用完）");
        E01CarLinkDiagnostics.prepare(true);
        includes("热点就绪 等待确认");
        if (E01CarLinkDiagnostics.summary().contains("自动重试已用完")) {
            throw new AssertionError("manual retry reused the failed attempt");
        }
        E01CarLinkDiagnostics.hotspotReady();
        E01CarLinkDiagnostics.waitForHotspot();
        includes("热点就绪 等待确认");
        E01CarLinkDiagnostics.hotspotReady();
        E01CarLinkDiagnostics.wfdRequested(1920, 720);
        E01CarLinkDiagnostics.wfdSource(720, 1280);
        E01CarLinkDiagnostics.phoneConnection(false);
        E01CarLinkDiagnostics.phoneConnection(true);
        E01CarLinkDiagnostics.autoLaunchRequested();
        includes("自动拉起 已请求");
        E01CarLinkDiagnostics.projectionFocused();
        includes("自动拉起 +");
        includes("手机已连接 +");
        includes("请求分辨率 1920×720   回传分辨率 720×1280");

        E01CarLinkDiagnostics.frameSubmitted(1, System.nanoTime(), false);
        includes("首帧送显 等待");
        long firstArrival = System.nanoTime();
        E01CarLinkDiagnostics.frameSubmitted(firstArrival, firstArrival, false);
        includes("首帧送显 +");
        includes("热点就绪至首帧送显 ");
        E01CarLinkDiagnostics.phoneConnection(false);
        includes("上次连接");
        includes("回传分辨率 720×1280");

        E01CarLinkDiagnostics.prepare(true);
        E01CarLinkDiagnostics.hotspotReady();
        includes("本次连接");
        includes("上次连接");
        E01CarLinkDiagnostics.wfdRequested(1920, 720);
        E01CarLinkDiagnostics.wfdSource(1920, 720);
        E01CarLinkDiagnostics.phoneConnection(true);
        E01CarLinkDiagnostics.alreadyForeground();
        E01CarLinkDiagnostics.frameSubmitted(firstArrival, System.nanoTime(), true);
        includes("自动拉起 投屏已在前台");
        includes("首帧送显 等待");
        includes("回传分辨率 1920×720");
        E01CarLinkDiagnostics.stopped();
        E01CarLinkDiagnostics.prepare(false);
        includes("热点就绪 当前模式无需车载热点");
        includes("请求分辨率 待协商   回传分辨率 待协商");
        System.out.println("CarLink connection diagnostics self-test passed");
    }

    private static void includes(String fragment) {
        String summary = E01CarLinkDiagnostics.summary();
        if (!summary.contains(fragment)) throw new AssertionError("Expected " + fragment + "\n" + summary);
    }
}
