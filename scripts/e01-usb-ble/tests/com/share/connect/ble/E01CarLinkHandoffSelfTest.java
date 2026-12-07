package com.share.connect.ble;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.media.AudioManager;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;

import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/** Runs on Android with app_process and exercises CarLink resource teardown. */
public final class E01CarLinkHandoffSelfTest {
    private static final class BreakLoop extends RuntimeException { }

    public static void main(String[] args) throws Exception {
        File files = new File(args[0]);
        Looper.prepareMainLooper();
        Handler main = new Handler(Looper.getMainLooper());
        AtomicBoolean bootEnabled = new AtomicBoolean();
        SharedPreferences.Editor editor = (SharedPreferences.Editor) Proxy.newProxyInstance(
                SharedPreferences.Editor.class.getClassLoader(), new Class<?>[]{SharedPreferences.Editor.class},
                (proxy, method, arguments) -> {
                    if (method.getName().equals("apply")) return null;
                    check(method.getName().equals("putBoolean"), "unexpected preference write");
                    if ("enabled".equals(arguments[0])) bootEnabled.set((Boolean) arguments[1]);
                    return proxy;
                });
        SharedPreferences hotspotMode = (SharedPreferences) Proxy.newProxyInstance(
                SharedPreferences.class.getClassLoader(), new Class<?>[]{SharedPreferences.class},
                (proxy, method, arguments) -> {
                    switch (method.getName()) {
                        case "getString": return "transport".equals(arguments[0]) ? "p2p" : arguments[1];
                        case "getBoolean": return "enabled".equals(arguments[0]) ? bootEnabled.get() : arguments[1];
                        case "contains": return "enabled".equals(arguments[0]);
                        case "edit": return editor;
                        default: throw new AssertionError(method.getName());
                    }
                });
        Context context = new ContextWrapper(null) {
            @Override public Context getApplicationContext() { return this; }
            @Override public File getFilesDir() { return files; }
            @Override public Object getSystemService(String name) { return null; }
            @Override public Intent registerReceiver(BroadcastReceiver receiver, IntentFilter filter) { return null; }
            @Override public String getPackageName() { return "com.miauto.e01.test"; }
            @Override public SharedPreferences getSharedPreferences(String name, int mode) { return hotspotMode; }
        };
        E01CarLinkHandoff.reserve(context);
        AtomicInteger discoveryCount = new AtomicInteger();
        Runnable discover = E01CarLinkHandoff.guardCarLinkWork(discoveryCount::incrementAndGet);
        E01CarLinkHandoff.P2pStart p2pStart = E01CarLinkHandoff.p2pStartPermission();
        discover.run();
        check(discoveryCount.get() == 1, "active CarLink can start P2P");
        check(p2pStart.allowed(), "current lease can create a group");
        CountDownLatch releaseUsb = new CountDownLatch(1);
        Thread scanner = new Thread(() -> {
            try {
                check(releaseUsb.await(5, TimeUnit.SECONDS), "test did not finish USB cleanup");
            } catch (InterruptedException interrupted) {
                throw new AssertionError(interrupted);
            }
        }, "test-usb-scan");
        E01CarLinkHandoff.startUsbScanner(scanner);
        check(E01CarLinkHandoff.beginStop(), "first stop starts cleanup");
        check(!E01CarLinkHandoff.beginStop(), "a retry does not start a second cleanup");
        discover.run();
        check(discoveryCount.get() == 1 && !p2pStart.allowed(), "closing CarLink cannot start P2P again");

        E01UsbBle radio = E01UsbBle.radio(context);
        Field idle = E01UsbBle.class.getDeclaredField("bleIdle");
        idle.setAccessible(true);
        HandlerThread thread = new HandlerThread("test-deinit");
        thread.start();
        Handler worker = new Handler(thread.getLooper());
        try {
            Runnable audio = E01CarLinkHandoff.trackAudioRelease(() -> { });
            Runnable p2p = E01CarLinkHandoff.trackP2pReset(() -> { }, null, null);
            check(E01CarLinkHandoff.postDeInit(worker, () -> worker.post(() ->
                    check(E01CarLinkHandoff.awaitUsbScanners(), "the SDK waits for the in-flight USB scan"))),
                    "deInit posted to SDK worker");
            E01CarLinkHandoff.stopped(context);
            pump(main);
            check(E01CarLinkHandoff.isStopping(), "manager returning is not a release acknowledgment");
            audio.run();
            p2p.run();
            pump(main);
            check(E01CarLinkHandoff.isStopping(), "the SDK/USB worker is still closing");
            idle.setBoolean(radio, false);
            releaseUsb.countDown();
            pump(main);
            check(E01CarLinkHandoff.isStopping(), "BLE is still active");
            idle.setBoolean(radio, true);
            E01CarLinkHandoff.radioChanged();
            pump(main);
            check(!E01CarLinkHandoff.isStopping(), "every completed cleanup lets CarLink restart");
        } finally {
            releaseUsb.countDown();
            scanner.join(2000);
            thread.quitSafely();
            thread.join(2000);
        }

        E01CarLinkHandoff.reserve(context);
        discover.run();
        check(discoveryCount.get() == 1 && !p2pStart.allowed(), "late P2P work cannot use a new CarLink session");
        check(E01CarLinkHandoff.beginStop(), "second CarLink session can stop");
        AtomicBoolean audioCanClose = new AtomicBoolean();
        AtomicInteger focusAttempts = new AtomicInteger();
        Object originalFocus = new Object();
        E01CarLinkHandoff.abandonFocus(originalFocus, () -> {
            focusAttempts.incrementAndGet();
            return audioCanClose.get() ? AudioManager.AUDIOFOCUS_REQUEST_GRANTED
                    : AudioManager.AUDIOFOCUS_REQUEST_FAILED;
        });
        E01CarLinkHandoff.stopped(context);
        pump(main);
        check(E01CarLinkHandoff.isStopping(), "audio focus refusal keeps CarLink stopping");
        Field activeLease = E01CarLinkHandoff.class.getDeclaredField("owner");
        activeLease.setAccessible(true);
        Object lease = activeLease.get(null);
        Field deadline = lease.getClass().getDeclaredField("deadline");
        deadline.setAccessible(true);
        deadline.setLong(lease, 0L);
        pump(main, 450L);
        check(E01CarLinkHandoff.isStopping(), "release deadline expired");
        audioCanClose.set(true);
        AtomicInteger starts = new AtomicInteger();
        check(!E01CarLinkHandoff.beginStart(context, starts::incrementAndGet), "wait for old ownership");
        pump(main);
        check(focusAttempts.get() > 1 && !E01CarLinkHandoff.isStopping(), "connect retries expired teardown");
        check(starts.get() == 1, "only one start after the old lease releases");
        System.out.println("PASS CarLink releases resources and reconnects after an expired release deadline");
    }

    private static void pump(Handler main) {
        pump(main, 120);
    }

    private static void pump(Handler main, long millis) {
        main.postDelayed(() -> { throw new BreakLoop(); }, millis);
        try { Looper.loop(); } catch (BreakLoop finished) { }
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
