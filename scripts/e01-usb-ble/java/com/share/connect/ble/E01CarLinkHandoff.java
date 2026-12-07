package com.share.connect.ble;

import android.content.Context;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.net.wifi.p2p.WifiP2pManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Tracks the CarLink SDK and resource callbacks through stop and restart. */
public final class E01CarLinkHandoff {
    static final long RELEASE_TIMEOUT_MS = 18_000;
    private static final int MAX_HOTSPOT_RETRIES = 6;
    private static final long HOTSPOT_RETRY_DELAY_MS = 1_000;
    private static final long HOTSPOT_FREQUENCY_TIMEOUT_MS = 3_000;
    private static final String TAG = "MiAuto/E01Handoff";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static Lease owner;
    private static volatile boolean stopping;
    private static boolean coordinated;

    private E01CarLinkHandoff() {}

    public interface Start {
        void start();
    }

    public interface Deinit {
        void deInit();
        boolean abandonAudioFocus();
    }

    public interface ReleaseStep {
        void e01RetryRelease(int step);
    }

    interface FocusRelease {
        int abandon();
    }

    private static final class Lease {
        final Context context;
        final Runnable check = () -> finish(this);
        final Runnable hotspotFrequencyTimeout = () -> hotspotFrequencyTimedOut(this);
        final List<Thread> usbScanners = new ArrayList<>();
        Thread microphone;
        final Map<Object, Runnable> retries = new LinkedHashMap<>();
        Start restart;
        Start start;
        E01CarLinkNetwork hotspotRequest;
        Runnable hotspotRetry;
        boolean bootWaiting;
        boolean hotspotRequired;
        Boolean prepared5Ghz;
        boolean hotspotFrequencyReady;
        boolean retryingHotspotFrequency;
        int hotspotRetries;
        int pending;
        boolean stopped;
        long deadline;
        final Map<WifiP2pManager.Channel, WifiP2pManager> p2pChannels = new LinkedHashMap<>();

        Lease(Context context, boolean bootWaiting) {
            this.context = context;
            this.bootWaiting = bootWaiting;
        }
    }

    public static synchronized void reserve(Context context) {
        coordinated = true;
        if (owner != null || !E01ProjectionBoot.allowsBackgroundStart(context)) return;
        Context app = context.getApplicationContext();
        owner = new Lease(app, E01ProjectionBoot.canStartWaitingCarLink(app));
    }

    public static synchronized boolean beginStart(Context context, Start start) {
        if (!E01ProjectionBoot.allowsBackgroundStart(context)) return false;
        if (stopping) {
            owner.restart = start;
            if (SystemClock.uptimeMillis() >= owner.deadline) retryRelease();
            return false;
        }
        reserve(context);
        Lease lease = owner;
        if (lease == null) return false;
        lease.start = start;
        if (!ensureHotspot(lease)) return false;
        lease.bootWaiting = false;
        return true;
    }

    public static synchronized boolean beginReconnect() {
        return owner != null && owner.start != null && ensureHotspot(owner);
    }

    private static boolean canContinue(Lease lease) {
        return owner == lease && !stopping && !E01ProjectionBoot.exiting()
                && (!lease.bootWaiting || E01ProjectionBoot.canStartWaitingCarLink(lease.context));
    }

    private static boolean ensureHotspot(Lease lease) {
        if (!canContinue(lease) || lease.hotspotRequest != null || lease.hotspotRetry != null) return false;
        Context context = lease.context;
        lease.hotspotRequired = E01ProjectionBoot.carLinkUsesHotspot(context);
        E01CarLinkDiagnostics.prepare(lease.hotspotRequired);
        if (!lease.hotspotRequired) {
            lease.prepared5Ghz = null;
            lease.hotspotFrequencyReady = false;
            clearHotspotFrequencyRetry(lease);
            return true;
        }
        boolean request5Ghz = E01ProjectionBoot.requests5Ghz(context);
        if (lease.prepared5Ghz != null && (lease.prepared5Ghz == request5Ghz || E01ProjectionBoot.carLinkConnected())
                && !E01WifiCompat.legacyApNeedsPreparation(context)) {
            if (lease.hotspotFrequencyReady) E01CarLinkDiagnostics.hotspotReady();
            return true;
        }
        lease.prepared5Ghz = null;
        lease.hotspotFrequencyReady = false;
        MAIN.removeCallbacks(lease.hotspotFrequencyTimeout);
        E01CarLinkDiagnostics.waitForHotspot();
        lease.hotspotRequest = new E01CarLinkNetwork(context, request5Ghz,
                (request, result) -> hotspotFinished(lease, request, request5Ghz, result));
        lease.pending++;
        lease.hotspotRequest.start();
        return false;
    }

