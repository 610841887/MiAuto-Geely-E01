package com.share.connect.ble;

import android.util.Log;
import android.view.MotionEvent;

import java.util.ArrayDeque;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

/** Sends CarLink touches in order without encoding positions that have already been superseded. */
public final class E01CarLinkTouch {
    public interface Sender {
        String getSessionID();
        boolean sendTouchForSession(int action, int count, int[] ids, int[] x, int[] y, String sessionId);
    }

    private static final E01CarLinkTouch INSTANCE = new E01CarLinkTouch(
            Executors.newSingleThreadExecutor(task -> new Thread(task, "MiAuto CarLink touch")));

    private final Executor executor;
    private final ArrayDeque<Packet> pending = new ArrayDeque<>();
    private boolean scheduled;
    private volatile int generation;

    E01CarLinkTouch(Executor executor) {
        this.executor = executor;
    }

    /** The CarLink caller transfers ownership of its freshly allocated arrays. */
    public static boolean enqueue(Sender sender, int action, int count, int[] ids, int[] x, int[] y) {
        return INSTANCE.offer(sender, action, count, ids, x, y);
    }

    public static void reset() {
        INSTANCE.clear();
    }

    synchronized boolean offer(Sender sender, int action, int count, int[] ids, int[] x, int[] y) {
        String sessionId = sender.getSessionID();
        if (sessionId == null) return false;
        Packet tail = pending.peekLast();
        if (isMove(action) && tail != null && isMove(tail.action)
                && tail.sender == sender && sessionId.equals(tail.sessionId)) {
            pending.removeLast();
        }
        pending.addLast(new Packet(sender, sessionId, generation, action, count, ids, x, y));
        if (!scheduled) {
            scheduled = true;
            try {
                executor.execute(this::drain);
            } catch (RejectedExecutionException stopped) {
                pending.clear();
                scheduled = false;
                return false;
            }
        }
        return true;
    }

    synchronized void clear() {
        generation++;
        pending.clear();
    }

    private void drain() {
        while (true) {
            Packet next;
            synchronized (this) {
                next = pending.pollFirst();
                if (next == null) {
                    scheduled = false;
                    return;
                }
            }
            if (next.generation == generation && next.sessionId.equals(next.sender.getSessionID())) {
                try {
                    next.sender.sendTouchForSession(next.action, next.count, next.ids, next.x, next.y, next.sessionId);
                } catch (RuntimeException failure) {
                    Log.w("MiAuto/CarLink", "Touch send failed", failure);
                }
            }
        }
    }

    private static boolean isMove(int action) {
        return (action & MotionEvent.ACTION_MASK) == MotionEvent.ACTION_MOVE;
    }

    private static final class Packet {
        final Sender sender;
        final String sessionId;
        final int generation;
        final int action;
        final int count;
        final int[] ids;
        final int[] x;
        final int[] y;

        Packet(Sender sender, String sessionId, int generation, int action, int count, int[] ids, int[] x, int[] y) {
            this.sender = sender;
            this.sessionId = sessionId;
            this.generation = generation;
            this.action = action;
            this.count = count;
            this.ids = ids;
            this.x = x;
            this.y = y;
        }
    }
}
