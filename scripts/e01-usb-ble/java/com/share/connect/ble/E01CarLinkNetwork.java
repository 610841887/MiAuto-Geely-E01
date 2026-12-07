package com.share.connect.ble;

import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** Serializes changes to the car's hotspot, including cleanup after a cancelled attempt. */
final class E01CarLinkNetwork {
    private static final String TAG = "MiAuto/E01Handoff";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Executor WIFI = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "MiAuto CarLink hotspot");
        thread.setDaemon(true);
        return thread;
    });

    interface Completion {
        void finished(E01CarLinkNetwork request, int result);
    }

    private enum State { PREPARING, ACCEPTED, CANCELLED }

    private final Context context;
    private final boolean request5Ghz;
    private final Completion completion;
    private final AtomicReference<State> state = new AtomicReference<>(State.PREPARING);
    private final CountDownLatch decided = new CountDownLatch(1);

    E01CarLinkNetwork(Context context, boolean request5Ghz, Completion completion) {
        this.context = context.getApplicationContext();
        this.request5Ghz = request5Ghz;
        this.completion = completion;
    }

    void start() {
        WIFI.execute(() -> {
            long deadline = SystemClock.elapsedRealtime() + E01ProjectionBoot.NETWORK_PREPARATION_TIMEOUT_MS;
            E01HotspotBand.Check current = () ->
                    state.get() == State.PREPARING && SystemClock.elapsedRealtime() < deadline;
            try {
                if (current.ready()) {
                    new E01HotspotBand(context).prepare(request5Ghz, current,
                            () -> offerPrepared(current, deadline));
                }
            } catch (RuntimeException | LinkageError failure) {
                Log.w(TAG, "Could not prepare the CarLink hotspot", failure);
            } finally {
                cancel();
                if (state.get() != State.ACCEPTED) {
                    MAIN.post(() -> completion.finished(this, E01ProjectionBoot.NETWORK_UNAVAILABLE));
                }
            }
        });
    }

    private boolean offerPrepared(E01HotspotBand.Check current, long deadline) {
        int result = Build.VERSION.SDK_INT > 22 || awaitLegacyFrequency(current)
                ? E01ProjectionBoot.NETWORK_READY : E01ProjectionBoot.NETWORK_NEEDS_FREQUENCY;
        if (!current.ready()) return false;
        // Keep the band's rollback active until the connection owner accepts the result.
        if (MAIN.post(() -> {
            try {
                if (current.ready()) completion.finished(this, result);
            } finally {
                decided.countDown();
            }
        })) {
            try {
                decided.await(Math.max(0L, deadline - SystemClock.elapsedRealtime()), TimeUnit.MILLISECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        }
        cancel();
        return state.get() == State.ACCEPTED;
    }

    private boolean awaitLegacyFrequency(E01HotspotBand.Check current) {
        long deadline = SystemClock.elapsedRealtime() + 1_500L;
        while (current.ready() && SystemClock.elapsedRealtime() < deadline) {
            if (E01WifiCompat.legacyApFrequency(context) > 0) return true;
            SystemClock.sleep(250L);
        }
        return false;
    }

    boolean accept() {
        if (!state.compareAndSet(State.PREPARING, State.ACCEPTED)) return false;
        decided.countDown();
        return true;
    }

    void cancel() {
        if (state.compareAndSet(State.PREPARING, State.CANCELLED)) decided.countDown();
    }
}