    private static void hotspotFinished(Lease lease, E01CarLinkNetwork request, boolean request5Ghz, int result) {
        synchronized (E01CarLinkHandoff.class) {
            if (lease.hotspotRequest != request) return;
            boolean prepared = result != E01ProjectionBoot.NETWORK_UNAVAILABLE;
            Context context = lease.context;
            if (prepared && (!canContinue(lease) || E01ProjectionBoot.requests5Ghz(context) != request5Ghz
                    || E01WifiCompat.legacyApNeedsPreparation(context) || !request.accept())) return;
            lease.hotspotRequest = null;
            completed(lease);
            if (!canContinue(lease)) return;
            if (!prepared) {
                scheduleHotspotRetry(lease, result);
                return;
            }
            lease.prepared5Ghz = request5Ghz;
            lease.hotspotFrequencyReady = result == E01ProjectionBoot.NETWORK_READY;
            if (Build.VERSION.SDK_INT > 22) lease.hotspotRetries = 0;
            if (lease.hotspotFrequencyReady) {
                E01CarLinkDiagnostics.hotspotReady();
            } else if (lease.retryingHotspotFrequency) {
                MAIN.postDelayed(lease.hotspotFrequencyTimeout, HOTSPOT_FREQUENCY_TIMEOUT_MS);
            }
        }
        Log.i(TAG, result == E01ProjectionBoot.NETWORK_READY
                ? "CarLink hotspot ready" : "CarLink hotspot active, awaiting an SDK reply frequency");
        startAfterHotspot(lease);
    }

    static synchronized boolean acceptHotspotReply(Context context, int frequency) {
        Lease lease = owner;
        if (lease == null || lease.context != context.getApplicationContext() || !lease.hotspotRequired) {
            return frequency > 0;
        }
        if (!canContinue(lease) || lease.prepared5Ghz == null) return false;
        if (frequency > 0) {
            if (lease.hotspotRetry != null) {
                MAIN.removeCallbacks(lease.hotspotRetry);
                lease.hotspotRetry = null;
            }
            lease.hotspotFrequencyReady = true;
            lease.hotspotRetries = 0;
            clearHotspotFrequencyRetry(lease);
            E01CarLinkDiagnostics.hotspotReady();
        } else if (lease.hotspotRetry == null && !E01ProjectionBoot.carLinkConnected()) {
            lease.hotspotFrequencyReady = false;
            lease.retryingHotspotFrequency = true;
            E01CarLinkDiagnostics.waitForHotspot();
            scheduleHotspotRetry(lease, E01ProjectionBoot.NETWORK_NEEDS_FREQUENCY);
        }
        return frequency > 0;
    }

    private static synchronized void hotspotFrequencyTimedOut(Lease lease) {
        if (canContinue(lease) && lease.retryingHotspotFrequency && lease.prepared5Ghz != null
                && !lease.hotspotFrequencyReady && lease.hotspotRetry == null && !E01ProjectionBoot.carLinkConnected()) {
            scheduleHotspotRetry(lease, E01ProjectionBoot.NETWORK_NEEDS_FREQUENCY);
        }
    }

    private static void clearHotspotFrequencyRetry(Lease lease) {
        MAIN.removeCallbacks(lease.hotspotFrequencyTimeout);
        lease.retryingHotspotFrequency = false;
    }

    private static void scheduleHotspotRetry(Lease lease, int result) {
        MAIN.removeCallbacks(lease.hotspotFrequencyTimeout);
        if (lease.hotspotRetries == MAX_HOTSPOT_RETRIES) {
            lease.hotspotRetries = 0;
            lease.prepared5Ghz = null;
            clearHotspotFrequencyRetry(lease);
            E01CarLinkDiagnostics.hotspotFailed();
            Log.w(TAG, "CarLink hotspot still unavailable, select CarLink to retry (result=" + result + ")");
            return;
        }
        Log.i(TAG, "CarLink hotspot not ready, retry " + ++lease.hotspotRetries + " (result=" + result + ")");
        lease.hotspotRetry = new Runnable() {
            @Override public void run() {
                synchronized (E01CarLinkHandoff.class) {
                    if (lease.hotspotRetry != this) return;
                    lease.hotspotRetry = null;
                    lease.prepared5Ghz = null;
                }
                startAfterHotspot(lease);
            }
        };
        MAIN.postDelayed(lease.hotspotRetry, HOTSPOT_RETRY_DELAY_MS);
    }

    private static void startAfterHotspot(Lease lease) {
        Start start;
        synchronized (E01CarLinkHandoff.class) {
            if (!canContinue(lease)) return;
            start = lease.start;
        }
        try {
            start.start();
        } catch (RuntimeException | LinkageError failure) {
            Log.w(TAG, "Could not start CarLink after hotspot preparation", failure);
        }
    }

    static synchronized void selectCarLinkManually() {
        if (owner != null) owner.bootWaiting = false;
    }

    static synchronized void cancelBootWait() {
        Lease lease = owner;
        if (lease != null && lease.bootWaiting && beginStop()) stopped(lease.context);
    }

    public static boolean isStopping() {
        return stopping;
    }

    public static synchronized boolean acceptsCarLinkWork() {
        return owner != null && canContinue(owner)
                && (!owner.hotspotRequired || (owner.prepared5Ghz != null && owner.hotspotRetry == null));
    }

    public static synchronized boolean beginStop() {
        if (owner == null) return true;
        owner.restart = null;
        if (stopping) {
            retryRelease();
            return false;
        }
        stopping = true;
        E01CarLinkDiagnostics.stopped();
        clearHotspotFrequencyRetry(owner);
        if (owner.hotspotRetry != null) {
            MAIN.removeCallbacks(owner.hotspotRetry);
            owner.hotspotRetry = null;
        }
        if (owner.hotspotRequest != null) owner.hotspotRequest.cancel();
        owner.deadline = SystemClock.uptimeMillis() + RELEASE_TIMEOUT_MS;
        return true;
    }

    static synchronized void retryRelease() {
        if (!stopping) return;
        owner.deadline = SystemClock.uptimeMillis() + RELEASE_TIMEOUT_MS;
        if (owner.hotspotRequest != null) owner.hotspotRequest.cancel();
        checkSoon(owner, 0);
    }

    public static void deInit(Deinit adapter) {
        try {
            adapter.deInit();
        } catch (RuntimeException | LinkageError failure) {
            remember("SDK deInit", () -> deInit(adapter), failure);
        }
    }

    public static boolean abandonAdapterAudio(Deinit adapter) {
        try {
            return adapter.abandonAudioFocus();
        } catch (RuntimeException | LinkageError failure) {
            remember("SDK abandon focus", () -> abandonAdapterAudio(adapter), failure);
            return false;
        }
    }

    public static synchronized void stopped(Context context) {
        if (!stopping) return;
        Lease lease = owner;
        MAIN.post(() -> {
            synchronized (E01CarLinkHandoff.class) {
                if (lease != owner) return;
                E01UsbBle.radio(context).quiesceCarLink();
                lease.stopped = true;
                checkSoon(lease, 0);
            }
        });
    }

    public static boolean postDeInit(Handler worker, Runnable task) {
        Lease lease = beginWork();
        if (lease == null) return worker.post(task);
        // The SDK queues its final stop-advertising call on this same worker.
        if (worker.post(() -> {
            try {
                task.run();
                if (worker.post(() -> completed(lease))) return;
                remember(task, () -> postDeInit(worker, task), new IOException("SDK stop worker stopped"));
            } catch (RuntimeException | Error failure) {
                remember(task, () -> postDeInit(worker, task), failure);
            }
            completed(lease);
        })) return true;
        remember(task, () -> postDeInit(worker, task), new IOException("SDK stop worker rejected deInit"));
        completed(lease);
        return false;
    }

    public static synchronized void startUsbScanner(Thread scanner) {
        if (!acceptsCarLinkWork()) return;
        for (Iterator<Thread> it = owner.usbScanners.iterator(); it.hasNext(); ) {
            if (!it.next().isAlive()) it.remove();
        }
        scanner.start();
        owner.usbScanners.add(scanner);
    }

    public static boolean awaitUsbScanners() {
        List<Thread> scanners;
        synchronized (E01CarLinkHandoff.class) {
            if (!stopping) return false;
            scanners = new ArrayList<>(owner.usbScanners);
        }
        long deadline = SystemClock.uptimeMillis() + RELEASE_TIMEOUT_MS;
        try {
            for (Thread scanner : scanners) {
                scanner.join(Math.max(1, deadline - SystemClock.uptimeMillis()));
                if (scanner.isAlive()) return false;
            }
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            return false;
        }
        return true;
    }

    public static void closeScannedUsb(ReleaseStep device) {
        if (awaitUsbScanners()) device.e01RetryRelease(0);
        else remember("CarLink USB scan", () -> closeScannedUsb(device), new IOException("USB scan still running"));
    }

    public static synchronized Runnable guardCarLinkWork(Runnable work) {
        if (work == null) return null;
        Lease lease = owner;
        return () -> {
            synchronized (E01CarLinkHandoff.class) {
                if (owner != lease || !acceptsCarLinkWork()) return;
            }
            work.run();
        };
    }

    interface P2pStart {
        boolean allowed();
    }

    static synchronized P2pStart p2pStartPermission() {
        if (!coordinated) return () -> true;
        Lease lease = owner;
        return () -> {
            synchronized (E01CarLinkHandoff.class) {
                return lease == owner && acceptsCarLinkWork();
            }
        };
    }

    static synchronized void noteP2pChannel(WifiP2pManager manager, WifiP2pManager.Channel channel) {
        if (owner != null && manager != null && channel != null) {
            owner.p2pChannels.put(channel, manager);
        }
    }

    public static Runnable trackP2pReset(Runnable work, WifiP2pManager manager,
                                         WifiP2pManager.Channel channel) {
        noteP2pChannel(manager, channel);
        return track(work, "Wi-Fi P2P reset");
    }

    public static Runnable trackAudioRelease(Runnable work) {
        return track(work, "audio focus release");
    }

    public static void runAudioRelease(Handler worker, Runnable work) {
        Runnable tracked = trackAudioRelease(work);
        if (worker.getLooper() == Looper.myLooper()) tracked.run();
        else if (!worker.post(tracked)) new Thread(tracked, "MiAuto audio focus release").start();
    }

    public static int abandonAudioFocus(AudioManager manager, AudioManager.OnAudioFocusChangeListener listener) {
        return abandonFocus(listener, () -> manager.abandonAudioFocus(listener));
    }

    public static int abandonAudioFocusRequest(AudioManager manager, Object request) {
        return abandonFocus(request, () -> Api26.abandon(manager, request));
    }

    private static final class Api26 {
        static int abandon(AudioManager manager, Object request) {
            return manager.abandonAudioFocusRequest((AudioFocusRequest) request);
        }
    }

    static int abandonFocus(Object key, FocusRelease release) {
        try {
            int result = release.abandon();
            if (result != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                remember(key, () -> abandonFocus(key, release), new IOException("Audio focus release refused: " + result));
            }
            return result;
        } catch (RuntimeException failure) {
            remember(key, () -> abandonFocus(key, release), failure);
            return AudioManager.AUDIOFOCUS_REQUEST_FAILED;
        }
    }

    public static void releaseFailed(String resource, Throwable failure, ReleaseStep target, int step) {
        remember(resource, () -> target.e01RetryRelease(step), failure);
    }

    static synchronized void radioChanged() {
        if (owner != null && owner.stopped) checkSoon(owner, 0);
    }

    public static synchronized void microphoneStarted(Thread capture) {
        if (owner != null) owner.microphone = capture;
    }

    private static Runnable track(Runnable work, String name) {
        Lease lease = beginWork();
        if (lease == null) return work;
        return () -> {
            try {
                work.run();
            } catch (RuntimeException | Error failure) {
                remember(work, () -> track(work, name).run(), failure);
                if (!stopping) throw failure;
            } finally {
                completed(lease);
            }
        };
    }

    private static synchronized Lease beginWork() {
        if (owner != null) owner.pending++;
        return owner;
    }

    private static synchronized void completed(Lease lease) {
        lease.pending--;
        if (lease == owner && lease.stopped) checkSoon(lease, lease.retries.isEmpty() ? 0 : 350);
    }

    private static synchronized void remember(Object key, Runnable retry, Throwable failure) {
        if (stopping) owner.retries.put(key, retry);
        Log.w(TAG, "CarLink resource release incomplete", failure);
    }

    private static void checkSoon(Lease lease, long delay) {
        MAIN.removeCallbacks(lease.check);
        MAIN.postDelayed(lease.check, delay);
    }

    private static synchronized void finish(Lease lease) {
        if (lease != owner || !lease.stopped || lease.pending != 0) return;
        if (!lease.retries.isEmpty()) {
            if (SystemClock.uptimeMillis() >= lease.deadline) return;
            Map<Object, Runnable> retries = new LinkedHashMap<>(lease.retries);
            lease.retries.clear();
            lease.pending++;
            new Thread(() -> {
                try {
                    for (Map.Entry<Object, Runnable> step : retries.entrySet()) {
                        try {
                            step.getValue().run();
                        } catch (RuntimeException | LinkageError failure) {
                            remember(step.getKey(), step.getValue(), failure);
                        }
                    }
                } finally {
                    completed(lease);
                }
            }, "MiAuto CarLink release").start();
            return;
        }
        boolean checkingP2p = false;
        for (Map.Entry<WifiP2pManager.Channel, WifiP2pManager> entry : lease.p2pChannels.entrySet()) {
            WifiP2pManager.Channel channel = entry.getKey();
            if (!E01WifiCompat.hasP2pClaim(channel)) continue;
            checkingP2p = true;
            if (SystemClock.uptimeMillis() >= lease.deadline) break;
            WifiP2pManager manager = entry.getValue();
            try {
                E01WifiCompat.removeP2pGroup(manager, channel, new WifiP2pManager.ActionListener() {
                    @Override public void onSuccess() { E01WifiCompat.cancelP2pCreation(manager, channel, null); }
                    @Override public void onFailure(int reason) { Log.w(TAG, "CarLink P2P release pending: " + reason); }
                });
            } catch (RuntimeException failure) {
                Log.w(TAG, "Could not check the old CarLink Wi-Fi P2P group", failure);
            }
        }
        if (checkingP2p) {
            if (SystemClock.uptimeMillis() < lease.deadline) checkSoon(lease, 400);
            return;
        }
        if (!E01UsbBle.carLinkBleIdle() || (lease.microphone != null && lease.microphone.isAlive())) {
            if (SystemClock.uptimeMillis() < lease.deadline) checkSoon(lease, 100);
            return;
        }
        owner = null;
        stopping = false;
        Log.i(TAG, "CarLink released SDK/USB, Wi-Fi P2P, BLE and audio focus");
        if (lease.restart != null) MAIN.post(lease.restart::start);
        else E01UsbBle.radio(lease.context).notifyRadio();
    }
}
